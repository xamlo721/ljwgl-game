package com.xamlo.core.engine.graphics.viewport;

/**
 * Неизменяемый результат вычисления режима {@link ViewportMode} для конкретной пары
 * «логический холст — физическое окно».
 *
 * <p>Прямоугольник вывода задаётся в координатах физического окна с началом в левом
 * верхнем углу: {@link #getContentX()}, {@link #getContentY()},
 * {@link #getContentWidth()}, {@link #getContentHeight()}. Для {@code glViewport}
 * и {@code glScissor} используйте {@link #getGlContentY()}, потому что OpenGL считает
 * начало координат снизу.</p>
 */
public final class ViewportLayout {

	private final ViewportMode mode;
	private final int logicalWidth;
	private final int logicalHeight;
	private final int effectiveLogicalWidth;
	private final int effectiveLogicalHeight;
	private final int physicalWidth;
	private final int physicalHeight;
	private final int contentX;
	private final int contentY;
	private final int contentWidth;
	private final int contentHeight;
	private final float scaleX;
	private final float scaleY;

	private ViewportLayout(ViewportMode mode, int logicalWidth, int logicalHeight,
			int effectiveLogicalWidth, int effectiveLogicalHeight,
			int physicalWidth, int physicalHeight,
			int contentX, int contentY, int contentWidth, int contentHeight,
			float scaleX, float scaleY) {
		this.mode = mode;
		this.logicalWidth = logicalWidth;
		this.logicalHeight = logicalHeight;
		this.effectiveLogicalWidth = effectiveLogicalWidth;
		this.effectiveLogicalHeight = effectiveLogicalHeight;
		this.physicalWidth = physicalWidth;
		this.physicalHeight = physicalHeight;
		this.contentX = contentX;
		this.contentY = contentY;
		this.contentWidth = contentWidth;
		this.contentHeight = contentHeight;
		this.scaleX = scaleX;
		this.scaleY = scaleY;
	}

	public static ViewportLayout compute(ViewportMode mode, int logicalWidth, int logicalHeight,
			int physicalWidth, int physicalHeight) {
		ViewportMode safeMode = mode == null ? ViewportMode.STRETCH : mode;
		int lw = Math.max(1, logicalWidth);
		int lh = Math.max(1, logicalHeight);
		int pw = Math.max(1, physicalWidth);
		int ph = Math.max(1, physicalHeight);

		double uniform = Math.min((double) pw / lw, (double) ph / lh);
		int contentX;
		int contentY;
		int contentWidth;
		int contentHeight;
		int effectiveWidth;
		int effectiveHeight;
		float sx;
		float sy;

		switch (safeMode) {
			case CONTAIN: {
				contentWidth = Math.max(1, (int) Math.round(lw * uniform));
				contentHeight = Math.max(1, (int) Math.round(lh * uniform));
				contentX = Math.floorDiv(pw - contentWidth, 2);
				contentY = Math.floorDiv(ph - contentHeight, 2);
				effectiveWidth = lw;
				effectiveHeight = lh;
				sx = (float) contentWidth / lw;
				sy = (float) contentHeight / lh;
				break;
			}
			case COVER: {
				double cover = Math.max((double) pw / lw, (double) ph / lh);
				contentWidth = Math.max(1, (int) Math.round(lw * cover));
				contentHeight = Math.max(1, (int) Math.round(lh * cover));
				contentX = Math.floorDiv(pw - contentWidth, 2);
				contentY = Math.floorDiv(ph - contentHeight, 2);
				effectiveWidth = lw;
				effectiveHeight = lh;
				sx = (float) contentWidth / lw;
				sy = (float) contentHeight / lh;
				break;
			}
			case INTEGER_LETTERBOX: {
				int integer = Math.max(1, (int) Math.floor(uniform));
				contentWidth = lw * integer;
				contentHeight = lh * integer;
				contentX = Math.floorDiv(pw - contentWidth, 2);
				contentY = Math.floorDiv(ph - contentHeight, 2);
				effectiveWidth = lw;
				effectiveHeight = lh;
				sx = integer;
				sy = integer;
				break;
			}
			case EXPAND: {
				effectiveWidth = Math.max(lw, (int) Math.round(pw / uniform));
				effectiveHeight = Math.max(lh, (int) Math.round(ph / uniform));
				contentX = 0;
				contentY = 0;
				contentWidth = pw;
				contentHeight = ph;
				sx = (float) pw / effectiveWidth;
				sy = (float) ph / effectiveHeight;
				break;
			}
			case NONE: {
				contentWidth = lw;
				contentHeight = lh;
				contentX = Math.floorDiv(pw - contentWidth, 2);
				contentY = Math.floorDiv(ph - contentHeight, 2);
				effectiveWidth = lw;
				effectiveHeight = lh;
				sx = 1f;
				sy = 1f;
				break;
			}
			case STRETCH:
			default: {
				contentX = 0;
				contentY = 0;
				contentWidth = pw;
				contentHeight = ph;
				effectiveWidth = lw;
				effectiveHeight = lh;
				sx = (float) pw / lw;
				sy = (float) ph / lh;
				break;
			}
		}

		return new ViewportLayout(safeMode, lw, lh, effectiveWidth, effectiveHeight, pw, ph,
				contentX, contentY, contentWidth, contentHeight, sx, sy);
	}

