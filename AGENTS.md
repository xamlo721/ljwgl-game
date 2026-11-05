# Project notes

## Вход в системы, Redmine-тикеты и отчёты (обязательно для всех сессий)

### Локальные учётные записи

- Redmine: `http://192.168.0.101:3003`, проект `sapphire-engine`. Вход только под локальной неадминской учёткой `ai-engine-dev`; не использовать `admin`.
- Gitea: `http://192.168.0.101:3001`, репозиторий `satomi/sapphire-engine`. Вход только под локальной неадминской учёткой `ai-engine-dev`; не использовать `satomi` и другие админские учётки.
- Реквизиты хранятся локально в корне проекта: `.redmine_key` — API-ключ Redmine, `.gitea_key` — API-токен Gitea (альтернатива — переменные окружения). Читать их перед обращением к API; файлы добавлены в `.gitignore`, не коммитить, не писать в `AGENTS.md` и не вставлять в чат. Если файла нет — запросить у владельца, не использовать админскую учётку.
- Перед работой убедиться, что тикет существует в проектном Redmine и доступен локальной учётке; если тикета нет — создать его.
- Перед каждой задачей обязательно обновить рабочую копию из удалённого репозитория: `git fetch --all --prune`, затем `git pull --ff-only` в базовой ветке. Если в проекте есть submodules (engine), дополнительно выполнить `git submodule sync --recursive`, `git submodule update --init --recursive` и `git pull --ff-only` в каждом модуле. Начинать работу с устаревшей базой запрещено; если `pull --ff-only` невозможен — остановиться и сообщить, не делать `reset`/`force` без согласования.
- Gitea: прямой push в `main` запрещён; работать через отдельную ветку и pull request. Слияние выполняет владелец.

### Тикеты

- Любая задача или проблема, над которой идёт работа, должна иметь тикет в Redmine и его номер. Без номера работу не начинать.
- Один тикет — одна задача или проблема. Найденную по пути новую проблему оформлять отдельным тикетом, а не расширять текущий без согласования.
- В тикете указывать: проект, tracker, subject, описание, шаги воспроизведения, ожидаемое и фактическое поведение, затронутые модули, окружение и связанные тикеты/PR.
- Ветка: `agent/<номер-тикета>-<slug>`. В commit message и PR обязательно указывать `refs #<номер>` и/или `closes #<номер>`; PR без номера тикета не открывать.
- После успешного завершения задачи обязательно открыть PR: создать Gitea issue, запушить ветку, открыть PR, запросить ревью у `ai-reviewer` и указать ссылку на PR в Redmine-тикете. Задача не считается завершённой без открытого PR.
- Перед изменениями перевести тикет в статус «В работе» (или согласованный статус).
- После изменений написать отчёт в тикет (Redmine note) до перевода в «Решён/Закрыт». В отчёте: что сделано, какие файлы и коммиты, какие проверки и тесты, результат, риски, что осталось.
- После отчёта обновить статус тикета; при необходимости добавить time entry.
- Не закрывать тикет, пока не написан отчёт и не приложены результаты проверок.
- Все найденные проблемы фиксировать отдельными тикетами; не оставлять их только в чате или комментариях к коду.
- Для работы с Redmine использовать API локальной учётки: `POST /issues.json` для создания тикета, `PUT /issues/{id}.json` с `issue.notes` для отчёта. Не использовать админский API-ключ.
- Статусы Redmine (порядок): 1 «Открыта», 2 «В работе», 4 «Требуется пользователь», 3 «Требуется ревью», 7 «Готово к мержу», 5 «Закрыто». Статус 6 «Отклонена» удалён. API-ключ передавать заголовком `X-Redmine-API-Key`, не basic-auth. `204 No Content` — успешное обновление; проверять фактический статус через `GET /issues/{id}.json`. Если статус не изменился, проверить права роли (`edit_issues`) и workflow-переходы.
- Жизненный цикл: разработчик 1->2, 2->3 после PR, 2->4 при блокировке, 3->2 после REQUEST_CHANGES, 4->2/3 после ответа; ревьювер 3->7 при APPROVED, 3->2 при REQUEST_CHANGES, 3->4 когда нужно решение пользователя; мержер 7->5 после merge, 7->2 при конфликте.

