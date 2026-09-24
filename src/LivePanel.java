import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The bottom strip: what the agents are doing in the code, as it happens.
 *
 * <ul>
 *   <li><b>Activity</b> — a "now" strip of busy agents plus a timeline of reads, edits, commands and
 *       messages; paths open in the code view.</li>
 *   <li><b>Changes</b> — the files the run changed (git status + line counts of the run folder), with
 *       "Apply to project" when the run worked in an isolated worktree.</li>
 *   <li><b>Output</b> — raw CLI output with an agent gutter.</li>
 *   <li><b>Build</b> — the project's build configurations, output and problems ({@link BuildPanel}).</li>
 * </ul>
 *
 * Every row has the same height per tab, so drawing, hit testing and scrolling are O(visible rows).
 * Nothing here renders continuously when the app is idle: timers use {@code ui.wake}.
 */
final class LivePanel {
    static final int ACTIVITY = 0, CHANGES = 1, OUTPUT = 2, BUILD = 3;
    private static final String[] TAB_NAMES = {"Activity", "Changes", "Output", "Build"};
    private static final float HEADER = Ui.HEADER, ROW = 22, LINE = 18, NOW = 32, INFO = 28, PAD = 6, JOB = 28;
    /** Job rows shown before the rest fold into "n more". */
    private static final int JOBS_SHOWN = 3;
    private static final int BG = 0xff131313, ROW_HOVER = 0x0bffffff, CARD = 0xff212121;
    private static final Set<String> ACTIVE = Set.of("Working", "Thinking", "Discussing", "Delegated", "Waiting");
    private static final Pattern ANSI = Pattern.compile("\\[[0-9;?]*[ -/]*[@-~]|[()][A-Z0-9]|[=>]");

    private final GpuWorkspace app;
    private int tab = ACTIVITY;
    private double tabSwitched = -1;
    private final Scroller[] scrollers = {new Scroller(ROW, true), new Scroller(ROW, false), new Scroller(LINE, true)};

    // Activity filter ("only the selected agent") and its cached row list.
    private boolean onlySelected;
    private List<GpuWorkspace.Activity> filtered = List.of();
    private String filteredAgent;
    private int filteredSize = -1;
    private GpuWorkspace.Activity filteredFirst, filteredLast;

    // Changes: background scans of the run folder.
    private GitChanges.Snapshot snapshot;
    private Path scanFolder;
    private boolean scanning, scanQueued, wasVisible;
    private long lastScanNanos = Long.MIN_VALUE / 2;
    private double scanDueAt = -1;
    private int generation;
    private GpuWorkspace.Activity editsSeen;
    private boolean wasBusy;
    private double applyArmedAt = -1;
    private boolean applying;

    private final Map<Long, String> clockCache = new HashMap<>();

    LivePanel(GpuWorkspace app) { this.app = app; }

    // ── Hooks used by the workspace ───────────────────────────────────────

    void scroll(double dy) {
        if (tab == BUILD) app.buildPanel.scroll(dy);
        else scrollers[tab].wheel(dy);
    }

    int tab() { return tab; }

    void showTab(int index) {
        index = Math.max(0, Math.min(BUILD, index));
        if (index == tab) return;
        tab = index;
        tabSwitched = app.ui == null ? 0 : app.ui.time;
        applyArmedAt = -1;
    }

    /** Scans the run folder on the calling thread (smoke renders; the app itself scans in the background). */
    void refreshChangesNow() {
        Path folder = changesFolder();
        generation++;
        scanning = false;
        scanQueued = false;
        scanFolder = folder;
        snapshot = GitChanges.scan(folder);
        lastScanNanos = System.nanoTime();
        editsSeen = app.activity.isEmpty() ? null : app.activity.getLast();
    }

    GitChanges.Snapshot changes() { return snapshot; }

    // ── Pure helpers (tested) ─────────────────────────────────────────────

    /** Elapsed seconds as m:ss, or h:mm:ss past an hour. */
    static String clock(long seconds) {
        seconds = Math.max(0, seconds);
        long h = seconds / 3600, m = seconds % 3600 / 60, s = seconds % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }

    /** {directory-with-trailing-slash, file name}. */
    static String[] splitPath(String path) {
        if (path == null) return new String[]{"", ""};
        String p = path.replace('\\', '/');
        int slash = p.endsWith("/") ? p.lastIndexOf('/', p.length() - 2) : p.lastIndexOf('/');
        return slash < 0 ? new String[]{"", p} : new String[]{p.substring(0, slash + 1), p.substring(slash + 1)};
    }

    /** Short label for the activity kind column; empty for kinds without one. */
    static String kindTag(String kind) {
        return switch (kind == null ? "" : kind) {
            case "read" -> "Read";
            case "edit" -> "Edit";
            case "command" -> "Run";
            case "search" -> "Search";
            case "message" -> "Note";
            case "think" -> "Think";
            case "task" -> "Job";
            case "workflow" -> "Flow";
            case "ask" -> "Ask";
            case "report" -> "Report";
            case "handoff" -> "Handoff";
            case "error" -> "Error";
            default -> "";
        };
    }

    private static final String[] KIND_TAGS = {"Read", "Edit", "Run", "Search", "Note", "Think", "Job", "Flow", "Ask", "Report", "Handoff", "Error"};

    static String kindLabel(String kind) {
        return switch (kind == null ? "" : kind) {
            case "edit" -> "Edit";
            case "command" -> "Command";
            case "read" -> "Read";
            case "search" -> "Search";
            case "message" -> "Message";
            case "think" -> "Thinking";
            case "task" -> "Task";
            case "workflow" -> "Workflow";
            case "ask" -> "Question";
            case "report" -> "Report";
            case "handoff" -> "Handoff";
            case "error" -> "Error";
            default -> kind == null ? "" : kind;
        };
    }

