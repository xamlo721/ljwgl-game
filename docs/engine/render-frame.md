# E7.3: WorldRenderFrame bridge and thread-safe world publication

- Статус: реализовано, Redmine #226 (эпик E7 #210).
- База: superproject `gl46` (`ffa9772`), submodule `engine` `main` (`3100ef8`,
  включая E7.12a/#286).
- Ветки: `engine` и superproject — `agent/226-world-render-frame`.
- Дата: 2026-12-06.
- Область: только мост и публикация снимка. Стриминг (#230), HLOD (#232)
  и объёмная вода (#233) не входят в задачу.

## 1. Проблема

`LogicThread` уже крутит фиксированный шаг симуляции, а `RenderThread`
владеет окном и GL-контекстом. До E7.3 у них не было общего контракта на
состояние мира: логика и рендер могли одновременно читать одни и те же
изменяемые объекты, а рендер мог видеть разные версии мира в разных вызовах
`IScene` внутри одного кадра. Кроме того, любая попытка собирать снимок на
потоке рендера смешивала бы дорогую CPU-подготовку с отрисовкой.

## 2. Решение

### 2.1. `WorldRenderFrame`

`com.xamlo.engine.render.WorldRenderFrame` — неизменяемый снимок мира:

| Поле | Назначение |
|---|---|
| `revision` | монотонная ревизия снимка |
| `frameId` | система отсчёта локального кадра |
| `frameOrigin` | начало кадра в системных координатах |
| `renderOrigin` | начало camera-relative рендера в системных координатах |
| `timeSeconds` | время кадра |
| `chunkMeshes` | готовые `PlanetChunkMesh` |
| `materialRanges` | диапазоны материалов (`MaterialRange`) |
| `hlodPlan` | `HlodFramePlan` или `null` |
| `water` | `HydrologySnapshot` или `null` |
| `gasFrames` | `GasRenderFrame` |
| `floraFrames` | `FloraRenderFrame` |

После конструктора списки обёрнуты в `List.copyOf`, а `frameOrigin` копируется
на чтение и запись. Снимок не содержит GL-типов, ссылок на окно или контекст,
поэтому его можно безопасно собирать на логическом потоке.

Начало кадра (`frameOrigin`) задано в `double`; вершины мешей и DTO уже
заданы относительно него. Рендер прибавляет начало один раз, не теряя
точность на больших мировых координатах. `renderOrigin` (E7.12a) — второе
`double`-начало, уже для camera-relative рендера: сцена считает
`frameOrigin + local - renderOrigin` в `double` и только затем переходит к
`float`. Старые конструкторы без `renderOrigin` трактуют его как системный
нуль и сохраняют прежнее поведение. Подробности и benchmark — в
`docs/engine/precision.md`.

### 2.2. `WorldRenderFramePublisher`

Публикация построена на двойном буфере (`pending` / `current`):

- `publish(frame)` вызывается логикой и никогда не блокирует рендер. Если
  предыдущий кадр ещё не забран, он заменяется новым; возвращается `false`
  как сигнал backpressure, а заменённый кадр учитывается в `coalescedCount()`.
- `acquire()` вызывается рендером ровно один раз в начале кадра и возвращает
  последний опубликованный снимок. Промежуточные версии не накапливаются:
  важно только актуальное состояние мира.
- `current()` смотрит на последний снимок, не изымая его из очереди.
- Счётчики `publishedCount()`, `coalescedCount()`, `acquiredCount()` служат
  для диагностики и тестов.

### 2.3. `WorldRenderFrameBridge` и граница кадра

`WorldRenderFrameBridge` связывает логику и рендер: логика вызывает
`publish`, рендер — `beginFrame()` (один `acquire`), после чего в течение всего
кадра читает `current()`.

`FrameBoundaryRenderEngine` — прозрачная обёртка `IRenderEngine`. `RenderThread`
вызывает `transformScene()` один раз на отрисованный кадр; обёртка использует
эту точку как границу кадра: сначала фиксирует снимок, затем делегирует
преобразование сцены настоящему движку. Такой шов не требует правок
`engine-graphics` и не протаскивает world-типы в его публичный API.

`Engine` владеет мостом и предоставляет:

```java
WorldRenderFrameBridge bridge = engine.getWorldRenderFrameBridge();
engine.publishWorldFrame(frame);          // с потока логики
WorldRenderFrame current = bridge.current(); // на потоке рендера
```

## 3. IScene-адаптер

`WorldRenderFrameScene` реализует `IScene` и находится в `engine`, то есть на
слое, который уже зависит и от `engine-world`, и от `engine-graphics`.
Адаптер переводит world-DTO в нейтральные graphics-DTO:

- `GasRenderFrame` → `GasVolumeData` (`frameOrigin + bounds.min - renderOrigin`);
- `FloraRenderFrame` → `FloraClusterData` (`frameOrigin + localOffset - renderOrigin`);
- меши чанков, диапазоны материалов, HLOD-план и гидрологический снимок
  доступны через отдельные getter'ы для будущих проходов рендера.

Газ и флора кэшируются по идентичности снимка, поэтому в одном кадре
`getGasVolumes()` / `getFloraClusters()` возвращают стабильные списки даже
если логика успела опубликовать следующий кадр. Остальные методы сцены и GUI,
а также инстансированные/MDI/каллинг батчи делегируются обёрнутой сцене.

## 4. Потоковая модель

```
LogicThread (CPU)                     RenderThread (GL)
    build WorldRenderFrame
    publish(frame)  ──pending──▶  beginFrame() → acquire()
                                      │
                                      ▼
                              WorldRenderFrameScene
                                getGasVolumes()/...
                                      │
                                      ▼
                                DefaultSceneRenderer
```

- Логика не вызывает GL и не создаёт GPU-ресурсы.
- Рендер забирает один снимок на кадр; последующие публикации попадают в
  `pending` и будут объединены.
- Остановка `Engine` очищает буферы моста.

## 5. Тесты и проверки

Новые headless-тесты в `engine`:

- `WorldRenderFrameTest` — защитные копии, пустой кадр, валидация ревизии,
  времени, начала кадра и диапазонов материалов.
- `WorldRenderFramePublisherTest` — двойной буфер, коалесинг, backpressure,
  fake-thread producer/consumer, конкурентная публикация 50 000 кадров.
- `WorldRenderFrameSceneTest` — IScene-адаптер, конвертация газа/флоры,
  стабильность снимка внутри кадра, делегирование сцены и GUI.
- `FrameBoundaryRenderEngineTest` — граница кадра вызывается до
  `transformScene`, остальные методы делегируются.
- `EngineWorldRenderFrameTest` — `RenderThread` реально забирает
  опубликованный снимок на границе кадра.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine test
mvn -B -pl engine-world test
mvn -B -pl engine-graphics test
```

Профильный прогон:

```bash
mvn -B -pl engine \
  -Dtest='WorldRenderFrameTest,WorldRenderFramePublisherTest,WorldRenderFrameSceneTest,FrameBoundaryRenderEngineTest,EngineWorldRenderFrameTest' test
```

## 6. Ограничения и что осталось

- Снимок собирает вызывающая сторона; готового «сборщика из произвольного
  мира» в E7.3 нет. Это сознательно: состав сцены зависит от приложения.
- HLOD-план и гидрологический снимок передаются как есть; их отрисовка —
  задачи E7.4+/#232/#233, а не этого моста.
- Стриминг чанков (#230) не реализован: снимок содержит уже готовые меши.
- Массивные DTO считаются неизменяемыми после `publish`; publisher не копирует
  их содержимое, чтобы не платить лишнюю память на каждом кадре.
- GPU-кэши и их загрузка — ответственность рендерера; мост лишь гарантирует
  стабильность одного снимка на кадр. С E7.7c (#278) загрузку streamed-мешей
  выполняет `ChunkGpuUploader` с кадровым бюджетом и приоритетной очередью
  (`docs/engine/gpu-upload.md`). С E7.11e (#285) `WorldStreamingVramScheduler`
  связывает этот шаг со стримингом и eviction; см.
  `docs/engine/vram-residency.md`.
