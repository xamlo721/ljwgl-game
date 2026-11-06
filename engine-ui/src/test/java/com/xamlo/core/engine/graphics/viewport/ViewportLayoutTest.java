package com.xamlo.core.engine.graphics.viewport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ViewportLayoutTest {

	private static final float EPS = 1e-4f;

	@Test
	void stretchFillsWindowAndScalesAxesIndependently() {
		ViewportLayout layout = ViewportLayout.compute(ViewportMode.STRETCH, 1920, 1080, 2560, 1080);

		assertTrue(layout.isFullWindow());
		assertEquals(0, layout.getContentX());
		assertEquals(0, layout.getContentY());
		assertEquals(2560, layout.getContentWidth());
		assertEquals(1080, layout.getContentHeight());
		assertEquals(2560f / 1920f, layout.getScaleX(), EPS);
		assertEquals(1f, layout.getScaleY(), EPS);
		assertEquals(1920f, layout.toDesignX(2560f), EPS);
		assertEquals(1080f, layout.toDesignY(1080f), EPS);
	}

	@Test
	void containCentersContentAndKeepsProportions() {
		ViewportLayout layout = ViewportLayout.compute(ViewportMode.CONTAIN, 1920, 1080, 2560, 1080);

		assertFalse(layout.isFullWindow());
		assertEquals(1f, layout.getScaleX(), EPS);
		assertEquals(1f, layout.getScaleY(), EPS);
		assertEquals(1920, layout.getContentWidth());
		assertEquals(1080, layout.getContentHeight());
		assertEquals(320, layout.getContentX());
		assertEquals(0, layout.getContentY());
		assertEquals(0f, layout.toDesignX(320f), EPS);
		assertEquals(1920f, layout.toDesignX(2240f), EPS);
		assertEquals(-320f, layout.toDesignX(0f), EPS);
		assertEquals(2240f, layout.toDesignX(2560f), EPS);
	}

	@Test
	void coverFillsWindowAndCropsTheLongAxis() {
		ViewportLayout layout = ViewportLayout.compute(ViewportMode.COVER, 1920, 1080, 2560, 1080);

		assertFalse(layout.isFullWindow());
		assertEquals(2560, layout.getContentWidth());
		assertEquals(1440, layout.getContentHeight());
		assertEquals(0, layout.getContentX());
		assertEquals(-180, layout.getContentY());
		assertEquals(2560f / 1920f, layout.getScaleX(), EPS);
		assertEquals(2560f / 1920f, layout.getScaleY(), EPS);
		assertEquals(0f, layout.toDesignX(0f), EPS);
		assertEquals(540f, layout.toDesignY(540f), EPS);
	}

	@Test
	void integerLetterboxUsesWholeScale() {
		ViewportLayout layout = ViewportLayout.compute(ViewportMode.INTEGER_LETTERBOX, 1920, 1080, 3440, 1440);

		assertEquals(1f, layout.getScaleX(), EPS);
		assertEquals(1f, layout.getScaleY(), EPS);
		assertEquals(1920, layout.getContentWidth());
		assertEquals(1080, layout.getContentHeight());
		assertEquals(760, layout.getContentX());
		assertEquals(180, layout.getContentY());
		assertFalse(layout.isFullWindow());
	}

	@Test
	void expandGrowsEffectiveCanvasAndFillsWindow() {
		ViewportLayout layout = ViewportLayout.compute(ViewportMode.EXPAND, 1920, 1080, 3440, 1440);

		assertTrue(layout.isFullWindow());
		assertEquals(0, layout.getContentX());
		assertEquals(0, layout.getContentY());
		assertEquals(3440, layout.getContentWidth());
		assertEquals(1440, layout.getContentHeight());
		assertEquals(2580, layout.getEffectiveLogicalWidth());
		assertEquals(1080, layout.getEffectiveLogicalHeight());
		assertEquals(3440f / 2580f, layout.getScaleX(), EPS);
		assertEquals(1440f / 1080f, layout.getScaleY(), EPS);
		assertEquals(3440f / 2580f * 1920f, layout.toPhysicalX(1920f), 1f);
	}

	@Test
	void noneUsesOneToOneAndCentersTheCanvas() {
		ViewportLayout layout = ViewportLayout.compute(ViewportMode.NONE, 1920, 1080, 2560, 1440);

		assertFalse(layout.isFullWindow());
		assertEquals(1f, layout.getScaleX(), EPS);
		assertEquals(1f, layout.getScaleY(), EPS);
		assertEquals(1920, layout.getContentWidth());
		assertEquals(1080, layout.getContentHeight());
		assertEquals(320, layout.getContentX());
		assertEquals(180, layout.getContentY());
		assertEquals(0f, layout.toDesignX(320f), EPS);
		assertEquals(0f, layout.toDesignY(180f), EPS);
		assertEquals(1920f, layout.toDesignX(2240f), EPS);
	}

	@Test
	void pointerRoundTripWorksForEveryMode() {
		float[][] sizes = { {1920, 1080}, {2560, 1080}, {3440, 1440}, {1024, 768} };
		for (ViewportMode mode : ViewportMode.values()) {
			for (float[] size : sizes) {
				ViewportLayout layout = ViewportLayout.compute(mode, 1920, 1080, (int) size[0], (int) size[1]);
				float x = layout.toPhysicalX(640f);
				float y = layout.toPhysicalY(360f);
				assertEquals(640f, layout.toDesignX(x), 0.01f, mode + " x " + size[0] + "x" + size[1]);
				assertEquals(360f, layout.toDesignY(y), 0.01f, mode + " y " + size[0] + "x" + size[1]);
			}
		}
	}
}
