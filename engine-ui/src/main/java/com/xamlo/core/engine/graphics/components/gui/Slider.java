package com.xamlo.core.engine.graphics.components.gui;

import com.xamlo.core.engine.graphics.api.gui.IActivatable;
import com.xamlo.core.engine.graphics.api.gui.IColor;
import com.xamlo.core.engine.graphics.api.gui.IDragListener;
import com.xamlo.core.engine.graphics.api.gui.IDraggable;
import com.xamlo.core.engine.graphics.api.gui.IDropTarget;
import com.xamlo.core.engine.graphics.api.gui.ISliderChangeListener;
import com.xamlo.core.engine.graphics.api.gui.elements.ISlider;
import com.xamlo.core.engine.graphics.components.gui.EnumOrientation;

/**
 * Слайдер: трек с заполнением до бегунка + перетаскивание мышью. Встроенный drag-слушатель
 * переводит позицию курсора в значение со шагом; его не следует заменять через setDragListener().
 */
public class Slider extends Widget implements ISlider, IDraggable, IActivatable {

    protected static final Color DEFAULT_FILL_COLOR = new Color(72, 140, 220);
    protected static final Color DEFAULT_DISABLED_FILL_COLOR = new Color(112, 112, 120);
    protected static final Color DEFAULT_DISABLED_TRACK_COLOR = new Color(28, 28, 34, 220);
    /** Размер бегунка по умолчанию в пикселях. */
    protected static final int DEFAULT_KNOB_SIZE = 18;
    /** Внутренний отступ трека до края бегунка по умолчанию. */
    protected static final float DEFAULT_TRACK_PAD = 6f;

    protected float value;
    protected float minValue;
    protected float maxValue;
    protected float step;
    protected EnumOrientation orientation;
    protected NonInteractiveQuad knob;
    protected Color fillColor;
    protected Color enabledKnobColor;
    protected Color disabledColor;
    /** Размеры бегунка по каждой оси в пикселях; настраиваются через setKnobSize(). */
    protected int knobWidth = DEFAULT_KNOB_SIZE;
    protected int knobHeight = DEFAULT_KNOB_SIZE;
    /** Внутренний отступ трека до края бегунка; настраивается через setTrackPad(). */
    protected float trackPad = DEFAULT_TRACK_PAD;
    protected IDragListener activeDragListener;
    protected ISliderChangeListener changeListener;

    public Slider() {
        this(EnumOrientation.HORIZONTAL);
    }

    public Slider(EnumOrientation orientation) {
        super();
        this.value = 0f;
        this.minValue = 0f;
        this.maxValue = 100f;
        this.step = 1f;
        this.orientation = orientation == null ? EnumOrientation.HORIZONTAL : orientation;
        this.fillColor = DEFAULT_FILL_COLOR;
        this.backgroundColor = new Color(38, 38, 46, 220);

        this.knob = new NonInteractiveQuad();
        this.enabledKnobColor = new Color(235, 235, 235, 230);
        this.knob.setBackgroundColor(this.enabledKnobColor);
        addChild(this.knob);

        this.activeDragListener = new IDragHandler();

        repositionKnob();
    }

    @Override
    public void setValue(float value) {
        float snapped = snap(clampToRange(value));
        if (snapped != this.value) {
            this.value = snapped;
            repositionKnob();
            fireChange();
        }
    }

    @Override
    public float getValue() {
        return this.value;
    }

    /** Границы меняются независимо; текущее значение всегда удерживается внутри фактического диапазона. */
    @Override
    public void setMinValue(float minValue) {
        this.minValue = minValue;
        clampValueToRange();
        repositionKnob();
    }

    @Override
    public float getMinValue() {
        return this.minValue;
    }

    /** Границы меняются независимо; текущее значение всегда удерживается внутри фактического диапазона. */
    @Override
    public void setMaxValue(float maxValue) {
        this.maxValue = maxValue;
        clampValueToRange();
        repositionKnob();
    }

    @Override
    public float getMaxValue() {
        return this.maxValue;
    }

    /** Шаг должен быть положительным; иначе сохраняется текущий/единичный. */
    @Override
    public void setStep(float step) {
        if (step > 0f) {
            this.step = step;
        }
    }

