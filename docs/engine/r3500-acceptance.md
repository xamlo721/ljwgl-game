# E7.12b/c: R3500 LOD, culling, seams и golden

- Статус: реализовано, Redmine #287 (LOD/culling/seams) и #288 (benchmark и
  golden), эпик E7.12 #235.
- База: superproject `gl46` (`b4ded24`), `engine-world` `1bc0583`,
  `engine` `bbc2990`, `engine-graphics` `4c4b016`.
- Ветки: `engine-world` и superproject — `agent/287-288-r3500-acceptance`.
- Дата: 2026-12-07.
- Область: headless-сценарий R3.5e6 с камерой у поверхности и на облёте,
  double-origin (#286), 2:1 LOD, seam-aprons, culling, chunk/tri/memory/time,
  golden и baseline.
- Не входит: paging (#238), генератор/OSF, GPU MDI smoke и VRAM eviction
  (#280/#283). Сценарий не меняет контракты E6.4 и не трогает
  `engine.commit` OSF.

## 1. Что проверяется

| Слой | Проверка | Где |
|---|---|---|
| Координаты | camera-relative `double` без jitter на R3.5e6, rebase с dead-band | `RenderOrigin`, `RenderOriginTracker` (#286) |
| LOD | выбор по экранной ошибке, гистерезис, 2:1 balance | `PlanetLodPolicy`, `PlanetLodBalancer`, `PlanetChunkSelector` |
| Culling | видимый набор — подмножество balanced, консервативный frustum | `PlanetView.sees` |
| Швы | same-LOD, mixed-LOD и cross-face seam без щелей | `PlanetChunkMesher`, seam-aprons |
| Far-LOD | seam-free heightfield, общие вершины на рёбрах куба | `PlanetHeightfieldLod` (#279) |
| Golden | детерминированные хеши выбора, мешей, швов, точности | `r3500/golden-hashes.properties` |
| Benchmark | chunks/tri/vertices/aprons/memory/time | `r3500/benchmark-baseline.properties` |

## 2. Сценарий

`com.xamlo.engine.world.planet.R3500AcceptanceScenario` собирается без GL и
без случайности. Параметры:

| Параметр | Значение |
|---|---|
| Радиус планеты | 3 500 000 м |
| Кубическая сфера | 6 граней, `CubeSphere` |
| `maxLevel` | 15 (`level = 0` — самый подробный) |
| Brick | `16³` |
| Вьюпорт | 1080 px, FOV 60°, aspect 16:9 |
| Экранная ошибка | 4 px |
| `finestErrorMeters` | 4 м |
| Dead-band rebase | 4096 м, как в #286 |
| Heightfield | resolution 8, radial SDF |

Аналитический SDF — сфера R3.5e6 с детерминированной горой и кратером.
Рельеф нужен, чтобы швы и LOD проверялись на неоднородной поверхности, а не
только на идеальной сфере.

Сцена содержит семь кадров:

| # | Режим | Положение | Дальность |
|---:|---|---|---|
| 0 | surface | +Z, центр, 80 м над поверхностью | 40 км |
| 1 | surface | +Z, смещение 300 м, 120 м | 40 км |
| 2 | surface | +Z, смещение 1 км / 120 м, 160 м | 50 км |
| 3 | surface | +Z у ребра куба, 200 м | 60 км |
| 4 | orbit | +X, 300 км | 800 км |
| 5 | orbit | +Y, 800 км | 1500 км |
| 6 | orbit | +Z, 1500 км | 2000 км |

Камера хранится в системных координатах в `double`. Каждый кадр проходит
через `FrameGraph.worldToLocalDouble`, `RenderOriginTracker.update` и
`PlanetView`; выбор чанков идёт через `PlanetChunkSelector` с общей историей
гистерезиса. Culling применяется консервативно по ограничивающей сфере
чанка.

## 3. Швы и фартуки

Сценарий режет три эталонные пары:

1. **same-LOD** — два соседних чанка уровня 1 на грани +Z;
2. **mixed-LOD** — грубый чанк уровня 2 и соседний подробный уровня 1;
3. **cross-face** — пара на ребре куба +X → соседняя грань.

Для каждой пары проверяется:

- оба меша watertight (`MeshQualityReport`), фартуки есть;
- объединённый меш watertight и не имеет открытых рёбер;
- независимый ray-cast через плоскость шва не находит протечек;
- контрольный прогон без фартуков (`seamDepth=0`, `seamOverlap=0`) обязан
  дать протечки, иначе тест не доказывает отсутствие щели.

Ширина и глубина фартука берутся от более грубого вокселя пары; при 2:1 это
не меньше `voxelSize(level + 1)`. Поэтому mixed-LOD шов закрыт тем же
механизмом, что и same-LOD.

## 4. Double origin и отсутствие jitter

Сценарий воспроизводит контракт #286:

- мировая позиция камеры и объекта остаётся в `double`;
- `RenderOriginTracker` двигает начало рендера только при выходе за 4096 м;
- `RenderOrigin.toRender` сначала вычитает в `double` и только затем
  `toRenderFloat` сужает результат.

Проверки приёмки:

| Метрика | Порог | Результат прогона |
|---|---|---|
| Round-trip `origin + render` | `< 1e-6` м | 0 м |
| Камера-relative относительное расстояние | `< 1e-6` м | `5.3e-11` м |
| Квантование локального `float` | `< 1e-3` м | `1.5e-8` м |
| Локальный `float` опорной точки чанка в dead-band | `< 1e-3` м | `< 1e-3` м |
| Наивное `float`-вычитание на R3.5e6 | обязано терять 12.5 см | `0.125` м |

Смещение объекта 12.5 см на R3.5e6 в `float` уже не представимо: шаг `float`
там 0.25 м. Поэтому наивное вычитание обязано дать ошибку около 0.125 м, а
camera-relative слой сохраняет его с точностью долей микрометра в `double`.

## 5. Результаты прогона

Команда:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B -pl engine-world -Dtest='R3500LodCullingSeamsTest,R3500GoldenBenchmarkTest' test
```

Результат на satomi-pc:

| Метрика | Значение |
|---|---:|
| Кадров у поверхности | 4 |
| Кадров на облёте | 3 |
| Balanced чанков (сумма по кадрам) | 20 337 |
| Видимых чанков (сумма) | 2 102 |
| Отсечено culling'ом | 18 235 |
| Диапазон видимых LOD | 0…11 |
| Focus chunks | 20 |
| Focus vertices | 5 640 |
| Focus triangles | 11 200 |
| Focus apron triangles | 3 360 |
| Focus memory | 0.35 MiB |
| Seam pairs | 3 |
| Seam leaks | 0 |
| Heightfield vertices / triangles | 386 / 768 |
| Rebase за путь | 4 |
| Focus meshing time | ~16 ms |
| Tests | 8 / 0 |

Разбивка по кадрам:

| # | Режим | Balanced | Visible | Culled | LOD |
|---:|---|---:|---:|---:|---|
| 0 | surface | 4 140 | 474 | 3 666 | 0…5 |
| 1 | surface | 4 140 | 469 | 3 671 | 0…5 |
| 2 | surface | 4 152 | 475 | 3 677 | 0…5 |
| 3 | surface | 4 146 | 523 | 3 623 | 0…5 |
| 4 | orbit | 1 686 | 98 | 1 588 | 8…9 |
| 5 | orbit | 1 212 | 50 | 1 162 | 9…10 |
| 6 | orbit | 861 | 13 | 848 | 10…11 |

Время мешинга показательное: оно зависит от JIT, машины и загрузки CPU.
Baseline хранит его, но тест не сравнивает время жёстко.

## 6. Golden и baseline

Файлы:

- `engine-world/src/test/resources/r3500/golden-hashes.properties`
- `engine-world/src/test/resources/r3500/benchmark-baseline.properties`

Golden-хеши прогона:

```text
selection    0x103d1d6367e114fd
focus        0xe3a8a62276f16999
seams        0x9558dab054db7682
heightfield  0x586f17874bf7f8f6
precision    0xf4d7a21227a44e53
scene        0xbc73020202c13d64
```

Обновление выполняется только осознанно, после проверки diff:

```bash
mvn -B -pl engine-world -Dtest=R3500GoldenBenchmarkTest \
  -Dsapphire.r3500.updateGolden=true \
  -Dsapphire.r3500.updateBaseline=true test
```

## 7. Воспроизводимость и headless-раннер

Отчёт и файлы baseline можно получить без JUnit:

```bash
mvn -q -pl engine-world exec:java \
  -Dexec.mainClass=com.xamlo.engine.world.planet.R3500AcceptanceHarness \
  -Dexec.args=--write-report
```

Артефакты пишутся в `engine-world/target/r3500/`:
`E7.12-report.md`, `golden-hashes.properties`,
`benchmark-baseline.properties`.

## 8. Проверки

Профильные тесты:

- `R3500LodCullingSeamsTest` (#287) — 6 тестов:
  - 2:1, канонический порядок и фактический culling;
  - видимый набор совпадает с консервативным frustum;
  - same/mixed/cross-face швы без протечек, контроль без фартуков;
  - seam-free heightfield и детерминизм;
  - double-origin без jitter;
  - детерминизм двух свежих сборок сценария.
- `R3500GoldenBenchmarkTest` (#288) — 2 теста:
  - golden-хеши;
  - baseline-счётчики и печать benchmark.

Полный прогон модуля и зависимых модулей:

```bash
mvn -B -pl engine-world test
mvn -B -pl engine test
mvn -B -pl engine-graphics test
```

## 9. Риски и ограничения

- **Headless, не GPU.** Сценарий проверяет CPU-геометрию, LOD и точность; он
  не открывает GL-окно и не проверяет MDI/VRAM-путь #280. Для GPU smoke нужен
  отдельный прогон на машине с дисплеем.
- **Аналитический SDF, не brickmap.** Точность и швы проверяются на
  детерминированном SDF; это не заменяет интеграционный тест на реальном
  brickmap-содержимом. E6.14 остаётся отдельной сквозной приёмкой.
- **Paging не входит.** Сценарий держит весь фокусный патч в памяти; #238
  (out-of-core paging) не затрагивается.
- **Время показательное.** `focusMeshingMs` пишется в baseline, но не
  сравнивается; скачок времени не валит CI. Жёсткие бюджеты появятся вместе с
  GPU-бенчмарком.
- **Предел листьев.** `PlanetChunkSelector.DEFAULT_MAX_LEAVES = 8192` остаётся
  защитой; на R3500 с текущими камерами суммарный balanced-набор значительно
  ниже предела, но экстремальный вид у поверхности может упереться в cap.
- **Выбор LOD ограничен политикой.** На проверенном пути видимые уровни
  0…11; `maxLevel = 15` остаётся доступным для более грубых далёких видов.
- **Heightfield производный.** Он схлопывает пещеры и нависания и не является
  коллизией; это ограничение #279, а не регрессия R3500.

## 10. Связь с другими задачами

- #286 — camera-relative `double` и `PrecisionCamera`; сценарий использует его
  контракт и подтверждает отсутствие jitter на R3.5e6.
- #279 — seam-free heightfield far-LOD; сценарий проверяет его вершины,
  треугольники и детерминизм на R3.5e6.
- #280 — GPU MDI terrain batches; headless-сценарий не запускает GL, но
  использует те же ключи чанков, что и MDI-ветка.
- #238 — paging намеренно не входит.
- Генератор/OSF и `engine.commit` OSF не изменялись.
