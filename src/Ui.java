import java.util.*;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;

/**
 * Immediate-mode UI frame state shared by every panel: units and input, hit testing with
 * occlusion, eased animation values, tooltips, cursors, keyboard focus and the small widget set
 * (icon buttons, text fields, segmented controls) the workspace is built from.
 *
 * Hit regions registered during a frame are used for hover and clicks in the next one, so the
 * last region drawn on top wins — menus and modals occlude the panels below them for free.
 */
final class Ui {
    // ── Palette (matches heavywip2) ───────────────────────────────────────
    static final int BG = 0xff000000, PANEL = 0xff0e0e0e, CANVAS = 0xff161616, SURFACE = 0xff161616,
            RAISED = 0xff1c1c1c, RAISED_HI = 0xff242424, BORDER = 0xff262626, BORDER_HI = 0xff3a3a3a, HAIRLINE = 0xff1f1f1f;
    static final int TEXT = 0xffededed, TEXT_2 = 0xffa1a1a1, TEXT_3 = 0xff6f6f6f, TEXT_4 = 0xff4b4b4b;
    static final int GREEN = 0xff4ade80, AMBER = 0xfffbbf24, RED = 0xfff87171, BLUE = 0xff7ab8ff;
    static final int USER_BUBBLE = 0xff4a4a4a, AGENT_BUBBLE = 0xff212121;
    /** A folded paste inside a text field: a plate the width of its placeholder, and the placeholder's own ink. */
    static final int CHIP_PLATE = 0xff26344a, CHIP_TEXT = 0xffbed4f2;

    /** Panel header row: height and title size shared by Project, Live and Chat so the headers line up. */
    static final float HEADER = 34, TITLE_SIZE = 12.5f;
    static final int CURSOR_ARROW = 0, CURSOR_HAND = 1, CURSOR_TEXT = 2, CURSOR_MOVE = 3;

    record Hit(String id, float x, float y, float w, float h, int cursor, Runnable click, Runnable press) {
        boolean contains(float px, float py) { return px >= x && px < x + w && py >= y && py < y + h; }
    }

    final GpuContext gpu;
    final Icons icons;
    float w, h, mx, my;
    double time, dt;
    long frame;
    /** Set whenever an animation has not settled this frame; the loop keeps rendering while true. */
    boolean animating;
    /** Skip easing entirely (smoke renders, reduced motion). */
    boolean instant;
    double wakeAt = Double.MAX_VALUE;

    private final List<Hit> hits = new ArrayList<>();
    private List<Hit> previous = new ArrayList<>();
    String hot, pressed, focus;
    private final Map<String, float[]> eased = new HashMap<>();
    private final Map<String, Long> easedUsed = new HashMap<>();
    private final Map<String, TextInput> inputs = new HashMap<>();
    private final Map<String, FieldGeometry> fields = new HashMap<>();
    private String tipId, tipText;
    private double tipSince;
    private Runnable tipPainter;
    private final long[] cursors = new long[4];
    private int cursorShown = -1;
    int cursorOverride = -1;
    long window;

    Ui(GpuContext gpu, Icons icons) {
        this.gpu = gpu;
        this.icons = icons;
    }

    // ── Frame lifecycle ───────────────────────────────────────────────────

    void begin(float width, float height, double now) {
        dt = frame == 0 ? 0 : Math.min(.1, Math.max(0, now - time));
        time = now;
        w = width;
        h = height;
        frame++;
        animating = false;
        wakeAt = Double.MAX_VALUE;
        hits.clear();
        hot = topmost(mx, my);
        tipText = null;
        tipPainter = null;
    }

    void end() {
        drawTooltip();
        previous = new ArrayList<>(hits);
        hot = topmost(mx, my);
        if (frame % 900 == 0) {
            easedUsed.entrySet().removeIf(e -> {
                boolean stale = frame - e.getValue() > 900;
                if (stale) eased.remove(e.getKey());
                return stale;
            });
        }
        updateCursor();
    }