### Приёмка PR (AI-ревьювер)

- Reviewer — локальная неадминская учётка `ai-reviewer` (Rhea Review) в Gitea и Redmine. Ревьювер работает из отдельной папки `/home/satomi/workspace-revieve/`; там лежат `.redmine_reviewer_key`, `.gitea_reviewer_key` и `.reviewer_password` с правами 600. В корне проекта этих файлов нет; боты не должны читать или копировать их. Не коммитить и не вставлять в чат.
- Merger — локальная неадминская учётка `ai-merger` (Mira Merge) в Gitea и Redmine. Работает из отдельной папки `/home/satomi/workspace-merge/`; там лежат `.redmine_merger_key`, `.gitea_merger_key` и `.merger_password` с правами 600. Боты и ревьювер не читают эти файлы.
- Перед PR бот обязан создать (или использовать существующий) Gitea issue в своём репозитории. В описании issue должны быть цель, критерии приёмки и ссылка на Redmine-тикет (`Redmine: #<id>`). PR без Gitea issue не открывать.
- Ветка PR: `agent/<redmine-id>-<slug>`. Заголовок PR: `[AI] <краткая суть>`. В теле PR обязательно указать:
  ```
  Redmine: #<redmine-id>
  Closes #<gitea-issue>
  ## Что сделано
  ## Как проверено
  ## Риски
  ```
  В commit message указывать `refs #<redmine-id>` и `closes #<gitea-issue>`.
- После открытия PR бот запрашивает ревью у `ai-reviewer` через `POST /repos/{owner}/{repo}/pulls/{index}/requested_reviewers` с `{"reviewers":["ai-reviewer"]}`, пишет отчёт в Redmine-тикет со ссылкой на PR и переводит тикет в статус 3 «Требуется ревью».
- Ревьювер проверяет Gitea issue (критерии приёмки), Redmine-тикет и diff PR. Он обязан выкачать ветку PR в `/home/satomi/workspace-revieve/worktrees/` (отдельный чистый worktree/клон вне `main`) и выполнить сборку/тесты, указанные в PR или README; для engine это как минимум `mvn -B clean install -DskipTests` и профильные тесты, для Forge — документированная команда сборки/тестов. Изменять код PR и сливать PR ревьювер не имеет права.
- Если работа не соответствует задаче или тесты падают, ревьювер делает `REQUEST_CHANGES` через `POST /repos/{owner}/{repo}/pulls/{index}/reviews` с `{"event":"REQUEST_CHANGES","body":"..."}`, переводит Redmine-тикет в статус 2 «В работе» (если нужен ответ пользователя — в 4 «Требуется пользователь») и перечисляет точные замечания, команды и логи. PR остаётся открытым; бот исправляет и снова запрашивает ревью.
- Если работа соответствует задаче и проверки прошли, ревьювер делает `APPROVED` с `{"event":"APPROVED","body":"..."}` (если review остался в состоянии `PENDING`, отправляет его через `POST /repos/{owner}/{repo}/pulls/{index}/reviews/{review_id}` с `{"event":"APPROVED","body":"..."}`), переводит Redmine-тикет в статус 7 «Готово к мержу» и прикладывает, что именно проверено. После этого `ai-merger` сливает PR и закрывает Redmine-тикет (статус 5 «Закрыто»); владелец `satomi` сохраняет право merge/закрытия. Бот-разработчик не merge'ит и не закрывает тикет.
- Если merge не проходит из-за конфликта или устаревшей ветки, `ai-merger` переводит тикет из 7 «Готово к мержу» в 2 «В работе» и возвращает PR разработчику.
- Защита `main` в обоих репозиториях: `required_approvals=1`, в whitelist approvals только `ai-reviewer`, `block_on_rejected_reviews=true`, `block_on_official_review_requests=true`, `dismiss_stale_approvals=true`, merge whitelist `satomi` и `ai-merger`. Разработчики не могут одобрить или слить PR; ревьювер не merge'ит; merge и закрытие — только `ai-merger` (или `satomi`).



