import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Live panel's Build tab: the configuration picker and its JDK, Run / Stop, the result, the problems the build
 * printed (click one to open it) and the live output. Flat like the rest of the panel: fills, no outlines.
 */
final class BuildPanel {
    private static final float INFO = 28, ROW = 22, LINE = 18, PAD = 6;
    private static final Pattern LOCATION = Pattern.compile("^(?:[ew]: (?:file://)?)?(/\\S+?\\.(?:java|kt|kts|groovy|scala|gradle)):(?:\\s*\\()?(\\d+)");

    static final String FIELD = "live.build.command";

    private final GpuWorkspace app;
    /** The command field: Gradle tasks or any command, run with Enter (see {@link Builds#resolve}). */
    private final TextInput command = new TextInput("", Builds.MAX_COMMAND, false);
    private float scroll, target;
    private boolean follow = true;
    private long seenSeq = -1;
    private float problemScroll, problemTarget;
    private float problemsRight;

    BuildPanel(GpuWorkspace app) { this.app = app; }

    void scroll(double dy) {
        if (app.ui.mx < problemsRight) problemTarget -= (float) dy * ROW * 3;
        else {
            target -= (float) dy * LINE * 3;
            if (dy > 0) follow = false;
        }
    }

    /** Header actions for the Build tab, right-aligned; returns their left edge. */
    float drawActions(float right, float cy) {
        BuildRunner builds = app.builds;
        if (builds.busy()) return button("live.build.stop", "Stop", "square", right, cy, false, true, "Stop the build and what it started", builds::stop);
        Builds.Config selected = builds.selected();
        return button("live.build.run", "Run", "play", right, cy, true, selected != null,
                selected == null ? "Save a shortcut or type a command first" : "Build “" + selected.name() + "”\tCtrl B", () -> app.startBuild(selected, null, "user"));
    }

