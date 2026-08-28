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

}