## Язык общения (обязательно для всех сессий, зафиксировано 2026-09-10 после инцидента дрейфа языка)
- Все ответы пользователю пишутся СТРОГО на русском языке — включая последние строки сообщения и итоговые сводки.
- Английский допустим только как вкрапления идентификаторов кода и устоявшихся технических терминов; целые английские предложения запрещены.
- Технические термины и сокращения использовать на английском можно, НО при первом появлении в сообщении пояснять значение в скобках на русском (напр.: closure (степень «закрытости» компиляции), seam (стыковочная заглушка)). Повторяющиеся в том же ответе не дублировать.
- Если замечен дрейф (часть ответа ушла на английский) — немедленно переписать ответ целиком по-русски без оправданий.
- Причина: длинные сессии со сжатием контекста иногда «съедают» языковой режим; это правило защищает от рецидива.
- **Приоритет качества над краткостью (зафиксировано владельцем 2026-11-01):** время и количество токенов считаются неограниченными, поэтому экономия слов на читабельность никогда не меняется. Запрещены телеграфные сокращения, обрывы предложений до одного глагола и склеивание нескольких мыслей в одну строку ради компактности; каждый тезис формулируется полным предложением с подлежащим и сказуемым даже если он повторяет уже известное. Если полное изложение требует длинного абзаца вместо короткой строки — выбирается именно длинный абзац. Сокращать можно только то, что действительно лишнее по смыслу, а не то, что занимает место.

## Environment fix (2026-08-15, after Windows 10 → Ubuntu 26.04 migration)

### JDK
- Toolchain SDK stays Temurin 19 (sdkman default), but **bytecode target was lowered to release 17 on 2026-09-10**: the ported MC client's embedded FML launch transformers ship ASM that cannot read class files newer than major v61, so all engine modules now compile with `<maven.compiler.release>17</maven.compiler.release>` while still building under JDK 19.
- The system default `java` on Ubuntu was OpenJDK **8**, which broke Maven/Eclipse with
  `Fatal error compiling: invalid target release: 19`.
- Fixed by setting sdkman default: `sdk default java temurin-19`
  (installed at `~/.sdkman/candidates/java/temurin-19`).
- Build with:
  ```
  mvn clean install -DskipTests
  ```
  If `java` resolves to an old version, prepend JAVA_HOME:
  ```
  JAVA_HOME=~/.sdkman/candidates/java/temurin-19 mvn clean install -DskipTests
  ```

### Eclipse
- Snap Eclipse runs on Temurin 21; configure the project to use JDK 19:
  Window → Preferences → Java → Installed JREs → Add Standard VM →
  `~/.sdkman/candidates/java/temurin-19`, then set the project's compiler level to 19.

### Eclipse XML validation errors in pom.xml
- Errors `cvc-elt.1.a: Cannot find the declaration of element 'project'` +
  `Downloading external resources is disabled` on `pom.xml` come from the XML
  Language Server (Lemminx / org.eclipse.wildwebdeveloper.xml), which refuses to
  fetch the Maven XSD by default (security measure).
- Fixed by enabling download of external resources. Either tick
  Window → Preferences → XML → "Download external resources like referenced
  DTD, XSD", or set the workspace preference
  `xml.preferences.downloadExternalResources.enabled=true` in
  `<workspace>/.metadata/.plugins/org.eclipse.core.runtime/.settings/org.eclipse.wildwebdeveloper.xml.prefs`,
  then fully restart Eclipse (the running instance may overwrite the file).
- The XSD in question is the official Maven POM schema
  `https://maven.apache.org/xsd/maven-4.0.0.xsd` — safe to download, only used
  for editor validation/autocompletion, not for the build.
- Note: `engine-graphics/pom.xml` (locally modified submodule) still uses the
  plain `http://` URL for it.

## Dead code removed
- `engine-graphics/src/main/java/com/digiturtle/` was legacy **LWJGL 2** code
  (ambiguous static imports `ARBBufferObject` vs `ARBVertexBufferObject`,
  incompatible with LWJGL 3.3). Nothing referenced it; it was untracked in git and
  was deleted locally. Do NOT re-add it.

## Project state restore (2026-08-15) — broken main-menu text
- Root cause: local repo was stale (HEAD `aeb0628`, Apr 2024). The working copy
  was an old Windows snapshot (CRLF line endings) with half-finished local tweaks.
