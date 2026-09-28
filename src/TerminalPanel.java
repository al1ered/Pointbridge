import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The Terminal panel (REMOTE.md, Terminal): opens in place of the Live panel. A header with the sessions as tabs, a +
 * for another and a way back to Live; below, the active session's grid drawn from {@link MonoAtlas} on whole framebuffer
 * pixels, with the theme's terminal colours, a block cursor, mouse selection and scrollback.
 *
 * <p>Keys go to the shell while the grid has focus, except Ctrl+Shift+C/V, Alt+F12 and window zoom. Output wakes the
 * frame loop only through {@link Terminals}' coalesced post, and the cursor blinks only for a few seconds after
 * something happened, so an idle terminal draws nothing.
 */
final class TerminalPanel {
    static final String FOCUS = "terminal";
    /** The focus and size owner of a panel pinned to one session (Claude mode), so it never fights the docked one. */
    static final String CLAUDE_FOCUS = "claude.terminal", CLAUDE_OWNER = "claude";
    private static final float FONT = 12.5f, LINE = 17, PAD_X = 12, PAD_Y = 6, HEADER = Ui.HEADER, EXITED = 38;
    private static final int BG = 0xff131313;
    private static final double BLINK_FOR = 10, RESIZE_SETTLE = .15;

    private final GpuWorkspace app;
    /** Which region takes the keys for this panel, and whose size the shell follows. */
    final String focus;
    private final String owner;
    /**
     * The one terminal this panel shows, when it is pinned to a Claude mode session: no tabs, no + and nothing of the
     * panel's own started or closed — {@link GpuWorkspace} opens and ends it with the session.
     */
    private String pinned;
    /** What the header calls the pinned terminal (the session's name), and what runs its command again. */
    private String pinnedTitle = "";
    private String pinnedSession;
    private Runnable pinnedRestart;
    private MonoAtlas atlas;
    private String activeId;
    private boolean autoStarted;

    // Grid geometry from the last frame (UI units).
    private float gridX, gridY, cellW = 7, cellH = LINE;
    private int wantCols, wantRows;
    private double sizeChangedAt = -1;

    /** Lines scrolled back from the bottom (0 follows the output). */
    private int scrollOffset;
    private double wheel;

    // Selection in absolute line numbers (see TerminalEmulator#absolute) and cells.
    private long anchorLine = -1, headLine = -1;
    private int anchorCol, headCol;
    private boolean selecting, selected;
    private double lastPressAt = -1;
    private long lastPressLine = -1;
    private int lastPressCol = -1;

    private long seenChanges = -1;
    private double activityAt;

    TerminalPanel(GpuWorkspace app) { this(app, FOCUS, Terminals.DESKTOP); }

    TerminalPanel(GpuWorkspace app, String focus, String owner) {
        this.app = app;
        this.focus = focus;
        this.owner = owner;
    }

    /**
     * Shows terminal {@code terminalId} alone — the Claude mode session {@code sessionId}, under
     * {@code title} — with {@code restart} running its command again.
     */
    void pin(String terminalId, String sessionId, String title, Runnable restart) {
        if (!java.util.Objects.equals(pinned, terminalId)) {
            clearSelection();
            scrollOffset = 0;
        }
        pinned = terminalId;
        pinnedSession = sessionId;
        pinnedTitle = title == null ? "" : title;
        pinnedRestart = restart;
        activeId = terminalId;
    }

    /** The terminal this panel is pinned to, or null when it isn't pinned. */
    String pinnedTo() { return pinned; }

    // ── Sessions ──────────────────────────────────────────────────────────

    Terminals.Session active() {
        if (pinned != null) return app.terminals.get(pinned);
        Terminals.Session s = activeId == null ? null : app.terminals.get(activeId);
        if (s == null) {
            List<Terminals.Session> all = app.terminals.sessions();
            s = all.isEmpty() ? null : all.getLast();
            activeId = s == null ? null : s.id;
            clearSelection();
            scrollOffset = 0;
        }
        return s;
    }

    /** A new session in the project folder at the panel's size; it becomes the active tab and takes the keys. */
    void openNew() {
        try {
            Terminals.Session s = app.terminals.open(owner, wantCols > 0 ? wantCols : 100, wantRows > 0 ? wantRows : 24, app.projectPath(), null);
            select(s.id);
        } catch (IOException e) {
            app.overlays.toast("Couldn't start a terminal: " + e.getMessage(), Overlays.ERROR);
        }
    }

    private void select(String id) {
        if (!id.equals(activeId)) {
            clearSelection();
            scrollOffset = 0;
        }
        activeId = id;
        activityAt = app.ui == null ? 0 : app.ui.time;
        if (app.ui != null) app.ui.focus(focus);
    }

    private void close(Terminals.Session s) {
        app.terminals.close(s.id);
        if (s.id.equals(activeId)) activeId = null;
    }

    /** Replaces an exited session with a new one in the same folder. */
    private void restart(Terminals.Session s) {
        try {
            Terminals.Session next = app.terminals.open(owner, s.cols(), s.rows(), s.startDir, null);
            app.terminals.close(s.id);
            select(next.id);
        } catch (IOException e) {
            app.overlays.toast("Couldn't start a terminal: " + e.getMessage(), Overlays.ERROR);
        }
    }

