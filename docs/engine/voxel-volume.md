# E7.1a: VoxelVolume facade and adapters

- Статус: реализовано, Redmine #270 (umbrella E7 #224).
- База: superproject `gl46`, submodule `engine-world` `ljwgl-migration`.
- Пакет: `com.xamlo.engine.world.volume` в `engine-world`.
- Дата: 2026-12-06.

## 1. Назначение

До E7.1a у мира было несколько независимых точек чтения воксельных данных:
`SparseBrickGrid`, `SolidField`/`MaterialField`, `StaticBody` и планетарная
раскладка `PlanetChunkLayout`. Потребителю (физике, мешингу, сети, стримингу)
приходилось знать, какой именно источник лежит под конкретным объектом.

`VoxelVolume` — единый публичный facade (фасад) только для чтения. Он не
заменяет существующие контракты E6 и не создаёт второе хранилище: адаптеры
делегируют выборку `SolidField`, `MaterialField`, `StaticBody` и
`SparseBrickGrid`.

```
VoxelVolume
 ├─ PlanetVolume    → SparseBrickGrid + PlanetChunkLayout
 ├─ ConstructVolume → StaticBody
 └─ ShipVolume      → локальный SparseBrickGrid + Frame transform
```

Контракт generic (общий) и не содержит Minecraft/OSF-геймплея, GL, LWJGL или
оконных зависимостей. Все операции выполняются headless.

## 2. Публичный контракт

Пакет `engine-world`:

| Тип | Назначение |
|---|---|
| `VoxelVolume` | единый интерфейс чтения тома |
| `VolumeId` | устойчивый неотрицательный идентификатор |
| `VolumeType` | `PLANET`, `STATION`, `SHIP` |
| `VolumeRevision` | пара `revision` + `checksum` |
| `MaterialSample` | доминирующий материал и доля твёрдого материала |
| `VolumeBrick` | ключ кирпича и его границы в локальной СО |
| `PlanetVolume` | адаптер планеты |
| `ConstructVolume` | адаптер стационарного сооружения |
| `ShipVolume` | адаптер корабля |

### 2.1. Методы `VoxelVolume`

```java
VolumeId id();
VolumeType type();
Frame frame();                 // локальная система координат
Bounds3d localBounds();
VolumeRevision revision();
SolidField solidField();
MaterialField materialField();
List<ChunkKey> chunkKeys();    // итерация по кирпичам/чанкам
Bounds3d chunkBounds(ChunkKey key);

double sampleSolid(double x, double y, double z);
boolean isSolid(double x, double y, double z);
MaterialSample sampleMaterial(double x, double y, double z);
double materialFraction(int materialId, double x, double y, double z);
List<VolumeBrick> bricks();
int brickCount();
```

Соглашения:

- Все координаты заданы в метрах в локальной системе `frame()`. Перевод в
  системные координаты выполняет `FrameGraph` снаружи.
- `sampleSolid` возвращает знаковое расстояние по соглашению `SolidField`:
  отрицательное внутри материала, ноль на поверхности, положительное снаружи.
- `sampleMaterial` возвращает `MaterialSample` с идентификатором доминирующего
  материала и долей твёрдого материала в точке. На границе материалов
  допускается смешанное значение, поэтому `solidFraction` не сводится к
  булеву признаку.
- `chunkKeys()` и `bricks()` возвращают детерминированный порядок и пустой
  список для пустого тома; `null` не возвращается.
- Реализации не потокобезопасны, как и источники E6: чтение и мутация
  выполняются на одном симуляционном потоке.

## 3. Ревизия и контрольная сумма

`VolumeRevision` — снимок на момент вызова:

```java
VolumeRevision revision = volume.revision();
long version = revision.revision();
long checksum = revision.checksum();
```

- `revision` — счётчик изменений источника (`SparseBrickGrid.revision()` или
  `StaticBody.revision()`). Достаточен для инвалидации кэшей в пределах одного
  экземпляра.
- `checksum` — детерминированный дайджест содержимого. Для сетки кирпичей это
  каноническая CRC32 `SparseBrickGrid.checksum()`, расширенная до 64 бит; для
  контентно-адресуемых тел — их content hash. Для произвольного `StaticBody`
  без доступа к сетке используется документированная структурная контрольная
  сумма по идентификатору, кадру, границам, ключам чанков и ревизии.

Контрольная сумма хранится как битовый шаблон `long` и может быть
отрицательной. Сравнивать её следует через `equals`, печатать — как
безознаковое значение. Одинаковый дайджест означает одинаковое каноническое
содержимое в пределах одного типа источника.