    @Override
    public float getStep() {
        return this.step;
    }

    @Override
    public void setOrientation(EnumOrientation orientation) {
        this.orientation = orientation == null ? EnumOrientation.HORIZONTAL : orientation;
        repositionKnob();
    }

    @Override
    public EnumOrientation getOrientation() {
        return this.orientation;
    }

    public void setChangeListener(ISliderChangeListener listener) {
        this.changeListener = listener;
    }

    /** Доля заполнения трека до центра бегунка — для рендерера GUI-элементов. */
    @Override
    public float getFillFraction() {
        float range = maxValue - minValue;
        if (range <= 0f) {
            return 0f;
        }
        boolean horizontal = isHorizontal();
        int length = horizontal ? getGeometry().getWidth() : getGeometry().getHeight();
        // Размер вдоль оси движения: ширина для горизонтального трека, высота — для вертикального.
        int alongAxis = horizontal ? knobWidth : knobHeight;
        if (length <= alongAxis + trackPad * 2f) {
            return 0f;
        }
        float fraction = (value - minValue) / range;
        float knobCenterLocal = trackPad + fraction * (length - trackPad * 2f - alongAxis) + alongAxis / 2f;
        return Math.max(0f, Math.min(1f, knobCenterLocal / length));
    }

    @Override
    public Color getFillColor() {
        return isEnabled() ? fillColor : effectiveDisabledColor();
    }

    @Override
    public IColor getBackgroundColor() {
        return isEnabled() ? super.getBackgroundColor() : DEFAULT_DISABLED_TRACK_COLOR;
    }

    public void setFillColor(Color color) {
        this.fillColor = color == null ? DEFAULT_FILL_COLOR : color;
    }

    @Override
    public void setEnabled(boolean enabled) {
        if (this.isEnable == enabled) {
            return;
        }
        this.isEnable = enabled;
        if (enabled) {
            this.knob.setBackgroundColor(this.enabledKnobColor);
        } else {
            IColor currentKnobColor = this.knob.getBackgroundColor();
            if (currentKnobColor instanceof Color color) {
                this.enabledKnobColor = color;
            }
            this.knob.setBackgroundColor(effectiveDisabledColor());
        }
    }

    @Override
    public boolean isEnabled() {
        return this.isEnable;
    }

    @Override
    public void setDisabledColor(IColor color) {
        this.disabledColor = toColor(color);
        if (!isEnabled()) {
            this.knob.setBackgroundColor(effectiveDisabledColor());
        }
    }

    @Override
    public IColor getDisabledColor() {
        return this.disabledColor;
    }

    private Color effectiveDisabledColor() {
        return this.disabledColor == null ? DEFAULT_DISABLED_FILL_COLOR : this.disabledColor;
    }

