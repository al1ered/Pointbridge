import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.LineMetrics;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;

/**
 * JetBrains Mono glyph atlas for the code editor, rasterized at the exact framebuffer pixel size.
 *
 * The cell advance and the line height are whole framebuffer pixels, so every glyph shares the view's pixel phase: whole
 * pixels at rest (sharp), fractions only while scrolling; a run of glyphs is a batch of same-texture
 * quads, i.e. one draw call. Characters outside the atlas are added on the next rebuild when the
 * font has them; until then (and for characters it lacks) callers fall back to {@code gpu.text}.
 */
final class MonoAtlas {
    private static final String EXTRA = "…–—‘’“”•·×÷±≤≥≠≈→←↑↓↔⇒⇐∞√∑∆λπµ°§¶©®™€£¥¢¿¡«»‹›"
            + "─│┌┐└┘├┤┬┴┼═║╔╗╚╝╠╣╦╩╬━┃▀▄█░▒▓■□▪▫▲▼◆◇○●★☆✓✔✕✗✘❯❮";
    private static final int MAX_GLYPHS = 1500;
    private static final float GAMMA = .82f;

    private final GpuContext gpu;
    private final Font font;
    private final FontRenderContext frc = new FontRenderContext(null, true, true);
    /** Atlas slot + 1 per UTF-16 unit; 0 = not rasterized. */
    private final short[] slots = new short[65536];
    private final BitSet unsupported = new BitSet(65536);
    private final LinkedHashSet<Character> glyphs = new LinkedHashSet<>();
    private final Set<Character> wanted = new HashSet<>();
    private int texture, texW, texH, columns, cellW, cellH, padX, padY;
    private float builtScale = -1, builtSize = -1;

    /** Cell advance, ascent and descent in framebuffer pixels. */
    int advance, ascent, descent;

    MonoAtlas(GpuContext gpu) {
        this.gpu = gpu;
        Font loaded = null;
        Path file = Assets.path("fonts", "JetBrainsMono-Regular.ttf");
        try {
            if (file != null && Files.exists(file)) loaded = Font.createFont(Font.TRUETYPE_FONT, file.toFile());
        } catch (Exception e) {
            System.err.println("Pointbridge: could not load the editor font: " + e.getMessage());
        }
        font = loaded != null ? loaded : new Font(Font.MONOSPACED, Font.PLAIN, 1);
        for (char c = 32; c < 127; c++) glyphs.add(c);
        for (char c = 0xa1; c <= 0xff; c++) glyphs.add(c);
        for (char c : EXTRA.toCharArray()) glyphs.add(c);
    }

    /** Rebuilds the atlas when the display scale, font size or glyph set changed. Call once per frame before drawing. */
    void ensure(float size) {
        float scale = gpu.pixelScale();
        if (scale == builtScale && size == builtSize && (wanted.isEmpty() || glyphs.size() >= MAX_GLYPHS)) return;
        for (char c : wanted) if (glyphs.size() < MAX_GLYPHS) glyphs.add(c);
        wanted.clear();
        build(size, scale);
    }

    private void build(float size, float scale) {
        float px = size * scale;
        Font sized = font.deriveFont(px);
        advance = Math.max(1, Math.round((float) sized.createGlyphVector(frc, "M").getGlyphMetrics(0).getAdvance()));
        LineMetrics metrics = sized.getLineMetrics("Hgjy", frc);
        ascent = (int) Math.ceil(metrics.getAscent());
        descent = (int) Math.ceil(metrics.getDescent());
        padX = Math.max(2, advance / 2);
        padY = Math.max(2, Math.round(px * .12f));
        cellW = advance + padX * 2;
        cellH = ascent + descent + padY * 2;

        List<Character> list = new ArrayList<>();
        Arrays.fill(slots, (short) 0);
        for (char c : glyphs) {
            if (sized.canDisplay(c)) list.add(c); else unsupported.set(c);
        }
        columns = Math.max(1, Math.min(list.size(), 2048 / cellW));
        texW = columns * cellW;
        texH = Math.max(1, (list.size() + columns - 1) / columns) * cellH;
        BufferedImage image = new BufferedImage(texW, texH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setFont(sized);
        g.setColor(Color.WHITE);
        for (int i = 0; i < list.size(); i++) {
            char c = list.get(i);
            int cx = (i % columns) * cellW, cy = (i / columns) * cellH;
            g.drawString(String.valueOf(c), cx + padX, cy + padY + ascent);
            slots[c] = (short) (i + 1);
        }
        g.dispose();
        if (texture != 0) gpu.deleteTexture(texture);
        texture = gpu.texture(image, false, GAMMA);
        builtScale = scale;
        builtSize = size;
    }

    /**
     * Draws a glyph whose cell's left edge is at framebuffer pixel {@code x} with its baseline at {@code baseline}. On whole
     * pixels texels map 1:1 (sharp); between them, while the editor scrolls, the glyph is filtered and moves by fractions of
     * a pixel. Returns false when the caller must draw it another way.
     */
    boolean glyph(char c, float x, float baseline, int colour) {
        short slot = slots[c];
        if (slot == 0) {
            if (!unsupported.get(c) && !Character.isSurrogate(c) && !Character.isISOControl(c) && glyphs.size() + wanted.size() < MAX_GLYPHS) wanted.add(c);
            return false;
        }
        int i = slot - 1, cx = (i % columns) * cellW, cy = (i / columns) * cellH;
        float left = x - padX, top = baseline - ascent - padY;
        gpu.imageRegionPixels(texture, left, top, cellW, cellH, (float) cx / texW, (float) cy / texH, (float) (cx + cellW) / texW, (float) (cy + cellH) / texH, colour);
        return true;
    }

    /** True when a later {@link #ensure} will add glyphs seen this frame. */
    boolean wantsRebuild() { return !wanted.isEmpty() && glyphs.size() < MAX_GLYPHS; }

    void close() {
        if (texture != 0) gpu.deleteTexture(texture);
        texture = 0;
    }
}
