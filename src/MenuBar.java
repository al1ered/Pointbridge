import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The menu bar along the top of the window: File, Edit, View, Navigate, Code, Team, Build and Help, flat titles right of
 * the logo. The menus themselves are {@link Overlays} menus (submenus, shortcuts, mnemonics). A row whose shortcut the
 * code editor or the workspace handles runs by pressing that very key, so a shortcut a menu shows is what the key does.
 */
final class MenuBar {
    static final float HEIGHT = 30;
    private static final float TITLE_H = 22, TITLE_PAD = 9, SIZE = 12.5f;

    /**
     * Who handles a row's shortcut: the menu bar itself ({@link #command}), the code editor (the row presses the key into
     * it), the workspace's own key handling (the row presses the key), or nobody (no shortcut).
     */
    enum Via { BAR, CODE, WORKSPACE, NONE }

    /** A row of a menu: '&' marks its mnemonic; a submenu's id ends in '>'; "-" is a separator. */
    record Row(String id, String icon, String label, String shortcut, Via via) {
        boolean separator() { return id.equals("-"); }
        boolean submenu() { return id.endsWith(">"); }
    }

    record Menu(String title, List<Row> rows) {}

    /** A shortcut as the menus spell it ("Ctrl+Shift+K", "Alt+F12", "?") and as GLFW reports it. */
    record Shortcut(String text, int key, int mods) {
        static final int MODS = GLFW_MOD_CONTROL | GLFW_MOD_ALT | GLFW_MOD_SHIFT | GLFW_MOD_SUPER;

        static Shortcut parse(String text) {
            if (text.equals("?")) return new Shortcut(text, GLFW_KEY_SLASH, GLFW_MOD_SHIFT);
            String[] parts = text.split("\\+(?=.)");
            int mods = 0;
            for (int i = 0; i < parts.length - 1; i++) {
                mods |= switch (parts[i]) {
                    case "Ctrl" -> GLFW_MOD_CONTROL;
                    case "Alt" -> GLFW_MOD_ALT;
                    case "Shift" -> GLFW_MOD_SHIFT;
                    case "Super" -> GLFW_MOD_SUPER;
                    default -> throw new IllegalArgumentException("Unknown modifier in " + text);
                };
            }
            String k = parts[parts.length - 1];
            int key;
            if (k.length() == 1 && Character.isLetter(k.charAt(0))) key = GLFW_KEY_A + (Character.toUpperCase(k.charAt(0)) - 'A');
            else if (k.length() == 1 && Character.isDigit(k.charAt(0))) key = GLFW_KEY_0 + (k.charAt(0) - '0');
            else if (k.matches("F([1-9]|1[0-2])")) key = GLFW_KEY_F1 + Integer.parseInt(k.substring(1)) - 1;
            else key = switch (k) {
                case "=" -> GLFW_KEY_EQUAL;
                case "-" -> GLFW_KEY_MINUS;
                case "/" -> GLFW_KEY_SLASH;
                case "Space" -> GLFW_KEY_SPACE;
                case "Tab" -> GLFW_KEY_TAB;
                case "Up" -> GLFW_KEY_UP;
                case "Down" -> GLFW_KEY_DOWN;
                case "PgUp" -> GLFW_KEY_PAGE_UP;
                case "PgDn" -> GLFW_KEY_PAGE_DOWN;
                default -> throw new IllegalArgumentException("Unknown key in " + text);
            };
            return new Shortcut(text, key, mods);
        }

        boolean matches(int key, int mods) { return this.key == key && (mods & MODS) == this.mods; }
    }

    private static Row row(String id, String icon, String label, String shortcut, Via via) { return new Row(id, icon, label, shortcut, via); }
    private static Row row(String id, String icon, String label) { return new Row(id, icon, label, null, Via.NONE); }
    private static final Row SEP = new Row("-", null, null, null, Via.NONE);

