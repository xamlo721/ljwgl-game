# E7.4: unified collision query service

- Статус: реализовано, Redmine #227 (umbrella E7 #224); contact resolution/sweep — отдельная задача #228.
- База: superproject `gl46`, submodule `engine-world` `ljwgl-migration`.
- Пакет: `com.xamlo.engine.world.collision` в `engine-world`.
- Дата: 2026-12-06.

## 1. Назначение

До E7.4 у мира были отдельные `TriangleBvh`, `SolidField`, `CollisionMesh`,
`VoxelVolume` и `BrickMapOctree`, но не было общей точки, которая отвечает на
вопросы «куда попал луч», «докуда можно двигать сферу» и «что пересекает
сферу» одинаково для планеты, станции и корабля. `WorldCollisionQuery` —
headless-сервис, который сводит эти источники в один набор и выполняет
broadphase по чанкам/кадрам, а narrowphase — по BVH или SDF.

Сервис намеренно не содержит GL/LWJGL, игровых понятий, разрешения контактов,
интегратора и sweep-логики. Это слой запросов (query), поверх которого E7.5
(Redmine #228) строит контакты.

```
WorldCollisionQuery
 ├─ Broadphase: разреженная сетка системных double-координат
 │    ├─ чанки VoxelVolume
 │    ├─ кирпичи BrickMapOctree
 │    └─ границы меша / поля / аналитического примитива
 └─ Narrowphase
      ├─ MeshCollider      → TriangleBvh.ray + TriangleMeshSdf
      ├─ SolidFieldCollider → SolidField + MaterialField
      ├─ VolumeCollider     → VoxelVolume.solidField()/materialField()
      ├─ OctreeCollider     → BrickMapOctree
      ├─ SphereCollider     → точная аналитика
      └─ BoxCollider        → точная аналитика
```

## 2. Публичный контракт

| Тип | Назначение |
|---|---|
| `WorldCollisionQuery` | сервис регистрации источников и запросов |
| `CollisionSource` | зарегистрированный источник: тело, кадр, локальные границы |
| `CollisionSourceKind` | `MESH`, `SOLID_FIELD`, `VOLUME`, `OCTREE`, `SPHERE`, `BOX` |
| `CollisionHit` | hit/miss, distance, point, normal, materialId, bodyId, frame, локальные точка/нормаль |
| `CollisionQueryStats` | метрики последнего запроса |

### 2.1. Регистрация

```java
WorldCollisionQuery query = new WorldCollisionQuery(frameGraph);
query.addMesh(bodyId, frame, collisionMesh);              // float-меш E6.3
query.addSolidField(bodyId, frame, solidField, materials); // SDF-поле
query.addVolume(bodyId, voxelVolume);                      // Planet/Station/Ship
query.addOctree(bodyId, frame, brickMapOctree);
query.addSphere(bodyId, frame, localCenter, radius, materialId);
query.addBox(bodyId, frame, new Bounds3d(...), materialId);
```

Все методы возвращают `CollisionSource`; источник удаляется через
`remove(source)`, `remove(bodyId)` или `clear()`. Кадр каждого источника должен
принадлежать переданному `FrameGraph` — сервис вычисляет позы через
`FrameGraph.pose`, а не хранит собственную копию трансформации.

### 2.2. Запросы

```java
CollisionHit raycast(Vector3dc worldOrigin, Vector3dc direction, double maxDistance);
CollisionHit raycast(Frame frame, Vector3dc localOrigin, Vector3dc localDir, double maxDistance);

CollisionHit sphereCast(Vector3dc worldOrigin, double radius, Vector3dc direction, double maxDistance);
CollisionHit sphereCast(Frame frame, Vector3dc localOrigin, double radius, Vector3dc localDir, double maxDistance);

List<CollisionHit> overlapSphere(Vector3dc worldCenter, double radius);
boolean intersectsSphere(Vector3dc worldCenter, double radius);
```

Направление нормализуется внутри; `maxDistance` и `radius` обязаны быть
конечными и неотрицательными. Для `sphereCast` `maxDistance` — перемещение
центра сферы, а не радиус.

### 2.3. Смысл результата

| Операция | `distance` | Где `point` |
|---|---|---|
| `raycast` | путь вдоль луча до первой поверхности (`0`, если начало внутри материала) | точка контакта (ближайшая поверхность при старте внутри) |
| `sphereCast` | путь центра сферы до первого касания (`0`, если сфера уже пересекает материал) | ближайшая точка поверхности в момент касания |
| `overlapSphere` | знаковое расстояние от центра запроса до поверхности; отрицательное внутри материала | ближайшая точка поверхности |

`normal` — единичная нормаль поверхности в системных координатах,
`materialId` — материал поверхности, `bodyId` — тело-источник. Для промаха
`hit() == false`, `distance == +Infinity`, `bodyId == null`, `frame == null`.

`CollisionHit` одновременно хранит системные `point()`/`normal()` (в `double`)
и локальные `localPoint()`/`localNormal()` в кадре источника. Аксессоры
возвращают копии векторов, поэтому результат можно безопасно передавать между
потребителями.

## 3. Broadphase

Геометрия источника разбивается на широкофазные ячейки:

- `VoxelVolume` — по `chunkKeys()`/`chunkBounds()`;
- `BrickMapOctree` — по `brickKeys()`/`brickBounds()`;
- меш, `SolidField` и аналитические примитивы — одной ячейкой `localBounds()`.

Дополнительно **всегда** добавляется корневой/union AABB источника
(`broadphaseBounds()`). Это принципиально для `BrickMapOctree` и воксельных
томов: UNIFORM-узлы не имеют MIXED-кирпичей, поэтому без общего AABB они
пропадали бы из broadphase, как только в томе появлялся хотя бы один
MIXED-кирпич. Теперь UNIFORM- и MIXED-области видны одновременно.

Каждая ячейка переводится в системный AABB (восемь углов через позу кадра) и
кладётся в разреженную равномерную сетку с ячейкой `DEFAULT_CELL_SIZE_METERS`
(256 м) или явно заданным размером. Чанк, разросшийся на слишком много ячеек,
выносится в список `oversized` и проверяется всегда; это защищает от планет
масштаба километров.

- Луч обходит сетку по алгоритму Amanatides–Woo и собирает только затронутые
  источники.
- `sphereCast` и `overlapSphere` собирают ячейки из AABB капсулы/сферы.
- Перед narrowphase кандидат дополнительно проверяется на пересечение своего
  системного AABB с запросом.

Смена времени (`setTime`) или состава источников помечает индекс устаревшим;
перестройка выполняется лениво при следующем запросе. `lastStats()` показывает,
сколько источников и чанков дошло до narrowphase и сколько ячеек прошёл
broadphase.

## 4. Narrowphase

### 4.1. Меши

`MeshCollider` строит `TriangleBvh` и `TriangleMeshSdf` один раз при
регистрации. `raycast` использует `TriangleBvh.ray` (нормаль треугольника
разворачивается навстречу лучу), а `sphereCast`/`overlap` — точное знаковое
расстояние `TriangleMeshSdf` и его градиент. Поэтому сфера внутри замкнутого
меша даёт отрицательное расстояние, а не «расстояние до стенки».

`CollisionMesh` (вершины во `float`) конвертируется в `TriangleMesh`
(`double`) при регистрации; материалы сохраняются на треугольник и попадают в
`CollisionHit.materialId()`.

### 4.2. SDF и воксельные тома

`SolidFieldCollider`, `VolumeCollider` и `OctreeCollider` выполняют
sphere tracing по знаковому расстоянию. Нормаль берётся из
`SolidField.gradient`, материал — из `MaterialField.materialIdAt` (для
`BrickMapOctree` оба интерфейса реализует сам октодерево). Для `sphereCast`
расстояние уменьшается на радиус сферы; для `overlap` проверяется
`distance <= radius`.

### 4.3. Аналитические примитивы

`SphereCollider` и `BoxCollider` дают точные формулы для луча, ближайшей точки
и нормали. Они используются в тестах как эталон согласованности и как дешёвые
прокси для динамики/препятствий без меша.

## 5. Двойное начало координат и локальные кадры

Все запросы принимаются в системных `double`-координатах. Для каждого
кандидата системный луч/сфера переводятся в локальный кадр источника
(`FramePose.toLocal` с вычитанием в `double`), narrowphase работает в
локальных координатах, а результат переводится обратно. Это сохраняет
локальные метры на удалении 10⁹ м: тест
`doubleOriginKeepsLocalPrecisionAtPlanetScale` проверяет попадание с точностью
1e-6 м при начале координат планеты `(1e9, -1e9, 1e9)`.

Перегрузки с параметром `Frame` позволяют задавать запрос сразу в локальной
системе корабля или станции, не собирая системные координаты вручную.

## 6. Согласованность raycast / sphereCast / overlap

Для всех источников действует одно правило: `sphereCast` с `radius == 0`
совпадает с `raycast` по расстоянию и нормали, а при увеличении радиуса
расстояние уменьшается ровно на радиус при лобовом касании. `overlapSphere`
возвращает те же поверхности, что и `sphereCast` при `maxDistance == 0`.

Если начало запроса уже находится внутри материала, обе операции сообщают
попадание на расстоянии `0`, а `point`/`normal` берутся из ближайшей точки
поверхности. Это единое правило для аналитических сфер и боксов, мешей и
SDF/октодерева: `raycast` больше не уходит к выходной поверхности меша при
старте внутри, а `sphereCast(radius = 0)` даёт тот же результат.

Тесты `sphereCastMatchesRaycastAtZeroRadiusAndSubtractsRadius`,
`overlapSphereDetectsOutsideContactAndInsideMaterial`,
`sphereCastZeroRadiusMatchesRaycastInsideMaterial` и
`sphereCastZeroRadiusMatchesRaycastInsideMesh` фиксируют это поведение.

`CollisionHit` валидирует контракт расстояния: для `hit == true` расстояние
обязано быть конечным (допускается отрицательное значение для `overlapSphere`
внутри материала), для `hit == false` — строго `+Infinity`. `NaN` и любая
другая бесконечность отвергаются.

## 7. Проверки и benchmark

Тесты `engine-world`:

```
mvn -B -pl engine-world test -Dtest='WorldCollisionQueryTest,WorldCollisionQueryBenchmarkTest'
```

`WorldCollisionQueryTest` (16 тестов): аналитические сфера и бокс, hit/miss,
нормаль/материал/bodyId, `double`-origin на 10⁹ м, локальный кадр, меш,
воксельный том, октодерево, единый сервис для планеты/станции/корабля,
инвалидация broadphase, валидация `CollisionHit` и regression-тест смеси
UNIFORM+MIXED для `raycast`, `sphereCast` и `overlapSphere`.

Benchmark `WorldCollisionQueryBenchmarkTest` — кубическая решётка боксов,
2 000 лучей на размер (с прогревом), размер ячейки 15 м:

```
E7.4 collision query benchmark (chunks, avg_us, candidates, hits)
  chunks=  64 avg=   6.10 us narrow=2.77 candidates=10.04 hits=2000
  chunks= 512 avg=   4.26 us narrow=3.02 candidates=15.64 hits=1776
  chunks=1728 avg=   4.21 us narrow=3.14 candidates=15.28 hits=1801
  chunks=4096 avg=   4.55 us narrow=3.47 candidates=17.31 hits=2000
```

При росте числа чанков с 64 до 4096 среднее время остаётся единицами
микросекунд, а в narrowphase попадает 3–4 источника вместо тысяч. Порогов
времени в тесте нет намеренно: значения зависят от машины и JIT; проверяется
сам факт пространственного отсечения.

Полная сборка и профильные тесты модуля:

```
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 mvn -B clean install -DskipTests
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 mvn -B -pl engine-world clean test
```

## 8. Ограничения и что осталось

- Разрешение контактов, импульсы, трение и sweep-интеграция — не входят в
  задачу и реализуются в E7.5 (#228).
- `overlapSphere` возвращает не более одного попадания на источник
  (ближайшую поверхность). Перечисление всех чанков одного тела оставлено
  потребителю и будущей физике контактов.
- Broadphase использует AABB вращающихся кадров; для сильно вытянутых
  повёрнутых мешей ячейки консервативны. Это осознанный компромисс: точность
  narrowphase не страдает, растёт только число кандидатов.
- Меши должны быть манифолдными для корректного знака `TriangleMeshSdf`;
  это существующее требование E6.6, а не новое ограничение E7.4.
- Все операции выполняются на одном симуляционном потоке; сервис не
  потокобезопасен, как и источники E6.

## 9. Высотные запросы (E7.20, #341)

```java
HeightHit hit = query.heightAt(origin, up, maxDistance);
```

`heightAt` — это `raycast` лучом `-up` с готовым результатом высоты:
`distance` — путь вниз, `height = -distance`, для промаха
`distance = +∞`, `height = -∞`. Перегрузка с `Frame` принимает локальные
координаты, а `heightQuery(List, up, maxDistance)` выполняет пакет с
сохранением порядка и без повторной перестройки broadphase.

`HeightHit` повторяет поля `CollisionHit` (системные и локальные точка и
нормаль, материал, тело, кадр, треугольник) и дополнительно хранит знаковую
высоту. Тесты `HeightQueryTest` покрывают аналитику, меш, тайл планеты,
пакетный запрос и локальный кадр. Детали box/hull sweep — в
[`height-sweep.md`](height-sweep.md).