    private String topmost(float x, float y) {
        for (int i = previous.size() - 1; i >= 0; i--) if (previous.get(i).contains(x, y)) return previous.get(i).id();
        return null;
    }

    Hit hitAt(float x, float y) {
        for (int i = previous.size() - 1; i >= 0; i--) if (previous.get(i).contains(x, y)) return previous.get(i);
        return null;
    }

    /** The topmost hit region from the last frame whose id matches. */
    Hit hitMatching(java.util.function.Predicate<String> id) {
        for (int i = previous.size() - 1; i >= 0; i--) if (id.test(previous.get(i).id())) return previous.get(i);
        return null;
    }

    Hit hit(String id) {
        for (int i = previous.size() - 1; i >= 0; i--) if (previous.get(i).id().equals(id)) return previous.get(i);
        return null;
    }

    void region(String id, float x, float y, float width, float height, int cursor, Runnable click) {
        hits.add(new Hit(id, x, y, width, height, cursor, click, null));
    }

    void region(String id, float x, float y, float width, float height, int cursor, Runnable click, Runnable press) {
        hits.add(new Hit(id, x, y, width, height, cursor, click, press));
    }

    /** Blocks everything below (menus, modals). */
    void blocker(String id, Runnable click) { region(id, 0, 0, w, h, CURSOR_ARROW, click); }

    /** Modifiers of the mouse event being handled (set by the window before press and release). */
    int mouseMods;

    /** Shift was held for the click being handled: the "harder" variant of a button (force stop). */
    boolean shiftClick() { return (mouseMods & GLFW_MOD_SHIFT) != 0; }

    boolean hover(String id) { return id.equals(hot); }
    boolean hoverPrefix(String prefix) { return hot != null && hot.startsWith(prefix); }
    boolean held(String id) { return id.equals(pressed) && id.equals(hot); }

    /** Mouse press: returns the hit under the cursor and runs its press handler. */
    Hit press() {
        Hit hit = hitAt(mx, my);
        pressed = hit == null ? null : hit.id();
        if (hit != null && hit.press() != null) hit.press().run();
        return hit;
    }

    /** Mouse release: clicks when released over the same region it was pressed on. */
    void release() {
        String was = pressed;
        pressed = null;
        if (was == null) return;
        Hit hit = hitAt(mx, my);
        if (hit != null && hit.id().equals(was) && hit.click() != null) {
            long windows = Sounds.windowSounds();
            hit.click().run();
            // A click that opened or closed a window lets that window's sound play alone; dismissing by clicking
            // outside (a blocker) makes no click.
            if (Sounds.windowSounds() == windows && !hit.id().endsWith(".dismiss") && !hit.id().endsWith(".backdrop")) Sounds.click();
        }
    }

    // ── Animation ─────────────────────────────────────────────────────────

    /** Exponentially eases a named value toward a target; {@code speed} is roughly 1/seconds. */
    float ease(String key, float target, float speed) {
        float[] v = eased.get(key);
        easedUsed.put(key, frame);
        if (v == null) { eased.put(key, new float[]{target}); return target; }
        if (instant) { v[0] = target; return target; }
        v[0] += (target - v[0]) * (1 - (float) Math.exp(-speed * dt));
        // Settles when within a hair of the target: 0.15% for 0..1 blends, at most 0.01 units for positions (so a slide
        // toward y = 800 doesn't end with a visible jump).
        if (Math.abs(target - v[0]) < Math.min(.0015f * Math.max(1, Math.abs(target)), .01f)) v[0] = target; else animating = true;
        return v[0];
    }

    float ease(String key, boolean on) { return ease(key, on ? 1 : 0, 18); }

    /** Sets an eased value immediately (e.g. to start an entry animation from a known value). */
    void snap(String key, float value) {
        eased.put(key, new float[]{value});
        easedUsed.put(key, frame);
    }