    static final List<Menu> MENUS = List.of(
            new Menu("&File", List.of(
                    row("new-file", "file-plus", "&New File…"),
                    row("open-project", "folder-open", "&Open Project…"),
                    row("recent>", "history", "&Recent Projects"),
                    SEP,
                    row("save", "save", "&Save", "Ctrl+S", Via.WORKSPACE),
                    row("save-all", null, "Save A&ll"),
                    row("reload", "refresh-cw", "Reloa&d from Disk"),
                    SEP,
                    row("settings", "settings", "Se&ttings…", "Ctrl+Alt+S", Via.BAR),
                    row("phone", "smartphone", "Connect &Phone…"),
                    row("data-folder", null, "Data &Folder…"),
                    SEP,
                    row("exit", "log-out", "E&xit"))),
            new Menu("&Edit", List.of(
                    row("undo", "undo-2", "&Undo", "Ctrl+Z", Via.CODE),
                    row("redo", "redo-2", "&Redo", "Ctrl+Shift+Z", Via.CODE),
                    SEP,
                    row("cut", "scissors", "Cu&t", "Ctrl+X", Via.CODE),
                    row("copy", "copy", "&Copy", "Ctrl+C", Via.CODE),
                    row("paste", "clipboard-paste", "&Paste", "Ctrl+V", Via.CODE),
                    row("select-all", null, "Select &All", "Ctrl+A", Via.CODE),
                    SEP,
                    row("find", "search", "&Find…", "Ctrl+F", Via.CODE))),
            new Menu("&View", List.of(
                    row("view-team", null, "&Team", "Ctrl+Tab", Via.WORKSPACE),
                    row("view-code", null, "&Code", "Ctrl+Tab", Via.WORKSPACE),
                    row("terminal", "terminal", "Te&rminal", "Alt+F12", Via.BAR),
                    SEP,
                    row("zoom-in", "zoom-in", "Zoom &In", "Ctrl+=", Via.WORKSPACE),
                    row("zoom-out", "zoom-out", "Zoom &Out", "Ctrl+-", Via.WORKSPACE),
                    row("zoom-reset", null, "&Actual Size", "Ctrl+0", Via.WORKSPACE),
                    row("fit", "scan", "&Fit Team", "F", Via.WORKSPACE),
                    SEP,
                    row("theme>", null, "T&heme"),
                    row("frame-rate>", null, "Frame Rat&e"),
                    row("reduced-motion", "sparkles", "Reduced &Motion"))),
            new Menu("&Navigate", List.of(
                    row("go-to-line", null, "&Go to Line…", "Ctrl+G", Via.CODE),
                    SEP,
                    row("next-tab", null, "&Next Tab", "Ctrl+PgDn", Via.CODE),
                    row("previous-tab", null, "&Previous Tab", "Ctrl+PgUp", Via.CODE),
                    row("close-tab", "x", "&Close Tab", "Ctrl+W", Via.CODE),
                    SEP,
                    row("reveal", "folder-open", "&Reveal in Project Tree"))),
            new Menu("&Code", List.of(
                    row("complete", null, "&Complete Code", "Ctrl+Space", Via.CODE),
                    SEP,
                    row("comment", null, "Comment &Line", "Ctrl+/", Via.CODE),
                    row("duplicate", "copy-plus", "&Duplicate Lines", "Ctrl+D", Via.CODE),
                    row("delete-lines", "trash-2", "Delete Li&nes", "Ctrl+Shift+K", Via.CODE),
                    row("move-up", null, "Move Line &Up", "Alt+Up", Via.CODE),
                    row("move-down", null, "Move Line Do&wn", "Alt+Down", Via.CODE),
                    SEP,
                    row("ask>", "message-square", "&Ask an Agent"),
                    row("copy-reference", "file-code", "Copy &Reference"))),
            new Menu("&Team", List.of(
                    row("add-agent", "user-plus", "&Add Agent"),
                    row("group", "layers", "New &Bubble from Selection", "G", Via.WORKSPACE),
                    SEP,
                    row("save-team", "save", "&Save Team"),
                    row("budget", "activity", "B&udget Mode"),
                    row("effort-difficulty", "arrow-up-down", "&Effort from Difficulty"),
                    row("stop-run", "square", "S&top Everything"),
                    SEP,
                    row("save-template", "bookmark-plus", "Save &Layout as Template…"),
                    row("templates>", "layout-template", "Te&mplates"))),
            new Menu("&Build", List.of(
                    row("build", "hammer", "&Build", "Ctrl+B", Via.WORKSPACE),
                    row("run-command", "play", "Run &Command…"),
                    row("stop-build", "square", "&Stop Build"),
                    SEP,
                    row("configs>", null, "Con&figurations"),
                    row("build-output", null, "Show Build &Output"))),
            new Menu("&Help", List.of(
                    row("shortcuts", "keyboard", "&Keyboard Shortcuts", "?", Via.WORKSPACE),
                    row("docs", "file-text", "&Documentation"))));

