# E7.5: static contact narrowphase и kinematic sweep-and-slide

- Статус: E7.5a реализовано (#274), E7.5b реализовано (#275), E7.19 convex hull реализовано (#340); декомпозиция E7.5 #228.
- База: superproject `gl46` `6c8dda3`, submodule `engine-world` `ljwgl-migration` (`49849be`).
- Пакеты: `com.xamlo.engine.world.collision` и
  `com.xamlo.engine.world.physics` в `engine-world`.
- Дата: 2026-12-07.

## 1. Назначение

E7.4 (#227) дал единый сервис запросов `WorldCollisionQuery`, но не умел
строить контакты. E7.5a добавляет статический narrowphase: для динамического
тела со сферическим, капсульным или боксовым прокси он находит точки касания
с треугольной геометрией мира, смешивает материалы и разрешает нормальные и
касательные импульсы.

E7.5a остаётся дискретным narrowphase: он строит контакты в текущей позе и
не двигает тело сквозь статику. Непрерывное перемещение с запретом
туннелирования и скольжением — отдельный слой E7.5b (#275), описанный в
разделе 5.

```
WorldCollisionQuery (#227)
 ├─ broadphase: чанки/источники в системных double-координатах
 ├─ trianglesInBounds(worldBounds, excludeBodyId)   ← новый запрос E7.5a
 │    └─ TriangleBvh.overlapping(localBounds)       ← AABB-обход BVH
 └─ CollisionTriangle: вершины, нормаль, материал, тело, индекс

StaticContactNarrowphase
 ├─ Sphere   vs triangle → ближайшая точка
 ├─ Capsule  vs triangle → ближайшая пара «отрезок–треугольник»
 ├─ Box      vs triangle → углы бокса + вершины треугольника внутри бокса
 └─ ConvexHull vs triangle → GJK/EPA (ConvexContact)
      ↓
ContactManifold (точки и нормали в кадре тела)
      ↓
ContactSolver: гравитация, нормальные импульсы, трение, восстановление
```

## 2. Публичный контракт

| Тип | Назначение |
|---|---|
| `CollisionTriangle` | треугольник меш-источника в системных координатах |
| `WorldCollisionQuery.trianglesInBounds` | все меш-треугольники в мировом AABB |
| `TriangleBvh.overlapping` | детерминированный AABB-обход BVH |
| `StaticContactNarrowphase` | построение `ContactManifold` для тела |
| `ContactPoint` | точка контакта: позиция, нормаль, глубина, материалы |
| `ContactManifold` | неизменяемый набор точек одного тела |
| `ContactMaterial` | смешанные трение и восстановление |
| `ContactSolver` | последовательный импульсный решатель |

### 2.1. `trianglesInBounds`

```java
List<CollisionTriangle> triangles = query.trianglesInBounds(worldBounds, excludeBodyId);
```

Метод использует существующий broadphase E7.4: отбирает меш-источники по
мировому AABB, переводит AABB в локальный кадр источника и обходит BVH через
`TriangleBvh.overlapping`. Возвращаются только источники
`CollisionSourceKind.MESH`; SDF, воксельные тома, октодерево и аналитические
примитивы в список не попадают. `excludeBodyId` исключает собственный меш
тела, если он зарегистрирован в том же запросе.

Результат детерминирован: источники идут в порядке регистрации, треугольники —
в порядке возрастания индекса. `CollisionTriangle` хранит вершины и нормаль в
системных `double`-координатах, материал, тело, кадр и индекс треугольника.

### 2.2. `StaticContactNarrowphase`

```java
StaticContactNarrowphase narrowphase =
        new StaticContactNarrowphase(query, materialRegistry);
ContactManifold manifold = narrowphase.manifold(body, timeSeconds);
```

Манифолд строится в кадре тела: позиция и нормаль каждой точки — это
`body.frame()`-координаты, а не системные. Это сохраняет локальные метры на
удалении планеты и совпадает с системой координат `KinematicState`.

Поддерживаются прокси:

- `CollisionProxy.Sphere` — ближайшая точка; дубликаты соседних треугольников
  с одинаковой нормалью схлопываются в самый глубокий контакт, а контакты с
  разными нормалями (угол, стык стен) сохраняются;
- `CollisionProxy.Capsule` — ближайшая пара между отрезком оси Y и
  треугольником; капсула на плоскости даёт контакт в точке поверхности;
- `CollisionProxy.Box` — углы бокса, проецирующиеся внутрь треугольника, плюс
  вершины треугольника, попавшие внутрь бокса (важно для ступенек и углов).

`ConvexHull` обрабатывается через GJK/EPA (`ConvexContact`) и даёт один
контакт на треугольник; подробности — в
[`convex-contact.md`](convex-contact.md). Вырожденная оболочка не бросает
исключение и использует явный плоскостной fallback. Дубликаты соседних
треугольников удаляются по позиции и нормали, манифолд ограничен 16 точками.

### 2.3. `ContactMaterial`

```java
ContactMaterial material = ContactMaterial.combine(bodyMaterial, surfaceMaterial);
```

- трение: `sqrt(frictionBody * frictionSurface)`;
- восстановление: `max(restitutionBody, restitutionSurface)`.

Обе величины берутся из `MaterialDef` через `MaterialRegistry`: материал тела —
`RigidBody.materialId()`, материал поверхности — `CollisionTriangle.materialId()`.
Прозрачность и шероховатость в контакт не входят.

### 2.4. `ContactSolver`

```java
solver.solve(body, manifold, dt, gravity); // меняет только скорости
body.integrate(dt);                        // затем двигает тело
```

Решатель:

1. добавляет `gravity * dt` к линейной скорости;
2. для каждой точки считает эффективную массу с учётом диагонального тензора
   инерции, повёрнутого ориентацией тела;
3. выполняет несколько итераций нормальных импульсов с накоплением и
   ограничением `Jn >= 0`;
4. применяет восстановление только выше порога
   `DEFAULT_RESTITUTION_THRESHOLD` (0.5 м/с), чтобы покоящееся тело не дрожало;
5. добавляет позиционную коррекцию Баумгарте
   `beta/dt * max(penetration - slop, 0)` с `beta = 0.2` и `slop = 0.005 м`;
6. решает кулоновское трение в касательном базисе с ограничением
   `|Jt| <= friction * Jn`.

Импульсы применяются к линейной и угловой скорости; положение меняет только
последующий `RigidBody.integrate`. Порядок «манифолд → solve → integrate»
сохраняет устойчивость и не внедряет тело глубже поверхности.

## 3. Тесты

`engine-world`:

```
mvn -B -pl engine-world test -Dtest='StaticContactNarrowphaseTest,StaticContactBenchmarkTest,WorldCollisionQueryTriangleTest'
```

- `StaticContactNarrowphaseTest` (8 тестов): сфера на плоскости (глубина,
  нормаль, материал, тело), четыре опоры бокса, капсула на ступеньке, капсула
  перед вертикальной ступенькой, бокс перед стеной, устойчивость на наклоне
  30°, трение/восстановление из `MaterialDef`, детерминизм повторного прогона.
- `WorldCollisionQueryTriangleTest` (3 теста): перечисление меш-треугольников,
  исключение тела, игнорирование аналитических источников, сортировка по
  индексу, пустой AABB.
- `StaticContactBenchmarkTest`: 1000 тел (сфера/бокс/капсула) на статической
  сетке 12×12, 60 шагов по 1/60 с.

Полный набор `engine-world` на ветке E7.19: **564 теста, 0 падений**; новые
тесты входят в общий прогон. Актуальные полные счётчики — в
`docs/engine/status.md`.

## 4. Benchmark

```
E7.5a static contact benchmark: bodies=1000 steps=60 totalMs=379.8
  avgStepMs=6.330 perBodyUs=6.330 avgContacts=1040.4 maxContacts=1775 chunks=1
```

Порогов времени в тесте нет: значения зависят от машины и JIT. Проверяется,
что сцена строится, контакты находятся, состояние остаётся конечным, а
метрики печатаются в stdout как в E7.4.

Сборка и профильные тесты:

```
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 mvn -B clean install -DskipTests
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 mvn -B -pl engine-world clean test
```

## 5. Kinematic sweep-and-slide (E7.5b, #275)

`KinematicSweepSlide` двигает тело непрерывным запросом
`WorldCollisionQuery.sphereCast`, а не телепортирует его на конец шага.
Поэтому быстрое тело останавливается на тонкой стене, а не проходит сквозь
неё. Контакты возвращаются в кадре тела и совместимы с `ContactPoint` E7.5a.

```java
KinematicSweepSlide resolver = new KinematicSweepSlide(query);
SweepSlideResult result = resolver.move(body, displacement, timeSeconds);
// result.position() уже записан в body; result.remainingDisplacement() —
// часть запроса, которую съел упор.
```

Алгоритм одного вызова:

1. тело выталкивается из начального перекрытия по `overlapSphere` с зазором
   `skin` (по умолчанию 1 мм);
2. оставшееся смещение разбивается на непрерывные sweep-итерации; при
   попадании тело останавливается за `skin` до поверхности;
3. нормальная составляющая остатка отбрасывается — тело скользит вдоль
   стены или склона;
4. если упор круче `maxSlopeDegrees()` (по умолчанию 46°), выполняется
   попытка шага: подъём на `stepHeightMeters()` (0.35 м), смещение вперёд над
   кромкой и опускание. Шаг принимается только при пологой опоре и не
   поднимает тело выше лимита;
5. цикл повторяется до `maxSlides()` (8) или исчерпания смещения.

Капсула аппроксимируется сферами вдоль локальной оси Y с шагом не больше
радиуса; число сегментов вычисляется как `ceil(2 * halfHeight / radius)` без
верхнего ограничения, поэтому длинная тонкая капсула не оставляет промежутков
между сэмплами. Сфера — один сэмпл. Это переиспользует
точный sphere-vs-mesh narrowphase E7.4 и не добавляет новый код в сервис
запросов. При шаге вперёд тело может продвинуться не меньше чем на радиус
капсулы, чтобы нижняя сфера оказалась над кромкой; это ограниченный
kinematic step, а не телепорт через произвольную геометрию.

`SweepSlideResult` содержит начальную/конечную позицию, фактическое и
остаточное смещение, счётчики `sweepCount`/`slideCount`/`depenetrationPasses`,
флаги `stepped`/`grounded` и список `SweepSlideContact`. Метод меняет только
позицию через `RigidBody.setLocalPosition`; линейная и угловая скорости
сохраняются, поэтому обнуление скорости при упоре — решение вызывающей
стороны.

### 5.1. Тесты и benchmark

```
mvn -B -pl engine-world test   -Dtest='KinematicSweepSlideTest,KinematicSweepSlideBenchmarkTest'
```

- `KinematicSweepSlideTest` (8 тестов): свободное движение, скольжение
  капсулы вдоль стены, быстрое тело без туннелирования (сфера и капсула),
  длинная тонкая капсула (`halfHeight=10`, `radius=0.1`) против узкой стены,
  шаг на низкую ступеньку и отказ на высокой, склон 30°, детерминизм
  повторного прогона.
- `KinematicSweepSlideBenchmarkTest`: 1000 тел (сфера/капсула) на
  статической сетке 12×12, 60 шагов по 1/60 с.

Пример метрик на текущей машине:

```
E7.5b sweep-and-slide benchmark: bodies=1000 steps=60 totalMs=18892.6
  avgStepMs=314.876 perBodyUs=314.876 sweeps=120000 slides=60000
  contacts=60000 stepped=0 chunks=1
```

Порогов времени нет: значения зависят от машины и JIT. Проверяется, что
сцена строится, каждый шаг выполняет непрерывные запросы, контакты
находятся, состояние остаётся конечным, а метрики печатаются в stdout.

## 6. Ограничения и что осталось

- Дискретный `StaticContactNarrowphase` сам по себе по-прежнему может
  протуннелировать быстрое тело; для перемещения нужно использовать
  `KinematicSweepSlide` или CCD E6.8.
- `KinematicSweepSlide` в E7.5b поддерживает `Sphere` и `Capsule`; box/hull
  sweep выделен в отдельную задачу E7.20 (#341) и в этой ветке ещё не
  включён.
- `WorldCollisionQuery.sphereCast` не принимает `excludeBodyId`, поэтому
  собственный меш тела должен жить в другом экземпляре query или не быть
  зарегистрированным.
- `ConvexHull` участвует в статическом narrowphase, но только в паре с
  треугольниками мира; столкновения двух динамических оболочек остаются
  задачей будущего парного решателя.
- Статические SDF, `VoxelVolume` и `BrickMapOctree` не перечисляются как
  треугольники: для них нужен отдельный narrowphase по знаковому расстоянию.
  Сейчас контакт строится только по `MESH`-источникам.
- Нет warm starting, спящих островов и многоконтактного решателя для пар
  «тело–тело»: решатель обрабатывает только пары «тело–статика».
- Нет paging/HLOD: задача сознательно ограничена статическими контактами.
- `ContactSolver` не учитывает кориолисовы/центробежные члены неинерциальных
  кадров; гравитация передаётся вызывающей стороной в кадре тела.
