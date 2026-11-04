# Инструкция для ИИ-агентов

Этот документ описывает рабочий процесс в Gitea-репозитории `satomi/sapphire-engine`. Он дополняет `AGENTS.md` (правила проекта) и Wiki в Redmine (архитектура и детали).

## Роли

- `ai-engine-dev` — учётная запись ИИ-агента (данные совпадают с пользователем Redmine: логин `ai-engine-dev`, имя `Billi #1`, email `examlo@gmail.com`). Имеет право писать в репозиторий, создавать ветки и открывать pull request.
- `satomi` — человек-мейнтейнер. Имеет право сливать PR в `main`.
- `main` защищён: прямой push в `main` запрещён, слияние разрешено только мейнтейнеру.

## Перед началом работы

1. Прочитайте `AGENTS.md` в корне репозитория: там зафиксированы язык общения, правила сборки, архитектурные ограничения и известные ловушки.
2. Прочитайте разделы Wiki, относящиеся к задаче: http://192.168.0.101:3003/projects/sapphire-engine/wiki
3. Проверьте issues с метками `ai:task` и `ai:in-progress`. Если задача не сформулирована, сначала уточните критерии готовности в issue.
4. Убедитесь, что вы работаете в отдельной ветке от актуального `main`.

## Ветки

Используйте формат:

```text
agent/<номер-задачи>-<короткий-slug>
```

Примеры:

```text
agent/12-fix-glyph-overflow
agent/15-add-focus-ring-tests
agent/21-refresh-readme
```

Правила:

- одна ветка — одна задача;
- ветка создаётся от свежего `main`;
- не переиспользуйте ветку после слияния PR;
- не пушьте напрямую в `main`.

## Коммиты

Формат сообщения — Conventional Commits с указанием модуля:

```text
feat(engine-ui): add focus ring rendering
fix(engine-graphics): restore blend state before world pass
docs(ai): describe PR workflow
test(engine): cover drag threshold
```

Требования:

- один логический изменение на коммит;
- не смешивайте рефакторинг и функциональные изменения;
- не коммитьте `target/`, `.probe/`, `font_atlas_*.png`, файлы IDE и секреты;
- не меняйте указатели submodules без необходимости; если изменение нужно, объясните его в PR;
- если задача затрагивает несколько модулей, перечислите их в описании PR.

## Сборка и проверки

Перед push выполните:

```bash
export JAVA_HOME=~/.sdkman/candidates/java/temurin-19
mvn -B test
mvn -B -DskipTests package
```

Если менялись только документы, достаточно проверить, что Markdown корректен, но CI всё равно запустит сборку.

Если после нестандартных правок (скрипты, генерация, декомпиляция) Maven пишет «Nothing to compile», выполните `mvn -B clean install`: иначе в `target/classes` останутся устаревшие классы.

## Pull request

- Заголовок: `[AI] <краткое описание задачи>`.
- Заполните шаблон PR: что сделано, какие модули затронуты, как проверялось, какие issue закрываются.
- Приложите команды и результаты проверок (`mvn -B test`, при необходимости — ручной smoke test).
- Не сливайте собственный PR: это делает мейнтейнер.
- Если CI красный, исправьте причину в той же ветке и обновите PR.
- Если задача заблокирована, поставьте метку `ai:blocked` и опишите, что именно мешает.

## Метки

- `ai:task` — задача для агента;
- `ai:in-progress` — агент взял задачу в работу;
- `ai:review` — PR готов к проверке;
- `ai:blocked` — нужна помощь человека или зависимость;
- `ai:done` — задача завершена;
- `module:engine`, `module:engine-common`, `module:engine-ui`, `module:engine-graphics`, `module:engine-world`, `module:game` — затронутые модули;
- `docs`, `build`, `bug`, `feature` — тип изменения.

## Архитектурная карта

- `engine-common` — контракты ввода/ресурсов, события, `ActionRegistry`, GPU-примитивы, ASM-шина событий.
- `engine-ui` — модель UI: виджеты, раскладка, текст, шрифты, viewport, rich-text. Без OpenGL.
- `engine-graphics` — окно, устройства GLFW, `RenderEngine`, рендереры, шейдеры, ресурсы, атласы.
- `engine-world` — заготовки мира/чанков и Dual Contouring.
- `engine` — `Engine`, `RenderThread`, `DeviceControlThread`, `DeviceController`.
- `game` — демонстрационное приложение и главное меню.

Подробности — в Wiki: http://192.168.0.101:3003/projects/sapphire-engine/wiki

## Запреты и безопасность

- Не коммитьте пароли, токены, ключи и приватные URL.
- Не выполняйте деструктивные операции с историей (`force push`, `filter-branch`, `reset --hard` на общих ветках).
- Не трогайте чужие незавершённые изменения.
- Не расширяйте публичный API движка без обоснования: новые методы в `engine-*` должны быть полезны вне Minecraft/порта (см. `AGENTS.md`).
- Не добавляйте legacy-пути ради «чтобы работало»: непортированный OpenGL должен оставаться ошибкой компиляции до осмысленной конвертации.

## Полезные команды

```bash
git submodule update --init --recursive
git fetch origin
git checkout main
git pull --ff-only
git checkout -b agent/<issue>-<slug>
mvn -B clean install
mvn -B test
git push -u origin HEAD
```

Ссылки:

- Redmine: http://192.168.0.101:3003/projects/sapphire-engine
- Wiki: http://192.168.0.101:3003/projects/sapphire-engine/wiki
- Gitea: http://192.168.0.101:3001/satomi/sapphire-engine
