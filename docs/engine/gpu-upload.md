# E7.7c: time-sliced GPU upload

- Статус: реализовано, Redmine #278 (umbrella E7.7 #230).
- База: superproject `gl46` (`ffa9772`, после #275), `engine` `main`
  (`3100ef8`, после #286), `engine-graphics` `gl46` (`979e98d`),
  `engine-world` `0ceeb0c` (после #275, включает #276/#277).
- PR heads на момент ревью: `engine` — `4ac2cb1`, `engine-graphics` — `50bb63f`.
- Ветки: `engine-graphics`, `engine`, superproject — `agent/278-gpu-upload`
  / `agent/278-gpu-upload-super`.
- Дата: 2026-12-07.

## 1. Проблема

`ChunkMeshElement.upload` загружает вершины и индексы одним залпом и не знает
ни о бюджете кадра, ни о приоритетах. Стриминг E7.7a/b (#276/#277) уже отдаёт
готовые CPU-меши через `WorldRenderFrame`, но первый же крупный снимок
превращался в серию `glBufferData`/`glBufferSubData` на рендер-потоке. На
большом виде это давало пики кадра и непредсказуемый upload, хотя меши уже
отсортированы и готовы.

#278 вводит между снимком мира и `ChunkMeshElement` приоритетную очередь с
кадровым бюджетом. Загрузка выполняется только на рендер-потоке, остаток
переносится на следующие кадры, а логический поток не трогает GL.

## 2. Границы задачи

Входит:

- бюджет upload на кадр по числу заданий и по байтам;
- очередь приоритетов (frustum → расстояние → экранная ошибка → канонический
  ключ);
- backpressure без блокировки производителя;
- отбрасывание stale-поколений и отмена заданий, выпавших из снимка;
- интеграция со streaming scheduler #276/#277 и `WorldRenderFrame`;
- headless-тесты бюджета/очереди/backpressure/stale и benchmark.

Не входит: paging (#238), material-space рендер и точная экранная ошибка LOD.
VRAM accounting, резервы, eviction и pinning вынесены в E7.11 (#281–#285,
`docs/engine/vram-budget.md` и `docs/engine/vram-residency.md`).

## 3. Архитектура

```
LogicThread                             RenderThread (GL)
───────────                             ─────────────────
WorldStreamingScheduler (#276/#277)
  tick() → WorldStreamingFrame
        │
        ▼
WorldRenderFramePublisher (#226)
        │  publish(WorldRenderFrame)
        ▼
WorldRenderFrameBridge.beginFrame()  ──▶ FrameBoundaryRenderEngine
                                             │ transformScene()
                                             ▼ renderFrame()
                                      Engine.pumpGpuUploads()
                                             │
                                             ▼
                                      ChunkGpuUploader.update()
                                        submit(): приоритеты, retain, enqueue
                                        drain():  GL в пределах бюджета
                                             │
                                             ▼
                                      GpuUploadQueue (#278,
                                        com.xamlo.core.engine.graphics.upload)
                                             │  UploadTarget
                                             ▼
                                      ChunkMeshElement.upload()
                                             │
                                             ▼
                                      DefaultSceneRenderer
```

- `engine-graphics` содержит нейтральную очередь `GpuUploadQueue` и
  `GpuUploadConfig`/`GpuUploadPriority`; она не знает про мир и не трогает GL
  сама — только вызывает `Runnable` при `drain()`.
- `engine` содержит `ChunkGpuUploader`; он переводит `PlanetChunkMesh` в
  вершинную раскладку `ChunkMeshElement`, считает приоритет по позиции камеры
  и текущему frustum, ведёт поколения по ключу чанка.
- `Engine` владеет uploader и вызывает его на рендер-потоке в начале
  `renderFrame()`, после `transformScene()`. Логический поток публикует только
  неизменяемый `WorldRenderFrame` и не вызывает ни один метод uploader.

## 4. Публичный контракт

| Тип | Модуль | Назначение |
|---|---|---|
| `GpuUploadConfig` | engine-graphics | бюджеты jobs/bytes на кадр и границы pending |
| `GpuUploadPriority` | engine-graphics | приоритет: frustum, расстояние, экранная ошибка |
| `GpuUploadQueue<K>` | engine-graphics | потокобезопасная очередь, бюджет, stale, backpressure, stats |
| `GpuUploadQueue.UploadTarget` | engine | шов между очередью и реальным GL-upload |
| `ChunkGpuUploader` | engine | мост `WorldRenderFrame` → `ChunkMeshElement`, поколения по ключу |
| `ChunkGpuUploader.UploadTarget` | engine | headless-шов для тестов и альтернативных бэкендов |
| `Engine.getChunkGpuUploader()` | engine | доступ к uploader'у и статистике |

`GpuUploadQueue` не зависит от `engine-world` и `engine`; `ChunkGpuUploader`
находится на слое, который уже связывает мир и графику.

## 5. Кадровый бюджет и очередь

`GpuUploadConfig`:

| Поле | Смысл |
|---|---|
| `maxJobsPerFrame` | максимум заданий, исполняемых за один `drain` |
| `maxBytesPerFrame` | максимум байт upload за кадр |
| `maxPendingJobs` | граница ожидающей очереди по заданиям |
| `maxPendingBytes` | граница ожидающей очереди по байтам |

Порядок заданий: `GpuUploadPriority` (frustum, расстояние, экранная ошибка),
затем `PlanetChunkOrder.COMPARATOR`, затем порядок постановки. Поэтому
результат детерминирован и не зависит от `HashMap`/порядка завершения
worker-ов стриминга. Расстояние и frustum считаются в одном camera-relative
базисе: `WorldRenderFrame.chunkRenderOffset(mesh)` =
`frameOrigin + referencePoint - renderOrigin`, а `PrecisionCamera.getPosition()`
тоже возвращает render-relative координаты (#286). Контракт: `frame.renderOrigin()`
должен совпадать с `PrecisionCamera.renderOrigin()` того же кадра.

Если первое задание само больше `maxBytesPerFrame`, оно всё равно выполняется
одно: очередь не должна голодать из-за одного крупного чанка. Остальные
задания ждут следующего кадра.

## 6. Backpressure

- `enqueue` возвращает `false`, когда `pending` достиг `maxPendingJobs` или
  `maxPendingBytes`; счётчик `dropped` растёт, вызывающий поток не блокируется.
- `ChunkGpuUploader` запоминает, что задание не поставлено, и повторяет
  попытку следующим кадром. Уже загруженный `contentHash` повторно не
  загружается.
- `WorldRenderFramePublisher` и `WorldStreamingSink` сохраняют собственный
  коалесинг; upload-очередь не заменяет их backpressure, а ограничивает уже
  принятые к загрузке меши.

## 7. Stale и отмена

- Поколение задания — монотонный счётчик по ключу чанка. Если меш пересобрался
  до upload, старая запись заменяется новой (`superseded`), а старая при
  разборе очереди отбрасывается (`stale`), не расходуя бюджет.
- `ChunkGpuUploader.submit` вызывает `GpuUploadQueue.retainOnly(keys)` с
  ключами текущего снимка: задание по чанку, выпавшему из кадра, отменяется
  (`cancelled`).
- `cancel`/`retainOnly` ставят generation watermark: повторная постановка с
  тем же или меньшим поколением отклоняется. Если отмена успела до старта
  `Runnable`, задание не выполняется.
- `ChunkGpuUploader.submit` после `retainOnly` сбрасывает `queued`/`queuedHash`
  для ключей вне снимка, а перед пропуском проверяет `queue.isPending(key)`.
  Поэтому вернувшийся чанк с тем же `contentHash` ставится в очередь заново
  (регрессионный тест `returningKeyAfterCancelIsRequeuedAndUploaded`).
- Уже начатый GL-upload не прерывается. Гонка «отмена после последней проверки
  перед upload» документирована: результат такого upload корректен, но уже не
  нужен; будущие поколения watermark всё равно отсекает. Это согласуется с
  #277, где отмена стриминга не прерывает мешинг.

## 8. Потоки и GL

- `submit` и `drain` — только рендер-поток. `Engine` вызывает их из
  `FrameBoundaryRenderEngine.renderFrame`-хука.
- `GpuUploadQueue.enqueue` потокобезопасен и не трогает GL; `drain` удерживает
  внутренний lock только на манипуляциях с очередью, а `Runnable` выполняет
  без lock, чтобы producer не ждал длинный upload.
- На логическом потоке нет ни GL-вызовов, ни `Future.get`, ни блокирующих
  очередей: он только публикует `WorldRenderFrame`.
- `ChunkMeshElement` создаётся на рендер-потоке при первом появлении чанка в
  снимке; его `init()`/`release()` остаются на рендер-потоке.

## 9. Вершинный формат

`PlanetChunkMesh.surfaceMesh()` упаковывается в существующую раскладку
`ChunkMeshElement` (9 float на вершину: pos3 + color4 + uv2). Нормали
кодируются в цвет `(n*0.5+0.5)`, UV пока нулевые: это нейтральный
debug-материал для проверки загрузки и видимости. Material-space/triplanar
рендер остаётся за `MaterialRenderRegistry` (#228) и не входит в #278.

Модельная матрица элемента — трансляция `frame.chunkRenderOffset(mesh)`:
`frameOrigin + referencePoint - renderOrigin`, всё в `double` до сужения в
`float` (#286). Она обновляется на каждом кадре даже для неизменного меша,
поэтому смена renderOrigin не требует повторного upload. Границы для
frustum-culling регистрируются в том же camera-relative базисе, если они
помещаются в `int`; иначе culling деградирует в off.

## 10. Тесты и benchmark

Новые тесты:

- `GpuUploadQueueTest` (`engine-graphics`) — 16 тестов: бюджеты jobs/bytes,
  приоритеты frustum/расстояние/ошибка, канонический tie-break, backpressure по
  jobs и bytes, замена поколений, дубликат, cancel/retainOnly, generation
  watermark, отмена во время drain, возврат `cancel` для неизвестного ключа,
  одиночное большое задание, ошибка upload, запрет reentrant `drain`,
  конкурентные producers.
- `ChunkGpuUploaderTest` (`engine`) — 12 тестов: submit без GL, кадровый
  бюджет, приоритет по camera-relative расстоянию, отсутствие повторного
  upload, замена `contentHash`, отмена выпавшего ключа, повтор после
  backpressure, renderables/release, упаковка вершин, обновление placement при
  смене frameOrigin и ненулевом renderOrigin, скрытие старой геометрии при
  пустом меше, возврат ключа после cancel/empty frame.
- `ChunkGpuUploaderBenchmarkTest` (`engine`) — 300 кадров, 64 чанка, 8
  изменений и 8 upload на кадр.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-graphics test
mvn -B -pl engine test
mvn -B -pl engine-graphics -Dtest=GpuUploadQueueTest test
mvn -B -pl engine -Dtest=ChunkGpuUploaderTest test
mvn -B -pl engine -Dtest=ChunkGpuUploaderBenchmarkTest test
```

Результат прогона на satomi-pc:

- `mvn -B clean install -DskipTests` — BUILD SUCCESS по всем модулям.
- `engine-world` — 548 тестов, 0 failures.
- `engine-graphics` — 609 тестов, 0 failures.
- `engine` — 99 тестов, 0 failures.
- `engine-common` — 29 тестов, 0 failures; `engine-ui` — 16 тестов, 0 failures.
- Итого по реактору — 1301 тест, 0 failures (см. `docs/engine/status.md`).
- Benchmark (indicative): p50 = 0.038 ms, p99 = 0.602 ms, max = 27.770 ms
  (первый кадр/JIT), 2400 upload за 300 кадров, 0 dropped, 56 superseded.
  p99 остаётся ниже 100 ms, ни один кадр не превышает 200 ms.

## 11. Ограничения и follow-up

- Учёт VRAM (VBO/IBO и общий лимит) добавлен в E7.11a (#281) и описан в
  `docs/engine/vram-budget.md`.
- E7.11b (#282) добавляет резерв VRAM на время ожидания upload: `submit`
  удерживает прирост VBO/IBO через `VramBudget.tryReserve`, а `drain`
  потребляет резерв. Поэтому очередь больше не может быть вытеснена
  конкурентной аллокацией между кадрами; подробности — в
  `docs/engine/vram-residency.md`.
- VRAM eviction и pinning реализованы в E7.11c/d (#283/#284):
  `ChunkGpuUploader` при нехватке бюджета вытесняет дальние/невидимые чанки
  через `VramResidency`, а `VramPinning` защищает atlas/texture arrays. См.
  `docs/engine/vram-residency.md`.
- E7.11e (#285) связывает стриминг, upload и evict в
  `WorldStreamingVramScheduler`; `Engine.pumpGpuUploads()` идёт через него.
- Нет paging: снимок содержит уже готовые CPU-меши; подкачка страниц — #238.
- HLOD detail-ветка добавлена в #279: при наличии `HlodFramePlan`
  upload ограничивается `DETAIL_TERRAIN`-записями, а порог dither берётся из
  плана. Proxy/heightfield загружает отдельный `HlodRenderBridge`
  (`docs/engine/hlod-bridge.md`); GPU MDI — #280.
- Точная экранная ошибка LOD требует `PlanetLodPolicy`, которой нет на
  рендер-слое. Сейчас используется монотонный суррогат; очередь всё равно
  соблюдает frustum/расстояние и канонический порядок. Уточнение — при
  появлении политики в снимке кадра.
- Цвет/Normal-debug и нулевые UV — временный материал; material-space путь
  остаётся отдельным.
- Пустой меш исключается из renderable-списка, но его GPU-ресурс не
  освобождается: политика вытеснения — #234.
- `maxPendingJobs`/`latestGeneration` растут вместе с числом увиденных
  ключей; ограничение памяти очереди — вместе с #234.