- Restored to the fixed state: parent `origin/gui-refactor` (`b3529d3` "Add font
  loading to main menu") + submodules on their remote `release` branches:
  `engine=fb35aab`, `engine-common=d3ff894`, `engine-graphics=fb790a4`,
  `engine-world=983a123`. Old unstaged changes were discarded by design.
- The committed state did NOT compile; local fixes were required (still
  UNCOMMITTED in the submodules — do not reset them away):
  - engine-common: added `com/xamlo/core/engine/graphics/font/CharacterData.java`
    (moved here from engine-graphics; it is needed by `engine.api.font.IGlyphPage`).
  - engine-graphics: removed `font/CharacterData.java`; `FontResource` now
    delegates to `UnicodeGlyphFont`; `UnicodeGlyphFont` implements
    `getFontAtlas()`; `FontAtlas.createCharMesh` uses `IGlyphPage`;
    `TextElementRenderer` uses `ApplicationFont` (the `FontKey` class never
    existed — leftover of an unfinished refactor).
- Verify: `mvn clean install -DskipTests` → BUILD SUCCESS; run game with
  `JAVA_HOME=~/.sdkman/candidates/java/temurin-19 java -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar`
  and check for `render glyph:` log lines.
- Running the game regenerates `font_atlas_0.png` in the working dir; it is a
  runtime artifact and can be deleted.

## Shell ops lessons (satomi-pc)
- `kill <pid>` here almost always HANGS the shell session even though it actually works. Never chain it inside long command lines or behind sleeps. Run it as a standalone call with an explicit small tool timeout (~8s), accept silent output loss, then verify separately via `ps -p <pid>`. Prefer killing plain process PIDs (never group leaders from setsid chains); never use pattern-based pkill/pgrep (self-match trap).
- GUI test launches: wrap java in `timeout 60` where feasible, record `$!`, probe liveness by PID number only.

## Build verification lesson (minecraft-client port tree)
- Maven's incremental compiler can report **"Nothing to compile - all classes are up to date"** even right after sources were rewritten by scripts/python (mtime heuristics), silently leaving STALE `.class` files in `target/classes`. Symptom seen 2026-08-21: menu kept showing removed splash text on every relaunch although the source was clean; caught via `strings target/classes/<pkg>/<Class>.class | grep <removed-token>`.
- Rule for this project pair: after any non-editor source edit (python/heredoc rewrites, decompiler restorations), either run `mvn -B clean install` or verify freshness before launching a test window with `strings`/`javap -c` on the affected class and compare against expected additions/removals. A green BUILD SUCCESS alone is NOT proof the file was recompiled.
- Same trap applies symmetrically to the engine reactor builds when patching via scripts: confirm the changed symbol actually appears/disappears in the freshly built jar under `~/.m2/repository/com/xamlo/...` before concluding "the fix didn't work".

## MC-client is multiplayer-only (owner decision, 2026-09-08)
- The ported client is ONLY a server client (real server at `127.0.0.1:3333`). Singleplayer
  (integrated server) was deliberately removed as a goal — DO NOT restore it.
- Consequence: the network goal is vanilla multiplayer chain
  `GuiMainMenu → GuiMultiplayer → GuiConnecting → NetworkManager.provideLanClient → TCP`, and
  `Minecraft.launchIntegratedServer` is NEVER part of it (it is only used by singleplayer/demo
  paths: GuiMainMenu Demo button, GuiCreateWorld, GuiOldSaveLoadConfirm, FMLClientHandler
  `tryLoadExistingWorld`).
- Verified 2026-09-08: `GuiConnecting` EXISTS and is complete (171 lines) at
  `net.minecraft.client.multiplayer.GuiConnecting` (previous belief that it is missing was a
  wrong-package grep: it lives in `client.multiplayer`, not `client.gui`). It already opens the
  real TCP socket via `NetworkManager.provideLanClient(InetAddress.getByName, port)` + C00Handshake
  + C00PacketLoginStart. Only blocking compile error in this chain is `GuiMultiplayer.java:17`
  (`org.lwjgl.input` import — GL backlog queue, not network).
- The goal of the connection is NOT "menu-only rendering": getting server data and DRAWING THE
  SERVER WORLD through the M1 world layer (`ChunkData`/`QuadMesher`/`McWorldDriver` +
  opaque-world pass) is an explicit part of the plan, not a deferral. The main menu stays only
  as the regression baseline.

## M1 world-render pass plan (status 2026-09-06)
- Incident: agent commit `b000f14` wrapped BOTH scene loops in depth LESS and restored state only after the GUI loop → main menu went blank even with zero chunks registered (depth func leaked across passes through the shared GL context; steady-state comes from one-shot `DefaultSceneRenderer.init()`: blend SRC_ALPHA/ONE_MINUS_SRC_ALPHA + DEPTH_TEST enabled + func ALWAYS at :51–52). Proven by A/B launches (era jars = menu visible / HEAD jars = blank), fixed in engine-graphics `8e234e3`.
- Current doctrine: frame = explicit pass plan. Passes declare their own GPU state preconditions and must restore exactly what they changed. Today's two passes: `opaque-world {LESS, mask(true)}` drawn as a narrow section between the untouched object/GUI loops (with per-chunk skip so non-chunk objects keep era behavior bit-for-bit when no chunks exist), then exact `ALWAYS/mask(true)` restore BEFORE any GUI draw. Verified visually on old-menu build against fresh m2 jars ("GUI работает как и раньше").
- Engine module tests green post-change: engine-graphics 296/0, common 9/9 (`mvn -B clean install`).
 - **TODO (deferred until multiplayer connection exists):** visual acceptance of the pass-plan against REAL chunk data behind the UI — currently impossible because open GUI screens block server join/render by design. Also deferred there: frustum culling for chunks (needs full MVP from IScene; only getProjectionMatrix exposed today) and face classification tags (opaque/cutout/transparent + material-id at bake time) ahead of texture-atlas milestone.
- **STATUS CORRECTION 2026-09-10:** the whole lineage above shared base `e2e5af5` that carried this work (`b000f14 → … → ce5cfe5 ChunkMeshElement dynamic-VBO element + world/chunk shaders → b000f14 LESS pass+frustum → 8e234e3 pass plan`, plus a SceneElementRenderer double-draw fix) had become unreachable when history advanced past the base without merging it — AGENTS text above described it as applied while HEAD silently lacked all of it. Restored on owner decision: archive branch `archive/worldpass-2026-09` pinned at `8e234e3` (GC insurance), then merged into unified working branch **`ljwgl-migration`** (merge tip `7e69b74`, zero conflicts); parent gitlink bumped in ljwgl-game@`3968c2a`; rebuilt jar verified to contain `ChunkMeshElement.class` + `shaders/world/*.glsl`. **Branch discipline going forward:** engine work happens ONLY on named branches (no detached HEAD across sessions); every port-relevant commit lands on the single mainline so nothing is ever orphaned again; remote refs are pushed only on explicit instruction.

## No legacy-execution scaffolding (owner decision, 2026-09-10)
- The engine must NEVER gain capabilities whose purpose is letting LWJGL2-era fixed-function code run "as-is": compat-profile window modes (`LJWGLWindow.createCompat` was added and REVERTED same day for exactly this), second GLFW contexts bypassing device classes, GL stubs/fake caps inside engine modules — all FORBIDDEN. Unconverted vanilla GL stays a compile error by design until converted through proper seams (pass states / IScene matrices / mesh emitters; see forge `minecraft-client/docs/ui-notes/13`).
- Engine API rule of thumb: any NEW public method in engine-* must be justifiable WITHOUT mentioning Minecraft/vanilla/the port project. If the only consumer is migration glue → it belongs to client-side glue (`com.xamlo.mcp.*`), not here. Generic device capabilities (vsync flag, resize events, input snapshots) pass; anything shaped around the legacy pipeline does not.
- Port milestones measure CONVERSIONS done (files/sites moved onto engine primitives), never "it runs via some legacy path". A working-looking window behind unconverted rendering hides remaining work behind an illusion of completion — report conversions, not appearances.

## Vanilla seam first (owner decision, 2026-11-01)
- Правило простым языком: прежде чем писать СВОЙ новый метод или читалку в клиентском слое (`com.xamlo.mcp.*`), сначала проверить один вопрос — есть ли у самого ванильного класса этого дерева готовая публичная точка входа для тех самых данных? Если да, вызывается именно она и только она; собственные обходные чтения полей, рефлексия и эвристики пишутся ТОЛЬКО когда такого входа объективно нет, и это отсутствие фиксируется комментарием прямо в месте использования с указанием, что именно проверено и почему не нашлось.
- Запрещено наращивать слой за слоем собственных механизмов поверх непроверенной предпосылки о состоянии рантайма: каждая такая правка обязана начинаться с проверки фактов против живого запуска (лог/зонд), а не из догадки «этап наверняка отработал сам». Инцидент, породивший правило: переписанный сборщик атласа предполагал, что регистрация иконок блоков уже выполнена штатным TextureMap'ом, хотя наш путь запуска этот этап никогда не исполняет; вместо одного вызова `Block.registerBlockIcons()` со stub-реестром имён последовательно добавлялись три самостоятельных эвристических слоя (чтение protected-поля через рефлексию, fallback по провозглашённым именам, повторные попытки сборки), пока диагностика по логам (`derive-scan blocksSeen=170 facesResolved=486 sampleIconNames=[]`) не показала истинную причину — пустые внутренние таблицы у всех экземпляров.
- Конкретный каталог проверять первым делом при работе с данными блоков: `getRenderType` (тип геометрии, отрицательное = перекрёстные квадраты), `registerBlockIcons(IIconRegister)` (сам класс заполняет собственные граничные таблицы от переданного объекта — работает headless без GL, заглушка хранит только имя иконки), `isOpaqueCube/renderAsNormalBlock/shouldSideBeRendered` (семантика скрытия граней), `textureName`-строка как последний запасной слой для классов, чья регистрация падает. Всё остальное извлекать из живых экземпляров реестра, а не из ручных списков номеров или имён материалов.
- Ручные списки соответствий «материал → файл/поведение» в клиентском слое запрещены новыми правками; существующие узкие исключения (починка плейсхолдер-картинк по анализу самих пикселей) допустимы только когда они описывают дефект файла, а не знание о том, какой блок куда маппится, и помечаются комментарием.

## Engine-thread migration (2026-11-04, implemented on `ljwgl-migration` + client `ec7cd4c` lineage)
- The ported client now runs through the `Engine` facade: `RenderThread` owns the window/GL context, frame clearing, renderer scene draw, `swapBuffers` and all `RenderTaskQueue` tasks; `DeviceControlThread` owns `InputFrame` dispatch and `DefaultSceneController` UI mutation. The client thread keeps vanilla ticks, resource decode, world CPU meshing and GL-free widget building.
- Client-side GL from the logic thread must go through `com.xamlo.mcp.GlTasks` (blocking `run`/`call` or async `submit`). It is re-entrant inside a render task and falls back to inline execution before the engine queue is attached. Never call `TextureUtil`/`Framebuffer`/`ensureContext`/`swapBuffers` directly from the client thread after engine start.
- Native screens author against the fixed 1920x1080 logical grid (`GuiMainMenu`/`GuiIngameMenu` pin `width/height`, `McButtonMirror` already does); physical mouse pixels are mapped by `DefaultSceneController` using `WindowResizeEvent`. The initial physical size must be published after engine readiness (`McGlue.bootstrapUi`) because window creation sets `LJWGLWindow` fields directly without an event.
- Vanilla input is adapted by `McInputState`: device-thread listeners only enqueue immutable edges/characters/held snapshots and key-binding ops; `runTick` applies bindings and drains screen/game queues. `displayGuiScreen` discards pending edges/motion to prevent leaks across screen transitions.
- `McScene` is a live copy-on-write scene: `getGuiElements()` must stay live for `DefaultSceneController` tooltips/drag ghosts, while `refresh()` preserves only controller-owned transients (elements never present in the last root tree) and drops detached old screen trees. Do not "preserve all parentless elements": that used to duplicate the whole menu and cover the new screen.
- The vanilla `Framebuffer` is no longer created or bound by the live path; `Minecraft.getFramebuffer()` returns null for dormant shader code. F2 screenshots use a `GlTasks` `glReadPixels` task; `GuiAchievement.func_146254_a` is not called (a native `AchievementToast` reads the same state).
- Environment caveat (this host, 2026-11-04): a 1920x1080 client launch can fail with X `BadAlloc` on `X_GLXMakeCurrent` while the GPU is nearly full (`strata` ~15 GiB of 16 GiB). 800x600 and 1280x720 launch fine; this is an environment/GLX resource issue, not a code path difference.
