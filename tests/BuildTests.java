import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

public class BuildTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-builds-");
        try {
            problems();
            tasks();
            detection(dir.resolve("gradle"));
            otherTools(dir.resolve("other"));
            gradleVersions();
            resolving();
            jdks(dir.resolve("jdks"));
            settings(dir.resolve("settings"));
            agentNote(dir.resolve("note"));
            runner(dir.resolve("run"));
            gradleCommands(dir.resolve("typed"));
            try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
                phoneApi(rig);
            }
        } finally {
            deleteTree(dir);
        }
        System.out.println("PASS: javac/Kotlin/Gradle/test problem parsing, task scanning, Gradle/IntelliJ/Maven/npm detection, the Gradle JDK table and choice, per-project settings and recent commands, agent note, running, output, problems, stopping, typed Gradle commands and shortcuts, the phone's build and shortcut endpoints and events, no fix request, and building after a run");
    }

    // ── Problems ──────────────────────────────────────────────────────────

    static void problems() {
        Path root = Path.of("/home/u/nilmod");
        List<String> out = List.of(
                "> Task :compileJava",
                "/home/u/nilmod/src/main/java/net/nil/NilMod.java:42: error: cannot find symbol",
                "        registry.register(NilItems.PORTAL_GUN);",
                "                                  ^",
                "/home/u/nilmod/src/main/java/net/nil/NilMod.java:42: error: cannot find symbol",
                "/home/u/nilmod/src/main/java/net/nil/Hud.java:7: warning: [deprecation] drawTexture has been deprecated",
                "e: file:///home/u/nilmod/src/main/kotlin/My%20File.kt:12:5 Unresolved reference 'x'.",
                "w: /home/u/nilmod/build.gradle.kts: (3, 9): Deprecated",
                "",
                "FAILURE: Build failed with an exception.",
                "",
                "* Where:",
                "Build file '/home/u/nilmod/build.gradle' line: 128",
                "",
                "* What went wrong:",
                "A problem occurred evaluating root project 'nil'.",
                "> Could not find method obfuscate() for arguments",
                "",
                "* Try:",
                "> Run with --stacktrace option to get the stack trace.",
                "",
                "BUILD FAILED in 2s",
                "NilTest > spawnsPortal() FAILED",
                "    org.opentest4j.AssertionFailedError: expected: <1> but was: <0>",
                "        at app//net.nil.NilTest.spawnsPortal(NilTest.java:25)",
                "",
                "* What went wrong:",
                "Execution failed for task ':test'.",
                "",
                "[Incubating] Problems report is available at: file:///home/u/nilmod/build/reports/problems/problems-report.html",
                "> There were failing tests.",
                "  /home/u/nilmod/src/main/java/net/nil/NilMod.java:42: error: cannot find symbol",
                "    registry.register(NilItems.PORTAL_GUN);");
        List<Builds.Problem> found = Builds.problems(out, root);
        check(found.size() == 7, "problem count: " + found);
        Builds.Problem javac = found.get(0);
        check(javac.severity().equals("error") && javac.path().equals("src/main/java/net/nil/NilMod.java") && javac.line() == 42 && javac.message().equals("cannot find symbol"), "javac error: " + javac);
        check(found.get(1).severity().equals("warning") && found.get(1).path().endsWith("Hud.java") && found.get(1).line() == 7, "javac warning (and the duplicate dropped): " + found.get(1));
        Builds.Problem kotlin = found.get(2);
        check(kotlin.path().equals("src/main/kotlin/My File.kt") && kotlin.line() == 12 && kotlin.col() == 5 && kotlin.message().startsWith("Unresolved"), "Kotlin error: " + kotlin);
        check(found.get(3).severity().equals("warning") && found.get(3).path().equals("build.gradle.kts") && found.get(3).line() == 3 && found.get(3).col() == 9, "old Kotlin warning: " + found.get(3));
        Builds.Problem gradle = found.get(4);
        check(gradle.path().equals("build.gradle") && gradle.line() == 128 && gradle.message().equals("A problem occurred evaluating root project 'nil'. Could not find method obfuscate() for arguments"), "What went wrong with Where: " + gradle);
        Builds.Problem test = found.get(5);
        check(test.path().equals("NilTest.java") && test.line() == 25 && test.message().startsWith("Test NilTest > spawnsPortal() failed: org.opentest4j.AssertionFailedError"), "failed test: " + test);
        check(found.get(6).path() == null && found.get(6).message().equals("Execution failed for task ':test'. There were failing tests."), "What went wrong without Where: " + found.get(6));
        check(Builds.relative("/elsewhere/X.java", root).equals("/elsewhere/X.java"), "paths outside the project stay absolute");
    }

    // ── Detection ─────────────────────────────────────────────────────────

    /** Shaped like the user's Fabric mod: Loom, a ProGuard task, a customised runClient and a deploy Copy task. */
    static final String LOOM_SCRIPT = String.join("\n",
            "plugins {",
            "    id 'fabric-loom' version '1.11-SNAPSHOT'",
            "    id 'maven-publish'",
            "}",
            "repositories { maven { url \"https://maven.fabricmc.net/\" } }",
            "// which is configured by Loom and totally bypasses our `tasks.named(\"ignoredInComment\")`",
            "/* tasks.register('alsoIgnored') */",
            "tasks.withType(JavaCompile).configureEach { it.options.release = 21 }",
            "tasks.named('processResources') { inputs.property 'version', project.version }",
            "task obfuscate(type: ProGuardTask, dependsOn: remapJar) {",
            "}",
            "tasks.named(\"runClient\") {",
            "}",
            "tasks.register('deploy', Copy) {",
            "    dependsOn remapJar",
            "}");

    static void tasks() {
        List<String> found = Builds.gradleTasks(LOOM_SCRIPT);
        check(found.equals(List.of("obfuscate", "runClient", "deploy", "runServer")), "Loom script tasks: " + found);
        List<String> kotlin = Builds.gradleTasks("plugins { application }\nval fatJar by tasks.registering(Jar::class) {}\ntasks.register<Exec>(\"release\") {}\ntask(\"hello\") {}");
        check(kotlin.equals(List.of("fatJar", "release", "hello", "run")), "Kotlin DSL tasks: " + kotlin);
        check(Builds.includedProjects("rootProject.name = 'x'\ninclude ':core', ':app'\ninclude(\"tools:gen\")\nincludeBuild('plugins')").equals(List.of("core", "app", "tools/gen")), "settings includes");
        check(Builds.pretty("runClient").equals("Run client") && Builds.pretty("deploy").equals("Deploy") && Builds.pretty("build-docs").equals("Build docs"), "pretty names");
    }

    static void detection(Path project) throws IOException {
        Files.createDirectories(project.resolve("gradle/wrapper"));
        Files.createDirectories(project.resolve(".idea/runConfigurations"));
        Files.createDirectories(project.resolve("core"));
        Files.writeString(project.resolve("gradlew"), "#!/bin/sh\n");
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = \"nil\"\ninclude 'core'\n");
        Files.writeString(project.resolve("build.gradle"), LOOM_SCRIPT);
        Files.writeString(project.resolve("core/build.gradle"), "tasks.register('genSources') {}\n");
        Files.writeString(project.resolve("gradle/wrapper/gradle-wrapper.properties"), "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.0.0-bin.zip\n");
        Files.writeString(project.resolve(".idea/runConfigurations/Minecraft_Client.xml"),
                "<component name=\"ProjectRunConfigurationManager\"><configuration default=\"false\" name=\"Minecraft Client\" type=\"Application\" factoryName=\"Application\"><option name=\"MAIN_CLASS_NAME\" value=\"net.fabricmc.devlaunchinjector.Main\"/></configuration></component>");
        Files.writeString(project.resolve(".idea/runConfigurations/Deploy_info.xml"),
                "<component name=\"ProjectRunConfigurationManager\"><configuration default=\"false\" name=\"Deploy (info)\" type=\"GradleRunConfiguration\" factoryName=\"Gradle\">"
                        + "<ExternalSystemSettings><option name=\"executionName\"/><option name=\"externalProjectPath\" value=\"$PROJECT_DIR$\"/>"
                        + "<option name=\"scriptParameters\" value=\"--info &quot;-Pflavor=dev build&quot;\"/><option name=\"taskNames\"><list><option value=\"clean\"/><option value=\"deploy\"/></list></option>"
                        + "</ExternalSystemSettings></configuration></component>");
        Files.createDirectories(project.resolve(".run"));
        Files.writeString(project.resolve(".run/Just deploy.run.xml"),
                "<component name=\"ProjectRunConfigurationManager\"><configuration name=\"Just deploy\" type=\"GradleRunConfiguration\"><ExternalSystemSettings>"
                        + "<option name=\"externalProjectPath\" value=\"$PROJECT_DIR$\"/><option name=\"taskNames\"><list><option value=\"deploy\"/></list></option></ExternalSystemSettings></configuration></component>");

        Builds.Detection d = Builds.detect(project);
        check("gradle".equals(d.tool()) && "9.0.0".equals(d.gradleVersion()) && d.wrapper(), "Gradle with wrapper 9.0.0: " + d);
        List<String> names = d.configs().stream().map(Builds.Config::name).toList();
        check(names.equals(List.of("Build", "Obfuscate", "Run client", "Deploy", "Gen sources", "Run server", "Deploy (info)")), "configs: " + names);
        Builds.Config info = d.configs().getLast();
        check(info.source().equals("intellij") && info.args().equals(List.of("clean", "deploy", "--info", "-Pflavor=dev build")), "IntelliJ Gradle configuration: " + info);
        check(d.configs().stream().filter(c -> c.args().equals(List.of("deploy"))).count() == 1, "an imported configuration identical to a detected task isn't listed twice");
        Builds.Config deploy = d.configs().get(3);
        check(deploy.command().equals("./gradlew deploy") && deploy.deployLike() && !d.configs().getFirst().deployLike(), "deploy is deploy-like, build isn't");
        List<String> argv = Builds.argv(deploy, project, true);
        check(argv.equals(List.of("sh", project.resolve("gradlew").toString(), "deploy", "--console=plain")), "Gradle argv: " + argv);

        long stamp = Builds.stamp(d.watched());
        check(stamp == Builds.stamp(d.watched()), "stable stamp");
        Files.writeString(project.resolve("build.gradle"), LOOM_SCRIPT + "\ntasks.register('pack') {}\n");
        Files.setLastModifiedTime(project.resolve("build.gradle"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        check(stamp != Builds.stamp(d.watched()), "editing a build script changes the stamp");
    }

    static void otherTools(Path dir) throws IOException {
        Path maven = dir.resolve("maven"), npm = dir.resolve("npm"), none = dir.resolve("none");
        Files.createDirectories(maven);
        Files.createDirectories(npm);
        Files.createDirectories(none);
        Files.writeString(maven.resolve("pom.xml"), "<project/>");
        Files.writeString(npm.resolve("package.json"), "{\"scripts\":{\"build\":\"vite build\",\"test:unit\":\"vitest\"}}");
        Builds.Detection m = Builds.detect(maven), n = Builds.detect(npm), x = Builds.detect(none);
        check("maven".equals(m.tool()) && m.configs().getFirst().command().equals("mvn package"), "Maven: " + m.configs());
        check("npm".equals(n.tool()) && n.configs().size() == 2 && n.configs().get(1).command().equals("npm run test:unit"), "npm scripts: " + n.configs());
        check(x.tool() == null && x.configs().isEmpty(), "no build tool");
        Builds.Config shell = Builds.custom("custom-pack", "Pack", "./pack.sh --fast");
        check(Builds.argv(shell, none, false).equals(List.of("sh", "-c", "./pack.sh --fast")), "custom command argv");
    }

    // ── JDKs ──────────────────────────────────────────────────────────────

    static void resolving() {
        Builds.Resolved r = Builds.resolve("clean build --info", true, true);
        check(r.command().equals("./gradlew clean build --info") && r.kind().equals("gradle") && r.args().equals(List.of("clean", "build", "--info")), "tasks get the wrapper: " + r);
        r = Builds.resolve("  runClient --args=\"--username Dev\"  ", true, true);
        check(r.command().equals("./gradlew runClient --args=\"--username Dev\"") && r.args().equals(List.of("runClient", "--args=--username Dev")), "quoted Gradle arguments: " + r);
        r = Builds.resolve("gradlew deploy", true, true);
        check(r.command().equals("./gradlew deploy") && r.kind().equals("gradle"), "gradlew gets ./: " + r);
        check(Builds.resolve("./gradlew --stop", true, true).args().equals(List.of("--stop")), "./gradlew as typed");
        check(Builds.resolve("--version", true, true).command().equals("./gradlew --version"), "options alone are Gradle's");
        check(Builds.resolve("test", true, true).command().equals("./gradlew test"), "test is a Gradle task, not the shell builtin");
        check(Builds.resolve("build", true, false).command().equals("gradle build"), "no wrapper: gradle");
        r = Builds.resolve("./gradlew build && ls build/libs", true, true);
        check(r.kind().equals("shell") && r.command().equals("./gradlew build && ls build/libs"), "shell syntax runs with sh: " + r);
        check(Builds.resolve("gradlew build | tail", true, true).command().equals("./gradlew build | tail"), "gradlew is still normalised in a shell line");
        for (String shell : List.of("git status", "echo hi", "printf 'x'", "scripts/pack.sh", "/usr/bin/env ls", "gradle --stop", "build > log.txt", "echo $(pwd)", "a; b"))
            check(Builds.resolve(shell, true, true).kind().equals("shell") && Builds.resolve(shell, true, true).command().equals(shell), "runs as typed: " + shell);
        check(Builds.resolve("clean build", false, false).kind().equals("shell") && Builds.resolve("clean build", false, false).command().equals("clean build"), "outside Gradle projects, as typed");
        for (String bad : List.of("", "   ", "build\nclean", "build -P\"open"))
            try { Builds.resolve(bad, true, true); check(false, "refused: " + bad); } catch (IllegalArgumentException expected) { }
        check(Builds.suggestName("./gradlew runClient --info").equals("RunClient --info") && Builds.suggestName("git status").equals("Git status"), "suggested names");
    }

    static void gradleVersions() {
        check(Arrays.equals(Builds.runsOn("9.0.0"), new int[]{17, 24}), "Gradle 9.0.0 runs on 17..24: " + Arrays.toString(Builds.runsOn("9.0.0")));
        check(Arrays.equals(Builds.runsOn("8.14.3"), new int[]{8, 24}), "Gradle 8.14.3: " + Arrays.toString(Builds.runsOn("8.14.3")));
        check(Arrays.equals(Builds.runsOn("9.4.0"), new int[]{17, 26}), "Gradle 9.4.0: " + Arrays.toString(Builds.runsOn("9.4.0")));
        check(Arrays.equals(Builds.runsOn("9.1.0-rc-2"), new int[]{17, 25}), "a release candidate counts as its release");
        check(Arrays.equals(Builds.runsOn("7.6"), new int[]{8, 19}), "Gradle 7.6: " + Arrays.toString(Builds.runsOn("7.6")));
        check(Arrays.equals(Builds.runsOn(null), new int[]{8, 99}), "unknown version");
        check(Builds.feature("21.0.12") == 21 && Builds.feature("1.8.0_504") == 8 && Builds.feature("26") == 26 && Builds.feature("17-ea") == 17 && Builds.feature("x") == 0, "feature versions");
        check(Builds.compareVersions("8.10", "8.9") > 0 && Builds.compareVersions("9", "9.0.0") == 0, "version comparison");
    }

    static void jdks(Path dir) throws IOException {
        Path jdk21 = fakeJdk(dir.resolve("java-21-openjdk"), "21.0.12"), jdk26 = fakeJdk(dir.resolve("java-26-jdk"), "26.0.2"), jdk8 = fakeJdk(dir.resolve("java-8-openjdk"), "1.8.0_504");
        Path alias = dir.resolve("default");
        Files.createSymbolicLink(alias, jdk26);
        Files.createDirectories(dir.resolve("broken"));
        List<Builds.Jdk> installed = Builds.jdksIn(List.of(alias, dir.resolve("broken"), jdk21, jdk26, jdk8));
        check(installed.size() == 3 && installed.get(0).feature() == 26 && installed.get(0).home().equals(jdk26) && installed.get(1).feature() == 21, "installed JDKs, newest first, aliases folded: " + installed);

        Path project = dir.resolve("project"), userHome = dir.resolve("gradle-home");
        Files.createDirectories(project);
        Files.createDirectories(userHome);
        Map<String, String> env26 = Map.of("JAVA_HOME", alias.toString());

        // JAVA_HOME is 26 but Gradle 9.0.0 can't run there: the newest it runs on wins.
        Builds.JdkChoice choice = Builds.chooseJdk(project, "gradle", "9.0.0", installed, env26, userHome);
        check(choice.jdk().feature() == 21 && choice.problem() == null && choice.reason().contains("newest"), "newest compatible JDK: " + choice);
        // Gradle 9.4 runs on 26, so JAVA_HOME stays.
        check(Builds.chooseJdk(project, "gradle", "9.4.0", installed, env26, userHome).reason().equals("JAVA_HOME"), "a compatible JAVA_HOME is kept");

        // org.gradle.java.home in the project's gradle.properties (like nilmod) always wins.
        Files.writeString(project.resolve("gradle.properties"), "org.gradle.jvmargs=-Xmx2G\norg.gradle.java.home=" + jdk21 + "\n");
        choice = Builds.chooseJdk(project, "gradle", "9.0.0", installed, env26, userHome);
        check(choice.jdk().home().equals(jdk21) && choice.reason().equals("org.gradle.java.home in gradle.properties") && choice.problem() == null, "gradle.properties java home: " + choice);
        Files.writeString(project.resolve("gradle.properties"), "org.gradle.java.home=" + jdk26 + "\n");
        choice = Builds.chooseJdk(project, "gradle", "9.0.0", installed, env26, userHome);
        check(choice.jdk().feature() == 26 && choice.problem() != null && choice.problem().contains("can't run on JDK 26"), "an unsupported java home is kept but warned about: " + choice);
        Files.writeString(project.resolve("gradle.properties"), "org.gradle.java.home=" + dir.resolve("gone") + "\n");
        choice = Builds.chooseJdk(project, "gradle", "9.0.0", installed, env26, userHome);
        check(choice.problem() != null && choice.problem().contains("isn't a JDK"), "a missing java home is reported: " + choice);
        Files.delete(project.resolve("gradle.properties"));

        // The Gradle user home's gradle.properties counts too, then daemon JVM criteria.
        Files.writeString(userHome.resolve("gradle.properties"), "org.gradle.java.home=" + jdk21 + "\n");
        check(Builds.chooseJdk(project, "gradle", "9.0.0", installed, env26, userHome).reason().equals("org.gradle.java.home in ~/.gradle/gradle.properties"), "user home gradle.properties");
        Files.delete(userHome.resolve("gradle.properties"));
        Files.createDirectories(project.resolve("gradle"));
        Files.writeString(project.resolve("gradle/gradle-daemon-jvm.properties"), "toolchainVersion=21\n");
        check(Builds.chooseJdk(project, "gradle", "9.4.0", installed, env26, userHome).jdk().feature() == 21, "daemon JVM criteria");
        Files.delete(project.resolve("gradle/gradle-daemon-jvm.properties"));

        // Nothing compatible.
        choice = Builds.chooseJdk(project, "gradle", "9.0.0", List.of(installed.get(2)), Map.of(), userHome);
        check(choice.problem() != null && choice.problem().contains("No installed JDK can run Gradle 9.0.0 (it runs on JDK 17 to 24)"), "no compatible JDK: " + choice);
        check(Builds.chooseJdk(project, "npm", null, installed, env26, userHome).problem() == null, "non-Gradle builds use JAVA_HOME");
    }

    static Path fakeJdk(Path home, String version) throws IOException {
        Files.createDirectories(home.resolve("bin"));
        Path java = home.resolve("bin/java");
        Files.writeString(java, "#!/bin/sh\n");
        Files.setPosixFilePermissions(java, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(home.resolve("release"), "IMPLEMENTOR=\"Arch\"\nJAVA_VERSION=\"" + version + "\"\n");
        return home;
    }

    // ── Settings and prompts ──────────────────────────────────────────────

    static void settings(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve("builds.json");
        check(Builds.readSettings(file).custom().isEmpty(), "missing file");
        Builds.Settings s = new Builds.Settings("deploy", null, List.of(Builds.custom("custom-pack", "Pack \"fast\"", "./pack.sh\t--fast")), List.of("./gradlew clean build", "echo \"hi\""));
        Files.writeString(file, Builds.settingsJson(s));
        Builds.Settings back = Builds.readSettings(file);
        check(back.equals(s), "settings round trip: " + back);
        Files.writeString(file, "{not json");
        check(Builds.readSettings(file).selected() == null, "damaged settings start fresh");
        Path a = Builds.settingsFile(dir, Path.of("/home/u/Projects/nilmod")), b = Builds.settingsFile(dir, Path.of("/home/u/old/nilmod"));
        check(a.getParent().equals(dir.resolve("builds")) && a.getFileName().toString().startsWith("nilmod-") && !a.equals(b)
                && a.equals(Builds.settingsFile(dir, Path.of("/home/u/Projects/nilmod/"))), "settings files are keyed by the project's path: " + a + " " + b);
    }

    static void agentNote(Path project) throws IOException {
        Files.createDirectories(project.resolve("gradle/wrapper"));
        Files.writeString(project.resolve("gradlew"), "#!/bin/sh\n");
        Files.writeString(project.resolve("build.gradle"), LOOM_SCRIPT);
        Files.writeString(project.resolve("gradle/wrapper/gradle-wrapper.properties"), "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.0.0-bin.zip\n");
        String note = Builds.agentNote(project);
        check(note.startsWith("Build: check your work with ") && note.contains("./gradlew build (Gradle 9.0.0)") && note.contains("(here: ./gradlew deploy)"), "agent note: " + note);
        check(Builds.agentNote(project.resolve("nothing-here")).isEmpty(), "no note without a build tool");
    }

    // ── Running ───────────────────────────────────────────────────────────

    static void runner(Path project) throws Exception {
        Files.createDirectories(project);
        LinkedBlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
        List<BuildRunner.Result> results = new ArrayList<>();
        Path state = project.resolve("state");
        BuildRunner runner = new BuildRunner(project, state, new BuildRunner.Host() {
            public void post(Runnable task) { ui.add(task); }
            public void finished(BuildRunner.Result result, BuildRunner.Run run) { results.add(result); }
        });
        check(runner.configs().isEmpty() && runner.selected() == null, "no configs in an empty folder");
        Builds.Config fail = runner.addCustom("Compile", "echo '> Task :compileJava'; echo \"$PWD/src/A.java:3: error: ';' expected\" >&2; echo 'BUILD FAILED'; exit 1");
        check(runner.selected().id().equals(fail.id()) && Files.exists(Builds.settingsFile(state, project)), "adding a custom command selects and saves it");
        check(runner.start(fail, null, "user") == null && runner.busy(), "started");
        check(runner.start(fail, null, "user") != null, "one build at a time");
        waitFor(ui, () -> results.size() == 1);
        BuildRunner.Result r = results.getFirst();
        check(!r.ok() && r.exit() == 1 && !r.stopped() && r.problems() == 1 && !runner.busy(), "failed result: " + r);
        Builds.Problem p = runner.problems().getFirst();
        check(p.path().equals("src/A.java") && p.line() == 3, "problem from the build: " + p);
        List<String> texts = runner.lines().stream().map(BuildRunner.Line::text).toList();
        check(texts.getFirst().startsWith("$ echo") && texts.contains("> Task :compileJava") && texts.contains("BUILD FAILED") && texts.getLast().startsWith("Failed with exit code 1"), "output: " + texts);
        check(runner.lines().stream().anyMatch(l -> l.err() && l.text().contains("error:")) && runner.lines().stream().noneMatch(l -> l.err() && l.text().startsWith("> Task")), "error lines are marked");
        check(texts.indexOf("> Task :compileJava") < texts.indexOf("BUILD FAILED"), "output keeps its order");
        long seq = runner.lines().getLast().seq();

        Builds.Config ok = runner.addCustom("Deploy", "printf 'one\\ntwo\\n'");
        check(runner.start(ok, null, "user") == null, "second build");
        waitFor(ui, () -> results.size() == 2);
        check(results.get(1).ok() && runner.problems().isEmpty() && runner.lines().getFirst().seq() > seq && runner.finishedCount() == 2, "a new build clears the output and keeps numbering: " + results.get(1));

        Builds.Config slow = runner.addCustom("Slow", "sh -c 'sleep 60' & wait");
        check(runner.start(slow, null, "user") == null, "slow build");
        Thread.sleep(300);
        long children = ProcessHandle.current().descendants().count();
        check(children >= 1, "the build has processes");
        runner.stop();
        waitFor(ui, () -> results.size() == 3);
        check(results.get(2).stopped() && !results.get(2).ok() && runner.lines().getLast().text().equals("Stopped."), "stopped: " + results.get(2));
        long deadline = System.currentTimeMillis() + 5000;
        while (ProcessHandle.current().descendants().anyMatch(h -> h.info().commandLine().orElse("").contains("sleep 60")) && System.currentTimeMillis() < deadline) Thread.sleep(50);
        check(ProcessHandle.current().descendants().noneMatch(h -> h.info().commandLine().orElse("").contains("sleep 60")), "stopping ends the whole process tree");

        runner.setAfterRun(ok.id());
        runner.removeCustom(ok.id());
        check(runner.afterRun() == null && runner.config(ok.id()) == null, "removing a command clears it from after-run");
        // One-off commands run like custom ones and are remembered, newest first, without duplicates.
        check(runner.runCommand("printf 'once\\n'", null, "phone") == null, "one-off command started");
        waitFor(ui, () -> results.size() == 4);
        check(results.get(3).ok() && results.get(3).config().equals("once") && runner.lines().stream().anyMatch(l -> l.text().equals("once")), "one-off result: " + results.get(3));
        check(runner.runCommand("true", null, "user") == null, "second one-off");
        waitFor(ui, () -> results.size() == 5);
        check(runner.runCommand("printf 'once\\n'", null, "user") == null, "repeat one-off");
        waitFor(ui, () -> results.size() == 6);
        check(runner.recent().equals(List.of("printf 'once\\n'", "true")), "recent commands: " + runner.recent());
        check(runner.runCommand("  ", null, "user") != null && runner.runCommand("a\nb", null, "user") != null, "blank and multi-line commands are refused");

        // Switching projects loads that project's configurations and settings; switching back restores them.
        Path other = project.resolve("other");
        Files.createDirectories(other);
        Files.writeString(other.resolve("package.json"), "{\"scripts\":{\"dev\":\"vite\"}}");
        runner.projectChanged(other);
        check(runner.configs().size() == 1 && runner.configs().getFirst().command().equals("npm run dev") && runner.recent().isEmpty(), "other project: " + runner.configs());
        runner.projectChanged(project);
        check(runner.recent().size() == 2 && runner.config(slow.id()) != null, "back to the first project");

        BuildRunner reloaded = new BuildRunner(project, state, new BuildRunner.Host() {
            public void post(Runnable task) { }
            public void finished(BuildRunner.Result result, BuildRunner.Run run) { }
        });
        check(reloaded.configs().size() == 2 && reloaded.selected().id().equals(slow.id()), "settings reload: " + reloaded.configs());

        // A failed test's bare file name resolves to its one source file.
        Files.createDirectories(project.resolve("src/test/java/net"));
        Files.writeString(project.resolve("src/test/java/net/NilTest.java"), "class NilTest {}");
        List<Builds.Problem> resolved = BuildRunner.resolveNames(List.of(new Builds.Problem("error", "NilTest.java", 25, 0, "Test failed")), project);
        check(resolved.getFirst().path().equals("src/test/java/net/NilTest.java"), "bare name resolved: " + resolved);
        check(BuildRunner.clean("[31mred[0m\tx").equals("red    x"), "ANSI and tabs cleaned");
    }

    /** Typed Gradle tasks and shortcuts in a project whose wrapper just prints what it was given. */
    static void gradleCommands(Path project) throws Exception {
        Files.createDirectories(project.resolve("gradle/wrapper"));
        Files.writeString(project.resolve("gradlew"), "#!/bin/sh\necho \"wrapper got: $*\"\n"); // not executable: Pointbridge runs it with sh
        Files.writeString(project.resolve("build.gradle"), "tasks.register('deploy', Copy) {}\n");
        Files.writeString(project.resolve("gradle/wrapper/gradle-wrapper.properties"), "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.0.0-bin.zip\n");
        LinkedBlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
        List<BuildRunner.Result> results = new ArrayList<>();
        BuildRunner.Host host = new BuildRunner.Host() {
            public void post(Runnable task) { ui.add(task); }
            public void finished(BuildRunner.Result result, BuildRunner.Run run) { results.add(result); }
        };
        Path state = project.resolve("state");
        BuildRunner runner = new BuildRunner(project, state, host);
        check("./gradlew".equals(runner.gradlePrefix()), "Gradle prefix");
        check(runner.runCommand("clean build --info -Pname=\"a b\"", null, "user") == null, "typed tasks started");
        waitFor(ui, () -> results.size() == 1);
        List<String> texts = runner.lines().stream().map(BuildRunner.Line::text).toList();
        check(texts.contains("wrapper got: clean build --info -Pname=a b --console=plain") && texts.getFirst().endsWith("./gradlew clean build --info -Pname=\"a b\""), "typed tasks ran through the wrapper: " + texts);
        check(runner.recent().getFirst().equals("./gradlew clean build --info -Pname=\"a b\""), "recent keeps the resolved command: " + runner.recent());

        Builds.Config dev = runner.addCustom("Dev client", "runClient --args=\"--username Dev\"");
        check(dev.source().equals("custom") && dev.kind().equals("gradle") && dev.command().equals("./gradlew runClient --args=\"--username Dev\"") && runner.selected().id().equals(dev.id()), "shortcut: " + dev);
        for (String[] bad : new String[][]{{"dev client", "build"}, {"", "build"}, {"Deploy", "build"}, {"Broken", "build -P\"x"}})
            try { runner.addCustom(bad[0], bad[1]); check(false, "refused: " + Arrays.toString(bad)); } catch (IllegalArgumentException expected) { }
        BuildRunner reloaded = new BuildRunner(project, state, host);
        Builds.Config back = reloaded.config(dev.id());
        check(back != null && back.kind().equals("gradle") && back.args().equals(List.of("runClient", "--args=--username Dev")), "shortcut reloads as a Gradle command: " + back);
        check(reloaded.start(back, null, "user") == null, "shortcut started");
        waitFor(ui, () -> results.size() == 2);
        check(reloaded.lines().stream().anyMatch(l -> l.text().equals("wrapper got: runClient --args=--username Dev --console=plain")), "shortcut ran: " + reloaded.lines());
        check(!reloaded.removeCustom("deploy") && reloaded.removeCustom(dev.id()) && reloaded.config(dev.id()) == null, "only shortcuts are removable");
    }

    // ── Phone API ─────────────────────────────────────────────────────────

    /** The build endpoints on the remote test rig, whose workspace uses the demo build configurations. */
    static void phoneApi(RemoteTests.Rig rig) throws Exception {
        BlockingQueue<String> events = new LinkedBlockingQueue<>();
        var stream = RemoteTests.HTTP.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(rig.base + "/v1/events")).header("Authorization", "Bearer " + RemoteTests.TOKEN).build(),
                java.net.http.HttpResponse.BodyHandlers.ofLines());
        Thread reader = Thread.ofVirtual().start(() -> {
            try { stream.body().forEach(events::add); } catch (RuntimeException ignored) { /* closed at the end */ }
        });
        check(RemoteTests.waitFor(events, "event: state") != null, "event stream opened");

        Map<String, Object> state = rig.json(rig.get("/v1/state"));
        check("gradle".equals(Json.str(state, "build", "tool")) && Json.list(state, "build", "configs").size() == 3 && Json.at(state, "build", "running") == null
                && Json.at(state, "build", "last") == null, "snapshot build object: " + Json.at(state, "build"));
        check(rig.post("/v1/build/run", "{}").statusCode() == 400 && rig.post("/v1/build/run", "{\"config\":\"build\",\"command\":\"true\"}").statusCode() == 400, "config or command, not both or neither");
        check(Boolean.FALSE.equals(Json.at(rig.json(rig.post("/v1/build/run", "{\"config\":\"nope\"}")), "ok")), "unknown configuration refused");

        // The failing demo build: output lines as build events, then done, then problems.
        check(Boolean.TRUE.equals(Json.at(rig.json(rig.post("/v1/build/run", "{\"config\":\"build\"}")), "ok")), "build started");
        Map<String, Object> busy = rig.json(rig.post("/v1/build/run", "{\"config\":\"deploy\"}"));
        check(Boolean.FALSE.equals(Json.at(busy, "ok")) && String.valueOf(Json.at(busy, "error")).contains("still building"), "one build at a time: " + busy);
        String done = null;
        boolean sawLines = false;
        long until = System.currentTimeMillis() + 20_000;
        while (done == null && System.currentTimeMillis() < until) {
            String line = events.poll(500, TimeUnit.MILLISECONDS);
            if (line == null || !line.startsWith("data: ")) continue;
            if (line.contains("\"lines\":[") && line.contains("> Task :compileJava")) sawLines = true;
            if (line.startsWith("data: {\"done\":")) done = line;
        }
        check(sawLines && done != null && done.contains("\"config\":\"build\"") && done.contains("\"ok\":false") && done.contains("\"exit\":1") && done.contains("\"problems\":3"), "build events: lines " + sawLines + ", done " + done);
        Map<String, Object> problems = rig.json(rig.get("/v1/build/problems"));
        check(Json.list(problems, "problems").size() == 3 && "src/main/java/net/nil/NilMod.java".equals(Json.str(problems, "problems", 0, "path")) && Json.num(problems, "problems", 0, "line") == 42
                && Json.at(problems, "problems", 2, "path") == null, "problems: " + problems);
        Map<String, Object> output = rig.json(rig.get("/v1/build/output?limit=3"));
        check(Json.list(output, "lines").size() == 3 && Json.str(output, "lines", 2, "text").startsWith("Failed with exit code 1") && Boolean.TRUE.equals(Json.at(output, "lines", 2, "err")), "output tail: " + output);
        state = rig.json(rig.get("/v1/state"));
        check(Boolean.FALSE.equals(Json.at(state, "build", "last", "ok")) && Json.num(state, "build", "last", "problems") == 3, "snapshot last build");

        check(rig.post("/v1/build/fix", "{}").statusCode() == 404 && rig.sent.isEmpty(), "there is no fix request: nothing is sent to chats");

        // Shortcuts: saved per project, listed as custom, resolved like typed commands, removable; detected ones aren't.
        check(Boolean.TRUE.equals(Json.at(state, "build", "configs", 0, "custom")) == false && "./gradlew".equals(Json.str(state, "build", "prefix")), "snapshot custom and prefix: " + Json.at(state, "build"));
        Map<String, Object> added = rig.json(rig.post("/v1/build/config/add", "{\"name\":\"Dev client\",\"command\":\"runClient --args=\\\"--username Dev\\\"\"}"));
        String shortcut = Json.str(added, "data", "id");
        check(Boolean.TRUE.equals(Json.at(added, "ok")) && shortcut != null, "shortcut added: " + added);
        state = rig.json(rig.get("/v1/state"));
        List<Object> configs = Json.list(state, "build", "configs");
        Object last = configs.getLast();
        check(configs.size() == 4 && shortcut.equals(Json.str(last, "id")) && Boolean.TRUE.equals(Json.at(last, "custom")) && "./gradlew runClient --args=\"--username Dev\"".equals(Json.str(last, "command")), "shortcut in the snapshot: " + last);
        Map<String, Object> dupe = rig.json(rig.post("/v1/build/config/add", "{\"name\":\"dev CLIENT\",\"command\":\"build\"}"));
        check(Boolean.FALSE.equals(Json.at(dupe, "ok")) && String.valueOf(Json.at(dupe, "error")).contains("already"), "a taken name is refused: " + dupe);
        check(rig.post("/v1/build/config/add", "{\"name\":\" \",\"command\":\"build\"}").statusCode() == 400, "a blank name is refused");
        check(Boolean.FALSE.equals(Json.at(rig.json(rig.post("/v1/build/config/add", "{\"name\":\"Quote\",\"command\":\"build -P\\\"x\"}")), "ok")), "an unclosed quote is refused");
        check(Boolean.FALSE.equals(Json.at(rig.json(rig.post("/v1/build/config/remove", "{\"id\":\"deploy\"}")), "ok")), "detected configurations can't be removed");
        check(Boolean.TRUE.equals(Json.at(rig.json(rig.post("/v1/build/config/remove", "{\"id\":\"" + shortcut + "\"}")), "ok")) && Json.list(rig.json(rig.get("/v1/state")), "build", "configs").size() == 3, "shortcut removed");
        check(Boolean.FALSE.equals(Json.at(rig.json(rig.post("/v1/build/config/remove", "{\"id\":\"" + shortcut + "\"}")), "ok")), "removing twice is refused");

        // A one-off command, then stopping a long one.
        check(Boolean.TRUE.equals(Json.at(rig.json(rig.post("/v1/build/run", "{\"command\":\"printf 'from the phone\\\\n'\"}")), "ok")), "one-off command started");
        until = System.currentTimeMillis() + 10_000;
        while (!rig.get("/v1/state").body().contains("\"last\":{\"config\":\"once\"") && System.currentTimeMillis() < until) Thread.sleep(50);
        check(rig.get("/v1/build/output").body().contains("\"text\":\"from the phone\""), "one-off output");
        check(rig.ui(() -> rig.app.builds.recent()).contains("printf 'from the phone\\n'"), "one-off remembered as it ran");
        check(Boolean.TRUE.equals(Json.at(rig.json(rig.post("/v1/build/run", "{\"config\":\"runClient\"}")), "ok")), "long build started");
        until = System.currentTimeMillis() + 5000;
        while (!rig.get("/v1/state").body().contains("\"running\":{\"config\":\"runClient\"") && System.currentTimeMillis() < until) Thread.sleep(20);
        check(Boolean.TRUE.equals(Json.at(rig.json(rig.post("/v1/build/stop", "{}")), "ok")), "stop accepted");
        until = System.currentTimeMillis() + 10_000;
        while (!rig.get("/v1/state").body().contains("\"last\":{\"config\":\"runClient\"") && System.currentTimeMillis() < until) Thread.sleep(50);
        check(rig.get("/v1/state").body().contains("\"last\":{\"config\":\"runClient\",\"name\":\"Run client\",\"ok\":false"), "stopped build is the last one");

        // Building after a team run posts the result into the main bubble's chat.
        rig.ui(() -> { rig.app.builds.setAfterRun("deploy"); rig.app.buildAfterRun(); return null; });
        until = System.currentTimeMillis() + 10_000;
        String report = null;
        while (report == null && System.currentTimeMillis() < until) {
            report = rig.ui(() -> {
                var thread = rig.app.conversations.threads.get(Conversations.bubbleKey(rig.app.layout.root().id));
                return thread == null ? null : thread.messages.stream().filter(m -> m.kind() == Conversations.Kind.REPORT && m.text().startsWith("Build “Deploy”")).map(Conversations.Message::text).findFirst().orElse(null);
            });
            Thread.sleep(50);
        }
        check(report != null && report.startsWith("Build “Deploy” passed after the run"), "after-run report: " + report);
        reader.interrupt();
    }

    static void waitFor(LinkedBlockingQueue<Runnable> ui, java.util.function.BooleanSupplier done) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) throw new AssertionError("timed out waiting for the build");
            Runnable task = ui.poll(100, TimeUnit.MILLISECONDS);
            if (task != null) task.run();
        }
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
