# E7.9b: GPU MDI terrain batches

- Статус: реализовано, Redmine #280 (эпик E7 #210, umbrella E7.9 #232).
- База: superproject `gl46` (`ce50bb3`, после #279), `engine` `efc3163`,
  `engine-graphics` `525545b`, `engine-world` `c7350aa`.
- Ветки: `engine` и `engine-graphics` — `agent/280-mdi-terrain`,
  superproject — `agent/280-mdi-terrain-super`.
- PR пересозданы под `ai-engine-dev` после REQUEST_CHANGES; старые PR/issues
  закрыты.
- Дата: 2026-12-07.
- Область: indirect-батчи detail-terrain по material/atlas, per-chunk
  bounds/LOD, потребление `HlodFramePlan` (#279), учёт VRAM (#281).
- Не входит: VRAM eviction (#234), out-of-core paging (#238),
  proxy/heightfield-батчи (они остаются в #279). Headless R3500 acceptance
  (#287/#288) использует те же ключи чанков, но не запускает GL/MDI.

## 1. Проблема

До E7.9b каждый detail-чанк рисовался отдельным `ChunkMeshElement`:
свой VAO/VBO/IBO, свой `glDrawElements`, отдельный bind программы. На
дальних кадрах число draw call'ов росло линейно числу чанков, хотя
материал/atlas у них общие. `HlodFramePlan` уже отсекал чанки, полностью
заменённые proxy, но оставшиеся detail-чанки всё равно рисовались по одному.

## 2. Решение

```
WorldRenderFrame + HlodFramePlan (#279)
        │
        ▼
TerrainMdiBridge (engine)
  detailThresholds -> dither на команду
  MaterialRange     -> отдельная indirect-команда
        │
        ▼
GpuTerrainMdiBatch (engine-graphics)
  общий VAO/VBO/IBO на atlas
  TerrainMdiPlan: material-группы + bounds/LOD/dither
        │
        ▼
terrainMdiCullCompute.glsl
  instanceCount = 1/0 по sphere/LOD/frustum
        │
        ▼
glMultiDrawElementsIndirect на каждую непустую material-группу
```

Один батч — один atlas. Один draw call — одна material-группа. Внутри
группы может быть сколько угодно чанков и material-диапазонов, у каждого
свои `count/firstIndex/baseVertex`.

## 3. Публичный контракт

| Тип | Модуль | Назначение |
|---|---|---|
| `TerrainMdiPlan` | engine-graphics | GL-free команды, material-группы, CPU-эталон culling |
| `TerrainMdiPlan.Draw` | engine-graphics | bounds/LOD/dither/index-range одной команды |
| `TerrainMdiPlan.Snapshot` | engine-graphics | expanded indirect-команды + draw-meta + счётчики |
| `GpuTerrainMdiBatch` | engine-graphics | общий VBO/IBO, indirect draw, compute-cull, VRAM-учёт |
| `TerrainMdiBridge` | engine | `WorldRenderFrame` + HLOD-план → батч, fallback |
| `TerrainMdiBridge.Config` | engine | включение и LOD-окно |
| `IScene.getTerrainMdiBatches()` | engine-graphics | hook рендерера, по умолчанию пуст |

`engine-graphics` не зависит от `engine-world`: батч принимает границы,
LOD, material и уже упакованную геометрию. Мост живёт в `engine`, который
уже связывает мир и графику.

## 4. Раскладка данных

Indirect-команда — стандартные 5 uint (`20 B`):

```
count, instanceCount, firstIndex, baseVertex, baseInstance
```

`baseInstance` хранит глобальный id команды для диагностики. Vertex-шейдер
не использует per-instance VBO: `gl_DrawID` (GLSL 460) выбирает запись
draw-meta текущей команды.

Draw-meta — 8 int (`32 B`):

```
vec4 sphere;   // center.xyz, radius
uvec4 info;    // lod, material, dither-bits, flags
```

Сфера строится из AABB чанка; тот же радиус использует CPU-эталон
`FrustumPlanes.sphereVisible`, поэтому CPU/GPU-наборы видимых команд
сравнимы побайтово по `instanceCount`.

## 5. HLOD / detail / heightfield

- Если в кадре есть `HlodFramePlan`, `TerrainMdiBridge` берёт только
  `DETAIL_TERRAIN`-чанки и dither-порог из
  `HlodRenderPlan.detailThresholds`. Чанки, полностью заменённые proxy, не
  попадают ни в батч, ни в VRAM.
- Dither-порог едет на команду и попадает в `draw-meta`; detail-фрагмент
  отбрасывается при `bayer4(gl_FragCoord.xy) >= vDither`. Это
  complementary-контракт #279: proxy с тем же порогом рисует ровно
  оставшиеся пиксели.
- Proxy и heightfield остаются в `HlodRenderBridge`: это одиночные меши,
  для которых MDI не уменьшает число вызовов. Их пороги не меняются.
- Без плана мост ведёт себя как раньше: все непустые чанки, `dither = 1`.

## 6. VRAM budget (#281)

`GpuTerrainMdiBatch` принимает общий `VramBudget`:

- VBO — `VERTEX_BUFFER`, IBO — `INDEX_BUFFER`;
- indirect-команды и draw-meta — `OTHER`;
- повторный upload делает `VramAllocation.tryResize`, а не плодит записи;
- при нехватке места `upload()` возвращает `false`, `budgetRejected`
  растёт, а хост может остаться на per-chunk пути. Скрытого обхода
  бюджета нет;
- stale `glGetError` сбрасывается до upload'а, чтобы ошибка предыдущего
  вызова не отправляла исправный кадр в fallback;
- ошибка GL после reserve приводит к rollback и `IllegalStateException`
  внутри батча; `TerrainMdiBridge.upload` ловит любое `RuntimeException`,
  ставит `ready = false` и возвращает `false`. Исключение не вылетает из
  рендер-кадра.

CPU-построение плана не трогает `VramBudget`: тест `GpuTerrainMdiBatchTest`
проверяет, что до upload'а `usedBytes() == 0`.

## 7. Fallback

MDI-ветка требует OpenGL 4.6 core (`gl_DrawID`, indirect multi-draw,
SSBO). `TerrainMdiBridge.supported()` возвращает `false` без этого, и
`batches()` пуст. `GpuTerrainMdiBatch.init()/upload()` в таком контексте
бросают явное `IllegalStateException`, а не тихо уходят в CPU/3.3.
Хост, не включивший мост, продолжает существующий per-chunk путь
`ChunkGpuUploader` → `ChunkMeshElement`.

## 8. Потоки и интеграция

- `TerrainMdiBridge.update(frame, frameClip)` строит CPU-план с той же
  `projection * view`, которую получит compute-cull. Это гарантирует
  одинаковые visible-set/`instanceCount` на CPU и GPU; `null` выключает
  frustum-фильтр.
- `WorldRenderFrameScene.getTerrainMdiBatches()` передаёт актуальный
  `getProjectionMatrix()`, обновляет план один раз на идентичность снимка и
  вызывает `TerrainMdiBridge.upload()` на рендер-потоке через шов `Uploader`.
- `DefaultSceneRenderer` в opaque-world проходе выполняет
  `dispatchCull(frameClip)` и `draw(scene)` для каждого батча.
- Если MDI включён **и upload успешен**, `WorldRenderFrameScene` не добавляет
  detail-чанки из `ChunkGpuUploader` в `getRenderableObject()`: иначе была бы
  двойная отрисовка.
- Если upload отклонён бюджетом, бросил исключение/GL ошибку или ещё не
  выполнен, сцена выставляет `terrainMdiReady() == false` и возвращает
  detail-чанки на per-chunk путь. `getTerrainMdiBatches()` в этом состоянии
  пуст, поэтому detail не исчезают. Proxy/heightfield из
  `HlodRenderBridge` остаются.
- Логический поток публикует `WorldRenderFrame` и GL не вызывает.

## 9. Проверки

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-graphics test
mvn -B -pl engine-world test
mvn -B -pl engine -am test
```

Новые тесты:

- `TerrainMdiPlanTest` (engine-graphics): команды и material-группы,
  per-command frustum/LOD, conservative AABB-sphere, CPU-эталон,
  `matchesInstanceCounts` для сверки с GPU (0 и ненулевые наборы).
- `GpuTerrainMdiBatchTest` (engine-graphics): общий VBO/IBO, глобальные
  `firstIndex/baseVertex`, draw/tri счётчики, отсутствие VRAM-учёта до
  upload, транзакционный reject/rollback, освобождение при пустом снимке,
  явная ошибка без GL 4.6.
- `TerrainMdiShaderSourceTest` (engine-graphics): GLSL 460, `gl_DrawID`,
  draw-meta, direct `instanceCount = 0/1`, отсутствие atomic append.
- `TerrainMdiBridgeTest` (engine): HLOD-gate, dither из плана,
  material-range команды, parity с ненулевым frustum
  (visibleCommands/mdiDrawCalls/visibleTriangles, skip пустой группы),
  per-chunk fallback при неудачном upload, fallback после throwing
  uploader'а (исключение не выходит из рендера) и отсутствие дублей при
  успешном upload.

Результаты на satomi-pc:

| Модуль | Тестов | Падений |
|---|---:|---:|
| engine-graphics | 609 | 0 |
| engine-world | 548 | 0 |
| engine (с `-am`) | 99 | 0 |

Полный прогон реактора — 1301 тест, 0 падений (`docs/engine/status.md`).

## 10. Ограничения и follow-up

- Батч перестраивает общий VBO/IBO при изменении снимка; инкрементальная
  арена для частично изменившихся чанков — отдельная оптимизация.
- Material/atlas binding: сейчас один atlas на батч и material только
  группирует команды; выбор atlas-слоя/UV-rect в шейдере — follow-up.
- `matchesInstanceCounts` покрывает 0/nonzero наборы в тестах; реальный
  readback (`glGetBufferSubData`) для диагностических smoke — follow-up.
- MDI-ветка включается явно через `TerrainMdiBridge.Config.ENABLED`;
  автоматический выбор по возможностям хоста и бюджету — follow-up.
- Proxy/heightfield в бюджет #281 по-прежнему не входят (это граница #279),
  MDI учитывает только свои detail-буферы.
- Eviction (#234) и paging (#238) не затронуты. Headless R3500
  acceptance (#287/#288) проверяет CPU-выбор/швы/точность, GPU MDI smoke
  остаётся отдельной проверкой на машине с дисплеем.
