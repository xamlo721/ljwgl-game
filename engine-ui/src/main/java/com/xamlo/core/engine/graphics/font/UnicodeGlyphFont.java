package com.xamlo.core.engine.graphics.font;

import java.awt.*;
import java.util.HashMap;
import java.util.Map;


import com.xamlo.engine.api.font.IFontAtlas;
import com.xamlo.engine.api.resources.IFontResource;

public class UnicodeGlyphFont implements IFontResource<String> {

    private final Font font;
    private final boolean antiAlias;
    private final Map<Integer, GlyphPage> GLYPH_REGISTRY = new HashMap<>();
    /**
     * Side of one glyph page in pixels. It must grow with the font size: the generator packs all 256 code units of a page
     * into one square image, so a fixed 512px page overflows for large fonts and silently produces glyphs whose atlas
     * coordinates point outside the texture (the "garbage text" symptom). Sized per font instance instead.
     */
    private final int IMG_SIZE;
    private final int MARGIN;
    private final int spacing;
    private String identifier;
    private IFontAtlas fontAtlas;

    // Шов к растеризующему бэкенду: регистрируется графическим модулем при старте движка (UI не знает AWT/GPU-цепочку).
    private static volatile com.xamlo.core.engine.graphics.fontsystem.GlyphRasterizer rasterizer;

    public static void setRasterizer(com.xamlo.core.engine.graphics.fontsystem.GlyphRasterizer impl) {
        rasterizer = impl;
    }

    // Шов к построителю атласа (engine-ui не знает GL-mesh pipeline): регистрируется графическим бэкендом при старте движка.
    private static volatile java.util.function.Function<UnicodeGlyphFont, IFontAtlas> atlasFactory;

    /** Подставляет фабрику глифовых атласов (вызывается один раз графическим модулем). */
    public static void setAtlasFactory(java.util.function.Function<UnicodeGlyphFont, IFontAtlas> factory) {
        atlasFactory = factory;
    }

    // Шов к реестру шрифтов бэкенда (engine-ui не знает AWT-регистрацию FontSystem): подставляется при старте движка.
    private static volatile java.util.function.Function<ApplicationFont, UnicodeGlyphFont> faceProvider;

    /** Подставляет провайдера зарегистрированных лиц шрифта (вызывается один раз графическим модулем). */
    public static void setFaceProvider(java.util.function.Function<ApplicationFont, UnicodeGlyphFont> provider) {
        faceProvider = provider;
    }

    /** Возвращает зарегистрированное лицо по ключу: создаёт его через провайдер или отдаёт существующее. */
    public static UnicodeGlyphFont ensureRegisteredFace(ApplicationFont key) {
        java.util.function.Function<ApplicationFont, UnicodeGlyphFont> p = faceProvider;
        if (p == null) {
            throw new IllegalStateException("Font backend not initialized (engine must start before text layout)");
        }
        return p.apply(key);
    }

    private GlyphPage makeGlyph(int codePoint) {
        if (rasterizer != null) {
            return rasterizer.rasterize(codePoint, font, IMG_SIZE, MARGIN, spacing, antiAlias);
        }
            throw new IllegalStateException("Glyph rasterizer not initialized (engine must start before glyph rendering)");
    }

    /**
     * Construct a glyph font with specified font
     * Defaults to use antialiasing, a spacing of 0 and defaults to initialise a cache with ASCII characters
     *
     * @param font the font to use
     */
    public UnicodeGlyphFont(final String identifier, Font font) {
        this(identifier, font, true);
    }

    /**
     * Construct a glyph font with specified font and specified anti-aliasing preferences
     * Defaults to initialise a cache with ASCII characters and a spacing of 0
     *
     * @param font      the font to use
     * @param antiAlias the anti-aliasing preference
     */
    public UnicodeGlyphFont(final String identifier, Font font, boolean antiAlias) {
        this(identifier, font, antiAlias, 0, 0);
    }

    /**
     * Construct a glyph font with specified font, specified anti-aliasing preferences and specified
     * initial glyph pages to cache
     *
     * @param font         the font to use
     * @param antiAlias    the anti-aliasing preference
     * @param initialCache the initial glyph pages to cache
     */
    public UnicodeGlyphFont(final String identifier, Font font, boolean antiAlias, int spacing, int... initialCache) {
        this.font = font;
        this.antiAlias = antiAlias;
        this.spacing = spacing;
        this.MARGIN = (int) (font.getSize() / 5f);
        this.identifier = identifier;
        int cell = font.getSize() + this.MARGIN + Math.max(0, spacing);
        int side = 512;
        while (side < 16 * cell) { // 16x16 cells = the 256 code units packed by one page
            side <<= 1;
        }
        this.IMG_SIZE = side;

        for (int id : initialCache) {
        	GlyphPage glyph = makeGlyph(id);
            GLYPH_REGISTRY.put(id, glyph);
        }
        
    }

	@Override
	public String getIdentifier() {
		return identifier;
	}


    @Override
    public IFontAtlas getFontAtlas() {
        if (fontAtlas == null) {
            java.util.function.Function<UnicodeGlyphFont, IFontAtlas> f = atlasFactory;
            if (f == null) {
                throw new IllegalStateException("Font atlas backend not initialized (engine must start before glyph rendering)");
            }
            fontAtlas = f.apply(this);
        }
        return fontAtlas;
    }

    /**
     * Returns the width of the specified string if drawn to the screen
     *
     * @param text the text
     * @return the width of the specified text
     */
    public float getStringWidth(String text) {
        return (float) text.chars().mapToDouble(c -> getCharacterWidth((char) c)).sum();
    }

    /**
     * Returns the width of the specified character if drawn to the screen
     *
     * @param c the character
     * @return the width of the specified character
     */
    public float getCharacterWidth(char c) {
        return (float) getGlyphPage(c).getCharacterData(c).getWidth();
    }

    /**
     * Returns the height of the specified string if drawn to the screen
     *
     * @param text the text
     * @return the height of the specified text
     */
    public float getStringHeight(String text) {
        return (float) text.chars().mapToDouble(c -> getCharacterHeight((char) c)).max().orElse(0);
    }

    /**
     * Returns the height of the specified character if drawn to the screen
     *
     * @param c the character
     * @return the height of the specified character
     */
    public float getCharacterHeight(char c) {
        return (float) getGlyphPage(c).getCharacterData(c).getHeight();
    }

    /**
     * Returns the max-height of the standard ascii characters if drawn to the screen
     *
     * @return the max-height of standard ascii characters
     */
    public float getMaxHeight() {
        return getMaxHeight('a');
    }
    
    public float getImageSize() {
        return IMG_SIZE;
    }

    /**
     * Returns the max-height of the specified character's glyph page if drawn to the screen
     *
     * @param c the character
     * @return the max-height of the specified character's glyph page
     */
    public float getMaxHeight(char c) {
        return (float) getGlyphPage(c).getMaxHeight();
    }


    private int getGlyphID(char c) {
        return c >> 8 & 0xFF;
    }

    public GlyphPage getGlyphPage(char c) {
    	
        int glyphID = getGlyphID(c);
        
        if (!GLYPH_REGISTRY.containsKey(glyphID)) {
        	GlyphPage glyph = makeGlyph(glyphID);
            GLYPH_REGISTRY.put(glyphID, glyph);
        }
        
        return GLYPH_REGISTRY.get(glyphID);
    }



}