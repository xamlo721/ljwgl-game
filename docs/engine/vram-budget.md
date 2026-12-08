# E7.11a: VRAM budget accounting

- Статус: учёт реализован в #281; резервы под upload добавлены в E7.11b
  (#282) и описаны ниже и в `docs/engine/vram-residency.md`.
- База: superproject `gl46` (`0db14bf`, после #278), `engine-graphics` `575a8b7`,
  `engine` `9c041c9`, `engine-world` `0ceeb0c`.
- Ветки: `engine-graphics` и `engine` — `agent/281-vram-budget`,
  superproject — `agent/281-vram-budget-super`.
- Дата: 2026-12-07.
- Область: учёт VRAM, лимит, отчёт и резервы под upload. Eviction (#283) и
  pinning (#284) реализованы отдельно в `docs/engine/vram-residency.md`;
  paging (#238) и HLOD (#232) не входят.

## 1. Проблема

После E7.7c (#278) меши стриминга загружаются в `ChunkMeshElement` через
приоритетную очередь, но движок не знал, сколько видеопамяти уже занято. Один
и тот же чанк при пересборке мог снова и снова увеличивать GPU-потребление, а
текстуры, atlas и array-текстуры материалов вообще не попадали ни в какой
общий отчёт. Из-за этого превышение VRAM нельзя было ни заметить, ни
ограничить: оставалось только падение драйвера или неявная деградация кадра.

#281 добавляет единый бюджет, явные учётные записи и отчёт по категориям.
Бюджет не вытесняет ресурсы и ничего не закрепляет: это задачи #283 и #284.
Здесь фиксируется только достоверный учёт и предсказуемая реакция на
превышение.

## 2. Границы задачи

Входит:

- учёт VBO и IBO мешей мира;
- оценки и учёт обычных 2D-текстур, atlas и array-текстур материалов;
- глобальный лимит и потокобезопасная проверка;
- строгий режим с явной ошибкой и мягкий режим деградации;
- отчёт и статистика по категориям и пиковому потреблению;
- интеграция с `ChunkGpuUploader`/`GpuUploadQueue` без eviction и pinning;
- резервирование ёмкости под ожидающий upload (`VramReservation`, #282);
- headless-тесты accounting/limit/overflow/reload.

Не входит (реализовано в E7.11c/d, см. `vram-residency.md`):

- вытеснение уже загруженных ресурсов (#283);
- pinning и приоритетное удержание (#284);
- paging и подкачка страниц (#238);
- HLOD (#232);
- автоматическое подключение бюджета к каждому legacy-загрузчику текстур:
  для текстур предоставлен явный API, вызывающий владелец ресурса.

## 3. Архитектура

```
ChunkGpuUploader (engine)
  submit():  canFit(growth)?  ── нет ──▶ degrade, budgetRejected++
             да
             ▼
  GpuUploadQueue (engine-graphics)  ── drain() ──▶ GL upload
             │
             ▼
  applyVram(): VramBudget.allocate/tryResize
       ├─ VERTEX_BUFFER (VBO)
       └─ INDEX_BUFFER  (IBO)

Texture / TextureArray / TextureAtlas
  getGpuBytes() + VramBudget.allocateTexture*()
       ├─ TEXTURE
       ├─ TEXTURE_ATLAS
       └─ TEXTURE_ARRAY
```

`VramBudget` находится в `engine-graphics` и не зависит от `engine-world`.
`ChunkGpuUploader` живёт в `engine` на слое, который уже связывает мир и
графику, и передаёт бюджет в общий отчёт. Один и тот же экземпляр бюджета
можно использовать для геометрии мира и для текстур материалов.

## 4. Публичный контракт

| Тип | Модуль | Назначение |
|---|---|---|
| `VramCategory` | engine-graphics | категории VBO/IBO/texture/atlas/array/other |
| `VramBudget` | engine-graphics | глобальный лимит, аллокации, статистика, отчёт |
| `VramAllocation` | engine-graphics | учётная запись ресурса; `resize`, `close` |
| `VramReservation` | engine-graphics | резерв под upload; `commit`, `grow`, `close` |
| `VramBudget.reserve/tryReserve` | engine-graphics | удержание ёмкости до фактического upload |
| `VramBudgetExceededException` | engine-graphics | явная ошибка строгого режима |
| `VramFootprint` | engine-graphics | расчёт байт для VBO/IBO/текстур |
| `Texture#getGpuBytes()` | engine-graphics | оценка 2D-текстуры с mipmap |
| `TextureArray#getGpuBytes()` | engine-graphics | оценка array-текстуры с mipmap |
| `TextureAtlas#getGpuBytes()` / `getVramCategory()` | engine-graphics | atlas или array материалов |
| `ChunkGpuUploader#vramBudget()` / `vramStats()` | engine | бюджет и статистика uploader'а |
| `ChunkGpuUploader.FrameStats#budgetRejected()` | engine | число отказов бюджета за шаг |
| `Engine#getVramBudget()` | engine | глобальный бюджет движка |

## 5. Правила учёта

`VramFootprint` считает фактические байты, которые выделяет OpenGL-слой:

- VBO: `vertexCount * floatsPerVertex * 4`;
- IBO: `indexCount * 4` (32-битные индексы);
- 2D-текстура: RGBA8, 4 байта на пиксель, плюс полная цепочка mipmap;
- array-текстура: то же, умноженное на число слоёв;
- atlas-сетка: обычная 2D-текстура, категория `TEXTURE_ATLAS`;
- atlas-массив: array-текстура, категория `TEXTURE_ARRAY`.

Mipmap учитывается потому, что `Texture` и `TextureArray` вызывают
`glGenerateMipmap`: это реальная видеопамять, а не оценка «на глаз».

Каждая учётная запись живёт до `VramAllocation.close()`. Пересборка меша не
создаёт вторую запись: `ChunkGpuUploader` вызывает `tryResize` для VBO и IBO,
поэтому старый объём заменяется новым. При удалении GL-ресурса владелец
обязан закрыть запись.

### 5.1. Резервы под upload (#282)

Задание может ждать в очереди несколько кадров. Чтобы за это время ёмкость не
занял другой владелец, `ChunkGpuUploader.submit` резервирует прирост VBO/IBO
через `VramBudget.tryReserve`:

- резерв входит в проверку лимита (`canFit`), но не в `usedBytes()`;
- `availableBytes()` и `Stats.availableBytes()` вычитают `reservedBytes`;
- на успешном `drain` `VramUpdate` либо превращает резерв в
  `VramAllocation` (`reservation.commit()`), либо поглощает его ростом старой
  аллокации (`reservation.grow(allocation, newBytes)`);
- отмена, замена поколения, backpressure и ошибка GL закрывают резерв
  (`close()`), поэтому `reservedBytes` возвращается к нулю.

Для текстур предусмотрены явные фабрики:

```java
VramBudget budget = engine.getVramBudget();
VramAllocation textureVram = budget.allocateTexture(texture);
VramAllocation atlasVram = budget.allocateAtlas(atlas);
VramAllocation arrayVram = budget.allocateTextureArray(arrayTexture);
// ... после удаления GL-объектов:
textureVram.close();
atlasVram.close();
arrayVram.close();
```

Это делает аллокации видимыми: путь загрузки не должен создавать GL-буфер или
текстуру в обход бюджета. Legacy-загрузчики, которым бюджет не передан,
остаются вне учёта до отдельного подключения.

## 6. Лимит, ошибка и деградация

`VramBudget` поддерживает два режима:

- **строгий** — `allocate(...)`: если свободного остатка нет, бросается
  `VramBudgetExceededException` с категорией, запрошенным объёмом, текущим
  использованием и лимитом;
- **мягкий** — `tryAllocate(...)` / `tryResize(...)`: возвращают `null` или
  `false`, увеличивают `Stats.overflows()` и не бросают исключение.

`ChunkGpuUploader` использует мягкий режим, чтобы не ронять рендер-поток:

1. На `submit` считается прирост относительно уже учтённых VBO/IBO.
2. Если прирост не помещается, задание не ставится в очередь, старая геометрия
   остаётся на GPU, а `budgetRejected` растёт. Повторная попытка для того же
   `contentHash` не выполняется, пока содержимое не изменится или бюджет не
   освободится: eviction в этой задаче нет.
3. На `drain` изменение учёта выполняется транзакцией `VramUpdate`. Рост VBO/IBO
   резервируется до GL-upload, а уменьшение откладывается до успешного
   commit. Поэтому старая ёмкость остаётся зарезервированной на всё время
   upload и конкурентный владелец не может занять байты, которые вот-вот
   освободятся.
4. Если проверка прошла, но на `drain` конкурентная аллокация текстуры успела
   занять остаток, `tryResize`/`tryAllocate` честно вернёт `false`;
   транзакция откатывает уже сделанный рост, очередь учитывает задание как
   `failed`, бюджет не расходится с GPU.
5. Если GL-upload упал с исключением, rollback только уменьшает ранее
   зарезервированные размеры или закрывает новые аллокации. Такое уменьшение
   не может превысить лимит, поэтому старые VBO/IBO и категории
   восстанавливаются гарантированно.

Лимит по умолчанию — 2 GiB (`VramBudget.DEFAULT_LIMIT_BYTES`). Для
headless-тестов и специализированных хостов можно передать собственный
`VramBudget` в конструктор `ChunkGpuUploader`; `Engine` использует бюджет по
умолчанию и отдаёт его через `getVramBudget()`.

## 7. Отчёт и статистика

`VramBudget.stats()` возвращает неизменяемый снимок:

- `limitBytes`, `usedBytes`, `reservedBytes`, `availableBytes`, `peakBytes`;
- `liveAllocations`, `totalAllocations`, `releases`, `resizes`, `overflows`;
- `reservations`, `cancelledReservations`;
- `categories` — по каждой категории: использованный и зарезервированный
  объём, пик, живые и всего созданных записей.

`VramBudget.report()` даёт стабильный человекочитаемый текст для лога и
Redmine: итоговая строка, строки категорий и счётчики превышений.

`ChunkGpuUploader.FrameStats` дополнен полями `budgetRejected` и `vram`, а
`ChunkGpuUploader#vramStats()` и `Engine#getVramBudget()` дают доступ к тому же
снимку без отдельного реестра.

## 8. Тесты и проверки

Новые тесты:

- `VramBudgetTest` (`engine-graphics`) — 9 тестов: аллокация/освобождение,
  рост/уменьшение и пик, строгое превышение, мягкая деградация, `tryResize`,
  закрытая запись, отчёт, конкурентные аллокации без превышения лимита.
- `VramReservationTest` (`engine-graphics`) — 7 тестов резервов: ёмкость без
  `used`, commit/grow, отказ, идемпотентное закрытие, конкурентные резервы.
- `VramFootprintTest` (`engine-graphics`) — 6 тестов: VBO/IBO, mipmap-цепочка,
  array-слои, `getGpuBytes()` у `Texture`/`TextureArray`, категории atlas,
  прямые фабрики `allocateTexture*`.
- `ChunkGpuUploaderTest` (`engine`) — 22 теста, из них 10 новых: учёт VBO/IBO
  при upload, замена учёта при пересборке, деградация при превышении с
  сохранением старой геометрии, отказ первого upload, освобождение и повторная
  загрузка после `release`, повтор после освобождения бюджета, откат при
  ошибке GL-upload, shrink + конкурентная аллокация + ошибка GL (регрессия
  rollback), успешный shrink с освобождением старой ёмкости, откат роста
  при ошибке GL-upload.

Команды:

```bash
export JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-graphics test
mvn -B -pl engine test
mvn -B -pl engine-world test
mvn -B -pl engine-graphics -Dtest='VramBudgetTest,VramFootprintTest' test
mvn -B -pl engine -Dtest='ChunkGpuUploaderTest' test
```

Результат прогона на satomi-pc (2026-12-07):

- `mvn -B clean install -DskipTests` — BUILD SUCCESS по всем модулям.
- `engine-graphics` — 609 тестов, 0 failures.
- `engine` — 99 тестов, 0 failures.
- `engine-world` — 548 тестов, 0 failures.
- Полный реактор — 1301 тест, 0 failures (`docs/engine/status.md`).
- `ChunkGpuUploaderBenchmarkTest` в составе `engine` проходит; отдельных
  измерений для учёта нет — учёт выполняется на CPU и не делает GL-вызовов.

## 9. Ограничения и follow-up

- Eviction и pinning реализованы в E7.11c/d (#283/#284); см.
  `docs/engine/vram-residency.md`. Бюджет сам по себе по-прежнему не вытесняет
  и не закрепляет ресурсы — это делает `VramResidency`/`VramPinning`.
- `availableBytes()` теперь вычитает `reservedBytes`; код, который ожидал
  старое `limit - used`, должен учитывать резервы.
- Нет paging — #238.
- Legacy-загрузчики текстур (`SimpleResourceLoader` и прямые конструкторы
  `Texture`/`TextureArray`) не получают бюджет автоматически. Для учёта нужно
  передать `VramBudget` и вызвать `allocateTexture*`; это отдельное
  подключение на стороне загрузчика материалов.
- Лимит `Engine` фиксирован значением по умолчанию; настраиваемый через
  `EngineConfig` лимит — возможный follow-up, если понадобится менять его без
  создания `ChunkGpuUploader` вручную.
- Отчёт не разбивает использование по владельцам (чанк/материал), только по
  категориям; per-owner диагностика может быть добавлена вместе с #283.
- Предварительная проверка `growth` консервативна: при одновременном росте VBO
  и уменьшении IBO она не использует освобождаемые байты до успешного upload,
  потому что старая ёмкость удерживается ради гарантированного rollback.
  Меш, который помещается только за счёт такого обмена, может быть отклонён;
  это осознанный компромисс в пользу консистентного учёта.
