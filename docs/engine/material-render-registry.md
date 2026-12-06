# MaterialRenderRegistry и привязка texture array/атласа

Документ описывает E7.6: версионированный реестр рендер-описаний материалов,
который связывает `materialId` со слоем `Texture2DArray`/атласа, классом
прохода, blend/cutout, emissive, масштабами карт и политикой UV.

## Зачем нужен отдельный реестр

`MaterialDef` в `engine-world` отвечает за физику и персистентность: плотность,
трение, восстановление, прозрачность. Этого недостаточно для рендера: двум
разным материалам может понадобиться один слой текстуры, а одному материалу —
разные проходы на планете, станции и корабле.

`MaterialRenderDef` добавляет только графическую часть контракта. Один
`MaterialRenderRegistry` используется всеми доменами:

* планета — кора, порода, руда, лёд;
* станции — обшивка, панели, стёкла, emissive-индикаторы;
* корабли — корпус, двигатели, decal-слои.

Доменные подсистемы не заводят собственные реестры и не хардкодят слои в
шейдерах. Иначе один и тот же `materialId` начинал бы выглядеть по-разному в
разных местах мира.

## Модель данных

`com.xamlo.core.engine.graphics.material.MaterialRenderDef` — неизменяемая
запись:

| Поле | Смысл |
|---|---|
| `materialId` | идентификатор из `MaterialRegistry`, `>= 0` |
| `name` | отладочное имя, непустое |
| `textureLayer` | слой `Texture2DArray`/атласа, `>= 0` и `< layerCount` |
| `renderClass` | `OPAQUE`, `CUTOUT`, `TRANSLUCENT` |
| `blendMode` | `NONE`, `ALPHA`, `ADDITIVE` |
| `cutoutThreshold` | порог альфы для `CUTOUT`, `[0, 1]` |
| `emissive` | является ли материал светящимся |
| `emissiveStrength` | сила свечения, `>= 0` |
| `normalScale` | масштаб карты нормалей, `>= 0` |
| `roughnessScale` | масштаб карты шероховатости, `>= 0` |
| `uvPolicy` | `TRIPLANAR`, `EXPLICIT`, `WORLD` |

Компактный конструктор отвергает отрицательные идентификаторы и слои,
пустые имена, `NaN`/бесконечности, порог вне `[0, 1]` и `null`-перечисления.
Для обычного непрозрачного материала есть фабрика
`MaterialRenderDef.opaque(id, name, layer)`.

Классы прохода и режимы смешивания имеют стабильные `shaderId()` и
`fromShaderId(...)`, поэтому сериализация не зависит от порядка `enum`.

## Реестр

`MaterialRenderRegistry` строится через builder:

```java
MaterialRenderRegistry registry = MaterialRenderRegistry.builder(1024, 7)
        .add(MaterialRenderDef.opaque(1, "rock", 0))
        .add(new MaterialRenderDef(
                20, "station_hull", 1,
                MaterialRenderClass.CUTOUT, MaterialBlendMode.NONE,
                0.5f, false, 0.0f, 1.0f, 1.0f,
                MaterialUvPolicy.EXPLICIT))
        .add(new MaterialRenderDef(
                30, "ship_engine_glow", 2,
                MaterialRenderClass.TRANSLUCENT, MaterialBlendMode.ADDITIVE,
                0.0f, true, 2.0f, 1.0f, 0.5f,
                MaterialUvPolicy.WORLD))
        .build();
```

Контракт:

* `version()` — версия содержимого, входит в `contentHash()` и сериализацию;
* `layerCount()` — число слоёв texture array/атласа;
* `require(id)` / `validateMaterialIds(int[])` — явная
  `MaterialRenderRegistryException` с `materialId()` на непокрытый id;
* `find(id)` / `covers(id)` — неисключающая проверка;
* `layerMapping()` — массив слоёв, индексированный `materialId`;
* `renderClassMapping()` — массив `MaterialRenderClass.shaderId()`;
* `all()` — материалы в порядке возрастания id.

