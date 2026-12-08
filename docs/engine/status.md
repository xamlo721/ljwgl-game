# Фактическое состояние движка (gl46)

- Дата проверки: 2026-12-08.
- База: superproject `gl46` @ `8ed0180`; указатели submodules:
  `engine` `c2afd14`, `engine-common` `72228b6`, `engine-graphics` `4c4b016`,
  `engine-world` `475962e`.
- Назначение: единая точка правды для README и `docs/engine/*`, чтобы числа и
  статусы не расходились с кодом.

<!-- test-counts: engine-common=29,engine-ui=16,engine-world=556,engine-graphics=609,engine=99,total=1309 -->

## 1. Тесты

Полный прогон на чистой сборке:

```bash
export JAVA_HOME=/home/satomi/.sdkman/candidates/java/temurin-19
mvn -B clean install -DskipTests
mvn -B test
```

| Модуль | Тестов | Падений |
|---|---:|---:|
| `engine-common` | 29 | 0 |
| `engine-ui` | 16 | 0 |
| `engine-world` | 556 | 0 |
| `engine-graphics` | 609 | 0 |
| `engine` | 99 | 0 |
| `game` | 0 | 0 |
| **Итого** | **1309** | **0** |

Числа выше — эталон для `scripts/check-docs.sh`. Исторические счётчики в
milestone-документах `docs/E6.*.md` описывают состояние на дату соответствующей
приёмки и не переписываются; актуальные полные прогоны фиксируются здесь и в
`docs/engine/*`.

## 2. Графический контекст

- Ветка рендера — `gl46`.
- Создаётся только OpenGL 4.6 core с forward-compatible-профилем.
- Fallback на 3.3, compatibility-профиль и подмена версии отсутствуют: при
  недоступном 4.6 окно завершается явной ошибкой (`LJWGLWindow`).
- macOS непригоден для ветки: там максимум OpenGL 4.1.
- Ручные GPU-smoke (`Gl46Smoke`, `WaterSurfaceSmoke`, `GpuMdiSmoke`,
  `GpuCullingSmoke`) запускаются с `--context` на машине с 4.6; headless-CI
  использует Xvfb + Mesa software rendering.

## 3. Интеграционные ограничения

### 3.1. Paging (#238)

- `PagedWorldStore`, `PageStore`, `PageCache`, `BrickPageCodec` и
  `MeshPageCodec` реализованы в `engine-world` и проверены headless-тестами.
- Paged-слой **не подключён** к `PlanetChunkManager`, `WorldStreamingScheduler`
  и циклу рендера `engine`; это отдельный follow-up, а не текущая интеграция.
- Манифест `world.paging` — единственный корень снимка: его потеря не
  восстанавливается автоматически из одних страниц кирпичей.
- `write(snapshot)` не удаляет страницы исчезнувших тел.
- `PageKey` не содержит ревизию: после записи новой версии вызывающая сторона
  обязана вызвать `PageCache.invalidate(key)`.
- Атомарная замена файла защищает от полузаписанных страниц, но `fsync`
  каталога не выполняется: гарантия уровня «рестарт процесса», а не
  «внезапное отключение питания».

Подробнее: [`paging.md`](paging.md).

### 3.2. VramPinning и residency (#282–#285)

- `VramBudget` общий, но `VramPinning` действует только внутри **своей**
  `VramResidency`. Если геометрия и текстуры живут в разных таблицах, eviction
  планируется раздельно; межтабличного планировщика нет.
- Eviction запускается только при нехватке бюджета; proactive trim (запас)
  отсутствует.
- При постоянной перегрузке возможен thrash: вытесненный и снова видимый чанк
  загружается каждый кадр; гистерезис — отдельная задача.
- Legacy-загрузчики текстур не подключаются к бюджету автоматически; владелец
  ресурса регистрирует и закрепляет их явно.
- `VramBudget.availableBytes()` вычитает резервы, поэтому старый расчёт
  `limit - used` больше не равен доступному объёму.

Подробнее: [`vram-budget.md`](vram-budget.md),
[`vram-residency.md`](vram-residency.md).

### 3.3. MaterialRenderRegistry (#228)

- `MaterialRenderRegistry` и `MaterialRenderDef` — GL-free: реестр не хранит
  пиксели и не создаёт GL-ресурсы.
- `MaterialSpaceMeshElement` пока рисует один диапазон; группировка и
  сортировка по `renderClass`/blend state — задача рендер-пасса.
- Atlas (UV-смещение) и `Texture2DArray` используют одно поле `textureLayer`;
  для атласа слой трактуется как индекс региона, конкретная раскладка задаётся
  загрузчиком текстур.
- Material-space путь не заменяет LOD, paging и VRAM-политику: это отдельные
  слои.

Подробнее: [`material-render-registry.md`](material-render-registry.md).

## 4. R3500: headless и GPU

- **Headless — проходит.** `R3500AcceptanceScenario` (#287/#288) собирает
  сцену R3.5e6 без GL и проверяет double-origin, LOD 2:1, culling, швы
  same-LOD/mixed-LOD/cross-face, golden-хеши и benchmark.
  Команда: `mvn -B -pl engine-world -Dtest='R3500LodCullingSeamsTest,R3500GoldenBenchmarkTest' test`.
- **GPU — не покрыт автоматическим прогоном.** GPU MDI/HLOD smoke на R3500
  остаётся ручным: нужен реальный 4.6-контекст и отдельный сценарий рендера.
  Headless-приёмка не заменяет визуальную проверку и не проверяет
  производительность GPU.
- Полный план HLOD на R3500 и GPU MDI smoke — follow-up, а не заявленное
  свойство текущей ветки.

Подробнее: [`r3500-acceptance.md`](r3500-acceptance.md),
[`hlod-bridge.md`](hlod-bridge.md), [`mdi-terrain.md`](mdi-terrain.md).

## 5. Проверка документации

```bash
./scripts/check-docs.sh
```

Скрипт:

1. проверяет, что относительные markdown-ссылки в README и `docs/**`
   указывают на существующие файлы;
2. запрещает в README и `docs/engine/*` legacy-строки про старую версию
   OpenGL и устаревшие числа тестов;
3. сверяет канонические числа из блока `test-counts` выше с README и, если
   отчёты surefire уже есть, с фактическими результатами прогона.
