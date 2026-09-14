import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.Reader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Build configurations for the project's build tool (Gradle first, Maven and npm scripts as extras, custom commands for
 * anything else), the JDK Gradle has to run on, and the problems a build printed. Only reads files: {@link BuildRunner}
 * runs the builds.
 */
final class Builds {
    /**
     * One way to build. {@code kind} is gradle, maven, npm or shell; {@code args} are Gradle tasks and flags, Maven goals,
     * the npm script, or the shell command as one entry. {@code command} is what the user sees. {@code source} is
     * detected, intellij or custom. {@code dir} is the working folder relative to the project ("" for the project root).
     */
    record Config(String id, String name, String kind, List<String> args, String command, String source, String dir) {
        Config {
            args = List.copyOf(args);
            dir = dir == null ? "" : dir;
        }

        /** Copies files out of the project or publishes (deploy, publish, install, upload, release): agents must not run it. */
        boolean deployLike() {
            if (DEPLOY_LIKE.matcher(name).find()) return true;
            for (String a : args) if (DEPLOY_LIKE.matcher(a).find()) return true;
            return false;
        }
    }

    /** What the project builds with: {@code tool} is gradle, maven, npm or null; {@code watched} are the files whose changes mean detecting again. */
    record Detection(String tool, String gradleVersion, boolean wrapper, List<Config> configs, List<Path> watched) {}

    record Jdk(Path home, int feature, String version) {}

    /** The JDK a build runs with and why; {@code problem} is a warning to show (a missing or unsupported JDK), else null. */
    record JdkChoice(Jdk jdk, String reason, String problem) {}

    /** {@code severity} is error or warning; {@code path} is project-relative (or absolute outside it, a bare file name from a stack trace, or null). */
    record Problem(String severity, String path, int line, int col, String message) {}

    /** A project's build choices: the chosen configuration, the one built after team runs, custom commands and recent one-off commands (newest first). */
    record Settings(String selected, String afterRun, List<Config> custom, List<String> recent) {
        Settings {
            custom = List.copyOf(custom);
            recent = List.copyOf(recent);
        }

        static Settings empty() { return new Settings(null, null, List.of(), List.of()); }
    }

    static final int MAX_RECENT = 8, MAX_COMMAND = 2000;

    static final Pattern DEPLOY_LIKE = Pattern.compile("(?i)deploy|publish|install|upload|release");
    static final int MAX_PROBLEMS = 500;

    private Builds() {}

    // ── Detection ─────────────────────────────────────────────────────────

    static Detection detect(Path project) {
        List<Path> watched = new ArrayList<>();
        List<Config> configs = new ArrayList<>();
        String tool = null, version = null;
        boolean wrapper = Files.isRegularFile(project.resolve("gradlew"));
        List<Path> scripts = new ArrayList<>();
        for (String name : List.of("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts")) {
            Path file = project.resolve(name);
            watched.add(file);
            if (Files.isRegularFile(file)) scripts.add(file);
        }
        Path wrapperProperties = project.resolve("gradle/wrapper/gradle-wrapper.properties");
        watched.add(wrapperProperties);
        if (wrapper || !scripts.isEmpty()) {
            tool = "gradle";
            version = wrapperVersion(wrapperProperties);
            // Subprojects' scripts too, as settings includes them (one level of include lines is enough to find their tasks).
            String settings = read(project.resolve("settings.gradle")) + "\n" + read(project.resolve("settings.gradle.kts"));
            for (String sub : includedProjects(settings)) {
                for (String name : List.of("build.gradle", "build.gradle.kts")) {
                    Path file = project.resolve(sub).resolve(name).normalize();
                    if (!file.startsWith(project)) continue;
                    watched.add(file);
                    if (Files.isRegularFile(file)) scripts.add(file);
                }
            }
            String launcher = wrapper ? "./gradlew" : "gradle";
            configs.add(gradle("build", "Build", List.of("build"), launcher, "detected", ""));
            StringBuilder all = new StringBuilder();
            for (Path s : scripts) all.append(read(s)).append('\n');
            for (String task : gradleTasks(all.toString()))
                if (!task.equals("build")) configs.add(gradle(task, pretty(task), List.of(task), launcher, "detected", ""));
            for (Config c : intellijConfigs(project, launcher)) {
                boolean same = configs.stream().anyMatch(d -> d.args().equals(c.args()) && d.dir().equals(c.dir()));
                if (!same) configs.add(c);
            }
            watched.add(project.resolve(".run"));
            watched.add(project.resolve(".idea/runConfigurations"));
        } else if (Files.isRegularFile(project.resolve("pom.xml"))) {
            tool = "maven";
            watched.add(project.resolve("pom.xml"));
            String launcher = Files.isRegularFile(project.resolve("mvnw")) ? "./mvnw" : "mvn";
            for (String goal : List.of("package", "test", "verify", "install"))
                configs.add(new Config("mvn-" + goal, pretty(goal), "maven", List.of(goal), launcher + " " + goal, "detected", ""));
        } else if (Files.isRegularFile(project.resolve("package.json"))) {
            tool = "npm";
            watched.add(project.resolve("package.json"));
            Object scriptsJson = Json.at(Json.parse(read(project.resolve("package.json")).isBlank() ? "{}" : read(project.resolve("package.json"))), "scripts");
            if (scriptsJson instanceof Map<?, ?> map) {
                int n = 0;
                for (Object key : map.keySet()) {
                    if (n++ >= 16) break;
                    String script = String.valueOf(key);
                    configs.add(new Config("npm-" + slug(script), pretty(script), "npm", List.of(script), "npm run " + script, "detected", ""));
                }
            }
        }
        return new Detection(tool, version, wrapper, configs, watched);
    }

