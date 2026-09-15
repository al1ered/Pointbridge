import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The code editor that replaces the team canvas in the centre panel: file tabs, a breadcrumb
 * and status row, and an editor with gutter, git change markers, syntax colours, selection,
 * scrollbars and a context menu that hands code to an agent.
 *
 * Text is drawn from {@link MonoAtlas} on an integer framebuffer-pixel grid; only visible lines
 * are tokenized and drawn. Files are watched on a background thread so edits made by agents
 * show up live (clean buffers reload in place; dirty ones get a banner).
 */
final class CodeView {
    private static final float FONT = 12.5f, LINE = 19, HEADER = 44, BANNER = 34, TOP_PAD = 4;
    private static final int SELECTION = 0xff2c3a4c, SELECTION_BLUR = 0xff282b30, CURRENT_LINE = 0xff1c1c1c, CARET = 0xffe4e4e4;
    private static final int ADDED = 0xff4f9a66, MODIFIED = 0xff5a86b4, DELETED = 0xffb45c5c;
    private static final int BG = Ui.CANVAS, GUTTER_TEXT = 0xff4a4a4a, GUTTER_ACTIVE = 0xff9a9a9a;

    private enum Drag { NONE, TEXT, GUTTER, VBAR, HBAR }

    private final class Tab {
        final long uid = nextUid++;
        final CodeDocument doc;
        final Path path;
        final Syntax.Lang lang;
        float scrollX, scrollY, targetX, targetY;
        boolean preview = true, centerCaret;
        int[][] spans = new int[0][];
        int[] states = new int[0];
        int valid;
        List<String> base;
        CodeDiff.Markers markers = CodeDiff.Markers.NONE;
        int markersVersion = -1, widthVersion = -1, maxWidth;
        boolean diffRunning;
        double editedAt = -10, flashAt = -10, closeArmedAt = -10, toastAt = -10;
        int flashFrom, flashTo, seenVersion;
        CodeDocument.Loaded conflict;
        /** Locked from the status bar: edits are refused for the session, the file itself is untouched. */
        boolean locked;

        Tab(CodeDocument doc) {
            this.doc = doc;
            this.path = doc.path;
            this.lang = Syntax.detect(path.getFileName().toString());
            doc.indentAfterColon = lang != Syntax.Lang.MARKDOWN && lang != Syntax.Lang.PLAIN;
            seenVersion = doc.version;
        }

        String name() { return path.getFileName().toString(); }
    }

    private final GpuWorkspace app;
    private final List<Tab> tabs = new ArrayList<>();
    private Tab active;
    private long nextUid = 1;
    private MonoAtlas atlas;
    private final Syntax.Spans scratch = new Syntax.Spans();
    private final ConcurrentHashMap<Path, long[]> watched = new ConcurrentHashMap<>();
    private volatile boolean watching;

    // Geometry of the last frame, used to map mouse input (all in UI units unless named px).
    private float panelX, panelY, panelW, panelH, ex, ey, ew, eh, textLeft, gutterW, textW, lineH, adv, scale = 1;
    private float stripX, stripRight, tabScroll, tabScrollTarget;
    private float vbarX, vbarY, vbarH, vthumbY, vthumbH, hbarY, hthumbX, hthumbW;
    private boolean vbarShown, hbarShown, hbarVisible;

    private Drag drag = Drag.NONE;
    private float grab;
    private int clickCount, dragLine, dragStart, dragEnd;
    private double lastClick = -10, lastScroll = -10, touched;
    private int lastClickLine = -1, lastClickCol = -1;
    private boolean refocus;
    private String lineClipboard;

    // Find bar.
    private final TextInput find = new TextInput("", 300, false);
    private boolean findOpen, findFocused;
    private final List<int[]> matches = new ArrayList<>();
    private String matchedQuery;
    private CodeDocument matchedDoc;
    private int matchedVersion = -1, matchIndex = -1;
    private float findX, findY, findW, findH;

    CodeView(GpuWorkspace app) { this.app = app; }

    // ── Files and tabs ────────────────────────────────────────────────────

    /** Opens (or focuses) a file tab; {@code line} is 1-based, or 0 to keep the current position. */
    void open(Path file, int line) {
        if (file == null) return;
        Path path = file.toAbsolutePath().normalize();
        if (Files.isDirectory(path)) return;
        Tab tab = find(path);
        if (tab == null) {
            CodeDocument doc;
            try {
                doc = CodeDocument.open(path);
            } catch (IOException e) {
                app.overlays.toast("Can't open " + path.getFileName() + ": " + e.getMessage(), Overlays.ERROR);
                return;
            }
            tab = new Tab(doc);
            int index = active == null ? tabs.size() : tabs.indexOf(active) + 1;
            if (active != null && active.preview && !active.doc.dirty() && active.conflict == null) {
                index = tabs.indexOf(active);
                forget(active);
                tabs.remove(active);
            }
            tabs.add(Math.min(index, tabs.size()), tab);
            watch(tab);
            fetchBase(tab);
        }
        if (line > 0) {
            tab.preview = false;
            int target = Math.min(line - 1, tab.doc.lineCount() - 1);
            tab.doc.setCaret(target, CodeDocument.indentLength(tab.doc.line(target)), false);
            tab.centerCaret = true;
        }
        activate(tab);
    }

    /** Closes every tab (another project opened; the workspace checked {@link #hasUnsaved} first). */
    void closeAll() {
        for (Tab t : List.copyOf(tabs)) close(t, true);
    }

    boolean hasUnsaved() {
        for (Tab t : tabs) if (t.doc.dirty()) return true;
        return false;
    }

    /** Whether a tab of {@code file} has unsaved edits (the phone must not save over them). */
    boolean hasUnsaved(Path file) {
        Tab tab = find(file.toAbsolutePath().normalize());
        return tab != null && tab.doc.dirty();
    }

    /** The file was just written by someone else (the phone): reload a clean tab of it now instead of on the next watch round. */
    void reloadFromDisk(Path file) {
        Tab tab = find(file.toAbsolutePath().normalize());
        if (tab == null) return;
        try {
            CodeDocument.Loaded loaded = CodeDocument.read(tab.path);
            if (tab.doc.dirty()) tab.conflict = loaded;
            else applyReload(tab, loaded, false);
        } catch (IOException ignored) {
            // The watcher tries again shortly.
        }
    }

    /** Saves the active tab (Ctrl+S while the code view shows but the editor is not focused). Returns false when no file is open. */
    boolean saveActive() {
        if (active == null) return false;
        save(active);
        return true;
    }

    private Tab find(Path path) {
        for (Tab t : tabs) if (t.path.equals(path)) return t;
        return null;
    }

    private void activate(Tab tab) {
        active = tab;
        touched = now();
    }

    private void close(Tab tab, boolean force) {
        if (tab == null) return;
        if (!force && tab.doc.dirty() && now() - tab.closeArmedAt > 4) {
            tab.closeArmedAt = now();
            activate(tab);
            app.overlays.toast("Unsaved changes — press Ctrl+W again to discard", Overlays.WARN);
            return;
        }
        int index = tabs.indexOf(tab);
        tabs.remove(tab);
        forget(tab);
        if (active == tab) active = tabs.isEmpty() ? null : tabs.get(Math.max(0, Math.min(tabs.size() - 1, index)));
        if (active == null) drag = Drag.NONE;
    }

    private void forget(Tab tab) {
        if (find(tab.path) == null || find(tab.path) == tab) watched.remove(tab.path);
    }

    private void save(Tab tab) {
        if (tab.doc.readOnly) { app.overlays.toast(tab.doc.notice != null ? tab.doc.notice : "This file is read-only", Overlays.WARN); return; }
        try {
            tab.doc.save();
            tab.conflict = null;
            tab.preview = false;
            watched.put(tab.path, new long[]{tab.doc.stamp, tab.doc.size});
            fetchBase(tab);
            app.overlays.toast("Saved " + tab.name(), Overlays.OK);
        } catch (IOException e) {
            app.overlays.toast("Couldn't save " + tab.name() + ": " + e.getMessage(), Overlays.ERROR);
        }
    }

    private double now() { return app.ui == null ? 0 : app.ui.time; }

    // ── Background work: file watching and git base ───────────────────────

    private void watch(Tab tab) {
        watched.put(tab.path, new long[]{tab.doc.stamp, tab.doc.size});
        if (watching) return;
        watching = true;
        Thread.ofVirtual().name("pointbridge-code-watch").start(() -> {
            while (true) {
                try {
                    Thread.sleep(700);
                } catch (InterruptedException e) {
                    return;
                }
                for (var entry : watched.entrySet()) {
                    Path path = entry.getKey();
                    long[] known = entry.getValue();
                    try {
                        boolean exists = Files.exists(path);
                        long stamp = exists ? CodeDocument.stamp(path) : -1, size = exists ? Files.size(path) : -1;
                        if (stamp == known[0] && size == known[1]) continue;
                        CodeDocument.Loaded loaded = CodeDocument.read(path);
                        if (!watched.replace(path, known, new long[]{loaded.stamp(), loaded.size()})) continue;
                        app.post(() -> external(path, loaded));
                    } catch (IOException ignored) {
                        // Mid-write or unreadable for a moment: try again next round.
                    }
                }
            }
        });
    }

    private void external(Path path, CodeDocument.Loaded loaded) {
        Tab tab = find(path);
        if (tab == null) return;
        CodeDocument doc = tab.doc;
        if (loaded.missing()) {
            if (!doc.missing) app.overlays.toast(tab.name() + " was deleted on disk", Overlays.WARN);
            doc.missing = true;
            return;
        }
        if (loaded.stamp() == doc.stamp && loaded.size() == doc.size && !doc.missing) return;
        if (doc.dirty()) {
            tab.conflict = loaded;
            return;
        }
        applyReload(tab, loaded, true);
    }

    private void applyReload(Tab tab, CodeDocument.Loaded loaded, boolean announce) {
        int before = tab.doc.lineCount();
        int topLine = lineH > 0 ? (int) (tab.scrollY / lineH) : 0;
        int[] changed = tab.doc.reload(loaded);
        tab.conflict = null;
        watched.put(tab.path, new long[]{tab.doc.stamp, tab.doc.size});
        fetchBase(tab);
        if (changed == null) return;
        if (changed[0] < topLine && lineH > 0) {
            float shift = (tab.doc.lineCount() - before) * lineH;
            tab.scrollY += shift;
            tab.targetY += shift;
        }
        tab.flashAt = now();
        tab.flashFrom = changed[0];
        tab.flashTo = Math.max(changed[0] + 1, changed[1]);
        if (announce && tab == active && app.center == GpuWorkspace.Center.CODE && now() - tab.toastAt > 4) {
            tab.toastAt = now();
            app.overlays.toast("Reloaded " + tab.name() + " — changed on disk", Overlays.INFO);
        }
    }

    private void fetchBase(Tab tab) {
        Path path = tab.path;
        Thread.ofVirtual().start(() -> {
            List<String> base = CodeDiff.gitBase(path);
            app.post(() -> {
                tab.base = base;
                tab.markersVersion = -1;
                if (base == null) tab.markers = CodeDiff.Markers.NONE;
            });
        });
    }

    private void refreshMarkers(Tab tab) {
        if (tab.base == null || tab.diffRunning || tab.markersVersion == tab.doc.version) return;
        if (tab.markersVersion >= 0 && now() - tab.editedAt < .25) { app.ui.wake(tab.editedAt + .25); return; }
        tab.diffRunning = true;
        List<String> base = tab.base, lines = tab.doc.snapshot();
        int version = tab.doc.version;
        Thread.ofVirtual().start(() -> {
            CodeDiff.Markers markers = CodeDiff.compute(base, lines);
            app.post(() -> {
                tab.diffRunning = false;
                if (tab.base != base) return;
                tab.markers = markers;
                tab.markersVersion = version;
            });
        });
    }

    // ── Drawing ───────────────────────────────────────────────────────────

    /** Draws into the full centre panel rect. The top-left 200×44 units are covered by the view switcher. */
    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        panelX = x; panelY = y; panelW = w; panelH = h;
        if (atlas == null) atlas = new MonoAtlas(gpu);
        atlas.ensure(FONT);
        scale = gpu.pixelScale();
        lineH = Math.max(1, Math.round(LINE * scale)) / scale;
        adv = atlas.advance / scale;
        if (refocus && !app.overlays.blocking()) { refocus = false; ui.focus("code"); }

