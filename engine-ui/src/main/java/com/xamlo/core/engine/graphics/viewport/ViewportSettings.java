package com.xamlo.core.engine.graphics.viewport;

import com.xamlo.core.engine.graphics.components.gui.ClipContexts;

/**
 * Глобальное состояние логического пространства UI (E9): активная сетка, режим отображения
 * и текущий {@link ViewportLayout}. По умолчанию активная сетка null — legacy-режим:
 * рендереры и клип-математика работают с историческими константами {@link ClipContexts},
 * поведение побайтово как до введения вьюпорта. Режим включается явным вызовом
 * {@code setLogicalViewport(...)} у контроллера сцены (опционально приложением), после чего
 * ортоматрицы/клип берут размер заданной сетки вместо зашитых констант.
 *
 * <p>Состояние читается с рендер-потока и с потока диспетчеризации ввода, поэтому
 * изменяемые поля объявлены volatile. {@link ViewportLayout} — неизменяемый снимок.</p>
 */
public final class ViewportSettings {

	/** Активная сетка; null = legacy-режим без опционального ресайза GUI. */
	private static volatile LogicalViewport active = null;
	private static volatile ViewportMode mode = ViewportMode.STRETCH;
	private static volatile int physicalWidth = ClipContexts.WINDOW_WIDTH;
	private static volatile int physicalHeight = ClipContexts.WINDOW_HEIGHT;
	private static volatile ViewportLayout layout = ViewportLayout.compute(
			ViewportMode.STRETCH, ClipContexts.WINDOW_WIDTH, ClipContexts.WINDOW_HEIGHT,
			ClipContexts.WINDOW_WIDTH, ClipContexts.WINDOW_HEIGHT);

	private ViewportSettings() {
	}

	public static void setActive(LogicalViewport viewport) {
		active = viewport;
		if (viewport == null) {
			mode = ViewportMode.STRETCH;
		}
		recompute();
	}

	public static LogicalViewport getActive() {
		return active;
	}

	public static boolean isActive() {
		return active != null;
	}

	/** Текущий режим отображения; null трактуется как {@link ViewportMode#STRETCH}. */
	public static void setMode(ViewportMode nextMode) {
		mode = nextMode == null ? ViewportMode.STRETCH : nextMode;
		recompute();
	}

	public static ViewportMode getMode() {
		return mode;
	}

	/** Обновляет физический размер окна и пересчитывает layout. */
	public static void setPhysicalSize(int width, int height) {
		int w = Math.max(1, width);
		int h = Math.max(1, height);
		if (w == physicalWidth && h == physicalHeight) {
			return;
		}
		physicalWidth = w;
		physicalHeight = h;
		recompute();
	}

	public static int getPhysicalWidth() {
		return physicalWidth;
	}

	public static int getPhysicalHeight() {
		return physicalHeight;
	}

	public static ViewportLayout getLayout() {
		return layout;
	}

	/** Ширина пространства отрисовки: эффективная для активного режима. */
	public static int effectiveLogicalWidth() {
		return layout.getEffectiveLogicalWidth();
	}

	/** Высота пространства отрисовки: эффективная для активного режима. */
	public static int effectiveLogicalHeight() {
		return layout.getEffectiveLogicalHeight();
	}

	/** Физическая X-координата (сверху-слева) → логическая X текущего layout. */
	public static float toDesignX(float physicalX) {
		return layout.toDesignX(physicalX);
	}

	/** Физическая Y-координата (сверху-слева) → логическая Y текущего layout. */
	public static float toDesignY(float physicalY) {
		return layout.toDesignY(physicalY);
	}

	/** Сброс в legacy-состояние: без активной сетки, {@code STRETCH}, окно 1920×1080. */
	public static void reset() {
		active = null;
		mode = ViewportMode.STRETCH;
		physicalWidth = ClipContexts.WINDOW_WIDTH;
		physicalHeight = ClipContexts.WINDOW_HEIGHT;
		recompute();
	}

	private static void recompute() {
		LogicalViewport v = active;
		int lw = v == null ? ClipContexts.WINDOW_WIDTH : v.getLogicalWidth();
		int lh = v == null ? ClipContexts.WINDOW_HEIGHT : v.getLogicalHeight();
		layout = ViewportLayout.compute(mode, lw, lh, physicalWidth, physicalHeight);
	}
}
