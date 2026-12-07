# E7.15: out-of-core paging для brick/mesh store

- Статус: реализовано, Redmine #238 (часть umbrella E7 #210).
- База: superproject `gl46` `9377096`; submodule `engine-world` `57ab103`,
  `engine` `bbc2990`, `engine-graphics` `4c4b016`.
- Пакет: `com.xamlo.engine.world.paging` в `engine-world`.
- Ветки: `engine-world` — `agent/238-paging`, superproject —
  `agent/238-paging-super`.
- Дата: 2026-12-07.

## 1. Проблема

`WorldStore` сохраняет целый `WorldSnapshot` одним файлом-контейнером, а
`SparseBrickGrid` при переполнении вытесняет кирпичи по LRU без дискового
backing. На планете радиусом в тысячи километров и на больших станциях/кораблях
это означает, что либо весь объём обязан помещаться в память, либо вытесненный
кирпич теряется до следующей полной загрузки снимка.

Задача добавляет второй, pages-ориентированный слой хранения **рядом** с
существующим snapshot+journal, не заменяя и не меняя его. Кирпичи и готовые
меши можно держать в версионированных файлах, подгружать асинхронно в
ограниченный по памяти кэш и восстанавливать из них снимок, побитово равный
исходному.

В задачу не входят: генератор/OSF, G37, GPU upload/VRAM eviction, HLOD,
журнал транзакций и игровой слой.

## 2. Архитектура

```
WorldSnapshot ──► PagedWorldStore.write ──► manifest (skeleton + descriptors)
     │                                          │
     │                                          ├─ bricks/<owner>/<chunk>/<rev>.page
     │                                          └─ meshes/<owner>/<chunk>/<rev>.page
     │
     └──► WorldStore.save ──► snapshot + journal (формат и поведение не менялись)
```

- `PagedWorldStore` раскладывает снимок на манифест и страницы кирпичей.
- `WorldStore` продолжает отвечать за авторитетное сохранение snapshot+journal.
- `PageStore` — файловое хранилище версий страниц с CRC32 и атомарной записью.
- `PageCache` — ограниченный по памяти LRU-кэш и асинхронная загрузка.
- `BrickPageCodec` использует уже существующий канонический формат
  `SparseBrickGrid` для одного кирпича.
- `MeshPageCodec` добавляет канонический формат страницы `SurfaceMesh`;
  меши в `WorldSnapshot` не входят и остаются производными.

## 3. Формат страницы

Файл страницы состоит из заголовка, полезной нагрузки и завершающей CRC32:

| Поле | Размер | Смысл |
|---|---:|---|
| `magic` | 4 | `SPG1` (`PageFormat.MAGIC`) |
| `version` | 4 | версия формата, сейчас `1` |
| `kind` | 4 | стабильный код `BRICK=1`, `MESH=2` |
| `ownerId` | 8 | идентификатор тела (`BodyId.value()`) |
| `frameId` | 8 | кадр ключа чанка |
| `face/level/x/y/z` | 5×4 | `ChunkKey` |
| `revision` | 8 | версия содержимого, неотрицательная |
| `payloadLength` | 4 | длина нагрузки |
| `payloadCrc` | 4 | CRC32 нагрузки |
| `payload` | N | байты кирпича или меша |
| `fileCrc` | 4 | CRC32 всего файла до этого поля |

Путь детерминирован и не зависит от времени:

```
<root>/<kind>/<ownerId>/<frame>_<face>_<level>_<x>_<y>_<z>/<revision>.page
```

Один логический ключ может иметь несколько ревизий. Запись атомарная:
временный файл в том же каталоге переименовывается поверх целевого, поэтому
рестарт не оставляет полузаписанную страницу. Одинаковая ревизия с тем же
адресом перезаписывается идемпотентно.

Манифест `world.paging` хранит:

- канонический `contentHash()` исходного снимка;
- «скелет» `WorldSnapshot.toBytes()` без статических тел;
- для каждого тела: id, frame, revision, bounds, геометрию сетки, capacity,
  контрольную сумму сетки и список ключей кирпичей с их page-ревизиями.

Сам манифест также завершается CRC32 и пишется атомарно.

## 4. Публичный контракт

| Тип/метод | Назначение |
|---|---|
| `PageKind` | вид страницы и стабильный код формата |
| `PageKey` | адрес: вид + владелец + `ChunkKey` |
| `Page` | адрес, ревизия, неизменяемая нагрузка |
| `PageFormat` | сигнатура, версия, границы формата |
| `PageCodec` | каноническое кодирование/декодирование файла страницы |
| `PageStore` | файловое хранилище, версии, CRC, `recover()` |
| `PageSource` | шов источника для асинхронной загрузки |
| `PageCache` | LRU-бюджет resident+ready, `request`, `get`, `pollReady`, `invalidate`, статистика |
| `BrickPageCodec` | страница одного кирпича поверх `SparseBrickGrid` |
| `MeshPageCodec` | страница `SurfaceMesh` |
| `PagedWorldStore` | запись/чтение снимка, mesh-страницы |

