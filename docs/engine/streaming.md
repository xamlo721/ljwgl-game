# E7.7a: asynchronous streaming scheduler and priorities

- Статус: реализовано, Redmine #276 (umbrella E7.7 #230); отмена/устаревшие
  поколения — #277, GPU upload — #278.
- База: superproject `gl46` (`20a8c0d`), submodule `engine-world`
  `ljwgl-migration`.
- Пакет: `com.xamlo.engine.world.streaming` в `engine-world`.
- Ветки: `engine-world` — `agent/276-streaming-scheduler`, superproject —
  `agent/276-streaming-scheduler-super`.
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
- Headless-тесты с fake-worker, бюджетные проверки, повторный hash и benchmark
  p99.

Не входит: отмена заданий и отбрасывание устаревших поколений (#277), GPU
upload и его бюджет (#278), изменения `generator`/OSF, правки `generator` или
игрового слоя.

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
  cache.put(mesh)
  sink.publish(WorldStreamingFrame)
        │
        ▼
WorldRenderFramePublisher (engine, #226)
```

Ключевое свойство: `beginFrame` и `tick` не вызывают `Future.get`, не берут
блокирующие очереди и не строят меши сами. Всё ожидание worker-ов вынесено из
логического потока.

## 4. Публичный контракт

| Тип | Назначение |
|---|---|
| `WorldStreamingScheduler` | планировщик: очередь, приоритеты, worker-пул, бюджеты |
| `WorldStreamingConfig` | лимиты outstanding/in-flight/на кадр и бюджет кэша |
| `WorldStreamingPriority` | приоритет чанка и детерминированный компаратор |
| `WorldStreamingFrame` | неизменяемый снимок готовых мешей в каноническом порядке |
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
`stats().dropped()`; вызывающий поток не блокируется. Если sink вернул `false`,
это не ошибка, а коалесинг: счётчик `coalesced` показывает, что предыдущий
снимок ещё не забрали, и новый заменил его в `WorldRenderFramePublisher`.

Планировщик не удаляет из очереди чанки, которые перестали быть видимыми. Это
сознательная граница с #277: там появятся generation id, отмена и отбрасывание
stale-работы. В #276 очередь остаётся простой и предсказуемой.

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
коалесинг; планировщик лишь передаёт снимок.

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
  память. Хеш не зависит от порядка выполнения и одинаков для повторного
  прогона.

## 9. Потокобезопасность

- `PlanetChunkSelector` и `PlanetChunkCache` трогает только вызывающий поток.
- `PlanetChunkMesher` и его `SdfSource`/`MaterialSource` должны допускать
  параллельные вызовы `mesh` из worker-ов. Это требование зафиксировано в
  javadoc планировщика.
- `states`, `ready` и `inFlight` — конкурентные структуры; очередь и кэш
  остаются однопоточными.
- Записи `WorldStreamingFrame` и `PlanetChunkMesh` считаются неизменяемыми после
  публикации, как и в E7.3.

## 10. Тесты и проверки

Новые тесты в `engine-world`:

- `WorldStreamingSchedulerTest` — 8 тестов: fake-worker без мешинга на
  вызывающем потоке, остановка на заблокированных worker-ах, порядок
  приоритетов, компаратор frustum/расстояние/ошибка, кадровые бюджеты
  dispatch/apply, backpressure без блокировки, коалесинг sink и повторный hash
  при прямом и обратном порядке завершения заданий.
- `WorldStreamingBenchmarkTest` — p99 кадра вызывающего потока и p99 задания
  меша при 300 кадрах, 4 workers и непрерывном движении камеры.
- `PlanetLodPolicyTest` — формула `projectedScreenErrorPixels` и крайние случаи.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-world clean test
mvn -B -pl engine-world -Dtest=WorldStreamingSchedulerTest test
mvn -B -pl engine-world -Dtest=WorldStreamingBenchmarkTest test
```

Результат прогона на satomi-pc:

- `mvn -B clean install -DskipTests` — BUILD SUCCESS по всем модулям.
- `mvn -B -pl engine-world clean test` — 445 тестов, 0 failures, 0 errors.
- Benchmark (indicative): caller tick p50 = 0.302 ms, p99 = 1.830 ms,
  max = 30.155 ms; mesh job p99 = 78.960 ms; 96 чанков, 96 заданий,
  кэш 1.67 MiB, hash `b210a9142b14eb41`. p99 кадра остаётся ниже 200 ms, что
  проверяется ассертом.

## 11. Ограничения и follow-up

- Нет отмены и отбрасывания устаревшей работы: чанк, выпавший из вида во время мешинга, всё
  равно будет применён. Это #277.
- Нет GPU upload и его бюджета: снимок содержит CPU-меши, загрузка на GPU —
  #278.
- Нет приоритетного вытеснения из очереди: при переполнении отбрасываются
  новые запросы, а не самые плохие старые. Перестройка очереди по камере — часть
  #277.
- Если меш больше всего бюджета кэша, `PlanetChunkCache` его не хранит; такой
  чанк будет запрошен снова. Для практических бюджетов это не возникает, но
  диагностический счётчик стоит добавить вместе с #277.
- Планировщик не собирает `materialRanges`, HLOD, воду, газ и флору: это делает
  вызывающая сторона при переносе `WorldStreamingFrame` в `WorldRenderFrame`.
