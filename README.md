# Sapphire Engine

Sapphire Engine — игровой движок общего назначения на Java. Репозиторий `sapphire-engine` является Gitea-зеркалом корневого проекта `ljwgl-game` и используется как рабочее место для ИИ-агентов и людей-разработчиков.

## Кратко о проекте

- Java 17 (`maven.compiler.release=17`), сборка Apache Maven.
- Оконный и вводный слой: GLFW через LWJGL 3.3.2.
- Графика: OpenGL 4.6 Core (ветка `gl46`), собственные рендереры и pass plan.
- UI: собственный тулкит (виджеты, шрифтовые атласы, rich-text, drag-and-drop, tooltip, фокус, скролл).
- Математика: JOML 1.9.9.
- Событийная шина: `net.lenni0451.asmevents` (ASM 9.1).
- Тесты: JUnit 5.10.2, 1322 тестов в реакторе.
- Демо-приложение: модуль `game`, главный класс `game.Main`.

## Фактическое состояние

Состояние зафиксировано на ветке `gl46` (`6c8dda3`, 2026-12-08).

- Графический путь — только OpenGL 4.6 Core. Fallback на 3.3, compatibility-профиль
  и программная подмена версии отсутствуют: если драйвер не создаёт 4.6 core,
  окно завершается явной ошибкой.
- Полный прогон `mvn -B clean install -DskipTests && mvn -B test` даёт 1322 тестов,
  0 падений: `engine-common` 29, `engine-ui` 16, `engine-world` 569,
  `engine-graphics` 609, `engine` 99; в `game` тестов нет.
- R3500: headless-приёмка LOD/culling/seams и golden (#287/#288) проходит.
  GPU-смок MDI/HLOD на R3500 не входит в автоматический прогон и остаётся ручным.
- Paging (#238) реализован на уровне `engine-world` и ещё не подключён к
  `PlanetChunkManager`, `WorldStreamingScheduler` и циклу рендера `engine`.
- `VramPinning` (#284) защищает ресурсы только внутри своей `VramResidency`;
  межтабличный eviction-планировщик и proactive trim отсутствуют.
- `MaterialRenderRegistry` GL-free; `MaterialSpaceMeshElement` пока рисует один
  диапазон, а atlas и `Texture2DArray` делят одно поле `textureLayer`.
- Подробности: [`docs/engine/status.md`](docs/engine/status.md),
  [`docs/engine/paging.md`](docs/engine/paging.md),
  [`docs/engine/vram-residency.md`](docs/engine/vram-residency.md),
  [`docs/engine/material-render-registry.md`](docs/engine/material-render-registry.md),
  [`docs/engine/r3500-acceptance.md`](docs/engine/r3500-acceptance.md).

## Документация

- Redmine-проект: http://192.168.0.101:3003/projects/sapphire-engine
- Redmine Wiki: http://192.168.0.101:3003/projects/sapphire-engine/wiki
- Правила работы в репозитории: [`AGENTS.md`](AGENTS.md)
- Инструкция для ИИ-агентов: [`docs/ai-agents.md`](docs/ai-agents.md)
- Дорожная карта: [`docs/ENGINE_ROADMAP.md`](docs/ENGINE_ROADMAP.md)
- Приёмка E6.14 (headless integration + benchmark): [`docs/E6.14_INTEGRATION_ACCEPTANCE.md`](docs/E6.14_INTEGRATION_ACCEPTANCE.md)
- Статус движка и интеграционные ограничения: [`docs/engine/status.md`](docs/engine/status.md)

## Структура репозитория

```text
ljwgl-game (parent)
├── engine-common      — контракты, события, action registry, GPU-примитивы
├── engine-ui          — модель UI: виджеты, раскладка, текст, шрифты
├── engine-graphics    — окно, рендеринг, шейдеры, ресурсы, атласы
├── engine-world       — мир/чанки и Dual Contouring
├── engine             — фасад Engine, RenderThread, DeviceControlThread
└── game               — демонстрационное приложение
```

`engine`, `engine-common`, `engine-graphics` и `engine-world` подключены как git-submodules. После клонирования выполните:

```bash
git submodule update --init --recursive
```

## Требования

- JDK 17 или новее (рекомендуется Temurin 19).
- Apache Maven 3.9+.
- GPU и драйвер с OpenGL 4.6 Core (forward-compatible core profile).
- Linux (X11 или Wayland) или Windows. macOS не поддерживается: там максимум
  OpenGL 4.1, а ветка `gl46` не имеет fallback. Для запуска окна нужна
  графическая сессия; в headless-CI используется Xvfb + Mesa software rendering.

## Сборка

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn clean install -DskipTests
```

Собрать без установки в локальный Maven-репозиторий:

```bash
mvn clean package
```

## Тесты

```bash
mvn test
```

Отдельный модуль:

```bash
mvn -pl engine-graphics test
```

## Проверка документации

```bash
./scripts/check-docs.sh
```

Скрипт проверяет относительные ссылки в README и `docs/**`, запрещает
устаревшие версии GL и старые счётчики тестов в README и `docs/engine/*`, а
также сверяет число тестов из `docs/engine/status.md` с фактическими отчётами
surefire (если они уже собраны) и с README.

## Запуск демо

```bash
JAVA_HOME=~/.sdkman/candidates/java/temurin-19 \
java -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar
```

По умолчанию открывается главное меню 1920×1080 с каталогом виджетов. Параметры окна задаются через `EngineConfig` (ширина, высота, заголовок, FPS, vsync).

## Работа ИИ-агентов

`main` защищён: прямые пуши запрещены. Агент работает в отдельной ветке и открывает pull request; слияние выполняет человек-мейнтейнер (`satomi`). Учётная запись агента — `ai-engine-dev`; её логин, имя `Billi #1` и email совпадают с пользователем Redmine. Подробный порядок действий, правила веток, коммитов, проверок и шаблоны PR описаны в [`docs/ai-agents.md`](docs/ai-agents.md).

Базовый цикл:

```bash
git checkout main
git pull
git checkout -b agent/<issue>-<short-slug>
# изменения
mvn -B test
git add -A
git commit -m "feat(module): ..."
git push origin HEAD
# открыть PR в main
```

## Важные замечания

- Не коммитьте `target/`, `.probe/`, `font_atlas_*.png` и файлы IDE: они исключены `.gitignore`.
- Не коммитьте секреты и токены.
- Не меняйте указатели submodules без необходимости; если изменение нужно, объясните его в PR.
- После нестандартных правок исходников (скрипты, генерация, декомпиляция) используйте `mvn clean install`, чтобы не остались устаревшие `.class`-файлы.
- При нехватке GPU-памяти окно 1920×1080 может не создаться (`X BadAlloc`/`X_GLXMakeCurrent`); используйте 1280×720 или 800×600 через `EngineConfig`.
