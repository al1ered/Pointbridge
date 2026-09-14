import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * SVG icons rasterized on demand at the size and position they are drawn at, both to a quarter of a framebuffer pixel,
 * then blitted 1:1: an icon that moves or grows by fractions of a pixel stays sharp and in step with the geometry around
 * it, and one at rest is as crisp as a raster made for exactly that spot. Names are relative to assets/icons without
 * the extension, e.g. "ui/plus" or "providers/claude". Monochrome icons use currentColor and are tinted at draw time;
 * colour logos are drawn with a white tint so their own colours show.
 */
final class Icons {
    private final GpuContext gpu;
    private final Map<String, Svg> svgs = new HashMap<>();
    private final Set<String> missing = new HashSet<>();
    private int rastersThisFrame;

    Icons(GpuContext gpu) { this.gpu = gpu; }

    /** Provider logo for an agent's CLI, refined by well-known model families. */
    static String provider(String provider, String model) {
        String m = model == null ? "" : model.toLowerCase(Locale.ROOT);
        if (m.contains("deepseek")) return "providers/deepseek";
        if (m.contains("qwen")) return "providers/qwen";
        if (m.contains("gemini")) return "providers/gemini";
        if (m.contains("mistral") || m.contains("codestral")) return "providers/mistral";
        if (m.contains("grok")) return "providers/grok";
        return switch (provider == null ? "" : provider) {
            case "claude" -> "providers/claude";
            case "codex" -> "providers/openai";
            case "gemini" -> "providers/gemini";
            case "qwen" -> "providers/qwen";
            case "opencode" -> "providers/opencode";
            default -> "providers/" + provider;
        };
    }

    static String providerLabel(String provider) {
        if (Providers.known(provider)) return Providers.label(provider);
        return switch (provider) {
            case "gemini" -> "Gemini CLI";
            default -> provider;
        };
    }

    boolean has(String name) { return svg(name) != null; }

    private Svg svg(String name) {
        if (missing.contains(name)) return null;
        Svg svg = svgs.get(name);
        if (svg != null) return svg;
        Path file = Assets.path("icons", name + ".svg");
        try {
            if (Files.exists(file)) svg = Svg.load(file);
        } catch (Exception e) {
            System.err.println("Pointbridge: could not load icon " + file + ": " + e.getMessage());
        }
        if (svg == null) { missing.add(name); return null; }
        svgs.put(name, svg);
        return svg;
    }

    /** Starts a frame; limits how many new rasters continuous size animations may create per frame. */
    void beginFrame() { rastersThisFrame = 0; }

    /** New rasters per frame; past this an animation reuses the icon's latest raster, scaled and filtered, for a frame or two. */
    private static final int RASTERS_PER_FRAME = 24;
    private static final int QUARTER = GpuContext.PHASES;

    /** A raster: texture, canvas size in pixels, and where its content box sits in it (insets and size, pixels). */
    private record Raster(int texture, int canvas, float insetX, float insetY, float content) {}

    private final Map<String, Raster> rasters = new LinkedHashMap<>(256, .75f, true);
    private final Map<String, Raster> latest = new HashMap<>();

    /** Draws an icon centred in a {@code size}×{@code size} box whose top-left is (x, y). */
    boolean draw(String name, float x, float y, float size, int tint) {
        Svg svg = svg(name);
        if (svg == null || size <= 0) return false;
        float scale = gpu.pixelScale();
        // Size and position to the nearest quarter pixel; the box stays centred where it was asked for.
        int sizeQ = Math.max(QUARTER, Math.round(size * scale * QUARTER));
        float contentPx = sizeQ / (float) QUARTER, left = x + (size - contentPx / scale) / 2, top = y + (size - contentPx / scale) / 2;
        boolean aligned = gpu.pixelAligned();
        int[] px = aligned ? GpuContext.phase(gpu.deviceX(left, top)) : new int[2], py = aligned ? GpuContext.phase(gpu.deviceY(left, top)) : new int[2];
        String key = name + "|" + sizeQ + "|" + px[1] + py[1];
        Raster r = rasters.get(key);
        if (r == null && rastersThisFrame < RASTERS_PER_FRAME) r = raster(svg, name, key, 0, contentPx, px[1], py[1], null);
        if (r != null && aligned) {
            gpu.imageDevice(r.texture(), px[0], py[0], r.canvas(), r.canvas(), tint);
            return true;
        }
        if (r == null) r = latest.get(name);
        if (r == null) r = raster(svg, name, key, 0, contentPx, px[1], py[1], null);
        // Scaled overlays, or over this frame's budget: map the raster's content box onto the requested box.
        float k = contentPx / scale / r.content();
        gpu.image(r.texture(), left - r.insetX() * k, top - r.insetY() * k, r.canvas() * k, r.canvas() * k, tint);
        return true;
    }

    /**
     * Rasterizes an icon whose {@code content}-pixel box starts {@code pad} + the phase inside a canvas one pixel larger
     * than the content and pads; {@code outline} post-processes the image (a selection ring) and may not change its size.
     */
    private Raster raster(Svg svg, String name, String key, int pad, float content, int phaseX, int phaseY, java.util.function.UnaryOperator<BufferedImage> outline) {
        rastersThisFrame++;
        int canvas = (int) Math.ceil(content) + 1 + pad * 2;
        BufferedImage image = svg.render(content, content, 0xffffffff, pad + phaseX / (double) QUARTER, pad + phaseY / (double) QUARTER, canvas, canvas);
        if (outline != null) image = outline.apply(image);
        // The texture's origin is a whole pixel, so the content box starts at the pad plus the phase.
        Raster r = new Raster(gpu.texture(image, false, 1), canvas, pad + phaseX / (float) QUARTER, pad + phaseY / (float) QUARTER, content);
        Raster old = rasters.put(key, r);
        if (old != null) gpu.deleteTexture(old.texture());
        if (outline == null) latest.put(name, r);
        if (rasters.size() > 2400) { // many sizes and phases while things move and zoom
            var it = rasters.entrySet().iterator();
            Raster evicted = it.next().getValue();
            it.remove();
            gpu.deleteTexture(evicted.texture());
            latest.values().remove(evicted);
            lastOutline.values().remove(evicted);
        }
        return r;
    }

