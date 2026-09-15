import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Demo state for smoke renders of the Live panel: a throwaway git repository with an agent
 * worktree holding real changes, a busy run, agent activity and CLI output. Everything lives in
 * a temp folder that {@link #close} deletes; the user's project and .pointbridge are never touched.
 */
final class LiveDemo implements AutoCloseable {
    private final GpuWorkspace app;
    private final Path root;
    private final Execution execution;
    private final Path runDir;
    private final boolean runIsolated;
    private final String status;
    private final double runStarted;
    private final List<GpuWorkspace.Activity> activity;
    private final List<GpuWorkspace.LogLine> log;
    private final Map<String, String> statuses, doing;

    private LiveDemo(GpuWorkspace app, Path root) {
        this.app = app;
        this.root = root;
        execution = app.execution;
        runDir = app.runDir;
        runIsolated = app.runIsolated;
        status = app.status;
        runStarted = app.runStarted;
        activity = new ArrayList<>(app.activity);
        log = new ArrayList<>(app.log);
        statuses = new HashMap<>(app.statuses);
        doing = new HashMap<>(app.doing);
    }

    /** Installs the demo at UI time {@code now}; close it to restore the previous state. */
    static LiveDemo install(GpuWorkspace app, double now) throws Exception {
        Path root = Files.createTempDirectory("pointbridge-live-demo-");
        LiveDemo demo = new LiveDemo(app, root);
        Path worktree;
        try {
            worktree = demo.repository();
        } catch (Exception e) {
            demo.close(); // nothing changed yet; deletes the half-built temp repository
            throw e;
        }

        long started = System.currentTimeMillis();
        app.execution = new Execution() {
            @Override public boolean busy() { return true; }
            @Override public void sendToBubble(String bubbleId, String text) {}
            @Override public void sendToAgent(String agentId, String text) {}
            @Override public void stop() {}
            @Override public List<JobInfo> jobs() {
                return List.of(new JobInfo("j1", "bubble:b1", "Settings page with a provider picker", true, started - 154_000, List.of("ui", "ui-dev", "core-dev"), List.of()),
                        new JobInfo("j2", "agent:core", "Why does NativeTests fail on CI?", false, started - 38_000, List.of(), List.of("core")));
            }
            @Override public boolean agentBusy(String agentId) { return List.of("ui", "ui-dev", "core-dev", "core").contains(agentId); }
        };
        app.busy = true;
        app.runDir = worktree;
        app.runIsolated = true;
        app.status = "Running: Settings page";
        app.runStarted = now - 154;

        app.clearAgentStates();
        app.setAgentState("lead", "Delegated", "Waiting for UI team and Core team");
        app.setAgentState("planner", "Waiting", "Waiting for the UI team's proposal");
        app.setAgentState("ui", "Working", "Editing src/Overlays.java");
        app.setAgentState("ui-dev", "Working", "Running ./run.sh --gpu-smoke");
        app.setAgentState("core", "Done", "Finished: exposed provider list");
        app.setAgentState("core-dev", "Thinking", "Checking why NativeTests failed");

        long t = System.currentTimeMillis() - 150_000;
        String[][] rows = {
                {"lead", "task", "Assigned “settings page” to UI team and “provider list” to Core team", ""},
                {"ui", "think", "Settings needs three sections: providers, appearance and runs. Start from the agent editor dialog.", ""},
                {"ui", "read", "Read src/Overlays.java", "src/Overlays.java"},
                {"ui", "search", "Searched for “agentEditor” in src/", ""},
                {"ui", "edit", "Edited src/Overlays.java", "src/Overlays.java"},
                {"ui", "edit", "Created src/SettingsPage.java", "src/SettingsPage.java"},
                {"ui-dev", "read", "Read src/Ui.java", "src/Ui.java"},
                {"ui-dev", "edit", "Edited src/Ui.java", "src/Ui.java"},
                {"ui-dev", "command", "./run.sh --gpu-smoke", ""},
                {"ui-dev", "message", "Smoke render passes. The provider picker still needs the list from Core before it can show real options.", ""},
                {"core", "read", "Read src/Icons.java", "src/Icons.java"},
                {"core", "edit", "Edited src/Icons.java", "src/Icons.java"},
                {"core-dev", "command", "javac -Xlint:-options -cp 'lib/*' -d out src/*.java tests/*.java && java -cp 'out:lib/*' NativeTests", ""},
                {"core-dev", "error", "NativeTests failed: provider label for opencode was null", ""},
                {"core", "report", "Exposed the provider list through Icons.providerLabel", ""},
                {"lead", "handoff", "Handed the provider list to UI team", ""},
                {"ui", "edit", "Edited src/Overlays.java", "src/Overlays.java"},
        };
        app.activity.clear();
        for (int i = 0; i < rows.length; i++) {
            String[] r = rows[i];
            app.activity.add(new GpuWorkspace.Activity(r[0], r[1], r[2], r[3].isEmpty() ? null : r[3], t + i * 8_500L, -10));
        }

        String[][] lines = {
                {"ui", "── UI lead · claude ──"},
                {"ui", "I'll start by reading the agent editor in src/Overlays.java to reuse its field layout."},
                {"ui", "Read src/Overlays.java (445 lines)"},
                {"ui", "Edit src/Overlays.java: +48 −12 — settings sections, provider picker placeholder"},
                {"ui-dev", "── UI engineer · codex ──"},
                {"ui-dev", "exec: ./run.sh --gpu-smoke"},
                {"ui-dev", "GPU smoke PASS: Mesa Intel(R) Graphics (ARL) / 4.6 (Core Profile) Mesa 26.2.2 → out/gpu-smoke.png, out/gpu-smoke-menu.png, out/gpu-smoke-editor.png, out/gpu-smoke-code.png"},
                {"core-dev", "── Runner engineer · claude ──"},
                {"core-dev", "$ java -cp 'out:lib/*' NativeTests"},
                {"core-dev", "Exception in thread \"main\" java.lang.AssertionError: provider label for opencode was null"},
                {"core-dev", "\tat NativeTests.main(NativeTests.java:14)"},
                {"core-dev", "Fixed: Icons.providerLabel now covers opencode"},
                {"core-dev", "PASS: hierarchy validation, plan routing, team persistence"},
        };
        app.log.clear();
        for (String[] l : lines) app.log.add(new GpuWorkspace.LogLine(l[0], l[1], -10));
        return demo;
    }

    /** Switches the demo to a finished run, so "Apply to project" is enabled. */
    void finish() {
        app.execution = execution;
        app.busy = false;
        app.status = "Complete";
        for (String id : List.of("lead", "planner", "ui", "ui-dev", "core", "core-dev")) app.setAgentState(id, "Done", null);
    }

    /** A small project, a committed base and a worktree where "agents" modified, added, deleted and renamed files. */
    private Path repository() throws Exception {
        Path project = root.resolve("project"), worktree = root.resolve("worktree");
        Files.createDirectories(project.resolve("src"));
        Files.createDirectories(project.resolve("docs"));
        write(project.resolve("src/Overlays.java"), lines("overlay", 120));
        write(project.resolve("src/Ui.java"), lines("ui", 90));
        write(project.resolve("src/Icons.java"), lines("icons", 60));
        write(project.resolve("src/LegacyDialog.java"), lines("legacy", 34));
        write(project.resolve("docs/providers.md"), lines("doc", 12));
        write(project.resolve("README.md"), lines("readme", 10));
        git(project, "init", "-q", "-b", "main");
        git(project, "add", "-A");
        git(project, "commit", "-q", "-m", "Base");
        git(project, "worktree", "add", "-q", "-b", "pointbridge/run-7f3a", worktree.toString(), "HEAD");

        write(worktree.resolve("src/Overlays.java"), edit(lines("overlay", 120), 12, 48));
        write(worktree.resolve("src/Ui.java"), edit(lines("ui", 90), 3, 9));
        write(worktree.resolve("src/Icons.java"), lines("icons", 60) + lines("provider", 14));
        write(worktree.resolve("src/SettingsPage.java"), lines("settings", 126));
        Files.delete(worktree.resolve("src/LegacyDialog.java"));
        git(worktree, "mv", "docs/providers.md", "docs/settings.md");
        return worktree;
    }

    private static String lines(String word, int count) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < count; i++) b.append(word).append(' ').append(i).append('\n');
        return b.toString();
    }

    /** Replaces {@code removed} lines in the middle with {@code added} new ones. */
    private static String edit(String text, int removed, int added) {
        List<String> all = new ArrayList<>(List.of(text.split("\n")));
        int at = all.size() / 3;
        for (int i = 0; i < removed; i++) all.remove(at);
        for (int i = 0; i < added; i++) all.add(at + i, "changed " + i);
        return String.join("\n", all) + "\n";
    }

    private static void write(Path file, String text) throws IOException { Files.writeString(file, text); }

    private static void git(Path dir, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        ProcessBuilder b = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true);
        b.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        b.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        b.environment().put("GIT_AUTHOR_NAME", "Pointbridge Demo");
        b.environment().put("GIT_AUTHOR_EMAIL", "demo@pointbridge.invalid");
        b.environment().put("GIT_COMMITTER_NAME", "Pointbridge Demo");
        b.environment().put("GIT_COMMITTER_EMAIL", "demo@pointbridge.invalid");
        Process p = b.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IOException("git " + String.join(" ", args) + ": " + out);
    }

    @Override
    public void close() {
        app.execution = execution;
        app.busy = execution.busy();
        app.runDir = runDir;
        app.runIsolated = runIsolated;
        app.status = status;
        app.runStarted = runStarted;
        app.activity.clear();
        app.activity.addAll(activity);
        app.log.clear();
        app.log.addAll(log);
        app.statuses.clear();
        app.statuses.putAll(statuses);
        app.doing.clear();
        app.doing.putAll(doing);
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // temp folder; the OS cleans it eventually
        }
    }
}
