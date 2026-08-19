# Дорожная карта UI-движка (engine-graphics + device layer)

Дата: 2026-08-18. Статус: согласован к исполнению.
Движок планируется **общего назначения** — каждая задача ниже формулируется как универсальная возможность; Minecraft-порт (см. `FORGE_PORT_PLAN.md`) — первый крупный потребитель, но не единственное назначение.

## Приоритетные задачи (P1)

### E1. Клавиатурная навигация и активация
Сегодня: клик ставит фокус на ближайшего фокусируемого предка (`DefaultSceneController.focusNearestFocusable :383–393`), ESC снимает фокус (:103–106), клавиши уходят сфокусированному `IKeyboardHandler`, повторных нажатий нет (GLFW REPEAT не обрабатывается в `KeyboardButtonCallback.java:22–31`).
Что добавить:
- **Tab / Shift+Tab** — цикл по сцене между focusable элементами (порядок дерева или явный tabOrder).
- **Enter/Space активация** сфокусированного элемента (у PushButton уже есть click listeners — активировать их on-press).
- **Стрелки** внутри списков/комбобоксов (ComboBox сейчас только мышь).
- Опционально: доставка key-repeat до виджетов.
Обоснование вне MC: любой desktop/UI-kit обязан поддерживать работу без мыши; для опционных экранов это единственный входной канал.

### E2. Фокус-контур + border/corner рендеринг
API бордеров существует и хранится, но нигде не рисуется (`Widget.setBorder*` :317–346, comment «рендеринг рамки — за счётчиком задач»; grep по renderers'ам = 0 использований cornerRadius/borderSize). Реализовать pass рисования рамки (прямоугольник из сегментов + радиусы) в UIElementRenderer и использовать его как визуализацию фокуса у всех IFocusable (+ состояние disabled визуально, пока только hit-test gate `AbstractScene.java:90–92`).

### E3. Nine-slice sampler и режимы stretch изображений
Сегодня текстуры на виджетах растягиваются FILL-only; enum ImageView имеет FIT/CENTER, но renderer их не читает (javadoc признаёт поддержку pending); ninepatch отсутствует repo-wide. Добавить UV-math режимами: fill / fit / center / **nine-patch** (border insets + углы), применить к ImageView и textured backgrounds всех виджетов.
Потребители: любые темизированные кнопки/панели с состояниями (normal/hover/disabled полосы одной атлас-карты), включая MC-кнопки (две половины u[0..w/2]∪u[200−w/2..200], полосы v=46/66/86).

### E4. Drag&drop: типизированный payload и ghost-preview
Контракт DnD сейчас несёт только элемент+координаты (`IDraggable`/`IDropTarget`, callback'и без данных) — пользовательский контракт приходится кодировать в closure'ах listeners'а. Нет механизма перетаскиваемого «призрака»: dragged widget сам себя двигает через resize/setPosition из onDrag.
Добавить: поле Object payload на drag gesture (источник задаёт, цель проверяет перед accept) + автоматический clone-элемент за курсором на отдельном z-level во время DRAG. Контроллер уже имеет state machine (:309–377), device layer порождает gesture после 4px порога (`DeviceController.java:130–137`).
Потребители: любой item-based UI (слотовые инвентари MC первым делом), reorder списков, редакторы сцен.

### E5. Скроллбары для ScrollArea
Сегодня скроллинг только колесом/программно, никакого визуального индикатора позиции нет. Добавить виджеты scrollbar track/thumb (min thumb size ~32px, wheel step = половина высоты слота контента, drag-multiplier ≈ (bottom−top)²/contentHeight как у MC GuiSlot :148–329). Потребитель любого прокручиваемого списка — обязателен до порта экранов опций.

### E6. Modal key-capture примитив
Универсальный паттерн «захвата следующего ввода»: объект-цель вооружается → следующее клавишное событие коммитит значение / ESC отменяет в empty → debounce-stamp (~20 мс), чтобы само событие не запустило глобальные шорткаты сразу + колбэк детекции конфликтов (двойные назначения). Реализовать в контроллере сцены; потребует лишь хука на key routing.
Прямой потребитель: экран привязки клавиш; косвенный — любой remappable action layer приложения.

### E7. Ремаппабельный реестр действий (action registry)
Механика уровня device layer: регистрация действия при конструировании (список + hash по коду), dual API one-shot edge `isPressed()` vs held polling `getIsKeyPressed()`, negative mouse codes convention (−100 = левая кнопка…), unpressAllKeys на loss of focus, rebuild index после ребинда, плоский persistence-формат `"name_<desc>:<code>"`. Содержимое таблицы биндов конкретного приложения живёт там же, где и приложение; движок даёт только механизм + привязку к key routing контроллера сцены.

## Вторичные задачи (P2)

### E8. § color-code parser в text pipeline
Парсер готов как чистая библиотека (`api/gui/richtext`). Интеграция в TextElementRenderer **отложена** по решению владельца проекта.
Парсер inline-форматов (§0-f цвета+тёмые варианты, k random same-width swap, l bold double-draw, m strikethrough, n underline, o italic, r reset; shadow pass ×¼ darken; word-wrap с пересборкой активных кодов при разрыве строки). Реализация как препасс → список сегментов (text,color,bold,…), новые spec-типы для TextElementRenderer поверх существующего multiline path (TextLineSpec уже несёт per-line font/color). Потребители: чат/тултипы/имена предметов, но пригодится любому rich-text'у.

### E9. Пропуск resize окна в GUI tree
Логическое пространство жёстко 1920×1080 (ClipContexts.WINDOW_WIDTH/HEIGHT :18–19, ortho константы обоих рендереров); framebuffer callback только меняет окно (`LJWGLWindow.resize :101–105`). Добавить событие → контроллеру → re-layout хук активного контента + настраиваемое логическое разрешение (аналог MC ScaledResolution, `Minecraft.java:1607–1622` re-init при ресайзе). Блокирует все крупные UI-фичи дальше.

### E10. Мелкие фиксы и доработки каталога
- **Line** сейчас рисуется bbox-квадратом фона вместо штриха — реализовать настоящий line pass (нужен и для HUD-элементов).
- **Иконка+текст**: поля icon/iconPos/iconSpacing у PushButton хранятся, не рисуются (grep getIcon() = только accessors) — подключить к render path через ImageView/FIT.
- **Disabled visuals** у всех виджетов (цвета хранятся, не красятся; Slider вообще без enabled-check'а).
- **TabControl** не является IClippingElement — перелив видимой страницы за границы не обрезается (contrast ScrollArea).
- **Dead code**: WidgetClickEvent нигде не инстанцируется (listener MainMenuController молчит); Anonymous debug instances в рендерерах (:33–35 / :79–81) — разобрать.
- Атласы шрифтов: нет вертикального overflow check в GlyphGenerator (x-wrap есть, y — нет), лимит 512×512 page hard-coded; продумать capacity/resize при пиксельном режиме.

## Порядок исполнения
P1 блоком: E1 → E2 (один раунд «клавиатура+фокус») → E3 → E4+E5 (раунд DnD/скролла) → E6+E7 (раунд ввода). P2 подтягивать по мере потребностей (E8 §-парсер — до чата/тултипов; E9 resize — как можно раньше, блокирует крупные фичи; E10 точечно). Каждая задача = отдельный коммит с headless тестами и живым smoke test, как раунды тултипов/TextBlock.
