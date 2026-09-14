import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs one build at a time for a project: its configurations ({@link Builds#detect} plus custom commands), the JDK
 * Gradle gets as JAVA_HOME, live output, the problems parsed when it ends and the result. Everything outside the
 * reader threads happens on the host's UI thread; readers hand lines over through {@link Host#post}.
 */
final class BuildRunner {
    interface Host {
        /** Runs a task on the UI thread (safe from any thread). */
        void post(Runnable task);

        /** A build ended (UI thread). */
        void finished(Result result, Run run);
    }

    record Line(long seq, String text, boolean err) {}

    /** A build in progress: {@code why} is "user", "phone" or "after-run". */
    record Run(Builds.Config config, Path folder, long startedAt, Builds.JdkChoice jdk, String why) {}

    record Result(String config, String name, boolean ok, int exit, long startedAt, long endedAt, int problems, boolean stopped, Path folder) {
        long seconds() { return Math.max(0, Math.round((endedAt - startedAt) / 1000.0)); }
    }

    static final int MAX_LINES = 20_000, LINE_CHARS = 4000;

    private final Host host;
    private Path project;
    /** Where per-project settings files go ({@link Builds#settingsFile}); null keeps nothing (smoke render, demos). */
    private final Path stateDir;
    private Path settingsFile;
    private Builds.Detection detection;
    private long detectionStamp;
    private Builds.Settings settings;
    private List<Builds.Jdk> jdks;
    private long jdksAt, refreshedAt, jdkChoiceAt;
    private Builds.JdkChoice jdkChoice;
    /** Replaces detection (the smoke render and the remote demo, which have no real build). */
    private List<Builds.Config> fixed;

    private Run running;
    private Result last;
    private Process process;
    private volatile boolean stopping;
    private final ArrayList<Line> lines = new ArrayList<>();
    private List<Builds.Problem> problems = List.of();
    private long nextSeq;
    private long finishedCount;
    private final ConcurrentLinkedQueue<Line> incoming = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean drainPosted = new AtomicBoolean();
    private int generation;

    BuildRunner(Path project, Path stateDir, Host host) {
        this.stateDir = stateDir;
        this.host = host;
        load(project);
    }

    private void load(Path path) {
        project = path.toAbsolutePath().normalize();
        settingsFile = stateDir == null ? null : Builds.settingsFile(stateDir, project);
        settings = Builds.readSettings(settingsFile);
        redetect();
    }

    // ── Configurations ────────────────────────────────────────────────────

    Path project() { return project; }

    /**
     * Follows the open project: its configurations are detected and its settings loaded. Cheap when nothing changed, so the
     * workspace calls it every loop; project switching can call it directly too. A build already running keeps running.
     */
    void projectChanged(Path path) {
        if (path == null || path.toAbsolutePath().normalize().equals(project)) return;
        load(path);
    }

    /** Uses {@code configs} instead of detecting (demos). */
    void useFixed(List<Builds.Config> configs) {
        fixed = List.copyOf(configs);
        redetect();
    }

    /** Detects again when a build script, the wrapper or a run configuration changed. Cheap: a few file stats. */
    void refresh() {
        if (fixed != null || detection == null) return;
        long now = System.nanoTime();
        if (now - refreshedAt < 1_000_000_000L) return; // panels call this every frame; files are checked once a second
        refreshedAt = now;
        if (Builds.stamp(detection.watched()) != detectionStamp) redetect();
    }

    private void redetect() {
        jdkChoice = null;
        if (fixed != null) {
            detection = new Builds.Detection("gradle", "9.0.0", true, fixed, List.of());
        } else {
            detection = Builds.detect(project);
            detectionStamp = Builds.stamp(detection.watched());
        }
    }

    Builds.Detection detection() { return detection; }

    /** Detected configurations, then the user's shortcuts (resolved like typed commands, see {@link Builds#resolve}). */
    List<Builds.Config> configs() {
        List<Builds.Config> all = new ArrayList<>(detection.configs());
        for (Builds.Config c : settings.custom()) {
            Builds.Resolved r;
            try {
                r = resolve(c.command());
            } catch (IllegalArgumentException e) {
                r = new Builds.Resolved(c.command(), "shell", List.of(c.command()));
            }
            all.add(Builds.config(c.id(), c.name(), r, "custom"));
        }
        return all;
    }

    /** What a typed command runs in this project (throws IllegalArgumentException with the reason when it can't run). */
    Builds.Resolved resolve(String input) {
        return Builds.resolve(input, "gradle".equals(detection.tool()), detection.wrapper());
    }

    /** The launcher typed Gradle tasks get in this project ("./gradlew", "gradle"), or null outside a Gradle project. */
    String gradlePrefix() {
        return "gradle".equals(detection.tool()) ? (detection.wrapper() ? "./gradlew" : "gradle") : null;
    }

    Builds.Config config(String id) {
        if (id == null) return null;
        for (Builds.Config c : configs()) if (c.id().equals(id)) return c;
        return null;
    }

    /** The configuration Run uses: the last one chosen, else the first. */
    Builds.Config selected() {
        Builds.Config chosen = config(settings.selected());
        if (chosen != null) return chosen;
        List<Builds.Config> all = configs();
        return all.isEmpty() ? null : all.getFirst();
    }

    void select(String id) {
        if (config(id) == null) return;
        settings = new Builds.Settings(id, settings.afterRun(), settings.custom(), settings.recent());
        save();
    }

    /** The configuration built after each team run, or null (off). */
    Builds.Config afterRun() { return config(settings.afterRun()); }

    void setAfterRun(String id) {
        settings = new Builds.Settings(settings.selected(), id == null || config(id) == null ? null : id, settings.custom(), settings.recent());
        save();
    }

    /**
     * Saves a shortcut for this project and chooses it for Run. The command is stored resolved ({@code clean build} in a
     * Gradle project as {@code ./gradlew clean build}). Throws IllegalArgumentException for a blank or taken name or a
     * command that can't run.
     */
    Builds.Config addCustom(String name, String command) {
        String title = name == null ? "" : name.strip();
        if (title.isEmpty()) throw new IllegalArgumentException("Give the shortcut a name.");
        if (title.length() > 80) throw new IllegalArgumentException("Shortcut names are at most 80 characters.");
        if (configs().stream().anyMatch(c -> c.name().equalsIgnoreCase(title))) throw new IllegalArgumentException("There's already a build called “" + title + "”.");
        Builds.Resolved r = resolve(command);
        Set<String> taken = new HashSet<>();
        configs().forEach(c -> taken.add(c.id()));
        String base = "custom-" + Builds.slug(title), id = base;
        for (int n = 2; taken.contains(id); n++) id = base + "-" + n;
        Builds.Config c = Builds.config(id, title, r, "custom");
        List<Builds.Config> custom = new ArrayList<>(settings.custom());
        custom.add(c);
        settings = new Builds.Settings(id, settings.afterRun(), custom, settings.recent());
        save();
        return c;
    }

    /** Removes a saved shortcut; false when {@code id} isn't one (detected configurations can't be removed). */
    boolean removeCustom(String id) {
        List<Builds.Config> custom = new ArrayList<>(settings.custom());
        if (id == null || !custom.removeIf(c -> c.id().equals(id))) return false;
        settings = new Builds.Settings(id.equals(settings.selected()) ? null : settings.selected(), id.equals(settings.afterRun()) ? null : settings.afterRun(), custom, settings.recent());
        save();
        return true;
    }

    /** One-off commands run lately, newest first. */
    List<String> recent() { return settings.recent(); }

    /** Runs a one-off command in the project (or {@code folder}) like a custom configuration and remembers it. Null when it started, else why not. */
    String runCommand(String command, Path folder, String why) {
        Builds.Resolved r;
        try {
            r = resolve(command);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String text = r.command();
        String refused = start(Builds.config("once", text, r, "once"), folder, why);
        if (refused != null) return refused;
        List<String> recent = new ArrayList<>(settings.recent());
        recent.remove(text);
        recent.addFirst(text);
        while (recent.size() > Builds.MAX_RECENT) recent.removeLast();
        settings = new Builds.Settings(settings.selected(), settings.afterRun(), settings.custom(), recent);
        save();
        return null;
    }

    private void save() {
        if (settingsFile == null) return;
        try {
            Files.createDirectories(settingsFile.getParent());
            Files.writeString(settingsFile, Builds.settingsJson(settings));
        } catch (IOException e) {
            System.err.println("Pointbridge: could not save build settings: " + e.getMessage());
        }
    }

    /** The JDK a build of this project runs with, worked out at most every 2 s (installed JDKs at most every 30 s). */
    Builds.JdkChoice jdk() {
        long now = System.nanoTime();
        if (jdkChoice != null && now - jdkChoiceAt < 2_000_000_000L) return jdkChoice;
        jdkChoiceAt = now;
        jdkChoice = chooseJdk(now);
        return jdkChoice;
    }

    private Builds.JdkChoice chooseJdk(long now) {
        if (jdks == null || now - jdksAt > 30_000_000_000L) {
            jdks = Builds.installedJdks(System.getenv());
            jdksAt = now;
        }
        if (fixed != null) return new Builds.JdkChoice(jdks.isEmpty() ? null : jdks.getFirst(), "the demo", null);
        return Builds.chooseJdk(project, detection.tool(), detection.gradleVersion(), jdks, System.getenv(), Builds.gradleUserHome(System.getenv()));
    }

    // ── Running ───────────────────────────────────────────────────────────

    boolean busy() { return running != null; }

    Run running() { return running; }

    Result last() { return last; }

    /** The current or latest build's output, oldest first (UI thread). */
    List<Line> lines() { return lines; }

    List<Builds.Problem> problems() { return problems; }

    /** How many builds have finished since launch; goes up once per build (for events). */
    long finishedCount() { return finishedCount; }

    /**
     * Starts {@code c} in {@code folder} (the project, or an isolated run's worktree). Returns null when it started, else
     * why it can't: another build is running or the folder is missing.
     */
    String start(Builds.Config c, Path folder, String why) {
        if (c == null) return "Choose a build configuration first.";
        if (running != null) return "“" + running.config().name() + "” is still building. Stop it first.";
        Path base = folder == null ? project : folder;
        Path dir = c.dir().isEmpty() ? base : base.resolve(c.dir()).normalize();
        if (!Files.isDirectory(dir)) return "The folder " + dir + " doesn't exist.";
        // Gradle and Maven builds get the chosen JDK, and so do custom and one-off commands in such a project ("./gradlew clean build").
        boolean jvm = "gradle".equals(c.kind()) || "maven".equals(c.kind()) || "gradle".equals(detection.tool()) || "maven".equals(detection.tool());
        jdkChoice = null; // a build always reads gradle.properties afresh
        Builds.JdkChoice jdk = jvm ? jdk() : new Builds.JdkChoice(null, "", null);
        List<String> argv = Builds.argv(c, dir, fixed != null || detection.wrapper());
        // One stream, so errors stay in order with the task lines around them (two readers would interleave them at random).
        ProcessBuilder pb = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        if (jdk.jdk() != null) {
            env.put("JAVA_HOME", jdk.jdk().home().toString());
            env.put("PATH", jdk.jdk().home().resolve("bin") + java.io.File.pathSeparator + env.getOrDefault("PATH", ""));
        }
        env.putIfAbsent("TERM", "dumb");
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            return "Couldn't start " + argv.getFirst() + ": " + e.getMessage();
        }
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
            // nothing to read from us anyway
        }
        int gen = ++generation;
        process = p;
        stopping = false;
        running = new Run(c, dir, System.currentTimeMillis(), jdk, why);
        lines.clear();
        incoming.clear();
        problems = List.of();
        add(new Line(-1, "$ " + (jdk.jdk() == null ? "" : "JAVA_HOME=" + jdk.jdk().home() + " ") + c.command(), false));
        List<String> texts = Collections.synchronizedList(new ArrayList<>());
        Thread out = reader(p.getInputStream(), texts, "pointbridge-build-out");
        Thread.ofVirtual().name("pointbridge-build-wait").start(() -> {
            int exit;
            try {
                exit = p.waitFor();
                out.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exit = -1;
            }
            List<String> snapshot;
            synchronized (texts) { snapshot = new ArrayList<>(texts); }
            List<Builds.Problem> found = resolveNames(Builds.problems(snapshot, dir), dir);
            int code = exit;
            host.post(() -> finish(gen, code, found));
        });
        return null;
    }

    private Thread reader(InputStream stream, List<String> texts, String name) {
        return Thread.ofVirtual().name(name).start(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String text;
                while ((text = r.readLine()) != null) {
                    text = clean(text);
                    if (texts.size() < 100_000) texts.add(text);
                    incoming.add(new Line(0, text, error(text)));
                    if (drainPosted.compareAndSet(false, true)) host.post(this::drain);
                }
            } catch (IOException ignored) {
                // the process went away
            }
        });
    }

    /** Moves lines the readers produced into the output (UI thread). */
    void drain() {
        drainPosted.set(false);
        Line l;
        while ((l = incoming.poll()) != null) add(l);
    }

    private void add(Line l) {
        lines.add(new Line(nextSeq++, l.text(), l.err()));
        if (lines.size() > MAX_LINES) lines.subList(0, lines.size() - MAX_LINES).clear();
    }

    private void finish(int gen, int exit, List<Builds.Problem> found) {
        if (gen != generation || running == null) return;
        drain();
        Run run = running;
        boolean stopped = stopping;
        problems = found;
        last = new Result(run.config().id(), run.config().name(), exit == 0 && !stopped, exit, run.startedAt(), System.currentTimeMillis(), found.size(), stopped, run.folder());
        add(new Line(-1, stopped ? "Stopped." : exit == 0 ? "Finished in " + LivePanel.clock(last.seconds()) + "." : "Failed with exit code " + exit + " after " + LivePanel.clock(last.seconds()) + ".", exit != 0 && !stopped));
        running = null;
        process = null;
        finishedCount++;
        host.finished(last, run);
    }

    /**
     * Stops the build and whatever it started, except a Gradle daemon: that is shared with other builds (and the IDE),
     * and cancels the build itself once its client goes away.
     */
    void stop() {
        Process p = process;
        if (p == null || stopping) return;
        stopping = true;
        ProcessHandle root = p.toHandle();
        List<ProcessHandle> tree = root.descendants().filter(h -> !gradleDaemon(h)).toList();
        root.destroy();
        tree.forEach(ProcessHandle::destroy);
        Thread.ofVirtual().name("pointbridge-build-stop").start(() -> {
            try {
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    root.destroyForcibly();
                    tree.forEach(ProcessHandle::destroyForcibly);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static boolean gradleDaemon(ProcessHandle h) {
        return h.info().commandLine().map(c -> c.contains("GradleDaemon")).orElse(false)
                || h.info().arguments().map(a -> Arrays.stream(a).anyMatch(s -> s.contains("GradleDaemon"))).orElse(false);
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /** Whether an output line reports a failure (the streams are merged, so this is judged from the text). */
    static boolean error(String text) {
        String t = text.stripLeading();
        return t.startsWith("FAILURE:") || t.startsWith("BUILD FAILED") || t.startsWith("* What went wrong:") || t.startsWith("e: ")
                || t.contains(": error:") || t.endsWith(" FAILED") || t.startsWith("ERROR") || t.startsWith("Exception in thread");
    }

    private static final java.util.regex.Pattern ANSI = java.util.regex.Pattern.compile("\\[[0-9;?]*[ -/]*[@-~]|[()][A-Z0-9]|[=>]");

    static String clean(String text) {
        if (text.indexOf('') >= 0) text = ANSI.matcher(text).replaceAll("");
        if (text.indexOf('\r') >= 0) text = text.substring(text.lastIndexOf('\r') + 1);
        if (text.indexOf('\t') >= 0) text = text.replace("\t", "    ");
        return text.length() > LINE_CHARS ? text.substring(0, LINE_CHARS) : text;
    }

    /** Problems that name only a file (a failed test's stack frame) get its project path when exactly one file has that name. */
    static List<Builds.Problem> resolveNames(List<Builds.Problem> found, Path root) {
        Set<String> names = new HashSet<>();
        for (Builds.Problem p : found) if (p.path() != null && !p.path().contains("/")) names.add(p.path());
        if (names.isEmpty()) return found;
        Map<String, List<String>> hits = new HashMap<>();
        try (var walk = Files.walk(root, 14)) {
            walk.limit(60_000).filter(f -> names.contains(f.getFileName().toString()) && !skipped(root.relativize(f)))
                    .forEach(f -> hits.computeIfAbsent(f.getFileName().toString(), k -> new ArrayList<>()).add(root.relativize(f).toString().replace('\\', '/')));
        } catch (IOException | java.io.UncheckedIOException ignored) {
            return found;
        }
        List<Builds.Problem> out = new ArrayList<>();
        for (Builds.Problem p : found) {
            List<String> at = p.path() == null ? null : hits.get(p.path());
            out.add(at != null && at.size() == 1 ? new Builds.Problem(p.severity(), at.getFirst(), p.line(), p.col(), p.message()) : p);
        }
        return out;
    }

    private static boolean skipped(Path relative) {
        for (Path part : relative) {
            String s = part.toString();
            if (s.equals("build") || s.equals("out") || s.equals("node_modules") || s.startsWith(".")) return true;
        }
        return false;
    }

    /** Build configurations for the smoke render and the remote demo: shell commands that print Gradle-like output. */
    static List<Builds.Config> demoConfigs() {
        String failing = String.join("; ",
                "echo '> Task :compileJava'",
                "sleep 0.6",
                "echo \"$PWD/src/main/java/net/nil/NilMod.java:42: error: cannot find symbol\" >&2",
                "echo '        registry.register(NilItems.PORTAL_GUN);' >&2",
                "echo '                                  ^' >&2",
                "echo '  symbol:   variable PORTAL_GUN' >&2",
                "echo \"$PWD/src/main/java/net/nil/client/HudRenderer.java:118: warning: [deprecation] drawTexture in DrawContext has been deprecated\" >&2",
                "echo '1 error' >&2",
                "echo '1 warning' >&2",
                "echo '> Task :compileJava FAILED'",
                "echo ''",
                "echo 'FAILURE: Build failed with an exception.' >&2",
                "echo '' >&2",
                "echo '* What went wrong:' >&2",
                "echo \"Execution failed for task ':compileJava'.\" >&2",
                "echo '> Compilation failed; see the compiler error output for details.' >&2",
                "echo '' >&2",
                "echo '* Try:' >&2",
                "echo '> Run with --stacktrace option to get the stack trace.' >&2",
                "echo ''",
                "echo 'BUILD FAILED in 4s'",
                "exit 1");
        String passing = String.join("; ",
                "echo '> Task :compileJava'", "sleep 0.5", "echo '> Task :processResources UP-TO-DATE'", "echo '> Task :classes'",
                "sleep 0.5", "echo '> Task :jar'", "echo '> Task :remapJar'", "sleep 0.5", "echo '> Task :deploy'",
                "echo '[nil] deployed nil-0.9.0.jar -> crona/mods'", "echo ''", "echo 'BUILD SUCCESSFUL in 3s'", "echo '5 actionable tasks: 4 executed, 1 up-to-date'");
        return List.of(
                new Builds.Config("build", "Build", "shell", List.of(failing), "./gradlew build", "detected", ""),
                new Builds.Config("runClient", "Run client", "shell", List.of("echo '> Task :runClient'; sleep 30"), "./gradlew runClient", "detected", ""),
                new Builds.Config("deploy", "Deploy", "shell", List.of(passing), "./gradlew deploy", "detected", ""));
    }
}
