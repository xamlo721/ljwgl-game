# E7.8: BrickMapOctree EMPTY/UNIFORM/MIXED

- Статус: реализовано, Redmine #231 (часть umbrella E7 #210).
- База: superproject `gl46`, submodule `engine-world` `ljwgl-migration`.
- Пакеты: `com.xamlo.engine.world.field.brick` и
  `com.xamlo.engine.world.volume` в `engine-world`.
- Дата: 2026-12-06.

## 1. Назначение

Плоский `SparseBrickGrid` из E6 хранит только окрестность поверхности, но не
умеет одним состоянием сказать «эта область целиком воздушная» или «эта
область целиком камень». Для планеты с радиусом в тысячи километров и для
больших станций/кораблей это означает либо перечисление огромного числа
пустых/однородных кирпичей, либо отсутствие быстрых range-запросов.

`BrickMapOctree` добавляет над сеткой иерархический индекс состояний:

```
MIXED
 ├─ EMPTY
 ├─ UNIFORM(stone)
 └─ MIXED
      ├─ UNIFORM(ore)
      └─ EMPTY
```

Октодерево **не является вторым хранилищем вокселей**. Единственные
воксельные данные — `SdfBrick` и `MaterialBrick` в `SparseBrickGrid`. Дерево
хранит:

- `EMPTY` — область целиком воздушная, кирпичей нет;
- `UNIFORM(materialId)` — область целиком заполнена одним материалом,
  кирпичей нет;
- `MIXED` — узел имеет восемь детей, либо является brick-листом и ссылается
  на кирпич в `SparseBrickGrid`.

Такое разделение сохраняет E6-контракты `SolidField`/`MaterialField` и не
ломает ни `SparseBrickGrid`, ни адаптеры `PlanetVolume`/`ConstructVolume`/
`ShipVolume`: они продолжают работать поверх плоской сетки, а новый
`BrickMapVolume` публикует brickmap через тот же `VoxelVolume`.

## 2. Геометрия и выравнивание

- Корень — куб в локальных координатах кадра.
- Лист совпадает по границам с кирпичом сетки:
  `side == brickSpan * 2^maxDepth`, `brickSpan == (brickSize - 1) * voxelSize`.
- Минимальная координата корня кратна `brickSpan`; ключ листа —
  `ChunkKey.cartesian(frame, 0, x, y, z)`.
- Поддерживаются только локальные декартовы чанки (`face == -1`,
  `level == 0`), как и в `SparseBrickGrid`.
- `maxDepth` ограничен `BrickMapOctree.MAX_DEPTH = 30`, потому что координаты
  листьев должны помещаться в `int`.

Конструктор проверяет кубичность, выравнивание и соответствие глубины
размеру кирпича. `brickBounds(key)` возвращает точные границы brick-листа.

## 3. API

Пакет `com.xamlo.engine.world.field.brick`:

| Тип/метод | Назначение |
|---|---|
| `BrickMapOctree(SparseBrickGrid, Bounds3d, int)` | построить индекс над сеткой |
| `State` | `EMPTY`, `UNIFORM`, `MIXED` |
| `Cell` | границы, состояние, материал, ключ brick-листа |
| `put(SdfBrick, MaterialBrick)` | каноническая вставка/замена кирпича |
| `remove(ChunkKey)` | очистить лист и вернуть удалённый SDF-кирпич |
| `build(Bounds3d, int)` | BUILD: заполнить область материалом |
| `cut(Bounds3d)` | CUT: очистить область |
| `query(Bounds3d)` | range-запрос максимальными терминальными ячейками |
| `queryLeaves(Bounds3d)` | range-запрос на уровне листьев |
| `materialVolume(int, Bounds3d)` | объём материала в области |
| `stateAt(ChunkKey)` / `stateAt(x, y, z)` | состояние листа |
| `brickKeys()` / `brickBounds(ChunkKey)` | фактические `MIXED`-кирпичи |
| `revision()` / `checksum()` | ревизия и канонический хеш |
| `collapses()` / `expansions()` | счётчики схлопывания/разворота |
| `nodeCount()` / `brickCount()` | размеры структуры |
| `indexMemoryFootprintBytes()` / `memoryFootprintBytes()` | оценка памяти |
| `validate()` | проверка инвариантов и соответствия сетке |

Класс реализует `SolidField` и `MaterialField`:

- `sampleSignedDistance`: `EMPTY → +narrowBand`, `UNIFORM → -narrowBand`,
  `MIXED`-лист → выборка кирпича;
