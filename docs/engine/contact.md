# E7.5a: static contact narrowphase

- Статус: реализовано, Redmine #274 (декомпозиция E7.5 #228; sweep/CCD — #275).
- База: superproject `gl46`, submodule `engine-world` `ljwgl-migration` (`dd672524`).
- Пакеты: `com.xamlo.engine.world.collision` и
  `com.xamlo.engine.world.physics` в `engine-world`.
- Дата: 2026-12-07.

## 1. Назначение

E7.4 (#227) дал единый сервис запросов `WorldCollisionQuery`, но не умел
строить контакты. E7.5a добавляет статический narrowphase: для динамического
тела со сферическим, капсульным или боксовым прокси он находит точки касания
с треугольной геометрией мира, смешивает материалы и разрешает нормальные и
касательные импульсы.

Задача намеренно **не** включает kinematic sweep-and-slide и CCD — это E7.5b
(#275). Здесь тело не проталкивается сквозь статику: если за шаг оно
перемещается дальше своего размера, контакт может быть пропущен. Дискретный
контакт рассчитан на шаги, при которых смещение меньше характерного размера
тела.

```
WorldCollisionQuery (#227)
 ├─ broadphase: чанки/источники в системных double-координатах
 ├─ trianglesInBounds(worldBounds, excludeBodyId)   ← новый запрос E7.5a
 │    └─ TriangleBvh.overlapping(localBounds)       ← AABB-обход BVH
 └─ CollisionTriangle: вершины, нормаль, материал, тело, индекс

StaticContactNarrowphase
 ├─ Sphere   vs triangle → ближайшая точка
 ├─ Capsule  vs triangle → ближайшая пара «отрезок–треугольник»
 └─ Box      vs triangle → углы бокса + вершины треугольника внутри бокса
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

`ConvexHull` пока не поддерживается и отвергается
`UnsupportedOperationException`; это явное ограничение, а не молчаливый
пропуск. Дубликаты соседних треугольников удаляются по позиции и нормали,
манифолд ограничен 16 точками.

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

Полный набор `engine-world`: **477 тестов, 0 падений**; новые тесты
входят в общий прогон.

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

## 5. Ограничения и что осталось

- Нет sweep/CCD: быстрое тело может протуннелировать тонкую статику. Это
  E7.5b (#275); `SweptSphereCcd` E6.8 по-прежнему работает отдельно.
- `ConvexHull` не участвует в статическом narrowphase.
- Статические SDF, `VoxelVolume` и `BrickMapOctree` не перечисляются как
  треугольники: для них нужен отдельный narrowphase по знаковому расстоянию.
  Сейчас контакт строится только по `MESH`-источникам.
- Нет warm starting, спящих островов и многоконтактного решателя для пар
  «тело–тело»: решатель обрабатывает только пары «тело–статика».
- Нет paging/HLOD: задача сознательно ограничена статическими контактами.
- `ContactSolver` не учитывает кориолисовы/центробежные члены неинерциальных
  кадров; гравитация передаётся вызывающей стороной в кадре тела.
