# Sapphire Engine

Sapphire Engine — игровой движок общего назначения на Java. Репозиторий `sapphire-engine` является Gitea-зеркалом корневого проекта `ljwgl-game` и используется как рабочее место для ИИ-агентов и людей-разработчиков.

## Кратко о проекте

- Java 17 (`maven.compiler.release=17`), сборка Apache Maven.
- Оконный и вводный слой: GLFW через LWJGL 3.3.2.
- Графика: OpenGL 3.3 Core, собственные рендереры и pass plan.
- UI: собственный тулкит (виджеты, шрифтовые атласы, rich-text, drag-and-drop, tooltip, фокус, скролл).
- Математика: JOML 1.9.9.
- Событийная шина: `net.lenni0451.asmevents` (ASM 9.1).
- Тесты: JUnit 5.10.2, 340 тестов в реакторе.
- Демо-приложение: модуль `game`, главный класс `game.Main`.

## Документация

- Redmine-проект: http://192.168.0.101:3003/projects/sapphire-engine
- Redmine Wiki: http://192.168.0.101:3003/projects/sapphire-engine/wiki
- Правила работы в репозитории: [`AGENTS.md`](AGENTS.md)
- Инструкция для ИИ-агентов: [`docs/ai-agents.md`](docs/ai-agents.md)
- Дорожная карта: [`docs/ENGINE_ROADMAP.md`](docs/ENGINE_ROADMAP.md)
- Приёмка E6.14 (headless integration + benchmark): [`docs/E6.14_INTEGRATION_ACCEPTANCE.md`](docs/E6.14_INTEGRATION_ACCEPTANCE.md)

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
- GPU и драйвер с OpenGL 3.3 Core.
- Linux (X11 или Wayland), Windows или macOS. Для запуска окна нужна графическая сессия.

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
