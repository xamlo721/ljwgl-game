package com.xamlo.core.engine.graphics.api.gui;

/**
 * Системный буфер обмена для UI-слоя без привязки к конкретному оконному бэкенду.
 * Реализация подставляется графическим модулем при старте движка ({@link #register});
 * до регистрации действует безопасное null-операционное поведение, так что чистые
 * тесты виджетов не требуют ни GLFW, ни окна.
 */
public final class SystemClipboard {

    /** Пустая реализация: запись игнорируется, чтение возвращает пустую строку. */
    public static final ISystemClipboard NOOP = new ISystemClipboard() {
        @Override
        public void setString(String text) {
        }

        @Override
        public String getString() {
            return "";
        }
    };

    private static volatile ISystemClipboard impl = NOOP;

    private SystemClipboard() {
    }

    /** Подменяет активную реализацию (вызывается один раз графическим бэкендом). */
    public static void register(ISystemClipboard replacement) {
        if (replacement != null) {
            impl = replacement;
        }
    }

    public static ISystemClipboard getActive() {
        return impl;
    }

    public static void setString(String text) {
        impl.setString(text);
    }

    public static String getString() {
        return impl.getString();
    }
}