## 4. Адаптеры

### 4.1. `PlanetVolume`

```java
PlanetVolume planet = new PlanetVolume(
        VolumeId.of(1),
        planetFrame,
        layout,                 // PlanetChunkLayout
        grid,                   // SparseBrickGrid в локальной СО планеты
        residentSurfaceChunks); // List<ChunkKey> загруженных чанков поверхности
```

- `type()` — `VolumeType.PLANET`.
- Сетка хранит фактические SDF-кирпичи в локальных декартовых координатах.
- `PlanetChunkLayout` задаёт cube-sphere индексацию поверхности, LOD-уровни и
  консервативные границы чанков, а также проверяет принадлежность чанков
  раскладке.
- `chunkKeys()` объединяет резидентные поверхностные чанки и фактические
  кирпичи сетки. Полная планета содержит необозримое число возможных чанков,
  поэтому список резидентных чанков задаётся явно.
- `chunkBounds` понимает и планетарные ключи (`face >= 0`), и локальные
  декартовы ключи кирпичей (`face == -1`).
- Выборка делегируется `SparseBrickGrid`; отсутствующий кирпич считается
  воздухом по контракту сетки.

### 4.2. `ConstructVolume`

```java
ConstructVolume construct = ConstructVolume.of(VolumeId.of(2), staticBody);
```

- `type()` — `VolumeType.STATION`.
- Тонкая обёртка: `id`, `frame`, `localBounds`, `solidField`, `materialField`
  и `chunks` берутся из `StaticBody`.
- Если тело владеет `SparseBrickGrid` (`DamageableStaticBody`,
  `BakedMeshStaticBody`), `checksum` берётся из канонической CRC32 сетки.
  Иначе используется структурная контрольная сумма.
- Для кирпича из известной сетки `chunkBounds` возвращает точные границы
  кирпича; для остальных чанков — границы тела.

### 4.3. `ShipVolume`

```java
ShipVolume ship = new ShipVolume(
        VolumeId.of(3),
        shipFrame,      // Frame: локальная СО корабля и transform к родителю
        grid,           // SparseBrickGrid в локальной СО корабля
        hullBounds);    // Bounds3d корпуса
```

- `type()` — `VolumeType.SHIP`.
- Кирпичи хранятся в локальной системе корабля.
- Положение и ориентацию задаёт `frame()`: его `FrameTransform` переводит
  локальную СО в родительскую, а `FrameGraph` пересчитывает абсолютную позу без
  перестройки вокселей. `transform()` возвращает этот transform.
- Есть перегрузка конструктора, выводящая `localBounds` из непустой сетки.

## 5. Пример

```java
VoxelVolume volume = ConstructVolume.of(VolumeId.of(42), body);

double distance = volume.sampleSolid(1.25, 0.5, -2.0);
boolean solid = distance <= 0.0;
MaterialSample material = volume.sampleMaterial(1.25, 0.5, -2.0);

for (VolumeBrick brick : volume.bricks()) {
    Bounds3d bounds = brick.localBounds();
    ChunkKey key = brick.key();
    // bounds и key можно передать в мешинг/кэш без копирования вокселей
}

VolumeRevision revision = volume.revision();
// revision.revision() — инвалидация кэша
// revision.checksum() — детерминированная идентичность содержимого
```

## 6. Тесты и проверки

Новые headless-тесты в `engine-world`:

- `com.xamlo.engine.world.volume.VoxelVolumeAdaptersTest` — три адаптера,
  sample solid/material, границы, локальная СО, transform корабля, ревизия и
  изменение checksum после мутации сетки.
- `com.xamlo.engine.world.volume.VoxelVolumeContractTest` — валидация DTO,
  fallback-контрольная сумма для произвольного `StaticBody`, каноническая
  итерация.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-world test
mvn -B -pl engine-world \
  -Dtest='VoxelVolumeAdaptersTest,VoxelVolumeContractTest' test
```

## 7. Границы задачи и что осталось

- E7.1a вводит только facade и три адаптера. Удаление или deprecation мёртвого
  скелета (`World`, `Chunk`, `ChunkOctree`, `ScalableChunk`, `MeshBuffer`) —
  отдельный тикет #271.
- `VoxelVolume` пока read-only: запись/повреждение выполняются существующими
  `DamageableStaticBody`, `DamageEngine` и серверными операциями.
- Критерий #20 (рабочий публичный контракт мира) покрывается по
  sample/material/iteration/revision, но сам тикет #20 не закрывается в этой
  задаче.
- Генератор, PFCHUNK/PF-VOL байты и OSF `engine.commit` не менялись.
