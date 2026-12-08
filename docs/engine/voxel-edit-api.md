# E7.24: mutable edit API on VoxelVolume

- Статус: реализовано, Redmine #345 (umbrella E7 #224).
- База: superproject `gl46` `8ed0180`, submodule `engine-world` `d44beed`.
- Пакет: `com.xamlo.engine.world.volume` в `engine-world`.
- Дата: 2026-12-08.

## 1. Назначение

До E7.24 `VoxelVolume` был единым фасадом только для чтения: серверные
правки, повреждения и пристыковка шли через конкретные
`SparseBrickGrid`/`DamageableStaticBody`, а потребитель должен был знать, какой
источник лежит под томом. Это противоречит роли `VoxelVolume` как единого
источника истины: правка через сетку не попадала в ревизию тома, а планета,
сооружение и корабль имели разные точки записи.

E7.24 добавляет в `VoxelVolume` мутационные методы `applyBrush`/`applyEdit`,
журнал правок с `revision`/`rollback` и одинаковое поведение для
`PlanetVolume`, `ConstructVolume` и `ShipVolume`. Сами операции по-прежнему
делегируются `SparseBrickGrid`, а рез с материалом поверхности —
`DamageEngine`. Read-only реализации контракта не ломаются: новые методы имеют
реализацию по умолчанию, которая отвергает запись.

## 2. Публичный контракт

Новые типы пакета `com.xamlo.engine.world.volume`:

| Тип | Назначение |
|---|---|
| `VolumeEditOperation` | `ADD`, `REMOVE`, `REPLACE` |
| `VolumeBrush` | форма кисти (`DamageShape`), операция и материал |
| `VolumeEditRequest` | набор кистей, применяемый как одна атомарная правка |
| `VolumeEdit` | результат правки, новая ревизия и токен отката |

Новые методы `VoxelVolume`:

```java
boolean isEditable();
VolumeEdit applyBrush(VolumeBrush brush);
VolumeEdit applyEdit(VolumeEditRequest request);
List<VolumeEdit> editHistory();
VolumeRevision rollback(long sequence);   // 0 — исходное состояние
VolumeRevision rollback(VolumeEdit edit);
```

`applyBrush(brush)` — сокращение для `applyEdit(VolumeEditRequest.of(brush))`.
Все методы, кроме `isEditable`/`editHistory`, по умолчанию бросают
`UnsupportedOperationException`, поэтому внешние read-only реализации
компилируются и работают без изменений.

### 2.1. Кисти

```java
VolumeBrush add     = VolumeBrush.add(shape, materialId);
VolumeBrush remove  = VolumeBrush.remove(shape);
VolumeBrush faced   = VolumeBrush.removeWithFace(shape, cutFaceMaterial, thickness);
VolumeBrush replace = VolumeBrush.replace(shape, materialId);
```

- `ADD` — объединение SDF: `min(base, brush)`. Создаёт кирпичи там, где их
  раньше не было, и заполняет их материалом внутри формы.
- `REMOVE` — разность SDF: `max(base, -brush)`. Внутри формы материал
  становится `AIR`, полностью опустевшие кирпичи удаляются из сетки.
- `REPLACE` — замена материала уже существующего твёрдого объёма. Геометрия не
  меняется; материал назначается только там, где кисть пересекает твёрдое тело.
- `removeWithFace` — тот же `REMOVE`, но узкая полоса вокруг новой поверхности
  получает материал среза. Эта ветка делегируется
  `DamageEngine.cut(grid, bounds, DamageCut, ...)`, поэтому поведение совпадает
  с E6.7.

Форма задаётся каноническим `DamageShape` (`sphere`, `box`, `capsule`,
`halfSpace`): она сериализуема и не содержит лямбд, поэтому одинаковый запрос
на сервере и клиенте даёт одинаковый результат.

### 2.2. Атомарность и история

`VolumeEditRequest` применяет кисти по порядку к одному состоянию и создаёт
одну запись истории. Если хотя бы одна кисть завершается исключением,
редактор восстанавливает снимки всех уже затронутых кирпичей и пробрасывает
ошибку: частичное состояние без записи в истории не остаётся. Если ни один
сэмпл не изменился, правка возвращает `changed() == false`, не занимает номер
последовательности и не попадает в `editHistory()`.

`VolumeEdit` содержит:

- `sequence` — монотонный номер правки в истории конкретного тома;
- `baseRevision`/`revision` — состояние до и после;
- `dirtyBounds` — консервативные границы возможного изменения;
- `affectedBricks` — только фактически изменившиеся кирпичи в каноническом
  порядке.

Журнал хранится в памяти адаптера и содержит снимки затронутых кирпичей, а не
копию всего тома. `rollback(sequence)` восстанавливает состояние после
указанной правки, отменяя более поздние записи в обратном порядке.
`rollback(0)` возвращает исходное состояние. После отката номера не
переиспользуются, поэтому токены отменённой ветки отвергаются
`IllegalArgumentException`.

No-op правка имеет `sequence == 0` и не является токеном отката:
`rollback(VolumeEdit)` для неё ничего не делает и возвращает текущую ревизию.
Это защищает от случайного сброса всей истории при откате пустой правки;
явный откат к исходному состоянию выполняется только через `rollback(0L)`.

## 3. Адаптеры

Все три изменяемых адаптера используют общий `VolumeEditor`, поэтому операции,
порядок обхода, материалы и откат совпадают.

