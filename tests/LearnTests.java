import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Java course (REMOTE.md, Learn): every content file parses and fits the shapes, every reference solution and
 * alternative passes its hidden checks while every starter compiles and fails at least one, the runner's limits and
 * diagnostics, AI hints and reviews with a stand-in opencode (acceptance rules, parsing, retry), progress, and the
 * endpoints. {@code -Dlearn.only=prefix} runs only exercises whose id starts with prefix and skips the rest (authoring).
 */
public class LearnTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        String only = System.getProperty("learn.only", "");
        Path root = Assets.root().resolve("learn/java");
        Learn.Course course = Learn.load(root);
        content(course, only.isEmpty() && !Boolean.getBoolean("learn.partial"));
        coverage(course, root);
        exercises(course, only);
        if (!only.isEmpty()) {
            System.out.println("PASS (exercises starting with \"" + only + "\" only)");
            return;
        }
        parsing();
        runner(course);
        ai(course);
        progress(course);
        endpoints();
        System.out.println("PASS: course content and shapes, " + course.exercises().size() + " exercises (solutions and alternatives pass, starters compile and fail), "
                + "runner limits and diagnostics, playground, AI hints and reviews (acceptance, parsing, retry), progress and streaks, endpoints");
    }

    // ── Content ───────────────────────────────────────────────────────────

    static void content(Learn.Course course, boolean counts) {
        if (counts) {
            check(course.units().size() >= 10 && course.units().size() <= 12, "10 to 12 units: " + course.units().size());
            check(course.lessons().size() >= 45 && course.lessons().size() <= 60, "45 to 60 lessons: " + course.lessons().size());
            check(course.exercises().size() >= 80, "at least 80 exercises: " + course.exercises().size());
            check(course.placement().size() >= 20 && course.placement().size() <= 30, "20 to 30 placement questions: " + course.placement().size());
            Set<String> placed = new LinkedHashSet<>();
            course.placement().forEach(q -> placed.add(q.unit()));
            for (Learn.Unit u : course.units()) check(placed.contains(u.id()), "placement covers unit " + u.id());
        }
        Map<String, Object> courseJson = Json.object(Json.write(new Learn(Assets.root().resolve("learn/java"), () -> Path.of("/nonexistent")).courseJson()));
        check(courseJson != null && Json.str(courseJson, "version").length() == 16 && Json.list(courseJson, "units").size() == course.units().size(), "course JSON round-trips");
        Learn learn = new Learn(Assets.root().resolve("learn/java"), () -> Path.of("/nonexistent"));
        Pattern checkCall = Pattern.compile("Harness\\.check\\(\"([^\"]+)\"");
        int quizzes = 0;
        for (Learn.Lesson l : course.lessons().values()) {
            Map<String, Object> json = Json.object(Json.write(learn.lessonJson(l.id())));
            check(json != null && !Json.list(json, "blocks").isEmpty(), "lesson JSON " + l.id());
            for (Object b : Json.list(json, "blocks")) {
                String type = Json.str(b, "type");
                check(Set.of("text", "code", "note", "quiz").contains(type), "block type in " + l.id() + ": " + type);
                if (type.equals("quiz")) quizzes++;
                if (type.equals("code")) check(!Json.str(b, "code").isBlank(), "code block not empty in " + l.id());
            }
        }
        check(quizzes >= course.lessons().size(), "about a quiz per lesson: " + quizzes + " for " + course.lessons().size() + " lessons");
        for (Learn.Exercise e : course.exercises().values()) {
            Map<String, Object> json = Json.object(Json.write(learn.exerciseJson(e.id())));
            check(json != null && !Json.list(json, "files").isEmpty() && Json.list(json, "hints").size() >= 2, "exercise JSON " + e.id());
            check(!Json.write(json).contains("Harness."), "hidden checks never reach the phone: " + e.id());
            List<String> names = new ArrayList<>();
            Matcher m = checkCall.matcher(e.checkCode());
            while (m.find()) names.add(m.group(1));
            List<String> declared = e.checks().stream().map(Learn.CheckInfo::name).toList();
            check(names.equals(declared), e.id() + ": Check.java runs " + names + " but exercise.md declares " + declared);
            check(e.checkCode().contains("Harness.finish()"), e.id() + ": Check.java ends with Harness.finish()");
            for (Learn.Source s : e.files()) check(!s.code().strip().startsWith("package "), e.id() + ": " + s.name() + " has no package line");
            check(course.unitOf(e.lesson()) != null, e.id() + " belongs to a unit");
            for (Object c : Json.list(json, "checks")) check(Learn.CATEGORIES.contains(Json.str(c, "category")), e.id() + ": checks carry a category");
        }
        long format = course.exercises().values().stream().flatMap(e -> e.checks().stream()).filter(c -> c.category().equals("format")).count();
        long structure = course.exercises().values().stream().flatMap(e -> e.checks().stream()).filter(c -> c.category().equals("structure")).count();
        long behavior = course.exercises().values().stream().flatMap(e -> e.checks().stream()).filter(c -> c.category().equals("behavior")).count();
        if (counts) check(format >= 5 && structure >= 5 && behavior > 4 * (format + structure), "mostly behavior checks, some format and structure: " + behavior + "/" + format + "/" + structure);
    }

    // ── Coverage: nothing is used before a lesson has shown it ────────────

    /**
     * concepts.json names every idea the course teaches and the lesson that teaches it (its {@code mention} must appear in that
     * lesson). Lessons list what they teach ({@code teaches:}) and exercises what they need ({@code needs:}); a need must be
     * taught in the exercise's lesson or earlier, and every concept a reference solution visibly uses ({@code detect}) must be
     * listed. Every JDK method or constant a reference solution calls must be shown in its lesson or an earlier one, and each
     * lesson starts with a warm-up of at most 6 minutes.
     */
    static void coverage(Learn.Course course, Path root) throws Exception {
        Map<String, Object> json = Json.object(Files.readString(root.resolve("concepts.json")));
        check(json != null, "concepts.json parses");
        List<String> order = new ArrayList<>();
        for (Learn.Unit u : course.units()) order.addAll(u.lessons());
        Map<String, String> lessonText = new java.util.HashMap<>();
        Map<String, Map<String, String>> lessonFields = new java.util.HashMap<>();
        for (String id : order) {
            var fm = frontMatter(Files.readString(root.resolve("lessons").resolve(id + ".md")));
            lessonFields.put(id, fm.getKey());
            lessonText.put(id, fm.getValue());
        }
        Map<String, Map<String, Object>> concepts = new java.util.LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (Object o : Json.list(json, "concepts")) {
            @SuppressWarnings("unchecked") Map<String, Object> c = (Map<String, Object>) o;
            String id = Json.str(c, "id"), lesson = Json.str(c, "lesson");
            if (concepts.put(id, c) != null) problems.add("concept " + id + " is listed twice");
            if (!order.contains(lesson)) problems.add("concept " + id + " names an unknown lesson " + lesson);
            else if (!Pattern.compile(Json.str(c, "mention"), Pattern.MULTILINE).matcher(lessonText.get(lesson)).find())
                problems.add("concept " + id + ": lesson " + lesson + " doesn't show it (no match for " + Json.str(c, "mention") + ")");
        }
        for (String id : order) {
            List<String> teaches = listField(lessonFields.get(id), "teaches");
            List<String> expected = concepts.values().stream().filter(c -> id.equals(Json.str(c, "lesson"))).map(c -> Json.str(c, "id")).sorted().toList();
            if (!teaches.stream().sorted().toList().equals(expected)) problems.add("lesson " + id + " says it teaches " + teaches + " but concepts.json has " + expected);
        }
        for (int i = 0; i < order.size(); i++) {
            String lessonId = order.get(i);
            StringBuilder shown = new StringBuilder();
            for (int j = 0; j <= i; j++) shown.append(lessonText.get(order.get(j))).append('\n');
            List<String> exercises = course.lessons().get(lessonId).exercises();
            for (int k = 0; k < exercises.size(); k++) {
                Learn.Exercise e = course.exercises().get(exercises.get(k));
                if (k == 0 && e.minutes() > 6) problems.add(e.id() + ": the first exercise of " + lessonId + " should be a warm-up of at most 6 minutes, not " + e.minutes());
                List<String> needs = listField(frontMatter(Files.readString(root.resolve("exercises").resolve(e.id()).resolve("exercise.md"))).getKey(), "needs");
                String solution = strip(e.solution().stream().map(Learn.Source::code).reduce("", (a, b) -> a + "\n" + b));
                String given = strip(e.files().stream().filter(s -> !s.editable()).map(Learn.Source::code).reduce("", (a, b) -> a + "\n" + b));
                for (String n : needs) {
                    Map<String, Object> c = concepts.get(n);
                    if (c == null) problems.add(e.id() + " needs an unknown concept " + n);
                    else if (order.indexOf(Json.str(c, "lesson")) > i) problems.add(e.id() + " (" + lessonId + ") needs " + n + ", which is only taught later in " + Json.str(c, "lesson"));
                }
                for (Map<String, Object> c : concepts.values()) {
                    String detect = Json.str(c, "detect");
                    if (detect != null && Pattern.compile(detect).matcher(solution).find() && !needs.contains(Json.str(c, "id")))
                        problems.add(e.id() + ": the solution uses " + Json.str(c, "id") + " but needs: doesn't list it");
                }
                for (String token : apiTokens(solution, given))
                    if (!mentioned(token, shown.toString())) problems.add(e.id() + " (" + lessonId + "): " + token + " is used before any lesson shows it");
            }
        }
        if (!problems.isEmpty()) throw new AssertionError(problems.size() + " coverage problem(s):\n" + String.join("\n", problems));
    }

    static Map.Entry<Map<String, String>, String> frontMatter(String text) {
        List<String> lines = text.lines().toList();
        Map<String, String> fields = new java.util.LinkedHashMap<>();
        int i = 1;
        for (; i < lines.size() && !lines.get(i).strip().equals("---"); i++) {
            int colon = lines.get(i).indexOf(':');
            fields.put(lines.get(i).substring(0, colon).strip(), lines.get(i).substring(colon + 1).strip());
        }
        return Map.entry(fields, String.join("\n", lines.subList(i + 1, lines.size())));
    }

    static List<String> listField(Map<String, String> fields, String key) {
        List<String> out = new ArrayList<>();
        for (String s : fields.getOrDefault(key, "").split(",")) if (!s.isBlank()) out.add(s.strip());
        return out;
    }

    /** Solution code without text blocks, comments, string and char contents or imports, with main written as markers. */
    static String strip(String src) {
        src = src.replaceAll("(?s)\"\"\".*?\"\"\"", "\"\"");
        src = src.replaceAll("//[^\n]*", "");
        src = src.replaceAll("(?s)/\\*.*?\\*/", "");
        src = src.replaceAll("\"(\\\\.|[^\"\\\\\n])*\"", "\"\"");
        src = src.replaceAll("'(\\\\.|[^'\\\\])'", "'c'");
        src = src.replaceAll("(?m)^\\s*import\\s+[^;]+;", "");
        src = src.replaceAll("public\\s+static\\s+void\\s+main\\s*\\(\\s*String\\s*\\[\\]\\s*\\w+\\s*\\)", "MAIN_METHOD()");
        return src.replaceAll("public\\s+class\\s+Main\\b", "MAIN_CLASS");
    }

    /** JDK calls in the code: {@code Type.member} for types the exercise doesn't declare, and {@code .method} for methods it doesn't. */
    static Set<String> apiTokens(String code, String given) {
        String all = code + "\n" + given;
        Set<String> types = new LinkedHashSet<>(), methods = new LinkedHashSet<>(), tokens = new java.util.TreeSet<>();
        Matcher m = Pattern.compile("\\b(?:class|record|enum|interface)\\s+(\\w+)").matcher(all);
        while (m.find()) types.add(m.group(1));
        m = Pattern.compile("(?:^|\\n)\\s*(?:@\\w+\\s+)*(?:(?:public|private|protected|static|final|abstract|default|synchronized|native)\\s+)*(?:<[^>]+>\\s+)?[\\w<>\\[\\],.? ]+?\\s+(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws[^{;]*)?\\{").matcher(all);
        while (m.find()) methods.add(m.group(1));
        m = Pattern.compile("(?:^|\\n)\\s*(?:(?:public|private|protected|static|abstract|default)\\s+)*[\\w<>\\[\\],.? ]+\\s+(\\w+)\\s*\\([^;{)]*\\)\\s*;").matcher(all);
        while (m.find()) methods.add(m.group(1));
        m = Pattern.compile("\\brecord\\s+\\w+\\s*(?:<[^>]*>)?\\s*\\(([^)]*)\\)").matcher(all);
        while (m.find()) for (String part : m.group(1).split(",")) {
            String[] words = part.strip().split("\\s+");
            if (!words[words.length - 1].isEmpty()) methods.add(words[words.length - 1]);
        }
        m = Pattern.compile("\\b([A-Z]\\w*)\\.([a-zA-Z_]\\w*)").matcher(code);
        while (m.find()) if (!types.contains(m.group(1)) && !m.group(1).equals("Main")) tokens.add(m.group(1) + "." + m.group(2));
        m = Pattern.compile("([\\w)\\]>\"'])\\s*\\.\\s*([a-z]\\w*)\\s*\\(").matcher(code);
        Pattern trailingType = Pattern.compile("\\b([A-Z]\\w*)$");
        while (m.find()) {
            Matcher t = trailingType.matcher(code.substring(0, m.start() + 1));
            if (t.find() && !types.contains(t.group(1)) && !m.group(1).equals(")")) continue;
            if (!methods.contains(m.group(2))) tokens.add("." + m.group(2));
        }
        return tokens;
    }

    static boolean mentioned(String token, String text) {
        if (!token.startsWith(".")) return text.contains(token);
        String n = Pattern.quote(token.substring(1));
        return Pattern.compile("\\." + n + "\\b|\\b" + n + "\\(|`" + n + "`").matcher(text).find();
    }

    // ── Exercises: solutions pass, starters fail ──────────────────────────

    static void exercises(Learn.Course course, String only) throws Exception {
        List<Learn.Exercise> selected = course.exercises().values().stream().filter(e -> e.id().startsWith(only)).toList();
        check(!selected.isEmpty(), "exercises selected by \"" + only + "\"");
        ConcurrentLinkedQueue<String> problems = new ConcurrentLinkedQueue<>();
        AtomicInteger alternatives = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> futures = new ArrayList<>();
        for (Learn.Exercise e : selected) {
            futures.add(pool.submit(() -> {
                try {
                    Learn.RunResult solution = Learn.run(course, e, e.solution());
                    if (!solution.passed()) problems.add(e.id() + ": the reference solution fails: " + describe(solution));
                    Learn.RunResult starter = Learn.run(course, e, e.files().stream().filter(Learn.Source::editable).toList());
                    if (!starter.compiled()) problems.add(e.id() + ": the starter doesn't compile: " + starter.diagnostics());
                    else if (starter.passed()) problems.add(e.id() + ": the starter already passes every check");
                    for (List<Learn.Source> alt : e.alternatives()) {
                        alternatives.incrementAndGet();
                        Learn.RunResult r = Learn.run(course, e, alt);
                        if (!r.passed()) problems.add(e.id() + ": an alternative solution fails: " + describe(r));
                    }
                } catch (Exception ex) {
                    problems.add(e.id() + ": " + ex);
                }
            }));
        }
        for (Future<?> f : futures) f.get();
        pool.shutdown();
        if (!problems.isEmpty()) throw new AssertionError(problems.size() + " exercise problem(s):\n" + String.join("\n", problems));
        if (only.isEmpty() && !Boolean.getBoolean("learn.partial")) check(alternatives.get() >= 12, "alternative correct solutions for a sample of exercises: " + alternatives.get());
    }

    static String describe(Learn.RunResult r) {
        StringBuilder b = new StringBuilder();
        if (!r.compiled()) b.append("doesn't compile ").append(r.diagnostics());
        for (Learn.CheckResult c : r.checks()) if (!c.passed()) b.append("\n    [").append(c.name()).append("] ").append(c.message());
        if (r.timedOut()) b.append(" (timed out)");
        if (!r.stderr().isBlank()) b.append("\n    stderr: ").append(r.stderr().strip());
        return b.toString();
    }

    // ── Parsing ───────────────────────────────────────────────────────────

    static void parsing() {
        String javac = """
                /tmp/x/src/Main.java:3: error: ';' expected
                        int x = 3
                                 ^
                /tmp/x/src/Main.java:7: error: cannot find symbol
                        foo(x);
                        ^
                  symbol:   method foo(int)
                  location: class Main
                /tmp/x/hidden/Check.java:4: error: cannot find symbol
                        Harness.expect("a", 1, Main.clamp(1, 2, 3));
                                                   ^
                  symbol:   method clamp(int,int,int)
                  location: class Main
                3 errors
                """;
        List<Learn.Diagnostic> ds = Learn.parseJavac(javac);
        check(ds.size() == 3, "three diagnostics: " + ds);
        check(ds.get(0).file().equals("Main.java") && ds.get(0).line() == 3 && ds.get(0).col() == 18 && ds.get(0).severity().equals("error") && ds.get(0).message().equals("';' expected"), "file, line, col, message: " + ds.get(0));
        check(ds.get(1).message().contains("symbol: method foo(int)") && ds.get(1).message().contains("location: class Main"), "details kept: " + ds.get(1));
        String problem = Learn.structureProblem(List.of(ds.get(2)));
        check(problem.contains("need a method clamp(int,int,int) in Main"), "missing method in words: " + problem);

        check(Learn.parseVerdict("{\"verdict\":\"correct\",\"summary\":\"s\",\"feedback\":\"f\",\"failedChecksAreApproachOnly\":true}").approachOnly(), "plain JSON");
        Learn.Verdict fenced = Learn.parseVerdict("Sure! Here's my review:\n```json\n{\"verdict\": \"Incorrect\", \"summary\": \"Off by one {x}\", \"feedback\": \"The loop stops early.\"}\n```\nHope it helps.");
        check(fenced != null && fenced.verdict().equals("incorrect") && fenced.summary().equals("Off by one {x}") && !fenced.approachOnly(), "fenced with prose and braces in strings: " + fenced);
        check(Learn.parseVerdict("{\"verdict\":\"maybe\",\"summary\":\"s\",\"feedback\":\"f\"}") == null, "unknown verdict refused");
        check(Learn.parseVerdict("no json here") == null && Learn.parseVerdict(null) == null, "no JSON is null");
    }

    // ── Runner ────────────────────────────────────────────────────────────

    static Learn.Exercise synthetic(String id, String check, String... checkNames) {
        List<Learn.CheckInfo> checks = new ArrayList<>();
        for (String n : checkNames) checks.add(new Learn.CheckInfo(n, n, "behavior"));
        return new Learn.Exercise(id, id, "basics-types", 5, "Task", List.of(new Learn.Source("Main.java", "public class Main {}", true)), checks,
                List.of("a", "b"), "e", List.of(), check, List.of());
    }

    static List<Learn.Source> main(String code) { return List.of(new Learn.Source("Main.java", code, true)); }

    static void runner(Learn.Course course) throws Exception {
        String twoChecks = """
                public class Check {
                    public static void main(String[] args) {
                        Harness.check("first", () -> Harness.expect("value()", 42, Main.value()));
                        Harness.check("second", () -> Harness.expect("twice()", 84, Main.twice()));
                        Harness.finish();
                    }
                }
                """;
        Learn.Exercise ex = synthetic("synthetic", twoChecks, "first", "second");

        long started = System.nanoTime();
        Learn.RunResult loop = Learn.run(course, ex, main("public class Main { static int value() { while (true) { } } static int twice() { return 84; } }"));
        long seconds = (System.nanoTime() - started) / 1_000_000_000;
        check(loop.timedOut() && !loop.passed() && seconds < 20, "an endless loop is stopped at 10 s: " + seconds + " s");
        check(loop.checks().get(0).message().startsWith("Stopped after 10 s") && loop.checks().get(1).message().contains("earlier check"), "the stuck check is named: " + loop.checks());

        Learn.RunResult memory = Learn.run(course, ex, main("""
                import java.util.*;
                public class Main {
                    static int value() { List<long[]> hog = new ArrayList<>(); while (true) hog.add(new long[10_000_000]); }
                    static int twice() { return 84; }
                }
                """));
        check(!memory.passed() && !memory.timedOut() && memory.checks().get(0).message().contains("memory") && memory.checks().get(1).passed(), "a huge allocation fails its check, not Pointbridge: " + describe(memory));

        Learn.RunResult thrown = Learn.run(course, ex, main("public class Main {\n static int value() {\n  return 1 / (value2() - 2);\n }\n static int value2() { return 2; }\n static int twice() { return 84; } }"));
        Learn.CheckResult first = thrown.checks().get(0);
        check(!first.passed() && first.error() && first.message().startsWith("Your code threw ArithmeticException: / by zero (Main.java:3)") && thrown.crashed(), "exceptions name the student's line: " + first);

        Learn.RunResult exit = Learn.run(course, ex, main("public class Main { static int value() { System.exit(3); return 0; } static int twice() { return 84; } }"));
        check(exit.crashed() && !exit.passed() && exit.checks().get(1).error() && exit.checks().get(0).message().contains("System.exit"), "System.exit ends the run cleanly: " + exit.checks());

        Learn.RunResult broken = Learn.run(course, ex, main("public class Main {\n  static int value() {\n    return 42\n  }\n}"));
        check(!broken.compiled() && !broken.diagnostics().isEmpty() && broken.diagnostics().getFirst().file().equals("Main.java")
                && broken.diagnostics().getFirst().line() == 3 && broken.diagnostics().getFirst().col() > 0, "compile errors carry file, line and col: " + broken.diagnostics());
        check(broken.checks().stream().allMatch(c -> !c.passed() && c.message().contains("doesn't compile")), "no checks run without compiling");

        Learn.RunResult missing = Learn.run(course, ex, main("public class Main { static int value() { return 42; } }"));
        check(missing.compiled() && !missing.passed() && missing.checks().getFirst().message().contains("need a method twice()"), "a missing method is explained: " + missing.checks());
        check(missing.diagnostics().stream().noneMatch(d -> d.file().equals("Check.java")), "hidden files never appear in diagnostics");

        Learn.RunResult good = Learn.run(course, ex, main("public class Main { static int value() { return 42; } static int twice() { System.out.println(\"hi\"); return 84; } }"));
        check(good.passed() && good.stdout().contains("hi") && good.ms() > 0, "a correct attempt passes with its output: " + describe(good));

        Learn.PlaygroundResult hello = Learn.playground(main("""
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        String name = new Scanner(System.in).nextLine();
                        System.out.println("Hello, " + name);
                        System.exit(2);
                    }
                }
                """), "Steve\n");
        check(hello.compiled() && hello.stdout().equals("Hello, Steve\n") && hello.exitCode() == 2 && !hello.timedOut(), "playground reads stdin and reports the exit code: " + hello);
        Learn.PlaygroundResult noMain = Learn.playground(List.of(new Learn.Source("Tool.java", "public class Tool {}", true)), "");
        check(!noMain.compiled() && noMain.diagnostics().getFirst().message().contains("class named Main"), "playground needs Main: " + noMain.diagnostics());
        Learn.PlaygroundResult bad = Learn.playground(main("public class Main { void x() { int y = \"s\"; } }"), "");
        check(!bad.compiled() && bad.diagnostics().getFirst().message().startsWith("incompatible types"), "playground compile errors: " + bad.diagnostics());

        try {
            Learn.files(List.of(Map.of("name", "Check.java", "code", "")));
            throw new AssertionError("Check.java accepted");
        } catch (Learn.Refused expected) {
            check(expected.getMessage().contains("Check.java"), "hidden names are refused");
        }
        try {
            Learn.files(List.of(Map.of("name", "../evil.java", "code", "")));
            throw new AssertionError("path accepted");
        } catch (Learn.Refused expected) {
            // good
        }
    }

    // ── AI ────────────────────────────────────────────────────────────────

    /** A stand-in opencode: saves its prompt, arguments and environment, and answers reply-N.txt (or reply.txt) as a text event. */
    static Path fakeOpencode(Path dir) throws Exception {
        Path fake = dir.resolve("fake-opencode.sh");
        Files.writeString(fake, """
                #!/bin/sh
                d="$(dirname "$0")"
                n=$(cat "$d/calls" 2>/dev/null || echo 0); n=$((n+1)); echo $n > "$d/calls"
                cat > "$d/prompt-$n.txt"
                printf '%s\\n' "$@" > "$d/args-$n.txt"
                printf '%s' "$OPENCODE_CONFIG_CONTENT" > "$d/config-$n.txt"
                pwd > "$d/pwd-$n.txt"
                f="$d/reply-$n.txt"; [ -f "$f" ] || f="$d/reply.txt"
                echo '{"type":"step_start"}'
                python3 -c 'import json,sys; print(json.dumps({"type":"text","part":{"text":open(sys.argv[1]).read()}}))' "$f"
                """);
        fake.toFile().setExecutable(true);
        return fake;
    }

    static void ai(Learn.Course course) throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-learn-ai-");
        Path progress = dir.resolve("progress");
        try {
            Learn learn = new Learn(Assets.root().resolve("learn/java"), () -> progress, fakeOpencode(dir).toString());
            Learn.Exercise clamp = course.exercises().get("basics-clamp");
            List<Learn.Source> clampSolution = clamp.solution();

            Files.writeString(dir.resolve("reply.txt"), "Look at what your method returns when `value` is above `max`.");
            String hint = learn.hint("basics-clamp", clamp.files(), Map.of("passed", false));
            check(hint.equals("Look at what your method returns when `value` is above `max`."), "hint text comes back: " + hint);
            String prompt = Files.readString(dir.resolve("prompt-1.txt"));
            check(prompt.contains("Clamp a value") && prompt.contains("static int clamp") && prompt.contains("Do not write the solution"), "the hint prompt has the task and the student's code");
            check(!prompt.contains("Math.max(min, Math.min(max, value))") || clamp.files().getFirst().code().contains("Math.max"), "hints don't see the reference solution");
            List<String> args = Files.readAllLines(dir.resolve("args-1.txt"));
            check(args.contains("opencode/big-pickle") && args.contains("--format"), "Big Pickle for hints: " + args);
            Map<String, Object> config = Json.object(Files.readString(dir.resolve("config-1.txt")));
            check(Boolean.FALSE.equals(config.get("snapshot")) && "deny".equals(Json.str(config, "permission", "edit")) && "deny".equals(Json.str(config, "permission", "bash")), "snapshots off, no edits or shell: " + config);
            Path pwd = Path.of(Files.readString(dir.resolve("pwd-1.txt")).strip());
            check(!Files.exists(pwd), "the scratch folder is deleted afterwards");
            check(List.of(hint).equals(Json.list(learn.progress(), "exercises", "basics-clamp", "hints", "ai")), "an AI hint is kept with the exercise: " + Json.at(learn.progress(), "exercises", "basics-clamp"));

            // A passing run: the review is feedback only, status stays via checks.
            Files.writeString(dir.resolve("reply.txt"), "{\"verdict\":\"incorrect\",\"summary\":\"Hmm\",\"feedback\":\"Consider Math.clamp.\",\"failedChecksAreApproachOnly\":false}");
            Learn.Review passing = learn.verify("basics-clamp", clampSolution, false);
            check(passing.accepted() && "checks".equals(passing.via()) && passing.run().passed(), "a passing run stays passed via checks: " + passing);
            Map<?, ?> entry = (Map<?, ?>) ((Map<?, ?>) learn.progress().get("exercises")).get("basics-clamp");
            check(Json.bool(entry, "passed") && "checks".equals(Json.str(entry, "via")) && "Consider Math.clamp.".equals(Json.str(entry, "feedback")), "feedback saved without changing status: " + entry);
            String verifyPrompt = Files.readString(dir.resolve("prompt-2.txt"));
            check(verifyPrompt.contains("Reference solution") && verifyPrompt.contains("Check results") && verifyPrompt.contains("inside the range [behavior]: PASS"), "the review sees the reference, the code and the checks");

            // A layout-only failure (format check) the model calls correct: accepted via AI.
            String commas = "public class Main { static String formatCoords(double x, double y, double z) { return \"X: %.1f, Y: %.1f, Z: %.1f\".formatted(x, y, z); } }";
            Learn.RunResult formatted = Learn.run(course, course.exercises().get("basics-coords"), main(commas));
            check(formatted.compiled() && !formatted.passed() && !formatted.crashed(), "commas fail the exact-layout check");
            check(formatted.checks().stream().filter(c -> !c.passed()).allMatch(c -> c.category().equals("format")) && formatted.checks().getFirst().passed(), "only format checks fail for commas: " + formatted.checks());
            Files.writeString(dir.resolve("reply.txt"), "```json\n{\"verdict\":\"correct\",\"summary\":\"Right values, commas added.\",\"feedback\":\"The rounding is right; the task's layout has no commas.\",\"failedChecksAreApproachOnly\":true}\n```");
            Learn.Review ai = learn.verify("basics-coords", main(commas), false);
            check(ai.accepted() && "ai".equals(ai.via()) && ai.overridable().equals(List.of("exact layout")), "a format-only failure passes via AI: " + ai);
            int call = Integer.parseInt(Files.readString(dir.resolve("calls")).strip());
            check(Files.readString(dir.resolve("prompt-" + call + ".txt")).contains("You may judge only these failed checks as approach-only (format or structure): exact layout"), "the prompt names the overridable checks");
            entry = (Map<?, ?>) ((Map<?, ?>) learn.progress().get("exercises")).get("basics-coords");
            check(Json.bool(entry, "passed") && "ai".equals(Json.str(entry, "via")), "progress says via ai: " + entry);

            // Another format sample: a different toString layout.
            String bracketPos = "import java.util.Objects; public class BlockPos { final int x, y, z; BlockPos(int x, int y, int z) { this.x = x; this.y = y; this.z = z; } "
                    + "@Override public boolean equals(Object o) { return o instanceof BlockPos p && p.x == x && p.y == y && p.z == z; } @Override public int hashCode() { return Objects.hash(x, y, z); } "
                    + "@Override public String toString() { return \"BlockPos[\" + x + \", \" + y + \", \" + z + \"]\"; } }";
            Learn.Review pos = learn.verify("classes-blockpos", List.of(new Learn.Source("BlockPos.java", bracketPos, true)), false);
            check(pos.accepted() && pos.overridable().equals(List.of("toString")), "another toString layout passes via AI: " + pos.overridable());

            // A structure sample: a correct stream version of the no-allocation exercise.
            String stream = "import java.util.stream.IntStream; public class Main { static int nearestIndex(double[] xs, double[] zs, double px, double pz) { "
                    + "return IntStream.range(0, xs.length).boxed().min((a, b) -> { int c = Double.compare((xs[a]-px)*(xs[a]-px)+(zs[a]-pz)*(zs[a]-pz), (xs[b]-px)*(xs[b]-px)+(zs[b]-pz)*(zs[b]-pz)); return c != 0 ? c : Integer.compare(a, b); }).orElse(-1); } }";
            Learn.Review structure = learn.verify("fp-no-alloc", main(stream), false);
            check(!structure.run().passed() && structure.overridable().equals(List.of("no allocation")) && structure.accepted(), "a structure-only failure can pass via AI: " + structure.overridable() + " " + describe(structure.run()));

            // The model's word never overrides a failed behavior check (fork O's case: safeAdd that wraps around).
            Learn.Review wraps = learn.verify("basics-safe-add", main("public class Main { static int safeAdd(int a, int b) { return a + b; } }"), false);
            check(!wraps.accepted() && wraps.via() == null && wraps.overridable().isEmpty(), "a failed behavior check stays failed whatever the model says: " + wraps);
            Learn.Review clampWrong = learn.verify("basics-clamp", main("public class Main { static int clamp(int v, int a, int b) { return v; } }"), false);
            check(!clampWrong.accepted(), "wrong clamp results stay failed");
            call = Integer.parseInt(Files.readString(dir.resolve("calls")).strip());
            check(Files.readString(dir.resolve("prompt-" + call + ".txt")).contains("can't be overridden"), "the prompt says behavior failures can't be overridden");

            // Correct verdicts still need approachOnly, and incorrect never passes.
            Files.writeString(dir.resolve("reply.txt"), "{\"verdict\":\"correct\",\"summary\":\"s\",\"feedback\":\"f\",\"failedChecksAreApproachOnly\":false}");
            check(!learn.verify("basics-coords", main(commas), false).accepted(), "correct without approach-only doesn't pass");

            // Thorough uses Nemotron.
            Files.writeString(dir.resolve("reply.txt"), "{\"verdict\":\"unsure\",\"summary\":\"s\",\"feedback\":\"f\",\"failedChecksAreApproachOnly\":true}");
            Learn.Review unsure = learn.verify("basics-coords", main(commas), true);
            int calls = Integer.parseInt(Files.readString(dir.resolve("calls")).strip());
            check(Files.readAllLines(dir.resolve("args-" + calls + ".txt")).contains("opencode/nemotron-3-ultra-free"), "thorough reviews use Nemotron");
            check(!unsure.accepted() && unsure.via() == null, "unsure never passes");

            // A crash can't be overridden, however sure the model is.
            Files.writeString(dir.resolve("reply.txt"), "{\"verdict\":\"correct\",\"summary\":\"s\",\"feedback\":\"f\",\"failedChecksAreApproachOnly\":true}");
            Learn.Review crash = learn.verify("basics-clamp", main("public class Main { static int clamp(int v, int a, int b) { throw new IllegalStateException(\"nope\"); } }"), false);
            check(!crash.accepted() && crash.run().crashed(), "AI can't pass code that throws");
            Files.writeString(dir.resolve("reply.txt"), "{\"verdict\":\"incorrect\",\"summary\":\"s\",\"feedback\":\"f\",\"failedChecksAreApproachOnly\":true}");
            check(!learn.verify("basics-coords", main(commas), false).accepted(), "incorrect doesn't pass");

            // Never for code that doesn't compile or runs forever: the model isn't even asked.
            int before = Integer.parseInt(Files.readString(dir.resolve("calls")).strip());
            expectRefused(() -> learn.verify("basics-clamp", main("public class Main { static int clamp(int v, int a, int b) { return v } }"), false), "compile");
            expectRefused(() -> learn.verify("basics-clamp", main("public class Main { static int clamp(int v, int a, int b) { while (true) {} } }"), false), "10 seconds");
            check(Integer.parseInt(Files.readString(dir.resolve("calls")).strip()) == before, "no model call for broken attempts");

            // Retry once on an unusable answer, then give up.
            int n = before;
            Files.writeString(dir.resolve("reply-" + (n + 1) + ".txt"), "I think it's fine!");
            Files.writeString(dir.resolve("reply-" + (n + 2) + ".txt"), "{\"verdict\":\"correct\",\"summary\":\"ok\",\"feedback\":\"ok\",\"failedChecksAreApproachOnly\":false}");
            Learn.Review retried = learn.verify("basics-clamp", clampSolution, false);
            check(retried.verdict().summary().equals("ok") && Integer.parseInt(Files.readString(dir.resolve("calls")).strip()) == n + 2, "one retry after prose");
            check(Files.readString(dir.resolve("prompt-" + (n + 2) + ".txt")).contains("wasn't the JSON asked for"), "the retry says why");
            Files.writeString(dir.resolve("reply-" + (n + 3) + ".txt"), "nope");
            Files.writeString(dir.resolve("reply-" + (n + 4) + ".txt"), "still nope");
            expectRefused(() -> learn.verify("basics-clamp", clampSolution, false), "usable");

            Learn missing = new Learn(Assets.root().resolve("learn/java"), () -> progress, dir.resolve("no-such-opencode").toString());
            check(!missing.aiAvailable(), "a missing opencode is detected");
            expectRefused(() -> missing.hint("basics-clamp", clamp.files(), null), "isn't installed");
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    interface Call { Object run() throws Exception; }

    static void expectRefused(Call call, String containing) throws Exception {
        try {
            call.run();
            throw new AssertionError("expected a refusal mentioning " + containing);
        } catch (Learn.Refused r) {
            check(r.getMessage().contains(containing), "refusal says " + containing + ": " + r.getMessage());
        }
    }

    // ── Progress ──────────────────────────────────────────────────────────

    static void progress(Learn.Course course) throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-learn-progress-");
        try {
            Learn learn = new Learn(Assets.root().resolve("learn/java"), () -> dir.resolve("learn"));
            Map<String, Object> empty = learn.progress();
            check(Json.num(empty, "started").longValue() == 0 && !Json.bool(empty, "placementDone") && Json.num(empty, "streak", "days").longValue() == 0, "fresh progress: " + empty);
            LocalDate day = LocalDate.of(2026, 9, 10);
            String lesson = course.lessons().keySet().iterator().next();
            Map<String, Object> p = learn.updateProgress(Map.of("lesson", Map.of("id", lesson, "read", true)), day);
            check(Json.bool(p, "lessons", lesson, "read") && Json.num(p, "started").longValue() > 0 && Json.num(p, "streak", "days").longValue() == 1, "lesson read starts the streak: " + p);
            learn.updateProgress(Map.of("quiz", Map.of("id", "types-intdiv", "correct", true)), day);
            p = learn.updateProgress(Map.of("quiz", Map.of("id", "types-overflow", "correct", false)), day.plusDays(1));
            check(Json.num(p, "streak", "days").longValue() == 2 && Json.str(p, "streak", "last").equals("2026-09-11") && Json.bool(p, "quizzes", "types-intdiv", "correct"), "next day extends the streak");
            p = learn.updateProgress(Map.of("quiz", Map.of("id", "types-overflow", "correct", true)), day.plusDays(4));
            check(Json.num(p, "streak", "days").longValue() == 1, "a gap restarts the streak");

            p = learn.updateProgress(Map.of("draft", Map.of("exercise", "basics-clamp", "files", List.of(Map.of("name", "Main.java", "code", "draft code")))), day.plusDays(4));
            check("draft code".equals(Json.str(p, "exercises", "basics-clamp", "files", 0, "code")) && Json.num(p, "exercises", "basics-clamp", "attempts").longValue() == 0, "drafts save code without an attempt");

            // Revealed hints are remembered: never more than the exercise has, never fewer than before.
            int written = course.exercises().get("basics-clamp").hints().size();
            p = learn.updateProgress(Map.of("hints", Map.of("exercise", "basics-clamp", "shown", 2)), day.plusDays(4));
            check(Json.num(p, "exercises", "basics-clamp", "hints", "shown").longValue() == Math.min(2, written) && Json.list(p, "exercises", "basics-clamp", "hints", "ai").isEmpty(), "hints shown saved: " + Json.at(p, "exercises", "basics-clamp"));
            p = learn.updateProgress(Map.of("hints", Map.of("exercise", "basics-clamp", "shown", 1)), day.plusDays(4));
            check(Json.num(p, "exercises", "basics-clamp", "hints", "shown").longValue() == Math.min(2, written), "an older, smaller count doesn't hide hints");
            p = learn.updateProgress(Map.of("hints", Map.of("exercise", "basics-clamp", "shown", 99, "ai", List.of("Try a ternary."))), day.plusDays(4));
            check(Json.num(p, "exercises", "basics-clamp", "hints", "shown").longValue() == written && List.of("Try a ternary.").equals(Json.list(p, "exercises", "basics-clamp", "hints", "ai")), "clamped to the written hints, AI hints taken");
            check("draft code".equals(Json.str(p, "exercises", "basics-clamp", "files", 0, "code")), "hints don't touch the draft");
            expectRefused(() -> learn.updateProgress(Map.of("hints", Map.of("exercise", "nope", "shown", 1)), day), "Unknown exercise");

            Map<String, Object> answers = new java.util.LinkedHashMap<>();
            String unit = course.placement().getFirst().unit();
            for (Learn.Question q : course.placement()) answers.put(q.id(), q.unit().equals(unit) ? q.answer() : (q.answer() + 1) % q.options().size());
            p = learn.updateProgress(Map.of("placement", Map.of("answers", answers)), day.plusDays(4));
            check(Json.bool(p, "placementDone") && "skipped".equals(Json.str(p, "units", unit)), "all right in a unit skips it: " + Json.map(p, "units"));
            check(course.units().stream().filter(u -> !u.id().equals(unit)).noneMatch(u -> "skipped".equals(Json.str(Json.map(learn.progress(), "units"), u.id()))), "other units aren't skipped");

            Learn.Exercise clamp = course.exercises().get("basics-clamp");
            Learn.RunResult run = Learn.run(course, clamp, clamp.solution());
            learn.recordRun("basics-clamp", clamp.solution(), run, day.plusDays(4));
            p = learn.progress();
            check(Json.bool(p, "exercises", "basics-clamp", "passed") && Json.num(p, "exercises", "basics-clamp", "attempts").longValue() == 1 && "checks".equals(Json.str(p, "exercises", "basics-clamp", "via")), "a passing run is saved: " + Json.map(p, "exercises"));
            check(Files.isRegularFile(dir.resolve("learn/progress.json")), "progress lives in learn/progress.json");

            p = learn.updateProgress(Map.of("reset", true), day);
            check(Json.map(p, "exercises").isEmpty() && !Json.bool(p, "placementDone"), "reset clears everything");
            expectRefused(() -> learn.updateProgress(Map.of("lesson", Map.of("id", "nope")), day), "Unknown lesson");
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    // ── Endpoints ─────────────────────────────────────────────────────────

    static void endpoints() throws Exception {
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            Map<String, Object> course = rig.json(rig.get("/v1/learn/course"));
            check(Json.str(course, "id").equals("java") && !Json.list(course, "units").isEmpty() && Json.num(course, "placement", "questions").intValue() >= 1, "course: " + Json.str(course, "title"));
            String lessonId = Json.str(course, "units", 0, "lessons", 0, "id");
            Map<String, Object> lesson = rig.json(rig.get("/v1/learn/lesson?id=" + lessonId));
            check(Json.str(lesson, "id").equals(lessonId) && !Json.list(lesson, "blocks").isEmpty(), "lesson");
            Map<String, Object> exercise = rig.json(rig.get("/v1/learn/exercise?id=basics-clamp"));
            check(Json.str(exercise, "files", 0, "name").equals("Main.java") && Json.bool(exercise, "files", 0, "editable") && Json.bool(exercise, "hasSolution"), "exercise");
            check(rig.json(rig.get("/v1/learn/solution?id=basics-clamp")).containsKey("explanation"), "solution");
            check(!Json.list(rig.json(rig.get("/v1/learn/placement")), "questions").isEmpty(), "placement");
            check(rig.get("/v1/learn/lesson?id=nope").statusCode() == 404 && rig.get("/v1/learn/nothing").statusCode() == 404, "unknown ids are 404");
            check(rig.get("/v1/learn/course", "wrong").statusCode() == 401, "the token is required");

            String starter = Json.write(Json.list(exercise, "files"));
            Map<String, Object> run = rig.json(rig.post("/v1/learn/run", "{\"exercise\":\"basics-clamp\",\"files\":" + starter + "}"));
            check(Boolean.TRUE.equals(run.get("ok")) && Json.bool(run, "data", "compiled") && !Json.bool(run, "data", "passed") && Json.list(run, "data", "checks").size() == 3, "run: " + run);
            Map<String, Object> progress = rig.json(rig.get("/v1/learn/progress"));
            check(Json.num(progress, "exercises", "basics-clamp", "attempts").intValue() == 1, "runs are saved to progress");
            Map<String, Object> read = rig.json(rig.post("/v1/learn/progress", "{\"lesson\":{\"id\":\"" + lessonId + "\",\"read\":true}}"));
            check(Boolean.TRUE.equals(read.get("ok")) && Json.bool(read, "data", "lessons", lessonId, "read"), "progress updates answer the progress");
            Map<String, Object> refused = rig.json(rig.post("/v1/learn/run", "{\"exercise\":\"nope\",\"files\":" + starter + "}"));
            check(Boolean.FALSE.equals(refused.get("ok")) && Json.str(refused, "error").contains("Unknown exercise"), "unknown exercise refused: " + refused);

            HttpClient slow = HttpClient.newHttpClient();
            String loop = "{\"files\":[{\"name\":\"Main.java\",\"code\":\"public class Main { public static void main(String[] a) { while (true) {} } }\"}]}";
            CompletableFuture<HttpResponse<String>> first = slow.sendAsync(HttpRequest.newBuilder(URI.create(rig.base + "/v1/learn/playground")).timeout(Duration.ofSeconds(40))
                    .header("Authorization", "Bearer " + RemoteTests.TOKEN).POST(HttpRequest.BodyPublishers.ofString(loop)).build(), HttpResponse.BodyHandlers.ofString());
            Thread.sleep(1500);
            Map<String, Object> second = rig.json(rig.post("/v1/learn/playground", "{\"files\":[{\"name\":\"Main.java\",\"code\":\"public class Main { public static void main(String[] a) { } }\"}]}"));
            check(Boolean.FALSE.equals(second.get("ok")) && Json.str(second, "error").contains("still going"), "one run at a time per phone: " + second);
            Map<String, Object> done = Json.object(first.get().body());
            check(Json.bool(done, "data", "timedOut"), "the endless playground run timed out: " + done);
            Map<String, Object> after = rig.json(rig.post("/v1/learn/playground", "{\"files\":[{\"name\":\"Main.java\",\"code\":\"public class Main { public static void main(String[] a) { System.out.print(40 + 2); } }\"}]}"));
            check("42".equals(Json.str(after, "data", "stdout")), "the next run works: " + after);
        }
    }
}