### 4.1. Запись и чтение снимка

```java
PagedWorldStore store = new PagedWorldStore(root);
PagedWorldStore.WriteReport report = store.write(snapshot);
WorldSnapshot restored = store.read();
assert restored.contentHash() == snapshot.contentHash();
```

`read()` собирает сетку каждого тела из страниц, сверяет
`SparseBrickGrid.checksum()` с манифестом, строит `WorldSnapshot` и сверяет
`contentHash()` с записанным. Поэтому восстановление из страниц равно полному
снимку не по соглашению, а по проверяемому инварианту.

### 4.2. Меши

```java
long revision = store.writeMesh(owner, mesh);
Optional<SurfaceMesh> loaded = store.readMesh(owner, chunk);
```

Меши не входят в `WorldSnapshot` и не участвуют в его хеше. Потеря страницы
меша не нарушает авторитетное состояние: меш пересобирается из кирпичей.

## 5. Асинхронная загрузка и бюджет памяти

`PageCache` разделяет операции, которые нельзя смешивать на потоке рендера:

- `get(key)` — только resident-память, никогда не читает диск;
- `request(key, source)` — только ставит задачу в executor и сразу
  возвращается;
- `pollReady(max, consumer)` — переносит до `max` готовых страниц из ready в
  resident и отдаёт их consumer-у без ожидания;
- `put(page)` — ручная вставка (восстановление, тесты);
- `invalidate(key)` — сброс старой ревизии после записи новой версии.

Бюджет в байтах (с заголовком страницы) учитывает **обе** части состояния:
`resident` — уже доставленные страницы, `ready` — завершённые, но ещё не
забранные. Перед приёмом новой ready-страницы кэш вытесняет resident-LRU;
если страница не помещается вместе с уже готовыми, она отбрасывается и
учитывается в `dropped`. Поэтому медленный `pollReady` не приводит к
неограниченному росту ready-очереди: её байты ограничены тем же бюджетом.
`pollReady` переносит страницу из ready в resident, не увеличивая суммарную
память.

Одновременно в полёте не больше `maxInFlight` ключей. Если лимит исчерпан,
`request` возвращает `false` и увеличивает `rejected`, не блокируя вызывающий
поток. Страница, которая больше всего бюджета, не кэшируется.

### 5.1. Ревизии и инвалидация

`PageKey` не хранит ревизию: `PageSource.load` возвращает актуальную версию.
После записи новой ревизии того же ключа (`PageStore.save`,
`PagedWorldStore.write`) вызывающая сторона обязана вызвать
`invalidate(key)`. Кэш удалит старую resident/ready-версию, а результат уже
начатой загрузки пометит устаревшим и отбросит (`staleDiscarded`). Следующий
`request` прочитает новую версию. `invalidateAll()` сбрасывает все известные
ключи.

Поток рендера обязан использовать `get`/`pollReady`; синхронный
`PageStore.load` остаётся для загрузки уровня, восстановления и тестов.

## 6. Восстановление и целостность

- `PageStore.load(key)` перебирает ревизии от новой к старой и возвращает
  первую валидную. Повреждённая новая версия пропускается, если есть старая
  валидная.
- `PageStore.load(key, revision)` требует конкретную версию и отвергает
  повреждённую явной `PageCorruptException`.
- `PageStore.recover()` сканирует корень, проверяет CRC, сигнатуру, версию и
  совпадение пути с адресом внутри файла, возвращает
  `RecoveryReport(validPages, corruptPages, totalPages, corruptFiles)`.
- `PagedWorldStore.read()` отвергает повреждённый манифест, отсутствующую
  страницу, несовпадение ключа кирпича, несовпадение контрольной суммы сетки и
  несовпадение итогового `contentHash()`.

Неизвестная версия формата страницы и неизвестный вид дают
`PageFormatException`; CRC-расхождение — `PageCorruptException`.

## 7. Совместимость snapshot+journal

`WorldStore` и его формат не изменялись. Paged-хранилище живёт в отдельном
каталоге и может использоваться как дополнительный источник кирпичей/мешей или
как быстрый кэш загрузки. Тест `pagedStoreCoexistsWithSnapshotJournalStore`
сравнивает состояние, восстановленное из `WorldStore` (snapshot+journal), и
состояние, восстановленное из страниц: оба `contentHash()` совпадают.

Paged-слой не является транзакционным журналом: он не заменяет
`WorldStore.save/compact` и не пытается восстановить хвост операций.

## 8. Проверки

Модуль: `engine-world`.

