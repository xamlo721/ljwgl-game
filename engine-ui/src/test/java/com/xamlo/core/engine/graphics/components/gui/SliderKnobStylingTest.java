package com.xamlo.core.engine.graphics.components.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

public class SliderKnobStylingTest {

    private static final float EPS = 0.0001f;

    @Test
    public void defaultGeometryMathUnchangedForCustomRange() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        assertEquals(18, slider.getKnobSize(), "размер бегунка по умолчанию не изменился");
        assertEquals(6f, slider.getTrackPad(), EPS, "отступ трека по умолчанию не изменился");

        // min=10, max=90, value=50 → fraction ровно 0.5; геометрия 206x40 как в исходной формуле с pad=6, size=18.
        slider.resize(new UIElementGeometry(0, 0, 206, 40));
        slider.setMinValue(10f);
        slider.setMaxValue(90f);
        slider.setValue(50f);

        int expectedKnobX = 6 + Math.round(0.5f * (206 - 12 - 18));
        assertEquals(expectedKnobX, slider.knob.getGeometry().getXCoord());
        assertEquals((40 - 18) / 2, slider.knob.getGeometry().getYCoord(), "бегунок центрирован по высоте трека");
        assertEquals(18, slider.knob.getGeometry().getWidth());
        // Симметричная середина диапазона даёт fill ровно 0.5: центр бегунка на середине трека.
        assertEquals(0.5f, slider.getFillFraction(), EPS);
    }

    @Test
    public void customKnobSizeAndPaddingProduceExpectedBounds() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        slider.resize(new UIElementGeometry(0, 0, 200, 40));
        slider.setKnobSize(30);
        slider.setTrackPad(10f);
        slider.setValue(50f); // min=0, max=100 → fraction 0.5; usable = 200 - 2*10 - 30 = 150

        int expectedKnobX = 10 + Math.round(0.5f * (200 - 20 - 30));
        UIElementGeometry knobGeo = slider.knob.getGeometry();
        assertEquals(expectedKnobX, knobGeo.getXCoord());
        assertEquals((40 - 30) / 2, knobGeo.getYCoord(), "бегунок центрирован по высоте при нестандартном размере");
        assertEquals(30, knobGeo.getWidth());
        assertEquals(30, knobGeo.getHeight());
        assertTrue(knobGeo.getXCoord() >= 10 && knobGeo.getXCoord() + 30 <= 200 - 10,
                "бегунок целиком находится в рабочей зоне трека");
        assertEquals(0.5f, slider.getFillFraction(), EPS, "fill учитывает новый pad и размер бегунка");
    }

    @Test
    public void invalidSizeAndPaddingValuesAreIgnored() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        slider.resize(new UIElementGeometry(0, 0, 200, 40));
        slider.setKnobSize(24);
        slider.setTrackPad(8f);
        UIElementGeometry before = slider.knob.getGeometry();

        // Неположительный размер и отрицательный отступ сохраняют текущие значения.
        slider.setKnobSize(0);
        slider.setKnobSize(-5);
        assertEquals(24, slider.getKnobSize());
        slider.setTrackPad(-1f);
        assertEquals(8f, slider.getTrackPad(), EPS);

        UIElementGeometry after = slider.knob.getGeometry();
        assertEquals(before.getXCoord(), after.getXCoord(), "игнорируемые значения не двигают бегунок");
        assertEquals(before.getYCoord(), after.getYCoord());
        assertEquals(before.getWidth(), after.getWidth());
        assertEquals(before.getHeight(), after.getHeight());
    }

    @Test
    public void getKnobReturnsLiveObjectReflectingRestyling() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        NonInteractiveQuad knob = slider.getKnob();
        assertSame(knob, slider.getKnob(), "одни и те же живые объекты, а не копия");

        Color customColor = new Color(10, 20, 30);
        knob.setBackgroundColor(customColor);
        assertSame(customColor, knob.getBackgroundColor(), "цвет меняется через существующие методы Widget'а");

        // Последовательные перестройки видны именно на захваченном объекте.
        slider.resize(new UIElementGeometry(5, 7, 300, 50));
        slider.setValue(90f); // fraction 0.9; usable = 300 - 12 - 18 = 270 → x = 6 + round(243) = 249
        assertEquals(6 + Math.round(0.9f * (300 - 12 - 18)), knob.getGeometry().getXCoord());
        assertEquals((50 - 18) / 2, knob.getGeometry().getYCoord());

        slider.setTrackPad(12f);
        slider.setKnobSize(20);
        slider.setValue(40f); // fraction 0.4; usable = 300 - 24 - 20 = 256 → x = 12 + round(102.4) = 114
        assertEquals(12 + Math.round(0.4f * (300 - 24 - 20)), knob.getGeometry().getXCoord());
        assertEquals((50 - 20) / 2, knob.getGeometry().getYCoord());
        assertEquals(20, knob.getGeometry().getWidth(), "последний repositionKnob применился к тому же объекту");
    }

    @Test
    public void listenerStillFiresCorrectlyAfterRestyling() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        slider.resize(new UIElementGeometry(0, 0, 200, 30));
        AtomicInteger events = new AtomicInteger();
        AtomicReference<Float> lastReported = new AtomicReference<>();
        slider.setChangeListener((s, value) -> {
            lastReported.set(value);
            events.incrementAndGet();
        });

        // Перестиллинг сам по себе событий не генерирует.
        slider.setKnobSize(26);
        slider.setTrackPad(9f);
        assertEquals(0, events.get());

        slider.setValue(42f);
        assertEquals(1, events.get());
        assertEquals(42f, lastReported.get(), EPS);

        // Повторное то же значение и смена границ (значение внутри них) новых событий не дают.
        slider.setValue(42f);
        slider.setMinValue(-8f);
        slider.setMaxValue(112f);
        assertEquals(1, events.get(), "повторный set того же значения и смена границ события не дают");
    }

    @Test
    public void nonSquareKnobOnHorizontalTrackPositionsExactly() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        slider.resize(new UIElementGeometry(0, 0, 200, 40));
        slider.setKnobSize(8, 28); // Узкая вертикальная «бар-ручка» на горизонтальном треке
        assertEquals(8, slider.getKnobWidth());
        assertEquals(28, slider.getKnobHeight());
        assertEquals(-1, slider.getKnobSize(), "у неквадратного бегунка общего размера нет");

        slider.setValue(50f); // min=0, max=100 → fraction ровно 0.5; usable = 200 - 12 - 8 = 180 (вычитается только ширина)
        UIElementGeometry geo = slider.knob.getGeometry();
        assertEquals(6 + Math.round(0.5f * 180), geo.getXCoord(), "x считается из usable без учёта высоты бегунка");
        assertEquals((40 - 28) / 2, geo.getYCoord(), "центрирование по высоте использует высоту бегунка");
        assertEquals(8, geo.getWidth());
        assertEquals(28, geo.getHeight());
        assertTrue(geo.getXCoord() >= 6 && geo.getXCoord() + 8 <= 200 - 6,
                "бегунок целиком находится в рабочей зоне трека");
        assertEquals(0.5f, slider.getFillFraction(), EPS, "fill учитывает размер вдоль оси движения");
    }

    @Test
    public void partiallyInvalidArgsApplyPerComponent() {
        Slider slider = new Slider(EnumOrientation.HORIZONTAL);
        slider.resize(new UIElementGeometry(0, 0, 200, 40));

        // Отрицательная ширина игнорируется отдельно и сразу применяется высота.
        slider.setKnobSize(-5, 20);
        assertEquals(18, slider.getKnobWidth(), "отрицательная ширина оставляет текущую ширину");
        assertEquals(20, slider.getKnobHeight());
        UIElementGeometry geo = slider.knob.getGeometry();
        assertEquals(6, geo.getXCoord(), "value 0 → x равен trackPad");
        assertEquals((40 - 20) / 2, geo.getYCoord());
        assertEquals(18, geo.getWidth());
        assertEquals(20, geo.getHeight());

        // Симметрично: корректная ширина при некорректной высоте меняет только ширину.
        slider.setKnobSize(26, -7);
        assertEquals(26, slider.getKnobWidth());
        assertEquals(20, slider.getKnobHeight());
        assertEquals(26, slider.knob.getGeometry().getWidth());
        assertEquals(20, slider.knob.getGeometry().getHeight());

        // Обе составляющие невалидны — геометрия бегунка вообще не пересчитывается.
        UIElementGeometry before = slider.knob.getGeometry();
        slider.setKnobSize(-1, -2);
        UIElementGeometry after = slider.knob.getGeometry();
        assertEquals(before.getXCoord(), after.getXCoord());
        assertEquals(before.getYCoord(), after.getYCoord());
        assertEquals(before.getWidth(), after.getWidth());
        assertEquals(before.getHeight(), after.getHeight());

        // Одноаргументный сеттер возвращает квадратную форму; общий размер снова осмыслен.
        slider.setKnobSize(24);
        assertEquals(24, slider.getKnobWidth());
        assertEquals(24, slider.getKnobHeight());
        assertEquals(24, slider.getKnobSize());
    }

    @Test
    public void nonSquareKnobVerticalOrientationIsSymmetric() {
        Slider slider = new Slider(EnumOrientation.VERTICAL);
        slider.resize(new UIElementGeometry(0, 0, 40, 200)); // Высокий вертикальный трек
        slider.setKnobSize(28, 8); // Широкая плоская «бар-ручка», движется вдоль Y

        slider.setValue(50f); // fraction ровно 0.5; usableY = 200 - 12 - 8 = 180 (вычитается только высота)
        UIElementGeometry geo = slider.knob.getGeometry();
        assertEquals((40 - 28) / 2, geo.getXCoord(), "центрирование по ширине использует ширину бегунка");
        assertEquals(6 + Math.round(0.5f * 180), geo.getYCoord(), "y считается из usable без учёта ширины бегунка");
        assertEquals(28, geo.getWidth());
        assertEquals(8, geo.getHeight());
        assertTrue(geo.getYCoord() >= 6 && geo.getYCoord() + 8 <= 200 - 6,
                "бегунок целиком находится в рабочей зоне трека");
        assertEquals(0.5f, slider.getFillFraction(), EPS, "fill учитывает высоту вдоль оси движения");

        // Смена ориентации переиспользует те же размеры; трек уже бегунка — usable зажимается до нуля.
        slider.resize(new UIElementGeometry(0, 0, 30, 200));
        slider.setOrientation(EnumOrientation.HORIZONTAL);
        geo = slider.knob.getGeometry();
        assertEquals(6, geo.getXCoord(), "usableX упирается в ноль → x равен trackPad");
        assertEquals((200 - 8) / 2, geo.getYCoord());
        assertEquals(28, geo.getWidth());
    }

    @Test
    public void untouchedSliderStaysSquareDefault() {
        Slider slider = new Slider(); // Никаких вызовов стилей вообще не было
        slider.resize(new UIElementGeometry(0, 0, 201, 41)); // Нечёткая геометрия для точных целочисленных проверок
        slider.setMaxValue(100f); // Те же границы по умолчанию; сам resize детей не перекладывает — нужен любой сеттер
        assertEquals(18, slider.getKnobSize(), "по умолчанию общий размер осмыслен и прежний");
        assertEquals(slider.getKnobWidth(), slider.getKnobHeight());

        UIElementGeometry geo = slider.knob.getGeometry();
        assertEquals(6, geo.getXCoord(), "value 0 → бегунок на trackPad");
        assertEquals((41 - 18) / 2, geo.getYCoord());
        assertEquals(18, geo.getWidth(), "по умолчанию квадратный 18x18, как до расширения API");
        assertEquals(18, geo.getHeight());
    }

}