    /** Linear progress 0..1 since {@code start} over {@code duration} seconds, keeping the loop alive until done. */
    float progress(double start, double duration) {
        if (instant) return 1;
        float t = (float) Math.max(0, Math.min(1, (time - start) / duration));
        if (t < 1) animating = true;
        return t;
    }

    void wake(double at) { wakeAt = Math.min(wakeAt, at); }

    static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
    static float easeOut(float t) { float u = 1 - t; return 1 - u * u * u; }
    static float easeOutBack(float t) { float c1 = 1.4f, c3 = c1 + 1; float u = t - 1; return 1 + c3 * u * u * u + c1 * u * u; }
    static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    static int mix(int a, int b, float t) { return Render2D.lerpColor(a, b, clamp(t, 0, 1)); }
    static int alpha(int argb, float a) { return (Math.round(((argb >>> 24) & 255) * clamp(a, 0, 1)) << 24) | (argb & 0xffffff); }

    // ── Cursors and tooltips ──────────────────────────────────────────────

    private void updateCursor() {
        if (window == 0) return;
        int kind = CURSOR_ARROW;
        if (cursorOverride >= 0) kind = cursorOverride;
        else {
            Hit hit = pressed != null ? hit(pressed) : hitAt(mx, my);
            if (hit != null) kind = hit.cursor();
        }
        if (kind == cursorShown) return;
        cursorShown = kind;
        if (cursors[kind] == 0 && kind != CURSOR_ARROW) {
            cursors[kind] = glfwCreateStandardCursor(switch (kind) {
                case CURSOR_HAND -> GLFW_POINTING_HAND_CURSOR;
                case CURSOR_TEXT -> GLFW_IBEAM_CURSOR;
                case CURSOR_MOVE -> GLFW_RESIZE_ALL_CURSOR;
                default -> GLFW_ARROW_CURSOR;
            });
        }
        glfwSetCursor(window, cursors[kind]);
    }

    void destroyCursors() {
        for (long c : cursors) if (c != 0) glfwDestroyCursor(c);
    }

    /** Shows a delayed tooltip while {@code id} is hovered. Text after a tab is drawn as a dimmer shortcut hint. */
    void tooltip(String id, String text) {
        if (!hover(id) || pressed != null) return;
        if (!id.equals(tipId)) { tipId = id; tipSince = time; }
        tipText = text;
    }

    /** Custom-painted hover card; the painter runs after all panels so it floats on top. */
    void tooltip(String id, Runnable painter) {
        if (!hover(id) || pressed != null) return;
        if (!id.equals(tipId)) { tipId = id; tipSince = time; }
        tipPainter = painter;
    }

    /** 0..1 fade for the active tooltip (after its delay). */
    float tooltipAlpha() {
        double delay = .45;
        if (time - tipSince < delay) { wake(tipSince + delay); return instant ? 1 : 0; }
        return easeOut(progress(tipSince + delay, .12));
    }

    private void drawTooltip() {
        if (tipText == null && tipPainter == null) { if (hot == null || !hot.equals(tipId)) tipId = null; return; }
        if (tipPainter != null) { tipPainter.run(); return; }
        float a = tooltipAlpha();
        if (a <= 0) return;
        String[] parts = tipText.split("\t", 2);
        float size = 11, padX = 8, height = 24;
        float w1 = gpu.textWidth(parts[0], size, GpuContext.MEDIUM);
        float w2 = parts.length > 1 ? gpu.textWidth(parts[1], size, GpuContext.REGULAR) + 10 : 0;
        float width = w1 + w2 + padX * 2;
        float x = clamp(mx + 12, 6, w - width - 6), y = my + 18;
        if (y + height > h - 6) y = my - height - 10;
        gpu.pushOpacity(a);
        gpu.pushTransform();
        gpu.translate(0, (1 - a) * 3);
        shadow(x, y, width, height, 7, 10, .3f);
        Render2D.fillRound(gpu, x, y, width, height, 7, 0xff262626);
        gpu.textMid(parts[0], x + padX, y + height / 2, size, TEXT, GpuContext.MEDIUM);
        if (parts.length > 1) gpu.textMid(parts[1], x + padX + w1 + 10, y + height / 2, size, TEXT_3, GpuContext.REGULAR);
        gpu.popTransform();
        gpu.popOpacity();
    }

