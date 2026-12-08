# E7.9a: HLOD render bridge and dither crossfade

- Статус: реализовано, Redmine #279 (эпик E7 #210, umbrella E7.9 #232).
- База после #281: superproject `gl46` (`bbed603`), `engine` `b2bfdc6`,
  `engine-world` `9eedd0d`, `engine-graphics` `00f0184`. Ветки #279 влиты
  merge-коммитами поверх этих баз.
- Ветки: `engine`, `engine-world`, `engine-graphics` — `agent/279-hlod-bridge`;
  superproject — `agent/279-hlod-bridge-super`.
- Область: потребление `HlodFramePlan` рендером, dither-crossfade
  detail ↔ proxy, производный heightfield far-LOD, draw/tri отчёт.
- Не входит: GPU MDI terrain batches (#280), VRAM eviction (#283).
  Headless R3500 acceptance (#287/#288) использует heightfield отдельным
  прогоном и не меняет контракт #279.

## 1. Проблема

E6.5 (`engine-world`) уже строит детерминированный `HlodFramePlan`: записи
`DETAIL_TERRAIN`, `PROXY`, `DETAIL_STRUCTURE`, `STRUCTURE_MARKER` с весами
`alpha`, дистанцией и `depthPrepass`. Но `WorldRenderFrameScene` отдавал план
только геттером, а `DefaultSceneRenderer` продолжал рисовать все
`ChunkMeshElement` из `ChunkGpuUploader`. Поэтому:

- далёкие детальные чанки рисовались вместе с proxy (двойная стоимость);
- веса `alpha` нигде не применялись, и переход detail ↔ proxy был резким;
- heightfield far-LOD отсутствовал.

## 2. Решение

```
E6.5 HlodGraph.update(view, manager, t)
        │
        ▼
HlodFramePlan  ──────────────┬──────────────────────────┐
        │                    │                          │
        ▼                    ▼                          ▼
ChunkGpuUploader       HlodRenderPlan              HlodRenderBridge
(detail terrain)       (пороги dither)             (proxy + heightfield)
        │                    │                          │
        └────────────┬───────┴──────────────┬───────────┘
                     ▼                      ▼
              ChunkMeshElement       ChunkMeshElement
              (detail, keep below)   (proxy, keep above)
                     │                      │
                     └──────────┬───────────┘
                                ▼
                       DefaultSceneRenderer
```

`engine` уже зависит и от `engine-world`, и от `engine-graphics`, поэтому мост
живёт в `com.xamlo.engine.render` и не протаскивает world-типы в публичный API
`engine-graphics`.

### 2.1. Публичный контракт

| Тип | Модуль | Назначение |
|---|---|---|
| `HlodRenderPlan` | engine | разбор плана: пороги detail/proxy, draw/tri `Report` |
| `HlodRenderBridge` | engine | прoизводит proxy/heightfield `ChunkMeshElement` из снимка |
| `HlodRenderConfig` | engine | полоса перехода proxy → heightfield в долях радиуса |
| `ChunkGpuUploader` | engine | detail-ветка: plan-gate и dither-порог |
| `WorldRenderFrame.hlodProxies` | engine | запечённые proxy, на которые ссылается план |
| `WorldRenderFrame.hlodHeightfield` | engine | производный heightfield far-LOD |
| `DitherMask` | engine-graphics | headless-копия 4×4 Bayer-маски |
| `ChunkMeshElement.setDither` | engine-graphics | порог и сторона complementary-проверки |
| `PlanetHeightfieldLod` | engine-world | построение seam-free heightfield-меша |
| `HeightfieldSource` | engine-world | радиальная высота или `radialSdf(...)` |

## 3. Потребление `HlodFramePlan`

`ChunkGpuUploader` при наличии плана:

1. оставляет в `wantedKeys` только `DETAIL_TERRAIN`-чанки плана;
2. не ставит в очередь upload чанки, полностью заменённые proxy;
3. каждый кадр выставляет `ChunkMeshElement.setDither(threshold, false)`.

`HlodRenderBridge`:

1. берёт `PROXY`-записи в порядке плана;
2. находит запечённый `HlodProxy` по ключу в `WorldRenderFrame.hlodProxies()`;
3. грузит proxy один раз на `revision`, обновляет только модель-матрицу;
4. выставляет `setDither(threshold, true)`.

Если плана нет, оба класса ведут себя как раньше: загружаются все
`chunkMeshes`, dither равен `1.0`, proxy/heightfield не рисуются.

## 4. Crossfade без дыр

E6.5 гарантирует `detailWeight + proxyWeight = 1`. Рендер не выводит веса
заново. Для каждой proxy-группы `HlodRenderPlan` считает **один** порог:

```
threshold = 1 - proxyWeight = detailWeight
```

Детальный чанк рисует фрагмент при `sample < threshold`, proxy — при
`sample >= threshold`. Оба используют одну и ту же 4×4 Bayer-маску от
`gl_FragCoord.xy`, поэтому каждый пиксель покрыт ровно одним представлением:

- нет дыр (иначе на стыке появился бы фон);
- нет двойной яркости (иначе сумма весов была бы видна как вспышка);
- при `threshold = 0` proxy непрозрачен, при `threshold = 1` — детальный меш.

Порог детального чанка ищется по ближайшему proxy-предку на кубической сфере,
а не по независимо округлённому `alpha`. Это важно: два независимых
`1 - weight` могли бы разойтись на `1e-6` и дать щель шириной в целую ячейку
Bayer-маски.

`DitherMaskTest` проверяет complementary-свойство headless для всех 16 ячеек
маски и 101 значения порога: для каждого пикселя ровно одна из проверок
`sample < t` / `sample >= t` истинна.

## 5. Heightfield far-LOD

`PlanetHeightfieldLod` строит производный меш кубической сферы:

- каждая грань делится на `resolution × resolution` квадов;
- вершины на общих рёбрах и углах куба дедуплицируются по нормализованному
  направлению (квантование `1e-9`), поэтому соседние грани используют одни и
  те же индексы (нет T-стыков); тесты покрывают `N = 4, 8, 12`;
- число уникальных вершин — `6N² + 2`, треугольников — `12N²`;
- нормали считаются площадно-взвешенно и направлены наружу;
- `HeightfieldSource` задаёт радиус в направлении; `radialSdf(sdf, min, max,
  steps)` находит поверхность бисекцией по знаку SDF.

Меш не является источником истины и не участвует в коллизии. Он схлопывает
пещеры и нависания в радиальную высоту, поэтому включается только на дальней
дистанции.

`HlodRenderBridge` смешивает proxy → heightfield той же dither-маской:

- до `startRadiusFactor · radius` рисуется proxy;
- после `endRadiusFactor · radius` — только heightfield;
- внутри полосы proxy рисуется при `sample >= w`, heightfield — при
  `sample < w`, где `w` — smoothstep веса;
- heightfield не включается, пока в плане есть детальные чанки, поэтому
  detail ↔ proxy переход не конкурирует с дальним LOD.

По умолчанию полоса — `2R…3R` от центра планеты. Хост может задать свои
границы через `HlodRenderConfig`; главное, чтобы начало полосы было дальше
обычного detail→proxy перехода.

## 6. Интеграция и потоки

- `WorldRenderFrame` теперь несёт `hlodProxies` и `hlodHeightfield`; снимок
  остаётся неизменяемым, списки копируются в конструкторе.
- `WorldRenderFrameScene.hlodRenderables()` обновляет мост ровно один раз на
  идентичность снимка; повторные вызовы внутри кадра стабильны.
- `getRenderableObject()` объединяет делегата, detail-чанки из
  `ChunkGpuUploader` и HLOD-элементы. Если HLOD нет, возвращается прежний
  результат без лишних копий.
- `HlodRenderBridge.update` и `ChunkGpuUploader.submit/drain` вызываются только
  на рендер-потоке. Логический поток публикует `WorldRenderFrame` и не трогает
  GL.
- Upload proxy/heightfield идёт через шов `HlodRenderBridge.UploadTarget`; в
  production это `ChunkMeshElement::upload`, в тестах — записывающий фейк.

Структуры (`DETAIL_STRUCTURE`, `STRUCTURE_MARKER`) остаются на хосте: их меши
заданы в собственных `Frame` и требуют `FrameGraph`/материального рендера.
План уже содержит `BodyId`, `alpha`, `depthPrepass` и дистанцию, поэтому хост
может проиграть их тем же dither-контрактом, не меняя E6.5.

## 6.1. VRAM budget

Detail-ветка идёт через `ChunkGpuUploader`, поэтому после #281 её VBO/IBO
учитываются в общем `VramBudget` (плюс plan-gate не даёт загружать чанки,
полностью заменённые proxy). Proxy и heightfield в `HlodRenderBridge`
используют `ChunkMeshElement::upload` напрямую и пока **не учитываются** в
`VramBudget`: это осознанный follow-up, а не скрытая утечка в detail-ветке.
Полноценный учёт потребует передать общий бюджет (или budget-aware
`UploadTarget`) в мост; публичный API `HlodFramePlan` при этом не меняется.

## 7. Проверки

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests

mvn -B -pl engine-graphics test
mvn -B -pl engine-world test
mvn -B -pl engine test

mvn -B -pl engine-graphics -Dtest=DitherMaskTest test
mvn -B -pl engine-world -Dtest=PlanetHeightfieldLodTest test
mvn -B -pl engine -Dtest='HlodRenderBridgeTest,ChunkGpuUploaderTest,HlodRenderBridgeBenchmarkTest' test
```

Результат прогона на satomi-pc:

| Модуль | Тестов | Падений |
|---|---:|---:|
| engine-graphics | 609 | 0 |
| engine-world | 548 | 0 |
| engine | 99 (включая benchmark) | 0 |

Полный прогон реактора — 1301 тест, 0 падений (`docs/engine/status.md`).

Новые тесты:

- `DitherMaskTest` (engine-graphics): тайлинг маски, complementary-покрытие,
  вырожденные пороги 0/1, GLSL-контракт `uDither`/`uDitherInvert`.
- `PlanetHeightfieldLodTest` (engine-world): число уникальных вершин/треугольников,
  отсутствие дублей на швах, наружные нормали, детерминизм, `radialSdf`.
- `HlodRenderBridgeTest` (engine): единый порог detail/proxy, отсутствие дыр,
  upload только plan-proxy, heightfield на дальней и средней дистанции,
  потребление плана через `WorldRenderFrameScene`.
- `ChunkGpuUploaderTest` (engine): plan-gate отменяет upload proxy-заменённых
  чанков и выставляет complementary-порог.
- `HlodRenderBridgeBenchmarkTest` (engine): indicative draw/tri и время
  потребления плана.

## 8. Draw/tri отчёт (indicative)

Синтетический кадр benchmark-теста: 64 детальных чанка по 500 треугольников
(32 000) и 8 proxy по 1 треугольнику, baseline — 72 draw calls.

| Метрика | Baseline без HLOD | HLOD-план |
|---|---:|---:|
| Draw calls | 72 | 8 |
| Треугольники | 32 016 | 8 |
| Detail-записи | 64 | 0 |
| Proxy-записи | 0 | 8 |

Время потребления плана: `p50 = 0.024 ms`, `p99 = 0.233 ms`, `max = 29.253 ms`
(первый кадр/JIT), 200 кадров, 8 upload за прогон. Числа зависят от машины и
JIT и помечены как indicative.

## 9. Риски и ограничения

- **Структуры не рисуются мостом.** Им нужен `FrameGraph` и материал; хост
  проигрывает `DETAIL_STRUCTURE`/`STRUCTURE_MARKER` сам. Это не меняет формат
  плана, но означает, что «план потреблён» для terrain/proxy и heightfield, а
  не для структур.
- **Heightfield не является коллизией.** Для физики обязательны исходные
  SDF/brickmap/треугольные меши; heightfield только для дальнего рендера.
- **Heightfield схлопывает пещеры и нависания.** Это допустимо только в
  дальней полосе; ближе работает E6.4/E6.5.
- **Полоса heightfield должна начинаться дальше detail→proxy перехода.** Мост
  не включает heightfield, пока в плане есть детальные чанки, но если хост
  задаст слишком близкую полосу, возможен скачок при исчезновении последнего
  detail-чанка.
- **Пропавший detail-чанк.** Если E6.4 manager не вернул часть детальных
  чанков внутри blend-полосы, complementary-маска не сможет закрыть их
  геометрию — появятся дыры. Это ограничение входного плана, а не dither.
- **VRAM eviction отсутствует.** Загруженные proxy не освобождаются при
  выпадении из плана; политика — #283.
- **Proxy/heightfield не учитываются в `VramBudget`.** Detail-ветка учитывается
  через `ChunkGpuUploader` (#281); учёт HLOD-ветки — отдельный follow-up.
- **GPU MDI terrain batches не входят.** Мост рисует через существующий
  `ChunkMeshElement`/`DefaultSceneRenderer`; батчирование — #280.
- **R3500 проверен headless.** `R3500AcceptanceScenario` (#287/#288) собирает
  heightfield на R3.5e6, проверяет общие вершины рёбер куба, детерминизм и
  отсутствие щелей. GPU-смок и полный план HLOD на R3500 остаются частью
  отдельных GPU-проверок, а не этого headless-пакета.
