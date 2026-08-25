package com.xamlo.core.engine.graphics.api.gui;

import com.xamlo.engine.api.resources.ITextureResource;

/**
 * Нейтральный «рукоятный» тип текстурного ресурса для UI-слоя: интерфейс не знает ни про OpenGL,
 * ни про конкретные реализации загрузки. Любая текстура движка (PNG-загрузка, шрифтовые атласы...)
 * реализует этот маркер и может передаваться в виджеты без привязки к графическому бэкенду.
 */
public interface ITextureHandle extends ITextureResource<String> {
}