    // ── Drawing helpers ───────────────────────────────────────────────────

    void panel(float x, float y, float width, float height, int colour) {
        Render2D.fillRound(gpu, x, y, width, height, 12, colour);
    }

    /** A one-framebuffer-pixel horizontal rule. */
    void hairline(float x1, float y, float x2, int colour) {
        float t = 1 / gpu.pixelScale();
        gpu.fill(x1, y, x2, y + t, colour);
    }

    void shadow(float x, float y, float width, float height, float radius, float spread, float strength) {
        Render2D.fillRoundSoft(gpu, x + spread * .15f, y + spread * .35f, width - spread * .3f, height - spread * .2f, radius, spread, alpha(0xff000000, strength));
    }

    float textWidth(String text, float size, int face) { return gpu.textWidth(text, size, face); }

    // ── Widgets ───────────────────────────────────────────────────────────

    /** Square icon button with an animated hover plate, press squash and optional tooltip. */
    void iconButton(String id, String icon, float x, float y, float size, float iconSize, String tip, Runnable click) {
        iconButton(id, icon, x, y, size, iconSize, tip, click, false, TEXT_2);
    }

    void iconButton(String id, String icon, float x, float y, float size, float iconSize, String tip, Runnable click, boolean active, int colour) {
        region(id, x, y, size, size, CURSOR_HAND, click);
        float hoverT = ease("hover." + id, hover(id) || active);
        float pressT = ease("press." + id, held(id) ? 1 : 0, 30);
        if (hoverT > 0.01f) Render2D.fillRound(gpu, x, y, size, size, Math.min(8, size / 2.6f), alpha(0xff262626, hoverT));
        gpu.pushTransform();
        gpu.scaleAbout(x + size / 2, y + size / 2, 1 - pressT * .08f);
        icons.draw("ui/" + icon, x + (size - iconSize) / 2, y + (size - iconSize) / 2, iconSize, mix(colour, TEXT, hoverT));
        gpu.popTransform();
        if (tip != null) tooltip(id, tip);
    }

    /** Text button. {@code primary} draws the light filled style. */
    void button(String id, String label, float x, float y, float width, float height, boolean primary, boolean enabled, Runnable click) {
        region(id, x, y, width, height, enabled ? CURSOR_HAND : CURSOR_ARROW, enabled ? click : null);
        float hoverT = ease("hover." + id, enabled && hover(id));
        float pressT = ease("press." + id, held(id) ? 1 : 0, 30);
        gpu.pushTransform();
        gpu.scaleAbout(x + width / 2, y + height / 2, 1 - pressT * .03f);
        // Flat: the fill alone carries the button, a step above whatever it sits on.
        int fill = primary ? mix(0xffe9e9e9, 0xffffffff, hoverT) : mix(0xff262626, 0xff303030, hoverT);
        if (!enabled) fill = primary ? 0xff3a3a3a : 0xff1c1c1c;
        Render2D.fillRound(gpu, x, y, width, height, 8, fill);
        int colour = primary ? (enabled ? 0xff0a0a0a : TEXT_3) : (enabled ? TEXT : TEXT_3);
        float tw = gpu.textWidth(label, 12, GpuContext.MEDIUM);
        gpu.textMid(label, x + (width - tw) / 2, y + height / 2, 12, colour, GpuContext.MEDIUM);
        gpu.popTransform();
    }

