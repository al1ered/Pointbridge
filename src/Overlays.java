import java.util.*;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;

/** Everything that floats above the panels: context menu, modal dialogs and toasts. */
final class Overlays {
    static final int INFO = 0, OK = 1, WARN = 2, ERROR = 3;

    /**
     * A menu row. A toggle row ({@code toggle} non-null) draws a switch showing {@code toggle}'s current value, runs
     * {@code action} to flip it and stays open; {@code disabled} (non-null) dims the row and is its tooltip.
     */
    record Item(String icon, String label, Runnable action, boolean danger, boolean separator, java.util.function.BooleanSupplier toggle, String disabled) {
        static Item of(String icon, String label, Runnable action) { return new Item(icon, label, action, false, false, null, null); }
        static Item danger(String icon, String label, Runnable action) { return new Item(icon, label, action, true, false, null, null); }
        static Item divider() { return new Item(null, null, null, false, true, null, null); }
        static Item toggle(String icon, String label, java.util.function.BooleanSupplier on, Runnable flip, String disabled) {
            return new Item(icon, label, flip, false, false, on, disabled);
        }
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
    private Modal modal;
    private double modalOpened, modalClosing = -1;
    private final List<Toast> toasts = new ArrayList<>();

    Overlays(GpuWorkspace app) { this.app = app; }

    boolean menuOpen() { return !menu.isEmpty(); }
    boolean blocking() { return menuOpen() || modal != null; }

    // ── Menu ──────────────────────────────────────────────────────────────

    void menu(float x, float y, List<Item> items) { menu(x, y, items, false); }

    /** Opens a menu; {@code glass} draws it on a liquid glass panel. */
    void menu(float x, float y, List<Item> items, boolean glass) {
        menu = items;
        fadingMenu = List.of();
        menuX = x;
        menuY = y;
        menuOpened = app.ui.time;
        menuKeyboard = -1;
        menuGlass = glass;
        menuInBubble = false;
        Sounds.window(true);
    }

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
        if (sound) Sounds.window(false);
    }


    /** Draws {@code items}; a menu that is not {@code live} is an in-bubble menu fading out: no input, no blocker. */
    private void drawMenu(List<Item> items, boolean live) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float width = MENU_WIDTH, item = 30, sep = 9, pad = 5, height = menuHeight(items);
        if (live) ui.blocker("menu.dismiss", this::closeMenu);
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