```bash
cd /home/satomi/workspace/OpenSpaceFactory/worker/engine-src-238
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
    mvn -B clean install -DskipTests
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
    mvn -B -pl engine-world test
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
    mvn -B -pl engine-world test \
        -Dtest=PageStoreTest,PageCacheTest,PagedWorldStoreTest,PagingBenchmarkTest
```

Новые тесты:

- `PageStoreTest` — round-trip, сосуществование версий, повреждённая и
  повреждённая новая версия, неизвестная версия формата, `recover`, удаление.
- `PageCacheTest` — неблокирующий `request` (worker удерживается latch-ом),
  LRU-бюджет resident+ready, медленный `pollReady` без роста ready-очереди,
  страница больше бюджета, коалесинг, backpressure, ошибка загрузки,
  `pollReady`, инвалидация старой ревизии и отбрасывание устаревшего
  результата in-flight загрузки.
- `PagedWorldStoreTest` — восстановление из страниц побитово равно снимку,
  совместная работа с `WorldStore`, повреждённая страница кирпича и манифеста,
  отсутствующий манифест, mesh round-trip и повреждение mesh-страницы,
  ограничение числа ревизий, clean recovery.
- `PagingBenchmarkTest` — запись/чтение нескольких кирпичей с выводом метрик.

Пример benchmark-вывода:

```
E7.15 paging benchmark: bodies=1 brickPages=8 manifestBytes=797 writeMs=10 readMs=10 hash=2406199263482338930
```

Числа зависят от машины; тест проверяет только корректность и заведомо
широкие верхние границы времени.

## 9. Ограничения и риски

- Манифест — единственный корень paged-снимка. Если он потерян, автоматическая
  пересборка снимка только из страниц кирпичей не выполняется; страницы при
  этом остаются пригодными для `PageStore.recover()`.
- `write(snapshot)` не удаляет страницы тел, которых больше нет в снимке.
  Это осознанно: удаление требует сверки со старым манифестом и вынесено в
  follow-up, чтобы не рисковать потерей данных.
- `PageKey` не содержит ревизию, поэтому после записи новой версии ключа
  вызывающая сторона обязана вызвать `PageCache.invalidate(key)`.
  Автоматической проверки «на диске появилась новая ревизия» нет: без
  инвалидации кэш до конца жизни процесса может отдавать старую страницу.
- Страница кирпича использует формат одиночной `SparseBrickGrid` и потому
  несёт небольшой заголовок сетки на каждый кирпич. Для очень мелких кирпичей
  это накладные расходы; отдельный компактный brick-page-формат — follow-up.
- Атомарная замена файла защищает от полузаписанных страниц, но слой не делает
  `fsync` каталога. Гарантия уровня «рестарт процесса», а не «внезапное
  отключение питания».
- Paged-слой ещё не подключён к циклу рендера `engine`: в этой задаче
  реализованы контракт, файловый store, кэш и тесты уровня `engine-world`.
  Интеграция с `PlanetChunkManager`/`WorldStreamingScheduler` — отдельный
  follow-up, чтобы не расширять scope #238.
- Генератор, OSF и G37 не затрагивались.

## 10. Файлы

`engine-world`:

- `src/main/java/com/xamlo/engine/world/paging/PageKind.java`
- `src/main/java/com/xamlo/engine/world/paging/PageKey.java`
- `src/main/java/com/xamlo/engine/world/paging/Page.java`
- `src/main/java/com/xamlo/engine/world/paging/PageFormat.java`
- `src/main/java/com/xamlo/engine/world/paging/PageCodec.java`
- `src/main/java/com/xamlo/engine/world/paging/PageSource.java`
- `src/main/java/com/xamlo/engine/world/paging/PageStore.java`
- `src/main/java/com/xamlo/engine/world/paging/PageCache.java`
- `src/main/java/com/xamlo/engine/world/paging/BrickPageCodec.java`
- `src/main/java/com/xamlo/engine/world/paging/MeshPageCodec.java`
- `src/main/java/com/xamlo/engine/world/paging/PagedWorldStore.java`
- `src/main/java/com/xamlo/engine/world/paging/PageHashes.java`
- `src/main/java/com/xamlo/engine/world/paging/PageFormatException.java`
- `src/main/java/com/xamlo/engine/world/paging/PageCorruptException.java`
- `src/main/java/com/xamlo/engine/world/paging/PageIOException.java`
- `src/main/java/com/xamlo/engine/world/paging/PageNotFoundException.java`
- `src/test/java/com/xamlo/engine/world/paging/PageStoreTest.java`
- `src/test/java/com/xamlo/engine/world/paging/PageCacheTest.java`
- `src/test/java/com/xamlo/engine/world/paging/PagedWorldStoreTest.java`
- `src/test/java/com/xamlo/engine/world/paging/PagingBenchmarkTest.java`

Superproject:

- `docs/engine/paging.md`
- `engine-world` gitlink bump