    /** Rows that act on whatever has the keyboard: a text field, the code editor or the team canvas. */
    private static final Set<String> EDIT_ROWS = Set.of("undo", "redo", "cut", "copy", "paste", "select-all");

    /** The menu-bar command a key runs wherever the keyboard is (Settings, Terminal), or null. */
    static String command(int key, int mods) {
        for (Menu m : MENUS)
            for (Row r : m.rows())
                if (r.via() == Via.BAR && Shortcut.parse(r.shortcut()).matches(key, mods)) return r.id();
        return null;
    }

    /** The index of the menu whose title marks {@code letter} (upper case), or -1. Titles as this project's mode shows them. */
    int menuFor(char letter) {
        for (int i = 0; i < MENUS.size(); i++) if (Overlays.mnemonic(title(i)) == letter) return i;
        return -1;
    }

    /** The same by the fixed titles, for code (and tests) with no project in hand. */
    static int menuForMnemonic(char letter) {
        for (int i = 0; i < MENUS.size(); i++) if (Overlays.mnemonic(MENUS.get(i).title()) == letter) return i;
        return -1;
    }

    /** Claude mode has no team, so that menu is the project's sessions instead. */
    private static final Menu CLAUDE_MENU = new Menu("&Sessions", List.of(
            row("new-session", "plus", "&New Session…"),
            row("resume-session", "history", "&Continue a Conversation…"),
            row("session-settings", "settings", "Session &Settings…"),
            SEP,
            row("closed-sessions", "box", "C&losed Sessions…"),
            SEP,
            row("save-team", "save", "&Save Sessions"),
            row("stop-run", "square", "S&top Everything")));

    /** The menu at {@code index} as it applies to this project's mode. */
    private Menu menu(int index) {
        return app.claudeMode() && "&Team".equals(MENUS.get(index).title()) ? CLAUDE_MENU : MENUS.get(index);
    }

    private String title(int index) { return menu(index).title(); }

    private final GpuWorkspace app;
    private final float[] titleX = new float[MENUS.size()], titleW = new float[MENUS.size()];
    private float titleY;
    /** Where the pointer was when a menu opened: until it moves, resting over another title doesn't switch to it. */
    private float openedAtX = Float.NaN, openedAtY = Float.NaN;

    MenuBar(GpuWorkspace app) { this.app = app; }

    // ── Drawing ───────────────────────────────────────────────────────────

