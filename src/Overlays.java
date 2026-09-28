import java.util.*;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;

/** Everything that floats above the panels: context menu, modal dialogs and toasts. */
final class Overlays {
    static final int INFO = 0, OK = 1, WARN = 2, ERROR = 3;

    /**
     * A menu row. A toggle row ({@code toggle} non-null) draws a switch showing {@code toggle}'s current value, runs
     * {@code action} to flip it and stays open; {@code disabled} (non-null) dims the row and is its tooltip. A row with a
     * {@code submenu} opens those items beside it. Text after a tab is the row's shortcut, drawn dim at the right. In the
     * menu bar's menus an '&' marks the letter that picks the row ("Save A&ll"; "&&" is a literal ampersand).
     */
    record Item(String icon, String label, Runnable action, boolean danger, boolean separator, java.util.function.BooleanSupplier toggle, String disabled,
                java.util.function.Supplier<List<Item>> submenu) {
        static Item of(String icon, String label, Runnable action) { return new Item(icon, label, action, false, false, null, null, null); }
        static Item danger(String icon, String label, Runnable action) { return new Item(icon, label, action, true, false, null, null, null); }
        static Item divider() { return new Item(null, null, null, false, true, null, null, null); }
        static Item toggle(String icon, String label, java.util.function.BooleanSupplier on, Runnable flip, String disabled) {
            return new Item(icon, label, flip, false, false, on, disabled, null);
        }
        /** A row that opens {@code items} beside it; they're built when it opens. */
        static Item sub(String icon, String label, java.util.function.Supplier<List<Item>> items) { return new Item(icon, label, null, false, false, null, null, items); }
        /** This row, dimmed with {@code reason} as its tooltip when the reason is non-null. */
        Item disabledWhen(String reason) { return reason == null ? this : new Item(icon, label, action, danger, separator, toggle, reason, submenu); }
        /** The keyboard and the pointer can land on it. */
        boolean actionable() { return !separator && disabled == null; }
    }

    private record Toast(String text, int kind, double born, double life) {}

    /** A centred dialog. Implementations draw their body and report their fields for Tab order. */
    private abstract class Modal {
        final String title, subtitle, action;
        Modal(String title, String subtitle, String action) { this.title = title; this.subtitle = subtitle; this.action = action; }
        float width() { return 400; }
        abstract float bodyHeight();
        abstract void body(float x, float y, float w);
        List<String> fields() { return List.of(); }
        /** Returns true when the dialog should close. */
        abstract boolean submit();
        boolean hasCancel() { return true; }
    }

    private final GpuWorkspace app;
    private List<Item> menu = List.of();
    /** A closed in-bubble menu's items, still fading out while its bubble shrinks back. */
    private List<Item> fadingMenu = List.of();
    private float menuX, menuY;
    private double menuOpened;
    private int menuKeyboard = -1;
    private boolean menuGlass, menuInBubble;
    static final float MENU_WIDTH = 268;
    /** Seconds the pointer rests on a row before its submenu opens, and on another row before an open submenu closes. */
    private static final double SUB_OPEN = .12, SUB_CLOSE = .3;
    private static final int MAX_LEVELS = 6;

    /** An open submenu: its items, the row of the panel before it that it hangs from, its keyboard row and where it was drawn. */
    private static final class Sub {
        final List<Item> items;
        final int row;
        final double opened;
        int keyboard = -1;
        Sub(List<Item> items, int row, double opened) { this.items = items; this.row = row; this.opened = opened; }
    }

    /** Submenus of the open menu, outermost first; level k + 1 is {@code subs.get(k)}. */
    private final List<Sub> subs = new ArrayList<>();
    /** Which menu of the menu bar is open (see MenuBar), or -1 for any other menu. */
    private int barMenu = -1;
    /** Underline mnemonic letters: the menu bar's menu was opened or driven from the keyboard. */
    private boolean menuMnemonics;
    /** Per level, the row under the pointer last frame and since when it has been there. */
    private final int[] hoverRow = new int[MAX_LEVELS];
    private final double[] hoverSince = new double[MAX_LEVELS];
    /** Where the pointer was at the last menu key: until it moves, the keyboard row wins over the row beneath it. */
    private float keyedAtX = Float.NaN, keyedAtY = Float.NaN;
    private float rootX, rootY, rootW;
    private Modal modal;
    private double modalOpened, modalClosing = -1;
    private final List<Toast> toasts = new ArrayList<>();

    Overlays(GpuWorkspace app) { this.app = app; }

    boolean menuOpen() { return !menu.isEmpty(); }
    boolean blocking() { return menuOpen() || modal != null; }
    boolean modalOpen() { return modal != null; }

    // ── Menu ──────────────────────────────────────────────────────────────

    void menu(float x, float y, List<Item> items) { menu(x, y, items, false); }

    /** Opens a menu; {@code glass} draws it on a liquid glass panel. */
    void menu(float x, float y, List<Item> items, boolean glass) {
        openMenu(x, y, items, glass);
        Sounds.window(true);
    }

    private void openMenu(float x, float y, List<Item> items, boolean glass) {
        menu = items;
        fadingMenu = List.of();
        menuX = x;
        menuY = y;
        menuOpened = app.ui.time;
        menuKeyboard = -1;
        menuGlass = glass;
        menuInBubble = false;
        subs.clear();
        barMenu = -1;
        menuMnemonics = false;
        Arrays.fill(hoverRow, -1);
        keyedAtX = keyedAtY = Float.NaN;
    }

    /**
     * Opens menu {@code index} of the menu bar with its top-left at {@code x, y}. From the keyboard ({@code keyboard}) the
     * first row is highlighted and mnemonics are underlined. Sliding from one open menu to the next neither replays the
     * open sound nor the grow animation.
     */
    void barMenu(int index, float x, float y, List<Item> items, boolean keyboard) {
        boolean switching = barMenuOpen() >= 0;
        openMenu(x, y, items, false);
        if (switching) menuOpened = app.ui.time - 1;
        else Sounds.window(true);
        barMenu = index;
        menuMnemonics = keyboard;
        menuKeyboard = keyboard ? nextRow(items, -1, 1) : -1;
        if (keyboard) { keyedAtX = app.ui.mx; keyedAtY = app.ui.my; }
    }

    /** The menu bar's menu that is open, or -1. */
    int barMenuOpen() { return menuOpen() ? barMenu : -1; }

    /** Whether the open menu bar menu underlines its mnemonics (it was opened or driven from the keyboard). */
    boolean menuMnemonicsShown() { return barMenuOpen() >= 0 && menuMnemonics; }

    /** Opens a menu inside a bubble on the canvas: the bubble's glass expands to hold it (see CanvasView#menuBox). */
    void bubbleMenu(List<Item> items) {
        menu(0, 0, items, true);
        menuInBubble = true;
    }

    boolean bubbleMenuOpen() { return menuOpen() && menuInBubble; }

    static float menuHeight(List<Item> items) {
        float height = 10;
        for (Item i : items) height += i.separator() ? 9 : 30;
        return height;
    }

    void closeMenu() { closeMenu(true); }

    private void closeMenu(boolean sound) {
        if (menu.isEmpty()) return;
        if (menuInBubble) fadingMenu = menu;
        menu = List.of();
        subs.clear();
        barMenu = -1;
        menuMnemonics = false;
        if (sound) Sounds.window(false);
    }

    // ── Menu logic without drawing (tests use these) ─────────────────────

