package com.xamlo.core.engine.graphics.api.gui;

/** Контракт системного буфера обмена для элементов ввода (копирование/вставка текста). */
public interface ISystemClipboard {

    /** Помещает строку в системный буфер обмена. */
    void setString(String text);

    /** Возвращает содержимое системного буфера обмена (пустая строка при отсутствии). */
    String getString();
}
