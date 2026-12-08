# E7.10: water render bridge from hydrology/fluid

- Статус: реализовано, Redmine #233 (эпик E7 #210).
- База: superproject `gl46` после #276 (`fcd1cb7`), `engine-world`
  `ljwgl-migration` после #276 (`4fb65fa`), `engine-graphics` `gl46`
  (`277fba8`), `engine` `main` (`b1db117`).
- Ветки: `agent/233-water-render` в `engine-world`, `engine-graphics`,
  `engine`; `agent/233-water-render-super` в superproject.
- Дата: 2026-12-07.
- Область: поверхность воды из гидрологии, translucent-рендер по ревизии,
  обновление только изменившихся томов. VRAM/HLOD/paging (#234) не входят.

## 1. Проблема

Гидрология E6.10 уже хранит объёмы, уровни, геометрию чаш и рек, а
`WorldRenderFrame` E7.3 передаёт на рендер-поток `HydrologySnapshot`. Однако в
`engine-graphics` не было water-рендерера: вода могла появиться только как
обычный translucent-чанк, без глубины, скорости, пены и поглощения. При этом
нельзя читать `WaterBody`/`FluidVolume` прямо в графике: `engine-graphics`
остаётся независимым от `engine-world`, а гидрология остаётся GL-free.

## 2. Слои и поток данных

```
logic thread (CPU, GL-free)
  MutableHydrologyGraph
    ├─ WaterBody (LAKE/RIVER/...)
    └─ MutableFluidVolume (volume, level, revision)
          │  WaterRenderFrame.fromHydrology(graph)
          ▼
  List<WaterRenderFrame>  ── WorldRenderFrame.waterSurfaces ──▶ render thread
                                                               │
                                     WorldRenderFrameScene     │
                                     (engine adapter)          │
                                          │ WaterSurfaceData    │
                                          ▼                    │
                                  WaterSurfaceRenderer ◀───────┘
                                  (engine-graphics, GL)
```

- `WaterRenderFrame` (`engine-world`, GL-free) — вершины и атрибуты
  поверхности в локальном кадре водоёма. Строится только чтением
  гидрологии.
- `WaterSurfaceData` (`engine-graphics`, GL-free DTO) — нейтральный hook,
  который получает `DefaultSceneRenderer` через `IScene.getWaterSurfaces()`.
- `WorldRenderFrameScene` (`engine`) — единственное место, где встречаются
  world- и graphics-типы. Он переводит `WaterRenderFrame` в
  `WaterSurfaceData`, добавляя `frameOrigin` одной матрицей `localToWorld`.
- `HydrologySnapshot` остаётся вторым источником: если готовых поверхностей
  в кадре нет, адаптер строит приближённые `WaterSurfaceData` из снимка
  (`WaterRenderFrame.fromSnapshot`) один раз на кадр.

## 3. Данные поверхности

`WaterRenderFrame` и `WaterSurfaceData` несут одинаковый набор атрибутов на
вершину:

| Атрибут | Раскладка | Смысл |
|---|---|---|
| `positions` | 3 float | `xyz` в локальном кадре |
| `normals` | 3 float | нормаль поверхности, для плоской воды `+Y` |
| `depths` | 1 float | глубина от поверхности до дна, м |
| `velocities` | 3 float | скорость течения `xyz`, м/с |
| `foam` | 1 float | доля пены `[0, 1]` |
| `absorptionPerMeter` | 1 float | поглощение света, 1/м |
| `indices` | int | треугольники поверхности |

Источники значений:

- озеро/резервуар/бассейн — прямоугольник `bounds` на уровне
  `FluidVolume.surfaceLevelMeters()`, глубина `level - bottom`,
  скорость `0`, пена `0`;
- река — полоса по `RiverChannel.lengthMeters()`, ширина
  `RiverChannel.widthAtDepth(depth)`, скорость из уклона дна
  `sqrt(g * depth * |bedSlope|) * 0.6`, пена растёт от скорости и уклона;
- поглощение зависит от `FluidKind`: вода `0.35 1/м`, нефть `2.5 1/м`,
  лава `8.0 1/м`.

Строитель не вызывает `HydrologySolver`, не меняет `MutableFluidVolume` и не
увеличивает `revision` графа. Тест `WaterSurfaceRenderTest` сравнивает
`totalVolumeCubicMeters()`, `totalMassKg(WATER)`, `revision()` и
`contentHash()` снимка до и после построения.

## 4. Ревизии и обновление только изменённых томов

Каждая поверхность несёт `surfaceId` (= `volumeId`) и `revision` тома.
`WaterSurfaceCache` (чистый, без GL) сравнивает входной список с известными
ревизиями и возвращает:

- `uploads` — только новые или изменённые поверхности;
- `matrixUpdates` — тот же `surfaceId + revision`, но новая `localToWorld`
  (rebase/смена `frameOrigin`); VBO переливать не нужно;
- `removed` — исчезнувшие `surfaceId`;
- `reused` — поверхности без изменений вообще.

`WaterSurfaceRenderer.update(...)` при пустом плане не трогает GL. Повторный
кадр с теми же ревизиями не переливает VBO/EBO; изменившийся том
перезагружается один, остальные остаются в кэше. Для `matrixUpdates` рендерер
меняет только матрицу в кэше, а draw берёт её оттуда, поэтому смена
`frameOrigin` не требует переливки геометрии. Удалённые поверхности
освобождают VAO/VBO/EBO.

## 5. Translucent-проход и защита от z-fighting

`DefaultSceneRenderer` дополнен проходом `translucent-world`:

1. полупрозрачные чанки;
2. **вода** (`renderWater`);
3. объёмный газ;
4. восстановление `glDepthMask(true)` и depth-функции `ALWAYS` до GUI.

Состояние прохода:

- blend `SRC_ALPHA / ONE_MINUS_SRC_ALPHA` (включён стейди-стейтом кадра);
- depth test `LESS` включён;
- запись глубины выключена — вода не перекрывает геометрию за собой и не
  участвует в z-fight между собственными слоями;
- `GL_POLYGON_OFFSET_FILL` с `glPolygonOffset(-1, -1)` вокруг draw;
- CPU-сторона поднимает вершины на `WaterRenderFrame.SURFACE_LIFT_METERS`
  (`0.01 м`) над уровнем воды. Это визуальный сдвиг, объём и масса не
  меняются.

Если поверхность воды совпадает с рельефом на одном уровне, polygon offset
и подъём не дают мерцания; depth test оставляет видимой только ближайшую
поверхность, а отсутствие записи глубины не портит последующие проходы.

## 6. Шейдеры

`engine-graphics/src/main/resources/shaders/world/waterVertex.glsl` и
`waterFragment.glsl` (GL 4.6 core):

- вершина передаёт в fragment все шесть атрибутов;
- fragment считает fresnel, diffuse/specular, затухание по
  `exp(-absorption * depth)`, цвет толщины, процедурные волны от `velocity`
  и пены;
- альфа зависит от глубины, пены и fresnel; нулевая глубина отбрасывается.

Время для процедурных волн монотонно: `DefaultSceneRenderer` хранит
`renderStartNanos` и передаёт `WaterSurfaceRenderer.monotonicSeconds(start,
now)`. Оно не берётся по модулю секунды, поэтому фаза не сбрасывается на
границе каждой секунды.

## 7. Публичный API

```java
// logic thread, GL-free
List<WaterRenderFrame> surfaces = WaterRenderFrame.fromHydrology(graph);
WorldRenderFrame frame = new WorldRenderFrame(
        revision, frameId, origin, time,
        chunkMeshes, materialRanges, hlodPlan, snapshot, surfaces,
        gasFrames, floraFrames);
engine.publishWorldFrame(frame);

// render thread
List<WaterSurfaceData> water = scene.getWaterSurfaces();
WaterSurfaceRenderer renderer = new WaterSurfaceRenderer();
renderer.update(water);   // только изменённые/новые
renderer.draw(viewProjection, cameraWorld, timeSeconds);
```

`IScene.getWaterSurfaces()` имеет пустую реализацию по умолчанию, поэтому
существующие сцены не меняются.

## 8. Проверки

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-world test
mvn -B -pl engine-graphics test
mvn -B -pl engine test
```

Профильные тесты:

- `WaterSurfaceRenderTest` (engine-world) — озеро и река, все атрибуты,
  пустой том, snapshot-fallback, ревизия только изменённого тома,
  неизменность массы/объёма/снимка.
- `WaterSurfaceDataTest`, `WaterSurfaceCacheTest`,
  `WaterSurfaceTimeTest`, `WaterShaderSourceTest` (engine-graphics) — DTO,
  обновление только изменённых ревизий, обновление матрицы без переливки
  VBO, монотонное время без сброса фазы, исходники шейдеров.
- `WaterRenderFrameSceneTest` (engine) — snapshot-fallback, приоритет готовых
  поверхностей, стабильность списка внутри кадра, `frameOrigin` в
  `localToWorld`.

Актуальный полный прогон: `engine-world` 548/0, `engine-graphics` 609/0,
`engine` 99/0, всего по реактору 1301/0 (`docs/engine/status.md`).

GPU-smoke (ручной, X11/GL 4.6). Команды `mvn -pl` выполняются из корня
реактора, `java` — из каталога `engine-graphics`:

```bash
mvn -B -q -pl engine-graphics test-compile \
  dependency:build-classpath -Dmdep.outputFile=/tmp/e710-cp.txt
cd engine-graphics
DISPLAY=:0 java -cp \
  "target/classes:target/test-classes:$(cat /tmp/e710-cp.txt)" \
  com.xamlo.core.engine.graphics.WaterSurfaceSmoke --context
```

Сцена: озеро 80×40 м и река 100×20 м. Проверяется отсутствие ошибок GL,
видимая синеватая площадь, повторный `update` без переливки
(`lastUploaded=0`, `lastReused=2`), смена `localToWorld` без переливки VBO
(`lastUploaded=0`, `lastMatrixUpdates=1`) и перезагрузка ровно одного тома
после изменения ревизии (`lastUploaded=1`). Скриншот:
`engine-graphics/target/water-surface-smoke.png`.

## 9. Ограничения и follow-up

- Поверхность строится по `BasinGeometry`/AABB, а не по локальной VOF-сетке:
  волны и пена визуальные, а не CFD. Полный VOF-рендер — отдельная задача.
- `fromSnapshot` не знает тип геометрии реки и использует AABB; на потоке
  логики нужно передавать готовые `WaterRenderFrame`, чтобы сохранить
  скорость и ширину русла.
- Вода не пишет глубину: корректный порядок между несколькими
  пересекающимися translucent-слоями не гарантирован, как и у любого
  alpha-blend прохода без OIT. Для текущих водоёмов (озеро/река) слои не
  пересекаются.
- VRAM budget, HLOD для воды, paging и стриминг — задача #234, здесь не
  реализованы.