    /** The label as shown: its '&' markers removed ("&&" shows one ampersand). */
    static String plainLabel(String label) {
        if (label == null || label.indexOf('&') < 0) return label;
        StringBuilder out = new StringBuilder(label.length());
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c == '&' && i + 1 < label.length()) c = label.charAt(++i);
            out.append(c);
        }
        return out.toString();
    }

    /** Where the marked letter sits in {@link #plainLabel}, or -1 when the label marks none. */
    static int mnemonicIndex(String label) {
        if (label == null) return -1;
        int shown = 0;
        for (int i = 0; i < label.length(); i++) {
            if (label.charAt(i) == '&' && i + 1 < label.length()) {
                if (label.charAt(i + 1) != '&') return shown;
                i++;
            }
            shown++;
        }
        return -1;
    }

    /** The letter a label marks, upper-cased, or 0. */
    static char mnemonic(String label) {
        int at = mnemonicIndex(label);
        return at < 0 ? 0 : Character.toUpperCase(plainLabel(label).charAt(at));
    }

    /** The row the keyboard lands on from {@code from} moving {@code step} (±1): wraps, skips separators and disabled rows; -1 when none can take it. */
    static int nextRow(List<Item> items, int from, int step) {
        int n = items.size();
        if (n == 0) return -1;
        int at = from < 0 || from >= n ? (step > 0 ? -1 : n) : from;
        for (int k = 0; k < n; k++) {
            at = Math.floorMod(at + step, n);
            if (items.get(at).actionable()) return at;
        }
        return -1;
    }

    /** The first row that can be picked whose label marks {@code letter} (upper case), or -1. */
    static int mnemonicRow(List<Item> items, char letter) {
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.actionable() && mnemonic(it.label().split("\t", 2)[0]) == letter) return i;
        }
        return -1;
    }

    /** Underlines the letter {@code label} marks, for text drawn by textMid at {@code x} centred on {@code cy}. */
    static void underlineMnemonic(GpuContext gpu, String label, float x, float cy, float size, int face, int colour) {
        int at = mnemonicIndex(label);
        if (at < 0) return;
        String shown = plainLabel(label);
        float ux = x + gpu.textWidth(shown.substring(0, at), size, face), uw = gpu.textWidth(shown.substring(at, at + 1), size, face);
        float thick = Math.max(1 / gpu.pixelScale(), size * .075f), uy = Math.round((cy + size * .52f) * gpu.pixelScale()) / gpu.pixelScale();
        gpu.fill(ux, uy, ux + uw, uy + thick, colour);
    }

    private List<Item> levelItems(int level) {
        if (level == 0) return menu;
        return level - 1 < subs.size() ? subs.get(level - 1).items : List.of();
    }

    private int levelKeyboard(int level) {
        if (level == 0) return menuKeyboard;
        return level - 1 < subs.size() ? subs.get(level - 1).keyboard : -1;
    }

    private void setKeyboard(int level, int row) {
        if (level == 0) menuKeyboard = row;
        else if (level - 1 < subs.size()) subs.get(level - 1).keyboard = row;
    }

    /** Opens the submenu of row {@code row} at {@code level}, closing deeper ones; from the keyboard its first row is highlighted. */
    private void openSub(int level, int row, boolean keyboard) {
        List<Item> items = levelItems(level);
        if (row < 0 || row >= items.size() || level + 1 >= MAX_LEVELS) return;
        Item it = items.get(row);
        if (it.submenu() == null || it.disabled() != null) return;
        closeSubsFrom(level);
        List<Item> children = it.submenu().get();
        if (children == null || children.isEmpty()) children = List.of(Item.of(null, "Nothing here", () -> { }).disabledWhen("Nothing here yet"));
        Sub sub = new Sub(children, row, app.ui.time);
        if (keyboard) sub.keyboard = nextRow(children, -1, 1);
        setKeyboard(level, row);
        subs.add(sub);
        hoverRow[level + 1] = -1;
    }

    /** Closes the submenus at {@code level} and deeper (0 closes them all, the menu stays). */
    private void closeSubsFrom(int level) {
        while (subs.size() > level) subs.removeLast();
    }

    /** Enter on a row: opens its submenu, flips its switch, or closes the menu and runs it. */
    private void activate(int level, int row) {
        List<Item> items = levelItems(level);
        if (row < 0 || row >= items.size()) return;
        Item it = items.get(row);
        if (!it.actionable()) return;
        if (it.submenu() != null) { openSub(level, row, true); return; }
        if (it.toggle() != null) { it.action().run(); return; }
        closeMenu();
        it.action().run();
    }

    /** The menu bar's menus and submenus are as wide as their longest row: icon column, label, then shortcut, arrow or switch. */
    private float fittedWidth(List<Item> items) {
        GpuContext gpu = app.gpu;
        float widest = 0;
        for (Item it : items) {
            if (it.separator()) continue;
            String[] parts = it.label().split("\t", 2);
            float w = 33 + gpu.textWidth(plainLabel(parts[0]), 12.5f, GpuContext.REGULAR) + 20;
            if (parts.length > 1) w += 30 + gpu.textWidth(parts[1], 11, GpuContext.REGULAR);
            if (it.submenu() != null) w += 26;
            if (it.toggle() != null) w += 44;
            widest = Math.max(widest, w);
        }
        return Ui.clamp(widest + 10, 210, 460);
    }

    /** Draws {@code items}; a menu that is not {@code live} is an in-bubble menu fading out: no input, no blocker. */
    private void drawMenu(List<Item> items, boolean live) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float width = barMenu >= 0 && !menuInBubble ? fittedWidth(items) : MENU_WIDTH, height = menuHeight(items);
        if (live) ui.blocker("menu.dismiss", this::closeMenu);
        // The menu bar's titles stay live above the blocker, so sliding along the bar switches menus.
        if (live && barMenu >= 0 && app.menuBar != null) app.menuBar.titleRegions();
        float x, y, t;
        boolean glass;
        if (menuInBubble) {
            // The bubble has already drawn itself expanded around this box; the items fade in as it opens and out as it closes.
            float[] box = app.canvas == null ? null : app.canvas.menuBox();
            if (box == null) {
                if (live) closeMenu();
                fadingMenu = List.of();
                return;
            }
            x = box[0];
            y = box[1];
            t = box[2];
            glass = true;
            gpu.pushOpacity(t);
            gpu.pushTransform();
        } else {
            x = Ui.clamp(menuX, 6, ui.w - width - 6);
            y = menuY + height > ui.h - 6 ? Math.max(6, menuY - height) : menuY;
            t = Ui.easeOut(ui.progress(menuOpened, .15));
            gpu.pushOpacity(t);
            gpu.pushTransform();
            gpu.scaleAbout(menuX, menuY, Ui.lerp(.95f, 1, t));
            glass = menuGlass && app.canvas != null && app.canvas.glassPanel(x, y, width, height, 8);
            if (!glass) {
                ui.shadow(x, y, width, height, 8, 14, .35f);
                Render2D.fillRound(gpu, x, y, width, height, 8, 0xff1e1e1e);
            }
        }
        rootX = x;
        rootY = y;
        rootW = width;
        if (live) ui.region("menu.panel", x, y, width, height, Ui.CURSOR_ARROW, null);
        drawRows(items, 0, x, y, width, glass, live);
        gpu.popTransform();
        gpu.popOpacity();
        if (live) drawSubs();
    }

    /** Submenus beside the rows they hang from, flipping to the left where the window ends. */
    private void drawSubs() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float px = rootX, py = rootY, pw = rootW;
        List<Item> parent = menu;
        for (int k = 0; k < subs.size(); k++) {
            Sub sub = subs.get(k);
            float rowY = py + 5;
            for (int i = 0; i < sub.row && i < parent.size(); i++) rowY += parent.get(i).separator() ? 9 : 30;
            float w = fittedWidth(sub.items), h = menuHeight(sub.items);
            boolean left = px + pw + 2 + w > ui.w - 6;
            float x = left ? Math.max(6, px - w - 2) : px + pw + 2;
            float y = Math.max(6, Math.min(rowY - 5, ui.h - 6 - h));
            float t = Ui.easeOut(ui.progress(sub.opened, .12));
            gpu.pushOpacity(t);
            gpu.pushTransform();
            gpu.translate((1 - t) * (left ? 4 : -4), 0);
            ui.shadow(x, y, w, h, 8, 14, .35f);
            Render2D.fillRound(gpu, x, y, w, h, 8, 0xff1e1e1e);
            ui.region("menu.panel." + (k + 1), x, y, w, h, Ui.CURSOR_ARROW, null);
            drawRows(sub.items, k + 1, x, y, w, false, true);
            gpu.popTransform();
            gpu.popOpacity();
            px = x;
            py = y;
            pw = w;
            parent = sub.items;
        }
    }

    /** One panel's rows. Level 0 is the menu itself (row ids "menu.<i>"), deeper levels its submenus ("menu.<level>.<i>"). */
    private void drawRows(List<Item> items, int level, float x, float y, float width, boolean glass, boolean live) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float item = 30, sep = 9, pad = 5;
        boolean bar = barMenu >= 0;
        boolean underline = bar && (menuMnemonics || (app.menuBar != null && app.menuBar.altHeld()));
        String prefix = level == 0 ? "menu." : "menu." + level + ".";
        if (!Float.isNaN(keyedAtX) && (ui.mx != keyedAtX || ui.my != keyedAtY)) keyedAtX = keyedAtY = Float.NaN;
        boolean pointer = Float.isNaN(keyedAtX);

        float[] rowY = new float[items.size()];
        int mouse = -1;
        float iy = y + pad;
        for (int i = 0; i < items.size(); i++) {
            rowY[i] = iy;
            Item it = items.get(i);
            if (it.separator()) { iy += sep; continue; }
            if (live && pointer && it.actionable() && ui.hover(prefix + i)) mouse = i;
            iy += item;
        }
        if (live && level < MAX_LEVELS) {
            if (mouse != hoverRow[level]) { hoverRow[level] = mouse; hoverSince[level] = ui.time; }
            if (mouse >= 0) {
                // Resting on a row opens its submenu; resting on another row closes the one open.
                Item it = items.get(mouse);
                boolean openHere = subs.size() > level && subs.get(level).row == mouse;
                double rested = ui.time - hoverSince[level];
                if (it.submenu() != null && !openHere) {
                    if (rested >= SUB_OPEN) openSub(level, mouse, false); else ui.wake(hoverSince[level] + SUB_OPEN);
                } else if (it.submenu() == null && subs.size() > level) {
                    if (rested >= SUB_CLOSE) closeSubsFrom(level); else ui.wake(hoverSince[level] + SUB_CLOSE);
                }
                setKeyboard(level, mouse);
            }
        }
        int keyboard = levelKeyboard(level);
        int lit = mouse >= 0 ? mouse : subs.size() > level ? subs.get(level).row : keyboard;
        if (lit >= items.size() || (lit >= 0 && !items.get(lit).actionable())) lit = -1;
        String highlightKey = level == 0 ? "menu.highlight" : "menu.highlight." + level;
        float highlight = ui.ease(highlightKey, live && lit >= 0);
        if (lit >= 0) {
            if (highlight < .05f) ui.snap(highlightKey + ".y", rowY[lit]);
            float glideY = ui.ease(highlightKey + ".y", rowY[lit], 28);
            boolean danger = items.get(lit).danger();
            int plate = glass ? Ui.alpha(danger ? Ui.RED : 0xffffffff, (danger ? .16f : .09f) * highlight) : Ui.alpha(danger ? 0xff3b2020 : 0xff2a2a2a, highlight);
            Render2D.fillRound(gpu, x + pad, glideY, width - pad * 2, item, 6, plate);
        }

        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float ry = rowY[i];
            if (it.separator()) {
                app.ui.hairline(x + 10, ry + sep / 2, x + width - 10, glass ? 0x1affffff : 0xff2c2c2c);
                continue;
            }
            String id = prefix + i;
            Runnable action = it.action();
            boolean disabled = it.disabled() != null;
            if (live && disabled) {
                ui.region(id, x + pad, ry, width - pad * 2, item, Ui.CURSOR_ARROW, null);
                ui.tooltip(id, it.disabled());
            } else if (live && it.submenu() != null) {
                int row = i;
                ui.region(id, x + pad, ry, width - pad * 2, item, Ui.CURSOR_HAND, () -> {
                    if (subs.size() > level && subs.get(level).row == row) closeSubsFrom(level); else openSub(level, row, false);
                });
            } else if (live && it.toggle() != null) {
                ui.region(id, x + pad, ry, width - pad * 2, item, Ui.CURSOR_HAND, action); // a switch flips in place; the menu stays open
            } else if (live) {
                ui.region(id, x + pad, ry, width - pad * 2, item, Ui.CURSOR_HAND, () -> { closeMenu(); action.run(); });
            }
            if (disabled) gpu.pushOpacity(.45f);
            boolean on = i == lit;
            int colour = it.danger() ? (on ? 0xffff9a9a : Ui.RED) : on ? Ui.TEXT : 0xffd6d6d6;
            float cy = ry + item / 2;
            if (it.icon() != null && !it.icon().isEmpty()) app.icons.draw("ui/" + it.icon(), x + pad + 9, ry + (item - 15) / 2, 15, it.danger() ? colour : on ? Ui.TEXT : Ui.TEXT_2);
            String[] parts = it.label().split("\t", 2);
            String text = bar ? plainLabel(parts[0]) : parts[0];
            gpu.textMid(text, x + pad + 33, cy, 12.5f, colour, GpuContext.REGULAR);
            if (underline) underlineMnemonic(gpu, parts[0], x + pad + 33, cy, 12.5f, GpuContext.REGULAR, colour);
            if (it.submenu() != null) {
                app.icons.draw("ui/chevron-right", x + width - pad - 8 - 13, cy - 6.5f, 13, on ? Ui.TEXT_2 : Ui.TEXT_3);
            } else if (parts.length > 1) {
                // The hint (a shortcut, a folder) gives way to the label: a long one loses its start.
                float end = x + width - pad - 10 - (it.toggle() != null ? 28 + 12 : 0);
                float room = end - (x + pad + 33 + gpu.textWidth(text, 12.5f, GpuContext.REGULAR) + 24);
                String hint = ellipsizeStart(gpu, parts[1], room, 11);
                gpu.textMid(hint, end - gpu.textWidth(hint, 11, GpuContext.REGULAR), cy, 11, on ? Ui.TEXT_3 : Ui.TEXT_4, GpuContext.REGULAR);
            }
            if (it.toggle() != null) toggleSwitch(x + width - pad - 10 - 28, cy, ui.ease("menu.toggle." + parts[0], it.toggle().getAsBoolean()), on, glass);
            if (disabled) gpu.popOpacity();
        }
    }

    /** {@code text} cut from the start with a leading ellipsis to fit {@code max} ("…/projects/nilmod"). */
    static String ellipsizeStart(GpuContext gpu, String text, float max, float size) {
        if (gpu.textWidth(text, size, GpuContext.REGULAR) <= max) return text;
        if (max < 24) return "";
        int from = 1;
        while (from < text.length() && gpu.textWidth("…" + text.substring(from), size, GpuContext.REGULAR) > max) from++;
        return "…" + text.substring(from);
    }

    /** A flat on/off switch 28 × 16 centred on {@code cy}: a pill that fills as {@code t} goes to 1 with its knob sliding right. */
    private void toggleSwitch(float x, float cy, float t, boolean hovered, boolean glass) {
        GpuContext gpu = app.gpu;
        float w = 28, h = 16, y = cy - h / 2;
        int off = glass ? 0x40ffffff : Ui.mix(0xff333333, 0xff3c3c3c, hovered ? 1 : 0);
        Render2D.fillRound(gpu, x, y, w, h, h / 2, Ui.mix(off, 0xffe9e9e9, t));
        float knob = 12, kx = Ui.lerp(x + 2, x + w - 2 - knob, Ui.easeOut(t));
        Render2D.fillCircle(gpu, kx + knob / 2, cy, knob / 2, Ui.mix(0xff9a9a9a, 0xff0e0e0e, t));
    }

    // ── Modals ────────────────────────────────────────────────────────────

    private void open(Modal next) {
        closeMenu(false); // a dialog opened from a menu plays its own open sound, not the menu's close too
        if (modal == null || modalClosing >= 0) Sounds.window(true);
        modal = next;
        modalOpened = app.ui.time;
        modalClosing = -1;
        List<String> fields = next.fields();
        app.ui.focus(fields.isEmpty() ? null : fields.getFirst());
        TextInput first = fields.isEmpty() ? null : app.ui.input(fields.getFirst());
        if (first != null) first.selectAll();
    }

    /** Removes any dialog immediately (no exit animation). */
    void closeNow() {
        modal = null;
        modalClosing = -1;
        app.ui.focus(null);
    }

    private void close() {
        if (modal == null || modalClosing >= 0) return;
        modalClosing = app.ui.time;
        Sounds.window(false);
        app.ui.focus(null);
    }

    private void submit() {
        if (modal != null && modalClosing < 0 && modal.submit()) close();
    }

    /** Presses the open dialog's main button (smoke runs). */
    void submitModal() { submit(); }

    private float label(String text, float x, float y) {
        app.gpu.text(text, x, y, 11.5f, Ui.TEXT_2, GpuContext.MEDIUM);
        return y + 20;
    }

    void agentEditor(String agentId) {
        Team.Agent agent = app.agent(agentId);
        if (agent == null) return;
        if (!app.editable(List.of(agentId))) return;
        TextInput name = new TextInput(agent.name(), 80, false);
        TextInput model = new TextInput(agent.model(), 120, false);
        TextInput role = new TextInput(agent.role(), 4000, true);
        TextInput args = new TextInput(agent.args(), 2000, false);
        String[] provider = {Providers.known(agent.provider()) ? agent.provider() : Providers.ALL.getFirst().id()};
        String[] effort = {agent.effort()};
        boolean[] routes = {agent.routes()};
        boolean[] nativeMode = {agent.nativeMode()};
        // Routing only applies to the main bubble's lead: it takes every request to the main chat first.
        BubbleLayout.Bubble root = app.layout.root();
        boolean routerSeat = root != null && agentId.equals(app.layout.lead(root));
        Team.Agent parent = agent.parent().isEmpty() ? null : app.agent(agent.parent());
        // Register inputs before focusing so the first field can select its text.
        app.ui.bind("editor.name", name);
        open(new Modal("Agent settings", parent == null ? "Head of management. Receives every request first." : "Reports to " + parent.name() + ".", "Save") {
            float width() { return 460; }

            float bodyHeight() {
                // Room for the tallest preset list of any provider, so switching providers doesn't resize the dialog.
                float chips = 0, w = Math.min(width(), app.ui.w - 40) - 44;
                for (Providers.Provider p : Providers.ALL) chips = Math.max(chips, presetChips(p, model, 0, 0, w, false));
                String warning = warning();
                float warn = warning == null ? 0 : warningHeight(app.gpu.wrap(warning, w, 11, GpuContext.REGULAR).size());
                return 66 + 68 + (20 + 40 + chips + 12) + 68 + warn + (routerSeat ? 68 : 0) + ("claude".equals(provider[0]) ? 68 : 0) + 124 + 54;
            }

            /** What the effort field warns about for the settings as they stand (see Providers#effortWarning), or null. */
            String warning() { return Providers.effortWarning(provider[0], model.value().strip(), effort[0], args.value()); }

            List<String> fields() { return List.of("editor.name", "editor.model", "editor.role", "editor.args"); }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                Providers.Provider p = Providers.byId(provider[0]);
                float fy = label("Name", x, y);
                ui.textField("editor.name", name, x, fy, w, 34, "Agent name", 12.5f, 11, 0, true);

                fy = label("Provider", x, fy + 46);
                String[][] options = new String[Providers.ALL.size()][];
                for (int i = 0; i < options.length; i++) options[i] = new String[]{Providers.ALL.get(i).shortLabel(), "providers/" + Providers.ALL.get(i).icon()};
                ui.segmented("editor.provider", options, Providers.ALL.indexOf(p), x, fy, w, 36, i -> {
                    Providers.Provider next = Providers.ALL.get(i);
                    if (next == p) return;
                    // A preset of the old CLI means nothing to the new one; a typed model is kept.
                    if (p.models().stream().anyMatch(c -> !c.value().isEmpty() && c.value().equals(model.value().strip()))) model.set("");
                    if (!next.hasEffort(effort[0])) effort[0] = "";
                    provider[0] = next.id();
                });

                fy = label("Model", x, fy + 48);
                hint("Blank uses the CLI default", x, w, fy, TEXT_HINT);
                ui.textField("editor.model", model, x, fy, w, 34, p.modelHint(), 12.5f, 11, 0, true);
                float chips = presetChips(p, model, x, fy + 40, w, true);

                fy = label("Effort", x, fy + 40 + chips + 12);
                if (p.efforts().size() > 1) {
                    String[][] levels = new String[p.efforts().size()][];
                    int selected = 0;
                    for (int i = 0; i < levels.length; i++) {
                        levels[i] = new String[]{p.efforts().get(i).label()};
                        if (p.efforts().get(i).value().equals(effort[0])) selected = i;
                    }
                    ui.segmented("editor.effort." + p.id(), levels, selected, x, fy, w, 36, i -> effort[0] = p.efforts().get(i).value());
                } else {
                    gpu.textMid(p.label() + " has no effort flag; it uses its own settings.", x, fy + 18, 12, Ui.TEXT_3, GpuContext.REGULAR);
                }
                String warning = warning();
                if (warning != null) {
                    // A setting that can't work as chosen (ultracode without the Workflow tool): said in full, since the half
                    // that says what to do is the second sentence. Never blocking Save.
                    List<String> lines = gpu.wrap(warning, w, 11, GpuContext.REGULAR);
                    for (int i = 0; i < lines.size(); i++)
                        gpu.textMid(lines.get(i), x, fy + 36 + 6 + 8 + i * WARNING_LINE, 11, Ui.AMBER, GpuContext.REGULAR);
                    float h = warningHeight(lines.size());
                    ui.region("editor.effort.warning", x, fy + 36 + 2, w, h - 2, Ui.CURSOR_ARROW, null);
                    ui.tooltip("editor.effort.warning", warning);
                    fy += h;
                }

                if (routerSeat) {
                    fy = label("Routing", x, fy + 48);
                    hint("A quick turn picks who takes each request", x, w, fy, TEXT_HINT);
                    String id = "editor.routes";
                    ui.region(id, x, fy, w, 34, Ui.CURSOR_HAND, () -> routes[0] = !routes[0]);
                    float hoverT = ui.ease("hover." + id, ui.hover(id));
                    Render2D.fillRound(gpu, x, fy, w, 34, 9, Ui.mix(0xff141414, 0xff1a1a1a, hoverT));
                    gpu.textMid("Routes requests", x + 12, fy + 17, 12.5f, Ui.TEXT, GpuContext.REGULAR);
                    String what = routes[0] ? "small jobs to an agent, big ones to a team" : "plans every request itself";
                    float tw = gpu.textWidth("Routes requests", 12.5f, GpuContext.REGULAR);
                    gpu.textMid(gpu.ellipsize(what, w - tw - 12 - 60, 11.5f, GpuContext.REGULAR), x + 12 + tw + 10, fy + 17, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
                    toggleSwitch(x + w - 12 - 28, fy + 17, ui.ease("editor.routes.on", routes[0]), ui.hover(id), false);
                    fy -= 48 - 46;
                }

                if ("claude".equals(provider[0])) {
                    fy = label("Native Claude Code", x, fy + 48);
                    hint("Its own memory, skills and / commands", x, w, fy, TEXT_HINT);
                    String id = "editor.native";
                    ui.region(id, x, fy, w, 34, Ui.CURSOR_HAND, () -> nativeMode[0] = !nativeMode[0]);
                    float hoverT = ui.ease("hover." + id, ui.hover(id));
                    Render2D.fillRound(gpu, x, fy, w, 34, 9, Ui.mix(0xff141414, 0xff1a1a1a, hoverT));
                    gpu.textMid("Native mode", x + 12, fy + 17, 12.5f, Ui.TEXT, GpuContext.REGULAR);
                    String what = nativeMode[0] ? "no Pointbridge prompt; it asks before it acts" : "Pointbridge's role and rules, edits allowed";
                    float tw = gpu.textWidth("Native mode", 12.5f, GpuContext.REGULAR);
                    gpu.textMid(gpu.ellipsize(what, w - tw - 12 - 60, 11.5f, GpuContext.REGULAR), x + 12 + tw + 10, fy + 17, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
                    toggleSwitch(x + w - 12 - 28, fy + 17, ui.ease("editor.native.on", nativeMode[0]), ui.hover(id), false);
                    fy -= 48 - 46;
                }

                fy = label("Role", x, fy + 48);
                ui.textField("editor.role", role, x, fy, w, 92, nativeMode[0] && "claude".equals(provider[0])
                        ? "Not sent in native mode; CLAUDE.md and memory do this job" : "What this agent is responsible for", 12.5f, 11, 8, true);

                fy = label("Extra arguments", x, fy + 104);
                String problem = argsProblem(args.value());
                if (problem != null) hint(problem, x, w, fy, Ui.mix(Ui.AMBER, Ui.TEXT, .35f));
                else hint("Added to the " + p.id() + " command", x, w, fy, TEXT_HINT);
                ui.textField("editor.args", args, x, fy, w, 34, "e.g. --dangerously-skip-permissions", 12.5f, 11, 0, true);
            }

            boolean submit() {
                if (name.isBlank()) { app.ui.focus("editor.name"); toast("Give the agent a name.", WARN); return false; }
                String problem = argsProblem(args.value());
                if (problem != null) { app.ui.focus("editor.args"); toast("Extra arguments: " + problem, WARN); return false; }
                app.updateAgent(agentId, name.value().strip(), provider[0], model.value().strip(), role.value().strip(), effort[0], args.value().strip(), routes[0], nativeMode[0]);
                toast("Saved " + name.value().strip(), OK);
                return true;
            }
        });
    }

    private static final int TEXT_HINT = Ui.TEXT_4;
    /** One line of the agent editor's effort warning (see Providers#effortWarning). */
    private static final float WARNING_LINE = 14;

    /** How much room the agent editor's effort warning needs, wrapped to {@code lines} lines. */
    private static float warningHeight(int lines) { return 4 + WARNING_LINE * Math.max(1, lines); }

    /** Right-aligned note on a field's label row. */
    private void hint(String text, float x, float w, float fieldY, int colour) {
        GpuContext gpu = app.gpu;
        String shown = gpu.ellipsize(text, w - 130, 11, GpuContext.REGULAR);
        gpu.text(shown, x + w - gpu.textWidth(shown, 11, GpuContext.REGULAR), fieldY - 19.5f, 11, colour, GpuContext.REGULAR);
    }

    /** Why extra arguments can't be split ("unclosed double quote"), or null when they can. */
    static String argsProblem(String text) {
        try {
            CliAgent.splitArgs(text);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage().substring(0, 1).toUpperCase(Locale.ROOT) + e.getMessage().substring(1);
        }
    }

    /** The provider's model presets as wrapping chips under the model field; returns their height. Draws only when {@code draw}. */
    private float presetChips(Providers.Provider p, TextInput model, float x, float y, float w, boolean draw) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float px = x, py = y, chip = 22, gap = 6;
        for (int i = 0; i < p.models().size(); i++) {
            Providers.Choice preset = p.models().get(i);
            float pw = gpu.textWidth(preset.label(), 11, GpuContext.MEDIUM) + 18;
            if (px > x && px + pw > x + w) { px = x; py += chip + gap; }
            if (draw) {
                String id = "editor.preset." + i, value = preset.value();
                boolean on = model.value().strip().equals(value);
                ui.region(id, px, py, pw, chip, Ui.CURSOR_HAND, () -> model.set(value));
                float hoverT = ui.ease("hover." + id, ui.hover(id)), onT = ui.ease("on." + id + "." + p.id(), on);
                // Flat: the chosen preset is a clearly lighter plate with bright text.
                Render2D.fillRound(gpu, px, py, pw, chip, 6, Ui.mix(Ui.mix(0xff1f1f1f, 0xff282828, hoverT), 0xff3a3a3a, onT));
                gpu.textMid(preset.label(), px + 9, py + chip / 2, 11, Ui.mix(Ui.TEXT_3, Ui.TEXT, Math.max(onT, hoverT)), GpuContext.MEDIUM);
            }
            px += pw + gap;
        }
        return py + chip - y;
    }

    void prompt(String title, String subtitle, String initial, String action, Consumer<String> done) {
        prompt(title, subtitle, initial, action, "Name", 80, done);
    }

    /** A one-line text prompt with its own placeholder and length limit (a web address, say). */
    void prompt(String title, String subtitle, String initial, String action, String placeholder, int maxLength, Consumer<String> done) {
        TextInput value = new TextInput(initial, maxLength, false);
        app.ui.bind("prompt.value", value);
        open(new Modal(title, subtitle, action) {
            float bodyHeight() { return 36; }
            List<String> fields() { return List.of("prompt.value"); }
            void body(float x, float y, float w) { app.ui.textField("prompt.value", value, x, y, w, 36, placeholder, 12.5f, 11, 0, true); }
            boolean submit() {
                if (value.isBlank()) return false;
                done.accept(value.value().strip());
                return true;
            }
        });
    }

    /** A yes-or-cancel question: {@code action} labels the button that runs {@code confirmed}. */
    void confirm(String title, String subtitle, String action, Runnable confirmed) {
        open(new Modal(title, subtitle, action) {
            float bodyHeight() { return 0; }
            void body(float x, float y, float w) { }
            boolean submit() {
                confirmed.run();
                return true;
            }
        });
    }

    /** Rows the project list shows at once; more scroll. */
    private static final int PROJECT_ROWS = 8;
    private float projectsScroll, projectsTarget;

    /**
     * Manage projects: every project in the index, the open one marked. A row opens its project; the trash button takes
     * it off the list (its workspace stays, so opening the folder again brings its team and chats back).
     */
    void projects() {
        projectsScroll = projectsTarget = 0;
        final float row = 48;
        String where = app.dataFolder() == null ? "." : " in " + shortPath(app.dataFolder()) + ".";
        open(new Modal("Projects", "Each project keeps its own team, chats and attachments" + where, "Done") {
            float width() { return 520; }
            boolean hasCancel() { return false; }
            float bodyHeight() { return Math.max(1, Math.min(PROJECT_ROWS, app.projects.entries(app.projectPath()).size())) * row - 4 + 44; }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                List<Projects.Entry> entries = app.projects.entries(app.projectPath());
                float viewH = bodyHeight() - 44, maxScroll = Math.max(0, entries.size() * row - 4 - viewH);
                projectsTarget = Ui.clamp(projectsTarget, 0, maxScroll);
                projectsScroll = ui.ease("projects.scroll", projectsTarget, 18);
                ui.region("projects.list", x, y, w, viewH, Ui.CURSOR_ARROW, null);
                gpu.clip(x - 2, y - 2, w + 4, viewH + 4);
                if (entries.isEmpty()) gpu.textMid("No projects yet: open a folder.", x + 12, y + row / 2, 12.5f, Ui.TEXT_3, GpuContext.REGULAR);
                for (int i = 0; i < entries.size(); i++) {
                    Projects.Entry e = entries.get(i);
                    float ry = y + i * row - projectsScroll;
                    if (ry + row < y || ry > y + viewH) continue;
                    String id = "projects.row." + i;
                    boolean current = e.path().equals(app.projectPath());
                    ui.region(id, x, ry, w - 40, row - 4, current ? Ui.CURSOR_ARROW : Ui.CURSOR_HAND, current ? null : () -> app.openProject(e.path()));
                    float hoverT = ui.ease("hover." + id, !current && ui.hover(id));
                    Render2D.fillRound(gpu, x, ry, w, row - 4, 8, current ? 0xff222222 : Ui.mix(0xff141414, 0xff1c1c1c, hoverT));
                    app.icons.draw(current ? "ui/check" : e.id() == null ? "ui/folder" : "ui/folder-git-2", x + 12, ry + (row - 4) / 2 - 7, 14, current ? Ui.TEXT : Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT));
                    float tx = x + 36, textW = w - 36 - 88;
                    gpu.textMid(gpu.ellipsize(e.name(), textW, 12.5f, GpuContext.MEDIUM), tx, ry + 15, 12.5f, current ? Ui.TEXT : Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT), GpuContext.MEDIUM);
                    String where = shortPath(e.path());
                    gpu.textMid(gpu.ellipsize(where, textW, 11, GpuContext.REGULAR), tx, ry + 31, 11, Ui.TEXT_3, GpuContext.REGULAR);
                    String detail = current ? "Open" : e.tool() != null ? e.tool() : e.id() == null ? "Found" : "";
                    if (!detail.isEmpty()) gpu.textMid(detail, x + w - 44 - gpu.textWidth(detail, 11, GpuContext.REGULAR), ry + (row - 4) / 2, 11, Ui.TEXT_3, GpuContext.REGULAR);
                    if (!current) ui.iconButton("projects.remove." + i, "trash-2", x + w - 36, ry + (row - 4) / 2 - 14, 28, 14, "Remove from the list", () -> {
                        app.projects.remove(e.path());
                        toast("Removed " + e.name() + " from the list", INFO);
                    });
                    ui.tooltip(id, e.path().toString());
                }
                gpu.unclip();
                ui.button("projects.open", "Open folder…", x, y + viewH + 12, 140, 32, false, true, () -> { closeNow(); app.chooseProject(); });
            }

            boolean submit() { return true; }
        });
    }

    /** Wheel over the project list. */
    void scrollProjects(double dy) { projectsTarget -= (float) dy * 48 * 1.5f; }

    // ── Team templates ────────────────────────────────────────────────────

    /** Rows the templates manager shows at once; more scroll. */
    private static final int TEMPLATE_ROWS = 6;
    private float templatesScroll, templatesTarget;
    /** The template whose delete button was clicked once, and when (a second click within 3 s deletes). */
    private String templateDeleteArmed;
    private double templateDeleteArmedAt = -10;
    /** The template being renamed in place, or null. */
    private String templateRenaming;

    /** Save layout as template: a name, and whether the project's name in names and roles becomes {project}. */
    void saveTemplate() {
        String project = app.projectName();
        int mentions = TeamTemplates.mentions(app.agents, app.layout, project);
        TextInput name = new TextInput(project + " team", TeamTemplates.MAX_NAME, false);
        app.ui.bind("template.name", name);
        boolean[] placeholders = {mentions > 0};
        String what = TeamTemplates.summary(app.agents.size(), app.layout.bubbles.size());
        open(new Modal("Save layout as template", "Keeps " + what + " with their settings and roles, and how the bubbles are arranged, for any project.", "Save") {
            float width() { return 440; }
            float bodyHeight() { return 36 + (mentions > 0 ? 12 + 34 + 8 + 16 : 0); }
            List<String> fields() { return List.of("template.name"); }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                ui.textField("template.name", name, x, y, w, 36, "Template name", 12.5f, 11, 0, true);
                if (mentions == 0) return;
                float fy = y + 36 + 12;
                String id = "template.placeholders";
                ui.region(id, x, fy, w, 34, Ui.CURSOR_HAND, () -> placeholders[0] = !placeholders[0]);
                float hoverT = ui.ease("hover." + id, ui.hover(id));
                Render2D.fillRound(gpu, x, fy, w, 34, 9, Ui.mix(0xff141414, 0xff1a1a1a, hoverT));
                String label = gpu.ellipsize("Use the project's name in place of “" + project + "”", w - 12 - 28 - 24, 12.5f, GpuContext.REGULAR);
                gpu.textMid(label, x + 12, fy + 17, 12.5f, Ui.TEXT, GpuContext.REGULAR);
                toggleSwitch(x + w - 12 - 28, fy + 17, ui.ease("template.placeholders.on", placeholders[0]), ui.hover(id), false);
                String hint = placeholders[0]
                        ? mentions + (mentions == 1 ? " name or role says " : " names and roles say ") + project + ": in another project they'll say its name"
                        : "Names and roles are kept word for word";
                gpu.textMid(gpu.ellipsize(hint, w, 11, GpuContext.REGULAR), x, fy + 34 + 8 + 8, 11, Ui.TEXT_4, GpuContext.REGULAR);
            }

            boolean submit() {
                String problem = TeamTemplates.nameProblem(name.value());
                if (problem != null) { toast(problem, WARN); return false; }
                String chosen = name.value().strip();
                TeamTemplates.Template existing = app.templates.byName(chosen);
                if (existing != null) {
                    boolean generic = placeholders[0];
                    confirm("Replace “" + existing.name() + "”?", "A template with this name exists (" + TeamTemplates.summary(existing.agents().size(), existing.bubbles().size())
                            + "). Replace it with the current layout?", "Replace", () -> app.saveTemplate(chosen, generic, true));
                    return false;
                }
                return app.saveTemplate(chosen, placeholders[0], false) != null;
            }
        });
    }

    /** The templates manager: apply a template (replace the team or add beside it), rename or delete one, or save a new one. */
    void templates() {
        templatesScroll = templatesTarget = 0;
        templateRenaming = null;
        templateDeleteArmed = null;
        final float row = 56;
        TextInput renameInput = new TextInput("", TeamTemplates.MAX_NAME, false);
        app.ui.bind("templates.rename", renameInput);
        open(new Modal("Team templates", "Saved layouts work in any project. Replace this project's team with one, or add one beside it.", "Done") {
            float width() { return 660; }
            boolean hasCancel() { return false; }
            float bodyHeight() { return Math.max(2, Math.min(TEMPLATE_ROWS, app.templates.list().size())) * row - 4 + 44; }
            List<String> fields() { return templateRenaming == null ? List.of() : List.of("templates.rename"); }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                List<TeamTemplates.Template> list = app.templates.list();
                float viewH = bodyHeight() - 44, maxScroll = Math.max(0, list.size() * row - 4 - viewH);
                templatesTarget = Ui.clamp(templatesTarget, 0, maxScroll);
                templatesScroll = ui.ease("templates.scroll", templatesTarget, 18);
                ui.region("templates.list", x, y, w, viewH, Ui.CURSOR_ARROW, null);
                if (list.isEmpty()) {
                    Render2D.fillRound(gpu, x, y, w, viewH, 8, 0xff121212);
                    String title = "No templates yet", sub = "Save this team's layout, then start any project from it.";
                    gpu.textMid(title, x + (w - gpu.textWidth(title, 12.5f, GpuContext.MEDIUM)) / 2, y + viewH / 2 - 9, 12.5f, Ui.TEXT_2, GpuContext.MEDIUM);
                    gpu.textMid(sub, x + (w - gpu.textWidth(sub, 11.5f, GpuContext.REGULAR)) / 2, y + viewH / 2 + 10, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
                }
                String busy = app.busy ? "Replacing the team waits until nothing is running" : null;
                if (templateDeleteArmed != null && ui.time - templateDeleteArmedAt < 3) ui.wake(templateDeleteArmedAt + 3);
                gpu.clip(x - 2, y - 2, w + 4, viewH + 4);
                for (int i = 0; i < list.size(); i++) {
                    TeamTemplates.Template t = list.get(i);
                    float ry = y + i * row - templatesScroll, rh = row - 4, cy = ry + rh / 2;
                    if (ry + row < y || ry > y + viewH) continue;
                    String id = "templates.row." + i;
                    boolean renaming = t.id().equals(templateRenaming);
                    ui.region(id, x, ry, w, rh, Ui.CURSOR_ARROW, null);
                    float hoverT = ui.ease("hover." + id, ui.hover(id) || renaming);
                    Render2D.fillRound(gpu, x, ry, w, rh, 8, Ui.mix(0xff141414, 0xff1b1b1b, hoverT));
                    app.icons.draw("ui/layout-template", x + 14, cy - 7, 14, Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT));
                    float tx = x + 40;

                    // Right to left: delete, rename, Replace, Add.
                    float bx = x + w - 8 - 30;
                    boolean armed = t.id().equals(templateDeleteArmed) && ui.time - templateDeleteArmedAt < 3;
                    ui.iconButton("templates.delete." + i, "trash-2", bx, cy - 15, 30, 15, armed ? "Click again to delete" : "Delete template", () -> {
                        if (t.id().equals(templateDeleteArmed) && ui.time - templateDeleteArmedAt < 3) {
                            templateDeleteArmed = null;
                            try {
                                app.templates.delete(t.id());
                                toast("Deleted template “" + t.name() + "”", OK);
                            } catch (java.io.IOException e) {
                                toast("Couldn't delete the template: " + e.getMessage(), ERROR);
                            }
                        } else {
                            templateDeleteArmed = t.id();
                            templateDeleteArmedAt = ui.time;
                        }
                    }, armed, armed ? Ui.RED : Ui.TEXT_3);
                    bx -= 32;
                    ui.iconButton("templates.rename." + i, renaming ? "check" : "pencil", bx, cy - 15, 30, 15, renaming ? "Rename\tEnter" : "Rename", () -> {
                        if (renaming) commitRename();
                        else startRename(t, renameInput);
                    }, false, Ui.TEXT_3);
                    float rw = gpu.textWidth("Replace", 12, GpuContext.MEDIUM) + 24, aw = gpu.textWidth("Add", 12, GpuContext.MEDIUM) + 28;
                    bx -= 8 + rw;
                    ui.button("templates.replace." + i, "Replace", bx, cy - 15, rw, 30, false, busy == null, () -> replaceTeamWith(t));
                    ui.tooltip("templates.replace." + i, busy != null ? busy : "Make this template the whole team");
                    bx -= 6 + aw;
                    ui.button("templates.add." + i, "Add", bx, cy - 15, aw, 30, false, true, () -> {
                        if (app.applyTemplate(t.id(), TeamTemplates.Mode.ADD) != null) closeNow();
                    });
                    ui.tooltip("templates.add." + i, "Add its bubbles beside the team, under the main bubble");

                    float textW = bx - 12 - tx;
                    if (renaming) {
                        ui.textField("templates.rename", renameInput, tx - 6, cy - 16, textW + 6, 32, "Template name", 12.5f, 6, 0, true);
                    } else {
                        gpu.textMid(gpu.ellipsize(t.name(), textW, 12.5f, GpuContext.MEDIUM), tx, ry + 17, 12.5f, Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT), GpuContext.MEDIUM);
                        String detail = TeamTemplates.summary(t.agents().size(), t.bubbles().size());
                        if (t.project() != null && !t.project().isBlank()) detail += "   from " + t.project();
                        if (t.created() > 0) detail += "   " + savedOn(t.created());
                        gpu.textMid(gpu.ellipsize(detail, textW, 11, GpuContext.REGULAR), tx, ry + 35, 11, Ui.TEXT_3, GpuContext.REGULAR);
                    }
                }
                gpu.unclip();
                ui.button("templates.save", "Save current layout…", x, y + viewH + 12, gpu.textWidth("Save current layout…", 12, GpuContext.MEDIUM) + 28, 32, false, true, () -> {
                    closeNow();
                    saveTemplate();
                });
            }

            boolean submit() {
                if (templateRenaming != null) { commitRename(); return false; }
                return true;
            }

            private void startRename(TeamTemplates.Template t, TextInput input) {
                templateRenaming = t.id();
                input.set(t.name());
                input.selectAll();
                app.ui.focus("templates.rename");
            }

            private void commitRename() {
                String id = templateRenaming;
                TeamTemplates.Template t = id == null ? null : app.templates.byId(id);
                templateRenaming = null;
                app.ui.focus(null);
                if (t == null || renameInput.value().strip().equals(t.name())) return;
                String problem = TeamTemplates.nameProblem(renameInput.value());
                if (problem != null) { toast(problem, WARN); return; }
                try {
                    app.templates.rename(id, renameInput.value());
                    toast("Renamed to “" + renameInput.value().strip() + "”", OK);
                } catch (java.io.IOException e) {
                    toast(e.getMessage(), WARN);
                }
            }
        });
    }

    /** Asks before a template replaces the whole team (its agents' chats go too). */
    void replaceTeamWith(TeamTemplates.Template t) {
        confirm("Replace the team with “" + t.name() + "”?",
                "The current " + TeamTemplates.summary(app.agents.size(), app.layout.bubbles.size()) + " and their chats go away. Save them as a template first to keep them.",
                "Replace team", () -> app.applyTemplate(t.id(), TeamTemplates.Mode.REPLACE));
    }

    /** Wheel over the templates list. */
    void scrollTemplates(double dy) { templatesTarget -= (float) dy * 56 * 1.5f; }

    /** "14 Sep", with the year when it isn't this one. */
    static String savedOn(long millis) {
        java.time.LocalDate day = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        boolean thisYear = day.getYear() == java.time.LocalDate.now().getYear();
        return day.format(java.time.format.DateTimeFormatter.ofPattern(thisYear ? "d MMM" : "d MMM yyyy", Locale.ENGLISH));
    }

    /** A path with the home folder shown as ~. */
    static String shortPath(java.nio.file.Path path) {
        String home = System.getProperty("user.home");
        String text = path.toString();
        return home != null && !home.isEmpty() && text.startsWith(home + "/") ? "~" + text.substring(home.length()) : text;
    }

    /** Rows the Connections dialog shows at once; more scroll. */
    private static final int CHOOSER_ROWS = 7;
    private float chooserScroll, chooserTarget;

    /** One row of the Connections dialog: ticked, the connection's mode, and for Hierarchy/Both whether the other bubble controls this one. */
    private static final class LinkRow {
        boolean on, otherControls;
        BubbleLayout.Link mode = BubbleLayout.Link.HIERARCHY;
        /** A refusal to show in the detail line for a few seconds (a disabled segment was clicked). */
        String notice;
        double noticeAt = -10;
    }

    private static final String[] LINK_LABELS = {"Hierarchy", "Both", "Talk"};
    private static final String[] LINK_TIPS = {"Hierarchy: hands jobs down, no questions", "Hierarchy + communication: hands jobs down, and both sides can ask each other for help",
            "Communication only: both sides can ask each other for help, no jobs"};

    /** The connections the dialog would save: controllers in the order they were ticked, then the rest in layout order. */
    private static List<BubbleLayout.Edge> pendingEdges(BubbleLayout layout, BubbleLayout.Bubble b, Map<String, LinkRow> rows, Collection<String> order, String except) {
        List<BubbleLayout.Edge> edges = new ArrayList<>();
        for (String id : order) {
            LinkRow r = rows.get(id);
            if (r != null && r.on && r.otherControls && r.mode != BubbleLayout.Link.TALK && !id.equals(except)) edges.add(new BubbleLayout.Edge(id, r.mode, true));
        }
        for (BubbleLayout.Bubble o : layout.bubbles) {
            LinkRow r = rows.get(o.id);
            if (r == null || !r.on || o.id.equals(except)) continue;
            if (r.mode != BubbleLayout.Link.TALK && r.otherControls) continue;
            edges.add(new BubbleLayout.Edge(o.id, r.mode, r.otherControls));
        }
        return edges;
    }

    /**
     * Why each direction between {@code b} and {@code other} would be refused with the other ticked rows applied (so two
     * ticks can't loop together): {whyOtherControls, whyThisControls}.
     */
    private static String[] directions(BubbleLayout layout, BubbleLayout.Bubble b, BubbleLayout.Bubble other, Map<String, LinkRow> rows, Collection<String> order) {
        BubbleLayout scratch = new BubbleLayout();
        TeamTemplates.copy(layout, scratch);
        BubbleLayout.Bubble sb = scratch.byId(b.id), so = scratch.byId(other.id);
        List<BubbleLayout.Edge> edges = pendingEdges(layout, b, rows, order, other.id);
        try {
            scratch.applyConnections(sb, edges);
        } catch (IllegalArgumentException e) {
            // The other ticks don't fit together yet: apply what does, one at a time.
            try { scratch.applyConnections(sb, List.of()); } catch (IllegalArgumentException ignored) { }
            for (BubbleLayout.Edge edge : edges) {
                BubbleLayout.Bubble o = scratch.byId(edge.other());
                try {
                    if (edge.mode() == BubbleLayout.Link.TALK || !edge.otherControls()) scratch.setConnection(sb, o, edge.mode());
                    else scratch.setConnection(o, sb, edge.mode());
                } catch (IllegalArgumentException ignored) { }
            }
        }
        scratch.setConnection(sb, so, null);
        return new String[]{scratch.whyNotParent(sb, so), scratch.whyNotParent(so, sb)};
    }

    /**
     * Connections: every other bubble, ticked when it's connected to {@code b}, with how (Hierarchy, Hierarchy +
     * communication, Communication) and, for the first two, who controls whom. A direction that would loop (with the other
     * ticks applied) is refused with its reason; Save applies the whole set at once (BubbleLayout#applyConnections).
     */
    void connections(BubbleLayout.Bubble b) {
        BubbleLayout layout = app.layout;
        List<BubbleLayout.Bubble> choices = layout.bubbles.stream().filter(o -> o != b).toList();
        if (choices.isEmpty()) { toast("Create another bubble first.", INFO); return; }
        Map<String, LinkRow> rows = new HashMap<>();
        LinkedHashSet<String> order = new LinkedHashSet<>();
        for (BubbleLayout.Bubble o : choices) rows.put(o.id, new LinkRow());
        for (BubbleLayout.Connection c : layout.connections(b)) {
            BubbleLayout.Bubble other = c.other(b);
            LinkRow r = rows.get(other.id);
            if (r == null) continue;
            r.on = true;
            r.mode = c.mode();
            r.otherControls = c.child() == b;
            if (r.otherControls) order.add(other.id);
        }
        List<BubbleLayout.Edge> initial = pendingEdges(layout, b, rows, order, null);
        chooserScroll = chooserTarget = 0;
        final float row = 56;
        open(new Modal("Connections", "Tick a bubble to connect it to “" + b.name + "”, then choose how. Hierarchy hands jobs down; communication lets the agents on both sides ask each other for help.", "Save") {
            float width() { return 540; }
            float bodyHeight() { return Math.min(CHOOSER_ROWS, choices.size()) * row - 4; }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                float viewH = bodyHeight(), maxScroll = Math.max(0, choices.size() * row - 4 - viewH);
                chooserTarget = Ui.clamp(chooserTarget, 0, maxScroll);
                chooserScroll = ui.ease("chooser.scroll", chooserTarget, 18);
                ui.region("conn.list", x, y, w, viewH, Ui.CURSOR_ARROW, null);
                gpu.clip(x - 2, y - 2, w + 4, viewH + 4);
                List<String> controllers = new ArrayList<>();
                for (BubbleLayout.Edge e : pendingEdges(layout, b, rows, order, null)) if (e.otherControls() && e.mode() != BubbleLayout.Link.TALK) controllers.add(e.other());
                for (int i = 0; i < choices.size(); i++) {
                    BubbleLayout.Bubble o = choices.get(i);
                    float ry = y + i * row - chooserScroll, rh = row - 4;
                    if (ry + row < y || ry > y + viewH) continue;
                    LinkRow r = rows.get(o.id);
                    String id = "conn." + i;
                    String[] why = directions(layout, b, o, rows, order);
                    boolean hierarchyOk = why[0] == null || why[1] == null;
                    // A ticked hierarchy row whose direction the other ticks now refuse turns to the allowed one.
                    if (r.on && r.mode != BubbleLayout.Link.TALK && why[r.otherControls ? 0 : 1] != null && hierarchyOk) setDirection(r, o, why[0] == null, order);
                    String refused = r.on && r.mode != BubbleLayout.Link.TALK && !hierarchyOk ? why[r.otherControls ? 0 : 1] : null;
                    ui.region(id, x, ry, w, rh, Ui.CURSOR_HAND, () -> {
                        if (r.on) { r.on = false; order.remove(o.id); return; }
                        r.on = true;
                        if (why[0] == null) { r.mode = BubbleLayout.Link.HIERARCHY; setDirection(r, o, true, order); }
                        else if (why[1] == null) { r.mode = BubbleLayout.Link.HIERARCHY; setDirection(r, o, false, order); }
                        else r.mode = BubbleLayout.Link.TALK;
                    });
                    float hoverT = ui.ease("hover." + id, ui.hover(id)), onT = ui.ease("on." + id + "." + o.id, r.on);
                    Render2D.fillRound(gpu, x, ry, w, rh, 8, Ui.mix(Ui.mix(0xff141414, 0xff1a1a1a, hoverT), 0xff1f1f1f, onT));
                    float bx = x + 12, by = ry + rh / 2 - 8;
                    Render2D.fillRound(gpu, bx, by, 16, 16, 4.5f, Ui.mix(Ui.mix(0xff333333, 0xff3c3c3c, hoverT), 0xffe9e9e9, onT));
                    if (onT > .01f) app.icons.draw("ui/check", bx + 2, by + 2, 12, Ui.alpha(0xff0a0a0a, onT));
                    float tx = bx + 16 + 12, segW = 62, segH = 24, segX = x + w - 12 - segW * 3, segY = ry + (rh - segH) / 2;
                    float textRight = r.on ? segX - 8 - 24 - 12 : x + w - 90;
                    String detail;
                    boolean warn = false;
                    if (r.notice != null && ui.time - r.noticeAt < 3) { detail = r.notice; warn = true; ui.wake(r.noticeAt + 3); }
                    else if (refused != null) { detail = refused; warn = true; }
                    else if (!r.on) detail = null;
                    else if (r.mode == BubbleLayout.Link.TALK) detail = "Can ask each other for help";
                    else {
                        detail = r.otherControls ? "Controls “" + b.name + "”" + (controllers.size() >= 2 && controllers.getFirst().equals(o.id) ? " · main controller" : "")
                                : "Takes jobs from “" + b.name + "”";
                        if (r.mode == BubbleLayout.Link.BOTH) detail += " · can ask each other";
                    }
                    float nameY = detail == null ? ry + rh / 2 : ry + 18;
                    gpu.textMid(gpu.ellipsize(o.name, textRight - tx, 12.5f, GpuContext.REGULAR), tx, nameY, 12.5f, Ui.mix(Ui.TEXT_2, Ui.TEXT, Math.max(onT, hoverT)), GpuContext.REGULAR);
                    if (detail != null) gpu.textMid(gpu.ellipsize(detail, textRight - tx, 11, GpuContext.REGULAR), tx, ry + 36, 11, warn ? Ui.mix(Ui.AMBER, Ui.TEXT_3, .45f) : Ui.TEXT_3, GpuContext.REGULAR);
                    if (!r.on) {
                        int count = o.members.size();
                        String members = count + (count == 1 ? " agent" : " agents");
                        gpu.textMid(members, x + w - 12 - gpu.textWidth(members, 11, GpuContext.REGULAR), ry + rh / 2, 11, Ui.TEXT_3, GpuContext.REGULAR);
                        continue;
                    }
                    // How: three segments, and for hierarchy a swap of who controls whom.
                    BubbleLayout.Link[] modes = BubbleLayout.Link.values();
                    Render2D.fillRound(gpu, segX, segY, segW * 3, segH, 6, 0xff2a2a2a);
                    for (int k = 0; k < 3; k++) {
                        BubbleLayout.Link mode = modes[k];
                        String seg = id + ".seg." + k;
                        boolean disabled = mode != BubbleLayout.Link.TALK && !hierarchyOk;
                        String reason = disabled ? (why[0] != null ? why[0] : why[1]) : null;
                        float sx = segX + k * segW;
                        ui.region(seg, sx, segY, segW, segH, disabled ? Ui.CURSOR_ARROW : Ui.CURSOR_HAND, () -> {
                            if (disabled) { r.notice = reason; r.noticeAt = app.ui.time; return; }
                            BubbleLayout.Link was = r.mode;
                            r.mode = mode;
                            if (mode != BubbleLayout.Link.TALK && (was == BubbleLayout.Link.TALK || why[r.otherControls ? 0 : 1] != null)) setDirection(r, o, why[0] == null, order);
                        });
                        ui.tooltip(seg, disabled ? reason : LINK_TIPS[k]);
                        boolean selected = r.mode == mode;
                        float segHover = ui.ease("hover." + seg, !disabled && ui.hover(seg)), selT = ui.ease("sel." + seg + "." + o.id, selected);
                        gpu.pushOpacity(disabled ? .45f : 1);
                        if (segHover > .01f && selT < .99f) Render2D.fillRound(gpu, sx, segY, segW, segH, 6, Ui.alpha(0xff333333, segHover));
                        if (selT > .01f) Render2D.fillRound(gpu, sx, segY, segW, segH, 6, Ui.alpha(0xffe9e9e9, selT));
                        String label = LINK_LABELS[k];
                        gpu.textMid(label, sx + (segW - gpu.textWidth(label, 11.5f, GpuContext.MEDIUM)) / 2, segY + segH / 2, 11.5f, Ui.mix(Ui.TEXT_2, 0xff0a0a0a, selT), GpuContext.MEDIUM);
                        gpu.popOpacity();
                    }
                    if (r.mode != BubbleLayout.Link.TALK) {
                        String swap = id + ".swap";
                        String reverse = why[r.otherControls ? 1 : 0];
                        float sw = 24, sx = segX - 8 - sw;
                        ui.region(swap, sx, segY, sw, segH, reverse == null ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, () -> {
                            if (reverse != null) { r.notice = reverse; r.noticeAt = app.ui.time; return; }
                            setDirection(r, o, !r.otherControls, order);
                        });
                        ui.tooltip(swap, reverse == null ? "Swap who controls whom" : reverse);
                        float swapHover = ui.ease("hover." + swap, reverse == null && ui.hover(swap));
                        gpu.pushOpacity(reverse == null ? 1 : .45f);
                        Render2D.fillRound(gpu, sx, segY, sw, segH, 6, Ui.mix(0xff2a2a2a, 0xff383838, swapHover));
                        app.icons.draw("ui/arrow-up-down", sx + (sw - 13) / 2, segY + (segH - 13) / 2, 13, Ui.mix(Ui.TEXT_2, Ui.TEXT, swapHover));
                        gpu.popOpacity();
                    }
                }
                gpu.unclip();
            }

            boolean submit() {
                List<BubbleLayout.Edge> edges = pendingEdges(layout, b, rows, order, null);
                if (edges.equals(initial)) return true;
                List<BubbleLayout.Connection> before = layout.connections(b);
                if (!app.change(() -> layout.applyConnections(b, edges), null)) return false;
                String message = BubbleLayout.connectionsMessage(b, before, layout.connections(b));
                if (message != null) toast(message, OK);
                return true;
            }
        });
    }

    /** Points a hierarchy row one way: the other bubble controls this one (joining the controllers' order last) or not. */
    private static void setDirection(LinkRow r, BubbleLayout.Bubble other, boolean otherControls, LinkedHashSet<String> order) {
        r.otherControls = otherControls;
        if (otherControls) order.add(other.id); else order.remove(other.id);
    }

    /** Wheel over the Connections dialog's list. */
    void scrollConnections(double dy) { chooserTarget -= (float) dy * 56 * 1.5f; }

    void help() {
        String[][] rows = {
                {"Click", "Select an agent or bubble and open its chat"},
                {"Double-click", "Edit agent, rename bubble or add agent"},
                {"Drag agent", "Move it into another bubble, or out to start one"},
                {"Drag link handle", "Give a bubble power over another"},
                {"Drag talk handle", "Let two bubbles' agents ask each other for help"},
                {"Right-click a link", "Change or remove a connection"},
                {"Right-click", "Team actions for agents, bubbles and code"},
                {"Shift-click / Shift-drag", "Select several agents"},
                {"Middle-drag / Scroll", "Pan and zoom the canvas"},
                {"E / G / F", "Edit agent, new bubble, fit team"},
                {"Del", "Remove the selected agent"},
                {"Ctrl C / X / V", "Copy, cut and paste agents (pastes under the pointer)"},
                {"Ctrl D", "Duplicate the selected agents"},
                {"Enter / Ctrl ↵", "Write a message, then send it"},
                {"Ctrl Tab", "Switch between Team and Code"},
                {"Ctrl S", "Save team (or the open file in Code)"},
                {"Ctrl B", "Build with the chosen configuration (Live, Build tab)"},
                {"Ctrl + / − / 0", "Interface scale"},
                {"Alt + letter / F10", "Open a menu of the menu bar"},
                {"Ctrl Alt S / Alt F12", "Settings, terminal"},
        };
        open(new Modal("Shortcuts", "Everything on the canvas also lives in the right-click menu.", "Done") {
            float width() { return 480; }
            float bodyHeight() { return rows.length * 28 - 6; }
            boolean hasCancel() { return false; }

            void body(float x, float y, float w) {
                GpuContext gpu = app.gpu;
                for (int i = 0; i < rows.length; i++) {
                    float ry = y + i * 28;
                    float kx = x;
                    for (String part : rows[i][0].split(" / ")) {
                        float kw = gpu.textWidth(part, 11, GpuContext.MEDIUM) + 14;
                        Render2D.fillRound(gpu, kx, ry, kw, 21, 5, 0xff232323);
                        gpu.textMid(part, kx + 7, ry + 10.5f, 11, Ui.TEXT, GpuContext.MEDIUM);
                        kx += kw + 5;
                    }
                    gpu.textMid(rows[i][1], x + 176, ry + 10.5f, 12, Ui.TEXT_2, GpuContext.REGULAR);
                }
            }

            boolean submit() { return true; }
        });
    }

    void settings() {
        float[] scales = {.9f, 1f, 1.1f, 1.25f, 1.5f};
        open(new Modal("Settings", "Scale follows your display automatically; adjust it to taste.", "Done") {
            final boolean nvidia = GpuChoice.nvidiaVendor().isPresent();
            // Three of the rows are about a team; Claude mode has none, so it shows a shorter dialog.
            float bodyHeight() { int rows = (nvidia ? 14 : 13) - (app.claudeMode() ? 1 : 0); return rows * (20 + 36) + (rows - 1) * 18; }
            boolean hasCancel() { return false; }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                // Per project: a team that coworks, or plain Claude Code sessions with nothing of Pointbridge in them.
                float fy = label("This project works as", x, y);
                hint(app.claudeMode() ? "One session per folder, nothing added" : "Agents, bubbles, plans and reports", x, w, fy, TEXT_HINT);
                ui.segmented("settings.mode", new String[][]{{"Team", "ui/network"}, {"Claude", "ui/message-square"}}, app.claudeMode() ? 1 : 0, x, fy, w, 36, i -> {
                    String refused = app.setClaudeMode(i == 1);
                    if (refused != null) toast(refused, WARN);
                });
                // Claude mode only: how much of Pointbridge is drawn around a session's terminal.
                if (app.claudeMode()) {
                    // A session is the same conversation either way; this is the window it opens in.
                    fy = label("New sessions open as", x, fy + 54);
                    hint(ClaudeSessions.TERMINAL.equals(app.sessionView)
                            ? "Claude Code's own screen, in a terminal"
                            : "Pointbridge's chat, driving the same session", x, w, fy, TEXT_HINT);
                    ui.segmented("settings.view", new String[][]{{"Chat", "ui/message-square"}, {"Terminal", "ui/square-terminal"}},
                            ClaudeSessions.TERMINAL.equals(app.sessionView) ? 1 : 0, x, fy, w, 36,
                            i -> app.setSessionView(i == 1 ? ClaudeSessions.TERMINAL : ClaudeSessions.CHAT));
                    fy = label("Session terminal", x, fy + 54);
                    hint(app.sessionChrome ? "Toolbar, resume picker and the CLI's own menus"
                                           : "The terminal and nothing else", x, w, fy, TEXT_HINT);
                    ui.segmented("settings.chrome", new String[][]{{"Wrapped", "ui/layout-template"}, {"Plain", "ui/square-terminal"}},
                            app.sessionChrome ? 0 : 1, x, fy, w, 36, i -> app.setSessionChrome(i == 0));
                }
                fy = label("Theme", x, fy + 54);
                themePicker(x, fy, w);
                fy = label("Interface scale", x, fy + 54);
                String[][] options = new String[scales.length][];
                int selected = 0;
                for (int i = 0; i < scales.length; i++) {
                    options[i] = new String[]{Math.round(scales[i] * 100) + "%"};
                    if (Math.abs(scales[i] - app.zoom) < Math.abs(scales[selected] - app.zoom)) selected = i;
                }
                ui.segmented("settings.scale", options, selected, x, fy, w, 36, i -> app.setZoom(scales[i]));
                fy = label("Motion", x, fy + 54);
                ui.segmented("settings.motion", new String[][]{{"Full", "ui/sparkles"}, {"Reduced", "ui/square"}}, app.reducedMotion ? 1 : 0, x, fy, w, 36, i -> app.setReducedMotion(i == 1));
                // Interaction draws at this rate; an idle window draws nothing and an unfocused one at most 20 fps.
                fy = label("Frame rate while in use", x, fy + 54);
                String[][] caps = new String[FramePacer.CAPS.length][];
                int cap = 1;
                for (int i = 0; i < caps.length; i++) {
                    caps[i] = new String[]{FramePacer.CAPS[i] <= 0 ? "Display" : FramePacer.CAPS[i] + " fps"};
                    if (FramePacer.CAPS[i] == app.pacer.cap) cap = i;
                }
                ui.segmented("settings.fps", caps, cap, x, fy, w, 36, i -> app.setFrameCap(FramePacer.CAPS[i]));
                if (nvidia) {
                    fy = label("Graphics (applies after a restart)", x, fy + 54);
                    ui.segmented("settings.gpu", new String[][]{{"Integrated"}, {"NVIDIA"}}, GpuChoice.NVIDIA.equals(app.gpuChoice) ? 1 : 0, x, fy, w, 36,
                            i -> app.setGpuChoice(i == 1 ? GpuChoice.NVIDIA : GpuChoice.INTEGRATED));
                    ui.tooltip("settings.gpu", "Drawing now on " + app.renderer);
                }
                // Worktrees, wrapped agents and discussions are team settings: in Claude mode there is nothing for them to act on.
                if (!app.claudeMode()) {
                    fy = label("Team runs work in", x, fy + 54);
                    ui.segmented("settings.isolate", new String[][]{{"Isolated worktree", "ui/git-branch"}, {"Project folder", "ui/folder"}}, app.isolateRuns ? 0 : 1, x, fy, w, 36, i -> app.setIsolateRuns(i == 0));
                    // New Claude agents can start unwrapped: their chat is a Claude Code session with its own memory and commands.
                    fy = label("New Claude agents", x, fy + 54);
                    hint(app.nativeDefault ? "Their own memory, skills and / commands" : "Pointbridge's prompt, role and rules", x, w, fy, TEXT_HINT);
                    ui.segmented("settings.native", new String[][]{{"Pointbridge team"}, {"Native Claude Code"}}, app.nativeDefault ? 1 : 0, x, fy, w, 36,
                            i -> app.setNativeDefault(i == 1));
                    fy = label("Bubble discussions", x, fy + 54);
                    ui.segmented("settings.rounds", new String[][]{{"Direct"}, {"1 round"}, {"2 rounds"}}, Math.min(2, app.discussionRounds), x, fy, w, 36, app::setDiscussionRounds);
                }
                // What agents did (thinking, searches, reads, edits, commands) under their messages; running turns show live unless hidden.
                fy = label("Agent work in chats", x, fy + 54);
                ui.segmented("settings.process", new String[][]{{"Collapsed", "ui/chevron-right"}, {"Expanded", "ui/chevron-down"}, {"Hidden", "ui/x"}}, app.processView, x, fy, w, 36, app::setProcessView);
                // Grey suggestions in the code editor from a model running in Ollama on this PC; Tab accepts.
                if (!app.smoke()) InlineCompletion.refresh(ui.time, 10, InlineCompletion.base(), () -> app.post(() -> { }));
                fy = label("AI code completion", x, fy + 54);
                List<String> aiModels = InlineCompletion.models();
                if (!InlineCompletion.reachable()) hint("Ollama isn't running on this PC", x, w, fy, TEXT_HINT);
                else if (aiModels.isEmpty()) hint("Pull a code model with ollama pull", x, w, fy, TEXT_HINT);
                else hint("On this PC; Tab accepts", x, w, fy, TEXT_HINT);
                if (aiModels.isEmpty()) {
                    ui.segmented("settings.ai", new String[][]{{"Off"}, {"On"}}, app.aiCompletion ? 1 : 0, x, fy, w, 36, i -> app.setAiCompletion(i == 1));
                } else {
                    String[][] aiOptions = new String[aiModels.size() + 1][];
                    aiOptions[0] = new String[]{"Off"};
                    int aiSelected = 0;
                    for (int i = 0; i < aiModels.size(); i++) {
                        aiOptions[i + 1] = new String[]{InlineCompletion.shortLabel(aiModels.get(i))};
                        if (app.aiCompletion && aiModels.get(i).equals(app.aiModel)) aiSelected = i + 1;
                    }
                    if (app.aiCompletion && aiSelected == 0) aiSelected = 1;
                    ui.segmented("settings.ai", aiOptions, aiSelected, x, fy, w, 36, i -> {
                        if (i == 0) { app.setAiCompletion(false); return; }
                        app.setAiModel(aiModels.get(i - 1));
                        if (!app.aiCompletion) app.setAiCompletion(true);
                    });
                }
                fy = label("AI suggestion length", x, fy + 54);
                String[][] lengths = new String[InlineCompletion.LINE_CHOICES.length][];
                int lengthSelected = 0;
                for (int i = 0; i < lengths.length; i++) {
                    int n = InlineCompletion.LINE_CHOICES[i];
                    lengths[i] = new String[]{n == 1 ? "1 line" : "Up to " + n + " lines"};
                    if (n == app.aiLines) lengthSelected = i;
                }
                ui.segmented("settings.ai.lines", lengths, lengthSelected, x, fy, w, 36, i -> app.setAiLines(InlineCompletion.LINE_CHOICES[i]));
                fy = label("Canvas backdrop", x, fy + 54);
                ui.segmented("settings.backdrop", new String[][]{{"Gravity"}, {"Smoke"}, {"Grain"}, {"Contours"}, {"Plain"}}, app.backdrop, x, fy, w, 36, app::setBackdrop);
                fy = label("Sounds", x, fy + 54);
                ui.segmented("settings.sounds", new String[][]{{"Off"}, {"Quiet"}, {"Normal"}}, app.sounds, x, fy, w, 36, app::setSounds);
                fy = label("Project data", x, fy + 54);
                // Where every project's team, chats and attachments live; Change… moves them.
                Render2D.fillRound(app.gpu, x, fy, w, 36, 8, 0xff0b0b0b);
                String where = app.dataFolder() == null ? "Not saved (demo)" : shortPath(app.dataFolder());
                app.gpu.textMid(app.gpu.ellipsize(where, w - 24 - 104, 12, GpuContext.REGULAR), x + 12, fy + 18, 12, Ui.TEXT_2, GpuContext.REGULAR);
                ui.region("settings.data", x, fy, w - 104, 36, Ui.CURSOR_ARROW, null);
                if (app.dataFolder() != null) ui.tooltip("settings.data", app.dataFolder().toString());
                ui.button("settings.data.change", "Change…", x + w - 96, fy + 4, 92, 28, false, app.dataFolder() != null, app::chooseDataFolder);
            }

            boolean submit() { return true; }
        });
    }

    /** Pairing code cache: the QR code for the last link shown. */
    private String qrPayload;
    private QrCode qr;
    private double resetArmedAt = -10;

    /** Phone access: on/off, the pairing QR code, where the phone connects and whether it has. */
    void phone() {
        RemoteServer remote = app.remote;
        if (remote == null) return;
        resetArmedAt = -10;
        final float code = 212;
        open(new Modal("Connect phone", "Scan this with the Pointbridge app. Your phone and this PC need Tailscale on the same account.", "Done") {
            float bodyHeight() { return 56 + 18 + code + 16 + 40 + 16 + 30 + screenSectionHeight(remote) + TERMINAL_SECTION; }
            boolean hasCancel() { return false; }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                float fy = label("Phone access", x, y);
                ui.segmented("phone.access", new String[][]{{"Off"}, {"On"}}, remote.enabled() ? 1 : 0, x, fy, w, 36, i -> remote.setEnabled(i == 1));
                fy += 36 + 18;

                float cx = x + (w - code) / 2;
                String link = remote.enabled() ? remote.pairingUrl() : null;
                if (link != null) {
                    if (!link.equals(qrPayload)) { qrPayload = link; qr = QrCode.encode(link); }
                    drawQr(qr, cx, fy, code);
                } else {
                    Render2D.fillRound(gpu, cx, fy, code, code, 12, 0xff0f0f0f);
                    String empty = remote.enabled() ? "No pairing code yet" : "Turn on phone access";
                    gpu.textMid(empty, cx + (code - gpu.textWidth(empty, 12, GpuContext.REGULAR)) / 2, fy + code / 2, 12, Ui.TEXT_3, GpuContext.REGULAR);
                }
                fy += code + 16;

                String address = remote.enabled() && remote.address() != null ? remote.address() : "\u2014";
                gpu.textMid(address, x + (w - gpu.textWidth(address, 12.5f, GpuContext.MEDIUM)) / 2, fy + 9, 12.5f, remote.address() != null && remote.enabled() ? Ui.TEXT : Ui.TEXT_4, GpuContext.MEDIUM);
                String status = remote.status();
                int colour = remote.statusIsProblem() ? Ui.mix(Ui.AMBER, Ui.TEXT, .35f) : remote.phones() > 0 ? Ui.GREEN : Ui.TEXT_3;
                status = gpu.ellipsize(status, w, 12, GpuContext.REGULAR);
                gpu.textMid(status, x + (w - gpu.textWidth(status, 12, GpuContext.REGULAR)) / 2, fy + 30, 12, colour, GpuContext.REGULAR);
                fy += 40 + 16;

                boolean armed = ui.time - resetArmedAt < 3;
                if (armed) ui.wake(resetArmedAt + 3);
                String label = armed ? "Click again to reset" : "Reset pairing";
                float bw = gpu.textWidth(label, 12, GpuContext.MEDIUM) + 28;
                ui.button("phone.reset", label, x, fy, bw, 30, false, true, () -> {
                    if (ui.time - resetArmedAt < 3) {
                        resetArmedAt = -10;
                        remote.resetPairing();
                        toast("New pairing code: scan it again on your phone", OK);
                    } else resetArmedAt = ui.time;
                });
                String note = "Paired phones need the new code";
                gpu.textMid(note, x + w - gpu.textWidth(note, 11, GpuContext.REGULAR), fy + 15, 11, Ui.TEXT_4, GpuContext.REGULAR);
                screenSection(remote, x, fy + 30 + 22, w);
                terminalSection(remote, x, fy + 30 + 22 + screenSectionHeight(remote), w);
            }

            boolean submit() { return true; }
        });
    }

    /** The Connect phone dialog's screen part: its label, the switch row, the setup button and pointer speed (trusted phones below). */
    private static final float SCREEN_SECTION = 22 + 20 + 34 + 10 + 30 + 14 + 30;

    private float screenSectionHeight(RemoteServer remote) {
        int trusted = remote.trustedPhones().size();
        return SCREEN_SECTION + (trusted == 0 ? 0 : 18 + 20 + trusted * 30);
    }

    /** Screen watching and control (REMOTE.md, Screen): the switch, what state it is in, and the one-time portal setup. */
    private void screenSection(RemoteServer remote, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float fy = label("Screen", x, y);
        boolean on = remote.screenEnabled();
        String id = "phone.screen";
        ui.region(id, x, fy, w, 34, Ui.CURSOR_HAND, () -> {
            remote.setScreenEnabled(!remote.screenEnabled());
            toast(remote.screenEnabled() ? "The phone can now see and control this laptop" : "The phone can no longer see or control this laptop", OK);
        });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, x, fy, w, 34, 9, Ui.mix(0xff141414, 0xff1a1a1a, hoverT));
        gpu.textMid("Let the phone see and control this laptop", x + 12, fy + 17, 12.5f, Ui.TEXT, GpuContext.REGULAR);
        toggleSwitch(x + w - 12 - 28, fy + 17, ui.ease("phone.screen.on", on), ui.hover(id), false);
        fy += 34 + 10;

        ScreenShare share = on ? remote.screen() : null;
        boolean busy = share != null && share.settingUp();
        String label = busy ? "Waiting at the laptop…" : share != null && share.ready() ? "Choose the screen again" : "Set up screen sharing";
        float bw = gpu.textWidth(label, 12, GpuContext.MEDIUM) + 28;
        ui.button("phone.screen.setup", label, x, fy, bw, 30, false, on && !busy, () -> share.setup((message, ok) ->
                app.post(() -> toast(message, ok ? OK : WARN))));
        String status;
        int colour = Ui.TEXT_4;
        if (!on) status = "Off: phones can't watch or control it";
        else if (share.session()) { status = share.control() ? "A phone has control" : "A phone is watching"; colour = Ui.GREEN; }
        else if (share.reason() != null) { status = share.reason(); colour = share.ready() ? Ui.mix(Ui.AMBER, Ui.TEXT, .35f) : Ui.TEXT_3; }
        else status = "Ready" + (share.width() > 0 ? ": " + share.width() + " × " + share.height() : "");
        status = gpu.ellipsize(status, w - bw - 12, 11.5f, GpuContext.REGULAR);
        gpu.textMid(status, x + w - gpu.textWidth(status, 11.5f, GpuContext.REGULAR), fy + 15, 11.5f, colour, GpuContext.REGULAR);
        if (busy || (share != null && !share.ready())) ui.wake(ui.time + .5); // the setup and the probe finish off the UI thread
        fy += 30 + 14;

        gpu.textMid("Pointer speed", x, fy + 15, 12.5f, Ui.TEXT, GpuContext.REGULAR);
        ScreenInput.PointerSpeed[] speeds = ScreenInput.PointerSpeed.values();
        String[][] options = new String[speeds.length][];
        for (int i = 0; i < speeds.length; i++) options[i] = new String[]{speeds[i].label};
        float segW = 216;
        ui.segmented("phone.pointer", options, remote.pointerSpeed().ordinal(), x + w - segW, fy, segW, 30, i -> remote.setPointerSpeed(speeds[i]));
        fy += 30;

        Map<String, String> trusted = remote.trustedPhones();
        if (trusted.isEmpty()) return;
        fy = label("Trusted phones", x, fy + 18);
        for (Map.Entry<String, String> phone : trusted.entrySet()) {
            String name = gpu.ellipsize(phone.getValue(), w * .5f, 12.5f, GpuContext.REGULAR);
            gpu.textMid(name, x, fy + 14, 12.5f, Ui.TEXT, GpuContext.REGULAR);
            float nameW = gpu.textWidth(name, 12.5f, GpuContext.REGULAR);
            if (!phone.getKey().equals(phone.getValue()))
                gpu.textMid(gpu.ellipsize(phone.getKey(), w - nameW - 110, 11.5f, GpuContext.REGULAR), x + nameW + 8, fy + 14, 11.5f, Ui.TEXT_4, GpuContext.REGULAR);
            float fw = gpu.textWidth("Forget", 12, GpuContext.MEDIUM) + 24;
            String address = phone.getKey(), phoneName = phone.getValue();
            ui.button("phone.trusted.forget." + address, "Forget", x + w - fw, fy, fw, 26, false, true, () -> {
                remote.forgetPhone(address);
                toast("“" + phoneName + "” will notify you again when it watches this laptop", OK);
            });
            fy += 30;
        }
    }

    /** The Connect phone dialog's terminal part: its label, the switch row and a status line. */
    private static final float TERMINAL_SECTION = 22 + 20 + 34 + 8 + 16;

    /** Terminals from the phone (REMOTE.md, Terminal): the switch and how many sessions the phone would see. */
    private void terminalSection(RemoteServer remote, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float fy = label("Terminal", x, y);
        boolean on = remote.terminalEnabled();
        String id = "phone.terminal";
        ui.region(id, x, fy, w, 34, Ui.CURSOR_HAND, () -> {
            remote.setTerminalEnabled(!remote.terminalEnabled());
            toast(remote.terminalEnabled() ? "The phone can now use terminals on this laptop" : "The phone can no longer use terminals on this laptop", OK);
        });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, x, fy, w, 34, 9, Ui.mix(0xff141414, 0xff1a1a1a, hoverT));
        gpu.textMid("Let the phone use terminals on this laptop", x + 12, fy + 17, 12.5f, Ui.TEXT, GpuContext.REGULAR);
        toggleSwitch(x + w - 12 - 28, fy + 17, ui.ease("phone.terminal.on", on), ui.hover(id), false);
        int open = app.terminals.sessions().size();
        String status = !on ? "Off: phones can't open or type into terminals"
                : "On: it runs commands as you" + (open == 0 ? "" : open == 1 ? ", 1 terminal open" : ", " + open + " terminals open");
        gpu.textMid(gpu.ellipsize(status, w, 11.5f, GpuContext.REGULAR), x, fy + 34 + 8 + 8, 11.5f, on ? Ui.mix(Ui.AMBER, Ui.TEXT, .35f) : Ui.TEXT_4, GpuContext.REGULAR);
    }

    /** While a phone watches or controls this laptop: a pill at the top of the canvas with Stop, which also turns the switch off. */
    private void drawScreenPill() {
        RemoteServer remote = app.remote;
        ScreenShare share = remote == null ? null : remote.screenIfStarted();
        boolean shown = share != null && remote.screenEnabled() && share.session();
        Ui ui = app.ui;
        float t = ui.ease("screen.pill", shown);
        if (t < .01f) return;
        if (shown) ui.wake(ui.time + 1); // control fades after ten quiet seconds
        GpuContext gpu = app.gpu;
        String untrusted = remote == null ? null : remote.untrustedPhone();
        String who = untrusted != null ? remote.phoneLabel(untrusted) : "Phone";
        String text = who + (share != null && share.control() ? " has control" : " is watching");
        float textW = gpu.textWidth(text, 12, GpuContext.MEDIUM), stopW = gpu.textWidth("Stop", 12, GpuContext.MEDIUM) + 22;
        float trustW = untrusted != null ? gpu.textWidth("Trust", 12, GpuContext.MEDIUM) + 22 : 0;
        float h = 34, w = 12 + 16 + 8 + textW + 12 + (trustW > 0 ? trustW + 4 : 0) + stopW + 4;
        float x = app.canvas.centerX() - w / 2, y = app.canvas.top() + 12 - (1 - Ui.easeOut(t)) * 10;
        gpu.pushOpacity(t);
        ui.shadow(x, y, w, h, 17, 14, .35f);
        Render2D.fillRound(gpu, x, y, w, h, 17, 0xff222222);
        app.icons.draw("ui/smartphone", x + 12, y + (h - 16) / 2, 16, Ui.GREEN);
        gpu.textMid(text, x + 12 + 16 + 8, y + h / 2, 12, Ui.TEXT, GpuContext.MEDIUM);
        float sx = x + w - 4 - stopW, sy = y + 4;
        String stopId = "screen.pill.stop";
        if (shown) ui.region(stopId, sx, sy, stopW, h - 8, Ui.CURSOR_HAND, () -> {
            remote.setScreenEnabled(false);
            toast("Stopped. Turn screen sharing back on in Connect phone", OK);
        });
        float hover = ui.ease("hover." + stopId, ui.hover(stopId));
        Render2D.fillRound(gpu, sx, sy, stopW, h - 8, 13, Ui.mix(0xff333333, 0xff3d3d3d, hover));
        gpu.textMid("Stop", sx + 11, y + h / 2, 12, Ui.TEXT, GpuContext.MEDIUM);
        if (trustW > 0) {
            // Trust: this phone stops sending desktop notifications (the pill still shows it).
            float tx = sx - 4 - trustW;
            String trustId = "screen.pill.trust";
            if (shown) ui.region(trustId, tx, sy, trustW, h - 8, Ui.CURSOR_HAND, () -> {
                String name = remote.phoneLabel(untrusted);
                remote.trustPhone(untrusted);
                toast("Trusted “" + name + "”: it won't notify you again", OK);
            });
            float trustHover = ui.ease("hover." + trustId, ui.hover(trustId));
            Render2D.fillRound(gpu, tx, sy, trustW, h - 8, 13, Ui.mix(0xff2a2a2a, 0xff353535, trustHover));
            gpu.textMid("Trust", tx + 11, y + h / 2, 12, Ui.TEXT_2, GpuContext.MEDIUM);
        }
        gpu.popOpacity();
    }

    /** Draws a QR code on a white plate with its quiet zone, each module snapped to whole framebuffer pixels. */
    private void drawQr(QrCode code, float x, float y, float size) {
        GpuContext gpu = app.gpu;
        float scale = gpu.pixelScale();
        int cells = code.size + 8;
        int modulePx = Math.max(1, (int) Math.floor(size * scale / cells));
        float unit = modulePx / scale, total = unit * cells;
        float ox = Math.round((x + (size - total) / 2) * scale) / scale, oy = Math.round((y + (size - total) / 2) * scale) / scale;
        Palette.raw(true); // pure black on white whatever the theme, so every phone can read it
        Render2D.fillRound(gpu, x, y, size, size, 12, 0xffffffff);
        for (int row = 0; row < code.size; row++) {
            int col = 0;
            while (col < code.size) {
                if (!code.dark(col, row)) { col++; continue; }
                int start = col;
                while (col < code.size && code.dark(col, row)) col++;
                gpu.fill(ox + (start + 4) * unit, oy + (row + 4) * unit, ox + (col + 4) * unit, oy + (row + 5) * unit, 0xff000000);
            }
        }
        Palette.raw(false);
    }

    /** A select-style button showing the active theme; it opens a menu of every theme, applied as you pick. */
    private void themePicker(float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = "settings.theme";
        ui.region(id, x, y, w, 36, Ui.CURSOR_HAND, () -> {
            List<Item> items = new ArrayList<>();
            for (Palette.Theme theme : Palette.THEMES) {
                items.add(Item.of(theme == Palette.current() ? "check" : null, theme.name() + (theme.light() ? "\tlight" : ""), () -> app.setTheme(theme)));
            }
            menu(x + w - 268, y + 40, items);
        });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, x, y, w, 36, 9, Ui.mix(0xff0b0b0b, 0xff050505, hoverT));
        Palette.Theme theme = Palette.current();
        // Swatches: canvas, text and three accents of the active theme, drawn in the theme's own colours.
        float sx = x + 12;
        Palette.raw(true);
        for (int c : new int[]{theme.canvas(), theme.text(), theme.syntax()[0], theme.syntax()[3], theme.blue()}) {
            Render2D.fillCircle(gpu, sx + 6, y + 18, 6, 0xff000000 | c);
            sx += 15;
        }
        Palette.raw(false);
        gpu.textMid(theme.name(), sx + 8, y + 18, 12.5f, Ui.TEXT, GpuContext.REGULAR);
        app.icons.draw("ui/chevron-down", x + w - 12 - 14, y + 11, 14, Ui.TEXT_2);
    }

    private void drawModal() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float t = Ui.easeOut(ui.progress(modalOpened, .22));
        if (modalClosing >= 0) {
            float out = ui.progress(modalClosing, .14);
            t = 1 - Ui.easeOut(out);
            if (out >= 1) { modal = null; return; }
        }
        Modal m = modal;
        ui.blocker("modal.backdrop", modalClosing < 0 ? this::close : null);
        gpu.fill(0, 0, ui.w, ui.h, Ui.alpha(0xff000000, .55f * t));

        float pad = 22, width = Math.min(m.width(), ui.w - 40);
        List<String> subtitle = m.subtitle == null ? List.of() : gpu.wrap(m.subtitle, width - pad * 2 - 20, 12, GpuContext.REGULAR);
        float headerH = 22 + subtitle.size() * 17 + 18;
        float footerH = 54;
        float height = pad + headerH + m.bodyHeight() + 8 + footerH;
        float x = (ui.w - width) / 2, y = Math.max(20, (ui.h - height) / 2 - 20);

        gpu.pushOpacity(t);
        gpu.pushTransform();
        gpu.translate(0, (1 - t) * 12);
        gpu.scaleAbout(ui.w / 2, y + height / 2, Ui.lerp(.97f, 1, t));
        ui.region("modal.card", x, y, width, height, Ui.CURSOR_ARROW, null);
        ui.shadow(x, y, width, height, 8, 28, .45f);
        Render2D.fillRound(gpu, x, y, width, height, 8, 0xff161616);

        gpu.text(m.title, x + pad, y + pad - 2, 15, Ui.TEXT, GpuContext.SEMIBOLD);
        float sy = y + pad + 22;
        for (String line : subtitle) { gpu.text(line, x + pad, sy, 12, Ui.TEXT_3, GpuContext.REGULAR); sy += 17; }
        ui.iconButton("modal.close", "x", x + width - pad - 18, y + pad - 5, 26, 15, null, this::close);

        m.body(x + pad, y + pad + headerH, width - pad * 2);

        float fy = y + height - footerH;
        float bw = Math.max(84, gpu.textWidth(m.action, 12, GpuContext.MEDIUM) + 32);
        ui.button("modal.submit", m.action, x + width - pad - bw, fy + 11, bw, 32, true, true, this::submit);
        if (m.hasCancel()) ui.button("modal.cancel", "Cancel", x + width - pad - bw - 8 - 80, fy + 11, 80, 32, false, true, this::close);
        if (!m.fields().isEmpty()) gpu.textMid("Esc to cancel", x + pad, fy + 27, 11, Ui.TEXT_4, GpuContext.REGULAR);
        gpu.popTransform();
        gpu.popOpacity();
    }

    // ── Toasts ────────────────────────────────────────────────────────────

    void toast(String text, int kind) {
        if (text == null || text.isBlank()) return;
        if (app.remote != null) app.remote.toasted(text, kind);
        double now = app.ui == null ? 0 : app.ui.time;
        toasts.removeIf(t -> t.text().equals(text));
        toasts.add(new Toast(text, kind, now, kind == ERROR ? 5.5 : 3.2));
        Sounds.notification();
        while (toasts.size() > 3) toasts.removeFirst();
    }

    private void drawToasts() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        toasts.removeIf(t -> ui.time > t.born() + t.life() + .3);
        float baseY = app.canvas.bottom() - 58;
        int index = 0;
        for (int i = toasts.size() - 1; i >= 0; i--, index++) {
            Toast toast = toasts.get(i);
            ui.wake(toast.born() + toast.life());
            float in = Ui.easeOut(ui.progress(toast.born(), .26));
            float out = ui.time > toast.born() + toast.life() ? ui.progress(toast.born() + toast.life(), .25) : 0;
            float a = in * (1 - out);
            String key = "toast." + toast.born() + toast.text().hashCode();
            float ty = ui.ease(key, baseY - index * 42, 16);
            String text = gpu.ellipsize(toast.text(), 520, 12, GpuContext.REGULAR);
            float width = gpu.textWidth(text, 12, GpuContext.REGULAR) + 28, height = 34;
            float x = app.canvas.centerX() - width / 2, y = ty + (1 - in) * 14 + out * 6;
            int colour = switch (toast.kind()) { case WARN -> Ui.mix(Ui.AMBER, Ui.TEXT, .35f); case ERROR -> Ui.mix(Ui.RED, Ui.TEXT, .35f); default -> Ui.TEXT; };
            gpu.pushOpacity(a);
            app.ui.shadow(x, y, width, height, 8, 14, .35f);
            Render2D.fillRound(gpu, x, y, width, height, 8, 0xff222222);
            gpu.textMid(text, x + 14, y + height / 2, 12, colour, GpuContext.REGULAR);
            gpu.popOpacity();
        }
    }

    // ── Entry points from the workspace ───────────────────────────────────

    void draw() {
        drawScreenPill();
        drawToasts();
        if (modal != null) drawModal();
        // A menu opened from a dialog (the theme picker) sits above it.
        if (!menu.isEmpty()) drawMenu(menu, true);
        else if (!fadingMenu.isEmpty()) drawMenu(fadingMenu, false);
    }

    boolean key(int key, int mods) {
        Ui ui = app.ui;
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0, shift = (mods & GLFW_MOD_SHIFT) != 0;
        if (!menu.isEmpty()) {
            boolean alt = (mods & GLFW_MOD_ALT) != 0, command = (mods & (GLFW_MOD_CONTROL | GLFW_MOD_SUPER)) != 0;
            boolean bar = barMenu >= 0;
            int level = subs.size();
            List<Item> items = levelItems(level);
            int current = levelKeyboard(level);
            char letter = key >= GLFW_KEY_A && key <= GLFW_KEY_Z ? (char) ('A' + key - GLFW_KEY_A) : key >= GLFW_KEY_0 && key <= GLFW_KEY_9 ? (char) ('0' + key - GLFW_KEY_0) : 0;
            boolean navigation = switch (key) {
                case GLFW_KEY_ESCAPE, GLFW_KEY_DOWN, GLFW_KEY_UP, GLFW_KEY_LEFT, GLFW_KEY_RIGHT, GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> true;
                default -> false;
            };
            if (navigation || (bar && (letter != 0 || key == GLFW_KEY_SPACE) && !command)) {
                keyedAtX = ui.mx;
                keyedAtY = ui.my;
                if (bar) menuMnemonics = true;
            }
            switch (key) {
                case GLFW_KEY_ESCAPE -> { if (level > 0) closeSubsFrom(level - 1); else closeMenu(); }
                case GLFW_KEY_DOWN, GLFW_KEY_UP -> {
                    int next = nextRow(items, current, key == GLFW_KEY_DOWN ? 1 : -1);
                    if (next >= 0) setKeyboard(level, next);
                }
                case GLFW_KEY_RIGHT -> {
                    Item it = current >= 0 && current < items.size() ? items.get(current) : null;
                    if (it != null && it.submenu() != null && it.actionable()) openSub(level, current, true);
                    else if (bar && app.menuBar != null) app.menuBar.step(1);
                }
                case GLFW_KEY_LEFT -> {
                    if (level > 0) closeSubsFrom(level - 1);
                    else if (bar && app.menuBar != null) app.menuBar.step(-1);
                }
                case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> activate(level, current);
                default -> {
                    if (bar && !command && key == GLFW_KEY_SPACE) { activate(level, current); return true; }
                    if (bar && !command && letter != 0) {
                        // Alt with a title's letter moves along the bar; a row's letter picks the row.
                        if (alt && app.menuBar != null && app.menuBar.openByMnemonic(letter)) return true;
                        int row = mnemonicRow(items, letter);
                        if (row >= 0) activate(level, row);
                        return true;
                    }
                    if (bar && command) { closeMenu(false); return false; } // a shortcut closes the menu bar's menu, then runs
                    if (modal == null) return false;
                }
            }
            return true;
        }
        if (modal != null) {
            if (modalClosing >= 0) return true;
            switch (key) {
                case GLFW_KEY_ESCAPE -> close();
                case GLFW_KEY_TAB -> {
                    List<String> fields = modal.fields();
                    if (!fields.isEmpty()) {
                        int i = fields.indexOf(ui.focus);
                        int next = i < 0 ? 0 : Math.floorMod(i + (shift ? -1 : 1), fields.size());
                        ui.focus(fields.get(next));
                        TextInput in = ui.input(fields.get(next));
                        if (in != null && !in.multiline) in.selectAll();
                    }
                }
                case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                    TextInput in = ui.focus == null ? null : ui.input(ui.focus);
                    if (ctrl || in == null || !in.multiline) submit(); else ui.key(key, mods);
                }
                default -> ui.key(key, mods);
            }
            return true;
        }
        return false;
    }
}