    // ── Frame ─────────────────────────────────────────────────────────────

    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        ui.panel(x, y, w, h, BG);
        ui.region(focus + ".panel", x, y, w, h, Ui.CURSOR_ARROW, null);
        if (!autoStarted && pinned == null) {
            autoStarted = true;
            if (app.terminals.sessions().isEmpty() && app.terminals.refusal() == null) {
                measure(w, h);
                openNew();
            }
        }
        Terminals.Session s = active();

        Render2D.fillRoundEach(gpu, x, y, w, HEADER, 12, 12, 0, 0, Ui.PANEL);
        float right = drawActions(x, y, w);
        drawTabs(x, y, right);
        ui.hairline(x, y + HEADER, x + w, Ui.HAIRLINE);

        float bodyY = y + HEADER + 1, bodyH = h - HEADER - 1;
        measure(w, h);
        if (s == null) {
            drawEmpty(x, bodyY, w, bodyH);
            return;
        }
        applySize();
        float gridH = bodyH - PAD_Y * 2 - (s.running() ? 0 : EXITED);
        gridX = x + PAD_X;
        gridY = bodyY + PAD_Y;
        ui.region(focus, x, bodyY, w, Math.max(0, gridH + PAD_Y), Ui.CURSOR_TEXT, null);
        drawGrid(s, x, bodyY, w, gridH + PAD_Y * 2);
        if (!s.running()) drawExited(s, x, y + h - EXITED, w);
    }

    /** The grid size that fits the panel; a change applies once it has settled for a moment (a window drag). */
    private void measure(float w, float h) {
        GpuContext gpu = app.gpu;
        if (atlas == null) atlas = new MonoAtlas(gpu);
        atlas.ensure(FONT);
        float scale = gpu.pixelScale();
        cellW = atlas.advance / scale;
        cellH = Math.max(1, Math.round(LINE * scale)) / scale;
        Terminals.Session s = activeId == null ? null : app.terminals.get(activeId);
        float gridW = w - PAD_X * 2 - 8, gridH = h - HEADER - 1 - PAD_Y * 2 - (s != null && !s.running() ? EXITED : 0);
        int cols = TerminalEmulator.clampCols((int) Math.floor(gridW / cellW)), rows = TerminalEmulator.clampRows((int) Math.floor(gridH / cellH));
        if (cols != wantCols || rows != wantRows) {
            boolean first = wantCols == 0;
            wantCols = cols;
            wantRows = rows;
            sizeChangedAt = first || app.ui.instant ? 0 : app.ui.time;
        }
    }

    private void applySize() {
        Ui ui = app.ui;
        if (sizeChangedAt < 0) return;
        if (!ui.instant && ui.time - sizeChangedAt < RESIZE_SETTLE) { ui.wake(sizeChangedAt + RESIZE_SETTLE); return; }
        sizeChangedAt = -1;
        if (pinned != null) {
            Terminals.Session s = app.terminals.get(pinned);
            if (s != null) s.want(owner, wantCols, wantRows);
            return;
        }
        // Every session hears the desktop's size; it applies to those the desktop owns.
        for (Terminals.Session s : app.terminals.sessions()) s.want(owner, wantCols, wantRows);
    }

    // ── Header ────────────────────────────────────────────────────────────

    /**
     * The CLI's own commands, as a menu. Each one is TYPED INTO THE TERMINAL exactly as you would type
     * it — there is no second channel and no wrapper protocol, so what runs is Claude Code's own
     * command doing its own thing, and anything it opens (the model picker, the context view, a plan)
     * appears where it always does. That is the whole design of the wrapper: it presses the keys.
     */
    private static final String[][] COMMANDS = {
            {"/model", "Model…", "Which model this session uses"},
            {"/context", "Context", "How full the context window is"},
            {"/cost", "Cost", "What this conversation has cost"},
            {"/compact", "Compact", "Summarise the conversation and free the context"},
            {"/clear", "Clear", "Start over, keeping the session"},
            {"/status", "Status", "Version, account, model, tools"},
            {"/memory", "Memory…", "Edit the CLAUDE.md files this session loads"},
            {"/agents", "Subagents…", "The agents this session can hand work to"},
            {"/mcp", "MCP servers", "What is connected"},
            {"/config", "Config…", "Claude Code's own settings"},
            {"/help", "Help", "Everything the CLI can do"},
    };

    /** Types a line into the shell and presses Enter, the way a hand would. */
    private void sendCommand(String text) {
        Terminals.Session s = active();
        if (s == null || !s.running()) return;
        s.type(owner, text);
        s.key(owner, "enter", false, false, false);
        activityAt = app.ui == null ? 0 : app.ui.time;
        if (app.ui != null) app.ui.focus(focus);
    }

    /** A key the CLI itself binds — Esc to interrupt, Shift+Tab to cycle the permission mode. */
    private void sendKey(String name, boolean shift) {
        Terminals.Session s = active();
        if (s == null || !s.running()) return;
        s.key(owner, name, false, false, shift);
        activityAt = app.ui == null ? 0 : app.ui.time;
        if (app.ui != null) app.ui.focus(focus);
    }

    private void commandMenu(float x, float y) {
        List<Overlays.Item> items = new ArrayList<>();
        boolean live = active() != null && active().running();
        for (String[] c : COMMANDS) {
            String cmd = c[0], label = c[1], hint = c[2];
            items.add(Overlays.Item.of("square-terminal", label + "\t" + cmd, () -> sendCommand(cmd))
                    .disabledWhen(live ? null : "This session isn't running."));
            if (hint != null) app.ui.tooltip("terminal.cmd." + cmd, hint);
        }
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.of("log-out", "Exit the CLI\t/exit", () -> sendCommand("/exit"))
                .disabledWhen(live ? null : "This session isn't running."));
        app.overlays.menu(x, y, items);
    }

    private float drawActions(float x, float y, float w) {
        Ui ui = app.ui;
        float right = x + w - 10, cy = y + HEADER / 2;
        if (pinned != null) {
            // THE WRAPPER. Claude Code's own menus, as buttons: a resume picker that reads the CLI's own
            // store, the commands it has, the keys it binds. Every one of them is typed into the terminal
            // below, so nothing here is a second implementation of anything — it is the same session
            // doing the same thing, with somewhere to click. Settings turns it off for the bare screen.
            boolean chrome = app.sessionChrome;
            boolean live = active() != null && active().running();
            String pinnedId = pinnedSession;
            right -= 24;
            ui.iconButton(focus + ".restart", "refresh-cw", right, cy - 12, 24, 14, "Run the command again", pinnedRestart);
            if (pinnedId != null) {
                right -= 28;
                ui.iconButton(focus + ".chat", "message-square", right, cy - 12, 24, 14,
                        "Show this session as a chat — same conversation", () -> app.toggleSessionView(pinnedId));
            }
            if (!chrome) return right - 8;
            String session = pinnedSession;
            float menuY = cy + 16;
            right -= 28;
            float bMenu = right;
            ui.iconButton(focus + ".menu", "settings", bMenu, cy - 12, 24, 14, "This session: name, folder, command",
                    session == null ? null : () -> app.sessionMenu(session, bMenu, menuY));
            right -= 28;
            float bCmd = right;
            ui.iconButton(focus + ".commands", "square-terminal", bCmd, cy - 12, 24, 14, "Claude Code's own commands",
                    () -> commandMenu(bCmd, menuY));
            right -= 28;
            float bRes = right;
            ui.iconButton(focus + ".resume", "history", bRes, cy - 12, 24, 14, "Continue a conversation this folder already has",
                    session == null ? null : () -> app.resumeMenu(session, bRes, menuY));
            right -= 28;
            ui.iconButton(focus + ".plan", "workflow", right, cy - 12, 24, 14,
                    "Cycle the permission mode — plan, accept edits, bypass\tShift Tab",
                    live ? () -> sendKey("tab", true) : null, false, live ? Ui.TEXT_2 : Ui.TEXT_4);
            right -= 28;
            ui.iconButton(focus + ".interrupt", "square", right, cy - 12, 24, 14, "Interrupt what it is doing\tEsc",
                    live ? () -> sendKey("escape", false) : null, false, live ? Ui.TEXT_2 : Ui.TEXT_4);
            return right - 8;
        }
        right -= 24;
        ui.iconButton("terminal.live", "activity", right, cy - 12, 24, 14, "Back to Live\tAlt+F12", app::toggleTerminal);
        right -= 28;
        boolean canOpen = app.terminals.refusal() == null;
        ui.iconButton("terminal.new", "plus", right, cy - 12, 24, 15, canOpen ? "New terminal" : app.terminals.refusal(), canOpen ? this::openNew : null, false, canOpen ? Ui.TEXT_2 : Ui.TEXT_4);
        return right - 8;
    }

    private void drawTabs(float x, float y, float right) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float cy = y + HEADER / 2;
        if (pinned != null) {
            float tx = x + 14;
            String name = gpu.ellipsize(pinnedTitle, Math.max(40, (right - tx) * .4f), Ui.TITLE_SIZE, GpuContext.MEDIUM);
            gpu.textMid(name, tx, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);
            Terminals.Session s = app.terminals.get(pinned);
            if (s == null) return;
            float sx = tx + gpu.textWidth(name, Ui.TITLE_SIZE, GpuContext.MEDIUM) + 10;
            // What it is doing, in the CLI's own words, or where it runs when it is waiting for you.
            String doing = pinnedSession == null ? null : app.doing(pinnedSession);
            String where = doing != null ? doing : s.cwd() + (s.running() ? "" : " · stopped");
            int colour = doing != null ? Ui.BLUE : Ui.TEXT_3;
            gpu.textMid(gpu.ellipsize(where, Math.max(0, right - sx), 11, GpuContext.REGULAR), sx, cy, 11, colour, GpuContext.REGULAR);
            return;
        }
        gpu.textMid("Terminal", x + 14, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);
        List<Terminals.Session> sessions = app.terminals.sessions();
        if (sessions.isEmpty()) return;
        float tx = x + 14 + gpu.textWidth("Terminal", Ui.TITLE_SIZE, GpuContext.MEDIUM) + 12;
        int n = sessions.size();
        float room = right - tx;
        float natural = Math.min(220, Math.max(90, room / n - 2));
        String[] labels = new String[n];
        float[] tabX = new float[n], tabW = new float[n];
        float cursor = tx;
        int activeIndex = -1;
        for (int i = 0; i < n; i++) {
            Terminals.Session s = sessions.get(i);
            String title = s.title();
            labels[i] = gpu.ellipsize(title, natural - 20 - 18, 11.5f, GpuContext.MEDIUM);
            tabX[i] = cursor;
            tabW[i] = gpu.textWidth(labels[i], 11.5f, GpuContext.MEDIUM) + 20 + 18;
            cursor += tabW[i] + 2;
            if (s.id.equals(activeId)) activeIndex = i;
        }
        gpu.clip(tx, y, Math.max(0, room), HEADER);
        if (activeIndex >= 0) {
            float plateX = ui.ease("terminal.tab.x", tabX[activeIndex], 20), plateW = ui.ease("terminal.tab.w", tabW[activeIndex], 20);
            Render2D.fillRound(gpu, plateX, cy - 11, plateW, 22, 7, 0xff242424);
        }
        for (int i = 0; i < n; i++) {
            Terminals.Session s = sessions.get(i);
            String id = "terminal.tab." + s.id, closeId = "terminal.close." + s.id;
            boolean on = i == activeIndex;
            ui.region(id, tabX[i], cy - 12, tabW[i], 24, Ui.CURSOR_HAND, () -> select(s.id));
            float hoverT = ui.ease("hover." + id, (ui.hover(id) || ui.hover(closeId)) && !on);
            if (hoverT > .01f) Render2D.fillRound(gpu, tabX[i], cy - 11, tabW[i], 22, 7, Ui.alpha(0xff1c1c1c, hoverT));
            int colour = on ? Ui.TEXT : Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT);
            if (!s.running()) colour = Ui.mix(colour, Ui.TEXT_4, .5f);
            gpu.textMid(labels[i], tabX[i] + 10, cy, 11.5f, colour, GpuContext.MEDIUM);
            float bx = tabX[i] + tabW[i] - 4 - 16, by = cy - 8;
            ui.region(closeId, bx, by, 16, 16, Ui.CURSOR_HAND, () -> close(s));
            float closeHover = ui.ease("hover." + closeId, ui.hover(closeId));
            float shown = ui.ease("terminal.closeT." + s.id, on || ui.hover(id) || ui.hover(closeId));
            if (closeHover > .01f) Render2D.fillRound(gpu, bx, by, 16, 16, 5, Ui.alpha(0xff333333, closeHover));
            if (shown > .01f) app.icons.draw("ui/x", bx + 3, by + 3, 10, Ui.alpha(Ui.mix(Ui.TEXT_3, Ui.TEXT, closeHover), shown));
            ui.tooltip(id, s.title() + "\t" + s.cwd());
        }
        gpu.unclip();
    }

    // ── Grid ──────────────────────────────────────────────────────────────

    private void drawGrid(Terminals.Session s, float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float scale = gpu.pixelScale();
        long changes = s.changes();
        if (changes != seenChanges) {
            seenChanges = changes;
            activityAt = ui.time;
        }
        // Resolve the theme's colours before drawing raw: the grid's colours are exact, not remapped greys.
        Palette.Theme theme = Palette.current();
        int[] ansi = Palette.terminal(theme);
        int defaultFg = GpuContext.themed(Ui.TEXT) & 0xffffff, defaultBg = GpuContext.themed(BG) & 0xffffff;
        int selection = GpuContext.themed(0xff2f4a6e) & 0xffffff;
        boolean focused = focus.equals(ui.focus) && app.pacer.focused && !app.overlays.blocking();

        int advPx = atlas.advance, linePx = Math.max(1, Math.round(LINE * scale));
        float originX = Math.round(gpu.deviceX(gridX, 0)), originY = Math.round(gpu.deviceY(0, gridY));
        int baseline = (linePx - atlas.ascent - atlas.descent) / 2 + atlas.ascent;

        gpu.clip(x, y, w, h);
        Palette.raw(true);
        try {
            TerminalEmulator e = s.emu;
            synchronized (e) {
                int rows = e.rows(), cols = e.cols(), back = e.scrollbackSize();
                scrollOffset = e.altScreen() ? 0 : Math.max(0, Math.min(scrollOffset, back));
                long top = e.pushed() - scrollOffset;
                TerminalEmulator.Line[] visible = new TerminalEmulator.Line[rows];
                if (scrollOffset > 0) {
                    TerminalEmulator.Line[] older = e.scrollbackRange(back - scrollOffset, Math.min(back, back - scrollOffset + rows));
                    System.arraycopy(older, 0, visible, 0, older.length);
                    for (int r = older.length; r < rows; r++) visible[r] = e.line(r - older.length);
                } else {
                    for (int r = 0; r < rows; r++) visible[r] = e.line(r);
                }
                long selStart = -1, selEnd = -1;
                int selStartCol = 0, selEndCol = 0;
                if (selected) {
                    boolean forward = anchorLine < headLine || (anchorLine == headLine && anchorCol <= headCol);
                    selStart = forward ? anchorLine : headLine;
                    selStartCol = forward ? anchorCol : headCol;
                    selEnd = forward ? headLine : anchorLine;
                    selEndCol = forward ? headCol : anchorCol;
                }
                for (int r = 0; r < rows; r++) {
                    TerminalEmulator.Line line = visible[r];
                    if (line == null) continue;
                    float rowY = originY + r * linePx;
                    long abs = top + r;
                    int width = Math.min(line.width(), cols);
                    // Backgrounds, merged into runs.
                    int runStart = 0, runColour = -1;
                    for (int c = 0; c <= width; c++) {
                        int colour = -1;
                        if (c < width) {
                            int flags = line.flags[c] & 0xff;
                            int bg = resolve(line.bg[c], false, flags, ansi, defaultFg, defaultBg);
                            if ((flags & TerminalEmulator.INVERSE) != 0) bg = resolve(line.fg[c], true, flags, ansi, defaultFg, defaultBg);
                            colour = bg == defaultBg ? -1 : bg;
                        }
                        if (colour != runColour) {
                            if (runColour != -1) fillCells(runStart, c, rowY, linePx, originX, advPx, runColour, scale);
                            runStart = c;
                            runColour = colour;
                        }
                    }
                    // Selection.
                    if (selected && abs >= selStart && abs <= selEnd) {
                        int from = abs == selStart ? selStartCol : 0, to = abs == selEnd ? selEndCol + 1 : cols;
                        if (to > from) fillCells(from, to, rowY, linePx, originX, advPx, selection, scale);
                    }
                    // Text and lines.
                    for (int c = 0; c < width; c++) {
                        int cp = line.cp[c];
                        int flags = line.flags[c] & 0xff;
                        boolean decorated = (flags & (TerminalEmulator.UNDERLINE | TerminalEmulator.STRIKE)) != 0;
                        if ((cp == 0 || cp == ' ' || cp == TerminalEmulator.WIDE_TAIL) && !decorated) continue;
                        if ((flags & TerminalEmulator.INVISIBLE) != 0) continue;
                        int fg = resolve(line.fg[c], true, flags, ansi, defaultFg, defaultBg);
                        if ((flags & TerminalEmulator.INVERSE) != 0) fg = resolve(line.bg[c], false, flags, ansi, defaultFg, defaultBg);
                        if ((flags & TerminalEmulator.DIM) != 0) fg = Palette.mix(fg, defaultBg, .45f);
                        int argb = 0xff000000 | fg;
                        float cellX = originX + c * advPx;
                        if (cp != 0 && cp != ' ' && cp != TerminalEmulator.WIDE_TAIL) glyph(cp, cellX, rowY + baseline, argb, scale);
                        int span = (flags & TerminalEmulator.WIDE) != 0 ? 2 : 1;
                        int thick = Math.max(1, Math.round(scale));
                        if ((flags & TerminalEmulator.UNDERLINE) != 0)
                            gpu.fill(cellX / scale, (rowY + baseline + thick) / scale, (cellX + span * advPx) / scale, (rowY + baseline + thick * 2) / scale, argb);
                        if ((flags & TerminalEmulator.STRIKE) != 0) {
                            float mid = rowY + baseline - atlas.ascent * .32f;
                            gpu.fill(cellX / scale, Math.round(mid) / scale, (cellX + span * advPx) / scale, (Math.round(mid) + thick) / scale, argb);
                        }
                    }
                }
                // Cursor: a block over its cell, blinking for a while after something happened, dimmer without focus.
                if (scrollOffset == 0 && e.cursorVisible()) {
                    int cx = e.cursorX(), cyRow = e.cursorY();
                    TerminalEmulator.Line line = e.line(cyRow);
                    double since = ui.time - activityAt;
                    boolean on = !focused || ui.instant || since > BLINK_FOR || ((long) (since / .53)) % 2 == 0;
                    if (focused && !ui.instant && since <= BLINK_FOR) ui.wake(activityAt + (Math.floor(since / .53) + 1) * .53);
                    if (on) {
                        int flags = cx < line.width() ? line.flags[cx] & 0xff : 0;
                        int span = (flags & TerminalEmulator.WIDE) != 0 ? 2 : 1;
                        int block = focused ? defaultFg : Palette.mix(defaultFg, defaultBg, .6f);
                        float cellX = originX + cx * advPx, rowY = originY + cyRow * linePx;
                        fillCells(cx, cx + span, rowY, linePx, originX, advPx, block, scale);
                        int cp = cx < line.width() ? line.cp[cx] : 0;
                        if (cp != 0 && cp != ' ' && cp != TerminalEmulator.WIDE_TAIL) glyph(cp, cellX, rowY + baseline, 0xff000000 | defaultBg, scale);
                    }
                }
                // Scrollback position: a thin thumb while scrolled back.
                if (scrollOffset > 0 && back > 0) {
                    float trackH = h - 12, total = back + rows;
                    float thumbH = Math.max(18, trackH * rows / total), thumbY = y + 6 + (trackH - thumbH) * (back - scrollOffset) / Math.max(1f, back);
                    Render2D.fillRound(gpu, x + w - 7, thumbY, 3, thumbH, 1.5f, 0xff000000 | Palette.mix(defaultBg, defaultFg, .35f));
                }
            }
        } finally {
            Palette.raw(false);
            gpu.unclip();
        }
        if (atlas.wantsRebuild()) ui.animating = true;
        if (scrollOffset > 0) drawJumpPill(x, y, w, h);
    }

    private void fillCells(int from, int to, float rowY, int linePx, float originX, int advPx, int rgb, float scale) {
        app.gpu.fill((originX + from * advPx) / scale, rowY / scale, (originX + to * advPx) / scale, (rowY + linePx) / scale, 0xff000000 | rgb);
    }

    private void glyph(int cp, float x, float baseline, int argb, float scale) {
        if (cp < 0x10000 && !Character.isSurrogate((char) cp) && atlas.glyph((char) cp, x, baseline, argb)) return;
        app.gpu.textBaseline(new String(Character.toChars(cp)), x / scale, baseline / scale, FONT, argb, GpuContext.MONO);
    }

    /** A cell colour as 0xRRGGBB: defaults, the 16 theme colours (bold brightens 0–7), the 256-colour cube or truecolor. */
    static int resolve(int colour, boolean foreground, int flags, int[] ansi, int defaultFg, int defaultBg) {
        if (colour == TerminalEmulator.FG_DEFAULT) return foreground ? defaultFg : defaultBg;
        if (colour >= TerminalEmulator.TRUECOLOR) return colour & 0xffffff;
        if (foreground && colour < 8 && (flags & TerminalEmulator.BOLD) != 0) colour += 8;
        return Palette.xterm256(colour, ansi);
    }

    private void drawJumpPill(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String label = "Back to the prompt";
        float pw = gpu.textWidth(label, 11, GpuContext.MEDIUM) + 24, ph = 24, px = x + (w - pw) / 2, py = y + h - ph - 8;
        String id = "terminal.jump";
        ui.region(id, px, py, pw, ph, Ui.CURSOR_HAND, () -> { scrollOffset = 0; ui.focus(focus); });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, px, py, pw, ph, 6, Ui.mix(0xff2e2e2e, 0xff383838, hoverT));
        gpu.textMid(label, px + 12, py + ph / 2, 11, Ui.TEXT, GpuContext.MEDIUM);
    }

    private void drawEmpty(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String refusal = app.terminals.refusal();
        if (pinned != null || pinnedRestart != null) {
            String note = refusal != null ? refusal : "This session isn't running";
            float ny = y + Math.max(24, h / 2 - 18);
            String line = gpu.ellipsize(note, w - 48, 12, GpuContext.REGULAR);
            gpu.textMid(line, x + (w - gpu.textWidth(line, 12, GpuContext.REGULAR)) / 2, ny, 12, Ui.TEXT_3, GpuContext.REGULAR);
            if (refusal == null && pinnedRestart != null) {
                float bw = gpu.textWidth("Start Claude", 12, GpuContext.MEDIUM) + 28;
                ui.button(focus + ".empty.start", "Start Claude", x + (w - bw) / 2, ny + 18, bw, 30, false, true, pinnedRestart);
            }
            return;
        }
        String text = refusal != null ? refusal : "No terminals open";
        float cy = y + Math.max(24, h / 2 - 18);
        String shown = gpu.ellipsize(text, w - 48, 12, GpuContext.REGULAR);
        gpu.textMid(shown, x + (w - gpu.textWidth(shown, 12, GpuContext.REGULAR)) / 2, cy, 12, Ui.TEXT_3, GpuContext.REGULAR);
        if (refusal == null) {
            float bw = gpu.textWidth("New terminal", 12, GpuContext.MEDIUM) + 28;
            ui.button("terminal.empty.new", "New terminal", x + (w - bw) / 2, cy + 18, bw, 30, false, true, this::openNew);
            String note = "Terminals keep running when Pointbridge quits, and come back next time.";
            String line = gpu.ellipsize(note, w - 48, 11, GpuContext.REGULAR);
            gpu.textMid(line, x + (w - gpu.textWidth(line, 11, GpuContext.REGULAR)) / 2, cy + 18 + 30 + 18, 11, Ui.TEXT_4, GpuContext.REGULAR);
        }
    }

    private void drawExited(Terminals.Session s, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        Integer code = s.exit();
        String text = code == null ? "The shell was stopped by a signal" : code == 0 ? "The shell exited" : "The shell exited with status " + code;
        float cy = y + EXITED / 2;
        gpu.fill(x, y, x + w, y + EXITED, 0xff181818);
        float closeW = gpu.textWidth("Close", 12, GpuContext.MEDIUM) + 24, restartW = gpu.textWidth("Restart", 12, GpuContext.MEDIUM) + 24;
        float bx = x + w - 12 - restartW;
        if (pinned == null) {
            bx = x + w - 12 - closeW;
            ui.button("terminal.exited.close", "Close", bx, cy - 13, closeW, 26, false, true, () -> close(s));
            bx -= 6 + restartW;
        }
        ui.button(focus + ".exited.restart", "Restart", bx, cy - 13, restartW, 26, true, true,
                pinned != null ? pinnedRestart : () -> restart(s));
        gpu.textMid(gpu.ellipsize(text, bx - x - 24, 12, GpuContext.REGULAR), x + 14, cy, 12, code != null && code == 0 ? Ui.TEXT_2 : Ui.mix(Ui.AMBER, Ui.TEXT, .35f), GpuContext.REGULAR);
    }

    // ── Input ─────────────────────────────────────────────────────────────

    /** A key while the grid has focus; true when the terminal took it (printable keys arrive through {@link #character}). */
    boolean key(int key, int mods) {
        Terminals.Session s = active();
        if (s == null) return false;
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0, alt = (mods & GLFW_MOD_ALT) != 0, shift = (mods & GLFW_MOD_SHIFT) != 0;
        if (alt && key == GLFW_KEY_F12) return false;
        if (ctrl && shift && key == GLFW_KEY_C) { copy(); return true; }
        if (ctrl && shift && key == GLFW_KEY_V) { paste(); return true; }
        if (!s.running()) {
            if (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER) restart(s);
            return true;
        }
        boolean alt0;
        synchronized (s.emu) { alt0 = s.emu.altScreen(); }
        if (shift && !ctrl && !alt && !alt0 && (key == GLFW_KEY_PAGE_UP || key == GLFW_KEY_PAGE_DOWN)) {
            scrollOffset = Math.max(0, scrollOffset + (key == GLFW_KEY_PAGE_UP ? 1 : -1) * Math.max(1, wantRows - 1));
            return true;
        }
        String name = switch (key) {
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> "enter";
            case GLFW_KEY_TAB -> "tab";
            case GLFW_KEY_BACKSPACE -> "backspace";
            case GLFW_KEY_ESCAPE -> "escape";
            case GLFW_KEY_UP -> "up";
            case GLFW_KEY_DOWN -> "down";
            case GLFW_KEY_LEFT -> "left";
            case GLFW_KEY_RIGHT -> "right";
            case GLFW_KEY_HOME -> "home";
            case GLFW_KEY_END -> "end";
            case GLFW_KEY_PAGE_UP -> "pageup";
            case GLFW_KEY_PAGE_DOWN -> "pagedown";
            case GLFW_KEY_INSERT -> "insert";
            case GLFW_KEY_DELETE -> "delete";
            default -> key >= GLFW_KEY_F1 && key <= GLFW_KEY_F12 ? "f" + (key - GLFW_KEY_F1 + 1) : null;
        };
        if (name != null) {
            typed();
            s.key(owner, name, ctrl, alt, shift);
            return true;
        }
        if (ctrl || alt) {
            // GLFW sends no character for Ctrl or Alt combinations: encode them from the key.
            String ch = printable(key);
            if (ch != null) {
                typed();
                s.key(owner, ch, ctrl, alt, shift);
            }
        }
        return true;
    }

    /** The US-layout character of a printable key, or null. */
    private static String printable(int key) {
        if (key >= GLFW_KEY_A && key <= GLFW_KEY_Z) return String.valueOf((char) ('a' + key - GLFW_KEY_A));
        if (key >= GLFW_KEY_0 && key <= GLFW_KEY_9) return String.valueOf((char) ('0' + key - GLFW_KEY_0));
        return switch (key) {
            case GLFW_KEY_SPACE -> "space";
            case GLFW_KEY_LEFT_BRACKET -> "[";
            case GLFW_KEY_RIGHT_BRACKET -> "]";
            case GLFW_KEY_BACKSLASH -> "\\";
            case GLFW_KEY_SLASH -> "/";
            case GLFW_KEY_MINUS -> "-";
            case GLFW_KEY_EQUAL -> "=";
            case GLFW_KEY_SEMICOLON -> ";";
            case GLFW_KEY_APOSTROPHE -> "'";
            case GLFW_KEY_COMMA -> ",";
            case GLFW_KEY_PERIOD -> ".";
            case GLFW_KEY_GRAVE_ACCENT -> "`";
            default -> null;
        };
    }

    void character(int codepoint) {
        Terminals.Session s = active();
        if (s == null || !s.running()) return;
        typed();
        s.type(owner, new String(Character.toChars(codepoint)));
    }

    private void typed() {
        scrollOffset = 0;
        activityAt = app.ui.time;
    }

    void scroll(double dy) {
        Terminals.Session s = active();
        if (s == null) return;
        wheel += dy;
        int steps = (int) wheel;
        if (steps == 0) return;
        wheel -= steps;
        int mouse;
        boolean alt;
        synchronized (s.emu) {
            mouse = s.emu.mouseMode();
            alt = s.emu.altScreen();
        }
        if (mouse != 0 && s.running()) {
            int[] cell = cellAt(app.ui.mx, app.ui.my, s);
            for (int i = 0; i < Math.abs(steps); i++) {
                byte[] bytes;
                synchronized (s.emu) { bytes = s.emu.encodeWheel(steps > 0, cell[0], cell[1]); }
                s.write(bytes);
            }
        } else if (alt && s.running()) {
            // Without mouse reporting, the wheel over a full-screen program moves its cursor, as xterm's alternateScroll does.
            for (int i = 0; i < Math.abs(steps) * 3; i++) s.key(owner, steps > 0 ? "up" : "down", false, false, false);
        } else {
            scrollOffset = Math.max(0, scrollOffset + steps * 3);
        }
    }

    /** {col, row} of the screen cell under a point, clamped to the grid. */
    private int[] cellAt(float mx, float my, Terminals.Session s) {
        int cols, rows;
        synchronized (s.emu) { cols = s.emu.cols(); rows = s.emu.rows(); }
        int col = (int) Math.floor((mx - gridX) / cellW), row = (int) Math.floor((my - gridY) / cellH);
        return new int[]{Math.max(0, Math.min(cols - 1, col)), Math.max(0, Math.min(rows - 1, row))};
    }

    private long absoluteRow(Terminals.Session s, int row) {
        synchronized (s.emu) { return s.emu.pushed() - scrollOffset + row; }
    }

    /** A left press on the grid: focus, and start a selection (a double click selects a word). */
    void press(int mods) {
        Terminals.Session s = active();
        app.ui.focus(focus);
        if (s == null) return;
        int[] cell = cellAt(app.ui.mx, app.ui.my, s);
        long line = absoluteRow(s, cell[1]);
        double now = app.ui.time;
        if (now - lastPressAt < .35 && line == lastPressLine && cell[0] == lastPressCol) {
            selectWord(s, line, cell[0]);
            lastPressAt = -1;
            selecting = false;
            return;
        }
        lastPressAt = now;
        lastPressLine = line;
        lastPressCol = cell[0];
        anchorLine = headLine = line;
        anchorCol = headCol = cell[0];
        selecting = true;
        selected = false;
    }

    void drag() {
        Terminals.Session s = active();
        if (!selecting || s == null) return;
        int[] cell = cellAt(app.ui.mx, app.ui.my, s);
        headLine = absoluteRow(s, cell[1]);
        headCol = cell[0];
        selected = headLine != anchorLine || headCol != anchorCol;
    }

    void release() { selecting = false; }

    private void clearSelection() {
        selected = selecting = false;
        anchorLine = headLine = -1;
    }

    private void selectWord(Terminals.Session s, long lineNumber, int col) {
        synchronized (s.emu) {
            TerminalEmulator.Line line = s.emu.absolute(lineNumber);
            if (line == null) return;
            int from = col, to = col;
            while (from > 0 && word(line, from - 1)) from--;
            while (to < line.width() - 1 && word(line, to + 1)) to++;
            if (!word(line, col)) return;
            anchorLine = headLine = lineNumber;
            anchorCol = from;
            headCol = to;
            selected = true;
        }
    }

    private static boolean word(TerminalEmulator.Line line, int c) {
        if (c < 0 || c >= line.width()) return false;
        int cp = line.cp[c];
        return cp != 0 && cp != ' ' && (Character.isLetterOrDigit(cp) || "-_./~:@%+=#".indexOf(cp) >= 0 || cp == TerminalEmulator.WIDE_TAIL);
    }

    /** The selected text; rows the program wrapped join without a newline. */
    String selectionText() {
        Terminals.Session s = active();
        if (s == null || !selected) return null;
        boolean forward = anchorLine < headLine || (anchorLine == headLine && anchorCol <= headCol);
        long start = forward ? anchorLine : headLine, end = forward ? headLine : anchorLine;
        int startCol = forward ? anchorCol : headCol, endCol = forward ? headCol : anchorCol;
        StringBuilder out = new StringBuilder();
        synchronized (s.emu) {
            for (long n = start; n <= end; n++) {
                TerminalEmulator.Line line = s.emu.absolute(n);
                if (line == null) continue;
                int from = n == start ? startCol : 0, to = n == end ? endCol + 1 : Math.max(line.width(), s.emu.cols());
                String text = line.text(from, to);
                boolean joined = line.wrapped && n != end;
                out.append(joined ? text : text.stripTrailing());
                if (!joined && n != end) out.append('\n');
            }
        }
        return out.toString();
    }

    void copy() {
        String text = selectionText();
        if (text == null || text.isEmpty() || app.ui.window == 0) return;
        glfwSetClipboardString(app.ui.window, text);
        app.overlays.toast("Copied " + (text.indexOf('\n') < 0 ? text.length() + " characters" : text.lines().count() + " lines"), Overlays.OK);
    }

    void paste() {
        Terminals.Session s = active();
        if (s == null || !s.running() || app.ui.window == 0) return;
        String text = glfwGetClipboardString(app.ui.window);
        if (text == null || text.isEmpty()) return;
        typed();
        s.paste(owner, text.length() > Terminals.MAX_INPUT ? text.substring(0, Terminals.MAX_INPUT) : text);
    }

    /** Right click on the grid. */
    void contextMenu() {
        Terminals.Session s = active();
        if (s == null) return;
        app.ui.focus(focus);
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("copy", "Copy\tCtrl+Shift+C", this::copy).disabledWhen(selected ? null : "Select text first"));
        items.add(Overlays.Item.of("clipboard-paste", "Paste\tCtrl+Shift+V", this::paste).disabledWhen(s.running() ? null : "The shell has exited"));
        items.add(Overlays.Item.of("eraser", "Clear", () -> clear(s)));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.of("plus", "New terminal", this::openNew).disabledWhen(app.terminals.refusal()));
        items.add(Overlays.Item.danger("x", s.running() ? "Close terminal and end this shell" : "Close terminal", () -> close(s)));
        app.overlays.menu(app.ui.mx, app.ui.my, items);
    }

    /** Clears the screen and scrollback, then asks the shell to draw its prompt again. */
    private void clear(Terminals.Session s) {
        synchronized (s.emu) { s.emu.feed("\u001b[H\u001b[2J\u001b[3J"); }
        clearSelection();
        scrollOffset = 0;
        if (s.running()) s.key(owner, "l", true, false, false);
    }

    // ── Smoke renders ─────────────────────────────────────────────────────

    /** Makes {@code id} the active tab with a selection over {@code chars} cells of screen row {@code row} (smoke renders). */
    void smokeSelect(String id, int row, int fromCol, int toCol) {
        Terminals.Session s = app.terminals.get(id);
        if (s == null) return;
        activeId = id;
        anchorLine = headLine = absoluteRow(s, row);
        anchorCol = fromCol;
        headCol = toCol;
        selected = true;
    }

    void smokeActivate(String id) {
        activeId = id;
        clearSelection();
        autoStarted = true;
    }
}
