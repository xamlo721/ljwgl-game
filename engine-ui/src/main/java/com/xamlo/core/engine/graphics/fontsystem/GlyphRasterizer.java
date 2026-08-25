package com.xamlo.core.engine.graphics.fontsystem;

import java.awt.Font;

import com.xamlo.core.engine.graphics.font.GlyphPage;

/**
 * Шов между чистым шрифтовым API (engine-ui) и растеризующим бэкендом (engine-graphics):
 * реализация знает про AWT-растр, PNG-атласы и загрузку в GPU, а {@code UnicodeGlyphFont}
 * лишь вызывает её через зарегистрированный экземпляр. Без регистрации действует прямой
 * путь к встроенной генерации — поведение по умолчанию сохраняется.
 */
public interface GlyphRasterizer {

    /**
     * Растрирует глиф codePoint из указанного AWT-шрифта на страницу атласа.
     *
     * @param codePoint код символа
     * @param face      исходный AWT-шрифт
     * @param sizePx    размер страницы в пикселях
     * @param margin    отступ глифа внутри ячейки
     * @param spacing   межглифовый интервал
     * @param antiAlias сглаживание раstra
     * @return страница с метриками и текстурой глифа
     */
    GlyphPage rasterize(int codePoint, Font face, int sizePx, int margin, int spacing, boolean antiAlias);
}