    /** Options with a sliding highlight. Each option is {label, iconName or null}. */
    void segmented(String id, String[][] options, int selected, float x, float y, float width, float height, Consumer<Integer> choose) {
        // A recessed track with the chosen option raised out of it: no outlines, so a column of these stays calm.
        // Light themes spread the greys below the canvas widely and the ones just above it narrowly, so there the
        // track sinks toward the background and the chosen plate takes the brightest surface.
        boolean light = GpuContext.lightTheme();
        Render2D.fillRound(gpu, x, y, width, height, 9, light ? 0xff030303 : 0xff0b0b0b);
        float seg = (width - 4) / options.length;
        float slide = ease(id + ".slide", selected, 16);
        float sx = x + 2 + slide * seg;
        Render2D.fillRound(gpu, sx, y + 2, seg, height - 4, 7, light ? 0xff161616 : 0xff292929);
        for (int i = 0; i < options.length; i++) {
            int index = i;
            String oid = id + "." + i;
            float ox = x + 2 + i * seg;
            region(oid, ox, y, seg, height, CURSOR_HAND, () -> choose.accept(index));
            float on = 1 - Math.min(1, Math.abs(slide - i));
            float hoverT = ease("hover." + oid, hover(oid));
            int colour = mix(mix(TEXT_3, TEXT_2, hoverT), TEXT, on);
            String label = options[i][0], icon = options[i].length > 1 ? options[i][1] : null;
            float iconSize = icon == null ? 0 : 14;
            float tw = gpu.textWidth(label, 12, GpuContext.MEDIUM);
            float total = tw + (icon == null ? 0 : iconSize + 7);
            float cx = ox + (seg - total) / 2;
            if (icon != null) {
                int tint = icon.startsWith("providers/") ? alpha(0xffffffff, .55f + .45f * Math.max(on, hoverT)) : colour;
                icons.draw(icon, cx, y + (height - iconSize) / 2, iconSize, tint);
                cx += iconSize + 7;
            }
            gpu.textMid(label, cx, y + height / 2, 12, colour, GpuContext.MEDIUM);
        }
    }

    // ── Text fields ───────────────────────────────────────────────────────

    private record FieldGeometry(float x, float y, float w, float h, float innerX, float innerY, float innerW, float size, float lineHeight, float ox, float oy, List<int[]> lines) {}

    TextInput input(String id) { return inputs.get(id); }

    /** Associates a buffer with a field id before its first draw (so it can take focus immediately). */
    void bind(String id, TextInput in) { inputs.put(id, in); }

    void focus(String id) {
        if (!Objects.equals(focus, id)) {
            focus = id;
            TextInput in = id == null ? null : inputs.get(id);
            if (in != null) in.touched = time;
        }
    }