- `materialIdAt`/`fraction`: `EMPTY → AIR`, `UNIFORM → materialId`,
  `MIXED`-лист → значения кирпича.

Насыщение расстояния у `EMPTY`/`UNIFORM` — осознанная канонизация: внутри
объёма важен знак, а поверхность всегда остаётся в `MIXED`-листе. Точная
величина SDF полностью однородного кирпича при схлопывании заменяется на
`±narrowBand`.

## 4. Операции и каноничность

### 4.1. put

1. Кирпич классифицируется: полностью положительный — `EMPTY`; полностью
   отрицательный с однослотовой палитрой материала — `UNIFORM(id)`; иначе —
   `MIXED`-brick.
2. `MIXED`-brick кладётся в `SparseBrickGrid`; `EMPTY`/`UNIFORM` удаляют
   возможный старый кирпич из сетки.
3. Путь от листа до корня канонизируется: если все восемь детей стали
   одинаковым терминальным состоянием, узел схлопывается.

Если кирпич вставляется внутрь схлопнутой `UNIFORM`/`EMPTY`-области, дерево
разворачивает только путь до нужного листа. Остальные семь поддеревьев
остаются крупными терминальными узлами.

### 4.2. remove

Лист становится `EMPTY`, его кирпич удаляется из сетки. Схлопывание вверх
выполняется тем же каноническим путём.

### 4.3. BUILD/CUT

`build(region, materialId)` и `cut(region)` обходят иерархию:

- область не пересекается с узлом — без изменений;
- узел целиком внутри области — узел заменяется на `UNIFORM`/`EMPTY`, все
  кирпичи под ним удаляются;
- частичное пересечение — рекурсия по детям; на границе области
  затрагивается целый лист (разрешение brick-сетки).

Пересечение считается только при положительном объёме: касание грани не
заполняет и не очищает соседний лист. Это важно для областей, выровненных
ровно по границе кирпича.

### 4.4. Канонические инварианты

- терминальный узел не имеет детей и brick-ключа;
- `MIXED`-brick всегда на максимальной глубине и присутствует в сетке;
- внутренний `MIXED` всегда имеет ровно восемь детей;
- нет `UNIFORM(AIR)` — воздух канонизируется в `EMPTY`;
- нет схлопываемого внутреннего узла;
- набор `MIXED`-кирпичей дерева совпадает с `grid.keys()`.

`validate()` проверяет всё перечисленное и используется в тестах.

## 5. Range-запросы

`query(region)` возвращает **терминальные** ячейки, пересекающие область по
положительному объёму:

- `EMPTY`/`UNIFORM`-область, целиком попавшая в запрос, возвращается одной
  крупной ячейкой;
- если запрос рассекает схлопнутую область, она делится по иерархии до
  ячеек, целиком попавших в запрос;
- на границе может вернуться целый лист;
- внутренние `MIXED`-узлы раскрываются, поэтому `Cell.brickKey()` у
  `MIXED`-ячейки всегда задан.

`queryLeaves(region)` — тот же запрос, но каждая ячейка совпадает по размеру
с кирпичом. Он удобен для сверки с brute-force и для точного перечисления
листьев.

`materialVolume(materialId, region)`:

- для `EMPTY`/`UNIFORM` объём точный (пересечение AABB);
- для `MIXED`-кирпичей используется квадратура по центрам воксельных
  интервалов, поэтому значение приблизительное;
- `MaterialRegistry.AIR` включает воздух, в том числе `EMPTY`-области.

## 6. Ревизия и хеш

- `revision()` — монотонный счётчик структурных правок. `put` увеличивает
  ревизию всегда, как `SparseBrickGrid.put`; `remove` увеличивает её только
  при реальном изменении; no-op `build`/`cut` (та же область уже в том же
  состоянии) ревизию не увеличивают.
- `checksum()` — 64-битный FNV-1a хеш канонической структуры. Для
  brick-листьев смешиваются `SdfBrick.contentHash()` и
  `MaterialBrick.contentHash()`.
- Хеш не зависит от порядка вставки: одинаковое логическое состояние даёт
  одинаковый `checksum` независимо от последовательности операций.
- `BrickMapVolume.revision()` публикует пару как
  `VolumeRevision(revision, checksum)`, совместимую с E6-ревизиями
  `SparseBrickGrid`/`StaticBody`.

## 7. Интеграция с VoxelVolume

`BrickMapVolume` — тонкий адаптер `VoxelVolume` поверх `BrickMapOctree`:

