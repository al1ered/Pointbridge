import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

import java.nio.ByteBuffer;
import java.util.Locale;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Motion is sub-pixel. In a hidden GL window at 1.7× (this machine's scale), a plate with a label, an icon and a hairline
 * slides a tenth of a UI unit (0.17 framebuffer pixels) per frame, down and then across, and an icon grows by a tenth
 * of a unit per frame; every part's position or size is measured from the pixels. Snapped drawing moves in whole-pixel
 * steps (0 px, 0 px, 1 px…) and lets the label wander up to half a pixel against its plate; sub-pixel drawing follows the
 * true motion within the quarter-pixel raster phase. Text rasters at the four phases must also be equally sharp.
 */
public class SubpixelTests {
    static final float SCALE = 1.7f, STEP = .1f;
    static final int FRAMES = 41;

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    /** Largest distance from the true motion (after removing the mean offset) and largest frame-to-frame jump, in pixels. */
    record Track(String name, float error, float jump) {
        static Track of(String name, float[] measured, float perFrame) {
            float mean = 0, jump = 0, error = 0;
            for (int k = 0; k < measured.length; k++) {
                mean += (measured[k] - measured[0] - k * perFrame) / measured.length;
                if (k > 0) jump = Math.max(jump, Math.abs(measured[k] - measured[k - 1]));
            }
            for (int k = 0; k < measured.length; k++) error = Math.max(error, Math.abs(measured[k] - measured[0] - k * perFrame - mean));
            return new Track(name, error, jump);
        }

        String line() { return String.format(Locale.ROOT, "%s ±%.3f px (largest step %.3f px)", name, error, jump); }
    }

    static int frameW, frameH;
    static ByteBuffer pixels;

    public static void main(String[] args) {
        GLFWErrorCallback.createPrint(System.err).set();
        check(glfwInit(), "GLFW initializes (needs a display, like --gpu-smoke)");
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_SCALE_FRAMEBUFFER, GLFW_FALSE);
        long window = glfwCreateWindow(640, 320, "Pointbridge sub-pixel check", 0, 0);
        check(window != 0, "hidden OpenGL 3.3 window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            int[] fw = new int[1], fh = new int[1];
            glfwGetFramebufferSize(window, fw, fh);
            frameW = fw[0];
            frameH = fh[0];
            pixels = BufferUtils.createByteBuffer(frameW * frameH * 4);
            try (GpuContext gpu = new GpuContext()) {
                Icons icons = new Icons(gpu);
                slide(gpu, icons, false);
                slide(gpu, icons, true);
                grow(gpu, icons);
                phasesSharp(gpu);
                coarseBackdrop(gpu);
                quarterFrost(gpu);
                icons.close();
            }
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
        System.out.println("PASS: plates, labels, icons and hairlines slide by fractions of a pixel (down and across) with labels in step with their plates; icons grow smoothly; text is equally sharp at every phase");
    }

    /** The plate, label, icon and hairline scene at offset d (UI units), down or across. */
    static void scene(GpuContext gpu, Icons icons, float d, boolean across) {
        gpu.frame(frameW, frameH, SCALE);
        icons.beginFrame();
        float x = 20 + (across ? d : 0), y = 20 + (across ? 0 : d);
        Render2D.fillRound(gpu, x, y, 200, 44, 8, 0xff2a2a2a);
        gpu.textMid("Subpixel Ag", x + 12, y + 22, 12.5f, 0xffffffff, GpuContext.REGULAR);
        icons.draw("ui/pencil", x + 170, y + 14, 16, 0xffffffff);
        if (across) gpu.fill(x + 230, y, x + 230 + 1 / SCALE, y + 44, 0xffffffff);
        else gpu.fill(x, y + 60, x + 200, y + 60 + 1 / SCALE, 0xffffffff);
        gpu.flush();
        read();
    }

    static void slide(GpuContext gpu, Icons icons, boolean across) {
        float[] plate = new float[FRAMES], label = new float[FRAMES], icon = new float[FRAMES], line = new float[FRAMES];
        for (int k = 0; k < FRAMES; k++) {
            scene(gpu, icons, k * STEP, across);
            if (across) {
                // Plate: its left edge, from coverage along a row below the label.
                plate[k] = edge(px(8), px(30), px(56), true, 0x2a);
                label[k] = centroid(px(28), px(160), px(34), px(56), 0x2a, true);
                icon[k] = centroid(px(186), px(216), px(30), px(58), 0x2a, true);
                line[k] = centroid(px(245), px(262), px(22), px(62), 0, true);
            } else {
                plate[k] = edge(px(10), px(36), px(140), false, 0x2a);
                label[k] = centroid(px(28), px(170), px(24), px(62), 0x2a, false);
                icon[k] = centroid(px(186), px(212), px(24), px(62), 0x2a, false);
                line[k] = centroid(px(40), px(200), px(74), px(90), 0, false);
            }
        }
        float perFrame = STEP * SCALE;
        Track p = Track.of("plate", plate, perFrame), t = Track.of("label", label, perFrame), i = Track.of("icon", icon, perFrame), l = Track.of("hairline", line, perFrame);
        float[] relative = new float[FRAMES];
        for (int k = 0; k < FRAMES; k++) relative[k] = label[k] - plate[k];
        Track drift = Track.of("label against its plate", relative, 0);
        String report = (across ? "across: " : "down: ") + String.join("; ", p.line(), t.line(), i.line(), l.line(), drift.line());
        System.out.println(report);
        for (Track track : new Track[]{p, t, i, l}) check(track.error() <= .2f && track.jump() <= .5f, "sub-pixel motion, " + report);
        check(drift.error() <= .2f, "label stays with its plate, " + report);
    }

    /**
     * The backdrops draw their soft field on a coarse grid and interpolate it (to keep an idle canvas cheap on integrated
     * graphics): it must look like the full-resolution field, including at a fractional pan and a zoom.
     */
    static void coarseBackdrop(GpuContext gpu) {
        LiquidGlass glass = new LiquidGlass(gpu);
        check(glass.ready(), "liquid glass shaders compile");
        float[] masses = {40, 30, 1, 160, 90, 1.3f};
        String report = "";
        for (int mode : new int[]{LiquidGlass.BACKDROP_GRAVITY, LiquidGlass.BACKDROP_SMOKE, LiquidGlass.BACKDROP_GRAIN}) {
            for (float[] view : new float[][]{{120.3f, 70.6f, 1f}, {33.7f, 190.2f, 2.3f}}) {
                int[] full = backdropPixels(gpu, glass, mode, view, masses, false), coarse = backdropPixels(gpu, glass, mode, view, masses, true);
                double sum = 0;
                int worst = 0, n = 0;
                for (int i = 0; i < full.length; i++) {
                    int d = Math.abs(full[i] - coarse[i]);
                    sum += d;
                    worst = Math.max(worst, d);
                    n++;
                }
                double mean = sum / n;
                report += String.format(" mode %d zoom %.1f: mean %.2f max %d levels;", mode, view[2], mean, worst);
                check(mean < .6 && worst <= 6, "coarse backdrop matches full resolution:" + report);
            }
        }
        LiquidGlass.coarseSoftField = true;
        System.out.println("backdrop:" + report);
    }

    /**
     * The glass frost blurs a quarter-resolution copy: over fine lines and hard edges (the worst case for a reduced copy)
     * it must match nilmod's half-resolution blur, also as the scene slides under it by fractions of a pixel.
     */
    static void quarterFrost(GpuContext gpu) {
        LiquidGlass glass = new LiquidGlass(gpu);
        String report = "";
        for (int k = 0; k < 3; k++) {
            float shift = k * .37f;
            int[] half = framePixels(gpu, glass, shift, 2), quarter = framePixels(gpu, glass, shift, 4);
            double sum = 0;
            int worst = 0;
            for (int i = 0; i < half.length; i++) {
                int d = Math.abs(half[i] - quarter[i]);
                sum += d;
                worst = Math.max(worst, d);
            }
            double mean = sum / half.length;
            report += String.format(" shift %.2f: mean %.2f max %d levels;", shift, mean, worst);
            check(mean < .5 && worst <= 8, "quarter-resolution frost matches half resolution:" + report);
        }
        LiquidGlass.blurDivisor = 4;
        System.out.println("frost:" + report);
    }

    /** Lines and blocks under one wide bubble, drawn with the frost blurred at 1/{@code divisor}; RGB levels inside the bubble. */
    static int[] framePixels(GpuContext gpu, LiquidGlass glass, float shift, int divisor) {
        LiquidGlass.blurDivisor = divisor;
        gpu.frame(frameW, frameH, SCALE);
        float w = frameW / SCALE, h = frameH / SCALE;
        gpu.fill(0, 0, w, h, 0xff161616);
        for (float x = 4 + shift; x < w; x += 6) gpu.fill(x, 0, x + 1 / SCALE, h, 0xffd0d0d0);
        for (int i = 0; i < 6; i++) gpu.fill(20 + i * 50 + shift, 40, 44 + i * 50 + shift, 90, 0xff000000 | (0x3355aa * (i + 1) & 0xffffff));
        glass.capture(gpu, 0, 0, w, h);
        glass.bubble(gpu, new float[]{w * .3f, h * .5f, 60, w * .55f, h * .5f, 60}, 2, new LiquidGlass.Style());
        gpu.flush();
        read();
        int x0 = px(w * .3f - 30), x1 = px(w * .55f + 30), y0 = frameH - px(h * .5f + 30), y1 = frameH - px(h * .5f - 30);
        int[] out = new int[(x1 - x0) * (y1 - y0) * 3];
        int n = 0;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) for (int c = 0; c < 3; c++) out[n++] = pixels.get((y * frameW + x) * 4 + c) & 255;
        return out;
    }

    /** One backdrop drawn over the whole frame, as RGB levels. */
    static int[] backdropPixels(GpuContext gpu, LiquidGlass glass, int mode, float[] view, float[] masses, boolean coarse) {
        LiquidGlass.coarseSoftField = coarse;
        gpu.frame(frameW, frameH, SCALE);
        gpu.fill(0, 0, frameW / SCALE, frameH / SCALE, 0xff161616);
        glass.backdrop(gpu, mode, 0, 0, frameW / SCALE, frameH / SCALE, 0, view[0], view[1], view[2], 1234.5, 0xff161616, masses, 2);
        gpu.flush();
        read();
        int[] out = new int[frameW * frameH * 3];
        for (int i = 0; i < frameW * frameH; i++) for (int c = 0; c < 3; c++) out[i * 3 + c] = pixels.get(i * 4 + c) & 255;
        return out;
    }

    /** An icon growing from 16 to 20 units: its measured size (from its ink) must grow evenly, not a pixel at a time. */
    static void grow(GpuContext gpu, Icons icons) {
        float[] size = new float[FRAMES];
        double first = 0;
        for (int k = 0; k < FRAMES; k++) {
            gpu.frame(frameW, frameH, SCALE);
            icons.beginFrame();
            float s = 16 + k * STEP;
            icons.draw("ui/square", 40 - s / 2, 40 - s / 2, s, 0xffffffff);
            gpu.flush();
            read();
            double ink = 0;
            for (int y = px(20); y < px(60); y++) for (int x = px(20); x < px(60); x++) ink += level(x, y);
            if (k == 0) first = ink;
            // The square's stroke scales with the icon, so its ink grows with the side squared.
            size[k] = (float) (16 * SCALE * Math.sqrt(ink / first));
        }
        Track t = Track.of("growing icon size", size, STEP * SCALE);
        System.out.println("grow: " + t.line());
        check(t.error() <= .35f && t.jump() <= .75f, "icons grow smoothly: " + t.line());
    }

    /** The same label at the four quarter-pixel phases: equal ink and equal edge energy (sharpness) within a few percent. */
    static void phasesSharp(GpuContext gpu) {
        double[] energy = new double[4], ink = new double[4];
        for (int p = 0; p < 4; p++) {
            gpu.frame(frameW, frameH, SCALE);
            float offset = p / 4f / SCALE;
            gpu.textMid("Sharp text at rest, Ag 0123", 20 + offset, 30 + offset, 12.5f, 0xffffffff, GpuContext.REGULAR);
            gpu.flush();
            read();
            for (int y = px(18); y < px(44); y++)
                for (int x = px(14); x < px(220); x++) {
                    int v = level(x, y);
                    ink[p] += v;
                    int dx = v - level(x + 1, y), dy = v - level(x, y + 1);
                    energy[p] += dx * dx + dy * dy;
                }
        }
        String report = String.format(Locale.ROOT, "phases: ink %.0f/%.0f/%.0f/%.0f, edge energy %.0f/%.0f/%.0f/%.0f", ink[0], ink[1], ink[2], ink[3], energy[0], energy[1], energy[2], energy[3]);
        System.out.println(report);
        for (int p = 1; p < 4; p++) {
            check(Math.abs(ink[p] / ink[0] - 1) < .03, "equal ink at every phase: " + report);
            check(energy[p] / energy[0] > .85, "as sharp at a quarter-pixel phase as on the grid: " + report);
        }
    }

    static int px(float units) { return Math.round(units * SCALE); }

    static void read() {
        pixels.clear();
        glReadPixels(0, 0, frameW, frameH, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    }

    /** Luminance 0–255 at (x, y), y from the top. */
    static int level(int x, int y) {
        if (x < 0 || y < 0 || x >= frameW || y >= frameH) return 0;
        int i = ((frameH - 1 - y) * frameW + x) * 4;
        return ((pixels.get(i) & 255) * 30 + (pixels.get(i + 1) & 255) * 59 + (pixels.get(i + 2) & 255) * 11) / 100;
    }

    /** Intensity centroid (x or y, pixels) of what is brighter than {@code floor} in a box. */
    static float centroid(int x0, int x1, int y0, int y1, int floor, boolean horizontal) {
        double sum = 0, weighted = 0;
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++) {
                double v = Math.max(0, level(x, y) - floor);
                sum += v;
                weighted += v * ((horizontal ? x : y) + .5);
            }
        return sum == 0 ? 0 : (float) (weighted / sum);
    }

    /** Where a flat fill of {@code plate} brightness starts along a row (horizontal) or column, from how much of the run it covers. */
    static float edge(int from, int to, int at, boolean horizontal, int plate) {
        double covered = 0;
        for (int i = from; i < to; i++) covered += Math.min(1, (horizontal ? level(i, at) : level(at, i)) / (double) plate);
        return (float) (to - covered);
    }
}