    /** Draws the titles from {@code x} along the top strip. */
    void draw(float x) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        int open = app.overlays.barMenuOpen();
        boolean moved = Float.isNaN(openedAtX) || ui.mx != openedAtX || ui.my != openedAtY;
        titleY = (HEIGHT - TITLE_H) / 2;
        float tx = x;
        for (int i = 0; i < MENUS.size(); i++) {
            String label = Overlays.plainLabel(title(i));
            titleX[i] = tx;
            titleW[i] = gpu.textWidth(label, SIZE, GpuContext.REGULAR) + TITLE_PAD * 2;
            tx += titleW[i] + 1;
        }
        // Sliding along the bar while a menu is open switches to the title under the pointer.
        if (open >= 0 && moved) {
            for (int i = 0; i < MENUS.size(); i++) if (i != open && ui.hover("menubar." + i)) { open(i, false); open = i; break; }
        }
        boolean underline = altHeld() || (open >= 0 && app.overlays.menuMnemonicsShown());
        for (int i = 0; i < MENUS.size(); i++) {
            String id = "menubar." + i, title = title(i);
            boolean on = i == open;
            float hoverT = ui.ease("hover." + id, open < 0 && ui.hover(id));
            if (on) Render2D.fillRound(gpu, titleX[i], titleY, titleW[i], TITLE_H, 6, 0xff262626);
            else if (hoverT > .01f) Render2D.fillRound(gpu, titleX[i], titleY, titleW[i], TITLE_H, 6, Ui.alpha(0xff1c1c1c, hoverT));
            int colour = on ? Ui.TEXT : Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT);
            float cy = titleY + TITLE_H / 2;
            gpu.textMid(Overlays.plainLabel(title), titleX[i] + TITLE_PAD, cy, SIZE, colour, GpuContext.REGULAR);
            if (underline) Overlays.underlineMnemonic(gpu, title, titleX[i] + TITLE_PAD, cy, SIZE, GpuContext.REGULAR, colour);
        }
        titleRegions();
    }

    /** The titles' hit regions. Overlays registers them again above an open menu's blocker, so they stay live. */
    void titleRegions() {
        for (int i = 0; i < MENUS.size(); i++) {
            int index = i;
            app.ui.region("menubar." + i, titleX[i], titleY, titleW[i], TITLE_H, Ui.CURSOR_HAND, null, () -> {
                if (app.overlays.barMenuOpen() == index) app.overlays.closeMenu();
                else open(index, false);
            });
        }
    }

    /** Whether Alt (the left one: AltGr types characters) is held, which underlines the mnemonics. */
    boolean altHeld() {
        return app.window != 0 && glfwGetKey(app.window, GLFW_KEY_LEFT_ALT) == GLFW_PRESS;
    }

    // ── Opening menus ─────────────────────────────────────────────────────

    /** Opens menu {@code index} under its title; from the keyboard its first row is highlighted and mnemonics underlined. */
    void open(int index, boolean keyboard) {
        openedAtX = app.ui.mx;
        openedAtY = app.ui.my;
        app.overlays.barMenu(index, titleX[index], titleY + TITLE_H + 3, items(index), keyboard);
    }

    /** Left and Right in an open menu: the neighbouring menu, opened as from the keyboard. */
    void step(int direction) {
        int open = app.overlays.barMenuOpen();
        if (open >= 0) open(Math.floorMod(open + direction, MENUS.size()), true);
    }

    /** Alt and a title's letter while a menu is open. */
    boolean openByMnemonic(char letter) {
        int index = menuFor(letter);
        if (index < 0) return false;
        open(index, true);
        return true;
    }

    /**
     * Keys the menu bar takes before the rest of the workspace (after dialogs and open menus): its own shortcuts, F10 for
     * the first menu and Alt with a title's letter. Returns whether it used the key.
     */
    boolean key(int key, int mods) {
        String command = command(key, mods);
        if (command != null) { run(command); return true; }
        int plain = mods & Shortcut.MODS;
        if (key == GLFW_KEY_F10 && plain == 0) { open(0, true); return true; }
        if (plain == GLFW_MOD_ALT && key >= GLFW_KEY_A && key <= GLFW_KEY_Z && (app.window == 0 || altHeld())) {
            int index = menuFor((char) ('A' + key - GLFW_KEY_A));
            if (index >= 0) { open(index, true); return true; }
        }
        return false;
    }

    /** The items of menu {@code index} as they apply right now. */
    List<Overlays.Item> items(int index) {
        List<Overlays.Item> items = new ArrayList<>();
        for (Row r : menu(index).rows()) items.add(item(r));
        return items;
    }

    private Overlays.Item item(Row r) {
        if (r.separator()) return Overlays.Item.divider();
        String label = r.label() + (r.shortcut() == null ? "" : "\t" + r.shortcut());
        if (r.submenu()) return Overlays.Item.sub(r.icon(), label, () -> submenu(r.id())).disabledWhen(disabled(r.id()));
        return switch (r.id()) {
            case "terminal" -> Overlays.Item.toggle(r.icon(), label, () -> app.terminalOpen, () -> run("terminal"), null);
            case "reduced-motion" -> Overlays.Item.toggle(r.icon(), label, () -> app.reducedMotion, () -> run("reduced-motion"), null);
            case "budget" -> Overlays.Item.toggle(r.icon(), label, () -> app.budgetMode, () -> run("budget"), null);
            case "effort-difficulty" -> Overlays.Item.toggle(r.icon(), label, () -> app.effortFromDifficulty, () -> run("effort-difficulty"), null);
            case "view-team" -> Overlays.Item.of(app.center == GpuWorkspace.Center.TEAM ? "check" : null, label, () -> run(r.id()));
            case "view-code" -> Overlays.Item.of(app.center == GpuWorkspace.Center.CODE ? "check" : null, label, () -> run(r.id()));
            default -> Overlays.Item.of(r.icon(), label, () -> run(r.id())).disabledWhen(disabled(r.id()));
        };
    }

    private List<Overlays.Item> submenu(String id) {
        List<Overlays.Item> items = new ArrayList<>();
        switch (id) {
            case "recent>" -> {
                List<Projects.Entry> entries = app.projects.entries(app.projectPath());
                for (int i = 0; i < Math.min(GpuWorkspace.PROJECT_MENU_ROWS, entries.size()); i++) {
                    Projects.Entry e = entries.get(i);
                    boolean current = e.path().equals(app.projectPath());
                    items.add(Overlays.Item.of(current ? "check" : e.id() == null ? "folder" : "folder-git-2", e.name() + "\t" + Overlays.shortPath(e.path().getParent() == null ? e.path() : e.path().getParent()),
                            current ? () -> { } : () -> app.openProject(e.path())));
                }
                if (!items.isEmpty()) items.add(Overlays.Item.divider());
                items.add(Overlays.Item.of("layers", "Manage Projects…", app.overlays::projects));
            }
            case "theme>" -> {
                for (Palette.Theme theme : Palette.THEMES)
                    items.add(Overlays.Item.of(theme == Palette.current() ? "check" : null, theme.name() + (theme.light() ? "\tlight" : ""), () -> app.setTheme(theme)));
            }
            case "frame-rate>" -> {
                for (int cap : FramePacer.CAPS)
                    items.add(Overlays.Item.of(cap == app.pacer.cap ? "check" : null, cap <= 0 ? "Display Refresh Rate" : cap + " fps", () -> app.setFrameCap(cap)));
            }
            case "ask>" -> items.addAll(app.code.askItems());
            case "templates>" -> {
                String busy = app.busy ? "Replacing the team waits until nothing is running" : null;
                for (TeamTemplates.Template t : app.templates.list()) {
                    items.add(Overlays.Item.sub(null, t.name().replace("&", "&&") + "\t" + TeamTemplates.summary(t.agents().size(), t.bubbles().size()), () -> List.of(
                            Overlays.Item.of("user-plus", "&Add Beside the Team", () -> app.applyTemplate(t.id(), TeamTemplates.Mode.ADD)),
                            Overlays.Item.of("layout-template", "&Replace Team…", () -> app.overlays.replaceTeamWith(t)).disabledWhen(busy))));
                }
                if (items.isEmpty()) items.add(Overlays.Item.of(null, "No saved templates", () -> { }).disabledWhen("Save a layout as a template first"));
                items.add(Overlays.Item.divider());
                items.add(Overlays.Item.of("layers", "&Manage Templates…", app::openTeamTemplates));
            }
            case "configs>" -> {
                Builds.Config selected = app.builds.selected();
                for (Builds.Config c : app.builds.configs())
                    items.add(Overlays.Item.of(selected != null && c.id().equals(selected.id()) ? "check" : null, c.name(), () -> app.builds.select(c.id())));
            }
            default -> { }
        }
        return items;
    }

    // ── Commands ──────────────────────────────────────────────────────────

    /** Why a row can't run right now (its tooltip), or null. */
    String disabled(String id) {
        CodeView code = app.code;
        boolean file = code != null && code.hasFile();
        boolean codeShown = app.center == GpuWorkspace.Center.CODE && file;
        boolean field = focusedField();
        String noFile = "Open a file in the Code view first";
        String readOnly = file ? code.whyReadOnly() : null;
        return switch (id) {
            case "reload", "reveal", "copy-reference", "find", "go-to-line", "close-tab" -> file ? null : noFile;
            case "ask>" -> file ? null : noFile;
            case "next-tab", "previous-tab" -> !file ? noFile : code.tabCount() > 1 ? null : "Only one file is open";
            case "complete", "duplicate", "delete-lines", "move-up", "move-down" -> !file ? noFile : readOnly;
            case "comment" -> !file ? noFile : readOnly != null ? readOnly : code.canComment() ? null : "This kind of file has no line comments";
            case "undo", "redo" -> {
                // Text fields undo too now (a folded paste comes back in one press), so a focused one answers for itself.
                TextInput typed = field ? app.ui.input(app.ui.focus) : null;
                if (typed != null) yield (id.equals("undo") ? typed.canUndo() : typed.canRedo()) ? null : id.equals("undo") ? "Nothing to undo" : "Nothing to redo";
                if (!codeShown) yield "Undo and redo work in the code editor";
                yield readOnly != null ? readOnly : (id.equals("undo") ? code.canUndo() : code.canRedo()) ? null : id.equals("undo") ? "Nothing to undo" : "Nothing to redo";
            }
            case "cut", "paste" -> field || app.center == GpuWorkspace.Center.TEAM ? null : !codeShown ? noFile : readOnly;
            case "copy", "select-all" -> field || app.center == GpuWorkspace.Center.TEAM || codeShown ? null : noFile;
            case "data-folder" -> app.dataFolder() == null ? "Demos don't keep project data" : null;
            case "save-team" -> app.dataFolder() == null ? "Demos don't save the team" : null;
            case "resume-session", "session-settings" -> app.session(app.selected) == null ? "Pick a session first" : null;
            case "group" -> app.selection.isEmpty() ? "Select agents on the canvas first" : null;
            case "stop-run" -> app.execution != null && app.execution.busy() ? null : "Nothing is running";
            case "stop-build" -> app.builds != null && app.builds.busy() ? null : "Nothing is building";
            case "configs>" -> app.builds == null || app.builds.configs().isEmpty() ? "No build configurations here" : null;
            case "docs" -> Files.exists(docs()) ? null : "The documentation isn't installed";
            default -> null;
        };
    }

    /** Runs a row by id (a menu click or its shortcut). A row that can't run right now says why. */
    void run(String id) {
        String reason = disabled(id);
        if (reason != null) { app.overlays.toast(reason, Overlays.INFO); return; }
        Row row = row(id);
        if (row != null && (row.via() == Via.CODE || row.via() == Via.WORKSPACE) && pressable(id)) { press(row); return; }
        switch (id) {
            case "new-file" -> newFile();
            case "open-project" -> app.chooseProject();
            case "save-all" -> saveAll();
            case "reload" -> app.code.reloadActive();
            case "settings" -> app.overlays.settings();
            case "phone" -> app.overlays.phone();
            case "data-folder" -> app.chooseDataFolder();
            case "exit" -> exit();
            case "view-team" -> app.center = GpuWorkspace.Center.TEAM;
            case "view-code" -> app.center = GpuWorkspace.Center.CODE;
            case "terminal" -> app.toggleTerminal();
            case "reduced-motion" -> app.setReducedMotion(!app.reducedMotion);
            case "budget" -> app.setBudget(!app.budgetMode);
            case "effort-difficulty" -> app.setEffortFromDifficulty(!app.effortFromDifficulty);
            case "reveal" -> app.project.reveal(app.code.activePath());
            case "copy-reference" -> app.code.copyReference();
            case "add-agent" -> { app.center = GpuWorkspace.Center.TEAM; app.canvas.addAgentAtCenter(); }
            case "new-session" -> { app.center = GpuWorkspace.Center.TEAM; app.newSessionHere(); }
            case "resume-session" -> app.resumeMenu(app.selected, menuAnchorX(), menuAnchorY());
            case "session-settings" -> app.sessionMenu(app.selected, menuAnchorX(), menuAnchorY());
            case "closed-sessions" -> app.closedSessionsMenu(menuAnchorX(), menuAnchorY());
            case "save-team" -> app.save();
            case "stop-run" -> app.execution.stop();
            case "save-template" -> app.saveTeamTemplate();
            case "run-command" -> {
                if (app.terminalOpen) app.toggleTerminal();
                app.live.showTab(LivePanel.BUILD);
                app.ui.focus(BuildPanel.FIELD);
            }
            case "stop-build" -> app.builds.stop();
            case "build-output" -> {
                if (app.terminalOpen) app.toggleTerminal();
                app.live.showTab(LivePanel.BUILD);
            }
            case "shortcuts" -> app.overlays.help();
            case "docs" -> app.openFile(docs(), 1);
            default -> { }
        }
    }

    /** Rows run by pressing their key. The view rows pick a view where Ctrl+Tab toggles, and Help opens from any view. */
    /** Where a menu a row opens should appear: under the bar, at the title it came from. */
    private float menuAnchorX() { return titleX[0]; }

    private float menuAnchorY() { return titleY + HEIGHT - 6; }

    private static boolean pressable(String id) {
        return !id.startsWith("view-") && !id.equals("shortcuts");
    }

    /** Presses a row's shortcut where it applies: the focused field or the canvas for edit rows, else the code editor or the workspace. */
    private void press(Row row) {
        Shortcut s = Shortcut.parse(row.shortcut());
        Ui ui = app.ui;
        if (row.via() == Via.CODE) {
            boolean edit = EDIT_ROWS.contains(row.id());
            if (edit && focusedField()) { app.pressKey(s.key(), s.mods()); return; }
            if (edit && app.center == GpuWorkspace.Center.TEAM) { ui.focus(null); app.pressKey(s.key(), s.mods()); return; }
            app.center = GpuWorkspace.Center.CODE;
            ui.focus("code");
            app.pressKey(s.key(), s.mods());
            app.code.focusEditor();
            return;
        }
        // Workspace keys that act on the canvas need it showing and the keyboard free.
        if (row.id().equals("fit") || row.id().equals("group")) {
            app.center = GpuWorkspace.Center.TEAM;
            ui.focus(null);
        }
        app.pressKey(s.key(), s.mods());
    }

    private static Row row(String id) {
        for (Menu m : MENUS) for (Row r : m.rows()) if (r.id().equals(id)) return r;
        return null;
    }

    private boolean focusedField() {
        String focus = app.ui == null ? null : app.ui.focus;
        return focus != null && !focus.equals("code") && app.ui.input(focus) != null;
    }

    private static Path docs() { return Assets.root().getParent().resolve("README.md"); }

    private void saveAll() {
        int files = app.code.saveAll();
        boolean team = app.unsaved && app.dataFolder() != null;
        if (team) app.save();
        else if (files == 0) app.overlays.toast("Nothing to save", Overlays.INFO);
    }

    /** Why a typed new-file path can't be created (relative to the project), or null. */
    static String newFileProblem(String typed) {
        String path = typed == null ? "" : typed.strip().replace('\\', '/');
        if (path.isEmpty()) return "Type a file name";
        if (path.startsWith("/") || path.startsWith("~") || path.matches("^[A-Za-z]:.*")) return "Use a path inside the project";
        if (path.endsWith("/")) return "That names a folder; add a file name";
        for (String segment : path.split("/")) {
            if (segment.equals("..")) return "Use a path inside the project";
            if (segment.isEmpty() || segment.equals(".")) return "That path has an empty folder name";
        }
        return null;
    }

    private void newFile() {
        Path root = app.projectPath();
        Path current = app.code.hasFile() ? app.code.activePath() : null;
        String folder = current != null && current.getParent() != null && current.getParent().startsWith(root) && !current.getParent().equals(root)
                ? root.relativize(current.getParent()).toString().replace('\\', '/') + "/" : "";
        String name = root.getFileName() == null ? "the project" : root.getFileName().toString();
        app.overlays.prompt("New file", "A path inside " + name + ". Missing folders are created.", folder, "Create", folder + "Name.java", 400, typed -> {
            String problem = newFileProblem(typed);
            if (problem != null) { app.overlays.toast(problem, Overlays.WARN); return; }
            Path file = root.resolve(typed.strip().replace('\\', '/')).normalize();
            if (!file.startsWith(root)) { app.overlays.toast("Use a path inside the project", Overlays.WARN); return; }
            try {
                Files.createDirectories(file.getParent());
                Files.createFile(file);
            } catch (FileAlreadyExistsException e) {
                app.overlays.toast(file.getFileName() + " already exists", Overlays.WARN);
                return;
            } catch (IOException e) {
                app.overlays.toast("Couldn't create " + file.getFileName() + ": " + e.getMessage(), Overlays.ERROR);
                return;
            }
            app.project.refresh();
            app.openFile(file, 1);
        });
    }

    private void exit() {
        List<String> pending = new ArrayList<>();
        if (app.code.hasUnsaved()) pending.add("unsaved files");
        if (app.unsaved && app.dataFolder() != null) pending.add("unsaved team changes");
        if (app.busy) pending.add("a team run working");
        if (app.builds.busy()) pending.add("a build running");
        Runnable quit = () -> glfwSetWindowShouldClose(app.window, true);
        int shells = app.terminals.sessions().size();
        // Terminals are never ended by quitting, so they aren't a reason to stop: they're a reassurance to say out loud.
        String kept = shells == 0 ? "" : (shells == 1 ? "Your terminal keeps running" : "Your " + shells + " terminals keep running")
                + " — they come back when you start Pointbridge again.";
        if (pending.isEmpty()) {
            if (shells == 0) { quit.run(); return; }
            app.overlays.confirm("Quit Pointbridge?", kept, "Quit", quit);
            return;
        }
        String list = pending.size() == 1 ? pending.getFirst() : String.join(", ", pending.subList(0, pending.size() - 1)) + " and " + pending.getLast();
        app.overlays.confirm("Quit Pointbridge?", "There are " + list + ". Quitting stops them and drops what isn't saved."
                + (kept.isEmpty() ? "" : " " + kept), "Quit", quit);
    }
}