    private static Config gradle(String id, String name, List<String> args, String launcher, String source, String dir) {
        return new Config(id, name, "gradle", args, launcher + " " + String.join(" ", args), source, dir);
    }

    /** "gradle-9.0.0-bin.zip" in the wrapper's distributionUrl → "9.0.0"; null without a wrapper. */
    static String wrapperVersion(Path properties) {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(properties)) {
            p.load(r);
        } catch (IOException e) {
            return null;
        }
        Matcher m = Pattern.compile("gradle-([0-9][\\w.+-]*?)-(?:bin|all)\\.zip").matcher(p.getProperty("distributionUrl", ""));
        return m.find() ? m.group(1) : null;
    }

    private static final Pattern INCLUDE = Pattern.compile("include(?:Build)?\\s*\\(?([^\\n)]*)");
    private static final Pattern QUOTED = Pattern.compile("['\"]:?([\\w.:/-]+)['\"]");

    static List<String> includedProjects(String settings) {
        List<String> out = new ArrayList<>();
        Matcher m = INCLUDE.matcher(stripComments(settings));
        while (m.find()) {
            if (m.group(0).startsWith("includeBuild")) continue;
            Matcher q = QUOTED.matcher(m.group(1));
            while (q.find()) {
                String path = q.group(1).replace(':', '/');
                if (!path.isBlank() && !path.contains("..") && !out.contains(path)) out.add(path);
            }
        }
        return out;
    }

    private static final Pattern REGISTER = Pattern.compile("tasks\\s*\\.\\s*(register|create|named|getByName)\\s*(?:<[^>]*>)?\\s*\\(\\s*['\"]([\\w.-]+)['\"]");
    private static final Pattern TASK_KEYWORD = Pattern.compile("(?m)^\\s*task(?:\\s+|\\s*\\(\\s*)['\"]?([A-Za-z_][\\w-]*)['\"]?\\s*(?=[({,)]|$)");
    private static final Pattern KOTLIN_DELEGATE = Pattern.compile("\\bval\\s+(\\w+)\\s+by\\s+tasks\\s*\\.\\s*(?:registering|creating)");
    /** Tasks that scripts often customise but nobody runs on their own. */
    private static final Set<String> PLUMBING = Set.of("compileJava", "compileTestJava", "compileKotlin", "compileTestKotlin", "compileGroovy",
            "processResources", "processTestResources", "jar", "sourcesJar", "javadocJar", "javadoc", "classes", "testClasses",
            "wrapper", "remapSourcesJar", "remapJar", "shadowJar", "withType");

    /**
     * Tasks a build script defines or customises, in order of appearance: tasks.register / create / named / getByName,
     * Groovy's {@code task name}, Kotlin's {@code val name by tasks.registering}, plus the run tasks plugins add (Fabric
     * Loom's runClient and runServer, application's run, Spring Boot's bootRun). Build plumbing only customised with
     * named is left out.
     */
    static List<String> gradleTasks(String script) {
        String text = stripComments(script);
        record Found(int at, String name) {}
        List<Found> found = new ArrayList<>();
        Matcher m = REGISTER.matcher(text);
        while (m.find()) {
            boolean defined = m.group(1).equals("register") || m.group(1).equals("create");
            if (defined || !PLUMBING.contains(m.group(2))) found.add(new Found(m.start(), m.group(2)));
        }
        m = TASK_KEYWORD.matcher(text);
        while (m.find()) found.add(new Found(m.start(), m.group(1)));
        m = KOTLIN_DELEGATE.matcher(text);
        while (m.find()) found.add(new Found(m.start(), m.group(1)));
        found.sort(Comparator.comparingInt(Found::at));
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (Found f : found) out.add(f.name());
        if (Pattern.compile("fabric-loom|net\\.fabricmc\\.fabric-loom|dev\\.architectury\\.loom|quiltflower|org\\.quiltmc\\.loom").matcher(text).find()) {
            out.add("runClient");
            out.add("runServer");
        }
        if (Pattern.compile("id\\s*\\(?\\s*['\"]application['\"]|plugins\\s*\\{[^}]*\\bapplication\\b|\\bapplication\\s*\\{", Pattern.MULTILINE).matcher(text).find()) out.add("run");
        if (text.contains("org.springframework.boot")) out.add("bootRun");
        return new ArrayList<>(out);
    }

    /** Drops // line comments and block comments; a // inside a string only loses the rest of its own line. */
    static String stripComments(String text) {
        String noBlocks = text.replaceAll("(?s)/\\*.*?\\*/", " ");
        StringBuilder out = new StringBuilder(noBlocks.length());
        for (String line : noBlocks.split("\n", -1)) {
            int cut = line.indexOf("//");
            // Keep URLs like "https://…" whole when the // follows a colon.
            while (cut > 0 && line.charAt(cut - 1) == ':') cut = line.indexOf("//", cut + 2);
            out.append(cut < 0 ? line : line.substring(0, cut)).append('\n');
        }
        return out.toString();
    }

    /** IntelliJ's Gradle run configurations from .run/*.run.xml and .idea/runConfigurations/*.xml. */
    static List<Config> intellijConfigs(Path project, String launcher) {
        List<Config> out = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        for (String dir : List.of(".run", ".idea/runConfigurations")) {
            try (var list = Files.list(project.resolve(dir))) {
                list.filter(f -> f.getFileName().toString().endsWith(".xml")).sorted().forEach(files::add);
            } catch (IOException ignored) {
                // no such folder
            }
        }
        for (Path file : files) {
            try {
                var factory = DocumentBuilderFactory.newInstance();
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setExpandEntityReferences(false);
                NodeList configurations = factory.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("configuration");
                for (int i = 0; i < configurations.getLength(); i++) {
                    Element c = (Element) configurations.item(i);
                    if (!"GradleRunConfiguration".equals(c.getAttribute("type"))) continue;
                    String name = c.getAttribute("name").strip();
                    List<String> tasks = new ArrayList<>();
                    String params = "", projectPath = "";
                    NodeList options = c.getElementsByTagName("option");
                    for (int k = 0; k < options.getLength(); k++) {
                        Element o = (Element) options.item(k);
                        switch (o.getAttribute("name")) {
                            case "scriptParameters" -> params = o.getAttribute("value");
                            case "externalProjectPath" -> projectPath = o.getAttribute("value");
                            case "taskNames" -> {
                                NodeList values = o.getElementsByTagName("option");
                                for (int v = 0; v < values.getLength(); v++) {
                                    String task = ((Element) values.item(v)).getAttribute("value").strip();
                                    if (!task.isEmpty()) tasks.add(task);
                                }
                            }
                            default -> { }
                        }
                    }
                    List<String> args = new ArrayList<>(tasks);
                    try {
                        args.addAll(CliAgent.splitArgs(params));
                    } catch (RuntimeException e) {
                        continue;
                    }
                    if (args.isEmpty() || name.isEmpty()) continue;
                    String dir = "";
                    if (!projectPath.isBlank() && !projectPath.strip().equals("$PROJECT_DIR$")) {
                        try {
                            Path at = Path.of(projectPath.replace("$PROJECT_DIR$", project.toString())).normalize();
                            if (!at.startsWith(project)) continue;
                            dir = project.relativize(at).toString().replace('\\', '/');
                        } catch (InvalidPathException e) {
                            continue;
                        }
                    }
                    String prefix = dir.isEmpty() ? "" : "cd " + dir + " && ";
                    out.add(new Config("idea-" + slug(name), name, "gradle", args, prefix + launcher + " " + String.join(" ", args), "intellij", dir));
                }
            } catch (Exception ignored) {
                // an unreadable run configuration is skipped
            }
        }
        return out;
    }

    /** "runClient" → "Run client", "deploy" → "Deploy", "build-docs" → "Build docs". */
    static String pretty(String task) {
        String spaced = task.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('-', ' ').replace('_', ' ').strip();
        if (spaced.isEmpty()) return task;
        String lower = spaced.toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    static String slug(String text) {
        String s = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return s.isEmpty() ? "config" : s.length() > 40 ? s.substring(0, 40) : s;
    }

    // ── Typed commands ────────────────────────────────────────────────────

    /** What a typed command runs: {@code command} as shown, and how (kind gradle with its arguments, or a shell line). */
    record Resolved(String command, String kind, List<String> args) {}

    /** First words that are programs, not Gradle tasks (see {@link #resolve}). */
    static final List<String> PROGRAMS = List.of("gradle", "sh", "bash", "zsh", "env", "sudo", "time", "cd", "echo", "printf", "cat", "ls", "rm",
            "cp", "mv", "mkdir", "touch", "chmod", "find", "grep", "sed", "awk", "curl", "wget", "tar", "unzip", "sleep", "kill", "pkill", "java", "javac",
            "git", "make", "mvn", "npm", "npx", "pnpm", "yarn", "node", "python", "python3", "cargo", "go", "docker", "adb", "true", "false");

    private static final Pattern SHELL_SYNTAX = Pattern.compile("&&|\\|\\||[|;<>`]|\\$\\(");

    /**
     * Resolves a typed command. Outside a Gradle project it runs as typed, with sh. In a Gradle project:
     * <ol>
     *   <li>a first word of {@code ./gradlew} or {@code gradlew} runs the wrapper with the rest as arguments;</li>
     *   <li>shell syntax ({@code && || | ; < > `} or {@code $(}), a first word containing {@code /}, or a first word in
     *       {@link #PROGRAMS} runs the line as typed, with sh;</li>
     *   <li>anything else is Gradle tasks and arguments: {@code clean build --info} runs {@code ./gradlew clean build --info}
     *       ({@code gradle …} when the project has no wrapper).</li>
     * </ol>
     * Gradle commands get {@code --console=plain}. Throws IllegalArgumentException for a blank or multi-line command, or
     * Gradle arguments with an unclosed quote.
     */
    static Resolved resolve(String input, boolean gradleProject, boolean wrapper) {
        String text = input == null ? "" : input.strip();
        if (text.isEmpty()) throw new IllegalArgumentException("Type a command to run.");
        if (text.length() > MAX_COMMAND || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0 || text.indexOf('\u0000') >= 0)
            throw new IllegalArgumentException("A command is one line of at most " + MAX_COMMAND + " characters.");
        if (!gradleProject) return new Resolved(text, "shell", List.of(text));
        String first = text.split("\\s+", 2)[0], rest = text.length() > first.length() ? text.substring(first.length()).strip() : "";
        boolean shell = SHELL_SYNTAX.matcher(text).find();
        if (first.equals("./gradlew") || first.equals("gradlew")) {
            String command = rest.isEmpty() ? "./gradlew" : "./gradlew " + rest;
            return shell ? new Resolved(command, "shell", List.of(command)) : new Resolved(command, "gradle", gradleArgs(rest));
        }
        if (shell || first.contains("/") || PROGRAMS.contains(first)) return new Resolved(text, "shell", List.of(text));
        return new Resolved((wrapper ? "./gradlew " : "gradle ") + text, "gradle", gradleArgs(text));
    }

    private static List<String> gradleArgs(String text) {
        try {
            return CliAgent.splitArgs(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Check the quotes: " + e.getMessage());
        }
    }

    /** A configuration for a resolved command: a shortcut ({@code source} custom) or a one-off ({@code id} once). */
    static Config config(String id, String name, Resolved r, String source) {
        return new Config(id, name, r.kind(), r.args(), r.command(), source, "");
    }

    /** A suggested shortcut name for a command: its Gradle tasks and options, or the command, capitalised. */
    static String suggestName(String command) {
        String text = command == null ? "" : command.strip().replaceFirst("^(\\./gradlew|gradle)\\s+", "");
        if (text.length() > 60) text = text.substring(0, 60).strip();
        return text.isEmpty() ? "Shortcut" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** A one-off command from the phone or the Build tab's command field: like a shortcut, named by the command. */
    static Config once(String command) {
        return new Config("once", command, "shell", List.of(command), command, "once", "");
    }

    /**
     * Where a project's build settings live: under the user's state folder, keyed by the project's absolute path, so
     * switching projects switches settings and nothing is written into the project itself.
     */
    static Path settingsFile(Path stateDir, Path project) {
        Path p = project.toAbsolutePath().normalize();
        String name = p.getFileName() == null ? "root" : slug(p.getFileName().toString());
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(p.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 5; i++) hex.append(String.format("%02x", digest[i]));
            return stateDir.resolve("builds").resolve(name + "-" + hex + ".json");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** $XDG_STATE_HOME/pointbridge, or ~/.local/state/pointbridge. */
    static Path stateDir(Map<String, String> env) {
        String xdg = env.get("XDG_STATE_HOME");
        Path base = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".local", "state");
        return base.resolve("pointbridge");
    }

    /** A config for a custom shell command, run with sh -c in the project folder. */
    static Config custom(String id, String name, String command) {
        return new Config(id, name, "shell", List.of(command), command, "custom", "");
    }

    /** The argument vector that runs {@code c} in {@code folder}. */
    static List<String> argv(Config c, Path folder, boolean wrapper) {
        List<String> cmd = new ArrayList<>();
        switch (c.kind()) {
            case "gradle" -> {
                Path gradlew = folder.resolve("gradlew");
                if (wrapper && Files.isRegularFile(gradlew)) {
                    // Through sh, so a wrapper that lost its executable bit (a fresh checkout, a worktree) still runs.
                    cmd.add("sh");
                    cmd.add(gradlew.toString());
                } else {
                    cmd.add("gradle");
                }
                cmd.addAll(c.args());
                if (c.args().stream().noneMatch(a -> a.startsWith("--console"))) cmd.add("--console=plain");
            }
            case "maven" -> {
                Path mvnw = folder.resolve("mvnw");
                if (Files.isRegularFile(mvnw)) { cmd.add("sh"); cmd.add(mvnw.toString()); } else cmd.add("mvn");
                cmd.add("-B");
                cmd.addAll(c.args());
            }
            case "npm" -> { cmd.add("npm"); cmd.add("run"); cmd.addAll(c.args()); }
            default -> { cmd.add("sh"); cmd.add("-c"); cmd.add(c.args().isEmpty() ? "true" : c.args().getFirst()); }
        }
        return cmd;
    }

    // ── JDKs ──────────────────────────────────────────────────────────────

    /** JDKs under the usual install folders (and JAVA_HOME), newest first, each real folder once. */
    static List<Jdk> installedJdks(Map<String, String> env) {
        String home = System.getProperty("user.home");
        List<Path> roots = List.of(Path.of("/usr/lib/jvm"), Path.of("/usr/java"), Path.of("/opt/java"), Path.of("/opt/jdk"),
                Path.of(home, ".jdks"), Path.of(home, ".sdkman/candidates/java"), Path.of(home, ".gradle/jdks"), Path.of(home, ".local/share/jdks"));
        List<Path> candidates = new ArrayList<>();
        String javaHome = env.get("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) candidates.add(Path.of(javaHome));
        for (Path root : roots) {
            try (var list = Files.list(root)) {
                list.sorted().forEach(candidates::add);
            } catch (IOException ignored) {
                // not installed there
            }
        }
        return jdksIn(candidates);
    }

    static List<Jdk> jdksIn(List<Path> candidates) {
        Map<Path, Jdk> byReal = new LinkedHashMap<>();
        for (Path candidate : candidates) {
            Jdk jdk = jdk(candidate);
            if (jdk == null) continue;
            Path real;
            try {
                real = candidate.toRealPath();
            } catch (IOException e) {
                continue;
            }
            Jdk known = byReal.get(real);
            // Prefer a named folder (java-21-openjdk) over an alias (default, current).
            if (known == null || alias(known.home()) && !alias(candidate)) byReal.put(real, jdk);
        }
        List<Jdk> out = new ArrayList<>(byReal.values());
        out.sort((a, b) -> a.feature() != b.feature() ? Integer.compare(b.feature(), a.feature())
                : compareVersions(b.version().replace('_', '.'), a.version().replace('_', '.')) != 0 ? compareVersions(b.version().replace('_', '.'), a.version().replace('_', '.'))
                : a.home().toString().compareTo(b.home().toString()));
        return out;
    }

    private static boolean alias(Path home) {
        String name = home.getFileName() == null ? "" : home.getFileName().toString();
        return Files.isSymbolicLink(home) || name.equals("default") || name.equals("default-runtime") || name.equals("current") || name.equals("latest");
    }

    /** The JDK at {@code home}, from its release file; null when it isn't one. */
    static Jdk jdk(Path home) {
        if (home == null || !Files.isExecutable(home.resolve("bin/java"))) return null;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(home.resolve("release"))) {
            p.load(r);
        } catch (IOException e) {
            return null;
        }
        String version = p.getProperty("JAVA_VERSION", "").replace("\"", "").strip();
        int feature = feature(version);
        return feature <= 0 ? null : new Jdk(home, feature, version);
    }

    /** "21.0.12" → 21, "1.8.0_504" → 8, "26" → 26, "17-ea" → 17; 0 when unreadable. */
    static int feature(String version) {
        Matcher m = Pattern.compile("^(\\d+)(?:\\.(\\d+))?").matcher(version == null ? "" : version.strip());
        if (!m.find()) return 0;
        int first = Integer.parseInt(m.group(1));
        return first == 1 && m.group(2) != null ? Integer.parseInt(m.group(2)) : first;
    }

    /**
     * The oldest Gradle release that runs on each Java version, from Gradle's compatibility matrix
     * (docs.gradle.org/current/userguide/compatibility.html, checked for Gradle 9.4): Java 8 to 16 ran Gradle up to 8.14.x,
     * and Gradle 9 needs Java 17 or later.
     */
    private static final String[][] RUNS_ON = {
            {"8", "2.0"}, {"9", "4.3"}, {"10", "4.7"}, {"11", "5.0"}, {"12", "5.4"}, {"13", "6.0"}, {"14", "6.3"}, {"15", "6.7"},
            {"16", "7.0"}, {"17", "7.3"}, {"18", "7.5"}, {"19", "7.6"}, {"20", "8.3"}, {"21", "8.5"}, {"22", "8.8"}, {"23", "8.10"},
            {"24", "8.14"}, {"25", "9.1.0"}, {"26", "9.4.0"},
    };

    /** {lowest, highest} Java feature version {@code gradleVersion} runs on; {8, 99} when the version is unknown. */
    static int[] runsOn(String gradleVersion) {
        if (gradleVersion == null) return new int[]{8, 99};
        int min = 0, max = 0;
        for (String[] row : RUNS_ON) {
            int java = Integer.parseInt(row[0]);
            boolean supported = compareVersions(gradleVersion, row[1]) >= 0 && (java >= 17 || compareVersions(gradleVersion, "9") < 0);
            if (!supported) continue;
            if (min == 0) min = java;
            max = java;
        }
        return min == 0 ? new int[]{8, 99} : new int[]{min, max};
    }

    /** Numeric comparison of dotted versions ("8.14.3" vs "9.1.0"); a -rc or -milestone suffix counts as its base version. */
    static int compareVersions(String a, String b) {
        int[] x = numbers(a), y = numbers(b);
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? x[i] : 0, q = i < y.length ? y[i] : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int[] numbers(String version) {
        Matcher m = Pattern.compile("^[0-9]+(?:\\.[0-9]+)*").matcher(version == null ? "" : version.strip());
        if (!m.find()) return new int[0];
        return Arrays.stream(m.group().split("\\.")).mapToInt(Integer::parseInt).toArray();
    }

    /**
     * The JDK Gradle should run on (its JAVA_HOME): org.gradle.java.home from the project's or the Gradle user home's
     * gradle.properties when set; else a JDK matching gradle/gradle-daemon-jvm.properties; else JAVA_HOME when this Gradle
     * version runs on it; else the newest installed JDK it runs on. Non-Gradle builds just use JAVA_HOME.
     */
    static JdkChoice chooseJdk(Path project, String tool, String gradleVersion, List<Jdk> installed, Map<String, String> env, Path gradleUserHome) {
        String javaHome = env.get("JAVA_HOME");
        Jdk envJdk = javaHome == null || javaHome.isBlank() ? null : jdk(Path.of(javaHome));
        if (!"gradle".equals(tool)) return new JdkChoice(envJdk, envJdk == null ? "the system Java" : "JAVA_HOME", null);
        int[] range = runsOn(gradleVersion);
        String gradleName = gradleVersion == null ? "Gradle" : "Gradle " + gradleVersion;
        String rangeText = range[1] >= 99 ? "" : " (it runs on JDK " + range[0] + " to " + range[1] + ")";
        for (Path properties : List.of(project.resolve("gradle.properties"), gradleUserHome.resolve("gradle.properties"))) {
            String value = property(properties, "org.gradle.java.home");
            if (value == null || value.isBlank()) continue;
            String where = properties.startsWith(project) ? "gradle.properties" : "~/.gradle/gradle.properties";
            Jdk set = jdk(Path.of(value.strip()));
            if (set == null) return new JdkChoice(fallback(envJdk, installed, range), "org.gradle.java.home in " + where,
                    where + " sets org.gradle.java.home to " + value.strip() + ", which isn't a JDK: Gradle will refuse to start.");
            String problem = set.feature() < range[0] || set.feature() > range[1]
                    ? gradleName + " can't run on JDK " + set.feature() + rangeText + ", which " + where + " asks for." : null;
            return new JdkChoice(set, "org.gradle.java.home in " + where, problem);
        }
        String criteria = property(project.resolve("gradle/gradle-daemon-jvm.properties"), "toolchainVersion");
        if (criteria != null && criteria.strip().matches("\\d+")) {
            int wanted = Integer.parseInt(criteria.strip());
            for (Jdk j : installed) if (j.feature() == wanted) return new JdkChoice(j, "gradle/gradle-daemon-jvm.properties", null);
        }
        if (envJdk != null && envJdk.feature() >= range[0] && envJdk.feature() <= range[1]) return new JdkChoice(envJdk, "JAVA_HOME", null);
        Jdk newest = fallback(null, installed, range);
        if (newest != null) return new JdkChoice(newest, "the newest JDK " + gradleName + " runs on", null);
        return new JdkChoice(envJdk, "JAVA_HOME", "No installed JDK can run " + gradleName + rangeText + ".");
    }

    private static Jdk fallback(Jdk preferred, List<Jdk> installed, int[] range) {
        if (preferred != null && preferred.feature() >= range[0] && preferred.feature() <= range[1]) return preferred;
        for (Jdk j : installed) if (j.feature() >= range[0] && j.feature() <= range[1]) return j;
        return preferred;
    }

    private static String property(Path file, String key) {
        if (!Files.isRegularFile(file)) return null;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        return p.getProperty(key);
    }

    // ── Problems ──────────────────────────────────────────────────────────

    private static final Pattern JAVAC = Pattern.compile("^(\\S.*?\\.(?:java|groovy|scala)):(\\d+): (error|warning): (.*)$");
    private static final Pattern KOTLIN = Pattern.compile("^([ew]): file://(/.+?):(\\d+):(\\d+) (.*)$");
    private static final Pattern KOTLIN_OLD = Pattern.compile("^([ew]): (/.+?\\.kts?): \\((\\d+), (\\d+)\\): (.*)$");
    private static final Pattern WHERE = Pattern.compile("^(?:Build file|Script|Settings file|Init script) '(.+)' line: (\\d+)");
    private static final Pattern TEST_FAILED = Pattern.compile("^(\\S.*) > (.+) FAILED$");
    private static final Pattern STACK_AT = Pattern.compile("\\bat \\S*?\\(([\\w$]+\\.(?:java|kt|groovy|scala)):(\\d+)\\)");

    /** Compiler errors and warnings, Gradle's failure blocks and failed tests in a build's output lines, deduplicated. */
    static List<Problem> problems(List<String> lines, Path root) {
        LinkedHashMap<String, Problem> out = new LinkedHashMap<>();
        String wherePath = null;
        int whereLine = 0;
        for (int i = 0; i < lines.size() && out.size() < MAX_PROBLEMS; i++) {
            String line = lines.get(i);
            Matcher m;
            if ((m = JAVAC.matcher(line)).matches()) {
                add(out, new Problem(m.group(3), relative(m.group(1), root), Integer.parseInt(m.group(2)), 0, m.group(4).strip()));
            } else if ((m = KOTLIN.matcher(line)).matches() || (m = KOTLIN_OLD.matcher(line)).matches()) {
                String path = URLDecoder.decode(m.group(2).replace("+", "%2B"), StandardCharsets.UTF_8);
                add(out, new Problem(m.group(1).equals("e") ? "error" : "warning", relative(path, root), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), m.group(5).strip()));
            } else if (line.startsWith("* Where:")) {
                if (i + 1 < lines.size() && (m = WHERE.matcher(lines.get(i + 1).strip())).find()) {
                    wherePath = relative(m.group(1), root);
                    whereLine = Integer.parseInt(m.group(2));
                    i++;
                }
            } else if (line.startsWith("* What went wrong:")) {
                StringBuilder message = new StringBuilder();
                int j = i + 1;
                for (; j < lines.size(); j++) {
                    String next = lines.get(j);
                    if (next.startsWith("* ") || next.startsWith("BUILD FAILED") || next.startsWith("=====") || next.startsWith("-----")) break;
                    // The message and its "> cause" lines; indented lines under a cause repeat the compiler output, and
                    // "[Incubating]" notes come from the other stream.
                    if (next.isBlank() || next.startsWith(" ") || next.startsWith("\t") || next.startsWith("[Incubating]")) continue;
                    String part = next.strip().replaceFirst("^>\\s*", "");
                    if (part.isEmpty()) continue;
                    if (message.length() > 0) message.append(' ');
                    message.append(part);
                    if (message.length() > 600) break;
                }
                i = j - 1;
                String text = message.length() > 600 ? message.substring(0, 600) + "…" : message.toString();
                if (!text.isEmpty()) add(out, new Problem("error", wherePath, wherePath == null ? 0 : whereLine, 0, text));
                wherePath = null;
                whereLine = 0;
            } else if ((m = TEST_FAILED.matcher(line)).matches()) {
                String detail = null, file = null;
                int fileLine = 0;
                for (int j = i + 1; j < Math.min(lines.size(), i + 40); j++) {
                    String next = lines.get(j);
                    if (!next.startsWith(" ") && !next.startsWith("\t")) break;
                    if (detail == null && !next.isBlank()) detail = next.strip();
                    Matcher at = STACK_AT.matcher(next);
                    if (file == null && at.find()) { file = at.group(1); fileLine = Integer.parseInt(at.group(2)); }
                }
                String text = "Test " + m.group(1) + " > " + m.group(2) + " failed" + (detail == null ? "" : ": " + detail);
                add(out, new Problem("error", file, fileLine, 0, text.length() > 600 ? text.substring(0, 600) + "…" : text));
            }
        }
        return new ArrayList<>(out.values());
    }

    private static void add(Map<String, Problem> out, Problem p) {
        out.putIfAbsent(p.severity() + " " + p.path() + " " + p.line() + " " + p.col() + " " + p.message(), p);
    }

    /** An absolute path under {@code root} as a project-relative one with forward slashes; other paths unchanged. */
    static String relative(String path, Path root) {
        if (path == null) return null;
        try {
            Path p = Path.of(path).normalize();
            if (root != null && p.isAbsolute() && p.startsWith(root.normalize())) return root.normalize().relativize(p).toString().replace('\\', '/');
            return p.toString().replace('\\', '/');
        } catch (InvalidPathException e) {
            return path;
        }
    }

    // ── Settings file ─────────────────────────────────────────────────────

    static Settings readSettings(Path file) {
        String text = file == null ? "" : read(file);
        if (text.isBlank()) return Settings.empty();
        try {
            Object root = Json.parse(text);
            List<Config> custom = new ArrayList<>();
            List<Object> list = Json.list(root, "custom");
            if (list != null) for (Object o : list) {
                String id = Json.str(o, "id"), name = Json.str(o, "name"), command = Json.str(o, "command");
                if (id == null || name == null || command == null || name.isBlank() || command.isBlank()) continue;
                custom.add(custom(id, name, command));
            }
            List<String> recent = new ArrayList<>();
            List<Object> commands = Json.list(root, "recent");
            if (commands != null) for (Object o : commands)
                if (o instanceof String c && !c.isBlank() && recent.size() < MAX_RECENT && !recent.contains(c)) recent.add(c);
            return new Settings(Json.str(root, "selected"), Json.str(root, "afterRun"), custom, recent);
        } catch (RuntimeException e) {
            return Settings.empty();
        }
    }

    static String settingsJson(Settings s) {
        StringBuilder b = new StringBuilder("{\n  \"selected\": ").append(s.selected() == null ? "null" : Conversations.quote(s.selected()))
                .append(",\n  \"afterRun\": ").append(s.afterRun() == null ? "null" : Conversations.quote(s.afterRun()))
                .append(",\n  \"custom\": [");
        for (int i = 0; i < s.custom().size(); i++) {
            Config c = s.custom().get(i);
            b.append(i == 0 ? "\n" : ",\n").append("    {\"id\": ").append(Conversations.quote(c.id())).append(", \"name\": ").append(Conversations.quote(c.name()))
                    .append(", \"command\": ").append(Conversations.quote(c.command())).append('}');
        }
        b.append(s.custom().isEmpty() ? "]" : "\n  ]").append(",\n  \"recent\": [");
        for (int i = 0; i < s.recent().size(); i++) b.append(i == 0 ? "" : ", ").append(Conversations.quote(s.recent().get(i)));
        return b.append("]\n}\n").toString();
    }

    // ── For agents ────────────────────────────────────────────────────────

    private record AgentNote(long stamp, String text) {}
    private static final Map<Path, AgentNote> NOTES = new HashMap<>();

    /**
     * One paragraph for agent prompts: how to build the project (with the JAVA_HOME it needs) and which configured tasks
     * are deploy-like and must not be run unless the user asks. Empty when no build tool was found. Cached until a build
     * script changes.
     */
    static String agentNote(Path project) {
        if (project == null) return "";
        Detection first = detect(project);
        long stamp = stamp(first.watched());
        synchronized (NOTES) {
            AgentNote cached = NOTES.get(project);
            if (cached != null && cached.stamp() == stamp) return cached.text();
        }
        String text = "";
        if (first.tool() != null && !first.configs().isEmpty()) {
            Config build = first.configs().getFirst();
            String command = build.command();
            if ("gradle".equals(first.tool())) {
                JdkChoice jdk = chooseJdk(project, first.tool(), first.gradleVersion(), installedJdks(System.getenv()), System.getenv(), gradleUserHome(System.getenv()));
                if (jdk.jdk() != null) command = "JAVA_HOME=" + jdk.jdk().home() + " " + command;
            }
            List<String> risky = new ArrayList<>();
            for (Config c : first.configs()) if (c.deployLike()) risky.add(c.command());
            text = "Build: check your work with " + command + (first.gradleVersion() == null ? "" : " (Gradle " + first.gradleVersion() + ")")
                    + ", run from your working folder. Never run deploy, publish, install or upload tasks, or anything else that copies files "
                    + "outside the project or publishes it, unless the user explicitly asks" + (risky.isEmpty() ? "." : " (here: " + String.join(", ", risky) + ").");
        }
        synchronized (NOTES) {
            NOTES.put(project, new AgentNote(stamp, text));
        }
        return text;
    }

    static Path gradleUserHome(Map<String, String> env) {
        String home = env.get("GRADLE_USER_HOME");
        return home != null && !home.isBlank() ? Path.of(home) : Path.of(System.getProperty("user.home"), ".gradle");
    }

    /** A cheap fingerprint of files' existence and modification times. */
    static long stamp(List<Path> files) {
        long h = 17;
        for (Path f : files) {
            long t;
            try {
                t = Files.getLastModifiedTime(f).toMillis();
            } catch (IOException e) {
                t = -1;
            }
            h = h * 31 + f.hashCode() * 7L + t;
        }
        return h;
    }

    private static String read(Path file) {
        try {
            return Files.isRegularFile(file) && Files.size(file) < 2_000_000 ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }
}
