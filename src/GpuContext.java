import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;

import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.LineMetrics;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;

import static org.lwjgl.opengl.GL33C.*;

/**
 * Standalone replacement for Minecraft's POSITION_COLOR submission and texture blits.
 *
 * Everything is composited with premultiplied alpha so filtered textures (text, icons,
 * logos) never grow dark fringes. Coordinates are UI units; {@link #matrix} maps them to
 * framebuffer pixels and can be pushed/transformed for animated overlays.
 *
 * <p>Nothing is snapped to the pixel grid, so anything that moves does so by fractions of a pixel,
 * with text, icons and geometry together. Text is rasterized at the quarter-pixel phase it is
 * drawn at and blitted 1:1 (as sharp at x = 10.25 as at x = 10); axis-aligned fills cover edge
 * pixels by the exact fraction of the pixel they overlap, so a rectangle on pixel edges stays hard
 * and one between them moves smoothly.
 */
final class GpuContext implements AutoCloseable {
    static final int TRIANGLE_FAN = 6, TRIANGLE_STRIP = 5;
    static final int REGULAR = 0, MEDIUM = 1, SEMIBOLD = 2, MONO = 3;

    final Matrix4f matrix = new Matrix4f();
    private final ArrayDeque<Matrix4f> matrices = new ArrayDeque<>();
    private final ArrayDeque<int[]> clips = new ArrayDeque<>();
    private final ArrayDeque<Float> opacities = new ArrayDeque<>();
    private float opacity = 1;

    private final int program, vao, vbo, uViewport, uTextured;
    private float[] batch = new float[65536];
    private int used, textureMode, boundTexture, frameW, frameH;
    private float pixelScale = 1;

    private final Font[] faces = new Font[4];
    private final float[] ascent = new float[4], descent = new float[4], capHeight = new float[4];
    private final FontRenderContext frc = new FontRenderContext(null, true, true);
    /** Sub-pixel positions per pixel on each axis for text and icon rasters (quarter pixels). */
    static final int PHASES = 4;
    /** New text rasters per frame; past this, text is drawn from another phase's raster, filtered, until later frames catch up. */
    private static final int TEXT_RASTERS_PER_FRAME = 48;
    private static final int TEXT_CACHE_ENTRIES = 6000;
    private static final long TEXT_CACHE_TEXELS = 16_000_000;
    private final LinkedHashMap<String, TextTexture> textCache = new LinkedHashMap<>(512, .75f, true);
    /** Any cached phase of a string (face|size|text), for the over-budget fallback. */
    private final HashMap<String, TextTexture> textAnyPhase = new HashMap<>();
    private final HashMap<String, Float> widthCache = new HashMap<>();
    private long textTexels;
    private int textRasters;
    /** A rasterized string: {@code phaseX}/{@code phaseY} is the sub-pixel offset it was drawn at inside its texture. */
    private record TextTexture(String base, int id, int width, int height, int baseline, float phaseX, float phaseY) {}