        int hovered = -1;
        float hy = 0, iy = y + pad;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.separator()) { iy += sep; continue; }
            if (live && it.disabled() == null && (ui.hover("menu." + i) || i == menuKeyboard)) { hovered = i; hy = iy; }
            iy += item;
        }
        float highlight = ui.ease("menu.highlight", hovered >= 0);
        if (hovered >= 0) {
            float glideY = ui.ease("menu.highlight.y", hy, 28);
            boolean danger = items.get(hovered).danger();
            int plate = glass ? Ui.alpha(danger ? Ui.RED : 0xffffffff, (danger ? .16f : .09f) * highlight) : Ui.alpha(danger ? 0xff3b2020 : 0xff2a2a2a, highlight);
            Render2D.fillRound(gpu, x + pad, glideY, width - pad * 2, item, 6, plate);
        }

        iy = y + pad;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.separator()) {
                app.ui.hairline(x + 10, iy + sep / 2, x + width - 10, glass ? 0x1affffff : 0xff2c2c2c);
                iy += sep;
                continue;
            }
            String id = "menu." + i;
            Runnable action = it.action();
            boolean disabled = it.disabled() != null;
            if (live && disabled) {
                ui.region(id, x + pad, iy, width - pad * 2, item, Ui.CURSOR_ARROW, null);
                ui.tooltip(id, it.disabled());
            } else if (live && it.toggle() != null) {
                ui.region(id, x + pad, iy, width - pad * 2, item, Ui.CURSOR_HAND, action); // a switch flips in place; the menu stays open
            } else if (live) {
                ui.region(id, x + pad, iy, width - pad * 2, item, Ui.CURSOR_HAND, () -> { closeMenu(); action.run(); });
            }
            if (disabled) gpu.pushOpacity(.45f);
            boolean on = i == hovered;
            int colour = it.danger() ? (on ? 0xffff9a9a : Ui.RED) : on ? Ui.TEXT : 0xffd6d6d6;
            if (it.icon() != null) app.icons.draw("ui/" + it.icon(), x + pad + 9, iy + (item - 15) / 2, 15, it.danger() ? colour : on ? Ui.TEXT : Ui.TEXT_2);
            String[] parts = it.label().split("\t", 2);
            gpu.textMid(parts[0], x + pad + 33, iy + item / 2, 12.5f, colour, GpuContext.REGULAR);
            if (parts.length > 1) {
                float sw = gpu.textWidth(parts[1], 11, GpuContext.REGULAR);
                gpu.textMid(parts[1], x + width - pad - 10 - sw, iy + item / 2, 11, Ui.TEXT_4, GpuContext.REGULAR);
            }
            if (it.toggle() != null) toggleSwitch(x + width - pad - 10 - 28, iy + item / 2, ui.ease("menu.toggle." + parts[0], it.toggle().getAsBoolean()), on, glass);
            if (disabled) gpu.popOpacity();
            iy += item;
        }
        gpu.popTransform();
        gpu.popOpacity();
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

    private float label(String text, float x, float y) {
        app.gpu.text(text, x, y, 11.5f, Ui.TEXT_2, GpuContext.MEDIUM);
        return y + 20;
    }

    void agentEditor(String agentId) {
        Team.Agent agent = app.agent(agentId);
        if (agent == null) return;
        if (app.busy) { toast("Wait for the run to finish before editing the team.", WARN); return; }
        TextInput name = new TextInput(agent.name(), 80, false);
        TextInput model = new TextInput(agent.model(), 120, false);
        TextInput role = new TextInput(agent.role(), 4000, true);
        TextInput args = new TextInput(agent.args(), 2000, false);
        String[] provider = {Providers.known(agent.provider()) ? agent.provider() : Providers.ALL.getFirst().id()};
        String[] effort = {agent.effort()};
        Team.Agent parent = agent.parent().isEmpty() ? null : app.agent(agent.parent());
        // Register inputs before focusing so the first field can select its text.
        app.ui.bind("editor.name", name);
        open(new Modal("Agent settings", parent == null ? "Head of management. Receives every request first." : "Reports to " + parent.name() + ".", "Save") {
            float width() { return 460; }

            float bodyHeight() {
                // Room for the tallest preset list of any provider, so switching providers doesn't resize the dialog.
                float chips = 0, w = Math.min(width(), app.ui.w - 40) - 44;
                for (Providers.Provider p : Providers.ALL) chips = Math.max(chips, presetChips(p, model, 0, 0, w, false));
                return 66 + 68 + (20 + 40 + chips + 12) + 68 + 124 + 54;
            }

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

                fy = label("Role", x, fy + 48);
                ui.textField("editor.role", role, x, fy, w, 92, "What this agent is responsible for", 12.5f, 11, 8, true);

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
                app.updateAgent(agentId, name.value().strip(), provider[0], model.value().strip(), role.value().strip(), effort[0], args.value().strip());
                toast("Saved " + name.value().strip(), OK);
                return true;
            }
        });
    }

    private static final int TEXT_HINT = Ui.TEXT_4;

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

    /** A path with the home folder shown as ~. */
    static String shortPath(java.nio.file.Path path) {
        String home = System.getProperty("user.home");
        String text = path.toString();
        return home != null && !home.isEmpty() && text.startsWith(home + "/") ? "~" + text.substring(home.length()) : text;
    }

    /** Rows the controller chooser shows at once; more scroll. */
    private static final int CHOOSER_ROWS = 7;
    private float chooserScroll, chooserTarget;

    /**
     * "Controlled by…": tick every bubble that may hand jobs to {@code child}. Bubbles that would make a loop are dimmed
     * with the reason. The first ticked controller is the primary one (reporting lines follow it).
     */
    void parentChooser(BubbleLayout.Bubble child) {
        BubbleLayout layout = app.layout;
        List<BubbleLayout.Bubble> choices = layout.bubbles.stream().filter(b -> b != child).toList();
        if (choices.isEmpty()) { toast("Create another bubble first.", INFO); return; }
        LinkedHashSet<String> chosen = new LinkedHashSet<>();
        for (BubbleLayout.Bubble p : layout.parentsOf(child)) chosen.add(p.id);
        chooserScroll = chooserTarget = 0;
        final float row = 44;
        open(new Modal("Controlled by", "Every bubble you tick can hand jobs to “" + child.name + "”. The first one ticked is its main controller.", "Save") {
            float width() { return 440; }
            float bodyHeight() { return Math.min(CHOOSER_ROWS, choices.size()) * row - 4; }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                GpuContext gpu = app.gpu;
                float viewH = bodyHeight(), maxScroll = Math.max(0, choices.size() * row - 4 - viewH);
                chooserTarget = Ui.clamp(chooserTarget, 0, maxScroll);
                chooserScroll = ui.ease("chooser.scroll", chooserTarget, 18);
                ui.region("parent.list", x, y, w, viewH, Ui.CURSOR_ARROW, null);
                gpu.clip(x - 2, y - 2, w + 4, viewH + 4);
                String primary = chosen.isEmpty() ? null : chosen.iterator().next();
                for (int i = 0; i < choices.size(); i++) {
                    var b = choices.get(i);
                    float ry = y + i * row - chooserScroll;
                    if (ry + row < y || ry > y + viewH) continue;
                    String id = "parent." + i;
                    boolean on = chosen.contains(b.id);
                    String why = on ? null : layout.whyNotParent(child, b);
                    boolean disabled = why != null;
                    ui.region(id, x, ry, w, row - 4, disabled ? Ui.CURSOR_ARROW : Ui.CURSOR_HAND, disabled ? null : () -> { if (!chosen.remove(b.id)) chosen.add(b.id); });
                    float hoverT = ui.ease("hover." + id, !disabled && ui.hover(id)), onT = ui.ease("on." + id + "." + b.id, on);
                    gpu.pushOpacity(disabled ? .45f : 1);
                    Render2D.fillRound(gpu, x, ry, w, row - 4, 8, Ui.mix(Ui.mix(0xff141414, 0xff1a1a1a, hoverT), 0xff1f1f1f, onT));
                    // Checkbox: a raised square that turns light and shows a tick when on.
                    float bx = x + 12, by = ry + (row - 4) / 2 - 8;
                    Render2D.fillRound(gpu, bx, by, 16, 16, 4.5f, Ui.mix(Ui.mix(0xff333333, 0xff3c3c3c, hoverT), 0xffe9e9e9, onT));
                    if (onT > .01f) app.icons.draw("ui/check", bx + 2, by + 2, 12, Ui.alpha(0xff0a0a0a, onT));
                    float tx = bx + 16 + 12, cy = ry + (row - 4) / 2;
                    int count = b.members.size();
                    String detail = disabled ? why.startsWith("That would create a loop") ? "Reports to “" + child.name + "”, would loop" : why
                            : b.id.equals(primary) && chosen.size() > 1 ? "Main controller" : count + (count == 1 ? " agent" : " agents");
                    float dw = Math.min(w * .5f, gpu.textWidth(detail, 11, GpuContext.REGULAR));
                    detail = gpu.ellipsize(detail, w * .5f, 11, GpuContext.REGULAR);
                    gpu.textMid(gpu.ellipsize(b.name, w - (tx - x) - dw - 24, 12.5f, GpuContext.REGULAR), tx, cy, 12.5f, Ui.mix(Ui.TEXT_2, Ui.TEXT, Math.max(onT, hoverT)), GpuContext.REGULAR);
                    gpu.textMid(detail, x + w - 12 - gpu.textWidth(detail, 11, GpuContext.REGULAR), cy, 11, disabled ? Ui.mix(Ui.AMBER, Ui.TEXT_3, .45f) : Ui.TEXT_3, GpuContext.REGULAR);
                    if (disabled) ui.tooltip(id, why);
                    gpu.popOpacity();
                }
                gpu.unclip();
            }

            boolean submit() {
                List<BubbleLayout.Bubble> parents = new ArrayList<>();
                for (String id : chosen) {
                    BubbleLayout.Bubble p = layout.byId(id);
                    if (p != null) parents.add(p);
                }
                if (parents.equals(layout.parentsOf(child))) return true;
                return app.change(() -> layout.setParents(child, parents), BubbleLayout.controllersMessage(child, parents));
            }
        });
    }

    /** Wheel over the controller chooser. */
    void scrollChooser(double dy) { chooserTarget -= (float) dy * 44 * 1.5f; }

    void help() {
        String[][] rows = {
                {"Click", "Select an agent or bubble and open its chat"},
                {"Double-click", "Edit agent, rename bubble or add agent"},
                {"Drag agent", "Move it into another bubble, or out to start one"},
                {"Drag link handle", "Give a bubble power over another"},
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
            float bodyHeight() { int rows = nvidia ? 10 : 9; return rows * (20 + 36) + (rows - 1) * 18; }
            boolean hasCancel() { return false; }

            void body(float x, float y, float w) {
                Ui ui = app.ui;
                float fy = label("Theme", x, y);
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
                fy = label("Team runs work in", x, fy + 54);
                ui.segmented("settings.isolate", new String[][]{{"Isolated worktree", "ui/git-branch"}, {"Project folder", "ui/folder"}}, app.isolateRuns ? 0 : 1, x, fy, w, 36, i -> app.setIsolateRuns(i == 0));
                fy = label("Bubble discussions", x, fy + 54);
                ui.segmented("settings.rounds", new String[][]{{"Direct"}, {"1 round"}, {"2 rounds"}}, Math.min(2, app.discussionRounds), x, fy, w, 36, app::setDiscussionRounds);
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
            float bodyHeight() { return 56 + 18 + code + 16 + 40 + 16 + 30 + screenSectionHeight(remote); }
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
            }

            boolean submit() { return true; }
        });
    }

    /** The Connect phone dialog's screen part: its label, the switch row, the setup button, pointer speed and trusted phones. */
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
            List<Integer> actionable = new ArrayList<>();
            for (int i = 0; i < menu.size(); i++) if (!menu.get(i).separator()) actionable.add(i);
            switch (key) {
                case GLFW_KEY_ESCAPE -> closeMenu();
                case GLFW_KEY_DOWN, GLFW_KEY_UP -> {
                    int at = actionable.indexOf(menuKeyboard);
                    at = at < 0 ? (key == GLFW_KEY_DOWN ? 0 : actionable.size() - 1) : Math.floorMod(at + (key == GLFW_KEY_DOWN ? 1 : -1), actionable.size());
                    menuKeyboard = actionable.get(at);
                }
                case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                    Item chosen = menuKeyboard >= 0 ? menu.get(menuKeyboard) : null;
                    if (chosen != null && chosen.disabled() == null) {
                        if (chosen.toggle() != null) chosen.action().run();
                        else { closeMenu(); chosen.action().run(); }
                    }
                }
                default -> { if (modal == null) return false; }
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