```java
BrickMapVolume volume = BrickMapVolume.of(
        VolumeId.of(42L), VolumeType.PLANET, frame, octree);
```

- `solidField()`/`materialField()` возвращают сам октодерево;
- `chunkKeys()` перечисляет только `MIXED`-кирпичи;
- `chunkBounds(key)` возвращает точные границы кирпича;
- `localBounds()` — куб корня;
- `revision()` — `VolumeRevision` из `revision()`/`checksum()`.

Один и тот же адаптер с `VolumeType.PLANET`, `STATION` или `SHIP`
представляет планету, станцию и корабль. Существующие `PlanetVolume`,
`ConstructVolume` и `ShipVolume` не изменены: их можно перевести на brickmap
отдельным follow-up без ломки текущего API.

## 8. Ограничения

- Октодерево не сериализуется в отдельный бинарный формат в #231; канонический
  формат и paging — отдельная задача. `SparseBrickGrid` сохраняет свою
  сериализацию, но состояние `EMPTY`/`UNIFORM` живёт только в дереве.
- Ёмкость `SparseBrickGrid` должна быть не меньше числа `MIXED`-листьев.
  `put` не допускает LRU-вытеснения чужого кирпича и бросает
  `IllegalStateException` при исчерпании ёмкости.
- После создания дерева сетку нужно менять только через методы дерева, иначе
  нарушится инвариант «`MIXED`-лист ↔ кирпич в сетке».
- Схлопывание в `UNIFORM` использует однослотовую палитру `MaterialBrick`.
  Кирпич с несколькими слотами, но численно однородными весами остаётся
  `MIXED` до перезапекания.
- `materialVolume` для `MIXED`-кирпичей приблизителен (квадратура), а не
  точный интеграл по SDF.
- Класс не потокобезопасен, как и источники E6.

## 9. Проверки

Модуль: `engine-world`.

```bash
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 \
  mvn -B -pl engine-world clean test

JAVA_HOME=~/.sdkman/candidates/java/temurin-19 \
  mvn -B -Dtest=BrickMapOctreeTest,BrickMapVolumeTest,BrickMapOctreeBenchmarkTest test
```

Новые тесты:

- `BrickMapOctreeTest` — 3+ уровня, `EMPTY/UNIFORM/MIXED`, put/remove/
  BUILD/CUT, range против brute-force, collapse/expand checksum, ревизии,
  ошибки геометрии и ёмкости;
- `BrickMapVolumeTest` — `VoxelVolume` для `PLANET`/`STATION`/`SHIP`;
- `BrickMapOctreeBenchmarkTest` — память и обход.

Пример benchmark-вывода (depth = 4, 4096 листьев, 256 детальных кирпичей):

```
E7.8 benchmark: depth=4 leaves=4096 octree-bricks=256 nodes=681
E7.8 benchmark: memory octree-index=39488 B, octree-total=8474304 B, dense-grid=134955136 B, savings=15.9x
E7.8 benchmark: range query=24295 ns/op (256 cells), flat brute-force=53853 ns/op, speedup=2.22x
E7.8 benchmark: sampling octree=16734704 samples/s, dense=5548706 samples/s
```

Числа зависят от машины; тест проверяет только заведомо низкие пороги.

## 10. Файлы

`engine-world`:

- `src/main/java/com/xamlo/engine/world/field/brick/BrickMapOctree.java`
- `src/main/java/com/xamlo/engine/world/volume/BrickMapVolume.java`
- `src/test/java/com/xamlo/engine/world/field/brick/BrickMapOctreeTest.java`
- `src/test/java/com/xamlo/engine/world/field/brick/BrickMapOctreeBenchmarkTest.java`
- `src/test/java/com/xamlo/engine/world/volume/BrickMapVolumeTest.java`

Superproject:

- `docs/engine/brickmap-octree.md`
- `engine-world` gitlink bump

## 11. Риски и follow-up

- Память/скорость benchmark меряются на синтетической сцене; реальная планета
  с paging и LOD требует отдельного нагрузочного теста (follow-up).
- Нет отдельного формата сериализации октодерева; при сохранении мира
  состояние `EMPTY`/`UNIFORM` пока нужно восстанавливать пересборкой.
- Переход существующих `PlanetVolume`/`ConstructVolume`/`ShipVolume` на
  brickmap-индекс не входит в #231 и должен быть отдельным тикетом, чтобы не
  менять поведение E7.1a.
- `materialVolume` для детальных кирпичей приблизителен; для точной физики
  массы использовать интегрирование по `MaterialField` на стороне
  потребителя.