    /** A path an agent mentioned, made absolute against {@code base}; null when blank or not a valid path. */
    static Path resolve(String path, Path base) {
        if (path == null || path.isBlank()) return null;
        try {
            Path p = Path.of(path.strip());
            if (p.isAbsolute()) return p.normalize();
            return base == null ? p.toAbsolutePath().normalize() : base.resolve(p).normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    // ── Frame ─────────────────────────────────────────────────────────────

    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        ui.panel(x, y, w, h, BG);
        ui.region("live", x, y, w, h, Ui.CURSOR_ARROW, null);

        pollChanges();
        if (applyArmedAt >= 0) {
            if (ui.time - applyArmedAt > 4) applyArmedAt = -1; else ui.wake(applyArmedAt + 4);
        }

        // The header row is a bar in the panel colour the Project and Chat panels use.
        Render2D.fillRoundEach(gpu, x, y, w, HEADER, 12, 12, 0, 0, Ui.PANEL);
        float actionsLeft = drawActions(x, y, w);
        drawHeader(x, y, actionsLeft);
        ui.hairline(x, y + HEADER, x + w, Ui.HAIRLINE);

        float bodyY = y + HEADER + 1, bodyH = h - HEADER - 1 - PAD;
        float enter = tabSwitched < 0 ? 1 : Ui.easeOut(ui.progress(tabSwitched, .2));
        gpu.pushOpacity(.25f + .75f * enter);
        gpu.pushTransform();
        gpu.translate(0, (1 - enter) * 4);
        switch (tab) {
            case CHANGES -> drawChanges(x, bodyY, w, bodyH);
            case OUTPUT -> drawOutput(x, bodyY, w, bodyH);
            case BUILD -> app.buildPanel.draw(x, bodyY, w, bodyH);
            default -> drawActivity(x, bodyY, w, bodyH);
        }
        gpu.popTransform();
        gpu.popOpacity();
    }

    // ── Header ────────────────────────────────────────────────────────────

    private void drawHeader(float x, float y, float right) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float cy = y + HEADER / 2;
        gpu.textMid("Live", x + 14, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);

        // Tabs with a sliding plate.
        float tx = x + 14 + gpu.textWidth("Live", Ui.TITLE_SIZE, GpuContext.MEDIUM) + 12;
        float[] tabX = new float[TAB_NAMES.length], tabW = new float[TAB_NAMES.length];
        String[] badges = new String[TAB_NAMES.length];
        GitChanges.Snapshot snap = snapshot;
        if (snap != null && snap.ready() && !snap.changes().isEmpty())
            badges[CHANGES] = snap.changes().size() + (snap.truncated() ? "+" : "");
        BuildRunner.Result build = app.builds.last();
        if (!app.builds.busy() && build != null && !build.ok() && !build.stopped() && build.problems() > 0) badges[BUILD] = String.valueOf(build.problems());
        float cursor = tx;
        for (int i = 0; i < TAB_NAMES.length; i++) {
            float lw = gpu.textWidth(TAB_NAMES[i], 11.5f, GpuContext.MEDIUM);
            float bw = badges[i] == null ? 0 : gpu.textWidth(badges[i], 11.5f, GpuContext.REGULAR) + 6;
            tabX[i] = cursor;
            tabW[i] = lw + 20 + bw;
            cursor += tabW[i] + 2;
        }
        float plateX = ui.ease("live.tab.x", tabX[tab], 20), plateW = ui.ease("live.tab.w", tabW[tab], 20);
        Render2D.fillRound(gpu, plateX, cy - 11, plateW, 22, 7, 0xff242424);
        for (int i = 0; i < TAB_NAMES.length; i++) {
            int index = i;
            String id = "live.tab." + i;
            ui.region(id, tabX[i], cy - 12, tabW[i], 24, Ui.CURSOR_HAND, () -> showTab(index));
            float on = Math.max(0, 1 - Math.abs(plateX - tabX[i]) / Math.max(1, tabW[i]));
            float hoverT = ui.ease("hover." + id, ui.hover(id) && i != tab);
            if (hoverT > .01f) Render2D.fillRound(gpu, tabX[i], cy - 11, tabW[i], 22, 7, Ui.alpha(0xff1c1c1c, hoverT * (1 - on)));
            int colour = Ui.mix(Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT), Ui.TEXT, on);
            gpu.textMid(TAB_NAMES[i], tabX[i] + 10, cy, 11.5f, colour, GpuContext.MEDIUM);
            float after = tabX[i] + 10 + gpu.textWidth(TAB_NAMES[i], 11.5f, GpuContext.MEDIUM);
            if (badges[i] != null) gpu.textMid(badges[i], after + 6, cy, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
        }

        // Run status: text and elapsed clock, whatever fits before the actions.
        float sx = cursor + 14;
        if (right - sx < 24) return;
        String clock = null;
        if (app.busy) {
            double elapsed = Math.max(0, ui.time - app.runStarted);
            clock = clock((long) elapsed);
            ui.wake(app.runStarted + Math.floor(elapsed) + 1);
        }
        float clockW = clock == null ? 0 : gpu.textWidth(clock, 10.5f, GpuContext.MONO) + 10;
        float room = right - 14 - sx - clockW;
        String status = app.status == null ? "" : app.status;
        if (room > 30 && !status.isEmpty()) {
            String shown = gpu.ellipsize(status, room, 11.5f, GpuContext.REGULAR);
            gpu.textMid(shown, sx, cy, 11.5f, app.busy ? Ui.TEXT_2 : Ui.TEXT_3, GpuContext.REGULAR);
            if (!shown.equals(status)) {
                ui.region("live.status", sx, cy - 10, gpu.textWidth(shown, 11.5f, GpuContext.REGULAR), 20, Ui.CURSOR_ARROW, null);
                ui.tooltip("live.status", status);
            }
            sx += gpu.textWidth(shown, 11.5f, GpuContext.REGULAR) + 10;
        }
        if (clock != null && sx + clockW - 10 < right - 8) gpu.textMid(clock, sx, cy + .5f, 10.5f, Ui.TEXT_3, GpuContext.MONO);
    }

    /** Per-tab actions, right-aligned; returns the left edge they occupy. */
    private float drawActions(float x, float y, float w) {
        Ui ui = app.ui;
        float right = x + w - 10, cy = y + HEADER / 2;
        // The terminal opens in this panel's place.
        right -= 24;
        ui.iconButton("live.terminal", "square-terminal", right, cy - 12, 24, 15, "Terminal\tAlt+F12", app::toggleTerminal);
        right -= 8;
        switch (tab) {
            case BUILD -> right = app.buildPanel.drawActions(right, cy);
            case OUTPUT -> {
                right -= 24;
                ui.iconButton("live.clear", "eraser", right, cy - 12, 24, 14, "Clear output", () -> {
                    app.log.clear();
                    scrollers[OUTPUT].reset();
                });
            }
            case CHANGES -> {
                if (app.runIsolated && app.runDir != null) right = applyButton(right, cy, w < 720) - 6;
                right = refreshButton(right, cy);
            }
            default -> right = onlyToggle(right, cy, w < 720);
        }
        return limitMeter(right, cy);
    }

    /**
     * The plan's five-hour window as a thin meter: the thing to look at before starting a big run. Amber from 75%, red from
     * 90%; nothing is drawn until a CLI has reported it.
     */
    private float limitMeter(float right, float cy) {
        if (app.limitFivePct < 0) return right;
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        int pct = Math.max(0, Math.min(100, app.limitFivePct));
        String label = pct + "%";
        float labelW = gpu.textWidth(label, 10.5f, GpuContext.MONO);
        float barW = 44, w = barW + 6 + labelW;
        float bx = right - w;
        int colour = pct >= 90 ? Ui.RED : pct >= 75 ? Ui.AMBER : Ui.TEXT_3;
        Render2D.fillRound(gpu, bx, cy - 2.5f, barW, 5, 2.5f, 0xff2a2a2a);
        if (pct > 0) Render2D.fillRound(gpu, bx, cy - 2.5f, Math.max(3, barW * pct / 100f), 5, 2.5f, colour);
        gpu.textMid(label, bx + barW + 6, cy + .5f, 10.5f, colour, GpuContext.MONO);
        StringBuilder tip = new StringBuilder(pct + "% of your 5-hour window used");
        if (app.limitSevenPct >= 0) tip.append(", ").append(app.limitSevenPct).append("% of the 7-day one");
        if (app.limitResetsAt > 0) {
            long left = app.limitResetsAt - System.currentTimeMillis();
            if (left > 0) tip.append(" — resets in ").append(left >= 3_600_000 ? (left / 3_600_000) + "h " + (left % 3_600_000) / 60_000 + "m" : (left / 60_000) + "m");
        }
        ui.region("live.limits", bx, cy - 11, w, 22, Ui.CURSOR_ARROW, null);
        ui.tooltip("live.limits", tip.toString());
        return bx - 10;
    }