    GpuContext() {
        int vertex = shader(GL_VERTEX_SHADER, """
                #version 330 core
                layout(location=0) in vec2 pos; layout(location=1) in vec4 colour; layout(location=2) in vec2 uv;
                uniform vec2 viewport; out vec4 c; out vec2 t;
                void main(){ gl_Position=vec4(pos.x/viewport.x*2.-1., 1.-pos.y/viewport.y*2., 0, 1); c=colour; t=uv; }
                """);
        int fragment = shader(GL_FRAGMENT_SHADER, """
                #version 330 core
                in vec4 c; in vec2 t; uniform sampler2D image; uniform int textured; out vec4 outputColour;
                void main(){ vec4 tint=vec4(c.rgb*c.a, c.a); outputColour = textured==1 ? texture(image,t)*tint : tint; }
                """);
        program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        if (glGetProgrami(program, GL_LINK_STATUS) == 0) throw new IllegalStateException(glGetProgramInfoLog(program));
        uViewport = glGetUniformLocation(program, "viewport");
        uTextured = glGetUniformLocation(program, "textured");
        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 32, 0);
        glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, 32, 8);
        glEnableVertexAttribArray(2); glVertexAttribPointer(2, 2, GL_FLOAT, false, 32, 24);
        loadFonts();
    }

    private static int shader(int type, String source) {
        int s = glCreateShader(type);
        glShaderSource(s, source);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == 0) {
            String error = glGetShaderInfoLog(s);
            glDeleteShader(s);
            throw new IllegalStateException(error);
        }
        return s;
    }

    // ── Frame, transform, clip and opacity stacks ─────────────────────────

    /** Starts a frame. {@code scale} is framebuffer pixels per UI unit. */
    void frame(int w, int h, float scale) {
        frameW = w; frameH = h; pixelScale = scale;
        matrices.clear(); clips.clear(); opacities.clear(); opacity = 1;
        matrix.identity().scale(scale, scale, 1);
        glViewport(0, 0, w, h);
        glDisable(GL_SCISSOR_TEST);
        int clear = Palette.map(0xff000000);
        glClearColor(((clear >> 16) & 255) / 255f, ((clear >> 8) & 255) / 255f, (clear & 255) / 255f, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glUseProgram(program);
        glUniform2f(uViewport, w, h);
        glUniform1i(glGetUniformLocation(program, "image"), 0);
        glBindVertexArray(vao);
        textureMode = 0; boundTexture = 0;
        textRasters = 0;
        glUniform1i(uTextured, 0);
    }

    float pixelScale() { return pixelScale; }

    /**
     * The active theme's version of a colour. UI code is written in Pointbridge Dark colours; every
     * grey (by level) and each accent maps to the theme here, once, as geometry and tints are batched.
     */
    static int themed(int argb) { return Palette.map(argb); }

    /** True when the active theme is light (dark text on light surfaces). */
    static boolean lightTheme() { return Palette.current().light(); }

    void pushTransform() { matrices.push(new Matrix4f(matrix)); }
    void popTransform() { if (!matrices.isEmpty()) matrix.set(matrices.pop()); }
    void translate(float dx, float dy) { matrix.translate(dx, dy, 0); }
    void scaleAbout(float cx, float cy, float s) { matrix.translate(cx, cy, 0).scale(s, s, 1).translate(-cx, -cy, 0); }
    void rotateAbout(float cx, float cy, float radians) { matrix.translate(cx, cy, 0).rotateZ(radians).translate(-cx, -cy, 0); }

    void pushOpacity(float alpha) { opacities.push(opacity); opacity *= Math.max(0, Math.min(1, alpha)); }
    void popOpacity() { if (!opacities.isEmpty()) opacity = opacities.pop(); }

    /** Intersects the current scissor with a rectangle given in UI units (transformed by the matrix). */
    void clip(float x, float y, float w, float h) {
        flush();
        float x0 = tx(x, y), y0 = ty(x, y), x1 = tx(x + w, y + h), y1 = ty(x + w, y + h);
        int left = (int) Math.floor(Math.min(x0, x1)), top = (int) Math.floor(Math.min(y0, y1));
        int right = (int) Math.ceil(Math.max(x0, x1)), bottom = (int) Math.ceil(Math.max(y0, y1));
        if (!clips.isEmpty()) {
            int[] p = clips.peek();
            left = Math.max(left, p[0]); top = Math.max(top, p[1]);
            right = Math.min(right, p[2]); bottom = Math.min(bottom, p[3]);
        }
        int[] rect = {left, top, Math.max(left, right), Math.max(top, bottom)};
        clips.push(rect);
        applyClip();
    }

    void unclip() {
        flush();
        if (!clips.isEmpty()) clips.pop();
        applyClip();
    }

    private void applyClip() {
        if (clips.isEmpty()) { glDisable(GL_SCISSOR_TEST); return; }
        int[] r = clips.peek();
        glEnable(GL_SCISSOR_TEST);
        glScissor(Math.max(0, r[0]), Math.max(0, frameH - r[3]), Math.max(0, r[2] - r[0]), Math.max(0, r[3] - r[1]));
    }

    private float tx(float x, float y) { return matrix.m00() * x + matrix.m10() * y + matrix.m30(); }
    private float ty(float x, float y) { return matrix.m01() * x + matrix.m11() * y + matrix.m31(); }

    /**
     * True when the matrix is the plain frame scale plus any translation (fractional included), so a raster made at the
     * right sub-pixel phase can be blitted 1:1. Scaled or rotated overlays (a dialog mid-zoom) draw transformed quads instead.
     */
    boolean pixelAligned() {
        return axisAligned() && Math.abs(matrix.m00() - pixelScale) < 1e-4f && Math.abs(matrix.m11() - pixelScale) < 1e-4f;
    }

    private boolean axisAligned() { return Math.abs(matrix.m01()) < 1e-5f && Math.abs(matrix.m10()) < 1e-5f; }

    /** The phase index (0 … PHASES−1) and whole pixel of a framebuffer coordinate, quantized to the nearest phase: {pixel, phase}. */
    static int[] phase(float devicePx) {
        int q = Math.round(devicePx * PHASES);
        return new int[]{Math.floorDiv(q, PHASES), Math.floorMod(q, PHASES)};
    }

    // ── Geometry batch ────────────────────────────────────────────────────

    void colourMode() {
        if (textureMode != 0) { flush(); textureMode = 0; glUniform1i(uTextured, 0); }
    }

    Mesh begin(int mode) { return new Mesh(mode, opacity); }

    static final class Mesh {
        final int mode;
        final float alpha;
        float[] vertices = new float[1024];
        int count;
        float x, y;

        Mesh(int mode, float alpha) { this.mode = mode; this.alpha = alpha; }

        Mesh vertex(Matrix4f m, float px, float py, float z) {
            x = m.m00() * px + m.m10() * py + m.m30();
            y = m.m01() * px + m.m11() * py + m.m31();
            return this;
        }

        Mesh color(int argb) {
            argb = Palette.map(argb);
            if ((count + 1) * 6 > vertices.length) vertices = Arrays.copyOf(vertices, vertices.length * 2);
            int i = count++ * 6;
            vertices[i] = x;
            vertices[i + 1] = y;
            vertices[i + 2] = ((argb >>> 16) & 255) / 255f;
            vertices[i + 3] = ((argb >>> 8) & 255) / 255f;
            vertices[i + 4] = (argb & 255) / 255f;
            vertices[i + 5] = (argb >>> 24) / 255f * alpha;
            return this;
        }

        Mesh endNullable() { return count >= 3 ? this : null; }
    }

    void submit(Mesh mesh) {
        colourMode();
        for (int i = 2; i < mesh.count; i++) {
            int a = mesh.mode == TRIANGLE_FAN ? 0 : i - 2, b = i - 1;
            copy(mesh, a); copy(mesh, b); copy(mesh, i);
        }
    }

    private void room(int floats) { if (used + floats > batch.length) batch = Arrays.copyOf(batch, Math.max(batch.length * 2, used + floats)); }

    private void copy(Mesh m, int index) {
        room(8);
        System.arraycopy(m.vertices, index * 6, batch, used, 6);
        batch[used + 6] = 0;
        batch[used + 7] = 0;
        used += 8;
    }

    void flush() {
        if (used == 0) return;
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, Arrays.copyOf(batch, used), GL_STREAM_DRAW);
        glDrawArrays(GL_TRIANGLES, 0, used / 8);
        used = 0;
    }

    /**
     * A rectangle. Under an axis-aligned transform each edge pixel gets the fraction of its area the rectangle covers
     * (box-filter anti-aliasing): edges on pixel boundaries stay hard, fractional edges move by fractions of a pixel.
     */
    void fill(float x, float y, float right, float bottom, int colour) {
        if (axisAligned()) {
            float x0 = tx(x, y), y0 = ty(x, y), x1 = tx(right, bottom), y1 = ty(right, bottom);
            if (x1 < x0) { float t = x0; x0 = x1; x1 = t; }
            if (y1 < y0) { float t = y0; y0 = y1; y1 = t; }
            int nx = spans(x0, x1, spanX), ny = spans(y0, y1, spanY);
            if (nx == 0 || ny == 0) return;
            int argb = Palette.map(colour);
            float r = ((argb >>> 16) & 255) / 255f, g = ((argb >>> 8) & 255) / 255f, b = (argb & 255) / 255f, a = (argb >>> 24) / 255f * opacity;
            if (a <= 0) return;
            colourMode();
            for (int i = 0; i < nx; i++)
                for (int j = 0; j < ny; j++)
                    deviceRect(spanX[i * 3], spanY[j * 3], spanX[i * 3 + 1], spanY[j * 3 + 1], r, g, b, a * spanX[i * 3 + 2] * spanY[j * 3 + 2]);
            return;
        }
        var m = begin(TRIANGLE_FAN);
        m.vertex(matrix, x, y, 0).color(colour);
        m.vertex(matrix, right, y, 0).color(colour);
        m.vertex(matrix, right, bottom, 0).color(colour);
        m.vertex(matrix, x, bottom, 0).color(colour);
        submit(m);
    }

    private final float[] spanX = new float[9], spanY = new float[9];

    /**
     * Splits [a0, a1) in framebuffer pixels into up to three runs {start, end, coverage}: the partly covered first pixel,
     * the fully covered middle and the partly covered last pixel. Returns the run count.
     */
    static int spans(float a0, float a1, float[] out) {
        if (!(a1 > a0)) return 0;
        int l = (int) Math.floor(a0), r = (int) Math.ceil(a1);
        if (r - l <= 1) { out[0] = l; out[1] = l + 1; out[2] = a1 - a0; return 1; }
        int n = 0;
        out[0] = l; out[1] = l + 1; out[2] = l + 1 - a0; n++;
        if (r - 1 > l + 1) { out[3] = l + 1; out[4] = r - 1; out[5] = 1; n++; }
        out[n * 3] = r - 1; out[n * 3 + 1] = r; out[n * 3 + 2] = a1 - (r - 1); n++;
        return n;
    }

    private void deviceRect(float x0, float y0, float x1, float y1, float r, float g, float b, float a) {
        if (a <= 0) return;
        room(48);
        float[][] v = {{x0, y0}, {x1, y0}, {x1, y1}, {x0, y0}, {x1, y1}, {x0, y1}};
        for (float[] p : v) {
            batch[used++] = p[0]; batch[used++] = p[1];
            batch[used++] = r; batch[used++] = g; batch[used++] = b; batch[used++] = a;
            batch[used++] = 0; batch[used++] = 0;
        }
    }

    void line(float x, float y, float xx, float yy, float width, int colour) {
        float dx = xx - x, dy = yy - y, len = (float) Math.hypot(dx, dy);
        if (len < .001) return;
        float inset = Math.min(Render2D.coverageInset(matrix), width / 2);
        float tx = dx / len, ty = dy / len, nx = -ty, ny = tx, half = width / 2 - inset, feather = Render2D.coverageRamp(matrix);
        float[][] p = {{x + nx * half, y + ny * half}, {xx + nx * half, yy + ny * half}, {xx - nx * half, yy - ny * half}, {x - nx * half, y - ny * half}};
        var m = begin(TRIANGLE_FAN);
        for (float[] v : p) m.vertex(matrix, v[0], v[1], 0).color(colour);
        submit(m);
        float[][] normals = {{nx - tx, ny - ty}, {nx + tx, ny + ty}, {-nx + tx, -ny + ty}, {-nx - tx, -ny - ty}};
        var edge = begin(TRIANGLE_STRIP);
        for (int i = 0; i <= 4; i++) {
            int j = i % 4;
            edge.vertex(matrix, p[j][0], p[j][1], 0).color(colour);
            edge.vertex(matrix, p[j][0] + normals[j][0] * feather, p[j][1] + normals[j][1] * feather, 0).color(colour & 0xffffff);
        }
        submit(edge);
    }

    // ── Textures ──────────────────────────────────────────────────────────

    int texture(BufferedImage image) { return texture(image, false, 1); }

    /** Uploads an image as premultiplied RGBA. {@code alphaGamma} below 1 thickens light-on-dark text. */
    int texture(BufferedImage image, boolean mipmaps, float alphaGamma) {
        flush(); // binding a new texture must not retarget quads already batched
        int w = image.getWidth(), h = image.getHeight();
        int[] pixels = image.getRGB(0, 0, w, h, null, 0, w);
        ByteBuffer bytes = BufferUtils.createByteBuffer(w * h * 4);
        for (int c : pixels) {
            int a = c >>> 24;
            if (alphaGamma != 1 && a > 0 && a < 255) a = Math.round((float) Math.pow(a / 255f, alphaGamma) * 255);
            bytes.put((byte) (((c >> 16) & 255) * a / 255)).put((byte) (((c >> 8) & 255) * a / 255)).put((byte) ((c & 255) * a / 255)).put((byte) a);
        }
        bytes.flip();
        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, mipmaps ? GL_LINEAR_MIPMAP_LINEAR : GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, bytes);
        if (mipmaps) glGenerateMipmap(GL_TEXTURE_2D);
        boundTexture = id;
        return id;
    }

    void deleteTexture(int id) {
        flush();
        if (boundTexture == id) boundTexture = 0;
        glDeleteTextures(id);
    }

    /** Tinted blit of a texture into a quad in UI units. */
    void image(int texture, float x, float y, float w, float h, int colour) {
        quad(texture, tx(x, y), ty(x, y), tx(x + w, y), ty(x + w, y), tx(x + w, y + h), ty(x + w, y + h), tx(x, y + h), ty(x, y + h), colour);
    }

    /** Blits a texture 1:1 with its top-left at framebuffer pixel (px, py), bypassing the matrix. Whole pixels sample texels exactly. */
    void imageDevice(int texture, float px, float py, int texW, int texH, int colour) {
        quad(texture, px, py, px + texW, py, px + texW, py + texH, px, py + texH, colour);
    }

    /** Blits the texture sub-rectangle (u0,v0)-(u1,v1) into a quad in UI units; batches with same-texture quads. */
    void imageRegion(int texture, float x, float y, float w, float h, float u0, float v0, float u1, float v1, int colour) {
        quad(texture, tx(x, y), ty(x, y), tx(x + w, y), ty(x + w, y), tx(x + w, y + h), ty(x + w, y + h), tx(x, y + h), ty(x, y + h), colour, u0, v0, u1, v1);
    }

    /** Like {@link #imageRegion} but in framebuffer pixels, bypassing the matrix (for glyph runs laid out in pixels). */
    void imageRegionPixels(int texture, float px, float py, float pw, float ph, float u0, float v0, float u1, float v1, int colour) {
        quad(texture, px, py, px + pw, py, px + pw, py + ph, px, py + ph, colour, u0, v0, u1, v1);
    }

    /** Framebuffer x/y of a point in UI units under the current transform. */
    float deviceX(float x, float y) { return tx(x, y); }
    float deviceY(float x, float y) { return ty(x, y); }
    int frameWidth() { return frameW; }
    int frameHeight() { return frameH; }
    float opacity() { return opacity; }

    /** Rebinds this context's program, vertex array and blend state after another GL program drew. */
    void resumeAfterExternalProgram() {
        glUseProgram(program);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glActiveTexture(GL_TEXTURE0);
        textureMode = 0;
        boundTexture = 0;
        glUniform1i(uTextured, 0);
        applyClip();
    }

    private void quad(int texture, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3, int colour) {
        quad(texture, x0, y0, x1, y1, x2, y2, x3, y3, colour, 0, 0, 1, 1);
    }

    private void quad(int texture, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3, int colour, float u0, float v0, float u1, float v1) {
        if (textureMode != 1 || boundTexture != texture) {
            flush();
            if (textureMode != 1) { textureMode = 1; glUniform1i(uTextured, 1); }
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texture);
            boundTexture = texture;
        }
        // A pure white tint leaves full-colour images (provider logos) untouched; any other tint is a UI colour.
        if ((colour & 0xffffff) != 0xffffff) colour = Palette.map(colour);
        float r = ((colour >> 16) & 255) / 255f, g = ((colour >> 8) & 255) / 255f, b = (colour & 255) / 255f, a = (colour >>> 24) / 255f * opacity;
        float[][] v = {{x0, y0, u0, v0}, {x1, y1, u1, v0}, {x2, y2, u1, v1}, {x0, y0, u0, v0}, {x2, y2, u1, v1}, {x3, y3, u0, v1}};
        room(48);
        for (float[] p : v) {
            batch[used++] = p[0]; batch[used++] = p[1];
            batch[used++] = r; batch[used++] = g; batch[used++] = b; batch[used++] = a;
            batch[used++] = p[2]; batch[used++] = p[3];
        }
    }

    // ── Text ──────────────────────────────────────────────────────────────

    private void loadFonts() {
        String[] files = {"Inter-Regular.ttf", "Inter-Medium.ttf", "Inter-SemiBold.ttf", "JetBrainsMono-Regular.ttf"};
        for (int i = 0; i < files.length; i++) {
            Path file = Assets.path("fonts", files[i]);
            try {
                if (file != null && Files.exists(file)) faces[i] = Font.createFont(Font.TRUETYPE_FONT, file.toFile());
            } catch (Exception e) {
                System.err.println("Pointbridge: could not load " + file + ": " + e.getMessage());
            }
            if (faces[i] == null) faces[i] = i == MONO ? new Font(Font.MONOSPACED, Font.PLAIN, 1) : new Font(Font.SANS_SERIF, i == REGULAR ? Font.PLAIN : Font.BOLD, 1);
            Font probe = faces[i].deriveFont(100f);
            LineMetrics metrics = probe.getLineMetrics("Hgjy", frc);
            ascent[i] = metrics.getAscent() / 100f;
            descent[i] = metrics.getDescent() / 100f;
            capHeight[i] = (float) probe.createGlyphVector(frc, "H").getVisualBounds().getHeight() / 100f;
        }
    }

    private Font face(int face, String text) {
        Font font = faces[face];
        if (font.canDisplayUpTo(text) == -1) return font;
        return new Font(face == MONO ? Font.MONOSPACED : Font.DIALOG, face == REGULAR || face == MONO ? Font.PLAIN : Font.BOLD, 1);
    }

    /** Height of a line box (ascent + descent) in UI units. */
    float lineBox(float size, int face) { return (ascent[face] + descent[face]) * size; }
    float ascent(float size, int face) { return ascent[face] * size; }
    float capHeight(float size, int face) { return capHeight[face] * size; }

    float textWidth(String text, float size, int face) {
        if (text == null || text.isEmpty()) return 0;
        String key = face + "|" + size + "|" + text;
        Float cached = widthCache.get(key);
        if (cached != null) return cached;
        if (widthCache.size() > 20000) widthCache.clear();
        float width = (float) face(face, text).deriveFont(size * 8).getStringBounds(text, frc).getWidth() / 8;
        widthCache.put(key, width);
        return width;
    }

    /** Longest prefix of text (plus an ellipsis when cut) that fits {@code maxWidth}. */
    String ellipsize(String text, float maxWidth, float size, int face) {
        if (text == null) return "";
        if (textWidth(text, size, face) <= maxWidth) return text;
        int lo = 0, hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (textWidth(text.substring(0, mid).stripTrailing() + "…", size, face) <= maxWidth) lo = mid; else hi = mid - 1;
        }
        return lo == 0 ? "…" : text.substring(0, lo).stripTrailing() + "…";
    }

    void text(String text, float x, float y, float size, int colour) { text(text, x, y, size, colour, REGULAR); }

    /** Draws text with the top of its line box at {@code y}. */
    void text(String text, float x, float y, float size, int colour, int face) {
        if (text == null || text.isEmpty()) return;
        textBaseline(text, x, y + ascent[face] * size, size, colour, face);
    }

    /** Draws text vertically centred on the cap height around {@code centerY}. */
    void textMid(String text, float x, float centerY, float size, int colour, int face) {
        if (text == null || text.isEmpty()) return;
        textBaseline(text, x, centerY + capHeight[face] * size / 2, size, colour, face);
    }

    void textBaseline(String text, float x, float baseline, float size, int colour, int face) {
        if (text == null || text.isEmpty() || (colour >>> 24) == 0) return;
        float devicePx = Math.round(size * pixelScale * 4) / 4f;
        String base = face + "|" + devicePx + "|" + text;
        if (pixelAligned()) {
            // Where the string's origin lands, to the nearest quarter pixel: a raster made at that phase is blitted 1:1.
            int[] px = phase(tx(x, baseline) - TEXT_PAD), py = phase(ty(x, baseline));
            TextTexture t = textCache.get(base + "|" + px[1] + py[1]);
            if (t == null && textRasters < TEXT_RASTERS_PER_FRAME) t = cacheText(base, rasterize(base, text, devicePx, face, px[1], py[1]));
            if (t != null) {
                imageDevice(t.id(), px[0] - (int) Math.floor(t.phaseX()), py[0] - t.baseline(), t.width(), t.height(), colour);
                return;
            }
            // Over this frame's raster budget (a big animation): draw another phase's raster at the exact position, filtered.
            t = textAnyPhase.get(base);
            if (t == null) t = cacheText(base, rasterize(base, text, devicePx, face, 0, 0));
            float ox = px[0] + px[1] / (float) PHASES - t.phaseX(), oy = py[0] + py[1] / (float) PHASES - t.phaseY() - t.baseline();
            quad(t.id(), ox, oy, ox + t.width(), oy, ox + t.width(), oy + t.height(), ox, oy + t.height(), colour);
        } else {
            TextTexture t = textCache.get(base + "|00");
            if (t == null) t = textAnyPhase.get(base);
            if (t == null) t = cacheText(base, rasterize(base, text, devicePx, face, 0, 0));
            float s = 1 / pixelScale;
            image(t.id(), x - (TEXT_PAD + t.phaseX()) * s, baseline - (t.baseline() + t.phaseY()) * s, t.width() * s, t.height() * s, colour);
        }
    }

    /** Left inset of a string inside its raster, in framebuffer pixels (room for glyphs that overhang their origin). */
    private static final int TEXT_PAD = 2;

    private TextTexture cacheText(String base, TextTexture t) {
        TextTexture old = textCache.put(base + "|" + Math.round(t.phaseX() * PHASES) + Math.round(t.phaseY() * PHASES), t);
        if (old != null) { deleteTexture(old.id()); textTexels -= (long) old.width() * old.height(); }
        textAnyPhase.put(base, t);
        textTexels += (long) t.width() * t.height();
        while ((textCache.size() > TEXT_CACHE_ENTRIES || textTexels > TEXT_CACHE_TEXELS) && textCache.size() > 1) {
            var it = textCache.entrySet().iterator();
            TextTexture evicted = it.next().getValue();
            it.remove();
            deleteTexture(evicted.id());
            textTexels -= (long) evicted.width() * evicted.height();
            if (textAnyPhase.get(evicted.base()) == evicted) textAnyPhase.remove(evicted.base());
        }
        return t;
    }

    /** Rasterizes a string with its origin {@code phaseX}/{@code phaseY} quarter pixels right of and below whole pixels. */
    private TextTexture rasterize(String base, String text, float devicePx, int face, int phaseX, int phaseY) {
        textRasters++;
        float fx = phaseX / (float) PHASES, fy = phaseY / (float) PHASES;
        Font font = face(face, text).deriveFont(devicePx);
        int width = Math.min(8192, (int) Math.ceil(font.getStringBounds(text, frc).getWidth()) + 7);
        int baseline = TEXT_PAD + (int) Math.ceil(ascent[face] * devicePx);
        int height = baseline + (int) Math.ceil(descent[face] * devicePx) + 4;
        BufferedImage image = new BufferedImage(Math.max(1, width), Math.max(1, height), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setFont(font);
        g.setColor(Color.WHITE);
        // The glyph outlines are filled rather than drawn with drawString: Java2D's glyph cache places glyphs on whole
        // pixels, while a filled outline keeps the quarter-pixel phase.
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.fill(font.createGlyphVector(frc, text).getOutline(TEXT_PAD + fx, baseline + fy));
        g.dispose();
        return new TextTexture(base, texture(image, false, .82f), image.getWidth(), image.getHeight(), baseline, fx, fy);
    }

    @Override
    public void close() {
        flush();
        textCache.values().forEach(t -> glDeleteTextures(t.id()));
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        glDeleteProgram(program);
    }

    /** Word-wraps text to a width, honouring explicit newlines. */
    List<String> wrap(String text, float maxWidth, float size, int face) {
        List<String> out = new ArrayList<>();
        for (String paragraph : text.split("\n", -1)) {
            if (paragraph.isEmpty()) { out.add(""); continue; }
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split("(?<=\\s)")) {
                String candidate = line + word;
                if (line.length() > 0 && textWidth(candidate.stripTrailing(), size, face) > maxWidth) {
                    out.add(line.toString().stripTrailing());
                    line.setLength(0);
                }
                // Break single words that are wider than the line.
                while (line.length() == 0 && textWidth(word.stripTrailing(), size, face) > maxWidth && word.length() > 1) {
                    int cut = word.length() - 1;
                    while (cut > 1 && textWidth(word.substring(0, cut), size, face) > maxWidth) cut--;
                    out.add(word.substring(0, cut));
                    word = word.substring(cut);
                }
                line.append(word);
            }
            out.add(line.toString().stripTrailing());
        }
        return out;
    }
}
