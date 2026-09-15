import java.io.IOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The project's own declarations for completion (REMOTE.md, Editing): classes, methods, fields, properties and
 * top-level functions in Java, Kotlin, Groovy (Gradle scripts), JavaScript/TypeScript and Python, with packages,
 * imports, supertypes and declared types. A light scanner, not a compiler: it reads declarations from tokens with
 * comments and strings skipped, and tolerates code that is half typed.
 *
 * <p>The index covers a build tool's source folders (src, buildSrc, subprojects' src and the build scripts) or, for
 * other projects, the whole folder minus build output and dependencies. It refreshes in the background by
 * comparing modification times, and {@link #fileChanged} re-reads one file at once.
 */
final class SymbolIndex {
    /** Languages whose declarations see each other: Java, Kotlin and Groovy share the JVM. */
    enum Group { JVM, JS, PYTHON }

    enum Family { JAVA, KOTLIN, GROOVY, JS, PYTHON }

    enum Kind { CLASS, INTERFACE, ENUM, METHOD, FIELD, CONSTANT, PROPERTY, FUNCTION, VARIABLE }

    /**
     * A declaration. {@code container} is the enclosing type's simple name (null at top level); {@code pkg} the file's
     * package; {@code params} the parameter list as written, e.g. "(String name, int age)" (null for non-functions);
     * {@code type} the declared or return type as written (null when not stated); {@code supers} the supertypes'
     * simple names for types.
     */
    record Symbol(String name, Kind kind, String container, String pkg, String params, String type, List<String> supers,
                  boolean isStatic, Path file, int offset, boolean isPrivate) {
        Symbol(String name, Kind kind, String container, String pkg, String params, String type, List<String> supers, boolean isStatic, Path file, int offset) {
            this(name, kind, container, pkg, params, type, supers, isStatic, file, offset, false);
        }

        boolean isType() { return kind == Kind.CLASS || kind == Kind.INTERFACE || kind == Kind.ENUM; }
        boolean isFunction() { return kind == Kind.METHOD || kind == Kind.FUNCTION; }
    }

    /** A local variable or parameter with its type as written (null when unknown), visible after {@code offset}. */
    record Local(String name, String type, int offset) {}

    /** A type's body: from its opening brace to its closing one (the text's end while unclosed). */
    record Range(String name, int start, int end) {}

    /** What one file declares. */
    record Parsed(Family family, String pkg, List<String> imports, List<Symbol> symbols, List<Local> locals, List<Range> types) {}

    /** The index at one moment, grouped for lookups. */
    record View(Map<Group, GroupView> groups, int files, long millis) {
        GroupView group(Group g) { return groups.getOrDefault(g, GroupView.EMPTY); }
    }

    record GroupView(List<Symbol> types, Map<String, List<Symbol>> typesByName, Map<String, List<Symbol>> membersByType, List<Symbol> globals, List<Symbol> members) {
        static final GroupView EMPTY = new GroupView(List.of(), Map.of(), Map.of(), List.of(), List.of());
    }

    private record Entry(long modified, long size, Parsed parsed) {}

    static final Set<String> SKIP_DIRS = Set.of("build", "out", "target", "node_modules", "dist", "bin", "obj", "vendor", "venv",
            "__pycache__", "run", "backups", "backup", "generated", "coverage", "tmp", "logs");
    static final int MAX_FILES = 20_000, MAX_FILE_BYTES = 1_000_000;
    private static final long MAX_TOTAL_BYTES = 120_000_000L;

    private final Path root;
    private final ConcurrentHashMap<Path, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private volatile View view = new View(Map.of(), 0, 0);
    private volatile long refreshedAt;

    private static volatile SymbolIndex current;

    SymbolIndex(Path root) { this.root = root.toAbsolutePath().normalize(); }

    /**
     * The index for the open project: the one already built when {@code root} is unchanged, otherwise a fresh one that
     * starts building in the background. Kicks off a refresh when the last one is older than 15 s.
     */
    static SymbolIndex forProject(Path root) {
        Path normal = root.toAbsolutePath().normalize();
        SymbolIndex index = current;
        if (index == null || !index.root.equals(normal)) {
            synchronized (SymbolIndex.class) {
                index = current;
                if (index == null || !index.root.equals(normal)) current = index = new SymbolIndex(normal);
            }
        }
        index.refreshAsync(15_000);
        return index;
    }

    /** The open project changed (or was reopened): drop the old index and start building the one for {@code root}. */
    static void projectChanged(Path root) {
        synchronized (SymbolIndex.class) { current = null; }
        forProject(root);
    }

    /** A file was saved: re-read it if it belongs to the current index. */
    static void saved(Path file) {
        SymbolIndex index = current;
        if (index != null) Thread.ofVirtual().start(() -> index.fileChanged(file));
    }

    Path root() { return root; }

    View view() { return view; }

    /** Refreshes in the background unless one is running or the last one finished less than {@code minAgeMs} ago. */
    void refreshAsync(long minAgeMs) {
        if (System.currentTimeMillis() - refreshedAt < minAgeMs || !refreshing.compareAndSet(false, true)) return;
        Thread.ofVirtual().name("pointbridge-symbols").start(() -> {
            try { refresh(); } finally { refreshing.set(false); }
        });
    }

    /** Walks the source folders, re-reads files whose time or size changed, drops deleted ones and rebuilds the view. */
    void refresh() {
        long started = System.nanoTime();
        Set<Path> seen = new HashSet<>();
        long[] total = {0};
        for (Path dir : sourceRoots(root)) {
            if (Files.isRegularFile(dir)) { visit(dir, seen, total); continue; }
            try {
                Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), 40, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                        if (!d.equals(dir) && skipDir(d.getFileName().toString())) return FileVisitResult.SKIP_SUBTREE;
                        return seen.size() >= MAX_FILES || total[0] > MAX_TOTAL_BYTES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                        if (attrs.isRegularFile() && family(f.getFileName().toString()) != null) visit(f, seen, total, attrs.lastModifiedTime().toMillis(), attrs.size());
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return FileVisitResult.CONTINUE; }
                });
            } catch (IOException ignored) {
                // A folder that vanished mid-walk: what was read still counts.
            }
        }
        entries.keySet().retainAll(seen);
        rebuild((System.nanoTime() - started) / 1_000_000);
        refreshedAt = System.currentTimeMillis();
    }

    private void visit(Path file, Set<Path> seen, long[] total) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            visit(file, seen, total, attrs.lastModifiedTime().toMillis(), attrs.size());
        } catch (IOException ignored) { }
    }

    private void visit(Path file, Set<Path> seen, long[] total, long modified, long size) {
        if (size > MAX_FILE_BYTES) return;
        Family family = family(file.getFileName().toString());
        if (family == null) return;
        Path key = file.toAbsolutePath().normalize();
        seen.add(key);
        total[0] += size;
        Entry old = entries.get(key);
        if (old != null && old.modified() == modified && old.size() == size) return;
        String text = read(key);
        if (text == null) return;
        entries.put(key, new Entry(modified, size, parse(family, key, text)));
    }

    /** Re-reads one file now (after a save) and rebuilds the view. */
    void fileChanged(Path file) {
        Path key = file.toAbsolutePath().normalize();
        Family family = family(key.getFileName().toString());
        if (family == null || !key.startsWith(root)) return;
        try {
            if (!Files.isRegularFile(key)) { entries.remove(key); }
            else {
                BasicFileAttributes attrs = Files.readAttributes(key, BasicFileAttributes.class);
                String text = attrs.size() > MAX_FILE_BYTES ? null : read(key);
                if (text != null) entries.put(key, new Entry(attrs.lastModifiedTime().toMillis(), attrs.size(), parse(family, key, text)));
            }
        } catch (IOException ignored) {
            return;
        }
        rebuild(view.millis());
    }

    private static String read(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            for (int i = 0; i < Math.min(bytes.length, 4096); i++) if (bytes[i] == 0) return null;
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (IOException e) {
            return null;
        }
    }

    private synchronized void rebuild(long millis) {
        Map<Group, List<Symbol>> byGroup = new EnumMap<>(Group.class);
        for (Entry e : entries.values()) byGroup.computeIfAbsent(group(e.parsed().family()), g -> new ArrayList<>()).addAll(e.parsed().symbols());
        Map<Group, GroupView> groups = new EnumMap<>(Group.class);
        for (var g : byGroup.entrySet()) groups.put(g.getKey(), groupView(g.getValue()));
        view = new View(groups, entries.size(), millis);
    }

    static GroupView groupView(List<Symbol> symbols) {
        List<Symbol> types = new ArrayList<>(), globals = new ArrayList<>(), members = new ArrayList<>();
        Map<String, List<Symbol>> typesByName = new HashMap<>(), membersByType = new HashMap<>();
        for (Symbol s : symbols) {
            if (s.isType()) {
                types.add(s);
                typesByName.computeIfAbsent(s.name(), k -> new ArrayList<>()).add(s);
            }
            if (s.container() == null) {
                if (!s.isType()) globals.add(s);
            } else if (!s.isType()) {
                members.add(s);
                membersByType.computeIfAbsent(s.container(), k -> new ArrayList<>()).add(s);
            }
        }
        return new GroupView(types, typesByName, membersByType, globals, members);
    }

    // ── What gets indexed ─────────────────────────────────────────────────

    static boolean skipDir(String name) {
        return name.startsWith(".") || SKIP_DIRS.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * Where declarations live: for Gradle and Maven projects the conventional source folders and build scripts (so
     * backups, run folders and copies beside them stay out); otherwise the project folder itself.
     */
    static List<Path> sourceRoots(Path root) {
        String tool = buildTool(root);
        if (!"gradle".equals(tool) && !"maven".equals(tool)) return List.of(root);
        List<Path> out = new ArrayList<>();
        for (String name : List.of("src", "buildSrc")) if (Files.isDirectory(root.resolve(name))) out.add(root.resolve(name));
        try (var children = Files.list(root)) {
            for (Path child : children.sorted().toList()) {
                String name = child.getFileName().toString();
                if (Files.isRegularFile(child) && (name.endsWith(".gradle") || name.endsWith(".gradle.kts"))) out.add(child);
                else if (Files.isDirectory(child) && !skipDir(name) && !name.equals("src") && !name.equals("buildSrc")
                        && buildTool(child) != null && Files.isDirectory(child.resolve("src"))) out.add(child.resolve("src"));
            }
        } catch (IOException ignored) { }
        return out.isEmpty() ? List.of(root) : out;
    }

    /** gradle, maven, or null for anything else (only these have conventional source folders). */
    static String buildTool(Path dir) {
        if (Files.exists(dir.resolve("settings.gradle")) || Files.exists(dir.resolve("settings.gradle.kts"))
                || Files.exists(dir.resolve("build.gradle")) || Files.exists(dir.resolve("build.gradle.kts"))) return "gradle";
        if (Files.exists(dir.resolve("pom.xml"))) return "maven";
        return null;
    }

    static Family family(String fileName) {
        return switch (Syntax.detect(fileName)) {
            case JAVA -> Family.JAVA;
            case KOTLIN -> Family.KOTLIN;
            case GROOVY -> Family.GROOVY;
            case JAVASCRIPT, TYPESCRIPT -> Family.JS;
            case PYTHON -> Family.PYTHON;
            default -> null;
        };
    }

    static Group group(Family f) {
        return switch (f) {
            case JAVA, KOTLIN, GROOVY -> Group.JVM;
            case JS -> Group.JS;
            case PYTHON -> Group.PYTHON;
        };
    }

    // ── Parsing ───────────────────────────────────────────────────────────

    static Parsed parse(Family family, Path file, String text) {
        return family == Family.PYTHON ? Python.parse(file, text) : new CLike(family, file, text).parse();
    }

    /** A token: identifier, number, string, or punctuation (one or two characters). */
    record Tok(int type, String text, int start, int end, int line) {
        static final int IDENT = 0, NUMBER = 1, STRING = 2, SYM = 3;
        boolean is(String s) { return type == SYM && text.equals(s); }
        boolean ident() { return type == IDENT; }
        boolean ident(String s) { return type == IDENT && text.equals(s); }
    }

    /** Tokens of C-family source with comments dropped and strings as single tokens. */
    static List<Tok> tokenize(String s, Family family) {
        List<Tok> out = new ArrayList<>(Math.max(16, s.length() / 5));
        int n = s.length(), line = 0;
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') { line++; i++; continue; }
            if (c <= ' ') { i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') { while (i < n && s.charAt(i) != '\n') i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int depth = 1;
                i += 2;
                while (i < n && depth > 0) {
                    char d = s.charAt(i);
                    if (d == '\n') line++;
                    if (d == '*' && i + 1 < n && s.charAt(i + 1) == '/') { depth--; i += 2; continue; }
                    if (family == Family.KOTLIN && d == '/' && i + 1 < n && s.charAt(i + 1) == '*') { depth++; i += 2; continue; }
                    i++;
                }
                continue;
            }
            int start = i, startLine = line;
            if (c == '"' && s.startsWith("\"\"\"", i) && family != Family.JS) {
                int end = s.indexOf("\"\"\"", i + 3);
                end = end < 0 ? n : end + 3;
                for (int k = i; k < end; k++) if (s.charAt(k) == '\n') line++;
                i = end;
                out.add(new Tok(Tok.STRING, "", start, i, startLine));
                continue;
            }
            if (c == '"' || c == '\'' || (c == '`' && family == Family.JS)) {
                i++;
                while (i < n) {
                    char d = s.charAt(i);
                    if (d == '\\') { i += 2; continue; }
                    if (d == c) { i++; break; }
                    if (d == '\n') { if (c != '`') break; line++; }
                    i++;
                }
                i = Math.min(i, n);
                out.add(new Tok(Tok.STRING, s.substring(start, i), start, i, startLine));
                continue;
            }
            if (c == '`' && family == Family.KOTLIN) {
                int end = s.indexOf('`', i + 1);
                if (end > 0 && s.lastIndexOf('\n', end) < i) {
                    out.add(new Tok(Tok.IDENT, s.substring(i + 1, end), start, end + 1, startLine));
                    i = end + 1;
                    continue;
                }
            }
            if (Character.isJavaIdentifierStart(c) || (c == '#' && family == Family.JS && i + 1 < n && Character.isJavaIdentifierStart(s.charAt(i + 1)))) {
                i++;
                while (i < n && Character.isJavaIdentifierPart(s.charAt(i)) && s.charAt(i) != 0) i++;
                out.add(new Tok(Tok.IDENT, s.substring(start, i), start, i, startLine));
                continue;
            }
            if (Character.isDigit(c)) {
                i++;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || (s.charAt(i) == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1))))) i++;
                out.add(new Tok(Tok.NUMBER, s.substring(start, i), start, i, startLine));
                continue;
            }
            if (i + 1 < n) {
                String two = s.substring(i, i + 2);
                if (two.equals("?.") || two.equals("::") || two.equals("->") || two.equals("=>") || two.equals("!!") || two.equals("..")
                        || two.equals("==") || two.equals("!=") || two.equals("<=") || two.equals(">=") || two.equals("&&") || two.equals("||")) {
                    out.add(new Tok(Tok.SYM, two, i, i + 2, line));
                    i += 2;
                    continue;
                }
            }
            out.add(new Tok(Tok.SYM, String.valueOf(c), i, i + 1, line));
            i++;
        }
        return out;
    }

    private static final Set<String> JAVA_MODIFIERS = Set.of("public", "private", "protected", "static", "final", "abstract", "synchronized",
            "native", "default", "transient", "volatile", "strictfp", "sealed", "non", "def");
    private static final Set<String> KOTLIN_MODIFIERS = Set.of("public", "private", "protected", "internal", "open", "abstract", "final", "override",
            "sealed", "data", "enum", "annotation", "inner", "inline", "value", "companion", "const", "lateinit", "suspend", "operator", "infix",
            "tailrec", "external", "expect", "actual", "vararg", "noinline", "crossinline", "reified");
    private static final Set<String> JS_MODIFIERS = Set.of("export", "default", "declare", "static", "async", "public", "private", "protected",
            "readonly", "abstract", "override", "get", "set", "accessor");
    /** Words that can't be a type or a declared name. */
    static final Set<String> NOT_NAMES = Set.of("return", "new", "throw", "else", "case", "yield", "if", "for", "while", "do", "switch", "try",
            "catch", "finally", "break", "continue", "import", "package", "this", "super", "null", "true", "false", "instanceof", "in", "is", "as",
            "when", "assert", "goto", "const", "typeof", "await", "delete", "void", "extends", "implements", "throws", "where", "by", "val", "var",
            "fun", "class", "interface", "enum", "record", "object", "function", "let", "sealed", "permits", "default");

    /** The declaration scanner for Java, Kotlin, Groovy and JavaScript/TypeScript. */
    private static final class CLike {
        private enum ScopeKind { TYPE, BLOCK }

        private record Scope(ScopeKind kind, String name, String typeKind, int start) {}

        final Family family;
        final Path file;
        final String text;
        final List<Tok> t;
        String pkg;
        final List<String> imports = new ArrayList<>();
        final List<Symbol> symbols = new ArrayList<>();
        final List<Local> locals = new ArrayList<>();
        final List<Range> ranges = new ArrayList<>();
        final Deque<Scope> scopes = new ArrayDeque<>();
        /** A type whose header was read and whose body brace comes next. */
        String pendingType, pendingKind;
        boolean enumConstants;

        CLike(Family family, Path file, String text) {
            this.family = family;
            this.file = file;
            this.text = text;
            this.t = tokenize(text, family);
        }

        Tok tok(int i) { return i >= 0 && i < t.size() ? t.get(i) : null; }

        String container() {
            for (Scope s : scopes) {
                if (s.kind == ScopeKind.BLOCK) return null;
                return s.name;
            }
            return null;
        }

        boolean atTypeLevel() { return !scopes.isEmpty() && scopes.peek().kind == ScopeKind.TYPE; }
        boolean atFileLevel() { return scopes.isEmpty(); }
        boolean inBlock() { return !scopes.isEmpty() && scopes.peek().kind == ScopeKind.BLOCK; }

        Parsed parse() {
            int stmt = 0;
            for (int i = 0; i < t.size(); i++) {
                Tok k = t.get(i);
                if (k.is("{")) {
                    if (pendingType != null) {
                        scopes.push(new Scope(ScopeKind.TYPE, pendingType, pendingKind, k.start()));
                        enumConstants = "enum".equals(pendingKind);
                        pendingType = null;
                    } else {
                        scopes.push(new Scope(ScopeKind.BLOCK, null, null, k.start()));
                    }
                    stmt = i + 1;
                    continue;
                }
                if (k.is("}")) {
                    if (!scopes.isEmpty()) {
                        Scope s = scopes.pop();
                        if (s.kind == ScopeKind.TYPE) closeRange(s, k.end());
                    }
                    enumConstants = false;
                    stmt = i + 1;
                    continue;
                }
                if (k.is(";")) { stmt = i + 1; if (atTypeLevel()) enumConstants = false; continue; }
                if (k.is("@") && i == stmt && atTypeLevel() && (family == Family.JAVA || family == Family.GROOVY) && !enumConstants) {
                    // An annotated member: read it from the annotation.
                    int next = javaMember(i);
                    if (next > i) { i = next; stmt = i + 1; }
                    continue;
                }
                if (k.type() != Tok.IDENT) continue;

                // Package and imports.
                if (atFileLevel() && (k.ident("package") || k.ident("import")) && (i == 0 || !t.get(i - 1).is("."))) {
                    int j = i + 1;
                    StringBuilder name = new StringBuilder();
                    if (tok(j) != null && tok(j).ident("static")) j++;
                    while (tok(j) != null && (tok(j).ident() || tok(j).is(".") || tok(j).is("*")) && (tok(j).line() == k.line() || family == Family.JAVA || family == Family.GROOVY)) {
                        name.append(tok(j).text());
                        j++;
                    }
                    if (!name.isEmpty()) {
                        if (k.ident("package")) pkg = name.toString(); else imports.add(name.toString());
                    }
                    i = j - 1;
                    stmt = j;
                    continue;
                }

                // Type declarations.
                String typeKind = typeKeyword(i);
                if (typeKind != null) {
                    i = typeHeader(i, typeKind);
                    stmt = i + 1;
                    continue;
                }

                if (family == Family.KOTLIN) {
                    if ((k.ident("fun")) && !atBlockLocal()) { i = kotlinFun(i); stmt = i + 1; continue; }
                    if ((k.ident("val") || k.ident("var")) && (i == 0 || !t.get(i - 1).is("."))) { i = kotlinProperty(i); continue; }
                    continue;
                }
                if (family == Family.JS) {
                    if (k.ident("function")) { i = jsFunction(i); stmt = i + 1; continue; }
                    if ((k.ident("const") || k.ident("let") || k.ident("var")) && (i == 0 || !t.get(i - 1).is("."))) { i = jsVariable(i); continue; }
                    if (atTypeLevel() && isStatementStart(i, stmt)) { int next = jsMember(i); if (next > i) { i = next; stmt = i + 1; } continue; }
                    continue;
                }
                // Java and Groovy.
                if (atTypeLevel() && enumConstants && isStatementStartOrComma(i, stmt)) {
                    Tok next = tok(i + 1);
                    if (next != null && (next.is(",") || next.is(";") || next.is("(") || next.is("{") || next.is("}"))) {
                        symbols.add(new Symbol(k.text(), Kind.CONSTANT, container(), pkg, null, container(), List.of(), true, file, k.start()));
                        if (next.is("(")) i = matching(i + 1);
                        continue;
                    }
                }
                if (atTypeLevel() && i == stmt) { int next = javaMember(i); if (next > i) { i = next; stmt = i + 1; } continue; }
                if (inBlock() && isLocalStart(i)) { int next = javaLocal(i); if (next > i) i = next; }
            }
            while (!scopes.isEmpty()) {
                Scope s = scopes.pop();
                if (s.kind == ScopeKind.TYPE) closeRange(s, text.length());
            }
            return new Parsed(family, pkg, List.copyOf(imports), List.copyOf(symbols), List.copyOf(locals), List.copyOf(ranges));
        }

        void closeRange(Scope s, int end) { ranges.add(new Range(s.name, s.start, end)); }

        /** Whether a `private` modifier sits among the modifiers just before token {@code i}. */
        boolean privateBefore(int i) {
            for (int j = i - 1; j >= 0 && j >= i - 6; j--) {
                Tok k = t.get(j);
                if (k.ident("private")) return true;
                if (!(k.ident() && modifier(k.text()))) return false;
            }
            return false;
        }

        boolean atBlockLocal() { return false; }

        boolean isStatementStart(int i, int stmt) {
            int j = stmt;
            while (j < i && (modifier(t.get(j).text()) || t.get(j).is("@"))) j++;
            return j == i || i == stmt;
        }

        boolean isStatementStartOrComma(int i, int stmt) {
            Tok prev = tok(i - 1);
            return i == stmt || (prev != null && (prev.is(",") || prev.is("{")));
        }

        boolean modifier(String word) {
            return switch (family) {
                case KOTLIN -> KOTLIN_MODIFIERS.contains(word);
                case JS -> JS_MODIFIERS.contains(word);
                default -> JAVA_MODIFIERS.contains(word);
            };
        }

        /** "class", "interface", "enum", "object" when token {@code i} starts a type declaration. */
        String typeKeyword(int i) {
            Tok k = t.get(i), prev = tok(i - 1), next = tok(i + 1);
            if (prev != null && (prev.is(".") || prev.is("::"))) return null;
            String w = k.text();
            switch (family) {
                case JAVA, GROOVY -> {
                    if (w.equals("interface") && prev != null && prev.is("@") && next != null && next.ident()) return "interface";
                    if ((w.equals("class") || w.equals("interface") || w.equals("enum") || w.equals("record") || (w.equals("trait") && family == Family.GROOVY))
                            && next != null && next.ident() && !(w.equals("record") && !(tok(i + 2) != null && (tok(i + 2).is("(") || tok(i + 2).is("<"))))) {
                        return w.equals("record") || w.equals("trait") ? "class" : w;
                    }
                }
                case KOTLIN -> {
                    if (w.equals("class") || w.equals("interface")) {
                        if (next == null || !next.ident()) return null;
                        return prev != null && prev.ident("enum") ? "enum" : w;
                    }
                    if (w.equals("object")) {
                        if (prev != null && (prev.is("=") || prev.is("(") || prev.is(",") || prev.ident("return"))) return null; // object expression
                        return "object";
                    }
                }
                case JS -> {
                    if ((w.equals("class") || w.equals("interface") || w.equals("enum")) && next != null && next.ident() && !NOT_NAMES.contains(next.text())) return w;
                    if (w.equals("type") && next != null && next.ident() && tok(i + 2) != null && (tok(i + 2).is("=") || tok(i + 2).is("<")) && (prev == null || !prev.is("."))) return "type";
                }
                default -> { }
            }
            return null;
        }

        /** Reads a type's header from its keyword to just before its body brace (or its end); returns the last index read. */
        int typeHeader(int i, String kind) {
            Tok nameTok = tok(i + 1);
            String name;
            int j = i + 1;
            if (nameTok != null && nameTok.ident() && !NOT_NAMES.contains(nameTok.text()) && !nameTok.ident("constructor")) {
                name = nameTok.text();
                j = i + 2;
            } else if ("object".equals(kind) && tok(i - 1) != null && tok(i - 1).ident("companion")) {
                name = "Companion";
            } else {
                return i;
            }
            if ("type".equals(kind)) {
                symbols.add(new Symbol(name, Kind.INTERFACE, container(), pkg, null, null, List.of(), false, file, nameTok.start()));
                return i + 1;
            }
            Kind symbolKind = switch (kind) { case "interface" -> Kind.INTERFACE; case "enum" -> Kind.ENUM; default -> Kind.CLASS; };
            List<String> supers = new ArrayList<>();
            int headerLine = t.get(i).line();
            String outer = container();
            int symbolIndex = symbols.size();
            // Generic parameters.
            if (tok(j) != null && tok(j).is("<")) j = skipAngles(j) + 1;
            // Record components and Kotlin primary constructors.
            if (tok(j) != null && (tok(j).ident("constructor") || tok(j).is("@"))) {
                while (tok(j) != null && !tok(j).is("(") && !tok(j).is("{") && !tok(j).is(":")) j++;
            }
            if (tok(j) != null && tok(j).is("(")) {
                int close = matching(j);
                if (family == Family.KOTLIN || family == Family.JAVA) constructorParams(j, close, name);
                j = close + 1;
            }
            boolean collecting = false, body = false;
            for (; j < t.size(); j++) {
                Tok k = t.get(j);
                if (k.is("{")) { body = true; break; }
                if (k.is(";") || k.is("}")) break;
                if (family == Family.KOTLIN) {
                    Tok prev = tok(j - 1);
                    boolean continues = k.is(":") || k.is(",") || (prev != null && (prev.is(",") || prev.is(":")));
                    if (k.line() > headerLine && !continues) break; // the next declaration
                    headerLine = t.get(j).line();
                    if (k.is(":")) { collecting = true; continue; }
                    if (k.ident("where")) { collecting = false; continue; }
                    if (collecting && k.ident()) {
                        if (prev != null && (prev.is(":") || prev.is(",")) && !k.ident("by")) supers.add(k.text());
                        if (tok(j + 1) != null && tok(j + 1).is("(")) j = matching(j + 1);
                        else if (tok(j + 1) != null && tok(j + 1).is("<")) j = skipAngles(j + 1);
                        headerLine = t.get(j).line();
                    }
                    continue;
                }
                if (k.ident("extends") || k.ident("implements")) { collecting = true; continue; }
                if (k.ident("permits")) { collecting = false; continue; }
                if (collecting && k.ident()) {
                    Tok next = tok(j + 1);
                    if (next != null && next.is(".")) continue; // qualified: keep the last part
                    supers.add(k.text());
                    if (next != null && next.is("<")) j = skipAngles(j + 1);
                    if (next != null && next.is("(")) j = matching(j + 1);
                }
            }
            symbols.add(symbolIndex, new Symbol(name, symbolKind, outer, pkg, null, null, List.copyOf(supers), false, file, t.get(i).start()));
            if (body) {
                pendingType = name;
                pendingKind = kind;
            }
            return j - 1;
        }

        /** Record components and Kotlin val/var constructor parameters become properties of {@code owner}. */
        void constructorParams(int open, int close, String owner) {
            if (family == Family.JAVA) {
                for (String[] p : params(open, close)) {
                    symbols.add(new Symbol(p[1], Kind.FIELD, owner, pkg, null, p[0], List.of(), false, file, open, true));
                    symbols.add(new Symbol(p[1], Kind.METHOD, owner, pkg, "()", p[0], List.of(), false, file, open, false));
                }
                return;
            }
            for (int j = open + 1; j < close; j++) {
                Tok k = t.get(j);
                if ((k.ident("val") || k.ident("var")) && tok(j + 1) != null && tok(j + 1).ident()) {
                    String type = tok(j + 2) != null && tok(j + 2).is(":") ? typeText(j + 3, close) : null;
                    symbols.add(new Symbol(tok(j + 1).text(), Kind.PROPERTY, owner, pkg, null, type, List.of(), false, file, tok(j + 1).start()));
                }
            }
        }

        /** Java or Groovy member starting at statement start {@code i}; returns the last index consumed, or {@code i}. */
        int javaMember(int i) {
            int j = i;
            while (tok(j) != null) {
                if (tok(j).is("@")) { j++; if (tok(j) != null && tok(j).ident()) j++; while (tok(j) != null && tok(j).is(".") && tok(j + 1) != null) j += 2; if (tok(j) != null && tok(j).is("(")) j = matching(j) + 1; continue; }
                if (tok(j).ident() && modifier(tok(j).text()) && !(tok(j).ident("default") && tok(j + 1) != null && tok(j + 1).is(":"))) { j++; continue; }
                if (tok(j).is("-")) { j++; continue; } // non-sealed
                break;
            }
            boolean isStatic = false, isPrivate = false;
            for (int m = i; m < j; m++) {
                if (t.get(m).ident("static")) isStatic = true;
                if (t.get(m).ident("private")) isPrivate = true;
            }
            if (tok(j) != null && tok(j).ident() && typeKeyword(j) != null) return i; // a nested type: the main loop reads it
            if (tok(j) != null && tok(j).is("<")) j = skipAngles(j) + 1;
            int typeStart = j;
            // Find the name: the identifier right before '(' (a method) or before '=', ';' or ',' (a field).
            int depthAngle = 0;
            for (int k = j; k < t.size(); k++) {
                Tok x = t.get(k);
                if (x.is("<")) depthAngle++;
                else if (x.is(">")) depthAngle = Math.max(0, depthAngle - 1);
                if (depthAngle > 0) continue;
                if (x.is("(")) {
                    Tok name = tok(k - 1);
                    if (name == null || !name.ident() || k - 1 < typeStart || NOT_NAMES.contains(name.text())) return i;
                    int from = realTypeStart(typeStart, k - 2);
                    String type = k - 1 > from ? source(from, k - 2) : null;
                    if (from > typeStart && modifiersIn(typeStart, from, "static")) isStatic = true;
                    if (from > typeStart && modifiersIn(typeStart, from, "private")) isPrivate = true;
                    int close = matching(k);
                    boolean constructor = type == null && name.text().equals(container());
                    if (!constructor) {
                        if (type != null && (type.equals("def") || NOT_NAMES.contains(type))) type = null;
                        symbols.add(new Symbol(name.text(), Kind.METHOD, container(), pkg, compact(k, close), type, List.of(), isStatic, file, name.start(), isPrivate));
                    }
                    for (String[] p : params(k, close)) locals.add(new Local(p[1], p[0], t.get(k).start()));
                    // Skip throws/defaults up to the body or the end; the main loop opens the body.
                    int e = close + 1;
                    while (tok(e) != null && !tok(e).is("{") && !tok(e).is(";") && !tok(e).is("}")) e++;
                    return e - 1;
                }
                if (x.is("=") || x.is(";") || x.is(",")) {
                    Tok name = tok(k - 1);
                    if (name == null || !name.ident() || k - 1 <= typeStart || NOT_NAMES.contains(name.text())) return i;
                    int from = realTypeStart(typeStart, k - 2);
                    if (k - 1 <= from) return i;
                    if (from > typeStart && modifiersIn(typeStart, from, "static")) isStatic = true;
                    if (from > typeStart && modifiersIn(typeStart, from, "private")) isPrivate = true;
                    String type = source(from, k - 2);
                    if (type.equals("def")) type = null;
                    addField(name, type, isStatic, isPrivate);
                    // Further declarators: `int a = 1, b, c = 2;`
                    int e = k;
                    while (tok(e) != null && !tok(e).is(";") && !tok(e).is("}")) {
                        if (tok(e).is("(") || tok(e).is("[")) { e = matching(e) + 1; continue; }
                        if (tok(e).is("{")) return e - 1; // an initializer with a body (anonymous class, array): let the main loop nest
                        if (tok(e).is(",") && tok(e + 1) != null && tok(e + 1).ident() && tok(e + 2) != null && (tok(e + 2).is("=") || tok(e + 2).is(",") || tok(e + 2).is(";")))
                            addField(tok(e + 1), type, isStatic, isPrivate);
                        e++;
                    }
                    return e - 1;
                }
                if (x.is("{") || x.is("}") || x.is(")")) return i;
                if (!(x.ident() || x.is(".") || x.is("[") || x.is("]") || x.is("?") || x.is(">") || x.is("<") || x.is("&"))) return i;
            }
            return i;
        }

        /**
         * Where a member's type really starts in tokens {@code from..to}. A Java type never has two bare names in a row,
         * so text before the last such pair is an unfinished line above (`getH` typed without a semicolon) and modifiers
         * after it belong to this member, not its type.
         */
        int realTypeStart(int from, int to) {
            int start = from, depth = 0;
            for (int m = from; m <= to; m++) {
                Tok x = t.get(m);
                if (x.is("<")) depth++;
                else if (x.is(">")) depth = Math.max(0, depth - 1);
                else if (depth == 0 && m > from && x.ident() && t.get(m - 1).ident()) start = m;
            }
            if (start == from) return from;
            while (start <= to && t.get(start).ident() && modifier(t.get(start).text())) start++;
            return start;
        }

        boolean modifiersIn(int from, int to, String word) {
            for (int m = from; m < to; m++) if (t.get(m).ident(word)) return true;
            return false;
        }

        void addField(Tok name, String type, boolean isStatic, boolean isPrivate) {
            boolean constant = isStatic && name.text().equals(name.text().toUpperCase(Locale.ROOT)) && name.text().chars().anyMatch(Character::isLetter);
            symbols.add(new Symbol(name.text(), constant ? Kind.CONSTANT : Kind.FIELD, container(), pkg, null, type, List.of(), isStatic, file, name.start(), isPrivate));
        }

        /** A local declaration may start after these. */
        boolean isLocalStart(int i) {
            Tok prev = tok(i - 1);
            if (prev == null) return false;
            return prev.is(";") || prev.is("{") || prev.is("}") || prev.is("(") || prev.ident("final") || (prev.is(",") && family == Family.GROOVY);
        }

        /** Java/Groovy local: `Type name =|;|:|)`, `var name = new Foo(`. */
        int javaLocal(int i) {
            int j = i;
            if (!tok(j).ident() || NOT_NAMES.contains(tok(j).text()) && !tok(j).ident("var")) return i;
            j++;
            while (tok(j) != null && tok(j).is(".") && tok(j + 1) != null && tok(j + 1).ident()) j += 2;
            if (tok(j) != null && tok(j).is("<")) j = skipAngles(j) + 1;
            while (tok(j) != null && tok(j).is("[") && tok(j + 1) != null && tok(j + 1).is("]")) j += 2;
            Tok name = tok(j), after = tok(j + 1);
            if (name == null || !name.ident() || NOT_NAMES.contains(name.text()) || after == null) return i;
            if (!(after.is("=") || after.is(";") || after.is(":") || after.is(")") || after.is(","))) return i;
            String type = source(i, j - 1);
            if (type.equals("var") || type.equals("def") || type.equals("val")) type = after.is("=") ? constructed(j + 2) : null;
            else if (!Character.isUpperCase(type.charAt(0)) && !PRIMITIVES.contains(type.replace("[]", "").strip()) && !type.contains(".")) return i;
            locals.add(new Local(name.text(), type, name.start()));
            return j;
        }

        /** `new Foo(` or `Foo(` at {@code j}: the type name. */
        String constructed(int j) {
            if (tok(j) != null && tok(j).ident("new")) j++;
            if (tok(j) == null || !tok(j).ident()) return null;
            int k = j;
            while (tok(k + 1) != null && tok(k + 1).is(".") && tok(k + 2) != null && tok(k + 2).ident()) k += 2;
            Tok after = tok(k + 1);
            if (after != null && (after.is("(") || after.is("<") || after.is("{")) && Character.isUpperCase(tok(k).text().charAt(0))) return tok(k).text();
            return null;
        }

        /** Kotlin `fun [<T>] [Receiver.]name(params)[: Type]`. */
        int kotlinFun(int i) {
            int j = i + 1;
            if (tok(j) != null && tok(j).is("<")) j = skipAngles(j) + 1;
            int nameIndex = -1;
            for (int k = j; k < t.size(); k++) {
                Tok x = t.get(k);
                if (x.is("(")) { nameIndex = k - 1; break; }
                if (x.is("<")) { k = skipAngles(k); continue; }
                if (!(x.ident() || x.is(".") || x.is("?"))) return i;
            }
            if (nameIndex < j || !tok(nameIndex).ident()) return i;
            int open = nameIndex + 1, close = matching(open);
            String type = null;
            if (tok(close + 1) != null && tok(close + 1).is(":")) type = typeText(close + 2, t.size());
            boolean top = atFileLevel(), member = atTypeLevel();
            if (top || member) {
                symbols.add(new Symbol(tok(nameIndex).text(), member ? Kind.METHOD : Kind.FUNCTION, container(), pkg, compact(open, close), type, List.of(), false, file, tok(nameIndex).start(), privateBefore(i)));
            }
            for (int k = open + 1; k < close; k++) {
                if (tok(k).ident() && tok(k + 1) != null && tok(k + 1).is(":") && (tok(k - 1).is("(") || tok(k - 1).is(",") || modifier(tok(k - 1).text())))
                    locals.add(new Local(tok(k).text(), typeText(k + 2, close), t.get(open).start()));
            }
            return close;
        }

        /** Kotlin `val|var name[: Type] [= expr]`. */
        int kotlinProperty(int i) {
            Tok name = tok(i + 1);
            if (name == null || !name.ident()) return i;
            int j = i + 2;
            // Extension properties: val Foo.bar
            if (tok(j) != null && tok(j).is(".") && tok(j + 1) != null && tok(j + 1).ident()) { name = tok(j + 1); j += 2; }
            String type = null;
            if (tok(j) != null && tok(j).is(":")) type = typeText(j + 1, t.size());
            else if (tok(j) != null && tok(j).is("=")) type = constructed(j + 1);
            if (atFileLevel() || atTypeLevel()) {
                boolean constant = tok(i - 1) != null && tok(i - 1).ident("const");
                symbols.add(new Symbol(name.text(), constant ? Kind.CONSTANT : Kind.PROPERTY, container(), pkg, null, type, List.of(), false, file, name.start(), privateBefore(i)));
            } else {
                locals.add(new Local(name.text(), type, name.start()));
            }
            return i + 1;
        }

        int jsFunction(int i) {
            int j = i + 1;
            if (tok(j) != null && tok(j).is("*")) j++;
            Tok name = tok(j);
            if (name == null || !name.ident() || tok(j + 1) == null || !(tok(j + 1).is("(") || tok(j + 1).is("<"))) return i;
            int open = tok(j + 1).is("<") ? skipAngles(j + 1) + 1 : j + 1;
            if (tok(open) == null || !tok(open).is("(")) return i;
            int close = matching(open);
            String type = tok(close + 1) != null && tok(close + 1).is(":") ? typeText(close + 2, t.size()) : null;
            if (atFileLevel()) symbols.add(new Symbol(name.text(), Kind.FUNCTION, null, pkg, compact(open, close), type, List.of(), false, file, name.start()));
            for (String[] p : jsParams(open, close)) locals.add(new Local(p[1], p[0], t.get(open).start()));
            return close;
        }

        int jsVariable(int i) {
            Tok name = tok(i + 1);
            if (name == null || !name.ident()) return i;
            int j = i + 2;
            String type = null;
            if (tok(j) != null && tok(j).is(":")) { type = typeText(j + 1, t.size()); while (tok(j) != null && !tok(j).is("=") && !tok(j).is(";")) j++; }
            if (tok(j) != null && tok(j).is("=")) {
                if (type == null) type = constructed(j + 1);
                // const f = (a, b) => … and const f = function (…) are functions.
                Tok v = tok(j + 1);
                boolean arrow = v != null && (v.is("(") && tok(matching(j + 1) + 1) != null && tok(matching(j + 1) + 1).is("=>")) || (v != null && v.ident("function"));
                if (atFileLevel()) {
                    String params = arrow && v.is("(") ? compact(j + 1, matching(j + 1)) : null;
                    symbols.add(new Symbol(name.text(), arrow ? Kind.FUNCTION : Kind.VARIABLE, null, pkg, params, type, List.of(), false, file, name.start()));
                    return i + 1;
                }
            } else if (atFileLevel()) {
                symbols.add(new Symbol(name.text(), Kind.VARIABLE, null, pkg, null, type, List.of(), false, file, name.start()));
                return i + 1;
            }
            locals.add(new Local(name.text(), type, name.start()));
            return i + 1;
        }

        /** A class member in JS/TS: `[static] [async] name(…) {`, `name = …`, `name: Type;`. */
        int jsMember(int i) {
            int j = i;
            boolean isStatic = false;
            while (tok(j) != null && tok(j).ident() && modifier(tok(j).text()) && tok(j + 1) != null && (tok(j + 1).ident() || tok(j + 1).is("*"))) {
                if (tok(j).ident("static")) isStatic = true;
                j++;
            }
            if (tok(j) != null && tok(j).is("*")) j++;
            Tok name = tok(j), next = tok(j + 1);
            if (name == null || !name.ident() || next == null || NOT_NAMES.contains(name.text()) && !name.ident("constructor")) return i;
            if (next.is("?") || next.is("!")) next = tok(j + 2);
            if (next == null) return i;
            if (next.is("(") || next.is("<")) {
                int open = next.is("<") ? skipAngles(t.indexOf(next)) + 1 : t.indexOf(next);
                if (tok(open) == null || !tok(open).is("(")) return i;
                int close = matching(open);
                if (!name.ident("constructor")) {
                    String type = tok(close + 1) != null && tok(close + 1).is(":") ? typeText(close + 2, t.size()) : null;
                    symbols.add(new Symbol(name.text(), Kind.METHOD, container(), pkg, compact(open, close), type, List.of(), isStatic, file, name.start()));
                }
                for (String[] p : jsParams(open, close)) locals.add(new Local(p[1], p[0], t.get(open).start()));
                int e = close + 1;
                while (tok(e) != null && !tok(e).is("{") && !tok(e).is(";") && !tok(e).is("}")) e++;
                return e - 1;
            }
            if (next.is("=") || next.is(";") || next.is(":")) {
                String type = next.is(":") ? typeText(t.indexOf(next) + 1, t.size()) : null;
                symbols.add(new Symbol(name.text(), Kind.FIELD, container(), pkg, null, type, List.of(), isStatic, file, name.start()));
                return j;
            }
            return i;
        }

        // ── Token helpers ──

        /** The index of the bracket that closes the one at {@code open} (or the last token). */
        int matching(int open) {
            String o = t.get(open).text(), c = o.equals("(") ? ")" : o.equals("[") ? "]" : o.equals("{") ? "}" : ">";
            int depth = 0;
            for (int i = open; i < t.size(); i++) {
                Tok k = t.get(i);
                if (k.is(o)) depth++;
                else if (k.is(c) && --depth == 0) return i;
                else if (!o.equals("{") && (k.is("{") || k.is("}")) && i - open > 400) return i - 1; // unbalanced while typing
            }
            return t.size() - 1;
        }

        int skipAngles(int open) {
            int depth = 0;
            for (int i = open; i < t.size() && i - open < 200; i++) {
                Tok k = t.get(i);
                if (k.is("<")) depth++;
                else if (k.is(">") && --depth == 0) return i;
                else if (k.is("->") || k.is("=>")) continue;
                else if (k.is(";") || k.is("{") || k.is("}") || k.is("=")) return i - 1;
            }
            return open;
        }

        /** The source between tokens {@code from} and {@code to} inclusive, whitespace collapsed. */
        String source(int from, int to) {
            if (to < from) return "";
            return text.substring(t.get(from).start(), t.get(to).end()).replaceAll("\\s+", " ").strip();
        }

        /** "(a, b)" from the tokens of a parameter list, whitespace collapsed and cut to 120 characters. */
        String compact(int open, int close) {
            String s = source(open, close);
            return s.length() > 120 ? s.substring(0, 117) + "…)" : s;
        }

        /** A type as written from {@code j}: identifiers, dots, generics, arrays and nullability, stopping at anything else. */
        String typeText(int j, int limit) {
            int start = j, depth = 0;
            for (; j < Math.min(limit, t.size()); j++) {
                Tok k = t.get(j);
                if (k.is("<")) { depth++; continue; }
                if (k.is(">")) { if (depth == 0) break; depth--; continue; }
                if (depth > 0) continue;
                if (k.ident() && j > start && t.get(j - 1).ident()) break; // `String get()`: the type ended
                if (k.ident() || k.is(".") || k.is("?") || k.is("[") || k.is("]")) continue;
                break;
            }
            if (j <= start) return null;
            return source(start, j - 1);
        }

        /** Java parameters as {type, name} pairs. */
        List<String[]> params(int open, int close) {
            List<String[]> out = new ArrayList<>();
            int partStart = open + 1, depth = 0;
            for (int j = open + 1; j <= close; j++) {
                Tok k = t.get(j);
                if (k.is("<") || k.is("(")) depth++;
                else if ((k.is(">") || k.is(")")) && j != close) depth--;
                if ((k.is(",") && depth == 0) || j == close) {
                    int nameIndex = j - 1;
                    while (nameIndex >= partStart && tok(nameIndex).is("]")) nameIndex -= 2;
                    if (nameIndex > partStart && tok(nameIndex).ident()) {
                        int typeFrom = partStart;
                        while (typeFrom < nameIndex && (tok(typeFrom).ident("final") || tok(typeFrom).is("@"))) {
                            if (tok(typeFrom).is("@")) { typeFrom += 2; if (tok(typeFrom) != null && tok(typeFrom).is("(")) typeFrom = matching(typeFrom) + 1; }
                            else typeFrom++;
                        }
                        if (typeFrom < nameIndex) out.add(new String[]{source(typeFrom, nameIndex - 1), tok(nameIndex).text()});
                    }
                    partStart = j + 1;
                }
            }
            return out;
        }

        /** JS/TS parameters as {type or null, name}. */
        List<String[]> jsParams(int open, int close) {
            List<String[]> out = new ArrayList<>();
            boolean expectName = true;
            int depth = 0;
            for (int j = open + 1; j < close; j++) {
                Tok k = t.get(j);
                if (k.is("(") || k.is("[") || k.is("{") || k.is("<")) depth++;
                else if (k.is(")") || k.is("]") || k.is("}") || k.is(">")) depth--;
                if (depth != 0) continue;
                if (k.is(",")) { expectName = true; continue; }
                if (expectName && k.ident() && !modifier(k.text())) {
                    String type = tok(j + 1) != null && tok(j + 1).is(":") ? typeText(j + 2, close) : null;
                    out.add(new String[]{type, k.text()});
                    expectName = false;
                }
            }
            return out;
        }
    }

    static final Set<String> PRIMITIVES = Set.of("int", "long", "short", "byte", "char", "boolean", "float", "double");

    /** Python declarations by indentation. */
    private static final class Python {
        private static final Pattern CLASS = Pattern.compile("^(\\s*)class\\s+(\\w+)\\s*(?:\\(([^)]*)\\))?\\s*:");
        private static final Pattern DEF = Pattern.compile("^(\\s*)(?:async\\s+)?def\\s+(\\w+)\\s*(\\([^)]*\\)?)\\s*(?:->\\s*([\\w.\\[\\], ]+))?");
        private static final Pattern SELF_FIELD = Pattern.compile("\\bself\\.(\\w+)\\s*(?::\\s*([\\w.\\[\\]]+))?\\s*=(?!=)");
        private static final Pattern ASSIGN = Pattern.compile("^(\\s*)(\\w+)\\s*(?::\\s*([\\w.\\[\\], ]+?))?\\s*=(?!=)\\s*(\\w+)?(\\()?");
        private static final Pattern IMPORT = Pattern.compile("^\\s*(?:from\\s+([\\w.]+)\\s+)?import\\s+([\\w., ]+)");

        static Parsed parse(Path file, String text) {
            List<Symbol> symbols = new ArrayList<>();
            List<Local> locals = new ArrayList<>();
            List<Range> ranges = new ArrayList<>();
            List<String> imports = new ArrayList<>();
            Deque<Object[]> classes = new ArrayDeque<>(); // {name, indent, start}
            int offset = 0, defIndent = -1;
            boolean inTriple = false;
            Set<String> fields = new HashSet<>();
            for (String line : text.split("\n", -1)) {
                int lineStart = offset;
                offset += line.length() + 1;
                int triples = count(line, "\"\"\"") + count(line, "'''");
                if (inTriple) { if (triples % 2 == 1) inTriple = false; continue; }
                if (triples % 2 == 1) inTriple = true;
                String code = stripComment(line);
                if (code.isBlank()) continue;
                int indent = indent(code);
                while (!classes.isEmpty() && indent <= (int) classes.peek()[1]) {
                    Object[] c = classes.pop();
                    ranges.add(new Range((String) c[0], (int) c[2], lineStart));
                }
                if (defIndent >= 0 && indent <= defIndent) defIndent = -1;
                String container = classes.isEmpty() ? null : (String) classes.peek()[0];
                Matcher m;
                if ((m = CLASS.matcher(code)).find()) {
                    List<String> supers = new ArrayList<>();
                    if (m.group(3) != null) for (String s : m.group(3).split(",")) {
                        String name = s.strip();
                        if (name.contains(".")) name = name.substring(name.lastIndexOf('.') + 1);
                        if (!name.isEmpty() && name.matches("\\w+")) supers.add(name);
                    }
                    symbols.add(new Symbol(m.group(2), Kind.CLASS, container, null, null, null, List.copyOf(supers), false, file, lineStart));
                    classes.push(new Object[]{m.group(2), indent, lineStart + line.length()});
                    continue;
                }
                if ((m = DEF.matcher(code)).find()) {
                    boolean member = container != null && indent > (int) classes.peek()[1] && defIndent < 0;
                    if (member || (indent == 0)) {
                        String params = m.group(3).endsWith(")") ? m.group(3) : m.group(3) + ")";
                        String shown = params.replaceFirst("^\\(\\s*(self|cls)\\s*,?\\s*", "(");
                        symbols.add(new Symbol(m.group(2), member ? Kind.METHOD : Kind.FUNCTION, member ? container : null, null, shown,
                                m.group(4) == null ? null : m.group(4).strip(), List.of(), false, file, lineStart));
                    }
                    if (defIndent < 0) defIndent = indent;
                    for (String p : m.group(3).replaceAll("[()]", "").split(",")) {
                        String[] parts = p.split(":", 2);
                        String name = parts[0].replaceAll("=.*", "").strip();
                        if (name.matches("\\w+") && !name.equals("self") && !name.equals("cls"))
                            locals.add(new Local(name, parts.length > 1 ? parts[1].replaceAll("=.*", "").strip() : null, lineStart));
                    }
                    continue;
                }
                if (container != null) {
                    Matcher f = SELF_FIELD.matcher(code);
                    while (f.find()) if (fields.add(container + "." + f.group(1)))
                        symbols.add(new Symbol(f.group(1), Kind.FIELD, container, null, null, f.group(2), List.of(), false, file, lineStart + f.start()));
                }
                if ((m = IMPORT.matcher(code)).find()) {
                    for (String part : m.group(2).split(",")) imports.add((m.group(1) == null ? "" : m.group(1) + ".") + part.strip().split("\\s+")[0]);
                    continue;
                }
                if ((m = ASSIGN.matcher(code)).find()) {
                    String name = m.group(2), type = m.group(3) != null ? m.group(3).strip() : m.group(5) != null && m.group(4) != null && Character.isUpperCase(m.group(4).charAt(0)) ? m.group(4) : null;
                    if (indent == 0) symbols.add(new Symbol(name, name.equals(name.toUpperCase(Locale.ROOT)) ? Kind.CONSTANT : Kind.VARIABLE, null, null, null, type, List.of(), false, file, lineStart));
                    else if (container != null && defIndent < 0) symbols.add(new Symbol(name, Kind.FIELD, container, null, null, type, List.of(), true, file, lineStart));
                    else locals.add(new Local(name, type, lineStart + m.start(2)));
                }
            }
            while (!classes.isEmpty()) {
                Object[] c = classes.pop();
                ranges.add(new Range((String) c[0], (int) c[2], text.length()));
            }
            return new Parsed(Family.PYTHON, null, List.copyOf(imports), List.copyOf(symbols), List.copyOf(locals), List.copyOf(ranges));
        }

        private static int count(String s, String sub) {
            int n = 0;
            for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + sub.length())) n++;
            return n;
        }

        private static String stripComment(String line) {
            boolean single = false, dbl = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '\\') { i++; continue; }
                if (c == '\'' && !dbl) single = !single;
                else if (c == '"' && !single) dbl = !dbl;
                else if (c == '#' && !single && !dbl) return line.substring(0, i);
            }
            return line;
        }

        private static int indent(String line) {
            int n = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == ' ') n++;
                else if (c == '\t') n += 4;
                else break;
            }
            return n;
        }
    }
}
