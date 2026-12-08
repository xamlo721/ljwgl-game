# E7.7a/E7.7b: asynchronous streaming, priorities and cancellation

- Статус: E7.7a (Redmine #276) реализован; E7.7b — отмена и устаревшая работа
  (Redmine #277) реализован и находится на ревью; GPU upload E7.7c (#278)
  реализован — см. `docs/engine/gpu-upload.md`.
- База: superproject `gl46` (`ffa9772`, после #275), submodule `engine-world`
  `0ceeb0c` (merged E7.7b #49, E7.14 #47 и #275).
- Пакет: `com.xamlo.engine.world.streaming` в `engine-world`.
- Ветки: `engine-world` — `agent/277-streaming-cancel`, superproject —
  `agent/277-streaming-cancel-super`.
- Дата: 2026-12-07.

## 1. Проблема

`PlanetChunkManager.update` синхронный: он выбирает видимые чанки и тут же
строит все отсутствующие меши на вызывающем потоке. На большом виде это даёт
непредсказуемый кадр: логика ждёт QEF-мешинг, бюджет кадра не соблюдается, а
приоритет «ближе и виднее» никак не выражен. `PlanetChunkCache` и
`PlanetChunkSelector` при этом не потокобезопасны и рассчитаны на один поток.

E7.7a вводит между выбором и мешингом асинхронную границу: вызывающий поток
только планирует работу, worker-пул строит меши, а логический поток
ограниченно применяет готовые результаты и публикует снимок.

## 2. Что входит в задачу

- `WorldStreamingScheduler` — worker pool, приоритеты, бюджеты, очередь,
  backpressure.
- Приоритет по трём величинам: попадание в frustum, расстояние до камеры и
  экранная ошибка уровня.
- Публикация готового набора мешей через `WorldStreamingSink`, который на слое
  `engine` один-в-один переносится в `WorldRenderFrame` и
  `WorldRenderFramePublisher` из E7.3 (#226).
- Детерминированный канонический порядок и повторяемый hash.
- Поколения (generation/cancellation id) у каждого запроса; автоматическая
  отмена работы по чанкам, выпавшим из вида, и при смене приоритетов.
- Отбрасывание устаревших результатов worker-ов, отсутствие висячих ready-мешей
  и утечек незавершённой работы при отмене.
- Headless-тесты с fake-worker, бюджетные проверки, отмена, stale discard,
  отсутствие висячих мешей, повторный hash и benchmark p99.

Не входит: GPU upload и его бюджет (#278), HLOD (#232), изменения
`generator`/OSF, правки игрового слоя. Связка стриминга с upload/evict —
E7.11e (#285), см. `docs/engine/vram-residency.md`.

## 3. Архитектура

```
LogicThread (вызывающий поток)                 Worker pool (N потоков)
────────────────────────────────               ──────────────────────
beginFrame(view, revision, frameId, origin)
  PlanetChunkSelector.selectVisible()
  WorldStreamingPriority.of(...) для каждого
  сортировка и постановка в очередь  ─────────▶ meshSource.mesh(key)
                                                    │
tick()                                              ▼
  dispatch: ≤ maxDispatchesPerFrame          ready (ConcurrentSkipListMap)
  drain:    ≤ maxMeshesPerFrame         ◀──────────┘
  cache.put(mesh)  ← только поколение, совпавшее с записью
  sink.publish(WorldStreamingFrame(generation, ...))
        │
        ▼
WorldRenderFramePublisher (engine, #226)
```

Ключевое свойство: `beginFrame` и `tick` не вызывают `Future.get`, не берут
блокирующие очереди и не строят меши сами. Всё ожидание worker-ов вынесено из
логического потока. `beginFrame` дополнительно отменяет работу по чанкам, которых
нет в новом видимом наборе, и переставляет pending-запросы с новым поколением.

## 4. Публичный контракт

| Тип | Назначение |
|---|---|
| `WorldStreamingScheduler` | планировщик: очередь, приоритеты, worker-пул, бюджеты |
| `WorldStreamingConfig` | лимиты outstanding/in-flight/на кадр и бюджет кэша |
| `WorldStreamingPriority` | приоритет чанка и детерминированный компаратор |
| `WorldStreamingFrame` | неизменяемый снимок мешей с поколением и каноническим hash |
| `WorldStreamingSink` | приёмник снимков с контрактом backpressure |
| `WorldStreamingScheduler.MeshSource` | шов для мешера/тестового источника |

### 4.1. Создание

```java
WorldStreamingConfig config = new WorldStreamingConfig(
        512,                    // maxOutstanding
        8,                      // maxInFlight
        4,                      // maxDispatchesPerFrame
        4,                      // maxMeshesPerFrame
        64L * 1024L * 1024L);   // cacheBytes

try (WorldStreamingScheduler scheduler = WorldStreamingScheduler.withFixedWorkers(
        layout, lodPolicy, mesher, config, 4, sink)) {
    // ...
}
```

`withFixedWorkers` создаёт daemon-пул и закрывает его в `close()`. Второй
конструктор принимает внешний `Executor`; он не закрывается планировщиком и не
должен выполнять задачи синхронно в вызывающем потоке. Второй фабричный метод
принимает `MeshSource` вместо `PlanetChunkMesher` — это же используется
fake-worker тестами.

### 4.2. Кадр

```java
int enqueued = scheduler.beginFrame(view, revision, frameId, frameOrigin, timeSeconds);
int applied = scheduler.tick();
```

- `beginFrame` пересчитывает видимый набор, считает приоритеты и неблокирующе
  ставит в очередь недостающие чанки. Уже закэшированные чанки только
  отмечаются как недавно использованные.
- `tick` раздаёт не больше `maxDispatchesPerFrame` заданий и применяет не
  больше `maxMeshesPerFrame` готовых мешей. Если применился хотя бы один меш,
  публикуется `WorldStreamingFrame`.
- `request(key, view)` позволяет вызывающей стороне добавить один конкретный
  чанк, если она владеет видимым набором сама.
- `generation()` возвращает последний выданный cancellation id; он же попадает
  в `WorldStreamingFrame.generation`.
- `cancel(key)`, `cancelExcept(keys)` и `cancelAll()` отменяют незавершённую
  работу. `cancelExcept` автоматически вызывается из `beginFrame` с новым
  видимым набором.

### 4.3. Отмена и поколения

- Каждый запрос хранит `generation`; `beginFrame` выдаёт новое поколение кадра,
  а pending-запросы при перестановке получают его же.
- Результат worker-а принимается, только если запись всё ещё `IN_FLIGHT` и её
  поколение совпадает с запросом. Иначе меш отбрасывается как stale и
  учитывается в `stats().staleDiscarded()`.
- После перехода в `READY` результат ещё раз сверяется с записью: если отмена
  успела между переходом и публикацией, ready-меш удаляется и не остаётся
  висячим.
- `drain` применяет только `READY`-меши с актуальным поколением; устаревшие
  записи удаляются, не расходуя бюджет `maxMeshesPerFrame`.
- Кэш — LRU готовых мешей — отменой не очищается: отмена относится к
  незавершённой работе, а не к уже опубликованной геометрии.

## 5. Приоритеты

`WorldStreamingPriority` хранит:

| Поле | Смысл |
|---|---|
| `inFrustum` | сфера чанка проходит `PlanetView.sees` |
| `distanceMeters` | расстояние до ближайшей точки ограничивающей сферы |
| `screenErrorPixels` | проекция `geometricErrorMeters(level)` на экран |

Порядок компаратора:

1. чанки в frustum раньше остальных;
2. ближние раньше дальних;
3. при равном расстоянии — с большей экранной ошибкой (более подробный LOD);
4. окончательное равенство — `PlanetChunkOrder.COMPARATOR` на уровне очереди.

Проекция ошибки в пиксели считается по уже существующей формуле E6.4 и вынесена
в `PlanetLodPolicy.projectedScreenErrorPixels(level, distance)`. Для нулевого
расстояния значение насыщается `Double.MAX_VALUE`, чтобы приоритет оставался
конечным.

## 6. Бюджеты, очередь и backpressure

- `maxDispatchesPerFrame` — бюджет загрузок: сколько новых заданий worker-ам
  разрешено выдать за кадр.
- `maxMeshesPerFrame` — бюджет мешей: сколько готовых результатов разрешено
  применить и опубликовать за кадр.
- `maxInFlight` — сколько заданий может выполняться одновременно.
- `maxOutstanding` — суммарный предел pending + in-flight + ready.

Когда `maxOutstanding` достигнут, новые запросы отбрасываются и учитываются в
`stats().dropped()`; вызывающий поток не блокируется. Отмены учитываются в
`stats().cancelled()`, а поздние результаты worker-ов — в
`stats().staleDiscarded()`. Если sink вернул `false`,
это не ошибка, а коалесинг: счётчик `coalesced` показывает, что предыдущий
снимок ещё не забрали, и новый заменил его в `WorldRenderFramePublisher`.

Смена видимого набора и приоритетов — это и есть отмена stale-работы из #277.
Очередь полностью пересобирается в `beginFrame`: pending-запросы получают
приоритет нового вида и новое поколение, а записи по выпавшим чанкам удаляются.
Если `maxOutstanding` уже заполнен, новые чанки по-прежнему отбрасываются
(`dropped`), а не вытесняют худшие pending-запросы; приоритетная перестановка
касается только уже принятой работы.

## 7. Публикация через E7.3

`engine-world` не зависит от `engine`, поэтому планировщик отдаёт
`WorldStreamingFrame` в `WorldStreamingSink`, а связывание с
`WorldRenderFramePublisher` делает вызывающая сторона на слое `engine`:

```java
WorldRenderFramePublisher publisher = engine.getWorldRenderFrameBridge().publisher();

WorldStreamingSink sink = streaming -> publisher.publish(new WorldRenderFrame(
        streaming.revision(),
        streaming.frameId(),
        streaming.frameOrigin(),
        streaming.timeSeconds(),
        streaming.chunkMeshes(),
        materialRanges,   // считается вызывающей стороной
        hlodPlan,         // null, если план не строился
        water,            // null, если снимка гидрологии нет
        gasFrames,
        floraFrames));
```

`WorldStreamingFrame` содержит меши в том же каноническом порядке без дублей,
поэтому адаптер не пересортировывает список. `WorldRenderFrame` оборачивает
списки в `List.copyOf`, а `WorldRenderFramePublisher` выполняет двойной буфер и
коалесинг; планировщик лишь передаёт снимок. `WorldStreamingFrame.generation`
доступен вызывающей стороне для диагностики и отбрасывания устаревших снимков на
своей стороне; в `WorldRenderFrame` он не переносится, потому что контракт E7.3
его не содержит.

## 8. Детерминизм и hash

- Видимый набор приходит из `PlanetChunkSelector` и сортируется компаратором с
  окончательным `PlanetChunkOrder`.
- Готовые меши лежат в `ConcurrentSkipListMap` с тем же каноническим
  компаратором, поэтому порядок завершения worker-ов не влияет на порядок
  применения.
- `WorldStreamingFrame` проверяет, что список мешей отсортирован и не содержит
  дублей.
- `contentHash()` и `WorldStreamingFrame.contentHash()` считаются FNV-1a по
  каноническому набору: ключ чанка, `contentHash` меша, число треугольников и
  память. Хеш не зависит от порядка выполнения, от отменённых поколений и
  одинаков для повторного прогона.
- `WorldStreamingFrame.generation` не входит в content hash: это метка
  планировочного поколения, а не содержимого геометрии.

## 9. Потокобезопасность

- `PlanetChunkSelector` и `PlanetChunkCache` трогает только вызывающий поток.
- `PlanetChunkMesher` и его `SdfSource`/`MaterialSource` должны допускать
  параллельные вызовы `mesh` из worker-ов. Это требование зафиксировано в
  javadoc планировщика.
- `states`, `ready` и `inFlight` — конкурентные структуры; очередь и кэш
  остаются однопоточными.
- `cancel`, `cancelAll`, `cancelExcept`, `beginFrame`, `request`, `tick`
  вызываются из одного логического потока; worker-ы только выполняют `mesh` и
  завершают запись через `computeIfPresent`.
- Записи `WorldStreamingFrame` и `PlanetChunkMesh` считаются неизменяемыми после
  публикации, как и в E7.3.

## 10. Тесты и проверки

Новые тесты в `engine-world`:

- `WorldStreamingSchedulerTest` — 8 тестов #276: fake-worker без мешинга на
  вызывающем потоке, остановка на заблокированных worker-ах, порядок
  приоритетов, компаратор frustum/расстояние/ошибка, кадровые бюджеты
  dispatch/apply, backpressure без блокировки, коалесинг sink и повторный hash
  при прямом и обратном порядке завершения заданий.
- `WorldStreamingCancellationTest` — 4 теста #277: явная отмена in-flight
  задания со stale discard, автоматическая отмена при смене камеры/LOD,
  `cancelAll` для ready+pending без висячих мешей, сохранение
  `maxOutstanding`/`maxInFlight` после отмены, повторяемый hash при прямом и
  обратном порядке завершения старых worker-ов.
- `WorldStreamingBenchmarkTest` — 2 теста: p99 кадра и задания меша при
  непрерывном движении камеры (#276) и при быстрой смене дальности/стороны с
  массовой отменой (#277); проверяется отсутствие outstanding/ready после
  покоя.
- `PlanetLodPolicyTest` — формула `projectedScreenErrorPixels` и крайние случаи.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-world clean test
mvn -B -pl engine-world -Dtest=WorldStreamingSchedulerTest test
mvn -B -pl engine-world -Dtest=WorldStreamingCancellationTest test
mvn -B -pl engine-world -Dtest=WorldStreamingBenchmarkTest test
```

Результат прогона на satomi-pc:

- `mvn -B clean install -DskipTests` — BUILD SUCCESS по всем модулям.
- `mvn -B -pl engine-world clean test` — 548 тестов, 0 failures, 0 errors.
- Полный реактор — 1301 тест, 0 failures (`docs/engine/status.md`).
- Benchmark #276 (indicative): caller tick p50 = 0.245 ms, p99 = 0.470 ms,
  max = 0.921 ms; mesh job p99 = 4.391 ms; 96 чанков, 96 заданий,
  кэш 1.67 MiB, hash `b210a9142b14eb41`.
- Benchmark #277 (indicative): caller tick p50 = 0.320 ms, p99 = 1.511 ms,
  max = 3.238 ms; 173 задания, mesh job p99 = 62.255 ms, `cancelled=380`,
  `staleDiscarded=46`, кэш 2.09 MiB, hash `7bfd0d3639292c35`; после покоя
  `outstanding=0`, `ready=0`. p99 кадра остаётся ниже 200 ms, что проверяется
  ассертом.

## 11. Ограничения и follow-up

- Отмена не прерывает уже выполняющийся `meshSource.mesh`: поток дорабатывает
  задание, а результат отбрасывается. Прерываемый/кооперативный мешинг требует
  отдельного контракта `MeshSource` и вне этой задачи.
- GPU upload и его кадровый бюджет вынесены в E7.7c (#278): снимок содержит
  CPU-меши, а `ChunkGpuUploader`/`GpuUploadQueue` загружают их приоритетно и
  частями на рендер-потоке. См. `docs/engine/gpu-upload.md`.
- При переполнении `maxOutstanding` по-прежнему отбрасываются новые запросы, а
  не вытесняются худшие pending: перестановка приоритетов касается только уже
  принятой работы. Вытеснение из очереди требует отдельного решения о
  справедливости и диагностике.
- Если меш больше всего бюджета кэша, `PlanetChunkCache` его не хранит; такой
  чанк будет запрошен снова. Для практических бюджетов это не возникает, но
  диагностический счётчик стоит добавить вместе с #277.
- Планировщик не собирает `materialRanges`, HLOD, воду, газ и флору: это делает
  вызывающая сторона при переносе `WorldStreamingFrame` в `WorldRenderFrame`.
