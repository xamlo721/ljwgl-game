# E7.11b–e: VRAM residency, eviction, pinning и streaming scheduler

- Статус: реализовано, Redmine #282 (#282 upload queue), #283 (LRU/priority
  eviction), #284 (pinning atlas/texture arrays), #285 (streaming scheduler
  integration). Umbrella E7.11 / #234.
- База: superproject `gl46` `54204cd`, `engine-graphics` `74a37ec`, `engine`
  `abe2306`, `engine-world` `1bc0583` (после #278, #279, #280, #281).
- Ветки: `engine-graphics`, `engine` и superproject —
  `agent/282-vram-residency-package`.
- Дата: 2026-12-07.
- Область: только residency GPU-ресурсов. Paging (#238), генератор/OSF/PF и
  задачи #235 не входят.

## 1. Проблема

К E7.11a (#281) бюджет уже учитывал VBO/IBO и текстуры, а E7.7c (#278) умел
загружать меши через time-sliced очередь. Но между постановкой задания и
фактическим `drain()` проходило несколько кадров, и другой владелец мог занять
будущие байты. Кроме того, учтённые ресурсы никогда не освобождались: чанк,
ушедший из кадра, навсегда оставался в VRAM, а atlas/texture arrays нельзя
было защитить от вытеснения. Не было и единой точки, связывающей стриминг,
upload и eviction.

Пакет E7.11b–e закрывает эти разрывы:

- **#282** — резервирование VRAM на время ожидания upload, приоритеты,
  бюджеты и backpressure без блокировки логического потока;
- **#283** — LRU/priority eviction по distance/visibility/priority с
  детерминированным порядком и сохранением content hash для reload;
- **#284** — ref-counted pinning общих ресурсов (atlas/texture arrays),
  защита от eviction и лимит pinned-объёма;
- **#285** — единая связка load/upload/evict над
  `WorldStreamingScheduler`/`WorldRenderFrame`.

## 2. Границы задачи

Входит:

- `VramReservation` и резервирование ёмкости в `VramBudget`;
- `VramResidency` — таблица резидентности с LRU/priority eviction;
- `VramPinning` — закрепление общих ресурсов и лимит pinned-байт;
- eviction и pinning в `ChunkGpuUploader`;
- `WorldStreamingVramScheduler` — связка стриминга и upload/evict;
- headless-тесты бюджета, очереди, eviction, LRU, priority, pinning,
  reload hash, stress/thrash, scheduler integration и rollback;
- документация и обновление существующих gpu-upload/vram-budget.

Не входит:

- paging/подкачка страниц (#238);
- автоматическое подключение бюджета ко всем legacy-загрузчикам текстур;
- material-space/triplanar рендер и точная экранная ошибка LOD;
- изменения генератора, OSF/PF и игрового слоя;
- #235 и другие задачи вне пакета.

## 3. Архитектура

```
LogicThread                                  RenderThread (GL)
───────────                                  ─────────────────
WorldStreamingScheduler (#276/#277)
  beginFrame/tick()
        │ WorldStreamingFrame
        ▼
WorldStreamingVramScheduler.sink()  ───────▶ WorldRenderFramePublisher
  (load: кадр + backpressure)                        │
                                                     ▼
                                     WorldStreamingVramScheduler.update()
                                       └─ ChunkGpuUploader.update()
                                            submit(): residency.touch,
                                                      ensureBudget(), eviction,
                                                      reservation,
                                                      GpuUploadQueue.enqueue
                                            drain():   GL в бюджете кадра
                                                       VramUpdate commit/rollback
                                                     │
                                                     ▼
                                            ChunkMeshElement.upload()
```

- `engine-graphics` содержит нейтральные `VramReservation`, `VramResidency`,
  `VramPinning`; они не знают про мир и не вызывают GL.
- `engine` содержит `ChunkGpuUploader` (мост к миру) и
  `WorldStreamingVramScheduler` (связка со стримингом).
- `Engine` владеет одним `ChunkGpuUploader` и одной связкой; рендер-хук
  `pumpGpuUploads()` проходит через `WorldStreamingVramScheduler.update`.
- Логический поток публикует только неизменяемый кадр; GL-вызовы остаются на
  рендер-потоке.

## 4. Публичный контракт

| Тип | Модуль | Назначение |
|---|---|---|
| `VramReservation` | engine-graphics | резерв будущей аллокации; `commit`, `grow`, `close` |
| `VramBudget.tryReserve/reserve` | engine-graphics | удержание ёмкости под upload |
| `VramResidency<K>` | engine-graphics | резидентность, touch, LRU/priority eviction, pinning |
| `VramResidency.Entry` / `Stats` | engine-graphics | снимок записи и счётчики |
| `VramPinning<K>` | engine-graphics | ref-counted pinning общих ресурсов и лимит |
| `VramPinLimitExceededException` | engine-graphics | превышение pinned-лимита |
| `ChunkGpuUploader.residency()` | engine | таблица резидентности чанков |
| `ChunkGpuUploader.pinChunk/unpinChunk` | engine | закрепление конкретного чанка |
| `ChunkGpuUploader.evictedChunks/evictedBytes` | engine | счётчики eviction |
| `ChunkGpuUploader.FrameStats` | engine | кадровые счётчики upload/evict/residency |
| `WorldStreamingVramScheduler` | engine | load/upload/evict над стримингом |
| `WorldStreamingVramScheduler.StreamingStep` | engine | enqueued/applied логического шага |
| `WorldStreamingVramScheduler.FrameAssembler` | engine | добавление HLOD/воды/газа/флоры к кадру |
| `Engine.getWorldStreamingVramScheduler()` | engine | доступ к связке |

## 5. #282: резервы, приоритеты и backpressure

`GpuUploadQueue` (#278) уже исполняет не больше `maxJobsPerFrame` заданий и
`maxBytesPerFrame` байт, сортирует по `GpuUploadPriority` и возвращает `false`
при переполнении. E7.11b добавляет к этому **резерв VRAM на время ожидания**:

- `VramBudget.tryReserve(category, bytes)` учитывает байты в проверке лимита,
  но не в `usedBytes()`: реальной GL-памяти ещё нет.
- `VramBudget.availableBytes()` теперь вычитает и `reservedBytes`; отчёт
  печатает `reserved` и `cancelledReservations`.
- `VramReservation.commit()` превращает резерв в `VramAllocation` ровно на его
  объём; `VramReservation.grow(allocation, newBytes)` атомарно поглощает резерв
  ростом существующей аллокации.
- `ChunkGpuUploader.submit` резервирует прирост VBO и IBO по категориям до
  `enqueue`; на `drain` `VramUpdate` потребляет резервы. Отмена, замена
  поколения, backpressure и ошибка GL закрывают/откатывают резервы, поэтому
  удерживаемая ёмкость не утекает.
- `GpuUploadQueue` по-прежнему не трогает GL: `enqueue` только принимает
  `Runnable`, а `drain` вызывается рендер-потоком.

Преимущество: между кадрами конкурентный владелец (текстура материала, atlas,
другой меш) не может занять байты, которые уже обещаны принятому upload.

## 6. #283: LRU/priority eviction

`VramResidency<K>` хранит по ключу:

- байты, категорию, `contentHash`;
- `lastUsedFrame`, `distanceMeters`, `visible`, `priority`;
- счётчик закреплений.

Порядок вытеснения детерминирован:

1. невидимые (вне frustum) раньше видимых;
2. дальние раньше близких;
3. меньший приоритет раньше;
4. более старая запись раньше (LRU);
5. канонический порядок ключа.

`ChunkGpuUploader` при нехватке бюджета вызывает
`residency.evict(needed, Set.of(currentKey), releaser)`: текущий загружаемый
чанк защищён, pinned-чанки исключены, остальные сортируются по правилам выше.
Callback освобождает `ChunkMeshElement` через `UploadTarget.release`, закрывает
`VramAllocation` и убирает элемент из renderable-списка. Только после этого
повторяется проверка `canFit`.

При вытеснении `contentHash` запоминается в ограниченной LRU-истории
(`evictedHash`). Повторная загрузка того же ключа с тем же хешем увеличивает
`Stats.reloads()`; тест проверяет, что после eviction и повторного появления
чанк снова загружается, а не остаётся «уже загруженным».

## 7. #284: pinning atlas и texture arrays

`VramPinning<K>` — ref-counted закрепление общих ресурсов:

```java
VramResidency<String> shared = new VramResidency<>(Comparator.naturalOrder());
shared.register("materials", atlasBytes, VramCategory.TEXTURE_ATLAS,
        atlasHash, frame, 0.0, true, 100.0);
shared.register("layers", arrayBytes, VramCategory.TEXTURE_ARRAY,
        arrayHash, frame, 0.0, true, 90.0);

VramPinning<String> pins = new VramPinning<>(shared, 64L * 1024L * 1024L);
try (VramPinning<String>.Pin pin = pins.pin("materials")) {
    // eviction не выберет materials, пока pin не закрыт
}
```

- `pin` увеличивает счётчик; `Pin.close()` снимает ровно одно закрепление;
  вложенные владельцы держат ресурс, пока нужен хотя бы одному.
- `maxPinnedBytes` ограничивает суммарный pinned-объём; превышение даёт
  `VramPinLimitExceededException` и учитывается в `Stats.rejected()`.
- `VramResidency.planEvictions/evict` никогда не выбирают запись с
  `pins > 0`, поэтому atlas/array защищены от вытеснения.
- `ChunkGpuUploader.pinChunk/unpinChunk` закрепляет конкретный чанк, если он
  нужен дольше одного кадра.

Pinning не заменяет бюджет: закреплённый ресурс по-прежнему учитывается в
`VramBudget` и в `VramResidency.residentBytes()`.

## 8. #285: интеграция со streaming scheduler

`WorldStreamingVramScheduler` связывает три шага:

- `sink()` возвращает `WorldStreamingSink` для `WorldStreamingScheduler`;
  кадр проходит через `FrameAssembler` и публикуется в
  `WorldRenderFramePublisher`. Возврат `false` учитывается как коалесинг.
- `pumpStreaming(scheduler, view, revision, frameId, origin, time)` вызывает
  `beginFrame` и `tick`; возвращает `StreamingStep(enqueued, applied)`.
- `update(frame, camera, frustum)` вызывает `ChunkGpuUploader.update`, то есть
  выполняет load (принятие снимка), upload (time-sliced `drain`) и evict
  (давление бюджета) в одном рендер-шаге.
- `update(camera, frustum)` использует последний опубликованный кадр; если его
  ещё нет — только `drain` уже принятой работы.
- `Engine` создаёт связку с общим publisher'ом и uploader'ом;
  `getWorldStreamingVramScheduler()` отдаёт её клиенту. Рендер-хук
  `pumpGpuUploads()` идёт через неё, поэтому отдельного «второго» пути upload
  нет.

`FrameAssembler` оставляет `engine-world` независимым от `engine`: HLOD, вода,
газ и флора добавляются клиентом, а не стримингом.

## 9. Тесты

Новые и расширенные headless-тесты:

- `VramReservationTest` (`engine-graphics`) — 7 тестов: резерв не входит в
  `used`, блокирует конкурентную аллокацию, commit/grow, несовпадение объёма,
  идемпотентное закрытие, отказ без изменения счётчиков, конкурентные резервы.
- `VramResidencyTest` (`engine-graphics`) — 9 тестов: invisible/дальние первыми,
  priority/LRU, pinning, keep-set, callback + reload hash, touch, resize/remove,
  stress/thrash с проверкой баланса байт.
- `VramPinningTest` (`engine-graphics`) — 5 тестов: atlas/array переживают
  eviction, лимит pinned-байт, вложенные pin/unpin, release, неизвестный ключ.
- `ChunkGpuUploaderTest` (`engine`) — 31 тест, из них 9 новых: резерв до
  `drain`, отмена/backpressure/замена поколения освобождают резерв, ошибка GL
  откатывает резерв, eviction дальнего чанка + reload по тому же hash,
  pending-upload не вытесняется (budget 600, A/B/C, used 384), pinning
  защищает от eviction и снимается.
- `WorldStreamingVramSchedulerTest` (`engine`) — 3 теста: полный путь
  scheduler → рендер-кадр → upload/бюджет и `update` без кадра.

Команды:

```bash
export JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19
mvn -B clean install
mvn -B -pl engine-graphics test
mvn -B -pl engine test
mvn -B -pl engine-world test
mvn -B -pl engine-graphics -Dtest='VramReservationTest,VramResidencyTest,VramPinningTest,VramBudgetTest' test
mvn -B -pl engine -Dtest='ChunkGpuUploaderTest,WorldStreamingVramSchedulerTest' test
```

Результат прогона на satomi-pc (2026-12-07):

- `mvn -B clean install` — BUILD SUCCESS по всем модулям.
- `engine-common` — 29 тестов, 0 failures.
- `engine-ui` — 16 тестов, 0 failures.
- `engine-world` — 548 тестов, 0 failures.
- `engine-graphics` — 609 тестов, 0 failures.
- `engine` — 99 тестов, 0 failures.
- `game` — тестов нет, сборка успешна.
- Итого по реактору — 1301 тест, 0 failures (`docs/engine/status.md`).

## 10. Ограничения и follow-up

- Eviction запускается только при нехватке бюджета; политика «держать запас»
  (proactive trim) не входит в пакет.
- Paging (#238) отсутствует: снимок содержит готовые CPU-меши, а вытесненный
  чанк при возврате загружается заново из текущего снимка.
- `VramPinning` защищает ресурсы в **своей** `VramResidency`. Если геометрия и
  текстуры живут в разных таблицах, их eviction планируется раздельно; общий
  межтабличный планировщик — возможный follow-up. `VramBudget` при этом общий,
  поэтому суммарный лимит соблюдается.
- `VramBudget.availableBytes()` теперь вычитает резервы. Код, который раньше
  считал `available == limit - used`, должен учитывать `reservedBytes()`;
  это осознанное изменение семантики #282.
- При постоянной перегрузке бюджета возможен thrash: вытесненный и снова
  видимый чанк загружается каждый кадр. Смягчение — отдельная политика
  гистерезиса/запаса.
- Legacy-загрузчики текстур не подключаются к бюджету автоматически; владелец
  ресурса регистрирует и закрепляет их явно.
- Точная экранная ошибка LOD по-прежнему не передаётся в upload; приоритет
  использует консервативный суррогат `(level + 1) / distance`.
