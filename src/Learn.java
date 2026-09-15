import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The Java course the phone teaches (REMOTE.md, Learn): content from assets/learn/java, exercises compiled and checked in
 * separate JVMs, hints and approach reviews from a free opencode model, and progress in the data folder.
 *
 * <p>Content layout (NATIVE.md, Learn): course.json lists units and their lessons; lessons/&lt;id&gt;.md is a lesson;
 * exercises/&lt;id&gt;/ holds exercise.md, starter/, solution/, optional given/ and alternatives/&lt;n&gt;/, and the
 * hidden Check.java that uses Harness.java.
 */
final class Learn {
    static final long RUN_LIMIT_MS = 10_000, COMPILE_LIMIT_MS = 45_000, HINT_LIMIT_MS = 45_000, VERIFY_LIMIT_MS = 60_000;
    static final int OUTPUT_CAP = 64_000, MAX_FILES = 20, MAX_SOURCE_CHARS = 256_000;
    static final String FAST_MODEL = "opencode/big-pickle", THOROUGH_MODEL = "opencode/nemotron-3-ultra-free";
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,60}\\.java");
    private static final Set<String> HIDDEN = Set.of("Check.java", "Harness.java");

    record Unit(String id, String title, String summary, String level, List<String> lessons) {}

    record Lesson(String id, String title, int minutes, List<Map<String, Object>> blocks, List<String> exercises) {}

    record Source(String name, String code, boolean editable) {}

    /**
     * A hidden check as the phone sees it. {@code category}: {@code behavior} (results and edge cases, never overridable),
     * {@code format} (layout, whitespace, message wording) or {@code structure} (a shape or approach the task asked for).
     */
    record CheckInfo(String name, String description, String category) {}

    static final Set<String> CATEGORIES = Set.of("behavior", "format", "structure");

    record Exercise(String id, String title, String lesson, int minutes, String prompt, List<Source> files, List<CheckInfo> checks,
                    List<String> hints, String explanation, List<Source> solution, String checkCode, List<List<Source>> alternatives) {
        List<Source> given() { return files.stream().filter(f -> !f.editable()).toList(); }
    }

    record Question(String id, String unit, String question, List<String> options, int answer, String why) {}

    record Course(String id, String title, String version, List<Unit> units, Map<String, Lesson> lessons, Map<String, Exercise> exercises,
                  String placementId, String placementTitle, List<Question> placement, String harness) {
        Unit unitOf(String lessonId) {
            for (Unit u : units) if (u.lessons().contains(lessonId)) return u;
            return null;
        }
    }

    record Diagnostic(String file, int line, int col, String severity, String message) {}

    /** {@code error}: the student's code threw, the checks couldn't use it, or the program stopped before this check. */
    record CheckResult(String name, boolean passed, String message, boolean error, String category) {}

    record RunResult(boolean compiled, List<Diagnostic> diagnostics, List<CheckResult> checks, String stdout, String stderr, boolean timedOut,
                     boolean crashed, boolean passed, long ms) {}

    record PlaygroundResult(boolean compiled, List<Diagnostic> diagnostics, String stdout, String stderr, boolean timedOut, int exitCode, long ms) {}

    record Verdict(String verdict, String summary, String feedback, boolean approachOnly) {}

    static final class ContentException extends RuntimeException {
        ContentException(String message) { super(message); }
    }

    /** Something the phone should show as the command's error (opencode missing, a run already going, bad input). */
    static final class Refused extends RuntimeException {
        Refused(String message) { super(message); }
    }

    private final Path contentRoot;
    private final Supplier<Path> progressFolder;
    private final String opencode;
    private volatile Course course;
    private volatile String fingerprint = "";
    private final Object progressLock = new Object();

    Learn(Path contentRoot, Supplier<Path> progressFolder) { this(contentRoot, progressFolder, "opencode"); }

    /** {@code opencode}: the executable hints and reviews use (a stand-in in tests). */
    Learn(Path contentRoot, Supplier<Path> progressFolder, String opencode) {
        this.contentRoot = contentRoot;
        this.progressFolder = progressFolder;
        this.opencode = opencode;
    }

    // ── Content ───────────────────────────────────────────────────────────

    /** The course, reloaded when any content file changed since the last call. */
    Course course() {
        String now = fingerprint(contentRoot);
        Course c = course;
        if (c == null || !now.equals(fingerprint)) {
            c = load(contentRoot);
            course = c;
            fingerprint = now;
        }
        return c;
    }

    private static String fingerprint(Path root) {
        StringBuilder b = new StringBuilder();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile).sorted().forEach(p -> {
                try {
                    b.append(root.relativize(p)).append(':').append(Files.size(p)).append(':').append(Files.getLastModifiedTime(p).toMillis()).append('\n');
                } catch (IOException ignored) {
                    // gone meanwhile: the next call sees a different fingerprint
                }
            });
        } catch (IOException e) {
            throw new ContentException("The course folder can't be read: " + root);
        }
        return b.toString();
    }

    static Course load(Path root) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            Map<String, Object> course = jsonObject(root.resolve("course.json"), digest);
            String courseId = required(course, "id", "course.json"), courseTitle = required(course, "title", "course.json");
            List<Unit> units = new ArrayList<>();
            Map<String, Lesson> lessons = new LinkedHashMap<>();
            Map<String, Exercise> exercises = new LinkedHashMap<>();
            Set<String> quizIds = new LinkedHashSet<>();
            List<Object> unitList = Json.list(course, "units");
            if (unitList == null || unitList.isEmpty()) throw new ContentException("course.json has no units");
            for (Object u : unitList) {
                String id = required(u, "id", "a unit in course.json");
                String level = required(u, "level", "unit " + id);
                if (!Set.of("basics", "core", "advanced", "modding").contains(level)) throw new ContentException("unit " + id + " has an unknown level: " + level);
                List<String> lessonIds = new ArrayList<>();
                List<Object> ls = Json.list(u, "lessons");
                if (ls == null || ls.isEmpty()) throw new ContentException("unit " + id + " has no lessons");
                for (Object l : ls) {
                    String lessonId = String.valueOf(l);
                    if (lessons.containsKey(lessonId)) throw new ContentException("lesson " + lessonId + " is listed twice");
                    Lesson lesson = lesson(root.resolve("lessons").resolve(lessonId + ".md"), lessonId, quizIds, digest);
                    lessons.put(lessonId, lesson);
                    lessonIds.add(lessonId);
                    for (String exId : lesson.exercises()) {
                        if (exercises.containsKey(exId)) throw new ContentException("exercise " + exId + " belongs to two lessons");
                        Exercise ex = exercise(root.resolve("exercises").resolve(exId), exId, digest);
                        if (!ex.lesson().equals(lessonId)) throw new ContentException("exercise " + exId + " says lesson " + ex.lesson() + " but is listed by " + lessonId);
                        exercises.put(exId, ex);
                    }
                }
                units.add(new Unit(id, required(u, "title", "unit " + id), required(u, "summary", "unit " + id), level, List.copyOf(lessonIds)));
            }
            Map<String, Object> placement = jsonObject(root.resolve("placement.json"), digest);
            List<Question> questions = new ArrayList<>();
            Set<String> unitIds = new LinkedHashSet<>();
            units.forEach(u -> unitIds.add(u.id()));
            for (Object q : Json.list(placement, "questions")) {
                String qid = required(q, "id", "a placement question");
                String unit = required(q, "unit", "placement question " + qid);
                if (!unitIds.contains(unit)) throw new ContentException("placement question " + qid + " names an unknown unit " + unit);
                List<String> options = new ArrayList<>();
                for (Object o : Json.list(q, "options")) options.add(String.valueOf(o));
                Double answer = Json.num(q, "answer");
                if (options.size() < 2 || answer == null || answer < 0 || answer >= options.size()) throw new ContentException("placement question " + qid + " needs options and a valid answer");
                if (!quizIds.add(qid)) throw new ContentException("question id " + qid + " is used twice");
                questions.add(new Question(qid, unit, required(q, "question", qid), List.copyOf(options), answer.intValue(), required(q, "why", qid)));
            }
            Path harnessFile = root.resolve("Harness.java");
            String harness = Files.readString(harnessFile);
            digest.update(harness.getBytes(StandardCharsets.UTF_8));
            String version = HexFormat.of().formatHex(digest.digest()).substring(0, 16);
            return new Course(courseId, courseTitle, version, List.copyOf(units), lessons, exercises, required(placement, "id", "placement.json"),
                    required(placement, "title", "placement.json"), List.copyOf(questions), harness);
        } catch (IOException e) {
            throw new ContentException("Course content couldn't be read: " + e.getMessage());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> jsonObject(Path file, MessageDigest digest) throws IOException {
        String text = Files.readString(file);
        digest.update(text.getBytes(StandardCharsets.UTF_8));
        try {
            if (Json.parse(text) instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked") Map<String, Object> map = (Map<String, Object>) m;
                return map;
            }
        } catch (IllegalArgumentException e) {
            throw new ContentException(file.getFileName() + " isn't valid JSON: " + e.getMessage());
        }
        throw new ContentException(file.getFileName() + " isn't a JSON object");
    }

    private static String required(Object json, String key, String where) {
        String value = Json.str(json, key);
        if (value == null || value.isBlank()) throw new ContentException(where + " has no " + key);
        return value;
    }

    /** Front matter between --- lines: {@code key: value}. Returns {fields, body}. */
    private static Map.Entry<Map<String, String>, List<String>> frontMatter(List<String> lines, String where) {
        if (lines.isEmpty() || !lines.getFirst().strip().equals("---")) throw new ContentException(where + " doesn't start with front matter (---)");
        Map<String, String> fields = new LinkedHashMap<>();
        int i = 1;
        for (; i < lines.size() && !lines.get(i).strip().equals("---"); i++) {
            String l = lines.get(i);
            int colon = l.indexOf(':');
            if (colon <= 0) throw new ContentException(where + " has a front matter line without a key: " + l);
            fields.put(l.substring(0, colon).strip(), l.substring(colon + 1).strip());
        }
        if (i >= lines.size()) throw new ContentException(where + " never closes its front matter");
        return Map.entry(fields, lines.subList(i + 1, lines.size()));
    }

    private static int minutes(Map<String, String> fields, String where) {
        try {
            int m = Integer.parseInt(fields.getOrDefault("minutes", ""));
            if (m < 1 || m > 60) throw new NumberFormatException();
            return m;
        } catch (NumberFormatException e) {
            throw new ContentException(where + " needs minutes between 1 and 60");
        }
    }

    static Lesson lesson(Path file, String id, Set<String> quizIds, MessageDigest digest) throws IOException {
        if (!Files.isRegularFile(file)) throw new ContentException("lesson " + id + " has no file " + file.getFileName());
        String text = Files.readString(file);
        digest.update(text.getBytes(StandardCharsets.UTF_8));
        var fm = frontMatter(text.lines().toList(), "lesson " + id);
        Map<String, String> fields = fm.getKey();
        String title = fields.get("title");
        if (title == null || title.isBlank()) throw new ContentException("lesson " + id + " has no title");
        List<String> exercises = new ArrayList<>();
        for (String e : fields.getOrDefault("exercises", "").split(",")) if (!e.isBlank()) exercises.add(e.strip());
        if (exercises.isEmpty()) throw new ContentException("lesson " + id + " has no exercises");
        List<Map<String, Object>> blocks = blocks(fm.getValue(), "lesson " + id, quizIds);
        if (blocks.isEmpty()) throw new ContentException("lesson " + id + " is empty");
        return new Lesson(id, title, minutes(fields, "lesson " + id), List.copyOf(blocks), List.copyOf(exercises));
    }

    /** Paragraph text, ```lang [caption] fences, :::tip|warn|modding notes and :::quiz &lt;id&gt; blocks. */
    static List<Map<String, Object>> blocks(List<String> body, String where, Set<String> quizIds) {
        List<Map<String, Object>> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < body.size(); i++) {
            String line = body.get(i), trimmed = line.strip();
            if (trimmed.startsWith("```")) {
                flushText(out, text);
                String[] head = trimmed.substring(3).strip().split("\\s+", 2);
                String lang = head[0].isEmpty() ? "java" : head[0];
                StringBuilder code = new StringBuilder();
                int j = i + 1;
                for (; j < body.size() && !body.get(j).strip().equals("```"); j++) code.append(body.get(j)).append('\n');
                if (j >= body.size()) throw new ContentException(where + " has a code fence that never closes");
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "code");
                block.put("lang", lang);
                block.put("code", stripTrailingNewline(code.toString()));
                if (head.length > 1 && !head[1].isBlank()) block.put("caption", head[1].strip());
                out.add(block);
                i = j;
            } else if (trimmed.startsWith(":::")) {
                flushText(out, text);
                String[] head = trimmed.substring(3).strip().split("\\s+", 2);
                List<String> inner = new ArrayList<>();
                int j = i + 1;
                for (; j < body.size() && !body.get(j).strip().equals(":::"); j++) inner.add(body.get(j));
                if (j >= body.size()) throw new ContentException(where + " has a ::: block that never closes");
                if (head[0].equals("quiz")) out.add(quiz(head.length > 1 ? head[1].strip() : "", inner, where, quizIds));
                else if (Set.of("tip", "warn", "modding").contains(head[0])) {
                    String md = String.join("\n", inner).strip();
                    if (md.isEmpty()) throw new ContentException(where + " has an empty " + head[0] + " note");
                    out.add(new LinkedHashMap<>(Map.of("type", "note", "tone", head[0], "md", md)));
                } else throw new ContentException(where + " has an unknown block :::" + head[0]);
                i = j;
            } else {
                text.append(line).append('\n');
            }
        }
        flushText(out, text);
        return out;
    }

    private static void flushText(List<Map<String, Object>> out, StringBuilder text) {
        String md = text.toString().strip();
        text.setLength(0);
        if (!md.isEmpty()) out.add(new LinkedHashMap<>(Map.of("type", "text", "md", md)));
    }

    private static String stripTrailingNewline(String s) {
        return s.endsWith("\n") ? s.substring(0, s.length() - 1) : s;
    }

    private static Map<String, Object> quiz(String id, List<String> inner, String where, Set<String> quizIds) {
        if (id.isEmpty()) throw new ContentException(where + " has a quiz without an id");
        if (!quizIds.add(id)) throw new ContentException("question id " + id + " is used twice");
        StringBuilder question = new StringBuilder(), why = new StringBuilder();
        List<String> options = new ArrayList<>();
        int answer = -1;
        for (String l : inner) {
            String t = l.strip();
            if (t.startsWith("- [ ] ") || t.startsWith("- [x] ")) {
                if (t.startsWith("- [x] ")) {
                    if (answer >= 0) throw new ContentException("quiz " + id + " marks two answers");
                    answer = options.size();
                }
                options.add(t.substring(6).strip());
            } else if (t.startsWith(">")) {
                why.append(t.substring(1).strip()).append('\n');
            } else if (options.isEmpty()) {
                question.append(l).append('\n');
            } else if (!t.isEmpty()) {
                throw new ContentException("quiz " + id + " has text after its options: " + t);
            }
        }
        if (question.toString().isBlank() || options.size() < 2 || answer < 0 || why.toString().isBlank())
            throw new ContentException("quiz " + id + " needs a question, at least two options, one [x] answer and a > why");
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "quiz");
        block.put("id", id);
        block.put("question", question.toString().strip());
        block.put("options", List.copyOf(options));
        block.put("answer", answer);
        block.put("why", why.toString().strip());
        return block;
    }

    static Exercise exercise(Path dir, String id, MessageDigest digest) throws IOException {
        Path md = dir.resolve("exercise.md");
        if (!Files.isRegularFile(md)) throw new ContentException("exercise " + id + " has no exercise.md");
        String text = Files.readString(md);
        digest.update(text.getBytes(StandardCharsets.UTF_8));
        var fm = frontMatter(text.lines().toList(), "exercise " + id);
        Map<String, String> fields = fm.getKey();
        String title = fields.get("title"), lesson = fields.get("lesson");
        if (title == null || title.isBlank() || lesson == null || lesson.isBlank()) throw new ContentException("exercise " + id + " needs title and lesson");
        Map<String, List<String>> sections = new LinkedHashMap<>();
        List<String> hints = new ArrayList<>();
        String current = null;
        StringBuilder buffer = new StringBuilder();
        for (String l : fm.getValue()) {
            if (l.startsWith("@@")) {
                current = closeSection(current, buffer, sections, hints, id);
                current = l.substring(2).strip();
                if (!Set.of("prompt", "checks", "hint", "explanation").contains(current)) throw new ContentException("exercise " + id + " has an unknown section @@" + current);
            } else if (current == null) {
                if (!l.isBlank()) throw new ContentException("exercise " + id + " has text before @@prompt");
            } else buffer.append(l).append('\n');
        }
        closeSection(current, buffer, sections, hints, id);
        String prompt = first(sections, "prompt"), explanation = first(sections, "explanation"), checkText = first(sections, "checks");
        if (prompt == null || explanation == null || checkText == null) throw new ContentException("exercise " + id + " needs @@prompt, @@checks and @@explanation");
        if (hints.size() < 2 || hints.size() > 4) throw new ContentException("exercise " + id + " needs 2 to 4 @@hint sections, has " + hints.size());
        List<CheckInfo> checks = new ArrayList<>();
        for (String l : checkText.lines().toList()) {
            if (l.isBlank()) continue;
            int colon = l.indexOf(": ");
            if (colon <= 0) throw new ContentException("exercise " + id + " has a check line without \"name: description\": " + l);
            String name = l.substring(0, colon).strip(), category = "behavior";
            Matcher tag = Pattern.compile("^(.*?)\\s*\\[([a-z]+)]$").matcher(name);
            if (tag.matches()) {
                name = tag.group(1).strip();
                category = tag.group(2);
            }
            if (!CATEGORIES.contains(category)) throw new ContentException("exercise " + id + " check \"" + name + "\" has an unknown category " + category);
            checks.add(new CheckInfo(name, l.substring(colon + 2).strip(), category));
        }
        if (checks.isEmpty()) throw new ContentException("exercise " + id + " declares no checks");
        List<Source> starter = sources(dir.resolve("starter"), true, digest), given = sources(dir.resolve("given"), false, digest);
        List<Source> solution = sources(dir.resolve("solution"), true, digest);
        if (starter.isEmpty()) throw new ContentException("exercise " + id + " has no starter files");
        Set<String> starterNames = new LinkedHashSet<>();
        starter.forEach(s -> starterNames.add(s.name()));
        Set<String> solutionNames = new LinkedHashSet<>();
        solution.forEach(s -> solutionNames.add(s.name()));
        if (!starterNames.equals(solutionNames)) throw new ContentException("exercise " + id + " has solution files " + solutionNames + " but starter files " + starterNames);
        for (Source g : given) if (starterNames.contains(g.name())) throw new ContentException("exercise " + id + " has " + g.name() + " both as starter and given");
        List<List<Source>> alternatives = new ArrayList<>();
        Path alt = dir.resolve("alternatives");
        if (Files.isDirectory(alt)) try (Stream<Path> list = Files.list(alt)) {
            for (Path a : list.filter(Files::isDirectory).sorted().toList()) alternatives.add(sources(a, true, digest));
        }
        Path check = dir.resolve("Check.java");
        if (!Files.isRegularFile(check)) throw new ContentException("exercise " + id + " has no Check.java");
        String checkCode = Files.readString(check);
        digest.update(checkCode.getBytes(StandardCharsets.UTF_8));
        List<Source> files = new ArrayList<>(starter);
        files.addAll(given);
        return new Exercise(id, title, lesson, minutes(fields, "exercise " + id), prompt, List.copyOf(files), List.copyOf(checks), List.copyOf(hints),
                explanation, List.copyOf(solution), checkCode, List.copyOf(alternatives));
    }

    private static String closeSection(String current, StringBuilder buffer, Map<String, List<String>> sections, List<String> hints, String id) {
        if (current == null) return null;
        String value = buffer.toString().strip();
        buffer.setLength(0);
        if (value.isEmpty()) throw new ContentException("exercise " + id + " has an empty @@" + current);
        if (current.equals("hint")) hints.add(value);
        else if (sections.containsKey(current)) throw new ContentException("exercise " + id + " has @@" + current + " twice");
        else sections.put(current, List.of(value));
        return null;
    }

    private static String first(Map<String, List<String>> sections, String key) {
        List<String> v = sections.get(key);
        return v == null ? null : v.getFirst();
    }

    /** The .java files in {@code dir}, Main.java first, then by name. */
    private static List<Source> sources(Path dir, boolean editable, MessageDigest digest) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        List<Source> out = new ArrayList<>();
        try (Stream<Path> list = Files.list(dir)) {
            for (Path p : list.filter(f -> f.toString().endsWith(".java")).sorted(Comparator.comparing((Path f) -> !f.getFileName().toString().equals("Main.java"))
                    .thenComparing(f -> f.getFileName().toString())).toList()) {
                String name = p.getFileName().toString();
                if (!FILE_NAME.matcher(name).matches() || HIDDEN.contains(name)) throw new ContentException(dir + " has a file name students can't use: " + name);
                String code = Files.readString(p);
                digest.update(code.getBytes(StandardCharsets.UTF_8));
                out.add(new Source(name, code, editable));
            }
        }
        return out;
    }

    // ── JSON for the phone ────────────────────────────────────────────────

    Map<String, Object> courseJson() {
        Course c = course();
        List<Object> units = new ArrayList<>();
        for (Unit u : c.units()) {
            List<Object> lessons = new ArrayList<>();
            for (String lid : u.lessons()) {
                Lesson l = c.lessons().get(lid);
                lessons.add(ordered("id", l.id(), "title", l.title(), "minutes", l.minutes(), "exercises", l.exercises()));
            }
            units.add(ordered("id", u.id(), "title", u.title(), "summary", u.summary(), "level", u.level(), "lessons", lessons));
        }
        return ordered("id", c.id(), "title", c.title(), "version", c.version(), "units", units,
                "placement", ordered("id", c.placementId(), "title", c.placementTitle(), "questions", c.placement().size()));
    }

    Map<String, Object> lessonJson(String id) {
        Lesson l = course().lessons().get(id);
        if (l == null) return null;
        return ordered("id", l.id(), "title", l.title(), "minutes", l.minutes(), "blocks", l.blocks(), "exercises", l.exercises());
    }

    Map<String, Object> exerciseJson(String id) {
        Exercise e = course().exercises().get(id);
        if (e == null) return null;
        List<Object> files = new ArrayList<>();
        for (Source s : e.files()) files.add(ordered("name", s.name(), "code", s.code(), "editable", s.editable()));
        List<Object> checks = new ArrayList<>();
        for (CheckInfo ch : e.checks()) checks.add(ordered("name", ch.name(), "description", ch.description(), "category", ch.category()));
        return ordered("id", e.id(), "title", e.title(), "lesson", e.lesson(), "minutes", e.minutes(), "prompt", e.prompt(), "files", files,
                "checks", checks, "hints", e.hints(), "hasSolution", true);
    }

    Map<String, Object> solutionJson(String id) {
        Exercise e = course().exercises().get(id);
        if (e == null) return null;
        List<Object> files = new ArrayList<>();
        for (Source s : e.solution()) files.add(ordered("name", s.name(), "code", s.code()));
        return ordered("files", files, "explanation", e.explanation());
    }

    Map<String, Object> placementJson() {
        List<Object> questions = new ArrayList<>();
        for (Question q : course().placement())
            questions.add(ordered("id", q.id(), "unit", q.unit(), "question", q.question(), "options", q.options(), "answer", q.answer(), "why", q.why()));
        return ordered("questions", questions);
    }

    static Map<String, Object> runJson(RunResult r) {
        List<Object> checks = new ArrayList<>();
        for (CheckResult c : r.checks()) checks.add(ordered("name", c.name(), "passed", c.passed(), "message", c.message(), "error", c.error(), "category", c.category()));
        return ordered("compiled", r.compiled(), "diagnostics", diagnosticsJson(r.diagnostics()), "checks", checks, "stdout", r.stdout(), "stderr", r.stderr(),
                "timedOut", r.timedOut(), "crashed", r.crashed(), "passed", r.passed(), "ms", r.ms());
    }

    static Map<String, Object> playgroundJson(PlaygroundResult r) {
        return ordered("compiled", r.compiled(), "diagnostics", diagnosticsJson(r.diagnostics()), "stdout", r.stdout(), "stderr", r.stderr(),
                "timedOut", r.timedOut(), "exitCode", r.exitCode(), "ms", r.ms());
    }

    private static List<Object> diagnosticsJson(List<Diagnostic> ds) {
        List<Object> out = new ArrayList<>();
        for (Diagnostic d : ds) out.add(ordered("file", d.file(), "line", d.line(), "col", d.col(), "severity", d.severity(), "message", d.message()));
        return out;
    }

    /** A LinkedHashMap from alternating keys and values. */
    static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Files from a request: [{name, code}], checked for names and size. */
    static List<Source> files(Object json) {
        if (!(json instanceof List<?> list) || list.isEmpty()) throw new Refused("files must be a non-empty list of {name, code}");
        if (list.size() > MAX_FILES) throw new Refused("At most " + MAX_FILES + " files");
        List<Source> out = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        int total = 0;
        for (Object o : list) {
            String name = Json.str(o, "name"), code = Json.str(o, "code");
            if (name == null || code == null) throw new Refused("Each file needs a name and code");
            if (!FILE_NAME.matcher(name).matches() || HIDDEN.contains(name)) throw new Refused("“" + name + "” can't be used as a file name: use Name.java (letters, digits, _), not Check.java or Harness.java");
            if (!names.add(name)) throw new Refused(name + " is listed twice");
            total += code.length();
            if (total > MAX_SOURCE_CHARS) throw new Refused("The files are too big (at most 256 KB together)");
            out.add(new Source(name, code, true));
        }
        return out;
    }

    // ── Running ───────────────────────────────────────────────────────────

    record Proc(int exit, String stdout, String stderr, boolean timedOut, long ms) {}

    private static volatile Path jdkHome;

    /** The newest installed JDK with javac and Java 21 or later, found as builds find JDKs. */
    static Path jdk() {
        Path home = jdkHome;
        if (home != null) return home;
        for (Builds.Jdk j : Builds.installedJdks(System.getenv())) {
            if (j.feature() >= 21 && Files.isExecutable(j.home().resolve("bin/javac"))) {
                jdkHome = j.home();
                return j.home();
            }
        }
        Path current = Path.of(System.getProperty("java.home"));
        if (Runtime.version().feature() >= 21 && Files.isExecutable(current.resolve("bin/javac"))) {
            jdkHome = current;
            return current;
        }
        throw new Refused("No JDK 21 or newer with javac was found on the PC");
    }

    /** Runs {@code command} with a clean environment (no Pointbridge or user variables), capped output and a wall-clock limit. */
    static Proc exec(List<String> command, Path dir, String stdin, long limitMs, Map<String, String> env) throws IOException {
        long started = System.nanoTime();
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile());
        Map<String, String> e = builder.environment();
        if (env == null) {
            e.clear();
            e.put("PATH", "/usr/local/bin:/usr/bin:/bin");
            e.put("HOME", dir.toString());
            e.put("TMPDIR", dir.toString());
            e.put("LANG", "C.UTF-8");
        } else {
            e.keySet().removeIf(k -> k.startsWith("POINTBRIDGE_"));
            e.putAll(env);
        }
        Process process = builder.start();
        Capture out = new Capture(process.getInputStream()), err = new Capture(process.getErrorStream());
        Thread.ofVirtual().start(() -> {
            try (OutputStream in = process.getOutputStream()) {
                if (stdin != null) in.write(stdin.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // the program didn't read its input
            }
        });
        boolean finished;
        try {
            finished = process.waitFor(limitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            finished = false;
        }
        if (!finished) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            try { process.waitFor(3, TimeUnit.SECONDS); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }
        out.join();
        err.join();
        return new Proc(finished ? process.exitValue() : -1, out.text(), err.text(), !finished, (System.nanoTime() - started) / 1_000_000);
    }

    /** Reads a stream to the end on a virtual thread, keeping the first 64 KB. */
    private static final class Capture {
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private final Thread thread;
        private volatile boolean cut;

        Capture(InputStream in) {
            thread = Thread.ofVirtual().start(() -> {
                byte[] buffer = new byte[8192];
                try (in) {
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        synchronized (kept) {
                            int room = OUTPUT_CAP - kept.size();
                            if (room > 0) kept.write(buffer, 0, Math.min(room, n));
                            if (n > room) cut = true;
                        }
                    }
                } catch (IOException ignored) {
                    // process killed
                }
            });
        }

        void join() {
            try { thread.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }

        String text() {
            synchronized (kept) {
                String s = kept.toString(StandardCharsets.UTF_8);
                return cut ? s + "\n… (output cut at 64 KB)" : s;
            }
        }
    }

    private static List<String> javac(Path jdk, Path classes) {
        return new ArrayList<>(List.of(jdk.resolve("bin/javac").toString(), "-J-XX:TieredStopAtLevel=1", "-J-XX:+UseSerialGC", "-J-Xshare:auto",
                "-J-Duser.language=en", "-J-Duser.country=US", "--release", "21", "-encoding", "UTF-8", "-g", "-Xmaxerrs", "50", "-d", classes.toString()));
    }

    private static List<String> java(Path jdk, Path classes) {
        return new ArrayList<>(List.of(jdk.resolve("bin/java").toString(), "-Xmx256m", "-Xss4m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Xshare:auto",
                "-Djava.awt.headless=true", "-Duser.language=en", "-Duser.country=US", "-cp", classes.toString()));
    }

    private static Path workdir() throws IOException { return Files.createTempDirectory("pointbridge-learn-"); }

    private static void write(Path dir, List<Source> files) throws IOException {
        Files.createDirectories(dir);
        for (Source s : files) Files.writeString(dir.resolve(s.name()), s.code());
    }

    /** Compiles the student's files with the exercise's given files and hidden checks, then runs the checks. */
    RunResult run(String exerciseId, List<Source> files) throws IOException {
        Exercise ex = course().exercises().get(exerciseId);
        if (ex == null) throw new Refused("Unknown exercise " + exerciseId);
        return run(course(), ex, files);
    }

    static RunResult run(Course course, Exercise ex, List<Source> studentFiles) throws IOException {
        long started = System.nanoTime();
        Path jdk = jdk();
        Path dir = workdir();
        try {
            Set<String> givenNames = new LinkedHashSet<>();
            ex.given().forEach(g -> givenNames.add(g.name()));
            List<Source> student = studentFiles.stream().filter(f -> !givenNames.contains(f.name())).toList();
            Path src = dir.resolve("src"), hidden = dir.resolve("hidden"), classes = dir.resolve("classes");
            write(src, student);
            write(src, ex.given());
            write(hidden, List.of(new Source("Check.java", ex.checkCode(), false), new Source("Harness.java", course.harness(), false)));
            Files.createDirectories(classes);
            List<String> compile = javac(jdk, classes);
            try (Stream<Path> s = Files.list(src)) { s.sorted().forEach(p -> compile.add(p.toString())); }
            compile.add(hidden.resolve("Harness.java").toString());
            compile.add(hidden.resolve("Check.java").toString());
            Proc c = exec(compile, dir, null, COMPILE_LIMIT_MS, null);
            List<Diagnostic> all = parseJavac(c.stdout() + "\n" + c.stderr());
            List<Diagnostic> mine = all.stream().filter(d -> !HIDDEN.contains(d.file())).toList();
            boolean studentErrors = mine.stream().anyMatch(d -> d.severity().equals("error"));
            if (c.timedOut()) return notRun(ex, false, List.of(new Diagnostic("", 0, 0, "error", "Compiling took too long")), "Didn't run: compiling took too long.", started);
            if (studentErrors) return notRun(ex, false, mine, "Didn't run: your code doesn't compile yet.", started);
            if (c.exit() != 0) {
                List<Diagnostic> theirs = all.stream().filter(d -> HIDDEN.contains(d.file()) && d.severity().equals("error")).toList();
                String problem = structureProblem(theirs);
                List<CheckResult> checks = new ArrayList<>();
                for (CheckInfo ch : ex.checks()) checks.add(new CheckResult(ch.name(), false, problem, true, ch.category()));
                return new RunResult(true, mine, List.copyOf(checks), "", "", false, false, false, elapsed(started));
            }
            Path results = dir.resolve("results.txt");
            List<String> run = java(jdk, classes);
            run.add(1, "-Dlearn.results=" + results);
            run.add("Check");
            Proc p = exec(run, dir, "", RUN_LIMIT_MS, null);
            List<CheckResult> checks = readResults(ex, results, p);
            boolean crashed = !p.timedOut() && (p.exit() != 0 || checks.stream().anyMatch(CheckResult::error));
            boolean passed = !p.timedOut() && !crashed && checks.stream().allMatch(CheckResult::passed);
            return new RunResult(true, mine, checks, p.stdout(), friendlyStderr(p.stderr()), p.timedOut(), crashed, passed, elapsed(started));
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    private static RunResult notRun(Exercise ex, boolean compiled, List<Diagnostic> diagnostics, String message, long started) {
        List<CheckResult> checks = new ArrayList<>();
        for (CheckInfo ch : ex.checks()) checks.add(new CheckResult(ch.name(), false, message, false, ch.category()));
        return new RunResult(compiled, diagnostics, List.copyOf(checks), "", "", false, false, false, elapsed(started));
    }

    private static long elapsed(long started) { return (System.nanoTime() - started) / 1_000_000; }

    private static String friendlyStderr(String stderr) {
        return stderr.replaceAll("(?m)^Picked up .*\\R", "");
    }

    /** The declared checks in order, filled from the harness's result lines. */
    static List<CheckResult> readResults(Exercise ex, Path file, Proc p) throws IOException {
        Map<String, CheckResult> done = new LinkedHashMap<>();
        Map<String, String> categories = new LinkedHashMap<>();
        for (CheckInfo ch : ex.checks()) categories.put(ch.name(), ch.category());
        String running = null;
        if (Files.isRegularFile(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", 3);
                if (parts.length < 2) continue;
                String name = unescape(parts[1]), message = parts.length > 2 ? unescape(parts[2]) : null;
                switch (parts[0]) {
                    case "start" -> running = name;
                    case "pass" -> { done.put(name, new CheckResult(name, true, null, false, categories.getOrDefault(name, "behavior"))); running = null; }
                    case "fail" -> { done.put(name, new CheckResult(name, false, message, false, categories.getOrDefault(name, "behavior"))); running = null; }
                    case "error" -> { done.put(name, new CheckResult(name, false, message, true, categories.getOrDefault(name, "behavior"))); running = null; }
                    default -> { }
                }
            }
        }
        boolean oom = p.stderr().contains("OutOfMemoryError");
        List<CheckResult> out = new ArrayList<>();
        for (CheckInfo ch : ex.checks()) {
            CheckResult r = done.get(ch.name());
            if (r != null) { out.add(r); continue; }
            String why;
            if (p.timedOut() && ch.name().equals(running)) why = "Stopped after 10 s: this check never finished. Look for a loop that doesn't end or code waiting forever.";
            else if (p.timedOut()) why = "Didn't run: the program was stopped after 10 s during an earlier check.";
            else if (oom) why = "Didn't finish: your code used more than the 256 MB this exercise allows.";
            else if (ch.name().equals(running)) why = "The program ended during this check (did your code call System.exit?).";
            else why = "Didn't run: the program ended before this check.";
            out.add(new CheckResult(ch.name(), false, why, true, ch.category()));
        }
        return List.copyOf(out);
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 'n' ? '\n' : n);
            } else b.append(c);
        }
        return b.toString();
    }

    /** Compiles the files and runs Main with {@code stdin}, under the same limits as exercises. */
    static PlaygroundResult playground(List<Source> files, String stdin) throws IOException {
        long started = System.nanoTime();
        Path jdk = jdk();
        Path dir = workdir();
        try {
            Path src = dir.resolve("src"), classes = dir.resolve("classes");
            write(src, files);
            Files.createDirectories(classes);
            List<String> compile = javac(jdk, classes);
            for (Source s : files) compile.add(src.resolve(s.name()).toString());
            Proc c = exec(compile, dir, null, COMPILE_LIMIT_MS, null);
            List<Diagnostic> diagnostics = parseJavac(c.stdout() + "\n" + c.stderr());
            if (c.timedOut() || c.exit() != 0 || diagnostics.stream().anyMatch(d -> d.severity().equals("error"))) {
                if (diagnostics.isEmpty()) diagnostics = List.of(new Diagnostic("", 0, 0, "error", c.timedOut() ? "Compiling took too long" : "The code didn't compile"));
                return new PlaygroundResult(false, diagnostics, "", "", false, -1, elapsed(started));
            }
            if (!Files.isRegularFile(classes.resolve("Main.class"))) {
                return new PlaygroundResult(false, List.of(new Diagnostic("", 0, 0, "error", "The playground runs a class named Main with a main method; add one.")), "", "", false, -1, elapsed(started));
            }
            List<String> run = java(jdk, classes);
            run.add("Main");
            Proc p = exec(run, dir, stdin == null ? "" : stdin, RUN_LIMIT_MS, null);
            String err = friendlyStderr(p.stderr());
            if (err.contains("Main method not found in the file") || err.contains("main method not found")) err = "Main has no main method: add public static void main(String[] args).\n" + err;
            return new PlaygroundResult(true, diagnostics, p.stdout(), err, p.timedOut(), p.exit(), elapsed(started));
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    private static final Pattern DIAGNOSTIC = Pattern.compile("^(.*?)([A-Za-z_][A-Za-z0-9_]*\\.java):(\\d+): (error|warning): (.*)$");

    /** javac's plain output: "path/Main.java:5: error: message", then the source line, a caret line and details. */
    static List<Diagnostic> parseJavac(String output) {
        List<Diagnostic> out = new ArrayList<>();
        String[] lines = output.split("\n");
        for (int i = 0; i < lines.length; i++) {
            Matcher m = DIAGNOSTIC.matcher(lines[i]);
            if (!m.matches()) continue;
            String file = m.group(2), severity = m.group(4);
            int line = Integer.parseInt(m.group(3)), col = 0;
            StringBuilder message = new StringBuilder(m.group(5).strip());
            int j = i + 1;
            if (j + 1 < lines.length && !DIAGNOSTIC.matcher(lines[j]).matches() && lines[j + 1].stripTrailing().endsWith("^") && lines[j + 1].strip().equals("^")) {
                col = lines[j + 1].indexOf('^') + 1;
                j += 2;
            }
            for (; j < lines.length && !DIAGNOSTIC.matcher(lines[j]).matches(); j++) {
                String t = lines[j].strip();
                if (t.isEmpty() || t.matches("\\d+ (errors?|warnings?)") || t.startsWith("Note:")) break;
                if (t.startsWith("symbol:") || t.startsWith("location:") || t.startsWith("required:") || t.startsWith("found:") || t.startsWith("reason:"))
                    message.append("\n").append(t.replaceAll("\\s+", " "));
            }
            out.add(new Diagnostic(file, line, col, severity, message.toString()));
            i = j - 1;
        }
        return out;
    }

    /** When the student's code compiles but the checks can't use it: what's missing, in words. */
    static String structureProblem(List<Diagnostic> hidden) {
        if (hidden.isEmpty()) return "The checks couldn't run with your code.";
        Diagnostic d = hidden.getFirst();
        String msg = d.message();
        String symbol = detail(msg, "symbol:"), location = detail(msg, "location:");
        if (msg.startsWith("cannot find symbol") && symbol != null) {
            String where = location == null ? "" : " in " + location.replaceFirst("^(class|interface|enum|record) ", "");
            if (symbol.startsWith("method ")) return "The checks need a method " + symbol.substring(7) + where + ". Keep the name and parameter types the task gives.";
            if (symbol.startsWith("class ")) return "The checks need a class named " + symbol.substring(6) + ". Keep the class names the task gives.";
            if (symbol.startsWith("variable ")) return "The checks need " + symbol.substring(9) + where + ". Keep the names the task gives.";
            return "The checks need " + symbol + where + ".";
        }
        String first = msg.lines().findFirst().orElse(msg);
        if (first.contains("cannot be applied to given types")) return "A method takes different parameters than the task asks for: " + first
                + Stream.of(detail(msg, "required:"), detail(msg, "found:")).filter(x -> x != null).map(x -> " (" + x + ")").reduce("", String::concat);
        if (first.startsWith("incompatible types")) return "A method returns a different type than the task asks for: " + first;
        if (first.contains("has private access")) return "The checks need this to be accessible (not private): " + first;
        if (first.contains("is abstract; cannot be instantiated")) return "The checks need to create this class, but it's abstract: " + first;
        return "The checks couldn't use your code: " + first;
    }

    private static String detail(String message, String prefix) {
        for (String l : message.lines().toList()) if (l.startsWith(prefix)) return l.substring(prefix.length()).strip();
        return null;
    }

    // ── AI: hints and reviews ─────────────────────────────────────────────

    /** Whether opencode can be started at all. */
    boolean aiAvailable() {
        if (opencode.contains("/")) return Files.isExecutable(Path.of(opencode));
        for (String p : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator))
            if (!p.isEmpty() && Files.isExecutable(Path.of(p, opencode))) return true;
        return false;
    }

    /** One short hint about the student's current code (never the solution). */
    String hint(String exerciseId, List<Source> files, Object lastResult) throws IOException {
        Exercise ex = exercise(exerciseId);
        StringBuilder p = new StringBuilder();
        p.append("You are a patient Java teacher helping a student with an exercise. Give ONE hint about their current code: ")
                .append("what is wrong or what to try next. 2 to 4 sentences. Do not write the solution, do not write more than one line of code, ")
                .append("and do not repeat the task back. Plain text; inline `code` is fine.\n\n");
        p.append("## Exercise: ").append(ex.title()).append("\n").append(ex.prompt()).append("\n\n");
        appendFiles(p, "The student's code", files);
        if (lastResult != null) p.append("## Their last run\n").append(clip(Json.write(lastResult), 6000)).append("\n\n");
        p.append("Your hint:");
        String answer = ask(p.toString(), FAST_MODEL, HINT_LIMIT_MS).strip();
        if (answer.isEmpty()) throw new Refused("The hint came back empty; try again.");
        String hint = clip(answer, 2000);
        recordAiHint(exerciseId, hint);
        return hint;
    }

    /** How many AI hints an exercise keeps; older ones drop off. */
    static final int AI_HINTS_KEPT = 10;

    /** Keeps an AI hint with the exercise, so reopening it shows every hint the student already got. */
    void recordAiHint(String exerciseId, String hint) {
        synchronized (progressLock) {
            Map<String, Object> p = readProgress();
            Map<String, Object> entry = exerciseEntry(p, exerciseId);
            Map<String, Object> hints = hintsOf(entry);
            @SuppressWarnings("unchecked")
            List<Object> ai = new ArrayList<>((List<Object>) hints.get("ai"));
            ai.add(hint);
            while (ai.size() > AI_HINTS_KEPT) ai.removeFirst();
            hints.put("ai", ai);
            entry.put("hints", hints);
            saveProgress(p);
        }
    }

    /** An exercise entry's {@code hints}: {@code shown} written hints and the {@code ai} hints received, oldest first. */
    private static Map<String, Object> hintsOf(Map<String, Object> entry) {
        Map<String, Object> out = new LinkedHashMap<>();
        Double shown = entry.get("hints") instanceof Map<?, ?> h && h.get("shown") instanceof Number n ? n.doubleValue() : null;
        out.put("shown", shown == null ? 0L : shown.longValue());
        List<Object> ai = new ArrayList<>();
        if (entry.get("hints") instanceof Map<?, ?> h && h.get("ai") instanceof List<?> list) for (Object o : list) if (o instanceof String str) ai.add(str);
        out.put("ai", ai);
        return out;
    }

    /**
     * An AI review of the student's approach, after re-running the checks: the attempt counts as passed via AI only when it
     * compiled, didn't time out or crash, and the model says it's correct with every failed check about approach or format.
     */
    Review verify(String exerciseId, List<Source> files, boolean thorough) throws IOException {
        Exercise ex = exercise(exerciseId);
        RunResult run = run(course(), ex, files);
        if (!run.compiled()) throw new Refused("Fix the compile errors first: a review needs code that compiles and runs.");
        if (run.timedOut()) throw new Refused("Your code ran for more than 10 seconds, so it can't be reviewed yet. Look for a loop that never ends.");
        List<String> overridable = overridable(run);
        String prompt = verifyPrompt(ex, files, run, overridable);
        String model = thorough ? THOROUGH_MODEL : FAST_MODEL;
        Verdict verdict = parseVerdict(ask(prompt, model, VERIFY_LIMIT_MS));
        if (verdict == null) verdict = parseVerdict(ask(prompt + "\n\nYour previous answer wasn't the JSON asked for. Answer with only the JSON object.", model, VERIFY_LIMIT_MS));
        if (verdict == null) throw new Refused("The review didn't come back in a usable form; try again.");
        boolean accepted = accepted(run, verdict);
        String via = run.passed() ? "checks" : accepted ? "ai" : null;
        recordReview(ex, files, run, verdict, via);
        return new Review(run, verdict, run.passed() || accepted, via, overridable);
    }

    /** {@code overridable}: the failed checks the model was allowed to judge (format and structure ones). */
    record Review(RunResult run, Verdict verdict, boolean accepted, String via, List<String> overridable) {}

    /** The failed checks an AI review may accept: format and structure checks that failed without the code throwing. */
    static List<String> overridable(RunResult run) {
        return run.checks().stream().filter(c -> !c.passed() && !c.error() && !c.category().equals("behavior")).map(CheckResult::name).toList();
    }

    /**
     * Acceptance never rests on the model alone. An attempt passes via AI only when it compiled, finished, threw nothing,
     * every failed check is a format or structure check, and the model says it's correct with those failures approach-only.
     * A failed behavior check is never overridden.
     */
    static boolean accepted(RunResult run, Verdict v) {
        if (run.passed()) return true;
        if (!run.compiled() || run.timedOut() || run.crashed()) return false;
        for (CheckResult c : run.checks()) {
            if (c.passed()) continue;
            if (c.error() || c.category().equals("behavior")) return false;
        }
        return v.verdict().equals("correct") && v.approachOnly();
    }

    static String verifyPrompt(Exercise ex, List<Source> files, RunResult run, List<String> overridable) {
        StringBuilder p = new StringBuilder();
        p.append("You review a student's Java exercise. Decide whether their code correctly does what the task asks. ")
                .append("Different approaches are fine (a loop instead of a stream, recursion instead of iteration, different names for locals). ")
                .append("Automatic checks ran; a failed check can be about approach only when the behaviour the task asks for is right but the check ")
                .append("expected a detail the task didn't require (exact formatting it didn't specify, an order it didn't ask for). ")
                .append("It is NOT approach-only when the code gives wrong results, misses a case the task requires, or throws.\n\n");
        p.append("## Task: ").append(ex.title()).append("\n").append(ex.prompt()).append("\n\n");
        appendFiles(p, "Reference solution (one possible approach, a guide only)", ex.solution());
        appendFiles(p, "The student's code", files);
        p.append("## Check results\n");
        for (CheckResult c : run.checks())
            p.append("- ").append(c.name()).append(" [").append(c.category()).append("]: ").append(c.passed() ? "PASS" : "FAIL").append(c.message() == null ? "" : " — " + clip(c.message(), 400)).append('\n');
        List<String> behaviorFailures = run.checks().stream().filter(c -> !c.passed() && !overridable.contains(c.name())).map(CheckResult::name).toList();
        if (!overridable.isEmpty()) p.append("\nYou may judge only these failed checks as approach-only (format or structure): ").append(String.join(", ", overridable)).append(".\n");
        if (!behaviorFailures.isEmpty()) p.append("These failed checks test behaviour and can't be overridden; the attempt is not correct while they fail: ").append(String.join(", ", behaviorFailures)).append(".\n");
        if (!run.stdout().isBlank()) p.append("\nstdout:\n").append(clip(run.stdout(), 3000)).append('\n');
        if (!run.stderr().isBlank()) p.append("\nstderr:\n").append(clip(run.stderr(), 3000)).append('\n');
        p.append("""

                Answer with only this JSON object and nothing else:
                {"verdict":"correct|incorrect|unsure","summary":"one sentence","feedback":"2-5 sentences on the approach: what's good, what to improve, edge cases missed","failedChecksAreApproachOnly":true|false}
                """);
        return p.toString();
    }

    /** The review JSON from a reply that may wrap it in a code fence or prose; null when there's none. */
    static Verdict parseVerdict(String text) {
        if (text == null) return null;
        for (int start = text.indexOf('{'); start >= 0; start = text.indexOf('{', start + 1)) {
            int end = closing(text, start);
            if (end < 0) continue;
            Map<String, Object> m = Json.object(text.substring(start, end + 1));
            if (m == null) continue;
            String verdict = Json.str(m, "verdict"), summary = Json.str(m, "summary"), feedback = Json.str(m, "feedback");
            if (verdict == null || summary == null || feedback == null) continue;
            verdict = verdict.strip().toLowerCase(java.util.Locale.ROOT);
            if (!Set.of("correct", "incorrect", "unsure").contains(verdict)) continue;
            return new Verdict(verdict, clip(summary.strip(), 400), clip(feedback.strip(), 2000), Json.bool(m, "failedChecksAreApproachOnly"));
        }
        return null;
    }

    private static int closing(String text, int open) {
        int depth = 0;
        boolean string = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (string) {
                if (c == '\\') i++;
                else if (c == '"') string = false;
            } else if (c == '"') string = true;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    private static void appendFiles(StringBuilder p, String title, List<Source> files) {
        p.append("## ").append(title).append('\n');
        for (Source s : files) p.append("### ").append(s.name()).append("\n```java\n").append(clip(s.code(), 12_000)).append("\n```\n");
        p.append('\n');
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "\n… (cut)";
    }

    private Exercise exercise(String id) {
        Exercise ex = course().exercises().get(id);
        if (ex == null) throw new Refused("Unknown exercise " + id);
        return ex;
    }

    /** Asks opencode in a scratch folder (not a git repository, snapshots off, no edits or shell) and returns its text. */
    String ask(String prompt, String model, long limitMs) throws IOException {
        if (!aiAvailable()) throw new Refused("opencode isn't installed on the PC, so there's no AI help; the written hints still work.");
        Path dir = workdir();
        try {
            Map<String, String> env = new LinkedHashMap<>();
            Map<String, Object> config = Json.object(System.getenv("OPENCODE_CONFIG_CONTENT"));
            config = config == null ? new LinkedHashMap<>() : new LinkedHashMap<>(config);
            config.put("snapshot", false);
            config.put("permission", ordered("edit", "deny", "bash", "deny", "webfetch", "deny"));
            env.put("OPENCODE_CONFIG_CONTENT", Json.write(config));
            Proc p = exec(List.of(opencode, "run", "--format", "json", "--dir", dir.toString(), "-m", model), dir, prompt, limitMs, env);
            if (p.timedOut()) throw new Refused("The AI took too long to answer; try again.");
            StringBuilder text = new StringBuilder();
            for (String line : p.stdout().lines().toList()) {
                Map<String, Object> event = Json.object(line);
                if (event == null) continue;
                if ("text".equals(Json.str(event, "type"))) {
                    String t = Json.str(event, "part", "text");
                    if (t != null) text.append(t);
                }
            }
            if (text.isEmpty() && p.exit() != 0) throw new Refused("The AI couldn't answer: " + clip(p.stderr().strip(), 300));
            return text.toString();
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    // ── Progress ──────────────────────────────────────────────────────────

    private Path progressFile() {
        return progressFolder.get().resolve("progress.json");
    }

    Map<String, Object> progress() {
        synchronized (progressLock) {
            return readProgress();
        }
    }

    private Map<String, Object> readProgress() {
        Path file = progressFile();
        Map<String, Object> p = null;
        try {
            if (Files.isRegularFile(file)) p = Json.object(Files.readString(file));
        } catch (IOException ignored) {
            // unreadable: start over below rather than fail the phone
        }
        return normalizeProgress(p);
    }

    private static Map<String, Object> normalizeProgress(Map<String, Object> p) {
        Map<String, Object> out = new LinkedHashMap<>();
        Double started = p == null ? null : Json.num(p, "started");
        out.put("started", started == null ? 0L : started.longValue());
        out.put("lessons", copyMap(p, "lessons"));
        out.put("quizzes", copyMap(p, "quizzes"));
        out.put("exercises", copyMap(p, "exercises"));
        out.put("units", copyMap(p, "units"));
        Map<String, Object> streak = copyMap(p, "streak");
        Double days = Json.num(streak, "days");
        out.put("streak", ordered("days", days == null ? 0L : days.longValue(), "last", Json.strOr(streak, "", "last")));
        out.put("placementDone", p != null && Json.bool(p, "placementDone"));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copyMap(Map<String, Object> p, String key) {
        if (p != null && p.get(key) instanceof Map<?, ?> m) return new LinkedHashMap<>((Map<String, Object>) m);
        return new LinkedHashMap<>();
    }

    private void saveProgress(Map<String, Object> p) {
        Path file = progressFile();
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling("progress.json.tmp");
            Files.writeString(temp, Json.write(p));
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Progress couldn't be saved: " + e.getMessage(), e);
        }
    }

    /** Applies one of REMOTE.md's progress changes and returns the updated progress. */
    Map<String, Object> updateProgress(Map<String, Object> change, LocalDate today) {
        Course c = course();
        synchronized (progressLock) {
            Map<String, Object> p = readProgress();
            long now = System.currentTimeMillis();
            if (Json.bool(change, "reset")) {
                p = normalizeProgress(null);
                saveProgress(p);
                return p;
            }
            boolean active = false;
            if (change.get("lesson") instanceof Map<?, ?> lesson) {
                String id = Json.str(lesson, "id");
                if (id == null || !c.lessons().containsKey(id)) throw new Refused("Unknown lesson " + id);
                map(p, "lessons").put(id, ordered("read", Json.bool(lesson, "read"), "at", now));
                active = true;
            }
            if (change.get("quiz") instanceof Map<?, ?> quiz) {
                String id = Json.str(quiz, "id");
                if (id == null || id.isBlank()) throw new Refused("quiz needs an id");
                map(p, "quizzes").put(id, ordered("correct", Json.bool(quiz, "correct")));
                active = true;
            }
            if (change.get("draft") instanceof Map<?, ?> draft) {
                String id = Json.str(draft, "exercise");
                if (id == null || !c.exercises().containsKey(id)) throw new Refused("Unknown exercise " + id);
                List<Source> files = files(Json.list(draft, "files"));
                Map<String, Object> entry = exerciseEntry(p, id);
                entry.put("files", filesJson(files));
                entry.put("at", now);
            }
            if (change.get("hints") instanceof Map<?, ?> hintChange) {
                String id = Json.str(hintChange, "exercise");
                if (id == null || !c.exercises().containsKey(id)) throw new Refused("Unknown exercise " + id);
                Map<String, Object> entry = exerciseEntry(p, id);
                Map<String, Object> hints = hintsOf(entry);
                // Revealed hints only ever grow: an older phone's smaller count doesn't hide what was already read.
                long written = c.exercises().get(id).hints().size();
                if (hintChange.get("shown") instanceof Number n) hints.put("shown", Math.max((Long) hints.get("shown"), Math.max(0, Math.min(written, n.longValue()))));
                if (hintChange.get("ai") instanceof List<?> list) {
                    List<Object> ai = new ArrayList<>();
                    for (Object o : list) if (o instanceof String str && !str.isBlank()) ai.add(clip(str, 2000));
                    while (ai.size() > AI_HINTS_KEPT) ai.removeFirst();
                    @SuppressWarnings("unchecked") List<Object> kept = (List<Object>) hints.get("ai");
                    if (ai.size() >= kept.size()) hints.put("ai", ai);
                }
                entry.put("hints", hints);
            }
            if (change.get("placement") instanceof Map<?, ?> placement) {
                Map<?, ?> answers = placement.get("answers") instanceof Map<?, ?> a ? a : Map.of();
                Map<String, Boolean> unitAllRight = new LinkedHashMap<>();
                for (Question q : c.placement()) {
                    Object given = answers.get(q.id());
                    boolean right = given instanceof Number n && n.intValue() == q.answer();
                    map(p, "quizzes").put(q.id(), ordered("correct", right));
                    unitAllRight.merge(q.unit(), right, Boolean::logicalAnd);
                }
                Map<String, Object> units = map(p, "units");
                unitAllRight.forEach((unit, allRight) -> {
                    if (allRight && !"done".equals(units.get(unit))) units.put(unit, "skipped");
                });
                p.put("placementDone", true);
                active = true;
            }
            if (active) touch(p, today, now);
            saveProgress(p);
            return p;
        }
    }

    /** Saves a checked run: the latest code, an attempt, and passed when it passed. */
    void recordRun(String exerciseId, List<Source> files, RunResult run, LocalDate today) {
        Course c = course();
        synchronized (progressLock) {
            Map<String, Object> p = readProgress();
            long now = System.currentTimeMillis();
            Map<String, Object> entry = exerciseEntry(p, exerciseId);
            entry.put("attempts", ((Number) entry.getOrDefault("attempts", 0L)).longValue() + 1);
            entry.put("files", filesJson(files));
            entry.put("at", now);
            if (run.passed()) {
                entry.put("passed", true);
                entry.put("via", "checks");
            } else entry.putIfAbsent("passed", false);
            finishUnits(c, p);
            touch(p, today, now);
            saveProgress(p);
        }
    }

    private void recordReview(Exercise ex, List<Source> files, RunResult run, Verdict verdict, String via) {
        Course c = course();
        synchronized (progressLock) {
            Map<String, Object> p = readProgress();
            long now = System.currentTimeMillis();
            Map<String, Object> entry = exerciseEntry(p, ex.id());
            entry.put("attempts", ((Number) entry.getOrDefault("attempts", 0L)).longValue() + 1);
            entry.put("files", filesJson(files));
            entry.put("at", now);
            entry.put("feedback", verdict.feedback());
            entry.put("verdict", verdict.verdict());
            if ("checks".equals(via)) {
                entry.put("passed", true);
                entry.put("via", "checks");
            } else if ("ai".equals(via) && !"checks".equals(entry.get("via"))) {
                entry.put("passed", true);
                entry.put("via", "ai");
            } else entry.putIfAbsent("passed", false);
            finishUnits(c, p);
            touch(p, LocalDate.now(), now);
            saveProgress(p);
        }
    }

    private static Map<String, Object> exerciseEntry(Map<String, Object> p, String id) {
        Map<String, Object> exercises = map(p, "exercises");
        @SuppressWarnings("unchecked")
        Map<String, Object> entry = exercises.get(id) instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        entry.putIfAbsent("passed", false);
        entry.putIfAbsent("attempts", 0L);
        exercises.put(id, entry);
        return entry;
    }

    private static List<Object> filesJson(List<Source> files) {
        List<Object> out = new ArrayList<>();
        for (Source s : files) out.add(ordered("name", s.name(), "code", s.code()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> p, String key) {
        return (Map<String, Object>) p.get(key);
    }

    /** A unit is done once every exercise in its lessons has passed. */
    private static void finishUnits(Course c, Map<String, Object> p) {
        Map<String, Object> exercises = map(p, "exercises"), units = map(p, "units");
        for (Unit u : c.units()) {
            boolean all = true;
            for (String lid : u.lessons())
                for (String ex : c.lessons().get(lid).exercises())
                    if (!(exercises.get(ex) instanceof Map<?, ?> e && Json.bool(e, "passed"))) all = false;
            if (all) units.put(u.id(), "done");
        }
    }

    /** Counts today toward the streak: consecutive days extend it, a gap restarts it. */
    static void touch(Map<String, Object> p, LocalDate today, long now) {
        if (((Number) p.get("started")).longValue() == 0) p.put("started", now);
        Map<String, Object> streak = map(p, "streak");
        String last = String.valueOf(streak.get("last"));
        long days = ((Number) streak.get("days")).longValue();
        if (last.equals(today.toString())) return;
        days = last.equals(today.minusDays(1).toString()) ? days + 1 : 1;
        p.put("streak", ordered("days", days, "last", today.toString()));
    }
}