    private float onlyToggle(float right, float cy, boolean compact) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        Team.Agent agent = app.agent(app.selected);
        if (agent == null) { onlySelected = false; return right; }
        String id = "live.only";
        String label = compact ? agent.name() : "Only " + agent.name();
        label = gpu.ellipsize(label, compact ? 90 : 150, 11, GpuContext.MEDIUM);
        float bw = gpu.textWidth(label, 11, GpuContext.MEDIUM) + 13 + 8 + 10 + (onlySelected ? 16 : 0) + 4;
        float bx = right - bw, by = cy - 11;
        ui.region(id, bx, by, bw, 22, Ui.CURSOR_HAND, () -> {
            onlySelected = !onlySelected;
            scrollers[ACTIVITY].reset();
        });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        float onT = ui.ease("live.only.on", onlySelected);
        Render2D.fillRound(gpu, bx, by, bw, 22, 6, Ui.alpha(Ui.mix(0xff222222, 0xff333333, onT), Math.max(hoverT, onT)));
        app.icons.provider(agent.provider(), agent.model(), bx + 8, cy - 6.5f, 13, Math.round(150 + 105 * Math.max(onT, hoverT)));
        gpu.textMid(label, bx + 8 + 13 + 7, cy, 11, Ui.mix(Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT), Ui.TEXT, onT), GpuContext.MEDIUM);
        if (onlySelected) app.icons.draw("ui/x", bx + bw - 8 - 11, cy - 5.5f, 11, Ui.mix(Ui.TEXT_3, Ui.TEXT, hoverT));
        ui.tooltip(id, onlySelected ? "Showing only " + agent.name() + "\tclick to show everyone" : "Show only " + agent.name() + "'s activity");
        return bx - 6;
    }

    /** Small text button; returns its left edge. */
    private float refreshButton(float right, float cy) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = "live.refresh";
        boolean checking = scanning || scanQueued;
        String label = checking ? "Checking…" : "Refresh";
        float bw = gpu.textWidth(label, 11, GpuContext.MEDIUM) + 16, bh = 24, bx = right - bw, by = cy - bh / 2;
        ui.region(id, bx, by, bw, bh, Ui.CURSOR_HAND, () -> requestScan(0));
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        if (hoverT > .01f) Render2D.fillRound(gpu, bx, by, bw, bh, 6, Ui.alpha(0xff262626, hoverT));
        gpu.textMid(label, bx + 8, cy, 11, checking ? Ui.TEXT_3 : Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT), GpuContext.MEDIUM);
        ui.tooltip(id, "Look for changes in the run folder");
        return bx;
    }

    private float applyButton(float right, float cy, boolean compact) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = "live.apply";
        boolean armed = applyArmedAt >= 0;
        GitChanges.Snapshot snap = snapshot;
        boolean nothing = snap != null && snap.ready() && snap.changes().isEmpty();
        boolean enabled = !applying && !app.busy && !nothing;
        String label = applying ? "Applying…" : armed ? "Click again to apply" : compact ? "Apply" : "Apply to project";
        float bw = gpu.textWidth(label, 11, GpuContext.MEDIUM) + 24, bh = 24;
        float bx = right - bw, by = cy - bh / 2;
        ui.region(id, bx, by, bw, bh, enabled ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, enabled ? this::applyClicked : null);
        float hoverT = ui.ease("hover." + id, enabled && ui.hover(id));
        float armT = ui.ease("live.apply.armed", armed);
        float pressT = ui.ease("press." + id, ui.held(id) ? 1 : 0, 30);
        gpu.pushTransform();
        gpu.scaleAbout(bx + bw / 2, cy, 1 - pressT * .04f);
        int fill = Ui.mix(Ui.mix(0xff262626, 0xff303030, hoverT), 0xff3a3a3a, armT);
        Render2D.fillRound(gpu, bx, by, bw, bh, 6, enabled ? fill : 0xff1a1a1a);
        int colour = !enabled && !applying ? Ui.TEXT_4 : armed ? Ui.mix(Ui.AMBER, Ui.TEXT, .35f) : Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT);
        gpu.textMid(label, bx + 12, cy, 11, colour, GpuContext.MEDIUM);
        gpu.popTransform();
        if (!applying) {
            String tip = app.busy ? "Available when the run finishes" : nothing ? "No changes to apply"
                    : armed ? "Stages the worktree and applies its diff to " + app.projectPath().getFileName() : "Copy the worktree's changes into the project folder";
            ui.tooltip(id, tip);
        }
        return bx;
    }

    private void applyClicked() {
        if (!app.runIsolated || app.runDir == null || applying || app.busy) return;
        if (applyArmedAt < 0) {
            applyArmedAt = app.ui.time;
            return;
        }
        applyArmedAt = -1;
        applyNow(null);
    }

    /**
     * Applies the isolated run's changes to the project in the background (no confirm step: the phone remote asks
     * first). Returns false when a run is active, there is no worktree or an apply is already running.
     */
    boolean applyNow(java.util.function.Consumer<GitChanges.Applied> done) {
        if (!app.runIsolated || app.runDir == null || applying || app.busy) return false;
        applying = true;
        Path worktree = app.runDir, project = app.projectPath();
        boolean isolated = app.runIsolated;
        Thread.ofVirtual().name("pointbridge-apply").start(() -> {
            GitChanges.Applied result = GitChanges.apply(worktree, project, isolated);
            app.post(() -> {
                applying = false;
                app.overlays.toast(result.message(), result.ok() ? Overlays.OK : Overlays.ERROR);
                if (result.ok() && app.project != null) app.project.refresh();
                if (app.ui != null) requestScan(0);
                if (done != null) done.accept(result);
            });
        });
        return true;
    }

    // ── Activity ──────────────────────────────────────────────────────────

    private List<GpuWorkspace.Activity> activityRows() {
        List<GpuWorkspace.Activity> all = app.activity;
        String agent = app.selected;
        if (!onlySelected || agent == null) return all;
        GpuWorkspace.Activity first = all.isEmpty() ? null : all.getFirst(), last = all.isEmpty() ? null : all.getLast();
        if (!agent.equals(filteredAgent) || filteredSize != all.size() || first != filteredFirst || last != filteredLast) {
            if (filteredAgent != null && !agent.equals(filteredAgent)) scrollers[ACTIVITY].reset();
            List<GpuWorkspace.Activity> rows = new ArrayList<>();
            for (var a : all) if (agent.equals(a.agentId())) rows.add(a);
            filtered = rows;
            filteredAgent = agent;
            filteredSize = all.size();
            filteredFirst = first;
            filteredLast = last;
        }
        return filtered;
    }

    private List<String> activeAgents() {
        List<String> out = new ArrayList<>();
        for (Team.Agent a : app.agents) if (ACTIVE.contains(app.statuses.getOrDefault(a.id(), ""))) out.add(a.id());
        out.sort(Comparator.comparingInt(id -> switch (app.statuses.get(id)) {
            case "Working" -> 0;
            case "Thinking", "Discussing" -> 1;
            default -> 2;
        }));
        return out;
    }

    private void drawActivity(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        List<GpuWorkspace.Activity> rows = activityRows();
        float listY = y, listH = h;
        // Jobs running at once: one row each, with who works on it and a Stop.
        // Claude mode has no jobs: a message is one session's turn, and its chat says so and can stop it.
        List<Execution.JobInfo> jobs = app.execution == null || app.claudeMode() ? List.of() : app.execution.jobs();
        if (!jobs.isEmpty()) lastJobs = jobs;
        float jobsT = ui.ease("live.jobs", !jobs.isEmpty());
        if (jobsT > .01f && !lastJobs.isEmpty()) {
            int shown = Math.min(lastJobs.size(), JOBS_SHOWN) + (lastJobs.size() > JOBS_SHOWN ? 1 : 0);
            float full = PAD + shown * JOB + PAD, band = full * Ui.easeOut(jobsT);
            gpu.clip(x, y, w, band);
            gpu.pushOpacity(jobsT);
            drawJobs(x, y - (1 - jobsT) * 6, w, lastJobs, jobs.isEmpty());
            gpu.popOpacity();
            gpu.unclip();
            ui.hairline(x + 12, y + band - .5f, x + w - 12, Ui.alpha(Ui.HAIRLINE, jobsT));
            listY += band;
            listH -= band;
        }
        List<String> active = app.busy ? activeAgents() : List.of();
        float nowT = ui.ease("live.now", !active.isEmpty());
        if (nowT > .01f) {
            float band = NOW * Ui.easeOut(nowT);
            gpu.clip(x, listY, w, band);
            gpu.pushOpacity(nowT);
            drawNow(x, listY - (1 - nowT) * 6, w, active);
            gpu.popOpacity();
            gpu.unclip();
            ui.hairline(x + 12, listY + band - .5f, x + w - 12, Ui.alpha(Ui.HAIRLINE, nowT));
            listY += band;
            listH -= band;
        }

        if (rows.isEmpty()) {
            Team.Agent only = onlySelected ? app.agent(app.selected) : null;
            empty(x, listY, w, listH, only != null ?"No activity from " + only.name() + " yet."
                    : "Agent activity will appear here — file reads, edits and commands as they happen.");
            return;
        }

        Scroller s = scrollers[ACTIVITY];
        s.update(ui, rows, rows.size() * ROW + PAD * 2, listH);

        // Columns.
        boolean narrow = w < 640;
        float timeX = x + 14, agentX = x + 58;
        float nameW = 0;
        if (!narrow) for (Team.Agent a : app.agents) nameW = Math.max(nameW, gpu.textWidth(a.name(), 11.5f, GpuContext.MEDIUM));
        float agentW = narrow ? 16 : Ui.clamp(nameW + 21, 90, 150);
        float tagW = 0;
        for (String tag : KIND_TAGS) tagW = Math.max(tagW, gpu.textWidth(tag, 11, GpuContext.REGULAR));
        float kindX = agentX + agentW + 12, detailX = kindX + tagW + 12, right = x + w - 14;

        gpu.clip(x, listY, w, listH);
        int first = Math.max(0, (int) Math.floor((s.scroll - PAD) / ROW));
        int last = Math.min(rows.size() - 1, (int) Math.ceil((s.scroll + listH - PAD) / ROW));
        for (int i = first; i <= last; i++) {
            GpuWorkspace.Activity a = rows.get(i);
            float ry = listY + PAD + i * ROW - s.scroll;
            GpuWorkspace.Activity previous = i > 0 ? rows.get(i - 1) : null;
            boolean runStart = previous == null || !Objects.equals(previous.agentId(), a.agentId());
            drawActivityRow(a, i, x, ry, w, listY, listH, timeX, agentX, agentW, kindX, detailX, right, runStart, narrow);
        }
        gpu.unclip();
        jumpPill(s, rows, x, listY, w, listH, "New activity");
    }

    private void drawActivityRow(GpuWorkspace.Activity a, int index, float x, float ry, float w, float listY, float listH,
                                 float timeX, float agentX, float agentW, float kindX, float detailX, float right,
                                 boolean runStart, boolean narrow) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = "live.act." + index;
        boolean clickable = a.path() != null && !a.path().isBlank();
        float top = Math.max(ry, listY), bottom = Math.min(ry + ROW, listY + listH);
        if (bottom > top) ui.region(id, x + 6, top, w - 12, bottom - top, clickable ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, clickable ? () -> openActivityPath(a.path()) : null);
        boolean hovered = ui.hover(id);
        float appear = Ui.easeOut(ui.progress(a.born(), .32));
        gpu.pushOpacity(appear);
        gpu.pushTransform();
        gpu.translate(0, (1 - appear) * 7);
        float cy = ry + ROW / 2;
        if (hovered) Render2D.fillRound(gpu, x + 6, ry + 1, w - 12, ROW - 2, 6, ROW_HOVER);

        gpu.textMid(time(a.at()), timeX, cy + .5f, 10.5f, hovered ? Ui.TEXT_3 : Ui.TEXT_4, GpuContext.MONO);

        Team.Agent agent = app.agent(a.agentId());
        if (runStart) {
            if (agent != null) app.icons.provider(agent.provider(), agent.model(), agentX, cy - 6.5f, 13, 255);
            else app.icons.draw("ui/bot", agentX, cy - 6.5f, 13, Ui.TEXT_3);
            if (!narrow) {
                String name = agent == null ? (a.agentId() == null ? "" : a.agentId()) : agent.name();
                gpu.textMid(gpu.ellipsize(name, agentW - 20, 11.5f, GpuContext.MEDIUM), agentX + 20, cy, 11.5f, Ui.TEXT_2, GpuContext.MEDIUM);
            }
        }

        String kind = a.kind() == null ? "" : a.kind();
        String tag = kindTag(kind);
        if (!tag.isEmpty()) gpu.textMid(tag, kindX, cy, 11, kind.equals("error") ? Ui.mix(Ui.RED, Ui.TEXT, .35f) : Ui.TEXT_3, GpuContext.REGULAR);
        drawDetail(a, detailX, cy, (hovered && clickable ? right - 44 : right), hovered);
        if (hovered && clickable) {
            gpu.textMid("Open", right - 36, cy, 10.5f, Ui.TEXT_3, GpuContext.MEDIUM);
            app.icons.draw("ui/chevron-right", right - 10, cy - 5, 10, Ui.TEXT_3);
        }
        gpu.popTransform();
        gpu.popOpacity();

        if (hovered) {
            String name = agent == null ? String.valueOf(a.agentId()) : agent.name();
            String label = kindLabel(kind);
            String meta = label.isEmpty() ? timeSeconds(a.at()) : label + " at " + timeSeconds(a.at());
            boolean mono = kind.equals("command") || (a.detail() != null && a.detail().equals(a.path()));
            String body = cap(a.detail(), 1500);
            if (clickable && (body == null || !body.contains(a.path()))) body = (body == null ? "" : body + "\n") + a.path();
            String fBody = body;
            ui.tooltip(id, () -> paintCard(agent, name, meta, fBody, mono ? GpuContext.MONO : GpuContext.REGULAR, clickable ? "Click to open in the editor" : null));
        }
    }

    /** Detail column: file paths in monospace (dim directory, bright name), commands in monospace, prose otherwise. */
    private void drawDetail(GpuWorkspace.Activity a, float x, float cy, float right, boolean hovered) {
        GpuContext gpu = app.gpu;
        String kind = a.kind() == null ? "" : a.kind();
        String detail = oneLine(cap(a.detail(), 600));
        String path = a.path() == null || a.path().isBlank() ? null : a.path();
        int prose = switch (kind) {
            case "report" -> Ui.TEXT;
            case "error" -> Ui.mix(Ui.RED, Ui.TEXT, .35f);
            case "think" -> Ui.TEXT_3;
            default -> Ui.TEXT_2;
        };
        if (kind.equals("command") && path == null) {
            float cx = seg("$", x, cy, 11, Ui.TEXT_4, GpuContext.MONO, right);
            monoSeg(detail, cx + 7, cy, 11, hovered ? Ui.TEXT : Ui.mix(Ui.TEXT_2, Ui.TEXT, .35f), right);
            return;
        }
        if (path != null) {
            int at = detail.indexOf(path);
            if (at >= 0) {
                String before = detail.substring(0, at).stripTrailing(), after = detail.substring(at + path.length()).stripLeading();
                float cx = x;
                if (!before.isEmpty()) cx = seg(before, cx, cy, 11.5f, Ui.TEXT_3, GpuContext.REGULAR, right) + 6;
                cx = pathSeg(path, cx, cy, right, hovered);
                if (!after.isEmpty() && cx < right - 20) seg(after, cx + 6, cy, 11.5f, Ui.TEXT_3, GpuContext.REGULAR, right);
                return;
            }
            float cx = detail.isEmpty() ? x : seg(detail, x, cy, 11.5f, prose, GpuContext.REGULAR, right - 120) + 8;
            pathSeg(path, cx, cy, right, hovered);
            return;
        }
        seg(detail, x, cy, 11.5f, prose, GpuContext.REGULAR, right);
    }

    /** Draws text ellipsized to {@code right}; returns the x after it. */
    private float seg(String text, float x, float cy, float size, int colour, int face, float right) {
        if (text == null || text.isEmpty() || x >= right) return x;
        if (face == GpuContext.MONO) return monoSeg(text, x, cy, size, colour, right);
        String shown = app.gpu.ellipsize(text, right - x, size, face);
        app.gpu.textMid(shown, x, cy, size, colour, face);
        return x + app.gpu.textWidth(shown, size, face);
    }

    /** Monospace fast path: characters are cut arithmetically instead of by repeated measuring. */
    private float monoSeg(String text, float x, float cy, float size, int colour, float right) {
        if (text == null || text.isEmpty() || x >= right) return x;
        GpuContext gpu = app.gpu;
        float cw = gpu.textWidth("M", size, GpuContext.MONO);
        int fit = (int) Math.floor((right - x) / cw);
        if (fit <= 0) return x;
        String shown = text.length() <= fit ? text : text.substring(0, Math.max(0, fit - 1)) + "…";
        gpu.textMid(shown, x, cy, size, colour, GpuContext.MONO);
        return x + shown.length() * cw;
    }

    /** A path with the directory dimmed and the file name bright; long directories lose their start first. */
    private float pathSeg(String path, float x, float cy, float right, boolean hovered) {
        GpuContext gpu = app.gpu;
        String[] parts = splitPath(path);
        float cw = gpu.textWidth("M", 11, GpuContext.MONO);
        int fit = (int) Math.floor((right - x) / cw);
        if (fit <= 0) return x;
        String dir = parts[0], name = parts[1];
        if (dir.length() + name.length() > fit) {
            int dirRoom = fit - name.length();
            if (dirRoom >= 4) dir = "…" + dir.substring(dir.length() - (dirRoom - 1));
            else { dir = ""; if (name.length() > fit) name = name.substring(0, Math.max(0, fit - 1)) + "…"; }
        }
        if (!dir.isEmpty()) gpu.textMid(dir, x, cy, 11, hovered ? Ui.TEXT_2 : Ui.TEXT_3, GpuContext.MONO);
        float nx = x + dir.length() * cw;
        gpu.textMid(name, nx, cy, 11, Ui.TEXT, GpuContext.MONO);
        return nx + name.length() * cw;
    }

    private void drawNow(float x, float y, float w, List<String> ids) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float cx = x + 12, ch = 22, top = y + (NOW - ch) / 2, cy = top + ch / 2, maxRight = x + w - 12;
        for (int i = 0; i < ids.size(); i++) {
            String agentId = ids.get(i);
            Team.Agent agent = app.agent(agentId);
            String status = app.statuses.getOrDefault(agentId, "");
            String doing = app.doing(agentId);
            String name = agent == null ? agentId : agent.name();
            String what = doing == null || doing.isBlank() ? status : oneLine(cap(doing, 200));
            float nameW = gpu.textWidth(name, 11, GpuContext.MEDIUM);
            float fixed = 9 + 13 + 6 + nameW + 7 + 11;
            float whatW = Math.min(gpu.textWidth(what, 11, GpuContext.REGULAR), 260);
            boolean more = i < ids.size() - 1;
            float reserve = more ? 44 : 0;
            if (cx + fixed + whatW > maxRight - reserve) {
                whatW = maxRight - reserve - cx - fixed;
                if (whatW < 50) {
                    String plus = "+" + (ids.size() - i);
                    float pw = gpu.textWidth(plus, 11, GpuContext.MEDIUM) + 16;
                    if (cx + pw <= maxRight) {
                        Render2D.fillRound(gpu, cx, top, pw, ch, 6, 0xff1c1c1c);
                        gpu.textMid(plus, cx + 8, cy, 11, Ui.TEXT_3, GpuContext.MEDIUM);
                    }
                    break;
                }
            }
            float cw = fixed + whatW;
            String cid = "live.now." + agentId;
            ui.region(cid, cx, top, cw, ch, Ui.CURSOR_HAND, () -> {
                app.select(agentId);
                app.selection.clear();
                app.selection.add(agentId);
            });
            float hoverT = ui.ease("hover." + cid, ui.hover(cid));
            boolean selected = agentId.equals(app.selected);
            float selectedT = ui.ease("live.now.selected." + agentId, selected);
            Render2D.fillRound(gpu, cx, top, cw, ch, 6, Ui.mix(Ui.mix(0xff1c1c1c, 0xff242424, hoverT), 0xff2a2a2a, selectedT));
            float lx = cx + 9;
            if (agent != null) app.icons.provider(agent.provider(), agent.model(), lx, cy - 6.5f, 13, 255);
            else app.icons.draw("ui/bot", lx, cy - 6.5f, 13, Ui.TEXT_3);
            gpu.textMid(name, lx + 19, cy, 11, Ui.TEXT, GpuContext.MEDIUM);
            String shown = gpu.ellipsize(what, whatW, 11, GpuContext.REGULAR);
            gpu.textMid(shown, lx + 19 + nameW + 7, cy, 11, Ui.TEXT_3, GpuContext.REGULAR);
            ui.tooltip(cid, name + ", " + status + (doing == null || doing.isBlank() ? "" : "\t" + cap(oneLine(doing), 90)));
            cx += cw + 6;
        }
    }

    /** The jobs the band showed last, so it can fade out with them after the last one ends. */
    private List<Execution.JobInfo> lastJobs = List.of();

    /**
     * One row per running job: what was asked and in which chat, who works on it (or who it waits for), how long it has
     * run, and Stop. Clicking a row opens its chat. {@code leaving}: the jobs have ended and the band is fading out.
     */
    private void drawJobs(float x, float y, float w, List<Execution.JobInfo> jobs, boolean leaving) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        long now = System.currentTimeMillis();
        int rows = Math.min(jobs.size(), JOBS_SHOWN);
        float left = x + 12, right = x + w - 12;
        for (int i = 0; i < rows; i++) {
            Execution.JobInfo job = jobs.get(i);
            float ry = y + PAD + i * JOB, cy = ry + JOB / 2;
            String rid = "live.job." + job.id();
            String key = app.chatKey(job.key());
            float stopX = right - 24;
            if (!leaving) ui.region(rid, left - 6, ry + 2, stopX - 4 - (left - 6), JOB - 4, Ui.CURSOR_HAND, () -> app.openChat(key));
            float hoverT = ui.ease("hover." + rid, !leaving && ui.hover(rid));
            if (hoverT > .01f) Render2D.fillRound(gpu, left - 6, ry + 2, stopX - 4 - (left - 6), JOB - 4, 6, Ui.alpha(ROW_HOVER, hoverT));

            // Elapsed time on the right, then Stop.
            long seconds = Math.max(0, (now - job.startedAt()) / 1000);
            if (!leaving) ui.wake(ui.time + (1000 - Math.floorMod(now - job.startedAt(), 1000L)) / 1000.0);
            String clock = clock(seconds);
            float clockW = gpu.textWidth(clock, 10.5f, GpuContext.MONO);
            gpu.textMid(clock, stopX - 10 - clockW, cy + .5f, 10.5f, Ui.TEXT_3, GpuContext.MONO);
            if (!leaving) {
                // A filled stop square, like the chat composer's.
                String sid = "live.job.stop." + job.id();
                ui.region(sid, stopX, cy - 12, 24, 24, Ui.CURSOR_HAND,
                        () -> { if (ui.shiftClick()) app.execution.stopJob(job.id()); else app.execution.interruptJob(job.id()); });
                float stopHover = ui.ease("hover." + sid, ui.hover(sid));
                Render2D.fillRound(gpu, stopX, cy - 12, 24, 24, 7, Ui.mix(0xff1e1e1e, 0xff2e2e2e, stopHover));
                Render2D.fillRound(gpu, stopX + 8, cy - 4, 8, 8, 2, Ui.mix(Ui.TEXT_3, Ui.TEXT, stopHover));
                ui.tooltip(sid, "Stop this job: the agents stop and keep their conversations — Shift-click to force stop");
            }

            // Who: the first working agent's icon and the names, or who it waits for.
            List<String> names = new ArrayList<>();
            for (String a : job.working()) names.add(nameOf(a));
            boolean waiting = names.isEmpty();
            if (waiting) for (String a : job.queued()) names.add(nameOf(a));
            String who = names.isEmpty() ? "Starting" : waiting ? "Waiting for " + String.join(", ", names) : String.join(", ", names);
            String firstId = !job.working().isEmpty() ? job.working().getFirst() : !job.queued().isEmpty() ? job.queued().getFirst() : null;
            float whoRight = stopX - 10 - clockW - 16;

            // What: the request's first line, then its chat.
            String title = job.title() == null || job.title().isBlank() ? "Request" : job.title();
            String chat = app.chat.title(key);
            float titleW = Math.min(gpu.textWidth(title, 11.5f, GpuContext.MEDIUM), Math.max(80, (whoRight - left) * .45f));
            String shownTitle = gpu.ellipsize(title, titleW, 11.5f, GpuContext.MEDIUM);
            gpu.textMid(shownTitle, left, cy, 11.5f, Ui.TEXT, GpuContext.MEDIUM);
            float cx = left + gpu.textWidth(shownTitle, 11.5f, GpuContext.MEDIUM) + 10;
            float chatW = Math.min(gpu.textWidth(chat, 11, GpuContext.REGULAR), 160);
            if (cx + chatW < whoRight - 60) {
                gpu.textMid(gpu.ellipsize(chat, chatW, 11, GpuContext.REGULAR), cx, cy, 11, Ui.TEXT_4, GpuContext.REGULAR);
                cx += chatW + 16;
            }
            float room = whoRight - cx - 19;
            if (room > 40) {
                Team.Agent first = firstId == null ? null : app.agent(firstId);
                float whoW = Math.min(gpu.textWidth(who, 11, GpuContext.REGULAR), room);
                float wx = whoRight - whoW - 19;
                if (first != null) app.icons.provider(first.provider(), first.model(), wx, cy - 6.5f, 13, waiting ? 150 : 255);
                gpu.textMid(gpu.ellipsize(who, whoW, 11, GpuContext.REGULAR), wx + 19, cy, 11, waiting ? Ui.TEXT_4 : Ui.TEXT_3, GpuContext.REGULAR);
            }
            if (!leaving) ui.tooltip(rid, title + "\t" + (waiting ? who : "Working: " + who) + "\nIn " + chat + ", running " + clock);
        }
        if (jobs.size() > JOBS_SHOWN) {
            float cy = y + PAD + rows * JOB + JOB / 2;
            int more = jobs.size() - JOBS_SHOWN;
            gpu.textMid(more + (more == 1 ? " more job" : " more jobs"), left, cy, 11, Ui.TEXT_3, GpuContext.REGULAR);
        }
    }

    private String nameOf(String agentId) {
        Team.Agent a = app.agent(agentId);
        return a == null ? agentId : a.name();
    }

    /** Opens an activity row's file (relative to the run folder, else the project) in the code view. */
    void openActivityPath(String path) {
        Path base = app.runDir != null ? app.runDir : app.projectPath();
        Path file = resolve(path, base);
        if (file != null && !Files.exists(file) && app.runDir != null) {
            Path alt = resolve(path, app.projectPath());
            if (alt != null && Files.exists(alt)) file = alt;
        }
        if (file == null) { app.overlays.toast("Not a file path: " + path, Overlays.WARN); return; }
        if (Files.isDirectory(file)) { app.overlays.toast(path + " is a folder", Overlays.INFO); return; }
        if (!Files.exists(file)) { app.overlays.toast(splitPath(path)[1] + " no longer exists", Overlays.WARN); return; }
        app.openFile(file, 0);
    }

    // ── Changes ───────────────────────────────────────────────────────────

    private Path changesFolder() { return app.runDir != null ? app.runDir : app.projectPath(); }

    /** Decides when to rescan: folder switches, new edits, run end, tab activation, and every 2 s while a run is busy. */
    private void pollChanges() {
        Ui ui = app.ui;
        boolean visible = tab == CHANGES;
        Path folder = changesFolder();
        if (!Objects.equals(folder, scanFolder)) {
            scanFolder = folder;
            snapshot = null;
            generation++;
            scanning = false;
            scrollers[CHANGES].reset();
            requestScan(0);
        }
        List<GpuWorkspace.Activity> activity = app.activity;
        if (!activity.isEmpty() && activity.getLast() != editsSeen) {
            boolean edited = false;
            for (int i = activity.size() - 1, n = 0; i >= 0 && n < 200; i--, n++) {
                GpuWorkspace.Activity a = activity.get(i);
                if (a == editsSeen) break;
                if ("edit".equals(a.kind()) || "command".equals(a.kind())) { edited = true; break; }
            }
            editsSeen = activity.getLast();
            if (edited) requestScan(.4);
        }
        if (wasBusy && !app.busy) requestScan(0);
        wasBusy = app.busy;
        double age = (System.nanoTime() - lastScanNanos) / 1e9;
        if (visible && !wasVisible && age > 1) requestScan(0);
        wasVisible = visible;
        if (visible && app.busy && !scanning) {
            if (age >= 2) requestScan(0); else ui.wake(ui.time + (2 - age));
        } else if (visible && !scanning && age > 20) {
            requestScan(0); // opportunistic while idle: only when a frame is drawn anyway, never on a timer
        }
        if (scanQueued && !scanning && ui.time >= scanDueAt) startScan();
        else if (scanQueued && !scanning) ui.wake(scanDueAt);
    }

    /** A file changed outside the editor and the agents (a save from the phone): rescan the changes shortly. */
    void rescanSoon() {
        if (app.ui != null) requestScan(.2);
    }

    private void requestScan(double delay) {
        double due = app.ui.time + delay;
        scanDueAt = scanQueued ? Math.min(scanDueAt, due) : due;
        scanQueued = true;
        app.ui.wake(scanDueAt);
    }

    private void startScan() {
        scanQueued = false;
        scanning = true;
        int gen = ++generation;
        Path folder = scanFolder;
        Thread.ofVirtual().name("pointbridge-changes").start(() -> {
            GitChanges.Snapshot result = GitChanges.scan(folder);
            app.post(() -> {
                if (gen != generation) return;
                scanning = false;
                lastScanNanos = System.nanoTime();
                snapshot = result;
            });
        });
    }

    private void drawChanges(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        GitChanges.Snapshot snap = snapshot;
        float cy = y + INFO / 2;
        boolean isolated = app.runIsolated && app.runDir != null;
        String place = isolated ? "Worktree" : app.runDir != null && !app.runDir.equals(app.projectPath()) ? "Run folder" : "Project folder";
        app.icons.draw("ui/" + (isolated ? "git-branch" : "folder-git-2"), x + 15, cy - 6.5f, 13, Ui.TEXT_3);
        String branch = snap != null && snap.branch() != null ? snap.branch() : null;

        // Summary on the right: "7 files   +120   −14".
        float right = x + w - 14;
        if (snap != null && snap.ready() && !snap.changes().isEmpty()) {
            String dels = "−" + snap.dels(), adds = "+" + snap.adds();
            String files = snap.changes().size() + (snap.truncated() ? "+" : "") + (snap.changes().size() == 1 ? " file" : " files");
            float dw = gpu.textWidth(dels, 11, GpuContext.MONO), aw = gpu.textWidth(adds, 11, GpuContext.MONO);
            gpu.textMid(dels, right - dw, cy + .5f, 11, snap.dels() > 0 ? Ui.RED : Ui.TEXT_4, GpuContext.MONO);
            gpu.textMid(adds, right - dw - 10 - aw, cy + .5f, 11, snap.adds() > 0 ? Ui.GREEN : Ui.TEXT_4, GpuContext.MONO);
            float lw = gpu.textWidth(files, 11.5f, GpuContext.REGULAR);
            gpu.textMid(files, right - dw - 10 - aw - 14 - lw, cy, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
            right -= dw + aw + lw + 40;
        } else if (scanning && snap == null) {
            right -= 10;
        }
        float lx = x + 36;
        float placeW = gpu.textWidth(place, 11.5f, GpuContext.MEDIUM);
        gpu.textMid(place, lx, cy, 11.5f, Ui.TEXT_2, GpuContext.MEDIUM);
        if (branch != null && lx + placeW + 20 < right) seg(branch, lx + placeW + 10, cy + .5f, 11, Ui.TEXT_3, GpuContext.MONO, right);
        String where = snap != null && snap.root() != null ? snap.root().toString() : String.valueOf(scanFolder);
        ui.region("live.where", x + 10, y + 3, Math.max(10, Math.min(right, lx + placeW + 10 + (branch == null ? 0 : gpu.textWidth(branch, 11, GpuContext.MONO))) - x - 10), INFO - 6, Ui.CURSOR_ARROW, null);
        ui.tooltip("live.where", where);
        ui.hairline(x + 12, y + INFO, x + w - 12, Ui.HAIRLINE);

        float listY = y + INFO + 1, listH = h - INFO - 1;
        if (snap == null) {
            empty(x, listY, w, listH, "Looking for changes…");
            return;
        }
        if (!snap.ready()) {
            empty(x, listY, w, listH, snap.message());
            return;
        }
        List<GitChanges.Change> changes = snap.changes();
        if (changes.isEmpty()) {
            empty(x, listY, w, listH, isolated ? "No changes in the worktree yet — files the agents edit will show up here."
                    : "No uncommitted changes — files the agents edit will show up here.");
            return;
        }

        Scroller s = scrollers[CHANGES];
        s.update(ui, changes, changes.size() * ROW + PAD * 2 + (snap.truncated() ? ROW : 0), listH);
        Columns cols = columns(snap);
        float delsRight = x + w - 14, addsRight = delsRight - cols.dels - 8;
        float pathRight = addsRight - cols.adds - 14;

        gpu.clip(x, listY, w, listH);
        int first = Math.max(0, (int) Math.floor((s.scroll - PAD) / ROW));
        int last = Math.min(changes.size() - 1, (int) Math.ceil((s.scroll + listH - PAD) / ROW));
        for (int i = first; i <= last; i++) {
            GitChanges.Change c = changes.get(i);
            float ry = listY + PAD + i * ROW - s.scroll, rcy = ry + ROW / 2;
            String id = "live.chg." + i;
            boolean deleted = c.kind() == GitChanges.Kind.DELETED;
            float top = Math.max(ry, listY), bottom = Math.min(ry + ROW, listY + listH);
            if (bottom > top) ui.region(id, x + 6, top, w - 12, bottom - top, Ui.CURSOR_HAND, () -> openChange(snap, c));
            boolean hovered = ui.hover(id);
            if (hovered) Render2D.fillRound(gpu, x + 6, ry + 1, w - 12, ROW - 2, 6, ROW_HOVER);

            int colour = switch (c.kind()) {
                case MODIFIED -> Ui.AMBER;
                case ADDED, UNTRACKED -> Ui.GREEN;
                case DELETED, CONFLICT -> Ui.RED;
                case RENAMED, COPIED -> Ui.BLUE;
            };
            float bx = x + 15;
            String badge = c.badge();
            gpu.textMid(badge, bx + (16 - gpu.textWidth(badge, 10, GpuContext.SEMIBOLD)) / 2, rcy, 10, colour, GpuContext.SEMIBOLD);

            float px = x + 42;
            float end = pathSeg(c.path(), px, rcy, pathRight, hovered);
            if (deleted) {
                String name = splitPath(c.path())[1];
                float cw = gpu.textWidth("M", 11, GpuContext.MONO);
                float nameStart = Math.max(px, end - name.length() * cw);
                gpu.fill(nameStart, rcy - .25f, end, rcy + .75f, Ui.alpha(Ui.TEXT_2, .7f));
            }
            if (c.from() != null && end + 60 < pathRight) {
                float ax = end + 8;
                ax = seg("←", ax, rcy, 11, Ui.TEXT_4, GpuContext.REGULAR, pathRight) + 5;
                monoSeg(c.from(), ax, rcy, 10.5f, Ui.TEXT_4, pathRight);
            }

            if (c.binary()) {
                float bw = gpu.textWidth("binary", 10.5f, GpuContext.REGULAR);
                gpu.textMid("binary", delsRight - bw, rcy, 10.5f, Ui.TEXT_4, GpuContext.REGULAR);
            } else if (c.adds() > 0 || c.dels() > 0) {
                String adds = "+" + c.adds(), dels = "−" + Math.max(0, c.dels());
                float dw = gpu.textWidth(dels, 10.5f, GpuContext.MONO), aw = gpu.textWidth(adds, 10.5f, GpuContext.MONO);
                gpu.textMid(dels, delsRight - dw, rcy + .5f, 10.5f, c.dels() > 0 ? Ui.RED : Ui.TEXT_4, GpuContext.MONO);
                gpu.textMid(adds, addsRight - aw, rcy + .5f, 10.5f, c.adds() > 0 ? Ui.GREEN : Ui.TEXT_4, GpuContext.MONO);
            }

            if (hovered) {
                String meta = c.describe();
                String counts = c.binary() ? "binary file" : c.adds() > 0 || c.dels() > 0 ? "+" + c.adds() + " −" + Math.max(0, c.dels()) + " lines" : null;
                String hint = deleted ? null : "Click to open in the editor";
                ui.tooltip(id, () -> paintCard(null, c.path(), counts == null ? meta : meta + ", " + counts, null, GpuContext.MONO, hint));
            }
        }
        if (snap.truncated()) {
            float ry = listY + PAD + changes.size() * ROW - s.scroll;
            gpu.textMid("Showing the first " + changes.size() + " files", x + 42, ry + ROW / 2, 11, Ui.TEXT_4, GpuContext.REGULAR);
        }
        gpu.unclip();
    }

    private record Columns(GitChanges.Snapshot of, float adds, float dels) {}
    private Columns columns;

    /** Count column widths, computed once per snapshot so numbers stay aligned while scrolling. */
    private Columns columns(GitChanges.Snapshot snap) {
        if (columns != null && columns.of() == snap) return columns;
        GpuContext gpu = app.gpu;
        float adds = gpu.textWidth("+0", 10.5f, GpuContext.MONO), dels = gpu.textWidth("−0", 10.5f, GpuContext.MONO);
        for (var c : snap.changes()) {
            if (c.adds() < 0) continue;
            adds = Math.max(adds, gpu.textWidth("+" + c.adds(), 10.5f, GpuContext.MONO));
            dels = Math.max(dels, gpu.textWidth("−" + Math.max(0, c.dels()), 10.5f, GpuContext.MONO));
        }
        columns = new Columns(snap, adds, dels);
        return columns;
    }

    private void openChange(GitChanges.Snapshot snap, GitChanges.Change c) {
        if (c.kind() == GitChanges.Kind.DELETED) {
            app.overlays.toast(splitPath(c.path())[1] + " was deleted", Overlays.INFO);
            return;
        }
        Path root = snap.root() != null ? snap.root() : snap.folder();
        Path file = resolve(c.path(), root);
        if (file == null || !Files.isRegularFile(file)) {
            app.overlays.toast(c.path() + " isn't a file that can be opened", Overlays.WARN);
            return;
        }
        app.openFile(file, 0);
    }

    // ── Output ────────────────────────────────────────────────────────────

    private void drawOutput(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        List<GpuWorkspace.LogLine> log = app.log;
        if (log.isEmpty()) {
            empty(x, y, w, h, "Raw CLI output will appear here while agents run.");
            return;
        }
        Scroller s = scrollers[OUTPUT];
        s.update(ui, log, log.size() * LINE + PAD * 2, h);
        float textX = x + 38, right = x + w - 14;
        float cw = gpu.textWidth("M", 11, GpuContext.MONO);
        gpu.clip(x, y, w, h);
        int first = Math.max(0, (int) Math.floor((s.scroll - PAD) / LINE));
        int last = Math.min(log.size() - 1, (int) Math.ceil((s.scroll + h - PAD) / LINE));
        for (int i = first; i <= last; i++) {
            GpuWorkspace.LogLine line = log.get(i);
            float ly = y + PAD + i * LINE - s.scroll, cy = ly + LINE / 2;
            boolean runStart = i == 0 || !Objects.equals(log.get(i - 1).agentId(), line.agentId());
            String text = clean(line.text());
            float appear = Ui.easeOut(ui.progress(line.born(), .22));
            gpu.pushOpacity(appear);

            Team.Agent agent = app.agent(line.agentId());
            float gx = x + 14;
            if (runStart) {
                if (agent != null) app.icons.provider(agent.provider(), agent.model(), gx, cy - 6, 12, 230);
                else if (line.agentId() != null) app.icons.draw("ui/bot", gx, cy - 6, 12, Ui.TEXT_3);
            }

            if (text.startsWith("── ")) {
                String inner = text.substring(3).replaceAll("\\s*─+\\s*$", "");
                int dot = inner.lastIndexOf(" · ");
                String name = dot < 0 ? inner : inner.substring(0, dot), provider = dot < 0 ? "" : inner.substring(dot + 3);
                float nx = seg(name, textX, cy, 11.5f, Ui.TEXT, GpuContext.MEDIUM, right);
                if (!provider.isEmpty()) seg(Icons.providerLabel(provider), nx + 8, cy, 11, Ui.TEXT_3, GpuContext.REGULAR, right);
            } else if (!text.isBlank()) {
                String id = "live.out." + i;
                boolean cut = text.length() * cw > right - textX;
                float top = Math.max(ly, y), bottom = Math.min(ly + LINE, y + h);
                if (bottom > top) ui.region(id, x + 6, top, w - 12, bottom - top, Ui.CURSOR_ARROW, null);
                boolean hovered = ui.hover(id);
                if (hovered) Render2D.fillRound(gpu, x + 6, ly, w - 12, LINE, 5, 0x08ffffff);
                int colour = hovered ? Ui.TEXT : looksLikeError(text) ? Ui.mix(Ui.RED, Ui.TEXT_2, .35f) : Ui.TEXT_2;
                monoSeg(text, textX, cy, 11, colour, right);
                if (hovered && cut) {
                    String name = agent == null ? String.valueOf(line.agentId()) : agent.name();
                    String full = cap(text, 2000);
                    String meta = "Output line " + (i + 1);
                    ui.tooltip(id, () -> paintCard(agent, name, meta, full, GpuContext.MONO, null));
                }
            }
            gpu.popOpacity();
        }
        gpu.unclip();
        jumpPill(s, log, x, y, w, h, "New output");
    }

    private static boolean looksLikeError(String text) {
        String t = text.stripLeading();
        return t.startsWith("error") || t.startsWith("Error") || t.startsWith("ERROR") || t.startsWith("fatal:") || t.startsWith("FAIL") || t.startsWith("Exception");
    }

    // ── Shared pieces ─────────────────────────────────────────────────────

    private void empty(float x, float y, float w, float h, String text) {
        GpuContext gpu = app.gpu;
        float cy = y + Math.max(20, h / 2);
        String shown = gpu.ellipsize(text, w - 48, 12, GpuContext.REGULAR);
        float tw = gpu.textWidth(shown, 12, GpuContext.REGULAR);
        gpu.textMid(shown, x + (w - tw) / 2, cy, 12, Ui.TEXT_3, GpuContext.REGULAR);
    }

    private void jumpPill(Scroller s, List<?> rows, float x, float y, float w, float h, String label) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float t = ui.ease("live.jump.t" + tab, s.hasNew(rows));
        if (t < .01f) return;
        float pw = gpu.textWidth(label, 11, GpuContext.MEDIUM) + 24, ph = 24;
        float px = x + (w - pw) / 2, py = y + h - ph - 8 + (1 - Ui.easeOut(t)) * 10;
        gpu.pushOpacity(t);
        String id = "live.jump";
        if (t > .5f) ui.region(id, px, py, pw, ph, Ui.CURSOR_HAND, s::jump);
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        ui.shadow(px, py, pw, ph, 6, 10, .3f);
        Render2D.fillRound(gpu, px, py, pw, ph, 6, Ui.mix(0xff2e2e2e, 0xff383838, hoverT));
        gpu.textMid(label, px + 12, py + ph / 2, 11, Ui.TEXT, GpuContext.MEDIUM);
        gpu.popOpacity();
    }

    /** Floating hover card with an agent/title line, a meta line and a wrapped body. Runs after all panels. */
    private void paintCard(Team.Agent agent, String title, String meta, String body, int bodyFace, String hint) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float a = ui.tooltipAlpha();
        if (a <= 0) return;
        float pad = 11, maxW = Math.min(540, ui.w - 24);
        int titleFace = agent == null && bodyFace == GpuContext.MONO && body == null ? GpuContext.MONO : GpuContext.MEDIUM;
        float titleSize = titleFace == GpuContext.MONO ? 11.5f : 12;
        String t = title == null ? "" : title;
        float logo = agent != null ? 19 : 0;
        List<String> lines = body == null || body.isBlank() ? List.of() : gpu.wrap(body, maxW - pad * 2, bodyFace == GpuContext.MONO ? 11 : 12, bodyFace);
        if (lines.size() > 14) {
            lines = new ArrayList<>(lines.subList(0, 14));
            lines.set(13, lines.get(13) + " …");
        }
        float bodySize = bodyFace == GpuContext.MONO ? 11 : 12, lineH = bodyFace == GpuContext.MONO ? 16 : 17;
        float width = logo + gpu.textWidth(t, titleSize, titleFace);
        if (meta != null) width = Math.max(width, gpu.textWidth(meta, 11, GpuContext.REGULAR));
        for (String l : lines) width = Math.max(width, gpu.textWidth(l, bodySize, bodyFace));
        if (hint != null) width = Math.max(width, gpu.textWidth(hint, 11, GpuContext.REGULAR));
        width = Ui.clamp(width + pad * 2, 160, maxW);
        float height = pad + 16 + (meta != null ? 16 : 0) + (lines.isEmpty() ? 0 : 8 + lines.size() * lineH) + (hint != null ? 22 : 0) + pad - 2;
        float cx = Ui.clamp(ui.mx + 10, 8, ui.w - width - 8), cy = ui.my - height - 14;
        if (cy < 8) cy = Math.min(ui.my + 20, ui.h - height - 8);
        gpu.pushOpacity(a);
        gpu.pushTransform();
        gpu.translate(0, (1 - a) * 4);
        ui.shadow(cx, cy, width, height, 8, 14, .35f);
        Render2D.fillRound(gpu, cx, cy, width, height, 8, CARD);
        float ty = cy + pad;
        if (agent != null) app.icons.provider(agent.provider(), agent.model(), cx + pad, ty + 1, 14, 255);
        gpu.textMid(gpu.ellipsize(t, width - pad * 2 - logo, titleSize, titleFace), cx + pad + logo, ty + 8, titleSize, Ui.TEXT, titleFace);
        ty += 16;
        if (meta != null) {
            gpu.textMid(gpu.ellipsize(meta, width - pad * 2, 11, GpuContext.REGULAR), cx + pad, ty + 8, 11, Ui.TEXT_3, GpuContext.REGULAR);
            ty += 16;
        }
        if (!lines.isEmpty()) {
            ty += 8;
            for (String l : lines) {
                gpu.textMid(gpu.ellipsize(l, width - pad * 2, bodySize, bodyFace), cx + pad, ty + lineH / 2, bodySize, Ui.TEXT_2, bodyFace);
                ty += lineH;
            }
        }
        if (hint != null) {
            ui.hairline(cx + pad, ty + 6, cx + width - pad, 0xff2a2a2a);
            gpu.textMid(hint, cx + pad, ty + 15, 10.5f, Ui.TEXT_3, GpuContext.REGULAR);
        }
        gpu.popTransform();
        gpu.popOpacity();
    }

    private String time(long epochMillis) {
        long minute = Math.floorDiv(epochMillis, 60_000);
        String cached = clockCache.get(minute);
        if (cached != null) return cached;
        if (clockCache.size() > 512) clockCache.clear();
        LocalTime t = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalTime();
        String text = String.format("%02d:%02d", t.getHour(), t.getMinute());
        clockCache.put(minute, text);
        return text;
    }

    private static String timeSeconds(long epochMillis) {
        LocalTime t = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalTime();
        return String.format("%02d:%02d:%02d", t.getHour(), t.getMinute(), t.getSecond());
    }

    private static String cap(String text, int max) {
        if (text == null) return null;
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String oneLine(String text) {
        if (text == null) return "";
        if (text.indexOf('\n') < 0 && text.indexOf('\r') < 0 && text.indexOf('\t') < 0) return text.strip();
        return text.replaceAll("\\s*[\\r\\n]+\\s*", "  ").replace('\t', ' ').strip();
    }

    private static String clean(String text) {
        if (text == null) return "";
        if (text.indexOf('') >= 0) text = ANSI.matcher(text).replaceAll("");
        if (text.indexOf('\t') >= 0) text = text.replace("\t", "    ");
        if (text.length() > 4000) text = text.substring(0, 4000);
        return text;
    }

    /**
     * Smooth scrolling. A tailing scroller follows new rows until the user scrolls up, remembers the
     * newest row at that moment (for the "new" pill) and keeps the reader's place when old rows are
     * trimmed from the front. A plain scroller (Changes) starts at the top and only clamps.
     */
    private static final class Scroller {
        final float step;
        final boolean tailing;
        float scroll, target, max;
        boolean follow;
        Object leftAt, first, last;
        int size;

        Scroller(float step, boolean tailing) {
            this.step = step;
            this.tailing = tailing;
            follow = tailing;
        }

        void wheel(double dy) {
            target -= (float) dy * step * 3;
            if (dy > 0) follow = false;
        }

        void update(Ui ui, List<?> rows, float content, float view) {
            max = Math.max(0, content - view);
            if (tailing) {
                Object head = rows.isEmpty() ? null : rows.getFirst(), tail = rows.isEmpty() ? null : rows.getLast();
                if (first != null && head != first) {
                    // The head changed: rows were trimmed from the front (keep the reader's place) or the list was replaced (start over).
                    int lastAt = -1;
                    for (int k = rows.size() - 1; k >= Math.max(0, rows.size() - 2000); k--) if (rows.get(k) == last) { lastAt = k; break; }
                    if (lastAt < 0) {
                        reset();
                    } else if (!follow) {
                        int removed = size + (rows.size() - 1 - lastAt) - rows.size();
                        target -= removed * step;
                        scroll -= removed * step;
                    }
                }
                first = head;
                last = tail;
                size = rows.size();
                if (target >= max - 2) follow = true;
                if (follow) { target = max; leftAt = null; }
                else if (leftAt == null) leftAt = tail;
            }
            target = Ui.clamp(target, 0, max);
            scroll = Math.max(0, scroll);
            float k = ui.instant ? 1 : 1 - (float) Math.exp(-16 * ui.dt);
            scroll += (target - scroll) * k;
            if (Math.abs(target - scroll) > .01f) ui.animating = true; else scroll = target;
        }

        boolean hasNew(List<?> rows) { return tailing && !follow && leftAt != null && !rows.isEmpty() && rows.getLast() != leftAt; }

        void jump() { follow = true; }

        void reset() {
            scroll = target = 0;
            follow = tailing;
            leftAt = first = last = null;
            size = 0;
        }
    }
}