| Адаптер | Источник и ревизия |
|---|---|
| `PlanetVolume` | `SparseBrickGrid`; `revision()` — ревизия сетки + планетарный checksum |
| `ConstructVolume` | `SparseBrickGrid` из `DamageableStaticBody`; ревизия тела увеличивается через `recordExternalEdit()` |
| `ShipVolume` | локальный `SparseBrickGrid`; `revision()` — ревизия сетки |

`ConstructVolume` над неизменяемым телом (`BakedMeshStaticBody` или
произвольный `StaticBody` без сетки) остаётся read-only:
`isEditable() == false`, а `applyEdit`/`rollback` наследуют исключение из
`VoxelVolume`. Это сохраняет контракт E6 для тел, которые не обещают мутацию.

Правки ограничены `localBounds()` тома. Кисть, не пересекающая границы,
является корректным no-op. Новые кирпичи, созданные `ADD`, сразу попадают в
`chunkKeys()`; для планеты они объединяются с резидентными поверхностными
чанками, как и раньше.

## 4. Интеграция с DamageEngine

`DamageEngine` получает overload:

```java
public static VolumeEdit cut(VoxelVolume volume, DamageCut cut);
```

Он переводит `DamageCut` в `VolumeBrush` и вызывает
`volume.applyEdit(...)`, то есть серверный рез проходит через тот же API,
ревизию и журнал, что и обычная правка. Для полного `DamageResult` с
выделенными компонентами, массой и хешем остаётся перегрузка, принимающая
`SparseBrickGrid`.

Обратное направление также соблюдено: `VolumeBrush.removeWithFace` вызывает
`DamageEngine.cut(grid, ...)` для кирпичей у поверхности среза. Цикла нет:
volume-уровень делегирует хранилищу и `DamageEngine`, а публичный
`DamageEngine.cut(volume, ...)` входит в volume-уровень один раз.

## 5. Ревизия, откат и save/reload

- Каждая успешная правка увеличивает `revision()` тома и меняет checksum.
- `SparseBrickGrid.revision()` может вырасти больше чем на единицу: один
  запрос меняет несколько кирпичей. Это не влияет на токен `sequence`.
- `rollback` восстанавливает кирпичи через те же `put`/`remove`, поэтому
  содержимое и checksum детерминированы при одинаковой истории правок.
- `SparseBrickGrid.toBytes()`/`fromBytes()` сохраняют и восстанавливают
  канонический CRC32. После reload checksum совпадает; журнал правок не
  сериализуется и начинается заново, что и является границей снимка.
- Правка не меняет генератор, PF-VOL/PFCHUNK байты и OSF `engine.commit`.

## 6. Пример

```java
VoxelVolume volume = ConstructVolume.of(VolumeId.of(42), damageableBody);

VolumeEdit edit = volume.applyBrush(
        VolumeBrush.remove(DamageShape.sphere(1.25, 0.5, -2.0, 0.4)));
if (edit.changed()) {
    for (ChunkKey key : edit.affectedBricks()) {
        // пересобрать только затронутые кирпичи
    }
}

VolumeRevision current = volume.revision();
volume.rollback(edit);   // no-op edit безопасен: он не является токеном отката
```

## 7. Тесты и проверки

Новый `VoxelEditApiTest` в `engine-world`:

- `applyBrushRemoveWorksOnPlanetConstructAndShip` — правка на трёх адаптерах,
  изменение SDF/материала, ревизии и истории;
- `revisionAndRollbackAreDeterministicAcrossAdapters` — одинаковые правки на
  двух независимых томах дают одинаковые ревизии/checksum, откат к первой
  правке и к нулю детерминирован, устаревшие токены отвергаются;
- `addAndReplaceBrushesAreReversible` — `ADD`/`REPLACE`, сохранение геометрии
  при замене материала и откат;
- `noOpEditIsNotARollbackToken` — no-op правка имеет `sequence == 0`,
  `rollback(VolumeEdit)` для неё не сбрасывает историю;
- `failedRequestRestoresOriginalStateAtomically` — исключение во второй кисти
  запроса восстанавливает снимки первой кисти и не создаёт запись истории;
- `damageEngineAppliesCutsThroughVolumeApi` — `DamageEngine.cut(volume, ...)`,
  материал среза и рост ревизии тела;
- `saveReloadKeepsChecksumForEveryAdapter` — `toBytes`/`fromBytes` и совпадение
  checksum для планеты, сооружения и корабля;
- `readOnlyConsumersKeepWorkingWithoutEditSupport` — внешний read-only
  `VoxelVolume` не ломается новыми методами.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine-world test
mvn -B -pl engine-world -Dtest='VoxelEditApiTest' test
```

Результат прогона `engine-world`: `556` тестов, `0` падений, `BUILD SUCCESS`.

## 8. Границы и follow-up

- Журнал правок живёт в памяти и не является частью персистентного формата
  сетки. Долговременный серверный журнал/undo-стек — отдельная задача.
- `BrickMapVolume` остаётся read-only в этой задаче; его мутационный адаптер
  может быть добавлен поверх `BrickMapOctree.build/cut` отдельным тикетом.
- Операции над очень большими полупространствами (`halfSpace`) могут требовать
  много кандидатных кирпичей; для серверных правок используйте ограниченные
  формы (`sphere`/`box`/`capsule`) или предварительно сужайте `localBounds`.