	public ViewportMode getMode() {
		return mode;
	}

	public int getLogicalWidth() {
		return logicalWidth;
	}

	public int getLogicalHeight() {
		return logicalHeight;
	}

	/** Логическая ширина после режима: у {@link ViewportMode#EXPAND} может быть больше базовой. */
	public int getEffectiveLogicalWidth() {
		return effectiveLogicalWidth;
	}

	/** Логическая высота после режима: у {@link ViewportMode#EXPAND} может быть больше базовой. */
	public int getEffectiveLogicalHeight() {
		return effectiveLogicalHeight;
	}

	public int getPhysicalWidth() {
		return physicalWidth;
	}

	public int getPhysicalHeight() {
		return physicalHeight;
	}

	/** Левый край прямоугольника вывода в физических пикселях (начало координат — сверху). */
	public int getContentX() {
		return contentX;
	}

	/** Верхний край прямоугольника вывода в физических пикселях (начало координат — сверху). */
	public int getContentY() {
		return contentY;
	}

	public int getContentWidth() {
		return contentWidth;
	}

	public int getContentHeight() {
		return contentHeight;
	}

	/** Нижний край content rect в системе OpenGL, где начало координат находится снизу. */
	public int getGlContentY() {
		return physicalHeight - contentY - contentHeight;
	}

	public float getScaleX() {
		return scaleX;
	}

	public float getScaleY() {
		return scaleY;
	}

	/** Физическая X-координата (сверху-слева) → логическая X. За границы не зажимается. */
	public float toDesignX(float physicalX) {
		return scaleX == 0f ? 0f : (physicalX - contentX) / scaleX;
	}

	/** Физическая Y-координата (сверху-слева) → логическая Y. За границы не зажимается. */
	public float toDesignY(float physicalY) {
		return scaleY == 0f ? 0f : (physicalY - contentY) / scaleY;
	}

	/** Логическая X → физическая X (сверху-слева). */
	public float toPhysicalX(float designX) {
		return contentX + designX * scaleX;
	}

	/** Логическая Y → физическая Y (сверху-слева). */
	public float toPhysicalY(float designY) {
		return contentY + designY * scaleY;
	}

	/** Занимает ли контент всё физическое окно без полос и обрезки. */
	public boolean isFullWindow() {
		return contentX == 0 && contentY == 0
				&& contentWidth == physicalWidth && contentHeight == physicalHeight;
	}

	@Override
	public String toString() {
		return "ViewportLayout[" + mode + " logical=" + logicalWidth + "x" + logicalHeight
				+ " effective=" + effectiveLogicalWidth + "x" + effectiveLogicalHeight
				+ " physical=" + physicalWidth + "x" + physicalHeight
				+ " content=" + contentX + "," + contentY + " " + contentWidth + "x" + contentHeight
				+ " scale=" + scaleX + "x" + scaleY + "]";
	}
}
