# E7.12a: double origin and precision

- Статус: реализовано, Redmine #286 (эпик E7.12 #235).
- База: superproject `gl46` (`9b4a841`), `engine-world` `ljwgl-migration`
  (`4b4c560`), `engine` `main` (`eb99edc`).
- Ветки: `agent/286-double-origin` в `engine-world` и `engine`;
  `agent/286-double-origin-super` в superproject.
- Дата: 2026-12-07.
- Область: camera-relative double-origin для рендера на R3.5e6, SOI-гистерезис
  и rebase без скачков. LOD/culling/seams (#287) и golden/benchmark-сцена
  R3500 (#288) не входят.

## 1. Проблема

Мировые координаты R3–4 тыс. км не помещаются во `float` с метровой
точностью. На 3.5·10⁶ м шаг `float` равен 0.25 м, на 10⁹ м — 64 м. Если
сначала привести мировую точку к `float`, а потом вычесть начало кадра,
локальные сантиметры и миллиметры исчезают. Это проявляется как дрожание
вершин, «прыгающая» камера и нестабильные матрицы при движении по планете.

`FrameGraph` E6.1 уже хранит физику в `double` и умеет `worldToLocalFloat` с
вычитанием в `double`. E7.12a добавляет к этому рендер-слой: отдельное начало
рендера, камера-relative матрицы и `WorldRenderFrame`, который несёт это
начало на рендер-поток.

## 2. Слои и поток данных

```text
logic thread (CPU, GL-free)
  FrameGraph (engine-world, double)
    ├─ planet / station / ship / debris frames
    ├─ updateSoi (enter/exit hysteresis)
    └─ pose / toWorld / toLocal
          │
          ▼
  RenderOriginTracker (engine-world, GL-free)
    ├─ стабильное RenderOrigin с dead-band 4096 м
    ├─ rebase только при выходе камеры за порог
    └─ SOI-кадр берётся из FrameGraph.updateSoi
          │
          ▼
  WorldRenderFrame (engine)
    ├─ frameOrigin  : начало логического/планетарного кадра, double
    ├─ renderOrigin : начало camera-relative рендера, double
    └─ DTO: чанки, вода, газ, флора
          │  publish
          ▼
render thread (GL)
  WorldRenderFrameScene
    └─ frameOrigin + local - renderOrigin  → float-матрицы
  PrecisionCamera
    └─ worldPosition(double) - renderOrigin → локальный float-вид
```

- `engine-world` остаётся GL-free: `RenderOrigin` и `RenderOriginTracker`
  работают только с JOML и `FrameGraph`.
- `engine` — единственный слой, где встречаются world- и graphics-типы.
- `engine-graphics` в этой задаче не меняется: camera-relative матрица
  приходит через уже существующие `IScene`-хуки.

## 3. API

### 3.1. `RenderOrigin`

`com.xamlo.engine.world.frame.RenderOrigin` — неизменяемое начало рендера.

| Метод | Смысл |
|---|---|
| `origin()` | копия начала в системных координатах, `double` |
| `toRender(Vector3dc)` | `world - origin` в `double` |
| `toRenderFloat(Vector3dc)` | то же, затем три приведения к `float` |
| `localToRender(position, orientation)` | `T(position - origin) · R(orientation)` |
| `viewMatrix(cameraOrientation, cameraPosition)` | `R⁻¹ · T(-(camera - origin))` |
| `deltaTo(next)` | сдвиг `next.origin - origin` |

Порядок вычислений зафиксирован: **сначала вычитание в `double`, потом
`float`**. Обратный порядок запрещён, потому что теряет локальные метры.

### 3.2. `RenderOriginTracker`

Трекер двигает начало к камере только при выходе за
`rebaseDistanceMeters` (по умолчанию 4096 м). После перепривязки начало
совпадает с камерой, поэтому следующий сдвиг возможен не раньше, чем камера
снова пройдёт весь порог. Это dead-band, а не перепривязка на каждом кадре.

`update(cameraWorldPosition, timeSeconds)`:

1. вызывает `FrameGraph.updateSoi` с enter/exit радиусами;
2. считает расстояние камеры от текущего начала;
3. перепривязывает начало, только если оно отсутствует или расстояние строго
   больше порога.

`RenderOriginUpdate` сообщает `origin`, `previousOrigin`, `rebased`,
`rebaseCount` и `delta()`. Для неподвижного объекта после rebase выполняется
ровно `newLocal = oldLocal - delta`; тесты проверяют это на 3.5·10⁶ м.

`forceRebase` нужен для телепорта, загрузки мира и смены планеты.

### 3.3. `WorldRenderFrame`

Снимок получил поле `renderOrigin` (`double`, защитная копия, проверка
конечности). Старые конструкторы без поля сохранены и подставляют системный
нуль, поэтому существующие сборщики кадра не ломаются.

Новые методы:

| Метод | Смысл |
|---|---|
| `renderOrigin()` | копия начала camera-relative рендера |
| `cameraRelativeFrameOrigin()` | `frameOrigin - renderOrigin` |
| `renderPoint(local)` | `frameOrigin + local - renderOrigin` |
| `renderPointFloat(local)` | то же с сужением до `float` |
| `chunkRenderOffset(mesh)` | `frameOrigin + referencePoint - renderOrigin` |

`WorldRenderFrameScene` переводит воду, газ и флору одной формулой:

```text
localToWorld.translation = float(frameOrigin + localOffset - renderOrigin)
```

Для воды `localOffset = 0`; для газа это `bounds.min`; для флоры —
`localOffset` дерева. Раньше газ и флора теряли `frameOrigin`, если он не
совпадал с системным нулём; теперь это исправлено и покрыто тестами.

### 3.4. `PrecisionCamera`

`com.xamlo.engine.render.PrecisionCamera` реализует `ICamera`, но хранит
мировую позицию в `double`. `getPosition()` возвращает позицию **относительно
начала рендера**, а `getViewMatrix()` строит camera-relative вид. Контракт:
`WorldRenderFrame.renderOrigin()` должен совпадать с
`PrecisionCamera.renderOrigin()` того же кадра. Тогда

```text
view · model · v = R(camera)⁻¹ · (worldPoint - cameraPosition)
```

и мировые `float`-координаты не появляются ни в одном промежуточном шаге.
Хост вызывает `updateOrigin(time)` на тике логики; `move` и
`setWorldPosition` также проверяют порог.

## 4. Применение к объектам мира

| Объект | Представление | Что делает E7.12a |
|---|---|---|
| Планета | `Frame` + `PlanetChunkMesh.referencePoint` | `chunkRenderOffset` вычитает `renderOrigin` в `double` |
| Станция | `Frame` + `KinematicState` | мировая поза через `FrameGraph.pose`, локальный `float` через `RenderOrigin` |
| Корабль | `Frame` + `KinematicState` (движущийся) | то же, без наследования ускорения станции/обломка |
| Обломок | `Frame` + `KinematicState` | то же; SOI-гистерезис не даёт кадру дребезжать |
| Вода | `WaterRenderFrame` | `frameOrigin - renderOrigin` в матрице |
| Газ | `GasRenderFrame.bounds` | `frameOrigin + bounds.min - renderOrigin` |
| Флора | `FloraRenderFrame.localOffset` | `frameOrigin + localOffset - renderOrigin` |

Тест `planetStationShipAndDebrisStayPreciseAcrossRebase` строит все четыре
кадра в `FrameGraph` и прогоняет 1000 циклов перепривязки: мировая точка
восстанавливается из camera-relative представления с ошибкой не более
10⁻⁶ м в `double` и не более 1 мм в `float` на R3.5e6.

## 5. SOI и rebase без jitter

SOI-гистерезис остаётся в `FrameGraph`: вход по `enterRadius`, выход только
по `exitRadius`, при равном приоритете выигрывает более локальная сфера.
`RenderOriginTracker` не дублирует эту логику, а вызывает `updateSoi`. Тест
`soiHysteresisPreventsFrameFlappingAtBoundary` проверяет, что на границе
120/121 м активный кадр не дёргается, а переключение происходит один раз.

Rebase считается непрерывным, если для неподвижного объекта

```text
newLocal - (oldLocal - delta) ≈ 0
```

с точностью локального `float`, а не мировой величины. Тесты прогоняют 1000
перепривязок подряд и проверяют round-trip `world → render → world` в
`double`: ошибка не накапливается. Визуального скачка нет, потому что
матрица вида использует то же начало: сдвиг вершин и сдвиг камеры взаимно
сокращаются.

## 6. Проверки

Команды из чистого worktree:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-world test
mvn -B -pl engine test
```

Профильные тесты:

```bash
mvn -B -pl engine-world \
  -Dtest='FrameGraphTest,RenderOriginTest,RenderOriginBenchmarkTest' test
mvn -B -pl engine \
  -Dtest='WorldRenderFrameTest,WorldRenderFrameSceneTest,WaterRenderFrameSceneTest,WorldRenderFramePrecisionTest,PrecisionCameraTest' test
```

Результат на 2026-12-07:

| Модуль | Тестов | Падений |
|---|---:|---:|
| `engine-world` | 548 | 0 |
| `engine` | 99 | 0 |

Полный реактор — 1301 тест, 0 падений (`docs/engine/status.md`).

`mvn -B clean install -DskipTests` — BUILD SUCCESS для всех модулей,
включая `game`.

Новые тесты:

- `RenderOriginTest` — точность 1e9/3.5e6, double-vs-float, непрерывность
  rebase, 1000 циклов, SOI-гистерезис, planet/station/ship/debris, view/model.
- `RenderOriginBenchmarkTest` — пропускная способность перевода точек и rebase.
- `WorldRenderFramePrecisionTest` — `renderOrigin` снимка, вода/газ/флора,
  referencePoint чанка на 1e9.
- `PrecisionCameraTest` — локальная позиция камеры, непрерывность вида при
  rebase, сокращение `view · model`.

## 7. Benchmark

`RenderOriginBenchmarkTest`, один прогон на рабочей машине (показательные
значения, не порог):

| Метрика | Значение |
|---|---|
| Точек | 500 000 в радиусе 4 км от камеры на R3.5e6 |
| Перевод в camera-relative `float` | ~4.5–7.8 мс за прогон |
| Пропускная способность | ~65–110 млн точек/с |
| Rebase | 100 000 подряд |
| Время rebase | ~16–17 мс |
| Пропускная способность rebase | ~5.8–6.4 млн/с |
| Проверка | checksum конечен, round-trip `double` без накопления |

Числа зависят от JIT и машины. Тест печатает их в stdout и не фиксирует
жёсткие пороги, как benchmark E6.4/E6.6/E6.8.

## 8. Риски и ограничения

- Начало рендера должно совпадать у снимка и камеры. Если хост публикует
  `WorldRenderFrame` с одним `renderOrigin`, а камера уже перепривязалась к
  другому, кадр сместится на дельту. Контракт: обновлять камеру и собирать
  снимок в одном тике логики.
- `RenderOriginTracker` не потокобезопасен, как и `FrameGraph`. Он живёт на
  потоке симуляции; рендер-поток только читает неизменяемый снимок.
- Dead-band 4096 м оставляет локальные координаты в пределах ~4 км. На таком
  удалении `float` хранит доли миллиметра. Если приложению нужна более
  строгая точность, порог уменьшается, но растёт частота rebase.
- Задача #286 даёт только точность координат и камеру. LOD/culling/seams
  (#287) и golden/benchmark R3500 (#288) реализованы отдельным пакетом поверх
  этого контракта; см. [`r3500-acceptance.md`](r3500-acceptance.md).
- `PrecisionCamera` — новый класс; существующий `PrimitiveCamera` не
  переписывался, чтобы не менять поведение игры вне scope.
- GPU-кэши по-прежнему обязаны обновлять матрицы при смене `renderOrigin`;
  VBO переливать не нужно, меняется только `localToWorld`.

## 9. Интеграция

- E6.1: `FrameGraph`, `FramePose`, `KinematicState`, `updateSoi`, `rebase`.
- E7.3: `WorldRenderFrame`, `WorldRenderFrameScene`, мост публикации.
- E7.10: `WaterRenderFrame` и `WaterSurfaceData` получают
  camera-relative матрицу без изменения шейдеров.
- E6.11/E6.12: газ и флора теперь учитывают `frameOrigin` и `renderOrigin`.
- #287/#288: не входят; для них этот слой задаёт точный контракт координат.

## 10. Приёмка R3500 (#287/#288)

Headless-сценарий `R3500AcceptanceScenario` поверх этого контракта проверяет
на R3.5e6 камеру у поверхности и облёт, 2:1 LOD, seam-aprons, culling и
golden/benchmark. Подтверждено:

- camera-relative относительное расстояние не дрейфует при rebase
  (`< 1e-6` м, фактически `5.3e-11` м);
- локальный `float` в dead-band сохраняет доли микрометра (`1.5e-8` м);
- наивное `float`-вычитание на R3.5e6 теряет 12.5 см (`0.125` м);
- швы same/mixed/cross-face не имеют протечек, heightfield seam-free.

Подробности, точные команды и baseline: [`r3500-acceptance.md`](r3500-acceptance.md).