        ui.panel(x, y, w, h, BG);
        drawTabs(x, y, w);
        ui.hairline(x, y + HEADER, x + w, Ui.HAIRLINE);
        if (active == null) {
            drag = Drag.NONE;
            drawEmpty(x, y + HEADER, w, h - HEADER);
            return;
        }
        Tab tab = active;
        if (tab.doc.version != tab.seenVersion) {
            tab.seenVersion = tab.doc.version;
            tab.editedAt = now();
            if (tab.doc.dirty()) tab.preview = false;
        }
        tickSuggestion(tab);
        float top = y + HEADER + 6;
        String banner = bannerText(tab);
        if (banner != null) {
            drawBanner(tab, banner, x + 10, top, w - 20);
            top += BANNER + 6;
        }
        refreshMarkers(tab);
        drawEditor(tab, x, top, w, y + h - top - 6);
        drawCompletion(tab);
        if (atlas.wantsRebuild()) ui.animating = true;
    }

    private void drawTabs(float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        stripX = x + 196;
        stripRight = x + w - 10;
        float ty = y + 8, th = 28, gap = 4;
        ui.region("code.strip", stripX, y, stripRight - stripX, HEADER, Ui.CURSOR_ARROW, null);
        if (tabs.isEmpty()) return;

        float[] widths = new float[tabs.size()];
        float total = 0;
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            String label = gpu.ellipsize(t.name(), 150, 12, GpuContext.MEDIUM);
            widths[i] = 10 + 14 + 7 + gpu.textWidth(label, 12, GpuContext.MEDIUM) + 6 + 18 + 5;
            total += widths[i] + gap;
        }
        float room = stripRight - stripX;
        float activeX = 0, activeW = 0, cursor = 0;
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i) == active) { activeX = cursor; activeW = widths[i]; }
            cursor += widths[i] + gap;
        }
        float maxScroll = Math.max(0, total - gap - room);
        if (active != null && active.uid != lastRevealedTab) {
            lastRevealedTab = active.uid;
            if (activeX < tabScrollTarget) tabScrollTarget = activeX;
            if (activeX + activeW > tabScrollTarget + room) tabScrollTarget = activeX + activeW - room;
        }
        tabScrollTarget = Ui.clamp(tabScrollTarget, 0, maxScroll);
        tabScroll = approach(tabScroll, tabScrollTarget, 20, .01f);

        gpu.clip(stripX, y, room, HEADER);
        float plateX = ui.ease("code.tabs.plate.x", activeX, 22), plateW = ui.ease("code.tabs.plate.w", activeW, 22);
        if (active != null) {
            float px = stripX - tabScroll + plateX;
            Render2D.fillRound(gpu, px, ty, plateW, th, 8, 0xff262626);
        }
        cursor = 0;
        for (int i = 0; i < tabs.size(); i++) {
            Tab t = tabs.get(i);
            float tx = stripX - tabScroll + cursor, tw = widths[i];
            cursor += tw + gap;
            if (tx + tw < stripX || tx > stripRight) continue;
            String id = "code.tab." + t.uid, closeId = "code.close." + t.uid;
            boolean on = t == active;
            float vx = Math.max(tx, stripX), vw = Math.min(tx + tw, stripRight) - vx;
            ui.region(id, vx, ty, vw, th, Ui.CURSOR_HAND, () -> clickTab(t), null);
            float hoverT = ui.ease("hover." + id, ui.hover(id) || ui.hover(closeId));
            if (!on && hoverT > .01f) Render2D.fillRound(gpu, tx, ty, tw, th, 8, Ui.alpha(0xff1d1d1d, hoverT));
            boolean dirty = t.doc.dirty();
            int textColour = on ? Ui.TEXT : Ui.mix(t.preview ? Ui.TEXT_3 : 0xff8a8a8a, Ui.TEXT_2, hoverT);
            if (dirty) textColour = Ui.mix(Ui.AMBER, textColour, .35f);
            app.icons.draw(fileIcon(t.name()), tx + 10, ty + (th - 14) / 2, 14, on ? Ui.TEXT_2 : Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT));
            String label = gpu.ellipsize(t.name(), 150, 12, GpuContext.MEDIUM);
            gpu.textMid(label, tx + 31, ty + th / 2, 12, textColour, t.preview && !on ? GpuContext.REGULAR : GpuContext.MEDIUM);

            float cx = tx + tw - 5 - 18, cy = ty + (th - 18) / 2;
            if (cx + 18 <= stripRight) ui.region(closeId, cx, cy, 18, 18, Ui.CURSOR_HAND, () -> close(t, false));
            float closeHover = ui.ease("hover." + closeId, ui.hover(closeId));
            float xAlpha = ui.ease("code.tab.closeT." + t.uid, ui.hover(id) || ui.hover(closeId) || on);
            if (closeHover > .01f) Render2D.fillRound(gpu, cx, cy, 18, 18, 5, Ui.alpha(0xff333333, closeHover));
            if (xAlpha > .01f) app.icons.draw("ui/x", cx + 3, cy + 3, 12, Ui.alpha(Ui.mix(Ui.TEXT_3, Ui.TEXT, closeHover), xAlpha));
            ui.tooltip(id, relative(t.path) + (t.preview ? "\tpreview, double-click to keep" : dirty ? "\tunsaved" : ""));
        }
        gpu.unclip();
    }

    private long lastRevealedTab = -1;

    private void clickTab(Tab t) {
        double time = glfwGetTime();
        if (t == active && time - lastTabClick < .35) t.preview = false;
        lastTabClick = time;
        activate(t);
        refocus = true;
    }

    private double lastTabClick = -10;

    static String fileIcon(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot < 0 ? "" : lower.substring(dot + 1);
        return switch (ext) {
            case "java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs", "py", "rs", "go", "c", "cc", "cpp", "h", "hpp", "cs", "rb", "sh", "fish", "swift", "scala", "dart", "groovy", "gradle" -> "ui/file-code";
            case "md", "txt", "rst", "adoc", "markdown" -> "ui/file-text";
            case "png", "jpg", "jpeg", "gif", "svg", "webp", "ico" -> "ui/image";
            case "json", "jsonc", "xml", "yml", "yaml", "toml", "properties", "iml", "ini", "cfg" -> "ui/braces";
            default -> "ui/file";
        };
    }

    /** Path shown in breadcrumbs and references: relative to the run worktree or project when inside one. */
    private String relative(Path path) {
        Path root = rootOf(path);
        Path rel = root == null ? path : root.relativize(path);
        return rel.toString().replace('\\', '/');
    }

    private Path rootOf(Path path) {
        Path run = app.runDir == null ? null : app.runDir.toAbsolutePath().normalize();
        if (run != null && path.startsWith(run)) return run;
        Path project = app.projectPath().toAbsolutePath().normalize();
        return path.startsWith(project) ? project : null;
    }

    private boolean inWorktree(Path path) {
        Path run = app.runDir == null ? null : app.runDir.toAbsolutePath().normalize();
        return run != null && path.startsWith(run) && !run.equals(app.projectPath().toAbsolutePath().normalize());
    }

    private String bannerText(Tab tab) {
        if (tab.conflict != null) return "Changed on disk while you have unsaved edits.";
        if (tab.doc.missing && tab.doc.stamp >= 0) return "Deleted on disk. Saving will recreate it.";
        if (tab.doc.readOnly) return tab.doc.notice != null ? tab.doc.notice : "Read-only";
        return null;
    }

    private void drawBanner(Tab tab, String text, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        Render2D.fillRound(gpu, x, y, w, BANNER, 8, 0xff1d1d1d);
        float right = x + w - 5;
        if (tab.conflict != null) {
            float bw = 74;
            ui.button("code.banner.keep", "Keep mine", right - bw, y + 4, bw, BANNER - 8, false, true, () -> {
                tab.doc.stamp = tab.conflict.stamp();
                tab.doc.size = tab.conflict.size();
                tab.conflict = null;
                refocus = true;
            });
            right -= bw + 6;
            ui.button("code.banner.reload", "Reload", right - 64, y + 4, 64, BANNER - 8, false, true, () -> { applyReload(tab, tab.conflict, false); refocus = true; });
            right -= 64 + 6;
        }
        int colour = tab.conflict != null || tab.doc.missing ? Ui.mix(Ui.AMBER, Ui.TEXT, .35f) : Ui.TEXT_2;
        gpu.textMid(gpu.ellipsize(text, right - (x + 12) - 8, 12, GpuContext.REGULAR), x + 12, y + BANNER / 2, 12, colour, GpuContext.REGULAR);
    }

    private void drawEmpty(float x, float y, float w, float h) {
        GpuContext gpu = app.gpu;
        float cx = x + w / 2, cy = y + h / 2 - 24;
        String title = "Open a file from the project tree", hint = "Right-click code to hand it to an agent";
        gpu.textMid(title, cx - gpu.textWidth(title, 13.5f, GpuContext.MEDIUM) / 2, cy + 6, 13.5f, Ui.TEXT_2, GpuContext.MEDIUM);
        gpu.textMid(hint, cx - gpu.textWidth(hint, 12, GpuContext.REGULAR) / 2, cy + 28, 12, Ui.TEXT_3, GpuContext.REGULAR);
        String[][] keys = {{"Ctrl S", "Save"}, {"Ctrl W", "Close"}, {"Ctrl Tab", "Team view"}};
        float total = 0;
        for (String[] k : keys) total += gpu.textWidth(k[0], 10.5f, GpuContext.MEDIUM) + 12 + 6 + gpu.textWidth(k[1], 11, GpuContext.REGULAR) + 18;
        float kx = cx - (total - 18) / 2, ky = cy + 56;
        for (String[] k : keys) {
            float kw = gpu.textWidth(k[0], 10.5f, GpuContext.MEDIUM) + 12;
            Render2D.fillRound(gpu, kx, ky - 10, kw, 20, 5, 0xff212121);
            gpu.textMid(k[0], kx + 6, ky, 10.5f, Ui.TEXT_2, GpuContext.MEDIUM);
            kx += kw + 6;
            gpu.textMid(k[1], kx, ky, 11, Ui.TEXT_3, GpuContext.REGULAR);
            kx += gpu.textWidth(k[1], 11, GpuContext.REGULAR) + 18;
        }
    }

    private void drawEditor(Tab tab, float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        CodeDocument doc = tab.doc;
        int count = doc.lineCount();
        int digits = Math.max(3, Integer.toString(count).length());
        ex = x; ey = y; ew = w; eh = Math.max(lineH, h);
        gutterW = snapUnits(16 + digits * adv + 22);
        textLeft = x + gutterW;
        textW = w - gutterW - 12;
        boolean focused = "code".equals(ui.focus);

        // Scroll limits, caret reveal and easing.
        if (tab.widthVersion != doc.version) {
            int widest = 0;
            for (int i = 0; i < count; i++) {
                String line = doc.line(i);
                widest = Math.max(widest, line.indexOf('\t') < 0 ? line.length() : CodeDocument.visualWidth(line));
            }
            tab.maxWidth = widest;
            tab.widthVersion = doc.version;
        }
        float maxY = Math.max(0, count * lineH - eh * .6f);
        float maxX = Math.max(0, (tab.maxWidth + 2) * adv - textW + 24);
        float caretY = doc.line * lineH, caretX = CodeDocument.visualColumn(doc.line(doc.line), doc.col) * adv;
        if (tab.centerCaret) {
            tab.centerCaret = false;
            tab.targetY = tab.scrollY = Ui.clamp(caretY - eh / 2 + lineH / 2, 0, maxY);
            tab.targetX = tab.scrollX = 0;
            revealPending = false;
        }
        if (revealPending && tab == active) {
            revealPending = false;
            float margin = Math.min(lineH * 2, eh / 4);
            if (caretY < tab.targetY + margin) tab.targetY = caretY - margin;
            if (caretY + lineH > tab.targetY + eh - margin) tab.targetY = caretY + lineH - eh + margin;
            if (caretX < tab.targetX + adv * 4) tab.targetX = caretX - adv * 4;
            if (caretX > tab.targetX + textW - adv * 6) tab.targetX = caretX - textW + adv * 6;
            tab.targetY = Ui.clamp(tab.targetY, 0, Math.max(maxY, caretY));
            tab.targetX = Math.max(0, tab.targetX);
            if (Math.abs(tab.targetY - tab.scrollY) > eh * 2) tab.scrollY = tab.targetY;
        }
        if (drag == Drag.TEXT && ui.pressed != null && ui.pressed.equals("code")) autoScroll(tab);
        tab.targetY = Ui.clamp(tab.targetY, 0, Math.max(maxY, Math.min(tab.targetY, caretY)));
        tab.targetX = Ui.clamp(tab.targetX, 0, Math.max(maxX, Math.min(tab.targetX, caretX)));
        // Scroll positions come to rest on whole framebuffer pixels (glyphs sharp); on the way there they move by fractions.
        float restY = snapUnits(tab.targetY), restX = snapUnits(tab.targetX);
        if (tab.scrollY == tab.targetY) tab.scrollY = restY;
        if (tab.scrollX == tab.targetX) tab.scrollX = restX;
        tab.targetY = restY;
        tab.targetX = restX;
        tab.scrollY = approach(tab.scrollY, tab.targetY, 22, .01f / scale);
        tab.scrollX = approach(tab.scrollX, tab.targetX, 22, .01f / scale);

        // Pixel grid: lines and columns are whole pixels apart from an origin that scrolls by fractions of a pixel.
        int lineHpx = Math.round(lineH * scale), advPx = atlas.advance;
        float originX = Math.round(gpu.deviceX(textLeft, 0)) - tab.scrollX * scale;
        float originY = Math.round(gpu.deviceY(0, y + TOP_PAD)) - tab.scrollY * scale;
        int baseline = (lineHpx - atlas.ascent - atlas.descent) / 2 + atlas.ascent;
        originPxX = originX;
        originPxY = originY;
        int first = Math.max(0, (int) Math.floor((tab.scrollY * scale - TOP_PAD * scale) / lineHpx));
        int last = Math.min(count - 1, first + (int) Math.ceil(eh * scale / lineHpx) + 1);

        // Hit regions: text, gutter and scrollbars all route to "code" so presses and drags reach this view.
        ui.region("code", textLeft, y, w - gutterW, eh, Ui.CURSOR_TEXT, null);
        ui.region("code", x, y, gutterW, eh, Ui.CURSOR_ARROW, null);

        tokenize(tab, last);

        int sl = doc.startLine(), sc = doc.startCol(), el = doc.endLine(), ec = doc.endCol();
        boolean selection = doc.hasSelection();
        gpu.clip(x, y, w, eh);
        float rowTop = y + TOP_PAD - tab.scrollY;

        // Current line, reload flash and selection backgrounds.
        if (!selection && doc.line >= first && doc.line <= last) {
            float ly = px(originY + doc.line * lineHpx);
            gpu.fill(x, ly, x + w, ly + lineH, focused ? CURRENT_LINE : 0xff1a1a1a);
        }
        float flash = tab.flashAt < 0 ? 0 : 1 - ui.progress(tab.flashAt, 1.1);
        if (flash > 0) {
            float fy0 = rowTop + Math.max(first, tab.flashFrom) * lineH, fy1 = rowTop + Math.min(last + 1, tab.flashTo) * lineH;
            if (fy1 > fy0) gpu.fill(textLeft - 4, fy0, x + w, fy1, Ui.alpha(0xff2c2c2c, Ui.easeOut(flash)));
        }
        drawIndentGuides(tab, first, last, originX, originY, lineHpx, advPx);
        drawMatches(tab, first, last, originX, originY, lineHpx, advPx);
        if (!findOpen) drawOccurrences(tab, first, last, originX, originY, lineHpx, advPx);
        if (selection) {
            int colour = focused ? SELECTION : SELECTION_BLUR;
            for (int i = Math.max(first, sl); i <= Math.min(last, el); i++) {
                String text = doc.line(i);
                int from = i == sl ? CodeDocument.visualColumn(text, sc) : 0;
                float to = i == el ? CodeDocument.visualColumn(text, ec) : CodeDocument.visualWidth(text) + .6f;
                float x0 = Math.max(textLeft - 2, px(originX + from * advPx)), x1 = px(originX) + to * adv;
                float ly = px(originY + i * lineHpx);
                if (x1 > x0) gpu.fill(x0, ly, x1, ly + lineH, colour);
            }
        }
        drawBracketMatch(tab, first, last, originX, originY, lineHpx, advPx);
        drawTemplateStops(tab, first, last, originX, originY, lineHpx, advPx, focused);

        // Text.
        gpu.clip(textLeft - 2, y, w - gutterW + 2, eh);
        int firstVisual = Math.max(0, (int) Math.floor(tab.scrollX / adv) - 1), lastVisual = firstVisual + (int) Math.ceil(textW / adv) + 12;
        InlineCompletion.Suggestion ghost = suggestionFor(tab);
        ghostLine = -1;
        if (ghost != null) {
            String lineText = doc.line(ghost.at().line());
            String firstGhost = ghost.text().split("\n", -1)[0];
            String combined = lineText.substring(0, ghost.at().col()) + firstGhost;
            ghostLine = ghost.at().line();
            ghostCol = ghost.at().col();
            ghostShift = ghost.text().indexOf('\n') >= 0 ? 0 : CodeDocument.visualWidth(combined) - CodeDocument.visualColumn(lineText, ghost.at().col());
        }
        for (int i = first; i <= last; i++) drawLine(tab, i, originX, originY + i * lineHpx + baseline, firstVisual, lastVisual);
        if (ghost != null) drawSuggestion(tab, ghost, first, last, originX, originY, lineHpx, baseline, x, w);

        // Caret.
        if (focused && !(findOpen && findFocused) && doc.line >= first && doc.line <= last) {
            double since = now() - Math.max(touched, 0);
            boolean on = ui.instant || since < .6 || since > 30 || ((long) ((since - .6) / .53)) % 2 == 1;
            if (!ui.instant && since <= 30) ui.wake(Math.max(touched, 0) + .6 + (Math.floor(Math.max(0, since - .6) / .53) + 1) * .53);
            if (!ui.instant && since <= 30) ui.wake(Math.max(touched, 0) + 30.01);
            if (on) {
                float cx = originX + CodeDocument.visualColumn(doc.line(doc.line), doc.col) * advPx;
                float cy = originY + doc.line * lineHpx;
                int cw = Math.max(2, Math.round(1.6f * scale));
                int inset = Math.round(2 * scale);
                gpu.fill(px(cx), px(cy + inset), px(cx + cw), px(cy + lineHpx - inset), CARET);
            }
        }
        gpu.unclip();
        gpu.unclip();

        drawGutter(tab, x, y, first, last, originY, lineHpx, baseline, digits);
        drawScrollbars(tab, x, y, w, count, maxX, maxY);
        if (findOpen) drawFind(tab, x, y, w);
    }

    private float originPxX, originPxY;
    private boolean revealPending;

    /** Framebuffer pixel coordinate to UI units (for fills that must land on pixel edges). */
    private float px(float devicePx) { return devicePx / scale; }

    private float snapUnits(float units) { return Math.round(units * scale) / scale; }

    private float approach(float value, float target, float speed, float epsilon) {
        if (app.ui.instant) return target;
        float next = value + (target - value) * (1 - (float) Math.exp(-speed * app.ui.dt));
        if (Math.abs(target - next) < epsilon) return target;
        app.ui.animating = true;
        return next;
    }

    private void tokenize(Tab tab, int last) {
        CodeDocument doc = tab.doc;
        int changed = doc.takeChangedFrom();
        if (changed < tab.valid) tab.valid = changed;
        int count = doc.lineCount();
        if (tab.spans.length < count) {
            int size = Math.max(count, tab.spans.length * 3 / 2 + 16);
            tab.spans = Arrays.copyOf(tab.spans, size);
            tab.states = Arrays.copyOf(tab.states, size);
        }
        tab.valid = Math.min(tab.valid, count);
        int budget = 40000;
        while (tab.valid <= last && budget-- > 0) {
            int i = tab.valid;
            int state = i == 0 ? 0 : tab.states[i - 1];
            scratch.clear();
            tab.states[i] = Syntax.tokenize(tab.lang, doc.line(i), state, scratch);
            tab.spans[i] = scratch.toArray();
            tab.valid++;
        }
        if (tab.valid <= last) app.ui.animating = true;
    }

    private void drawLine(Tab tab, int index, float originX, float baseline, int firstVisual, int lastVisual) {
        String text = tab.doc.line(index);
        int[] spans = index < tab.valid ? tab.spans[index] : null;
        int spanCount = spans == null ? 0 : spans.length / 3, span = 0;
        int visual = 0, advPx = atlas.advance;
        // An inline suggestion on this line pushes the rest of it right.
        int shiftFrom = index == ghostLine ? ghostCol : Integer.MAX_VALUE;
        for (int c = 0; c < text.length() && visual <= lastVisual; c++) {
            char ch = text.charAt(c);
            if (ch == '\t') { visual = (visual / CodeDocument.TAB + 1) * CodeDocument.TAB; continue; }
            boolean pair = Character.isHighSurrogate(ch) && c + 1 < text.length() && Character.isLowSurrogate(text.charAt(c + 1));
            int shown = c >= shiftFrom ? visual + ghostShift : visual;
            if (shown >= firstVisual && ch != ' ') {
                while (span < spanCount && spans[span * 3 + 1] <= c) span++;
                int kind = span < spanCount && spans[span * 3] <= c ? spans[span * 3 + 2] : Syntax.TEXT;
                int colour = Syntax.colour(kind);
                float x = originX + shown * advPx;
                if (pair || !atlas.glyph(ch, x, baseline, colour)) {
                    String glyph = pair ? text.substring(c, c + 2) : String.valueOf(ch);
                    app.gpu.textBaseline(glyph, px(x), px(baseline), FONT, colour, GpuContext.MONO);
                }
            }
            if (pair) { c++; visual += 2; } else visual++;
        }
    }

    private void drawIndentGuides(Tab tab, int first, int last, float originX, float originY, int lineHpx, int advPx) {
        CodeDocument doc = tab.doc;
        int unit = doc.indentUnit.equals("\t") ? CodeDocument.TAB : doc.indentUnit.length();
        int lineW = Math.max(1, Math.round(scale * .75f));
        for (int i = first; i <= last; i++) {
            String text = doc.line(i);
            int indent;
            if (text.isBlank()) {
                int above = neighbourIndent(doc, i, -1), below = neighbourIndent(doc, i, 1);
                indent = Math.min(above, below);
            } else {
                indent = CodeDocument.visualColumn(text, CodeDocument.indentLength(text));
            }
            for (int level = 0; level < indent; level += unit) {
                float gx = originX + level * advPx;
                if (px(gx) < textLeft) continue;
                float gy = originY + i * lineHpx;
                app.gpu.fill(px(gx), px(gy), px(gx + lineW), px(gy + lineHpx), 0xff232323);
            }
        }
    }

    private static int neighbourIndent(CodeDocument doc, int from, int step) {
        for (int i = from + step, n = 0; i >= 0 && i < doc.lineCount() && n < 200; i += step, n++) {
            String text = doc.line(i);
            if (!text.isBlank()) return CodeDocument.visualColumn(text, CodeDocument.indentLength(text));
        }
        return 0;
    }

    /** Boxes other occurrences of a selected identifier in the visible lines. */
    private void drawOccurrences(Tab tab, int first, int last, float originX, float originY, int lineHpx, int advPx) {
        CodeDocument doc = tab.doc;
        if (!doc.hasSelection() || doc.startLine() != doc.endLine() || doc.endCol() - doc.startCol() < 2 || doc.endCol() - doc.startCol() > 100) return;
        String word = doc.selectedText();
        for (int i = 0; i < word.length(); i++) if (CodeDocument.charClass(word.charAt(i)) != 0) return;
        for (int i = first; i <= last; i++) {
            String text = doc.line(i);
            for (int at = text.indexOf(word); at >= 0; at = text.indexOf(word, at + word.length())) {
                boolean start = at == 0 || CodeDocument.charClass(text.charAt(at - 1)) != 0;
                boolean end = at + word.length() >= text.length() || CodeDocument.charClass(text.charAt(at + word.length())) != 0;
                if (!start || !end || (i == doc.startLine() && at == doc.startCol())) continue;
                float bx = originX + CodeDocument.visualColumn(text, at) * advPx, by = originY + i * lineHpx;
                int bw = (CodeDocument.visualColumn(text, at + word.length()) - CodeDocument.visualColumn(text, at)) * advPx;
                app.gpu.fill(px(bx), px(by), px(bx + bw), px(by + lineHpx), 0xff262b31);
            }
        }
    }

    private void drawBracketMatch(Tab tab, int first, int last, float originX, float originY, int lineHpx, int advPx) {
        CodeDocument doc = tab.doc;
        if (doc.hasSelection() || !"code".equals(app.ui.focus)) return;
        int[] match = matchBracket(tab);
        if (match == null) return;
        int stroke = Math.max(1, Math.round(scale * .75f));
        for (int k = 0; k < 2; k++) {
            int line = match[k * 2], col = match[k * 2 + 1];
            if (line < first || line > last) continue;
            float bx = originX + CodeDocument.visualColumn(doc.line(line), col) * advPx, by = originY + line * lineHpx + Math.round(scale);
            int bw = advPx, bh = lineHpx - Math.round(scale) * 2;
            app.gpu.fill(px(bx), px(by), px(bx + bw), px(by + bh), 0xff252525);
            app.gpu.fill(px(bx), px(by), px(bx + bw), px(by + stroke), 0xff3c3c3c);
            app.gpu.fill(px(bx), px(by + bh - stroke), px(bx + bw), px(by + bh), 0xff3c3c3c);
            app.gpu.fill(px(bx), px(by), px(bx + stroke), px(by + bh), 0xff3c3c3c);
            app.gpu.fill(px(bx + bw - stroke), px(by), px(bx + bw), px(by + bh), 0xff3c3c3c);
        }
    }

    /** Positions {line, col, line, col} of the bracket next to the caret and its partner, or null. */
    private int[] matchBracket(Tab tab) {
        CodeDocument doc = tab.doc;
        String text = doc.line(doc.line);
        for (int offset : new int[]{0, -1}) {
            int c = doc.col + offset;
            if (c < 0 || c >= text.length()) continue;
            char ch = text.charAt(c);
            int open = "([{".indexOf(ch), close = ")]}".indexOf(ch);
            if (open < 0 && close < 0) continue;
            if (kindAt(tab, doc.line, c) == Syntax.STRING || kindAt(tab, doc.line, c) == Syntax.COMMENT) continue;
            char want = open >= 0 ? ")]}".charAt(open) : "([{".charAt(close);
            int step = open >= 0 ? 1 : -1, depth = 0, budget = 200_000;
            int l = doc.line, i = c;
            while (budget-- > 0) {
                String line = doc.line(l);
                if (i >= 0 && i < line.length()) {
                    char at = line.charAt(i);
                    if (at == ch && !(l == doc.line && i == c)) depth++;
                    else if (at == want) {
                        if (depth == 0) return new int[]{doc.line, c, l, i};
                        depth--;
                    }
                }
                i += step;
                if (i < 0 || i >= line.length()) {
                    l += step;
                    if (l < 0 || l >= doc.lineCount()) return null;
                    i = step > 0 ? 0 : doc.line(l).length() - 1;
                    if (doc.line(l).isEmpty()) i = step > 0 ? 0 : -1;
                }
            }
            return null;
        }
        return null;
    }

    private int kindAt(Tab tab, int line, int col) {
        if (line >= tab.valid || tab.spans[line] == null) return Syntax.TEXT;
        int[] spans = tab.spans[line];
        for (int s = 0; s + 2 < spans.length; s += 3) if (spans[s] <= col && col < spans[s + 1]) return spans[s + 2];
        return Syntax.TEXT;
    }

    private void drawGutter(Tab tab, float x, float y, int first, int last, float originY, int lineHpx, int baseline, int digits) {
        GpuContext gpu = app.gpu;
        CodeDocument doc = tab.doc;
        gpu.clip(x, y, gutterW, eh);
        int right = Math.round(gpu.deviceX(x + 16 + digits * adv, 0));
        int advPx = atlas.advance;
        int selFirst = doc.startLine(), selLast = doc.hasSelection() ? doc.lastSelectedLine() : doc.line;
        for (int i = first; i <= last; i++) {
            String number = Integer.toString(i + 1);
            boolean current = i >= selFirst && i <= selLast;
            int colour = current ? GUTTER_ACTIVE : GUTTER_TEXT;
            float bx = right - number.length() * advPx, by = originY + i * lineHpx + baseline;
            for (int d = 0; d < number.length(); d++) atlas.glyph(number.charAt(d), bx + d * advPx, by, colour);
        }
        CodeDiff.Markers markers = tab.markers;
        if (markers.lines().length > 0 || markers.deletedAbove().length > 1) {
            int barX = right + Math.round(8 * scale), barW = Math.max(2, Math.round(3 * scale));
            for (int i = first; i <= last; i++) {
                byte mark = markers.at(i);
                float ly = originY + i * lineHpx;
                if (mark != CodeDiff.NONE) gpu.fill(px(barX), px(ly), px(barX + barW), px(ly + lineHpx), mark == CodeDiff.ADDED ? ADDED : MODIFIED);
            }
            for (int i = first; i <= last + 1; i++) {
                if (!markers.deletedAbove(i)) continue;
                float wx = px(barX), wy = px(originY + i * lineHpx), size = 4.5f;
                var mesh = gpu.begin(GpuContext.TRIANGLE_FAN);
                mesh.vertex(gpu.matrix, wx, wy - size, 0).color(DELETED);
                mesh.vertex(gpu.matrix, wx + size * 1.1f, wy, 0).color(DELETED);
                mesh.vertex(gpu.matrix, wx, wy + size, 0).color(DELETED);
                gpu.submit(mesh);
            }
        }
        gpu.unclip();
    }

    private void drawScrollbars(Tab tab, float x, float y, float w, int count, float maxX, float maxY) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float contentH = count * lineH + eh * .6f;
        vbarShown = maxY > 0;
        boolean hovering = ui.hover("code");
        boolean recent = now() - lastScroll < 1.2;
        if (recent) ui.wake(lastScroll + 1.21);
        if (vbarShown) {
            vbarX = x + w - 12;
            vbarY = y + 2;
            vbarH = eh - 4;
            vthumbH = Math.max(28, vbarH * Math.min(1, eh / contentH));
            vthumbY = vbarY + (vbarH - vthumbH) * Ui.clamp(tab.scrollY / maxY, 0, 1);
            ui.region("code", vbarX, vbarY, 12, vbarH, Ui.CURSOR_ARROW, null);
            boolean overBar = hovering && ui.mx >= vbarX;
            float show = ui.ease("code.vbar", hovering || recent || drag == Drag.VBAR);
            float strong = ui.ease("code.vbar.strong", overBar || drag == Drag.VBAR);
            if (show > .01f) {
                float bw = 6 + 2 * strong;
                drawScrollMarks(tab, x + w - 10, vbarY, vbarH, count, show);
                Render2D.fillRound(gpu, x + w - 4 - bw, vthumbY, bw, vthumbH, bw / 2, Ui.alpha(0xffffffff, (.10f + .10f * strong) * show));
            }
        }
        hbarShown = maxX > 0;
        if (hbarShown) {
            float trackX = textLeft, trackW = w - gutterW - 14;
            hbarY = y + eh - 10;
            float total = trackW + maxX;
            hthumbW = Math.max(28, trackW * trackW / total);
            hthumbX = trackX + (trackW - hthumbW) * Ui.clamp(tab.scrollX / maxX, 0, 1);
            if (hbarVisible) ui.region("code", hthumbX, hbarY, hthumbW, 10, Ui.CURSOR_ARROW, null);
            float show = ui.ease("code.hbar", (hovering && ui.my > y + eh - 40) || drag == Drag.HBAR || recent && tab.scrollX > 0);
            hbarVisible = show > .5f;
            if (show > .01f) Render2D.fillRound(gpu, hthumbX, hbarY + 2, hthumbW, 6, 3, Ui.alpha(0xffffffff, .13f * show));
        }
        hbarTrackX = textLeft;
        hbarTrackW = w - gutterW - 14;
        lastMaxX = maxX;
        lastMaxY = maxY;
    }

    private float hbarTrackX, hbarTrackW, lastMaxX, lastMaxY;

    /** Overview marks in the scrollbar track: git changes and the caret line. */
    private void drawScrollMarks(Tab tab, float x, float y, float h, int count, float alpha) {
        GpuContext gpu = app.gpu;
        CodeDiff.Markers markers = tab.markers;
        byte[] lines = markers.lines();
        if (count <= 0) return;
        float rowH = Math.max(2 / scale, h / count);
        if (lines.length > 0) {
            int buckets = Math.max(1, (int) (h * scale / 2));
            byte[] bucket = new byte[buckets];
            for (int i = 0; i < Math.min(lines.length, count); i++) {
                if (lines[i] == CodeDiff.NONE) continue;
                int b = Math.min(buckets - 1, (int) ((long) i * buckets / count));
                bucket[b] = (byte) Math.max(bucket[b], lines[i]);
            }
            for (int b = 0; b < buckets; b++) {
                if (bucket[b] == CodeDiff.NONE) continue;
                float by = y + (float) b / buckets * h;
                gpu.fill(x, by, x + 2, by + Math.max(rowH, h / buckets), Ui.alpha(bucket[b] == CodeDiff.ADDED ? ADDED : MODIFIED, alpha));
            }
        }
        if (findOpen && !matches.isEmpty()) {
            float last = -10;
            for (int[] m : matches) {
                float my = y + (float) m[0] / count * h;
                if (my - last < 2 / scale) continue;
                last = my;
                gpu.fill(x + 3, my, x + 7, my + Math.max(2 / scale, Math.min(rowH, 3)), Ui.alpha(0xffbdbdbd, alpha * .55f));
            }
        }
        float cy = y + (float) tab.doc.line / count * h;
        gpu.fill(x - 2, cy, x + 8, cy + Math.max(2 / scale, Math.min(rowH, 3)), Ui.alpha(0xff8a8a8a, alpha * .6f));
    }

    private void autoScroll(Tab tab) {
        Ui ui = app.ui;
        float speed = 0;
        if (ui.my < ey) speed = -(ey - ui.my) * 12;
        else if (ui.my > ey + eh) speed = (ui.my - ey - eh) * 12;
        if (speed != 0) {
            tab.targetY += speed * (float) ui.dt;
            tab.scrollY = tab.targetY = Ui.clamp(tab.targetY, 0, Math.max(0, tab.doc.lineCount() * lineH - eh * .6f));
            ui.animating = true;
            dragTo(tab);
        }
    }

    // ── Mouse ─────────────────────────────────────────────────────────────

    private int lineAt(float my) {
        int lineHpx = Math.max(1, Math.round(lineH * scale));
        return (int) Math.floor((my * scale - originPxY) / lineHpx);
    }

    private int[] positionAt(Tab tab, float mx, float my) {
        CodeDocument doc = tab.doc;
        int line = lineAt(my);
        if (line < 0) return new int[]{0, 0};
        if (line >= doc.lineCount()) return new int[]{doc.lineCount() - 1, doc.line(doc.lineCount() - 1).length()};
        float visual = (mx * scale - originPxX) / Math.max(1, atlas.advance);
        return new int[]{line, CodeDocument.columnAt(doc.line(line), visual)};
    }

    void press(int button, int mods) {
        Ui ui = app.ui;
        closeCompletion();
        if (ai != null) ai.dismiss();
        if (button == GLFW_MOUSE_BUTTON_MIDDLE) {
            Ui.Hit hit = ui.hitAt(ui.mx, ui.my);
            if (hit != null && (hit.id().startsWith("code.tab.") || hit.id().startsWith("code.close."))) {
                long uid = Long.parseLong(hit.id().substring(hit.id().lastIndexOf('.') + 1));
                for (Tab t : List.copyOf(tabs)) if (t.uid == uid) close(t, false);
            }
            return;
        }
        Tab tab = active;
        if (tab == null) return;
        CodeDocument doc = tab.doc;
        boolean shift = (mods & GLFW_MOD_SHIFT) != 0;
        touched = now();
        if (button == GLFW_MOUSE_BUTTON_RIGHT) {
            ui.focus("code");
            int[] at = positionAt(tab, ui.mx, ui.my);
            if (ui.mx >= textLeft && !inside(doc, at[0], at[1])) doc.setCaret(at[0], at[1], false);
            contextMenu(tab);
            return;
        }
        if (findOpen && ui.mx >= findX && ui.mx < findX + findW && ui.my >= findY && ui.my < findY + findH) {
            findFocused = true;
            find.selectAll();
            return;
        }
        findFocused = false;
        if (vbarShown && ui.mx >= vbarX && ui.my >= vbarY && ui.my <= vbarY + vbarH) {
            drag = Drag.VBAR;
            grab = ui.my >= vthumbY && ui.my <= vthumbY + vthumbH ? ui.my - vthumbY : vthumbH / 2;
            dragScrollbar(tab);
            return;
        }
        if (hbarShown && hbarVisible && ui.my >= hbarY && ui.mx >= hthumbX && ui.mx <= hthumbX + hthumbW) {
            drag = Drag.HBAR;
            grab = ui.mx - hthumbX;
            dragScrollbar(tab);
            return;
        }
        int[] at = positionAt(tab, ui.mx, ui.my);
        double time = glfwGetTime();
        clickCount = time - lastClick < .4 && at[0] == lastClickLine && Math.abs(at[1] - lastClickCol) <= 1 ? clickCount % 3 + 1 : 1;
        lastClick = time;
        lastClickLine = at[0];
        lastClickCol = at[1];
        doc.breakUndo();
        if (ui.mx < textLeft) {
            drag = Drag.GUTTER;
            int line = Math.max(0, Math.min(doc.lineCount() - 1, lineAt(ui.my)));
            dragLine = shift ? doc.anchorLine : line;
            selectLines(doc, dragLine, line);
            return;
        }
        drag = Drag.TEXT;
        if (shift && clickCount == 1) {
            doc.setCaret(at[0], at[1], true);
            dragLine = doc.anchorLine;
            dragStart = dragEnd = doc.anchorCol;
            clickCount = 1;
            return;
        }
        if (clickCount == 2) {
            int[] range = doc.wordRange(at[0], at[1]);
            doc.select(at[0], range[0], at[0], range[1]);
            dragLine = at[0];
            dragStart = range[0];
            dragEnd = range[1];
        } else if (clickCount == 3) {
            dragLine = at[0];
            selectLines(doc, at[0], at[0]);
        } else {
            doc.setCaret(at[0], at[1], false);
            dragLine = at[0];
            dragStart = dragEnd = at[1];
        }
    }

    private static boolean inside(CodeDocument doc, int line, int col) {
        if (!doc.hasSelection()) return false;
        long p = position(line, col);
        return p >= position(doc.startLine(), doc.startCol()) && p <= position(doc.endLine(), doc.endCol());
    }

    private static void selectLines(CodeDocument doc, int from, int to) {
        int a = Math.min(from, to), b = Math.max(from, to);
        if (b + 1 < doc.lineCount()) {
            if (to >= from) doc.select(a, 0, b + 1, 0); else doc.select(b + 1, 0, a, 0);
        } else {
            if (to >= from) doc.select(a, 0, b, doc.line(b).length()); else doc.select(b, doc.line(b).length(), a, 0);
        }
    }

    void drag() {
        Tab tab = active;
        if (tab == null) return;
        touched = now();
        switch (drag) {
            case TEXT, GUTTER -> dragTo(tab);
            case VBAR, HBAR -> dragScrollbar(tab);
            default -> { }
        }
    }

    private void dragTo(Tab tab) {
        Ui ui = app.ui;
        CodeDocument doc = tab.doc;
        if (drag == Drag.GUTTER) {
            selectLines(doc, dragLine, Math.max(0, Math.min(doc.lineCount() - 1, lineAt(ui.my))));
            return;
        }
        int[] at = positionAt(tab, ui.mx, ui.my);
        if (clickCount == 3) {
            selectLines(doc, dragLine, at[0]);
        } else if (clickCount == 2) {
            int[] range = doc.wordRange(at[0], at[1]);
            boolean forward = at[0] > dragLine || (at[0] == dragLine && at[1] >= dragStart);
            if (forward) doc.select(dragLine, dragStart, at[0], range[1]);
            else doc.select(dragLine, dragEnd, at[0], range[0]);
        } else {
            doc.setCaret(at[0], at[1], true);
        }
        revealPending = false;
    }

    private void dragScrollbar(Tab tab) {
        Ui ui = app.ui;
        lastScroll = now();
        if (drag == Drag.VBAR && vbarH > vthumbH) {
            float t = Ui.clamp((ui.my - grab - vbarY) / (vbarH - vthumbH), 0, 1);
            tab.scrollY = tab.targetY = t * lastMaxY;
        } else if (drag == Drag.HBAR && hbarTrackW > hthumbW) {
            float t = Ui.clamp((ui.mx - grab - hbarTrackX) / (hbarTrackW - hthumbW), 0, 1);
            tab.scrollX = tab.targetX = t * lastMaxX;
        }
    }

    void release() { drag = Drag.NONE; }

    void scroll(double dy) {
        Ui ui = app.ui;
        if (ui.my < panelY + HEADER && ui.mx >= stripX) {
            tabScrollTarget -= (float) dy * 40;
            return;
        }
        Tab tab = active;
        if (tab == null) return;
        boolean shift = glfwGetKey(ui.window, GLFW_KEY_LEFT_SHIFT) == GLFW_PRESS || glfwGetKey(ui.window, GLFW_KEY_RIGHT_SHIFT) == GLFW_PRESS;
        if (shift) tab.targetX -= (float) dy * adv * 8;
        else tab.targetY -= (float) dy * lineH * 3;
        tab.targetX = Math.max(0, Math.min(tab.targetX, lastMaxX));
        tab.targetY = Math.max(0, Math.min(tab.targetY, lastMaxY));
        lastScroll = now();
    }

    // ── Context menu and agent hand-off ───────────────────────────────────

    private void contextMenu(Tab tab) {
        Ui ui = app.ui;
        CodeDocument doc = tab.doc;
        float mx = ui.mx, my = ui.my;
        String reference = reference(tab);
        String message = CodeDocument.askMessage(reference, Syntax.fence(tab.lang), doc.referenceCode(200));
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("message-square", "Ask an agent about this…", () -> askMenu(mx, my, message)));
        items.add(Overlays.Item.of("file-code", "Copy reference", () -> {
            glfwSetClipboardString(ui.window, reference);
            app.overlays.toast("Copied " + reference, Overlays.OK);
        }));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.of("", "Copy\tCtrl C", () -> copy(tab, false)));
        if (editable(tab)) {
            items.add(Overlays.Item.of("", "Cut\tCtrl X", () -> copy(tab, true)));
            items.add(Overlays.Item.of("", "Paste\tCtrl V", () -> paste(tab)));
        }
        app.overlays.menu(mx, my, items);
    }

    private void askMenu(float mx, float my, String message) {
        List<Overlays.Item> items = askItems(message);
        if (items.isEmpty()) { app.overlays.toast("Add an agent to the team first.", Overlays.INFO); return; }
        app.overlays.menu(mx, my, items);
    }

    /** "Ask …" rows for every bubble's group chat and every agent, each putting {@code message} in that chat's composer. */
    private List<Overlays.Item> askItems(String message) {
        List<Overlays.Item> items = new ArrayList<>();
        int room = Math.max(4, (int) ((app.ui.h - 40) / 30) - 1);
        for (var bubble : app.layout.bubbles) {
            if (items.size() >= room) break;
            String key = Conversations.bubbleKey(bubble.id);
            items.add(Overlays.Item.of("users", "Ask " + bubble.name + " group chat", () -> app.prefillChat(key, message)));
        }
        if (!items.isEmpty() && !app.agents.isEmpty()) items.add(Overlays.Item.divider());
        for (var agent : app.agents) {
            if (items.size() >= room) break;
            String key = Conversations.agentKey(agent.id());
            items.add(Overlays.Item.of("bot", "Ask " + agent.name() + "\t" + Icons.providerLabel(agent.provider()), () -> app.prefillChat(key, message)));
        }
        return items;
    }

    private String reference(Tab tab) {
        CodeDocument doc = tab.doc;
        int first = doc.hasSelection() ? doc.startLine() : doc.line, last = doc.hasSelection() ? doc.lastSelectedLine() : doc.line;
        return relative(tab.path) + ":" + (first + 1) + (last > first ? "-" + (last + 1) : "");
    }

    private void copy(Tab tab, boolean cut) {
        CodeDocument doc = tab.doc;
        String window = null;
        if (doc.hasSelection()) {
            window = doc.selectedText();
            lineClipboard = null;
            if (cut && editable(tab)) doc.deleteSelection("cut");
        } else {
            window = doc.line(doc.line) + "\n";
            lineClipboard = window;
            if (cut && editable(tab)) doc.deleteLines();
        }
        glfwSetClipboardString(app.ui.window, window);
    }

    private void paste(Tab tab) {
        String clip = glfwGetClipboardString(app.ui.window);
        if (clip == null || clip.isEmpty()) return;
        if (!editable(tab)) { readOnlyToast(tab); return; }
        if (!tab.doc.hasSelection() && clip.equals(lineClipboard)) tab.doc.insertLinesAbove(clip);
        else tab.doc.insert(clip);
    }

    private void readOnlyToast(Tab tab) {
        if (now() - tab.toastAt < 2) return;
        tab.toastAt = now();
        app.overlays.toast(readOnlyReason(tab), Overlays.WARN);
    }

    /** Edits go through: the file can be written and isn't locked. */
    private static boolean editable(Tab tab) { return !tab.doc.readOnly && !tab.locked; }

    private static String readOnlyReason(Tab tab) {
        if (tab.doc.readOnly) return tab.doc.notice != null ? tab.doc.notice : "This file is read-only";
        return tab.name() + " is locked. Unlock it in the status bar to edit";
    }

    private void goToLine(Tab tab) {
        app.overlays.prompt("Go to line", "Line number, or line:column. The file has " + tab.doc.lineCount() + " lines.", Integer.toString(tab.doc.line + 1), "Go", value -> {
            Matcher m = Pattern.compile("\\s*(\\d+)\\s*(?::\\s*(\\d+))?\\s*").matcher(value);
            if (!m.matches()) { app.overlays.toast("Type a line number", Overlays.INFO); return; }
            int line = (int) Math.min(Integer.MAX_VALUE, Long.parseLong(m.group(1)));
            int col = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            int target = Math.max(0, Math.min(tab.doc.lineCount() - 1, line - 1));
            String text = tab.doc.line(target);
            tab.doc.setCaret(target, col > 0 ? CodeDocument.columnAt(text, col - 1) : CodeDocument.indentLength(text), false);
            tab.centerCaret = true;
            refocus = true;
        });
    }

    // ── Keyboard ──────────────────────────────────────────────────────────

    boolean key(int key, int mods) {
        if (app.center != GpuWorkspace.Center.CODE) return false;
        Tab tab = active;
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0, shift = (mods & GLFW_MOD_SHIFT) != 0, alt = (mods & GLFW_MOD_ALT) != 0;
        if (tab == null) return false;
        CodeDocument doc = tab.doc;
        if (ctrl && key == GLFW_KEY_F) { openFind(tab); return true; }
        if (key == GLFW_KEY_F3 && findOpen) { nextMatch(tab, shift ? -1 : 1); return true; }
        completionSwallowSpace = false;
        if (findOpen && findFocused && findKey(tab, key, ctrl, shift)) return true;
        if (completionKey(tab, key, ctrl, shift, alt)) return true;
        if (templateKey(tab, key, ctrl, shift, alt)) return true;
        if (suggestionKey(tab, key, ctrl, shift, alt)) return true;
        int version = doc.version;
        int[] templateBefore = templateBefore(tab);
        int page = Math.max(1, (int) (eh / Math.max(1, lineH)) - 1);
        boolean edits = editable(tab);
        switch (key) {
            case GLFW_KEY_ESCAPE -> {
                if (findOpen) closeFind();
                else if (doc.hasSelection()) doc.collapse();
                else if (now() - tab.closeArmedAt < 4) tab.closeArmedAt = -10;
                else return false;
            }
            case GLFW_KEY_LEFT -> doc.left(shift, ctrl);
            case GLFW_KEY_RIGHT -> doc.right(shift, ctrl);
            case GLFW_KEY_UP -> {
                if (alt && !ctrl) { if (edits) doc.moveLines(-1); else readOnlyToast(tab); }
                else if (ctrl) { tab.targetY = Math.max(0, tab.targetY - lineH); lastScroll = now(); return true; }
                else doc.vertical(-1, shift);
            }
            case GLFW_KEY_DOWN -> {
                if (alt && !ctrl) { if (edits) doc.moveLines(1); else readOnlyToast(tab); }
                else if (ctrl) { tab.targetY += lineH; lastScroll = now(); return true; }
                else doc.vertical(1, shift);
            }
            case GLFW_KEY_HOME -> { if (ctrl) doc.documentStart(shift); else doc.home(shift); }
            case GLFW_KEY_END -> { if (ctrl) doc.documentEnd(shift); else doc.end(shift); }
            case GLFW_KEY_PAGE_UP -> {
                if (ctrl) { switchTab(-1); return true; }
                doc.vertical(-page, shift);
                tab.targetY -= page * lineH;
            }
            case GLFW_KEY_PAGE_DOWN -> {
                if (ctrl) { switchTab(1); return true; }
                doc.vertical(page, shift);
                tab.targetY += page * lineH;
            }
            case GLFW_KEY_BACKSPACE -> { if (edits) doc.backspace(ctrl); else readOnlyToast(tab); }
            case GLFW_KEY_DELETE -> {
                if (!edits) readOnlyToast(tab);
                else if (shift && !ctrl) doc.deleteLines();
                else doc.delete(ctrl);
            }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                if (!edits) { readOnlyToast(tab); break; }
                if (ctrl) { doc.end(false); doc.newline(); }
                else doc.newline();
            }
            case GLFW_KEY_TAB -> {
                if (ctrl) return false;
                if (!edits) { readOnlyToast(tab); break; }
                if (shift) doc.shiftTab(); else doc.tab();
            }
            default -> {
                if (!ctrl) return false;
                switch (key) {
                    case GLFW_KEY_S -> save(tab);
                    case GLFW_KEY_A -> doc.selectAll();
                    case GLFW_KEY_C, GLFW_KEY_INSERT -> copy(tab, false);
                    case GLFW_KEY_X -> { if (edits) copy(tab, true); else readOnlyToast(tab); }
                    case GLFW_KEY_V -> paste(tab);
                    case GLFW_KEY_Z -> { if (shift) doc.redo(); else doc.undo(); }
                    case GLFW_KEY_Y -> doc.redo();
                    case GLFW_KEY_W -> close(tab, false);
                    case GLFW_KEY_G -> goToLine(tab);
                    case GLFW_KEY_D -> { if (edits) doc.duplicateLines(); else readOnlyToast(tab); }
                    case GLFW_KEY_K -> { if (!shift) return false; if (edits) doc.deleteLines(); else readOnlyToast(tab); }
                    case GLFW_KEY_SLASH -> {
                        String prefix = Syntax.lineComment(tab.lang);
                        if (!edits) readOnlyToast(tab);
                        else if (prefix != null) doc.toggleComment(prefix);
                    }
                    case GLFW_KEY_L -> {
                        boolean wholeLines = doc.hasSelection() && doc.startCol() == 0 && doc.endCol() == 0;
                        selectLines(doc, doc.startLine(), wholeLines ? Math.min(doc.lineCount() - 1, doc.endLine()) : doc.lastSelectedLine());
                    }
                    default -> { return false; }
                }
            }
        }
        if (completionOpen()) {
            // Deleting refines the list; any other edit or caret move ends it.
            if (key == GLFW_KEY_BACKSPACE && !ctrl) requestCompletion(tab, completionExplicit);
            else closeCompletion();
        }
        templateAfter(tab, templateBefore);
        if (doc.version != version) suggestionEdited(tab);
        touched = now();
        boolean quiet = key == GLFW_KEY_ESCAPE || (ctrl && (key == GLFW_KEY_S || key == GLFW_KEY_C || key == GLFW_KEY_INSERT || key == GLFW_KEY_W || key == GLFW_KEY_G));
        if (!quiet && active == tab) revealPending = true;
        if (doc.version != version) tab.preview = false;
        return true;
    }

    boolean character(int codepoint) {
        if (app.center != GpuWorkspace.Center.CODE || active == null) return false;
        Tab tab = active;
        if (findOpen && findFocused) {
            find.insert(new String(Character.toChars(codepoint)));
            find.touched = now();
            searchFromSelection(tab);
            return true;
        }
        if (codepoint == ' ' && completionSwallowSpace) { completionSwallowSpace = false; return true; }
        if (!editable(tab)) { readOnlyToast(tab); return true; }
        int[] templateBefore = templateBefore(tab);
        tab.doc.type(new String(Character.toChars(codepoint)));
        templateAfter(tab, templateBefore);
        tab.preview = false;
        touched = now();
        revealPending = true;
        // Typing an identifier (two characters in) or a dot asks for suggestions; anything else ends them.
        boolean word = Character.isBmpCodePoint(codepoint) && Completion.isIdent((char) codepoint);
        if ((word || codepoint == '.') && (completionOpen() || autoCompletes(tab.lang))) requestCompletion(tab, completionOpen() && completionExplicit);
        else closeCompletion();
        suggestionEdited(tab);
        return true;
    }

    // ── Completion ────────────────────────────────────────────────────────

    private static final int COMPLETE_ROWS = 9;
    private static final float COMPLETE_ROW = 24, COMPLETE_W = 440, COMPLETE_PAD = 4;
    /** The suggestions showing, for {@link #completionTab} at {@link #completionLine}; null when closed. */
    private Completion.Result completion;
    private Tab completionTab;
    private int completionLine = -1, completionIndex;
    private boolean completionExplicit;
    private float completionScroll;
    private double completionShownAt;
    /** Bumped by every request and close, so a late answer for an older state is dropped. */
    private long completionSeq;
    /** Ctrl+Space may also arrive as a typed space on some platforms; the next key press clears this. */
    private boolean completionSwallowSpace;

    boolean completionOpen() { return completion != null && completionTab != null && completionTab == active; }

    private void closeCompletion() {
        completion = null;
        completionTab = null;
        completionSeq++;
    }

    /** Languages where typing opens suggestions by itself (Ctrl+Space works everywhere). */
    private static boolean autoCompletes(Syntax.Lang lang) {
        return switch (lang) {
            case JAVA, KOTLIN, GROOVY, JAVASCRIPT, TYPESCRIPT, PYTHON -> true;
            default -> false;
        };
    }

    /**
     * Works out suggestions for the caret on a background thread and shows them if nothing moved meanwhile. Without
     * {@code explicit} (Ctrl+Space) it needs two identifier characters or a dot before the caret.
     */
    private void requestCompletion(Tab tab, boolean explicit) {
        CodeDocument doc = tab.doc;
        if (!editable(tab) || doc.hasSelection()) { closeCompletion(); return; }
        String text = doc.line(doc.line);
        int start = doc.col;
        while (start > 0 && Completion.isIdent(text.charAt(start - 1))) start--;
        boolean afterDot = start > 0 && text.charAt(start - 1) == '.';
        if (!explicit && !afterDot && doc.col - start < 2) { closeCompletion(); return; }
        long seq = ++completionSeq;
        String all = doc.text();
        int line = doc.line, col = doc.col, version = doc.version;
        Syntax.Lang lang = tab.lang;
        Path path = tab.path, root = app.projectPath();
        Thread.ofVirtual().name("pointbridge-complete").start(() -> {
            Completion.Result result;
            try {
                result = Completion.complete(SymbolIndex.forProject(root), lang, path, all, line, col);
            } catch (RuntimeException e) {
                result = null;
            }
            Completion.Result r = result;
            app.post(() -> {
                if (seq != completionSeq || active != tab || tab.doc.version != version || tab.doc.line != line || tab.doc.col != col) return;
                boolean nothing = r == null || r.items().isEmpty() || (r.items().size() == 1 && r.items().getFirst().insert().equals(r.prefix()));
                if (nothing) { completion = null; completionTab = null; return; }
                if (completion == null || completionTab != tab || completionLine != line) completionShownAt = now();
                completion = r;
                completionTab = tab;
                completionLine = line;
                completionExplicit = explicit;
                completionIndex = 0;
                completionScroll = 0;
            });
        });
    }

    /** Keys while suggestions show: arrows and pages move, Enter or Tab accepts, Esc closes. Ctrl+Space asks. */
    private boolean completionKey(Tab tab, int key, boolean ctrl, boolean shift, boolean alt) {
        if (ctrl && !shift && !alt && key == GLFW_KEY_SPACE) {
            requestCompletion(tab, true);
            completionSwallowSpace = true;
            return true;
        }
        if (!completionOpen()) return false;
        int n = completion.items().size();
        boolean plain = !ctrl && !shift && !alt;
        switch (key) {
            case GLFW_KEY_DOWN -> { if (!plain) return false; completionIndex = (completionIndex + 1) % n; }
            case GLFW_KEY_UP -> { if (!plain) return false; completionIndex = (completionIndex - 1 + n) % n; }
            case GLFW_KEY_PAGE_DOWN -> { if (!plain) return false; completionIndex = Math.min(n - 1, completionIndex + COMPLETE_ROWS - 1); }
            case GLFW_KEY_PAGE_UP -> { if (!plain) return false; completionIndex = Math.max(0, completionIndex - COMPLETE_ROWS + 1); }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER, GLFW_KEY_TAB -> { if (!plain) return false; acceptCompletion(completionIndex); }
            case GLFW_KEY_ESCAPE -> closeCompletion();
            default -> { return false; }
        }
        touched = now();
        return true;
    }

    private void acceptCompletion(int index) {
        Tab tab = completionTab;
        Completion.Result r = completion;
        closeCompletion();
        if (tab == null || r == null || index < 0 || index >= r.items().size()) return;
        Completion.Item item = r.items().get(index);
        CodeDocument doc = tab.doc;
        if (item.expansion() != null) {
            expandTemplate(tab, item, r.prefix());
            tab.preview = false;
            touched = now();
            revealPending = true;
            if (app.ui != null) app.ui.focus("code");
            return;
        }
        Completion.ImportEdit imp = item.importName() == null ? null : Completion.importEdit(tab.lang, doc.snapshot(), item.importName());
        int[] templateBefore = templateBefore(tab);
        doc.complete(r.prefix().length(), item.insert(), item.caret(), imp == null ? null : imp.text(), imp == null ? -1 : imp.line());
        templateAfter(tab, templateBefore);
        tab.preview = false;
        touched = now();
        revealPending = true;
        if (app.ui != null) app.ui.focus("code");
    }

    /** The suggestion list under the caret (above it when there's no room below): flat, keyboard first, clickable. */
    private void drawCompletion(Tab tab) {
        if (!completionOpen() || completionTab != tab) return;
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        CodeDocument doc = tab.doc;
        List<Completion.Item> items = completion.items();
        String lineText = doc.line(doc.line);
        int prefixStart = Math.max(0, doc.col - completion.prefix().length());
        int lineHpx = Math.round(lineH * scale);
        float anchorX = px(originPxX + CodeDocument.visualColumn(lineText, prefixStart) * atlas.advance);
        float lineTop = px(originPxY + doc.line * lineHpx);
        if (lineTop + lineH < ey || lineTop > ey + eh) return; // the caret scrolled away
        int rows = Math.min(COMPLETE_ROWS, items.size());
        float boxH = rows * COMPLETE_ROW + COMPLETE_PAD * 2, boxW = Math.min(COMPLETE_W, panelW - 24);
        float bx = Ui.clamp(anchorX - 30, panelX + 8, panelX + panelW - boxW - 8);
        float by = lineTop + lineH + 2;
        if (by + boxH > ey + eh && lineTop - boxH - 2 > ey) by = lineTop - boxH - 2;

        // Keep the selected row in view, gliding by fractions of a pixel.
        float target = Ui.clamp(completionScroll, (completionIndex - rows + 1) * COMPLETE_ROW, completionIndex * COMPLETE_ROW);
        target = Ui.clamp(target, 0, Math.max(0, (items.size() - rows) * COMPLETE_ROW));
        float k = ui.instant ? 1 : 1 - (float) Math.exp(-24 * ui.dt);
        completionScroll += (target - completionScroll) * k;
        if (Math.abs(target - completionScroll) > .01f) ui.animating = true; else completionScroll = target;

        float t = Ui.easeOut(ui.progress(completionShownAt, .12));
        gpu.pushOpacity(t);
        ui.shadow(bx, by, boxW, boxH, 8, 14, .35f);
        Render2D.fillRound(gpu, bx, by, boxW, boxH, 8, 0xff1e1e1e);
        ui.region("code.complete", bx, by, boxW, boxH, Ui.CURSOR_ARROW, null);
        gpu.clip(bx, by + COMPLETE_PAD, boxW, boxH - COMPLETE_PAD * 2);
        float listTop = by + COMPLETE_PAD - completionScroll;
        float glide = ui.ease("code.complete.highlight", completionIndex * COMPLETE_ROW, 30);
        Render2D.fillRound(gpu, bx + COMPLETE_PAD, listTop + glide, boxW - COMPLETE_PAD * 2, COMPLETE_ROW, 6, 0xff2c2c2c);
        int first = Math.max(0, (int) (completionScroll / COMPLETE_ROW)), last = Math.min(items.size(), first + rows + 1);
        for (int i = first; i < last; i++) {
            Completion.Item item = items.get(i);
            float ry = listTop + i * COMPLETE_ROW, cy = ry + COMPLETE_ROW / 2;
            int index = i;
            ui.region("code.complete." + i, bx + COMPLETE_PAD, Math.max(ry, by + COMPLETE_PAD), boxW - COMPLETE_PAD * 2, COMPLETE_ROW, Ui.CURSOR_HAND, () -> acceptCompletion(index));
            boolean on = i == completionIndex || ui.hover("code.complete." + i);
            if (!on && ui.hover("code.complete." + i)) Render2D.fillRound(gpu, bx + COMPLETE_PAD, ry, boxW - COMPLETE_PAD * 2, COMPLETE_ROW, 6, 0xff262626);
            String badge = switch (item.kind()) {
                case "method", "function" -> "m";
                case "field", "property" -> "f";
                case "variable" -> "v";
                case "constant" -> "c";
                case "class" -> "C";
                case "interface" -> "I";
                case "enum" -> "E";
                case "keyword" -> "k";
                case "template" -> "t";
                default -> "w";
            };
            int tint = switch (item.kind()) {
                case "method", "function" -> Syntax.colour(Syntax.FUNCTION);
                case "field", "property" -> Syntax.colour(Syntax.PROPERTY);
                case "variable" -> Syntax.colour(Syntax.VARIABLE);
                case "constant" -> Syntax.colour(Syntax.CONSTANT);
                case "class", "interface", "enum" -> Syntax.colour(Syntax.TYPE);
                case "keyword" -> Syntax.colour(Syntax.KEYWORD);
                case "template" -> Syntax.colour(Syntax.STRING);
                default -> Ui.TEXT_3;
            };
            float bw = 18;
            Render2D.fillRound(gpu, bx + 10, cy - bw / 2 + 1, bw, bw - 2, 4, Ui.alpha(tint, .16f));
            gpu.textMid(badge, bx + 10 + (bw - gpu.textWidth(badge, 11, GpuContext.MEDIUM)) / 2, cy + .5f, 11, tint, GpuContext.MEDIUM);
            float labelX = bx + 36;
            String detail = item.importName() != null ? item.detail() + "  import" : item.detail();
            float detailW = detail == null ? 0 : Math.min(boxW * .42f, gpu.textWidth(detail, 11, GpuContext.REGULAR));
            String label = gpu.ellipsize(item.label(), boxW - (labelX - bx) - detailW - 22, 12.5f, GpuContext.REGULAR);
            gpu.textMid(label, labelX, cy, 12.5f, on ? Ui.TEXT : 0xffd6d6d6, GpuContext.REGULAR);
            if (detail != null) {
                String shown = gpu.ellipsize(detail, detailW, 11, GpuContext.REGULAR);
                gpu.textMid(shown, bx + boxW - 12 - gpu.textWidth(shown, 11, GpuContext.REGULAR), cy, 11, Ui.TEXT_4, GpuContext.REGULAR);
            }
        }
        gpu.unclip();
        gpu.popOpacity();
    }

    // ── Templates ─────────────────────────────────────────────────────────

    /** A template being filled in: each stop's ranges as {line, col, length} (the first is typed in, the rest mirror it), the current stop, and where it ends. */
    private final class TemplateSession {
        final Tab tab;
        final List<List<int[]>> stops = new ArrayList<>();
        int index;
        int[] end;

        TemplateSession(Tab tab) { this.tab = tab; }

        int[] primary() { return stops.get(index).getFirst(); }
    }

    private TemplateSession template;

    /** Replaces the typed abbreviation (or the postfix expression) with the template and selects its first stop. */
    private void expandTemplate(Tab tab, Completion.Item item, String prefix) {
        CodeDocument doc = tab.doc;
        CodeTemplates.Expansion e = item.expansion();
        Completion.ImportEdit imp = item.importName() == null ? null : Completion.importEdit(tab.lang, doc.snapshot(), item.importName());
        int[] start = doc.expand(item.replaced(prefix), e.text(), imp == null ? null : imp.text(), imp == null ? -1 : imp.line());
        if (start == null) return;
        template = null;
        int[] end = e.end() >= 0 ? positionIn(start, e.text(), e.end()) : null;
        if (e.stops().isEmpty()) {
            if (end != null) doc.setCaret(end[0], end[1], false);
            return;
        }
        TemplateSession t = new TemplateSession(tab);
        for (CodeTemplates.Stop stop : e.stops()) {
            List<int[]> ranges = new ArrayList<>();
            for (int[] r : stop.ranges()) {
                int[] at = positionIn(start, e.text(), r[0]);
                ranges.add(new int[]{at[0], at[1], r[1] - r[0]});
            }
            t.stops.add(ranges);
        }
        t.end = end;
        template = t;
        selectStop(t);
    }

    /** Line and column of {@code offset} into {@code text} inserted at {@code start}. */
    private static int[] positionIn(int[] start, String text, int offset) {
        int line = start[0], lastBreak = -1;
        for (int i = 0; i < offset && i < text.length(); i++) if (text.charAt(i) == '\n') { line++; lastBreak = i; }
        return new int[]{line, lastBreak < 0 ? start[1] + offset : offset - lastBreak - 1};
    }

    private void selectStop(TemplateSession t) {
        int[] r = t.primary();
        t.tab.doc.select(r[0], r[1], r[0], r[1] + r[2]);
        touched = now();
        revealPending = true;
    }

    /** Whether the session still applies: its tab is showing and the caret (or selection) is inside the current stop. */
    private boolean templateValid(Tab tab) {
        TemplateSession t = template;
        if (t == null || t.tab != tab || active != tab) return false;
        CodeDocument doc = tab.doc;
        int[] r = t.primary();
        if (r[0] >= doc.lineCount() || r[1] + r[2] > doc.line(r[0]).length()) return false;
        return doc.line == r[0] && doc.anchorLine == r[0] && Math.min(doc.col, doc.anchorCol) >= r[1] && Math.max(doc.col, doc.anchorCol) <= r[1] + r[2];
    }

    /** Tab and Shift+Tab walk the stops; Enter jumps to the end; Esc leaves the caret where it is. */
    private boolean templateKey(Tab tab, int key, boolean ctrl, boolean shift, boolean alt) {
        if (template == null) return false;
        if (!templateValid(tab)) { template = null; return false; }
        TemplateSession t = template;
        switch (key) {
            case GLFW_KEY_TAB -> {
                if (ctrl || alt) return false;
                if (shift) { if (t.index > 0) t.index--; selectStop(t); return true; }
                if (t.index + 1 < t.stops.size()) { t.index++; selectStop(t); return true; }
                finishTemplate(t, true);
                return true;
            }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                if (ctrl || alt || shift) return false;
                finishTemplate(t, true);
                return true;
            }
            case GLFW_KEY_ESCAPE -> {
                template = null;
                t.tab.doc.collapse();
                return true;
            }
            default -> { return false; }
        }
    }

    private void finishTemplate(TemplateSession t, boolean toEnd) {
        template = null;
        CodeDocument doc = t.tab.doc;
        if (toEnd && t.end != null && t.end[0] < doc.lineCount() && t.end[1] <= doc.line(t.end[0]).length()) doc.setCaret(t.end[0], t.end[1], false);
        else doc.collapse();
        touched = now();
        revealPending = true;
    }

    /** Before an edit during a session: {line count, length of the current stop's line}; null without a session. */
    private int[] templateBefore(Tab tab) {
        if (template == null) return null;
        if (!templateValid(tab)) { template = null; return null; }
        return new int[]{tab.doc.lineCount(), tab.doc.line(template.primary()[0]).length()};
    }

    /** After an edit: the current stop takes what was typed, its mirrors follow, and everything after them on those lines moves along. */
    private void templateAfter(Tab tab, int[] before) {
        TemplateSession t = template;
        if (before == null || t == null || t.tab != tab) return;
        CodeDocument doc = tab.doc;
        if (doc.lineCount() != before[0]) { template = null; return; }
        int[] r = t.primary();
        int delta = doc.line(r[0]).length() - before[1];
        boolean inside = doc.line == r[0] && doc.anchorLine == r[0] && Math.min(doc.col, doc.anchorCol) >= r[1] && Math.max(doc.col, doc.anchorCol) <= r[1] + r[2] + delta;
        if (!inside) { template = null; return; }
        if (delta == 0) return;
        int oldEnd = r[1] + r[2];
        r[2] += delta;
        shiftStops(t, r, r[0], oldEnd, delta);
        String value = doc.line(r[0]).substring(r[1], r[1] + r[2]);
        List<int[]> ranges = t.stops.get(t.index);
        for (int k = 1; k < ranges.size(); k++) {
            int[] m = ranges.get(k);
            if (m[0] >= doc.lineCount() || m[1] + m[2] > doc.line(m[0]).length()) continue;
            int oldLength = m[2], mEnd = m[1] + oldLength;
            doc.mirror(m[0], m[1], oldLength, value);
            int d = value.length() - oldLength;
            m[2] = value.length();
            shiftStops(t, m, m[0], mEnd, d);
        }
    }

    /** Moves every stop range (but {@code except}) and the end on {@code line} at or after {@code fromCol} by {@code delta}. */
    private static void shiftStops(TemplateSession t, int[] except, int line, int fromCol, int delta) {
        if (delta == 0) return;
        for (List<int[]> ranges : t.stops) for (int[] q : ranges) if (q != except && q[0] == line && q[1] >= fromCol) q[1] += delta;
        if (t.end != null && t.end[0] == line && t.end[1] >= fromCol) t.end[1] += delta;
    }

    /** The stops as soft fills behind the text, the current one brighter; no outlines. */
    private void drawTemplateStops(Tab tab, int first, int last, float originX, float originY, int lineHpx, int advPx, boolean focused) {
        TemplateSession t = template;
        if (t == null || t.tab != tab) return;
        if (!templateValid(tab)) { template = null; return; }
        for (int s = 0; s < t.stops.size(); s++) {
            for (int[] r : t.stops.get(s)) {
                if (r[0] < first || r[0] > last || r[0] >= tab.doc.lineCount()) continue;
                String text = tab.doc.line(r[0]);
                if (r[1] + r[2] > text.length()) continue;
                float x0 = px(originX + CodeDocument.visualColumn(text, r[1]) * advPx), x1 = px(originX + CodeDocument.visualColumn(text, r[1] + r[2]) * advPx);
                if (x1 - x0 < 3) { x0 -= 1.5f; x1 = x0 + 3; }
                float ly = px(originY + r[0] * lineHpx);
                int colour = s == t.index ? Ui.alpha(Ui.BLUE, focused ? .22f : .14f) : Ui.alpha(Ui.TEXT_2, .12f);
                Render2D.fillRound(app.gpu, x0 - 1, ly + 1, x1 - x0 + 2, lineH - 2, 3, colour);
            }
        }
    }

    // ── Inline AI suggestions ─────────────────────────────────────────────

    private static final int GHOST = Ui.TEXT_3;
    private InlineCompletion.Controller ai;
    /** The line, column and width (visual columns) of an inline suggestion being drawn; -1 when none. */
    private int ghostLine = -1, ghostCol, ghostShift;

    private InlineCompletion.Controller ai() {
        if (ai == null) ai = new InlineCompletion.Controller(InlineCompletion.ollama(InlineCompletion.base()), app::post, null);
        return ai;
    }

    void dismissSuggestion() { if (ai != null) ai.dismiss(); }

    /** For the status bar: "off", "offline" (Ollama isn't answering), "working" or "on". */
    String suggestionState() {
        if (!app.aiCompletion) return "off";
        if (!InlineCompletion.reachable()) return "offline";
        return ai != null && ai.working() ? "working" : "on";
    }

    private InlineCompletion.Anchor anchor(Tab tab) { return new InlineCompletion.Anchor(tab.uid, tab.doc.version, tab.doc.line, tab.doc.col); }

    private static boolean suggestsIn(Syntax.Lang lang) {
        return switch (lang) {
            case PLAIN, MARKDOWN, JSON, PROPERTIES -> false;
            default -> true;
        };
    }

    /** A suggestion may be asked for: AI on, a focused editable code tab in a focused window, no popup, template, find bar or selection, and the rest of the line only closers. */
    private boolean suggestionAllowed(Tab tab) {
        if (!app.aiCompletion || app.smoke() || tab == null || tab != active || !editable(tab) || !suggestsIn(tab.lang)) return false;
        if (app.ui == null || !"code".equals(app.ui.focus) || !app.pacer.focused || findOpen || completionOpen() || template != null) return false;
        CodeDocument doc = tab.doc;
        if (doc.hasSelection() || !InlineCompletion.reachable()) return false;
        String rest = doc.line(doc.line).substring(Math.min(doc.col, doc.line(doc.line).length()));
        return rest.isBlank() || rest.strip().chars().allMatch(c -> ")]}>;,\"'`".indexOf(c) >= 0);
    }

    private void suggestionEdited(Tab tab) {
        if (!app.aiCompletion || app.smoke()) return;
        InlineCompletion.refresh(now(), 60, InlineCompletion.base(), null);
        ai().edited(anchor(tab), now(), suggestionAllowed(tab));
    }

    private void tickSuggestion(Tab tab) {
        if (ai == null) return;
        double wake = ai.tick(anchor(tab), now(), suggestionAllowed(tab), () -> suggestionRequest(tab));
        if (wake > 0) app.ui.wake(wake);
    }

    private InlineCompletion.Request suggestionRequest(Tab tab) {
        CodeDocument doc = tab.doc;
        String text = doc.text();
        int cursor = doc.col;
        for (int i = 0; i < doc.line; i++) cursor += doc.line(i).length() + 1;
        SymbolIndex.Family family = switch (tab.lang) {
            case JAVA -> SymbolIndex.Family.JAVA;
            case KOTLIN -> SymbolIndex.Family.KOTLIN;
            case GROOVY -> SymbolIndex.Family.GROOVY;
            case JAVASCRIPT, TYPESCRIPT -> SymbolIndex.Family.JS;
            case PYTHON -> SymbolIndex.Family.PYTHON;
            default -> null;
        };
        SymbolIndex.GroupView group = family == null ? null : SymbolIndex.forProject(app.projectPath()).view().group(SymbolIndex.group(family));
        List<String> models = InlineCompletion.models();
        String model = models.isEmpty() || models.contains(app.aiModel) ? app.aiModel : models.getFirst();
        Path root = app.projectPath().toAbsolutePath().normalize();
        return InlineCompletion.request(model, app.aiLines, tab.lang, InlineCompletion.relative(root, tab.path), text, cursor, group);
    }

    private InlineCompletion.Suggestion suggestionFor(Tab tab) {
        if (ai == null || tab == null) return null;
        InlineCompletion.Suggestion s = ai.suggestion();
        return s != null && s.at().equals(anchor(tab)) && s.at().line() < tab.doc.lineCount() && s.at().col() <= tab.doc.line(s.at().line()).length() ? s : null;
    }

    /** Tab takes the whole suggestion, Ctrl+Right its next word, Esc hides it. */
    private boolean suggestionKey(Tab tab, int key, boolean ctrl, boolean shift, boolean alt) {
        InlineCompletion.Suggestion s = suggestionFor(tab);
        if (s == null) return false;
        CodeDocument doc = tab.doc;
        if (key == GLFW_KEY_TAB && !ctrl && !shift && !alt && template == null && editable(tab)) {
            doc.insert(ai.acceptAll());
            acceptedSuggestion(tab);
            ai.edited(anchor(tab), now(), suggestionAllowed(tab));
            return true;
        }
        if (key == GLFW_KEY_RIGHT && ctrl && !shift && !alt && editable(tab)) {
            ai.acceptWord(word -> { doc.insert(word); return anchor(tab); });
            acceptedSuggestion(tab);
            return true;
        }
        if (key == GLFW_KEY_ESCAPE && !ctrl && !shift && !alt) {
            ai.dismiss();
            return true;
        }
        return false;
    }

    private void acceptedSuggestion(Tab tab) {
        tab.preview = false;
        touched = now();
        revealPending = true;
    }

    /** The suggestion in dim text: its first line after the caret, further lines on a plate over the lines below so nothing moves until it's taken. */
    private void drawSuggestion(Tab tab, InlineCompletion.Suggestion s, int first, int last, float originX, float originY, int lineHpx, int baseline, float x, float w) {
        CodeDocument doc = tab.doc;
        int line = s.at().line();
        if (line > last) return;
        String[] parts = s.text().split("\n", -1);
        String lineText = doc.line(line);
        if (line >= first) drawGhostText(parts[0], originX, originY + line * lineHpx + baseline, CodeDocument.visualColumn(lineText, s.at().col()));
        if (parts.length == 1) return;
        float top = px(originY + (line + 1) * lineHpx), bottom = px(originY + (line + parts.length) * lineHpx);
        app.gpu.fill(textLeft - 2, top, x + w, bottom, BG);
        for (int i = 1; i < parts.length; i++) {
            if (line + i < first || line + i > last + 1) continue;
            drawGhostText(parts[i], originX, originY + (line + i) * lineHpx + baseline, 0);
        }
    }

    private void drawGhostText(String text, float originX, float baseline, int visual) {
        int advPx = atlas.advance;
        for (int c = 0; c < text.length(); c++) {
            char ch = text.charAt(c);
            if (ch == '\t') { visual = (visual / CodeDocument.TAB + 1) * CodeDocument.TAB; continue; }
            if (ch != ' ') {
                float gx = originX + visual * advPx;
                if (!atlas.glyph(ch, gx, baseline, GHOST)) app.gpu.textBaseline(String.valueOf(ch), px(gx), px(baseline), FONT, GHOST, GpuContext.MONO);
            }
            visual++;
        }
    }

    /** Smoke render: shows {@code text} as the suggestion at the caret, as if the model had answered. */
    void smokeSuggestion(String text) {
        Tab tab = active;
        if (tab == null) return;
        ai().show(new InlineCompletion.Suggestion(anchor(tab), text));
    }

    /** Smoke render: types {@code abbreviation}, accepts the template it offers and types {@code firstStop} into its first stop. */
    boolean smokeTemplate(String abbreviation, String firstStop) {
        Tab tab = active;
        if (tab == null || tab.doc.readOnly) return false;
        closeCompletion();
        tab.doc.insert(abbreviation);
        Completion.Result r = Completion.complete(SymbolIndex.forProject(app.projectPath()), tab.lang, tab.path, tab.doc.text(), tab.doc.line, tab.doc.col);
        for (int i = 0; i < r.items().size(); i++) {
            Completion.Item item = r.items().get(i);
            if (item.expansion() == null) continue;
            completion = r;
            completionTab = tab;
            acceptCompletion(i);
            if (firstStop != null) for (int k = 0; k < firstStop.length(); k++) character(firstStop.charAt(k));
            return true;
        }
        return false;
    }

    /** Smoke render: types a member access into the active tab and shows the suggestions synchronously. */
    void smokeCompletion(String textBeforeCaret) {
        Tab tab = active;
        if (tab == null || tab.doc.readOnly) return;
        if (findOpen) closeFind();
        tab.doc.insert(textBeforeCaret);
        SymbolIndex index = SymbolIndex.forProject(app.projectPath());
        if (index.view().files() == 0) index.refresh();
        Completion.Result r = Completion.complete(index, tab.lang, tab.path, tab.doc.text(), tab.doc.line, tab.doc.col);
        if (r.items().isEmpty()) return;
        completion = r;
        completionTab = tab;
        completionLine = tab.doc.line;
        completionIndex = 1;
        completionScroll = 0;
        completionShownAt = -10;
        revealPending = true;
    }

    // ── Find ──────────────────────────────────────────────────────────────

    private void openFind(Tab tab) {
        CodeDocument doc = tab.doc;
        if (doc.hasSelection() && doc.startLine() == doc.endLine()) find.set(doc.selectedText());
        find.selectAll();
        find.touched = now();
        findOpen = true;
        findFocused = true;
        matchedQuery = null;
    }

    private void closeFind() {
        findOpen = false;
        findFocused = false;
        matches.clear();
        matchedQuery = null;
    }

    /** Editing keys while the find field has focus. Returns false for keys the editor should still handle. */
    private boolean findKey(Tab tab, int key, boolean ctrl, boolean shift) {
        String before = find.value();
        switch (key) {
            case GLFW_KEY_ESCAPE -> { closeFind(); return true; }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> nextMatch(tab, shift ? -1 : 1);
            case GLFW_KEY_DOWN -> nextMatch(tab, 1);
            case GLFW_KEY_UP -> nextMatch(tab, -1);
            case GLFW_KEY_BACKSPACE -> find.backspace(ctrl);
            case GLFW_KEY_DELETE -> find.delete(ctrl);
            case GLFW_KEY_LEFT -> find.left(shift, ctrl);
            case GLFW_KEY_RIGHT -> find.right(shift, ctrl);
            case GLFW_KEY_HOME -> find.home(shift);
            case GLFW_KEY_END -> find.end(shift);
            case GLFW_KEY_TAB -> { findFocused = false; return true; }
            default -> {
                if (!ctrl) return true;
                switch (key) {
                    case GLFW_KEY_A -> find.selectAll();
                    case GLFW_KEY_C -> { if (find.hasSelection()) glfwSetClipboardString(app.ui.window, find.selected()); }
                    case GLFW_KEY_X -> { if (find.hasSelection()) { glfwSetClipboardString(app.ui.window, find.selected()); find.insert(""); } }
                    case GLFW_KEY_V -> { String clip = glfwGetClipboardString(app.ui.window); if (clip != null) find.insert(clip.lines().findFirst().orElse("")); }
                    default -> { return false; }
                }
            }
        }
        find.touched = now();
        if (!find.value().equals(before)) searchFromSelection(tab);
        return true;
    }

    private void updateMatches(Tab tab) {
        String query = find.value();
        if (query.equals(matchedQuery) && matchedDoc == tab.doc && matchedVersion == tab.doc.version) return;
        matchedQuery = query;
        matchedDoc = tab.doc;
        matchedVersion = tab.doc.version;
        matches.clear();
        if (query.isEmpty()) return;
        boolean caseSensitive = !query.equals(query.toLowerCase(Locale.ROOT));
        String needle = caseSensitive ? query : query.toLowerCase(Locale.ROOT);
        for (int i = 0; i < tab.doc.lineCount() && matches.size() < 10000; i++) {
            String line = tab.doc.line(i);
            if (line.length() < needle.length()) continue;
            String hay = caseSensitive ? line : line.toLowerCase(Locale.ROOT);
            if (hay.length() != line.length()) hay = line;
            for (int at = hay.indexOf(needle); at >= 0 && matches.size() < 10000; at = hay.indexOf(needle, at + Math.max(1, needle.length()))) matches.add(new int[]{i, at});
        }
    }

    /** Selects the first match at or after the selection start (search as you type). */
    private void searchFromSelection(Tab tab) {
        updateMatches(tab);
        CodeDocument doc = tab.doc;
        if (matches.isEmpty()) { matchIndex = -1; return; }
        long from = position(doc.startLine(), doc.startCol());
        int index = 0;
        while (index < matches.size() && position(matches.get(index)[0], matches.get(index)[1]) < from) index++;
        selectMatch(tab, index % matches.size());
    }

    private void nextMatch(Tab tab, int direction) {
        updateMatches(tab);
        if (matches.isEmpty()) return;
        CodeDocument doc = tab.doc;
        long start = position(doc.startLine(), doc.startCol()), end = position(doc.endLine(), doc.endCol());
        int index;
        if (direction > 0) {
            index = 0;
            while (index < matches.size() && position(matches.get(index)[0], matches.get(index)[1]) < (doc.hasSelection() ? end : start)) index++;
        } else {
            index = matches.size() - 1;
            while (index >= 0 && position(matches.get(index)[0], matches.get(index)[1]) >= start) index--;
        }
        selectMatch(tab, Math.floorMod(index, matches.size()));
    }

    private static long position(int line, int col) { return ((long) line << 32) | col; }

    private void selectMatch(Tab tab, int index) {
        int[] m = matches.get(index);
        matchIndex = index;
        tab.doc.select(m[0], m[1], m[0], m[1] + find.value().length());
        revealPending = true;
        touched = now();
    }

    private void drawMatches(Tab tab, int first, int last, float originX, float originY, int lineHpx, int advPx) {
        if (!findOpen) return;
        updateMatches(tab);
        if (matches.isEmpty()) return;
        int length = find.value().length();
        int lo = 0, hi = matches.size();
        while (lo < hi) { int mid = (lo + hi) >>> 1; if (matches.get(mid)[0] < first) lo = mid + 1; else hi = mid; }
        int stroke = Math.max(1, Math.round(scale * .75f));
        for (int k = lo; k < matches.size() && matches.get(k)[0] <= last; k++) {
            int[] m = matches.get(k);
            String text = tab.doc.line(m[0]);
            if (m[1] + length > text.length()) continue;
            float bx = originX + CodeDocument.visualColumn(text, m[1]) * advPx, by = originY + m[0] * lineHpx + Math.round(scale);
            int bw = (CodeDocument.visualColumn(text, m[1] + length) - CodeDocument.visualColumn(text, m[1])) * advPx, bh = lineHpx - Math.round(scale) * 2;
            app.gpu.fill(px(bx), px(by), px(bx + bw), px(by + bh), 0xff2e2e2e);
            app.gpu.fill(px(bx), px(by + bh - stroke), px(bx + bw), px(by + bh), 0xff5a5a5a);
        }
    }

    private void drawFind(Tab tab, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        updateMatches(tab);
        findW = Math.min(340, w - gutterW - 30);
        findH = 32;
        findX = x + w - 22 - findW;
        findY = y + 8;
        if (matchIndex >= matches.size()) matchIndex = -1;
        ui.region("code", findX, findY, findW, findH, Ui.CURSOR_TEXT, null);
        app.ui.shadow(findX, findY, findW, findH, 8, 12, .3f);
        Render2D.fillRound(gpu, findX, findY, findW, findH, 8, findFocused ? 0xff2a2a2a : 0xff222222);

        float bs = 24, by = findY + (findH - bs) / 2, right = findX + findW - 4;
        ui.iconButton("code.find.close", "x", right - bs, by, bs, 13, "Close\tEsc", () -> { closeFind(); refocus = true; });
        right -= bs + 2;
        ui.iconButton("code.find.next", "chevron-down", right - bs, by, bs, 14, "Next match\tEnter", () -> { nextMatch(tab, 1); refocus = true; });
        right -= bs;
        String prevId = "code.find.prev";
        ui.region(prevId, right - bs, by, bs, bs, Ui.CURSOR_HAND, () -> { nextMatch(tab, -1); refocus = true; });
        float prevHover = ui.ease("hover." + prevId, ui.hover(prevId));
        if (prevHover > .01f) Render2D.fillRound(gpu, right - bs, by, bs, bs, 8, Ui.alpha(0xff262626, prevHover));
        gpu.pushTransform();
        gpu.rotateAbout(right - bs / 2, by + bs / 2, (float) Math.PI);
        app.icons.draw("ui/chevron-down", right - bs / 2 - 7, by + bs / 2 - 7, 14, Ui.mix(Ui.TEXT_2, Ui.TEXT, prevHover));
        gpu.popTransform();
        ui.tooltip(prevId, "Previous match\tShift Enter");
        right -= bs + 6;

        String query = find.value();
        String count = query.isEmpty() ? "" : matches.isEmpty() ? "No results" : (matchIndex >= 0 ? (matchIndex + 1) + " of " : "") + (matches.size() >= 10000 ? "10000+" : matches.size());
        float countW = gpu.textWidth(count, 11, GpuContext.REGULAR);
        gpu.textMid(count, right - countW, findY + findH / 2, 11, query.isEmpty() || !matches.isEmpty() ? Ui.TEXT_3 : Ui.RED, GpuContext.REGULAR);
        right -= countW + 8;

        float ix = findX + 11, iw = right - ix, cy = findY + findH / 2;
        float caretX = gpu.textWidth(query.substring(0, find.caret), 12, GpuContext.REGULAR);
        float offset = Math.max(0, caretX - iw + 2);
        gpu.clip(ix - 1, findY + 2, iw + 2, findH - 4);
        if (query.isEmpty()) gpu.textMid("Find in file", ix, cy, 12, Ui.TEXT_4, GpuContext.REGULAR);
        if (findFocused && find.hasSelection()) {
            float s0 = gpu.textWidth(query.substring(0, find.selectionStart()), 12, GpuContext.REGULAR), s1 = gpu.textWidth(query.substring(0, find.selectionEnd()), 12, GpuContext.REGULAR);
            gpu.fill(ix - offset + s0, cy - 9, ix - offset + s1, cy + 9, SELECTION);
        }
        gpu.textMid(query, ix - offset, cy, 12, Ui.TEXT, GpuContext.REGULAR);
        if (findFocused && "code".equals(ui.focus)) {
            double since = now() - find.touched;
            boolean on = ui.instant || since < .6 || ((long) ((since - .6) / .53)) % 2 == 1;
            if (!ui.instant && since < 30) ui.wake(find.touched + .6 + (Math.floor(Math.max(0, since - .6) / .53) + 1) * .53);
            if (on) gpu.fill(ix - offset + caretX, cy - 8, ix - offset + caretX + Math.max(.75f, 1.5f / scale), cy + 8, CARET);
        }
        gpu.unclip();
    }

    // ── Smoke render hooks ────────────────────────────────────────────────

    /**
     * Offscreen smoke render only: focuses the editor and makes a small unsaved edit so the dirty
     * tab, caret and change markers show. Markers are computed synchronously (the smoke loop
     * never drains posted tasks); files outside git are compared with their saved copy instead.
     */
    void smokeEdit() {
        Tab tab = active;
        if (tab == null) return;
        app.ui.focus("code");
        CodeDocument doc = tab.doc;
        int at = Math.min(doc.lineCount() - 1, doc.line + 1);
        doc.setCaret(at, doc.line(at).length(), false);
        doc.newline();
        for (String part : "anchor = Math.max(0, anchor); // keep the anchor in range".split("(?<=\\G.)")) doc.type(part);
        int typed = doc.line;
        List<String> base = CodeDiff.gitBase(tab.path);
        if (base == null) {
            // Not in git here: compare with the saved file, with one line changed and a blank line removed so every marker kind shows.
            try { base = new ArrayList<>(CodeDocument.read(tab.path).lines()); } catch (IOException e) { base = new ArrayList<>(); }
            if (base.size() > typed - 3) base.set(typed - 3, base.get(typed - 3) + " ");
            int blank = typed + 4;
            while (blank < base.size() - 1 && !base.get(blank).isBlank()) blank++;
            if (blank < base.size() - 1) base.add(blank, "");
        }
        tab.base = base;
        tab.markers = CodeDiff.compute(base, doc.snapshot());
        tab.markersVersion = doc.version;
        touched = now();
        revealPending = true;
        app.ui.mx = panelX + panelW - 120;
        app.ui.my = panelY + panelH - 60;
    }

    /** Offscreen smoke render only: selects a few lines and opens the context menu over them. */
    void smokeMenu() {
        Tab tab = active;
        if (tab == null) return;
        CodeDocument doc = tab.doc;
        int first = Math.max(0, doc.line - 5);
        doc.select(first, CodeDocument.indentLength(doc.line(first)), first + 3, doc.line(first + 3).length());
        int lineHpx = Math.max(1, Math.round(lineH * scale));
        app.ui.mx = (originPxX + (CodeDocument.visualWidth(doc.line(first + 2)) - 6) * atlas.advance) / scale;
        app.ui.my = (originPxY + (first + 2) * lineHpx + lineHpx / 2f) / scale;
        contextMenu(tab);
    }

    /** Offscreen smoke render only: opens the find bar searching for {@code query}. */
    void smokeFind(String query) {
        Tab tab = active;
        if (tab == null) return;
        app.ui.focus("code");
        tab.doc.setCaret(tab.doc.line, 0, false);
        openFind(tab);
        find.set(query);
        searchFromSelection(tab);
        nextMatch(tab, 1);
    }

    // ── The status bar and the menu bar ───────────────────────────────────

    /**
     * What the status bar shows for the open file: where it is ({@code root} is the project or run worktree it's in, null
     * outside both; {@code segments} its path from there), the caret (0-based line and column, the column also with tabs
     * expanded), the selection's size, and how the file is stored.
     */
    record Status(long uid, int version, Path path, Path root, boolean worktree, List<String> segments, int line, int col, int visualCol,
                  int selectedChars, int selectedLines, String lineEnding, boolean bom, String indentUnit, boolean readOnly, String notice, boolean locked) {}

    /** The open file's status, or null when no file is open. */
    Status status() {
        Tab tab = active;
        if (tab == null) return null;
        CodeDocument doc = tab.doc;
        int chars = 0, lines = 0;
        if (doc.hasSelection()) {
            int from = doc.startLine(), to = doc.endLine();
            if (from == to) chars = doc.endCol() - doc.startCol();
            else {
                chars = doc.line(from).length() - doc.startCol() + 1 + doc.endCol();
                for (int i = from + 1; i < to && i - from < 200_000; i++) chars += doc.line(i).length() + 1;
            }
            lines = doc.lastSelectedLine() - from + 1;
        }
        Path root = rootOf(tab.path);
        return new Status(tab.uid, doc.version, tab.path, root, inWorktree(tab.path), List.of(relative(tab.path).split("/")), doc.line, doc.col,
                CodeDocument.visualColumn(doc.line(doc.line), doc.col), chars, lines, doc.lineEnding, doc.bom, doc.indentUnit, doc.readOnly, doc.notice, tab.locked);
    }

    boolean hasFile() { return active != null; }
    int tabCount() { return tabs.size(); }
    Path activePath() { return active == null ? null : active.path; }

    /** The open file's text with \n line breaks (offsets match {@link StatusBar.Outline}), or null. */
    String activeText() { return active == null ? null : active.doc.text(); }

    boolean canUndo() { return active != null && active.doc.canUndo(); }
    boolean canRedo() { return active != null && active.doc.canRedo(); }
    boolean canComment() { return active != null && Syntax.lineComment(active.lang) != null; }

    /** Why the open file can't be edited (read-only or locked), or null. */
    String whyReadOnly() { return active == null || editable(active) ? null : readOnlyReason(active); }

    /** The status bar's lock: refuses or allows edits to the open file for this session. */
    void toggleLock() {
        Tab tab = active;
        if (tab == null || tab.doc.readOnly) return;
        tab.locked = !tab.locked;
        if (tab.locked) closeCompletion();
    }

    /** Gives the editor the keyboard again (after a menu or a status bar click). */
    void focusEditor() {
        if (active == null) return;
        app.center = GpuWorkspace.Center.CODE;
        refocus = true;
    }

    /** Moves the caret to a 0-based line and column of the open file and centres it. */
    void goTo(int line, int col) {
        Tab tab = active;
        if (tab == null) return;
        int target = Math.max(0, Math.min(tab.doc.lineCount() - 1, line));
        tab.doc.setCaret(target, Math.max(0, Math.min(tab.doc.line(target).length(), col)), false);
        tab.centerCaret = true;
        tab.preview = false;
        focusEditor();
    }

    /** Go to line… for the open file. */
    void goToLine() { if (active != null) goToLine(active); }

    /** Reload from Disk: the open file as it is on disk now (a tab with unsaved edits gets the conflict banner). */
    void reloadActive() {
        if (active == null) return;
        reloadFromDisk(active.path);
        if (active.conflict == null) app.overlays.toast("Reloaded " + active.name(), Overlays.INFO);
    }

    /** The Ask an Agent submenu for the open file's selection or caret line. */
    List<Overlays.Item> askItems() {
        Tab tab = active;
        if (tab == null) return List.of();
        return askItems(CodeDocument.askMessage(reference(tab), Syntax.fence(tab.lang), tab.doc.referenceCode(200)));
    }

    /** Copies "path:line" (or a line range) of the open file. */
    void copyReference() {
        if (active == null) return;
        String reference = reference(active);
        glfwSetClipboardString(app.ui.window, reference);
        app.overlays.toast("Copied " + reference, Overlays.OK);
    }

    /** Save All: every tab with unsaved edits that can be written. Returns how many were saved (one toast for all). */
    int saveAll() {
        int saved = 0;
        List<String> failed = new ArrayList<>();
        for (Tab tab : tabs) {
            if (!tab.doc.dirty() || tab.doc.readOnly) continue;
            try {
                tab.doc.save();
                tab.conflict = null;
                tab.preview = false;
                watched.put(tab.path, new long[]{tab.doc.stamp, tab.doc.size});
                fetchBase(tab);
                saved++;
            } catch (IOException e) {
                failed.add(tab.name());
            }
        }
        if (!failed.isEmpty()) app.overlays.toast("Couldn't save " + String.join(", ", failed), Overlays.ERROR);
        else if (saved > 0) app.overlays.toast(saved == 1 ? "Saved 1 file" : "Saved " + saved + " files", Overlays.OK);
        return saved;
    }

    /** The smoke render: a two-line selection inside a method of the open file, for the status bar. */
    /** Smoke render: the caret at the end of the first line containing {@code inside}. */
    void smokeCaretAtEnd(String inside) {
        Tab tab = active;
        if (tab == null) return;
        for (int i = 0; i < tab.doc.lineCount(); i++) {
            if (!tab.doc.line(i).contains(inside)) continue;
            tab.doc.setCaret(i, tab.doc.line(i).length(), false);
            tab.centerCaret = true;
            return;
        }
    }

    void smokeInsert(String text) { if (active != null) active.doc.insert(text); }

    void smokeDeleteBack(int count) {
        if (active == null) return;
        for (int i = 0; i < count; i++) active.doc.backspace(false);
    }

    String smokeCaretLine() { return active == null ? "" : active.doc.line(active.doc.line); }

    void smokeSelection(String inside) {
        Tab tab = active;
        if (tab == null) return;
        for (int i = 0; i < tab.doc.lineCount(); i++) {
            if (!tab.doc.line(i).contains(inside)) continue;
            int from = Math.min(tab.doc.lineCount() - 1, i + 2);
            int to = Math.min(tab.doc.lineCount() - 1, from + 1);
            tab.doc.setCaret(from, CodeDocument.indentLength(tab.doc.line(from)), false);
            tab.doc.setCaret(to, tab.doc.line(to).length(), true);
            tab.centerCaret = true;
            return;
        }
    }

    private void switchTab(int direction) {
        if (tabs.isEmpty()) return;
        int index = Math.floorMod(tabs.indexOf(active) + direction, tabs.size());
        activate(tabs.get(index));
    }
}
