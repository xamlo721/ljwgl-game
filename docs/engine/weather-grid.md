# E7.14: generic WeatherGrid

- Статус: реализовано, Redmine #237 (эпик E7 #210).
- База: superproject `gl46` (`6cfdba9`), `engine-world` `ljwgl-migration`
  (`ee770a6`, merged E7.7b #49 и E7.14 #47), `engine-graphics` `gl46`
  (`979e98d`), `engine` `main` (`eb99edc`).
- Ветки: `agent/237-weather-grid` в `engine-world`;
  `agent/237-weather-grid-super` в superproject.
- Дата: 2026-12-07.
- Область: GL-free погодная сетка, детерминированный шаг, выборка по
  локальным координатам, save/restore и render DTO. GPU-рендерер погоды,
  игровой контент G37.10, PF и terrain LOD не входят.

## 1. Проблема

До E7.14 у мира не было общей погодной модели. `FloraWind` умел только
визуально качать крону, гидрология E6.10 хранила воду, а газовый том E6.11 —
плотность компонент. Ни один из этих доменов не давал температуру,
влажность и осадки одновременно, поэтому флора, вода и рендер не могли
получить согласованную погоду из одного источника.

Задача E7.14 вводит generic `WeatherGrid` — равномерную локальную сетку
полей ветра, температуры, влажности и осадков. Сетка не является частью
terrain LOD и не знает ни о флоре, ни о жидкости: взаимодействие идёт через
query/DTO.

## 2. Слои и границы

```text
logic thread (CPU, GL-free)
  WeatherGrid (engine-world, com.xamlo.engine.world.weather)
    ├─ WeatherQuery      — публичное чтение полей
    ├─ WeatherSample     — неизменяемая выборка в точке
    ├─ WeatherStepOptions — параметры переноса осадков
    ├─ WeatherGridCodec  — канонический save/restore + CRC32
    └─ WeatherRenderFrame — GL-free DTO облаков/осадков/тумана
          │
          ▼
  будущий render adapter / IScene hook (вне scope E7.14)
```

- `engine-world` остаётся GL-free и не зависит от `engine-graphics`.
- Пакет `weather` не импортирует `flora` или `fluid`. Флора и вода читают
  погоду только через `WeatherQuery` и `WeatherSample`.
- `WeatherRenderFrame` не входит в `PlanetChunkMesh`, `HlodFramePlan`,
  `MaterialRange` или terrain LOD. Это отдельный DTO для атмосферного слоя.
- `WorldRenderFrame`, `engine-graphics` и `engine` в E7.14 не менялись.

## 3. Сетка и поля

`WeatherGrid` хранит равномерные кубические ячейки в локальном кадре
`Frame`:

| Поле | Единицы | Смысл |
|---|---|---|
| `windX/windY/windZ` | м/с | вектор ветра в центре ячейки |
| `temperatureKelvin` | K | температура |
| `humidity` | `[0, 1]` | относительная влажность |
| `precipitation` | кг/(м²·с) | интенсивность осадков; для воды численно мм/с |

Раскладка плоских массивов — `index = (z * sizeY + y) * sizeX + x`.
`origin` — минимальный угол сетки, значения относятся к центрам ячеек.
`bounds()` выводится из начала, шага и числа ячеек. Верхняя граница —
`MAX_CELLS = 1_000_000` ячеек на одну сетку.

```java
WeatherGrid grid = WeatherGrid.covering(
        1L, frame, new Bounds3d(0, 0, 0, 400, 200, 400), 4.0);
grid.setCell(3, 4, 5, new Vector3d(3.0, 0.1, -1.0),
        285.0, 0.82, 0.002);
WeatherSample sample = grid.sampleAt(14.5, 18.5, 22.5);
```

Конструктор заполняет сетку стандартной атмосферой
(`288.15 K`, влажность `0.35`, ветер и осадки нулевые). `setCell` меняет
состояние и увеличивает ревизию.

## 4. Выборка по локальным координатам и frame

`WeatherQuery` — единственный публичный контракт чтения:

```java
WeatherSample sample = query.sampleAt(localX, localY, localZ);
Vector3d wind = query.windAt(localX, localY, localZ);
Frame frame = query.frame();
long revision = query.revision();
```

- Координаты — локальные метры кадра `frame()`.
- Выборка трилинейная по центрам ячеек.
- Точка вне сетки прижимается к ближайшей граничной ячейке; исключения и
  экстраполяция отсутствуют.
- `WeatherSample` копирует вектор ветра и проверяет конечность, диапазон
  влажности и неотрицательность осадков.
- Запрос не меняет состояние и не увеличивает ревизию. Это проверяется
  тестом `samplingThroughTheQueryContractDoesNotMutateTheGrid`.

## 5. Детерминированный шаг

```java
grid.step(dtSeconds);                       // параметры по умолчанию
grid.step(dtSeconds, WeatherStepOptions.defaults()
        .withPrecipitationFallSpeed(5.0)
        .withPrecipitationLifetime(900.0));
```

Шаг выполняет полулагранжеву адвекцию:

1. для каждой ячейки в фиксированном порядке `z → y → x` считается обратная
   точка `p - wind * dt`;
2. ветер, температура и влажность берутся из старого состояния в обратной
   точке;
3. осадки дополнительно опускаются на
   `precipitationFallSpeedMetersPerSecond * dt` и затухают как
   `exp(-dt / precipitationLifetimeSeconds)`;
4. влажность ограничивается `[0, 1]`, осадки — неотрицательные;
5. `revision` увеличивается ровно на единицу, `timeSeconds` — на `dt`.

Случайности, итерации по `HashMap` и платформенно-зависимого порядка нет.
Два одинаковых состояния с одинаковым `dt` дают побитово одинаковое
состояние; это проверяет
`deterministicStepIsBitwiseStableAndAdvancesRevision`.

Ограничение метода: схема не консервативна по массе, потому что это
атмосферный перенос, а не закрытый газовый том. Для E7.14 важнее
предсказуемость и отсутствие взрыва при больших `dt`.

## 6. Save/restore и хеш

```java
byte[] snapshot = grid.save();
WeatherGrid restored = WeatherGrid.restore(snapshot, frame);
long hash = restored.stateHash();
```

- `WeatherGridCodec` пишет сигнатуру `WTHR`, версию `1`, `id`, `frameId`,
  `origin`, шаг, размеры, ревизию, время и шесть массивов в фиксированном
  порядке, затем CRC32.
- `decode` проверяет CRC, версию, сигнатуру, `frameId`, геометрию и значения
  полей.
- Повторная кодировка восстановленной сетки даёт те же байты.
- `stateHash()` смешивает геометрию, ревизию, время и все поля; тест
  `saveRestorePreservesHashFieldsAndCanonicalBytes` сравнивает хеш и выборки
  до/после restore.
- Чужой кадр и повреждённый CRC отвергаются `WeatherFormatException`.

## 7. Render DTO

`WeatherRenderFrame` — GL-free DTO для атмосферного прохода:

| Массив | Раскладка | Смысл |
|---|---|---|
| `cloudDensity` | 1 float на ячейку | облака `[0, 1]` |
| `precipitationRateKgPerSquareMeterSecond` | 1 float на ячейку | физические осадки |
| `fogDensity` | 1 float на ячейку | приземный туман `[0, 1]` |
| `windXMetersPerSecond` и др. | 1 float на ячейку | ветер для анимации облаков |

Маппинг чисто визуальный и не является метеорологическим контентом:

- облака начинаются при влажности выше `CLOUD_HUMIDITY_THRESHOLD = 0.60`;
- туман начинается при влажности выше `FOG_HUMIDITY_THRESHOLD = 0.50` и
  спадает с высотой как `exp(-FOG_HEIGHT_FALLOFF * heightFraction)`;
- осадки передаются без нормализации, чтобы потребитель сам выбрал масштаб.

DTO хранит `gridId`, `revision`, `frameId`, `timeSeconds`, `bounds`, шаг и
размеры. Массивы отдаются защитными копиями, `frameHash()` детерминирован.
`WeatherRenderFrameTest.renderSmokeBuildsCloudsPrecipitationAndFogWithoutBiomeInputs`
строит кадр из чистой сетки без флоры, воды, биома и terrain LOD.

## 8. Взаимодействие с флорой и водой

Разрешён только один путь: потребитель получает `WeatherQuery` (или
`WeatherRenderFrame`) и читает `WeatherSample`. Пакет `weather` не содержит
ссылок на `FloraWind`, `FloraForest`, `HydrologyGraph`, `FluidVolume` или
`WaterRenderFrame`, поэтому:

- флора может построить собственный визуальный ветер из
  `sample.windMetersPerSecond()`, не меняя `FloraWind`;
- вода может использовать температуру/осадки как входные данные своего
  уровня, не меняя гидрологию;
- погодная сетка не может мутировать чужое состояние запросом.

Адаптеры в `flora`/`fluid` не добавлялись: это отдельная задача потребителя.
E7.14 фиксирует контракт и оставляет точки подключения снаружи.

## 9. Тесты, сборка и benchmark

Модуль: `engine-world`, пакет
`com.xamlo.engine.world.weather`.

Команды:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B -pl engine test
mvn -B -pl engine-world test
mvn -B -pl engine-graphics test

mvn -B -pl engine-world -Dtest='Weather*Test' test
```

Новые тесты:

- `WeatherGridTest` — поля в точке, трилинейная интерполяция и зажим границ,
  детерминированный шаг, save/restore hash, канонические байты, отказ
  повреждённого/чужого снимка, неизменность состояния при query;
- `WeatherRenderFrameTest` — render smoke без биома, пустая стандартная
  атмосфера, защитные копии массивов;
- `WeatherBenchmarkTest` — сетка `24×16×24`, 60 шагов и подготовка
  render DTO; печатает время шага и `renderPrep` в stdout.

Результат профильного прогона на рабочей машине:

```text
E7.14 weather benchmark: grid=24x16x24, cells=9216, steps=60, dt=0.0333,
revision=9276, time=2.000 s, clouds=0.817, rain=0.00270, fog=0.259,
sim=70.8 ms, avg=1.180 ms, renderPrep=2.50 ms, heap=647 KiB
```

Полный прогон `engine-world`: `548` тестов, `0` падений. Полный реактор —
`1301` тест, `0` падений; актуальные счётчики — в `docs/engine/status.md`.

## 10. Ограничения и что осталось

- Нет GPU-рендерера облаков/осадков/тумана: E7.14 поставляет только DTO.
  Подключение к `IScene`/`WorldRenderFrame` — отдельная задача рендера.
- Нет конденсации, испарения, давления, радиации и орографии. Шаг — это
  перенос уже заданных полей, а не полная метеорология.
- Нет источников/стоков и серверной репликации погоды. Снимок пригоден для
  сохранения и сравнения, но сетевой протокол не добавлялся.
- Нет игрового контента G37.10 (биомы, штормы, сезоны) и изменений PF.
- `WeatherGrid` не потокобезопасен; шаг и запись выполняются на потоке
  логики, рендер получает неизменяемый `WeatherRenderFrame`.