    private final Map<String, Raster> lastOutline = new HashMap<>();

    /**
     * Outline hugging a provider logo's silhouette: a ring {@code width} wide that starts {@code gap}
     * outside the shape (UI units), for the same box {@link #provider} draws the logo in.
     */
    void providerOutline(String provider, String model, float x, float y, float size, float gap, float width, int tint) {
        String name = provider(provider, model);
        Svg svg = svg(name);
        if (svg == null || size <= 0) return;
        float scale = gpu.pixelScale();
        int sizeQ = Math.max(QUARTER, Math.round(size * scale * QUARTER));
        float contentPx = sizeQ / (float) QUARTER, left = x + (size - contentPx / scale) / 2, top = y + (size - contentPx / scale) / 2;
        int gapQ = Math.round(gap * scale * QUARTER), widthQ = Math.max(1, Math.round(width * scale * QUARTER)); // quarter pixels
        int pad = (int) Math.ceil((gapQ + widthQ) / (float) QUARTER) + 2;
        boolean aligned = gpu.pixelAligned();
        int[] px = aligned ? GpuContext.phase(gpu.deviceX(left, top)) : new int[2], py = aligned ? GpuContext.phase(gpu.deviceY(left, top)) : new int[2];
        String key = "outline|" + name + "|" + sizeQ + "|" + gapQ + "|" + widthQ + "|" + px[1] + py[1];
        Raster r = rasters.get(key);
        if (r == null && rastersThisFrame < RASTERS_PER_FRAME) {
            r = raster(svg, name, key, pad, contentPx, px[1], py[1], logo -> outlineImage(logo, pad, gapQ / (float) QUARTER, widthQ / (float) QUARTER));
            lastOutline.put(name, r);
        }
        if (r != null && aligned) {
            gpu.imageDevice(r.texture(), px[0] - pad, py[0] - pad, r.canvas(), r.canvas(), tint);
            return;
        }
        if (r == null) r = lastOutline.get(name);
        if (r == null) return;
        float k = contentPx / scale / r.content();
        gpu.image(r.texture(), left - r.insetX() * k, top - r.insetY() * k, r.canvas() * k, r.canvas() * k, tint);
    }

    /**
     * Anti-aliased ring around the opaque pixels (alpha ≥ 50%) of a logo already drawn inside {@code pad} pixels of empty
     * canvas on every side, {@code gap} px out and {@code width} px wide. White, same size as the input; tint when drawing.
     */
    static BufferedImage outlineImage(BufferedImage padded, int pad, float gap, float width) {
        int w = padded.getWidth(), h = padded.getHeight();
        int[] argb = padded.getRGB(0, 0, w, h, null, 0, w);
        boolean[] inside = new boolean[w * h];
        for (int i = 0; i < argb.length; i++) inside[i] = (argb[i] >>> 24) >= 128;
        List<int[]> edge = new ArrayList<>();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!inside[y * w + x]) continue;
                boolean border = x == 0 || y == 0 || x == w - 1 || y == h - 1
                        || !inside[y * w + x - 1] || !inside[y * w + x + 1] || !inside[(y - 1) * w + x] || !inside[(y + 1) * w + x];
                if (border) edge.add(new int[]{x, y});
            }
        }
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        float reach = gap + width + 1.5f, limit = reach * reach;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (inside[y * w + x]) continue;
                float best = limit;
                for (int[] e : edge) {
                    float dx = x - e[0], dy = y - e[1], d2 = dx * dx + dy * dy;
                    if (d2 < best) best = d2;
                }
                if (best >= limit) continue;
                float d = (float) Math.sqrt(best) - .5f; // distance past the silhouette's edge
                float a = Math.clamp(d - gap + .5f, 0, 1) * Math.clamp(gap + width - d + .5f, 0, 1);
                if (a > 0) out.setRGB(x, y, Math.round(a * 255) << 24 | 0xffffff);
            }
        }
        return out;
    }


    /** Draws a provider logo, falling back to an initial in a circle when the SVG is unavailable. */
    void provider(String provider, String model, float x, float y, float size, int alpha) {
        String name = provider(provider, model);
        int tint = (alpha << 24) | (name.equals("providers/openai") || name.equals("providers/opencode") || name.equals("providers/grok") ? 0xededed : 0xffffff);
        if (draw(name, x, y, size, tint)) return;
        Render2D.fillRound(gpu, x, y, size, size, size / 2, (Math.round(alpha * .9f) << 24) | 0x333333);
        String initial = provider == null || provider.isEmpty() ? "?" : provider.substring(0, 1).toUpperCase(Locale.ROOT);
        float fs = size * .5f;
        gpu.textMid(initial, x + (size - gpu.textWidth(initial, fs, GpuContext.SEMIBOLD)) / 2, y + size / 2, fs, (alpha << 24) | 0xededed, GpuContext.SEMIBOLD);
    }

    void close() {
        rasters.values().forEach(r -> gpu.deleteTexture(r.texture()));
        rasters.clear();
        latest.clear();
        lastOutline.clear();
    }
}
