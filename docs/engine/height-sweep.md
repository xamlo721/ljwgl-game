# E7.20: height query and box/hull kinematic sweep

- Статус: реализовано (#341), Gitea issue #142.
- База: superproject `gl46` `6c8dda3`; submodule `engine-world` `ljwgl-migration`
  `49849be` + ветка `agent/341-height-sweep` (`d78381e`).
- Пакеты: `com.xamlo.engine.world.collision` и
  `com.xamlo.engine.world.physics` в `engine-world`.
- Дата: 2026-12-08.

## 1. Назначение

`WorldCollisionQuery` E7.4 отвечал на `raycast`, `sphereCast` и
`overlapSphere`, но не давал готовой высоты поверхности под точкой.
`KinematicSweepSlide` E7.5b двигал только сферу и капсулу. E7.20 добавляет:

- `heightAt` и пакетный `heightQuery` для посадки, техники и размещения
  объектов на тайле планеты;
- sweep-and-slide для `Box` и `ConvexHull` с теми же шагами, склонами,
  материалом и anti-tunneling, что и для сферы/капсулы.

## 2. Высотный запрос

```java
HeightHit hit = query.heightAt(origin, up, maxDistance);
if (hit.hit()) {
    double height = hit.height();       // знаковая высота вдоль up
    Vector3d point = hit.point();       // поверхность в системных координатах
    int material = hit.materialId();
}
```

- Запрос эквивалентен `raycast(origin, -up, maxDistance)`: поверхность ищется
  ниже стартовой точки. `up` нормализуется внутри.
- `distance` — путь луча вниз, `height = -distance`. Для промаха
  `distance = +∞`, `height = -∞`.
- `HeightHit` хранит системные и локальные точку/нормаль, материал, тело,
  кадр и индекс треугольника, как `CollisionHit`.
- Перегрузка `heightAt(Frame, localOrigin, localUp, maxDistance)` принимает
  координаты в локальном кадре.
- `heightQuery(List<Vector3dc> origins, up, maxDistance)` сохраняет порядок
  входных точек и не перестраивает broadphase между запросами.

Тесты `HeightQueryTest` покрывают аналитическую сферу, плоский меш, тайл
планеты с переменной высотой, пакетный запрос с промахом и локальный кадр.

## 3. Box/hull sweep-and-slide

`KinematicSweepSlide` сохраняет прежний контракт:

```java
KinematicSweepSlide resolver =
        new KinematicSweepSlide(query, materialRegistry); // реестр опционален
SweepSlideResult result = resolver.move(body, displacement, timeSeconds);
```

### 3.1. Сэмплы формы

- `Sphere` — один сэмпл в центре;
- `Capsule` — сферы вдоль локальной оси Y с шагом не больше радиуса;
- `Box` — 8 углов и центр; радиус сэмпла равен `skinMeters`;
- `ConvexHull` — все вершины оболочки; радиус сэмпла равен `skinMeters`.

Сэмплы поворачиваются ориентацией тела один раз за вызов, поэтому
поступательное движение продолжает использовать точный raycast/sphereCast
E7.4. Для box/hull это точечный sweep по опорным точкам: луч из каждой
вершины не может протуннелировать стену, а набор углов покрывает опорные
точки выпуклой формы. Ненулевой радиус `skin` не даёт стартовать ровно на
поверхности и застревать в собственной опоре.

### 3.2. Шаг и склон

Алгоритм не изменился: нормальная составляющая остатка отбрасывается,
слишком крутой упор пытается превратиться в ступеньку, подъём ограничен
`stepHeightMeters`, а посадка принимается только при нормали положе
`maxSlopeDegrees`. Для box/hull дальность forward-пробы учитывает размер
формы (максимальное расстояние сэмпла от центра), иначе низкая ступенька не
прокрывалась бы за один кадр.

### 3.3. Материал и трение

`SweepSlideContact` теперь содержит:

- `bodyMaterialId`, `surfaceMaterialId`;
- `material` — `ContactMaterial.combine` из реестра, переданного в
  конструктор resolver.

Без реестра материал нейтральный (`friction = 0`, `restitution = 0`), но
идентификаторы поверхности и тела всё равно заполняются из `CollisionHit`.
Это сохраняет обратную совместимость конструкторов `KinematicSweepSlide`.

### 3.4. Anti-tunneling

Каждый сэмпл выполняет непрерывный запрос на полную длину остатка шага.
Поэтому быстрое тело останавливается на тонкой стене, а не перепрыгивает
её. `remainingDisplacement` показывает часть запроса, которую съел упор.

## 4. Тесты

```
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 \
  mvn -B -pl engine-world test \
  -Dtest='HeightQueryTest,BoxHullSweepTest,BoxHullSweepBenchmarkTest'
```

- `HeightQueryTest` (5 тестов): аналитика, меш, тайл планеты, пакетный
  запрос, локальный кадр.
- `BoxHullSweepTest` (7 тестов): бокс вдоль стены, быстрое тело без
  туннелирования (box и hull), низкая/высокая ступенька, склон 30°,
  материал/трение, покой оболочки на плоскости.
- `BoxHullSweepBenchmarkTest`: 1000 тел (box/hull) на статической сетке
  12×12, 60 шагов по 1/60 с.

Полный `engine-world` на ветке: **569 тестов, 0 падений**.

## 5. Benchmark

```
E7.20 box/hull sweep benchmark: bodies=1000 steps=60 totalMs=46511.2
  avgStepMs=775.187 perBodyUs=775.187 sweeps=120000 slides=60000
  contacts=60000 stepped=0 chunks=1
```

Порогов времени в тесте нет: значения зависят от машины и JIT. Проверяется,
что сцена строится, каждый шаг выполняет непрерывные запросы, контакты
находятся, состояние остаётся конечным, а метрики печатаются в stdout.

## 6. Ограничения и follow-up

- Box/hull sweep — поступательный: ориентация за вызов не меняется.
  Вращательный sweep (angular CCD) остаётся отдельной задачей.
- Опорные точки box/hull — вершины, а не полный convex cast. Для тонких
  препятствий, целиком лежащих между вершинами, возможен пропуск; на
  практике стены, полы и ступени представлены треугольниками, которые
  пересекает хотя бы одна вершина.
- `heightAt` не ищет поверхность выше стартовой точки; вызывающая сторона
  обязана начинать над геометрией.
- `heightAt` работает по существующему raycast, поэтому для SDF/томов
  точность ограничена шагом марша и градиентом поля.
- Собственный меш тела по-прежнему не исключается из `sphereCast`/`raycast`:
  держите его в отдельном `WorldCollisionQuery`.