    /**
     * Draws an editable field. Multiline fields wrap and scroll to the caret.
     * {@code chrome} false draws only the text (the caller paints the container).
     */
    void textField(String id, TextInput in, float x, float y, float width, float height, String placeholder, float size, float padX, float padY, boolean chrome) {
        inputs.put(id, in);
        boolean focused = id.equals(focus);
        float focusT = ease("focus." + id, focused);
        float hoverT = ease("hover." + id, hover(id));
        region(id, x, y, width, height, CURSOR_TEXT, null, () -> {
            focus(id);
            placeCaret(id, glfwGetKey(window, GLFW_KEY_LEFT_SHIFT) == GLFW_PRESS || glfwGetKey(window, GLFW_KEY_RIGHT_SHIFT) == GLFW_PRESS);
        });
        // Flat: a recessed plate that sinks further while focused. Darker rather than lighter, because light themes
        // map the greys below the canvas onto a wider range than the ones just above it.
        if (chrome) Render2D.fillRound(gpu, x, y, width, height, 8, mix(mix(0xff0b0b0b, 0xff070707, hoverT), 0xff000000, focusT));
        float innerX = x + padX, innerY = y + padY, innerW = width - padX * 2, innerH = height - padY * 2;
        float lineHeight = Math.round(size * 1.45f);
        String value = in.value();
        List<int[]> lines = layout(value, in.multiline ? innerW : Float.MAX_VALUE, size);
        int caretLine = lineOf(lines, in.caret);
        float caretX = gpu.textWidth(value.substring(lines.get(caretLine)[0], in.caret), size, GpuContext.REGULAR);
        if (in.multiline) {
            float caretTop = caretLine * lineHeight;
            float target = in.scroll;
            if (caretTop < target) target = caretTop;
            if (caretTop + lineHeight > target + innerH) target = caretTop + lineHeight - innerH;
            target = clamp(target, 0, Math.max(0, lines.size() * lineHeight - innerH));
            in.scroll = focused ? target : clamp(in.scroll, 0, Math.max(0, lines.size() * lineHeight - innerH));
        } else {
            float target = in.scroll;
            if (caretX - target > innerW - 2) target = caretX - innerW + 2;
            if (caretX - target < 0) target = caretX;
            in.scroll = Math.max(0, target);
        }

        gpu.clip(x + 1, y + 1, width - 2, height - 2);
        float ox = in.multiline ? 0 : -in.scroll, oy = in.multiline ? -in.scroll : (innerH - lineHeight) / 2;
        fields.put(id, new FieldGeometry(x, y, width, height, innerX, innerY, innerW, size, lineHeight, ox, oy, lines));
        if (value.isEmpty() && placeholder != null) {
            gpu.textMid(placeholder, innerX, innerY + oy + lineHeight / 2, size, TEXT_3, GpuContext.REGULAR);
        }
        List<int[]> atoms = in.atoms();
        for (int[] a : atoms) {
            for (int i = 0; i < lines.size(); i++) {
                int[] line = lines.get(i);
                int s = Math.max(a[0], line[0]), e = Math.min(a[1], line[1]);
                if (s >= e) continue;
                float x0 = gpu.textWidth(value.substring(line[0], s), size, GpuContext.REGULAR);
                float x1 = gpu.textWidth(value.substring(line[0], e), size, GpuContext.REGULAR);
                Render2D.fillRound(gpu, innerX + ox + x0 - 3, innerY + oy + i * lineHeight + 1, x1 - x0 + 6, lineHeight - 2, 5, CHIP_PLATE);
            }
        }
        if (focused && in.hasSelection()) {
            int s = in.selectionStart(), e = in.selectionEnd();
            for (int i = 0; i < lines.size(); i++) {
                int[] line = lines.get(i);
                int a = Math.max(s, line[0]), b = Math.min(e, line[1]);
                if (a > b || (a == b && !(s <= line[1] && e > line[1]))) continue;
                float x0 = gpu.textWidth(value.substring(line[0], a), size, GpuContext.REGULAR);
                float x1 = gpu.textWidth(value.substring(line[0], b), size, GpuContext.REGULAR) + (e > line[1] ? 4 : 0);
                Render2D.fillRound(gpu, innerX + ox + x0, innerY + oy + i * lineHeight + 1, Math.max(2, x1 - x0), lineHeight - 2, 3, 0xff2f4a6e);
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            float ly = innerY + oy + i * lineHeight;
            if (ly + lineHeight < y || ly > y + height) continue;
            int[] line = lines.get(i);
            if (atoms.isEmpty()) {
                gpu.textMid(value.substring(line[0], line[1]), innerX + ox, ly + lineHeight / 2, size, TEXT, GpuContext.REGULAR);
                continue;
            }
            // Split at the placeholders so each is drawn in the chip's own colour.
            float cx = innerX + ox;
            int at = line[0];
            for (int[] a : atoms) {
                int s = Math.max(a[0], line[0]), e = Math.min(a[1], line[1]);
                if (s >= e) continue;
                if (s > at) {
                    String run = value.substring(at, s);
                    gpu.textMid(run, cx, ly + lineHeight / 2, size, TEXT, GpuContext.REGULAR);
                    cx += gpu.textWidth(run, size, GpuContext.REGULAR);
                }
                String chip = value.substring(s, e);
                gpu.textMid(chip, cx, ly + lineHeight / 2, size, CHIP_TEXT, GpuContext.REGULAR);
                cx += gpu.textWidth(chip, size, GpuContext.REGULAR);
                at = e;
            }
            if (at < line[1]) gpu.textMid(value.substring(at, line[1]), cx, ly + lineHeight / 2, size, TEXT, GpuContext.REGULAR);
        }
        if (focused) {
            double since = time - in.touched;
            boolean on = since < .6 || ((long) ((since - .6) / .53)) % 2 == 1;
            if (!instant) wake(in.touched + .6 + (Math.floor(Math.max(0, since - .6) / .53) + 1) * .53);
            if (on) {
                float cy = innerY + oy + caretLine * lineHeight;
                gpu.fill(innerX + ox + caretX, cy + 3, innerX + ox + caretX + Math.max(.75f, 1.5f / gpu.pixelScale()), cy + lineHeight - 3, 0xffe8e8e8);
            }
        }
        gpu.unclip();
    }

    /** Places the caret of a field at the current mouse position (also used while drag-selecting). */
    void placeCaret(String id, boolean extend) {
        int at = indexAt(id);
        TextInput in = inputs.get(id);
        if (at < 0 || in == null) return;
        in.place(at, extend);
        in.touched = time;
    }

    /** The character index of a field nearest the mouse, or -1 when the field wasn't drawn. */
    int indexAt(String id) {
        FieldGeometry g = fields.get(id);
        TextInput in = inputs.get(id);
        if (g == null || in == null) return -1;
        String value = in.value();
        int lineIndex;
        float localX;
        if (in.multiline) {
            lineIndex = (int) Math.floor((my - g.innerY() + in.scroll) / g.lineHeight());
            localX = mx - g.innerX();
        } else {
            lineIndex = 0;
            localX = mx - g.innerX() + in.scroll;
        }
        lineIndex = Math.max(0, Math.min(g.lines().size() - 1, lineIndex));
        int[] line = g.lines().get(lineIndex);
        int best = line[0];
        float bestDistance = Float.MAX_VALUE;
        for (int i = line[0]; i <= line[1]; i++) {
            float d = Math.abs(gpu.textWidth(value.substring(line[0], i), g.size(), GpuContext.REGULAR) - localX);
            if (d < bestDistance) { bestDistance = d; best = i; }
        }
        return best;
    }

    /**
     * Where a character range of a field landed on screen, one {x, y, w, h} per line it covers; rows scrolled out of the
     * field are left out. Empty when the field wasn't drawn this frame.
     */
    List<float[]> rects(String id, int start, int end) {
        List<float[]> out = new ArrayList<>();
        FieldGeometry g = fields.get(id);
        TextInput in = inputs.get(id);
        if (g == null || in == null) return out;
        String value = in.value();
        for (int i = 0; i < g.lines().size(); i++) {
            int[] line = g.lines().get(i);
            int s = Math.max(start, line[0]), e = Math.min(end, line[1]);
            if (s >= e || e > value.length()) continue;
            float ry = g.innerY() + g.oy() + i * g.lineHeight();
            if (ry + g.lineHeight() <= g.y() || ry >= g.y() + g.h()) continue;
            float x0 = gpu.textWidth(value.substring(line[0], s), g.size(), GpuContext.REGULAR);
            float x1 = gpu.textWidth(value.substring(line[0], e), g.size(), GpuContext.REGULAR);
            out.add(new float[]{g.innerX() + g.ox() + x0, ry, x1 - x0, g.lineHeight()});
        }
        return out;
    }

    /** Wraps text into [start, end) index ranges so carets map back to the buffer. */
    List<int[]> layout(String text, float maxWidth, float size) {
        List<int[]> lines = new ArrayList<>();
        int start = 0, n = text.length();
        while (true) {
            int newline = text.indexOf('\n', start);
            int paragraphEnd = newline < 0 ? n : newline;
            int s = start;
            while (gpu.textWidth(text.substring(s, paragraphEnd), size, GpuContext.REGULAR) > maxWidth && paragraphEnd - s > 1) {
                int lo = s + 1, hi = paragraphEnd;
                while (lo < hi) {
                    int mid = (lo + hi + 1) / 2;
                    if (gpu.textWidth(text.substring(s, mid), size, GpuContext.REGULAR) <= maxWidth) lo = mid; else hi = mid - 1;
                }
                int space = text.lastIndexOf(' ', lo - 1);
                int breakAt = space >= s + 1 && space < lo ? space + 1 : Math.max(lo, s + 1);
                lines.add(new int[]{s, breakAt});
                s = breakAt;
            }
            lines.add(new int[]{s, paragraphEnd});
            if (newline < 0) break;
            start = newline + 1;
        }
        return lines;
    }

    private static int lineOf(List<int[]> lines, int caret) {
        for (int i = 0; i < lines.size(); i++) {
            int[] line = lines.get(i);
            boolean softBreakNext = i + 1 < lines.size() && lines.get(i + 1)[0] == line[1];
            if (caret >= line[0] && (caret < line[1] || (caret == line[1] && !softBreakNext))) return i;
        }
        return lines.size() - 1;
    }

    /** Editing keys for the focused field. Enter, Escape and Tab are left to the caller. */
    boolean key(int key, int mods) {
        TextInput in = focus == null ? null : inputs.get(focus);
        if (in == null) return false;
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0, shift = (mods & GLFW_MOD_SHIFT) != 0;
        switch (key) {
            case GLFW_KEY_BACKSPACE -> in.backspace(ctrl);
            case GLFW_KEY_DELETE -> in.delete(ctrl);
            case GLFW_KEY_LEFT -> in.left(shift, ctrl);
            case GLFW_KEY_RIGHT -> in.right(shift, ctrl);
            case GLFW_KEY_UP -> in.vertical(-1, shift);
            case GLFW_KEY_DOWN -> in.vertical(1, shift);
            case GLFW_KEY_HOME -> { if (ctrl) in.place(0, shift); else in.home(shift); }
            case GLFW_KEY_END -> { if (ctrl) in.place(in.length(), shift); else in.end(shift); }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                if (!in.multiline || ctrl) return false;
                in.insert("\n");
            }
            default -> {
                if (!ctrl) return false;
                switch (key) {
                    case GLFW_KEY_A -> in.selectAll();
                    case GLFW_KEY_C -> { if (in.hasSelection()) glfwSetClipboardString(window, in.selected()); }
                    case GLFW_KEY_X -> { if (in.hasSelection()) { glfwSetClipboardString(window, in.selected()); in.insert(""); } }
                    case GLFW_KEY_V -> { String clip = glfwGetClipboardString(window); if (clip != null) in.paste(clip); }
                    case GLFW_KEY_Z -> { if (shift) in.redo(); else in.undo(); }
                    case GLFW_KEY_Y -> in.redo();
                    default -> { return false; }
                }
            }
        }
        in.touched = time;
        return true;
    }

    boolean character(int codepoint) {
        TextInput in = focus == null ? null : inputs.get(focus);
        if (in == null) return false;
        in.insert(new String(Character.toChars(codepoint)));
        in.touched = time;
        return true;
    }

    /**
     * Window-coordinate units per UI unit. Wayland and macOS report window coordinates in
     * logical pixels already (the compositor applies the display scale), so only the user's
     * zoom applies; X11 and Windows report physical pixels plus a DPI content scale.
     */
    static float windowScale(boolean logicalCoordinates, float contentScale, float zoom) {
        float base = logicalCoordinates ? 1 : Math.max(1, contentScale);
        return clamp(base * zoom, .5f, 4);
    }
}
