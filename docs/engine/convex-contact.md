# E7.19: static contact support for convex hull

- Статус: реализовано (#340), Gitea issue #141.
- База: superproject `gl46` `6c8dda3`; submodule `engine-world` `ljwgl-migration`
  `49849be` + ветка `agent/340-convex-static-contact` (`dc96655`).
- Пакет: `com.xamlo.engine.world.physics` в `engine-world`.
- Дата: 2026-12-08.

## 1. Назначение

`StaticContactNarrowphase` E7.5a умел строить контакты только для сферы,
капсулы и бокса; `CollisionProxy.ConvexHull` отвергался
`UnsupportedOperationException`. E7.19 закрывает этот пробел: выпуклая
оболочка участвует в том же манифолде, использует те же материалы и тот же
`ContactSolver`, а остальные прокси не меняют поведение.

```
ConvexShape (support mapping)
 ├─ ofPoints(double[])       → выпуклая оболочка без триангуляции
 ├─ ofTriangle(a, b, c)      → треугольник мира
 ├─ ofBox(center, half)      → аналитический бокс
 └─ ofSphere(center, radius) → аналитическая сфера

ConvexContact
 ├─ GJK  → пересекаются ли формы и ближайшая точка разности Минковского
 └─ EPA  → нормаль, глубина и точки контакта при проникновении

StaticContactNarrowphase
 └─ ConvexHull vs CollisionTriangle → ContactPoint в кадре тела
      ↓
ContactManifold / ContactMaterial / ContactSolver
```

## 2. Публичный контракт

### 2.1. `ConvexShape`

`ConvexShape` — интерфейс функции опоры (`support mapping`). Формы задаются
в одной системе координат; преобразования кадров выполняет вызывающая
сторона. Фабрики копируют входные данные.

```java
ConvexShape hull = ConvexShape.ofPoints(new double[] {
        -0.5, -0.5, -0.5,  0.5, -0.5, -0.5, /* ... */
});
ConvexShape triangle = ConvexShape.ofTriangle(a, b, c);
```

Фабрики: `ofPoints`, `ofTriangle`, `ofBox`, `ofSphere`. Точечная оболочка
не триангулируется: для GJK/EPA достаточно вершин, поэтому форма не зависит
от топологии и остаётся дешёвой для оболочек с небольшим числом опорных
точек.

### 2.2. `ConvexContact`

```java
ConvexContact.Result result = ConvexContact.between(hull, triangle);
if (result != null) {
    Vector3d pointOnHull = result.pointOnA();
    Vector3d pointOnSurface = result.pointOnB();
    Vector3d normal = result.normal();       // от B к A
    double depth = result.penetration();      // > 0
}
```

- `between` возвращает `null`, если формы не пересекаются или EPA не смог
  построить тетраэдр для вырожденной геометрии.
- Нормаль направлена от `B` к `A` и совпадает с направлением выталкивания
  `A` из `B`.
- Обе точки контакта заданы в системе координат форм.
- Алгоритм детерминирован и ограничен 64 итерациями GJK/EPA.

### 2.3. `StaticContactNarrowphase`

Для `CollisionProxy.ConvexHull`:

1. точки оболочки преобразуются в оси тела существующим поворотом
   ориентации;
2. каждый треугольник мира из `WorldCollisionQuery.trianglesInBounds`
   рассматривается как `ConvexShape.ofTriangle`;
3. `ConvexContact.between` даёт точку на поверхности, нормаль и глубину;
4. `ContactPoint` строится через тот же `ContactMaterial.combine`, что и для
   сферы/бокса/капсулы;
5. дубликаты соседних треугольников удаляются общим `deduplicate`, манифолд
   ограничен `maxContacts` (по умолчанию 16).

Вырожденная оболочка (точка, отрезок или плоский набор вершин) не бросает
исключение. Если EPA не может построить объёмный тетраэдр, narrowphase
применяет плоскостной fallback: ориентирует нормаль треугольника к центру
оболочки и использует самую глубокую вершину относительно плоскости. Для
плоской оболочки без пересечения объёма контакт не создаётся.

### 2.4. Материал и трение

Смешивание не изменилось:

- трение: `sqrt(frictionBody * frictionSurface)`;
- восстановление: `max(restitutionBody, restitutionSurface)`.

Материал тела берётся из `RigidBody.materialId()`, материал поверхности — из
`CollisionTriangle.materialId()`.

## 3. Тесты

```
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 \
  mvn -B -pl engine-world test \
  -Dtest='ConvexContactTest,StaticContactNarrowphaseTest,ConvexContactBenchmarkTest'
```

- `ConvexContactTest` (5 тестов): hull-vs-box, hull-vs-sphere, hull-vs-hull,
  разделённые формы, повёрнутая оболочка с конечной нормалью.
- `StaticContactNarrowphaseTest` (+2 теста): оболочка на плоскости с глубиной,
  нормалью, материалом и источником; вырожденная плоская оболочка не бросает
  исключение и не даёт NaN.
- `ConvexContactBenchmarkTest`: 1000 оболочек на статической сетке 12×12,
  60 шагов по 1/60 с.

Полный `engine-world` на ветке: **564 теста, 0 падений**.

## 4. Benchmark

```
E7.19 convex contact benchmark: bodies=1000 steps=60 totalMs=1124.3
  avgStepMs=18.738 perBodyUs=18.738 avgContacts=685.5 maxContacts=1126 chunks=1
```

Порогов времени в тесте нет: значения зависят от машины и JIT. Проверяется,
что сцена строится, контакты находятся, состояние остаётся конечным, а
метрики печатаются в stdout как в E7.4/E7.5a.

## 5. Ограничения и follow-up

- GJK/EPA работает в текущей позе; это по-прежнему дискретный narrowphase,
  а не sweep. Для быстрых тел нужен `KinematicSweepSlide` или CCD E6.8.
- Манифолд строится по одному контакту на треугольник; для больших
  триангулированных поверхностей число точек ограничено `maxContacts`.
- Многотельные контакты (hull-hull как два динамических тела) не входят в
  `StaticContactNarrowphase`: решатель E7.5 обрабатывает только пары
  «тело–статика». `ConvexContact` уже готов к повторному использованию в
  будущем парном решателе.
- Warm starting, спящие острова и многоконтактные солверы остаются вне
  задачи.
- SDF, `VoxelVolume` и `BrickMapOctree` не перечисляются как треугольники;
  для них нужен отдельный narrowphase по знаковому расстоянию.