    private static Color toColor(IColor color) {
        if (color == null || color instanceof Color) {
            return (Color) color;
        }
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha());
    }

    /** Квадратный размер бегунка в пикселях; неположительное значение игнорируется, текущий сохраняется. */
    public void setKnobSize(int size) {
        setKnobSize(size, size);
    }

    /**
     * Независимые размеры бегунка по осям в пикселях: допускает неквадратную форму.
     * Неположительная составляющая игнорируется отдельно от другой; без фактических изменений
     * геометрия бегунка не пересчитывается.
     */
    public void setKnobSize(int widthPx, int heightPx) {
        boolean changed = false;
        if (widthPx > 0 && widthPx != this.knobWidth) {
            this.knobWidth = widthPx;
            changed = true;
        }
        if (heightPx > 0 && heightPx != this.knobHeight) {
            this.knobHeight = heightPx;
            changed = true;
        }
        if (changed) {
            repositionKnob();
        }
    }

    /** Общий размер бегунка в пикселях; -1, если ширина и высота различаются. */
    public int getKnobSize() {
        return knobWidth == knobHeight ? knobWidth : -1;
    }

    public int getKnobWidth() {
        return this.knobWidth;
    }

    public int getKnobHeight() {
        return this.knobHeight;
    }

    /** Внутренний отступ трека до края бегунка; отрицательный игнорируется, текущий сохраняется. */
    public void setTrackPad(float pad) {
        if (pad >= 0f && pad != this.trackPad) {
            this.trackPad = pad;
            repositionKnob();
        }
    }

    public float getTrackPad() {
        return this.trackPad;
    }

    /** Сами квад-бегунок: позволяет менять его цвет/прозрачность без рефлексии или подкласса. */
    public NonInteractiveQuad getKnob() {
        return this.knob;
    }

    private boolean isHorizontal() {
        return orientation != EnumOrientation.VERTICAL;
    }

    /** Позиционирует бегунок внутри текущей геометрии согласно значению и ориентации. */
    protected void repositionKnob() {
        float range = maxValue - minValue;
        float fraction = range > 0f ? clampUnit((value - minValue) / range) : 0f;

        int w = getGeometry().getWidth();
        int h = getGeometry().getHeight();
        // Вдоль оси движения вычитается размер бегунка по этой же оси; центр — по перпендикулярной.
        if (isHorizontal()) {
            int usable = Math.max(0, w - (int) (trackPad * 2f) - knobWidth);
            int x = (int) Math.round(trackPad + fraction * usable);
            int y = Math.max(0, (h - knobHeight) / 2);
            knob.resize(new UIElementGeometry(x, y, knobWidth, knobHeight));
        } else {
            int usable = Math.max(0, h - (int) (trackPad * 2f) - knobHeight);
            int y = (int) Math.round(trackPad + fraction * usable);
            int x = Math.max(0, (w - knobWidth) / 2);
            knob.resize(new UIElementGeometry(x, y, knobWidth, knobHeight));
        }
    }

    private void fireChange() {
        if (changeListener != null) {
            changeListener.onChanged(this, value);
        }
    }

    /** Переводит абсолютную координату курсора в значение с шагом и диапазоном. */
    protected float positionToValue(float absoluteCoord) {
        boolean horizontal = isHorizontal();
        float startAbs = horizontal ? getAbsX() : getAbsY();
        int length = horizontal ? getGeometry().getWidth() : getGeometry().getHeight();
        if (length <= 0) {
            return minValue;
        }
        float rawFraction = clampUnit((absoluteCoord - startAbs) / length);
        float range = maxValue - minValue;
        return snap(minValue + rawFraction * range);
    }

    private float snap(float v) {
        if (step <= 0f) {
            return v;
        }
        return Math.round(v / step) * step;
    }

    private float clampToRange(float v) {
        return Math.max(minValue, Math.min(maxValue, v));
    }

    private static float clampUnit(float f) {
        return Math.max(0f, Math.min(1f, f));
    }

    /** Держит значение внутри фактического диапазона; при инвертированных границах берёт ближайшую из них. */
    private void clampValueToRange() {
        float low = Math.min(minValue, maxValue);
        float high = Math.max(minValue, maxValue);
        if (value < low || value > high) {
            value = Math.max(low, Math.min(high, value));
        }
    }

    /** По умолчанию слушатель не заменяется: null возвращает встроенную логику слайдера. */
    @Override
    public void setDragListener(IDragListener listener) {
        this.activeDragListener = (listener == null) ? new IDragHandler() : listener;
    }

    /** Возвращает активный drag-слушатель: по умолчанию встроенная логика слайдера. */
    @Override
    public IDragListener getDragListener() {
        return this.activeDragListener;
    }

    /** Встроенное поведение перетаскивания бегунка. */
    protected class IDragHandler implements IDragListener {

        @Override
        public void onDragStart(IDraggable element, float xCoord, float yCoord) {
            // Без состояния: каждая позиция DRAG независимо переводится в значение.
        }

        @Override
        public void onDrag(IDraggable element, float xCoord, float yCoord, float deltaX, float deltaY) {
            if (!isEnabled()) {
                return;
            }
            boolean horizontal = isHorizontal();
            float coord = horizontal ? xCoord : yCoord;
            setValue(positionToValue(coord));
        }

        @Override
        public void onDrop(IDraggable element, IDropTarget target, float xCoord, float yCoord) {
        }

        @Override
        public void onDragEnd(IDraggable element, float xCoord, float yCoord) {
        }

        @Override
        public void onDragEnterTarget(IDraggable element, IDropTarget target) {
        }

        @Override
        public void onDragLeaveTarget(IDraggable element, IDropTarget target) {
        }

    }

}