    /** A flat text button with an icon; returns its left edge. */
    private float button(String id, String label, String icon, float right, float cy, boolean primary, boolean enabled, String tip, Runnable click) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float tw = gpu.textWidth(label, 11, GpuContext.MEDIUM), bw = tw + 13 + 6 + 20, bh = 24, bx = right - bw, by = cy - bh / 2;
        ui.region(id, bx, by, bw, bh, enabled ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, enabled ? click : null);
        float hoverT = ui.ease("hover." + id, enabled && ui.hover(id));
        float pressT = ui.ease("press." + id, ui.held(id) ? 1 : 0, 30);
        gpu.pushTransform();
        gpu.scaleAbout(bx + bw / 2, cy, 1 - pressT * .04f);
        int fill = primary ? Ui.mix(0xffe6e6e6, 0xffffffff, hoverT) : Ui.mix(0xff222222, 0xff2c2c2c, hoverT);
        if (!enabled) fill = 0xff1a1a1a;
        Render2D.fillRound(gpu, bx, by, bw, bh, 6, fill);
        int colour = !enabled ? Ui.TEXT_4 : primary ? 0xff0a0a0a : Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT);
        app.icons.draw("ui/" + icon, bx + 10, cy - 6.5f, 13, colour);
        gpu.textMid(label, bx + 10 + 13 + 6, cy, 11, colour, GpuContext.MEDIUM);
        gpu.popTransform();
        if (tip != null) ui.tooltip(id, tip);
        return bx;
    }

    // ── Body ──────────────────────────────────────────────────────────────

    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        BuildRunner builds = app.builds;
        builds.refresh();
        float cy = y + INFO / 2;
        drawInfo(x, y, w, cy);
        ui.hairline(x + 12, y + INFO, x + w - 12, Ui.HAIRLINE);

        float bodyY = y + INFO + 1, bodyH = h - INFO - 1;
        List<Builds.Problem> problems = builds.busy() ? List.of() : builds.problems();
        float outX = x;
        problemsRight = -1;
        if (!problems.isEmpty() && w > 520) {
            float pw = Ui.clamp(w * .42f, 260, 560);
            drawProblems(problems, x, bodyY, pw, bodyH);
            problemsRight = x + pw;
            outX = x + pw;
            gpu.fill(outX, bodyY + 6, outX + 1, bodyY + bodyH - 6, Ui.HAIRLINE);
        }
        drawOutput(outX, bodyY, x + w - outX, bodyH);
    }

    private void drawInfo(float x, float y, float w, float cy) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        BuildRunner builds = app.builds;
        Builds.Config selected = builds.busy() ? builds.running().config() : builds.selected();

        // Result or progress on the right.
        float right = x + w - 14;
        BuildRunner.Result last = builds.last();
        String status = null;
        int statusColour = Ui.TEXT_3;
        if (builds.busy()) {
            double elapsed = Math.max(0, (System.currentTimeMillis() - builds.running().startedAt()) / 1000.0);
            status = "Building " + LivePanel.clock((long) elapsed);
            statusColour = Ui.TEXT_2;
            ui.wake(ui.time + (1 - elapsed % 1));
            ui.animating = true;
        } else if (last != null) {
            String when = LivePanel.clock(last.seconds());
            if (last.stopped()) status = "Stopped after " + when;
            else if (last.ok()) { status = "Succeeded in " + when; statusColour = Ui.mix(Ui.GREEN, Ui.TEXT_2, .25f); }
            else {
                status = "Failed in " + when + (last.problems() > 0 ? ", " + last.problems() + (last.problems() == 1 ? " problem" : " problems") : ", exit " + last.exit());
                statusColour = Ui.mix(Ui.RED, Ui.TEXT_2, .2f);
            }
        }
        if (status != null) {
            float sw = gpu.textWidth(status, 11.5f, GpuContext.REGULAR);
            gpu.textMid(status, right - sw, cy, 11.5f, statusColour, GpuContext.REGULAR);
            if (builds.busy()) {
                gpu.pushTransform();
                gpu.rotateAbout(right - sw - 13, cy, (float) (ui.time * 5 % (Math.PI * 2)));
                app.icons.draw("ui/loader-circle", right - sw - 19, cy - 6, 12, Ui.TEXT_3);
                gpu.popTransform();
                right -= 18;
            }
            right -= sw + 18;
        }

        // The configuration picker: its name and command, opening the build menu.
        float px = x + 10;
        String name = selected == null ? (builds.configs().isEmpty() ? "No build commands" : "Choose a build") : selected.name();
        String id = "live.build.pick";
        float nameW = Math.min(gpu.textWidth(name, 11.5f, GpuContext.MEDIUM), 220);
        float pickW = 8 + 13 + 7 + nameW + 6 + 10 + 8;
        ui.region(id, px, cy - 11, pickW, 22, Ui.CURSOR_HAND, () -> openMenu(px, cy + 13));
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, px, cy - 11, pickW, 22, 6, Ui.mix(0xff1b1b1b, 0xff262626, hoverT));
        app.icons.draw("ui/hammer", px + 8, cy - 6.5f, 13, Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT));
        gpu.textMid(gpu.ellipsize(name, nameW, 11.5f, GpuContext.MEDIUM), px + 8 + 13 + 7, cy, 11.5f, Ui.TEXT, GpuContext.MEDIUM);
        app.icons.draw("ui/chevron-down", px + pickW - 8 - 10, cy - 5, 10, Ui.TEXT_3);
        ui.tooltip(id, "Build configurations, commands and options");

        Builds.JdkChoice jdk = "gradle".equals(builds.detection().tool()) ? builds.jdk() : null;
        float jdkW = jdk == null ? 0 : gpu.textWidth(jdk.jdk() == null ? "No JDK" : "JDK " + jdk.jdk().feature(), 11, GpuContext.MEDIUM) + (jdk.problem() != null ? 17 : 0) + 14;
        float fieldX = px + pickW + 8, fieldW = right - jdkW - fieldX - 6;
        if (fieldW >= 140) drawField(fieldX, cy, fieldW);
        float cx = fieldX + Math.max(0, fieldW) + 12;
        if (jdk != null && cx < right - 30) {
            String label = jdk.jdk() == null ? "No JDK" : "JDK " + jdk.jdk().feature();
            boolean warn = jdk.problem() != null;
            float lw = gpu.textWidth(label, 11, GpuContext.MEDIUM);
            if (warn) app.icons.draw("ui/triangle-alert", cx, cy - 6, 12, Ui.AMBER);
            float lx = cx + (warn ? 17 : 0);
            gpu.textMid(label, lx, cy, 11, warn ? Ui.mix(Ui.AMBER, Ui.TEXT, .3f) : Ui.TEXT_3, GpuContext.MEDIUM);
            ui.region("live.build.jdk", cx, cy - 10, lx + lw - cx, 20, Ui.CURSOR_ARROW, null);
            String where = jdk.jdk() == null ? "" : jdk.jdk().home() + " (" + jdk.jdk().version() + ")\t";
            ui.tooltip("live.build.jdk", warn ? jdk.problem() + "\t" + where + "from " + jdk.reason() : where + "JAVA_HOME for Gradle, from " + jdk.reason());
        }
    }

    /** The command field with its resolved command and Run and Save as shortcut, inside the info row. */
    private void drawField(float x, float cy, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        BuildRunner builds = app.builds;
        boolean gradle = builds.gradlePrefix() != null;
        String placeholder = gradle ? "Gradle tasks or a command, e.g. clean build --info" : "A command to run in " + builds.project().getFileName();
        String text = command.value().strip();
        float buttons = text.isEmpty() ? 0 : fieldButtonsWidth();
        ui.textField(FIELD, command, x, cy - 11, w, 22, placeholder, 11.5f, 9, 0, true);
        if (text.isEmpty()) return;
        // What Enter runs, when the resolution adds to what was typed (the ./gradlew prefix) or can't run it.
        Builds.Resolved resolved = null;
        String problem = null;
        try {
            resolved = builds.resolve(text);
        } catch (IllegalArgumentException e) {
            problem = e.getMessage();
        }
        float bx = x + w - buttons - 3;
        String preview = problem != null ? problem : resolved.command().equals(text) ? null : "runs " + resolved.command();
        float typed = gpu.textWidth(command.value(), 11.5f, GpuContext.REGULAR);
        if (preview != null) {
            float room = bx - (x + 9 + typed + 14);
            if (room > 60) {
                String shown = gpu.ellipsize(preview, room, 11, GpuContext.REGULAR);
                gpu.textMid(shown, bx - 8 - gpu.textWidth(shown, 11, GpuContext.REGULAR), cy, 11, problem != null ? Ui.mix(Ui.RED, Ui.TEXT_2, .3f) : Ui.TEXT_4, GpuContext.REGULAR);
            }
            ui.tooltip(FIELD, problem != null ? problem : "Enter runs " + resolved.command());
        }
        boolean ok = problem != null ? false : !builds.busy();
        float sx = fieldButton("live.build.save", "Save as shortcut", bx, cy, problem == null, problem == null ? "Save “" + resolved.command() + "” for " + builds.project().getFileName() : problem, () -> saveShortcut(command.value()));
        fieldButton("live.build.go", "Run", sx + 4, cy, ok, builds.busy() ? "Wait for the build to finish" : problem != null ? problem : "Run once\tEnter", this::runTyped);
    }

    private float fieldButtonsWidth() {
        GpuContext gpu = app.gpu;
        return gpu.textWidth("Save as shortcut", 11, GpuContext.MEDIUM) + 16 + 4 + gpu.textWidth("Run", 11, GpuContext.MEDIUM) + 16;
    }

    /** A small flat button inside the field, left edge at {@code x}; returns its right edge. */
    private float fieldButton(String id, String label, float x, float cy, boolean enabled, String tip, Runnable click) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float bw = gpu.textWidth(label, 11, GpuContext.MEDIUM) + 16, bh = 16, by = cy - bh / 2;
        ui.region(id, x, by - 2, bw, bh + 4, enabled ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, enabled ? click : null);
        float hoverT = ui.ease("hover." + id, enabled && ui.hover(id));
        Render2D.fillRound(gpu, x, by, bw, bh, 5, enabled ? Ui.mix(0xff242424, 0xff313131, hoverT) : 0xff181818);
        gpu.textMid(label, x + 8, cy, 11, enabled ? Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT) : Ui.TEXT_4, GpuContext.MEDIUM);
        if (tip != null) ui.tooltip(id, tip);
        return x + bw;
    }

    /** Enter in the command field: runs the typed command once and clears the field. */
    void runTyped() {
        if (command.isBlank()) return;
        if (app.runBuildCommand(command.value(), "user") == null) command.set("");
    }

    /** Asks for a name, then saves {@code text} as a shortcut for this project (chosen for Run). */
    private void saveShortcut(String text) {
        BuildRunner builds = app.builds;
        Builds.Resolved resolved;
        try {
            resolved = builds.resolve(text);
        } catch (IllegalArgumentException e) {
            app.overlays.toast(e.getMessage(), Overlays.WARN);
            return;
        }
        app.post(() -> app.overlays.prompt("Save as shortcut", "Runs " + resolved.command() + ". Saved for " + builds.project().getFileName() + " and chosen for Run.",
                Builds.suggestName(resolved.command()), "Save", "Name", 80, name -> {
                    try {
                        Builds.Config c = builds.addCustom(name, resolved.command());
                        if (command.value().strip().equals(text.strip())) command.set("");
                        app.overlays.toast("Saved the shortcut “" + c.name() + "”", Overlays.OK);
                    } catch (IllegalArgumentException e) {
                        app.overlays.toast(e.getMessage(), Overlays.WARN);
                    }
                }));
    }

    private void openMenu(float x, float y) {
        BuildRunner builds = app.builds;
        List<Overlays.Item> items = new ArrayList<>();
        Builds.Config selected = builds.selected();
        for (Builds.Config c : builds.configs()) {
            boolean on = selected != null && c.id().equals(selected.id());
            String hint = c.source().equals("intellij") ? "IntelliJ" : c.source().equals("custom") ? "shortcut" : c.command().replaceFirst("^\\./gradlew ", "");
            items.add(Overlays.Item.of(on ? "check" : "hammer", c.name() + "\t" + hint, () -> builds.select(c.id())));
        }
        if (!builds.configs().isEmpty()) {
            items.add(Overlays.Item.divider());
            Builds.Config after = builds.afterRun();
            String label = after == null ? "Build after team runs" : "Build “" + after.name() + "” after team runs";
            items.add(Overlays.Item.toggle("git-branch", label, () -> builds.afterRun() != null,
                    () -> builds.setAfterRun(builds.afterRun() != null || builds.selected() == null ? null : builds.selected().id()), null));
        }
        // Recent commands go back into the field, where Enter runs them and Save as shortcut keeps them.
        List<String> recent = builds.recent();
        if (!recent.isEmpty()) {
            items.add(Overlays.Item.divider());
            for (String text : recent.subList(0, Math.min(5, recent.size())))
                items.add(Overlays.Item.of("history", app.gpu.ellipsize(text, Overlays.MENU_WIDTH - 60, 12.5f, GpuContext.REGULAR), () -> editCommand(text)));
        }
        List<Builds.Config> shortcuts = builds.configs().stream().filter(c -> c.source().equals("custom")).toList();
        if (!shortcuts.isEmpty()) {
            items.add(Overlays.Item.divider());
            for (Builds.Config c : shortcuts.subList(0, Math.min(8, shortcuts.size())))
                items.add(Overlays.Item.danger("trash-2", "Remove “" + c.name() + "”", () -> {
                    if (builds.removeCustom(c.id())) app.overlays.toast("Removed the shortcut “" + c.name() + "”", Overlays.OK);
                }));
        }
        app.overlays.menu(x, y, items);
    }

    /** Puts {@code text} in the command field and focuses it, caret at the end. */
    void editCommand(String text) {
        command.set(text);
        app.ui.focus(FIELD);
        command.end(false);
    }

    // ── Problems ──────────────────────────────────────────────────────────

    private void drawProblems(List<Builds.Problem> problems, float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float max = Math.max(0, problems.size() * ROW + PAD * 2 - h);
        problemTarget = Ui.clamp(problemTarget, 0, max);
        problemScroll = smooth(problemScroll, problemTarget);
        gpu.clip(x, y, w, h);
        int first = Math.max(0, (int) Math.floor((problemScroll - PAD) / ROW));
        int last = Math.min(problems.size() - 1, (int) Math.ceil((problemScroll + h - PAD) / ROW));
        for (int i = first; i <= last; i++) {
            Builds.Problem p = problems.get(i);
            float ry = y + PAD + i * ROW - problemScroll, cy = ry + ROW / 2;
            String id = "live.build.problem." + i;
            boolean opens = p.path() != null;
            float top = Math.max(ry, y), bottom = Math.min(ry + ROW, y + h);
            if (bottom > top) ui.region(id, x + 6, top, w - 12, bottom - top, opens ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, opens ? () -> open(p.path(), p.line()) : null);
            boolean hovered = ui.hover(id);
            if (hovered) Render2D.fillRound(gpu, x + 6, ry + 1, w - 12, ROW - 2, 6, 0x0bffffff);
            boolean error = p.severity().equals("error");
            app.icons.draw(error ? "ui/circle-alert" : "ui/triangle-alert", x + 14, cy - 6.5f, 13, error ? Ui.RED : Ui.AMBER);
            float tx = x + 36, right = x + w - 12;
            if (p.path() != null) {
                String where = LivePanel.splitPath(p.path())[1] + (p.line() > 0 ? ":" + p.line() : "");
                tx = mono(where, tx, cy, 11, Ui.TEXT, Math.min(right, tx + 180)) + 8;
            }
            if (tx < right - 10) {
                String shown = gpu.ellipsize(p.message(), right - tx, 11.5f, GpuContext.REGULAR);
                gpu.textMid(shown, tx, cy, 11.5f, hovered ? Ui.TEXT_2 : Ui.TEXT_3, GpuContext.REGULAR);
            }
            if (hovered) {
                String location = p.path() == null ? (error ? "Error" : "Warning") : p.path() + (p.line() > 0 ? ":" + p.line() + (p.col() > 0 ? ":" + p.col() : "") : "");
                ui.tooltip(id, location + "\t" + (p.message().length() > 900 ? p.message().substring(0, 900) + "…" : p.message()) + (opens ? "\tClick to open" : ""));
            }
        }
        gpu.unclip();
    }

    // ── Output ────────────────────────────────────────────────────────────

    private void drawOutput(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        BuildRunner builds = app.builds;
        List<BuildRunner.Line> lines = builds.lines();
        if (lines.isEmpty()) {
            Builds.Config selected = builds.selected();
            String text = builds.configs().isEmpty()
                    ? "No build tool found in " + builds.project().getFileName() + ". Add a command from the build menu."
                    : "Press Run or Ctrl B to build “" + (selected == null ? "" : selected.name()) + "”. Output shows up here.";
            String shown = gpu.ellipsize(text, w - 40, 12, GpuContext.REGULAR);
            gpu.textMid(shown, x + (w - gpu.textWidth(shown, 12, GpuContext.REGULAR)) / 2, y + Math.max(20, h / 2), 12, Ui.TEXT_3, GpuContext.REGULAR);
            return;
        }
        long newest = lines.getLast().seq();
        float max = Math.max(0, lines.size() * LINE + PAD * 2 - h);
        if (newest != seenSeq && lines.getFirst().seq() > seenSeq) follow = true; // a new build starts at the bottom again
        seenSeq = newest;
        if (target >= max - 2) follow = true;
        if (follow) target = max;
        target = Ui.clamp(target, 0, max);
        scroll = smooth(Math.min(scroll, max), target);

        float textX = x + 14, right = x + w - 14;
        gpu.clip(x, y, w, h);
        int first = Math.max(0, (int) Math.floor((scroll - PAD) / LINE));
        int last = Math.min(lines.size() - 1, (int) Math.ceil((scroll + h - PAD) / LINE));
        Path root = builds.running() != null ? builds.running().folder() : builds.last() != null ? builds.last().folder() : builds.project();
        for (int i = first; i <= last; i++) {
            BuildRunner.Line line = lines.get(i);
            float ly = y + PAD + i * LINE - scroll, cy = ly + LINE / 2;
            String text = line.text();
            if (text.isBlank()) continue;
            Matcher m = LOCATION.matcher(text);
            boolean opens = m.find();
            String id = "live.build.line." + line.seq();
            float top = Math.max(ly, y), bottom = Math.min(ly + LINE, y + h);
            if (bottom > top) {
                String file = opens ? m.group(1) : null;
                int at = opens ? Integer.parseInt(m.group(2)) : 0;
                ui.region(id, x + 6, top, w - 12, bottom - top, opens ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, opens ? () -> open(Builds.relative(file, root), at) : null);
            }
            boolean hovered = ui.hover(id);
            if (hovered) Render2D.fillRound(gpu, x + 6, ly, w - 12, LINE, 5, 0x08ffffff);
            mono(text, textX, cy, 11, hovered && opens ? Ui.TEXT : colour(line), right);
            if (hovered && gpu.textWidth("M", 11, GpuContext.MONO) * text.length() > right - textX) ui.tooltip(id, text.length() > 1500 ? text.substring(0, 1500) + "…" : text);
        }
        gpu.unclip();
    }

    private static int colour(BuildRunner.Line line) {
        String t = line.text().stripLeading();
        if (t.startsWith("BUILD SUCCESSFUL") || t.startsWith("Finished in")) return Ui.mix(Ui.GREEN, Ui.TEXT_2, .25f);
        if (t.startsWith("BUILD FAILED") || t.startsWith("FAILURE:") || t.startsWith("Failed with exit code") || t.contains(": error:") || t.startsWith("e: ") || t.endsWith(" FAILED"))
            return Ui.mix(Ui.RED, Ui.TEXT_2, .3f);
        if (t.contains(": warning:") || t.startsWith("w: ")) return Ui.mix(Ui.AMBER, Ui.TEXT_2, .35f);
        if (t.startsWith("> Task ") || t.startsWith("$ ") || t.equals("Stopped.")) return Ui.TEXT_3;
        return line.err() ? Ui.TEXT_2 : Ui.mix(Ui.TEXT_2, Ui.TEXT, .2f);
    }

    private void open(String path, int line) {
        BuildRunner builds = app.builds;
        Path base = builds.last() != null ? builds.last().folder() : builds.project();
        Path file = LivePanel.resolve(path, base);
        if ((file == null || !Files.isRegularFile(file)) && path != null) file = LivePanel.resolve(path, builds.project());
        if (file == null || !Files.isRegularFile(file)) {
            app.overlays.toast(path + " isn't a file that can be opened", Overlays.WARN);
            return;
        }
        app.openFile(file, Math.max(0, line));
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private float smooth(float value, float goal) {
        Ui ui = app.ui;
        float k = ui.instant ? 1 : 1 - (float) Math.exp(-16 * ui.dt);
        float next = value + (goal - value) * k;
        if (Math.abs(goal - next) > .01f) ui.animating = true; else next = goal;
        return next;
    }

    /** Monospace text cut arithmetically to {@code right}; returns the x after it. */
    private float mono(String text, float x, float cy, float size, int colour, float right) {
        if (text == null || text.isEmpty() || x >= right) return x;
        GpuContext gpu = app.gpu;
        float cw = gpu.textWidth("M", size, GpuContext.MONO);
        int fit = (int) Math.floor((right - x) / cw);
        if (fit <= 0) return x;
        String shown = text.length() <= fit ? text : text.substring(0, Math.max(0, fit - 1)) + "…";
        gpu.textMid(shown, x, cy, size, colour, GpuContext.MONO);
        return x + shown.length() * cw;
    }
}