Builder отвергает дубликаты `materialId` и слой вне `layerCount`. Пустой
реестр допустим, но любая геометрия с материалом получит явную ошибку.

### Непокрытый id — ошибка

```java
registry.validateMaterialIds(new int[] {1, 2, 99});
// MaterialRenderRegistryException:
// material id 99 is not covered by MaterialRenderRegistry version 7
```

Молчаливая подстановка слоя `0` запрещена: она маскирует рассинхронизацию
реестра и texture array и приводит к «чужим» текстурам на поверхности.

### Версия в сериализации

`toBytes()` пишет канонический бинарный формат:

```text
magic "MRRR" | formatVersion | registryVersion | layerCount | count
entry*: materialId | name(UTF) | textureLayer | renderClass | blendMode
        cutoutThreshold | emissive | emissiveStrength
        normalScale | roughnessScale | uvPolicy
CRC32
```

Порядок записей — возрастание `materialId`, поэтому одинаковое содержимое
даёт одинаковые байты. `fromBytes()` проверяет сигнатуру, версию формата,
CRC32 и отсутствие хвостовых байтов. `registryVersion` записан в заголовок,
поэтому две версии одного и того же набора материалов дают разные байты и
разные `contentHash()`.

## Привязка в MaterialSpaceMeshElement

`MaterialSpaceMeshElement.setMaterialRenderRegistry(registry)`:

1. проверяет уже загруженные `materialId`;
2. строит массив слоёв из реестра и отправляет его в SSBO;
3. сохраняет реестр для будущих `upload(...)`;
4. отдаёт классы прохода через `materialRenderClassMapping()`.

При `upload(...)` элемент проверяет все идентификаторы до GL-загрузки. Если
реестр не привязан, работают старые ручные `setMaterialMapping(...)`; при
привязанном реестре ручной mapping остаётся escape hatch, но
ответственность за согласованность лежит на вызывающей стороне.

Пример:

```java
MaterialSpaceMeshElement element = new MaterialSpaceMeshElement();
element.setMaterialRenderRegistry(registry);
element.setMaterialTexture(textureArray);
element.upload(interleaved, indices, triangleMaterialIds, explicitUv);
element.draw(projectionView);
```

`materialRenderClassMapping()` используется рендер-проходами для группировки
draw calls: сначала `OPAQUE`, затем `CUTOUT`, затем `TRANSLUCENT`. Сам
элемент не переключает blend state, потому что один draw может содержать
треугольники разных классов; группировка выполняется на уровне прохода.

## Тесты и проверки

```bash
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
  mvn -B -pl engine-graphics \
  -Dtest='MaterialRenderDefTest,MaterialRenderRegistryTest,MaterialSpaceMeshElementRegistryTest' test
```

Покрыто:

* реестр на 1000 материалов и 1024 слоя;
* совпадение `layerCount()` с `TextureArray.getLayers()`;
* явная ошибка на непокрытый id;
* сериализация/десериализация всех полей и версии;
* повреждённый CRC;
* привязка слоёв и классов прохода в `MaterialSpaceMeshElement` без GL;
* общий реестр для planet/station/ship идентификаторов.

Полная сборка:

```bash
JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19 \
  mvn -B clean install -DskipTests
```

## Ограничения и follow-up

* `MaterialSpaceMeshElement` по-прежнему рисует один диапазон; фактическая
  сортировка/группировка по `renderClass` и blend state — задача рендер-пасса.
* Атлас (одна текстура с UV-смещением) и `Texture2DArray` используют одно
  поле `textureLayer`; для атласа слой трактуется как индекс региона, а
  конкретная раскладка задаётся загрузчиком текстур.
* Реестр не хранит сами пиксели текстур и не создаёт GL-ресурсы: он GL-free и
  может строиться на потоке логики.
