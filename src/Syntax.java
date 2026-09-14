import java.util.*;

/**
 * Fast per-line syntax tokenizer with carried state, plus the editor's token palette.
 *
 * Each call scans one line and appends (start, end, kind) spans; anything not covered is
 * plain text. Constructs that span lines (block comments, text blocks, template literals,
 * XML comments, fenced code, ...) are carried in an int state: the low byte is the lexer
 * mode, the next byte extra data (nesting depth, raw-string hash count, brace depth), and
 * Markdown fences keep the embedded language and its own state in the higher bits.
 * No regular expressions and no per-character allocation, so re-tokenizing the visible
 * lines after each keystroke is cheap.
 */
final class Syntax {
    static final int TEXT = 0, KEYWORD = 1, TYPE = 2, FUNCTION = 3, STRING = 4, NUMBER = 5, COMMENT = 6, CONSTANT = 7,
            ANNOTATION = 8, PUNCT = 9, TAG = 10, ATTR = 11, PROPERTY = 12, ESCAPE = 13, HEADING = 14, LINK = 15,
            VARIABLE = 16, OPERATOR = 17, KINDS = 18;

    enum Lang { PLAIN, JAVA, KOTLIN, JAVASCRIPT, TYPESCRIPT, C, CPP, CSHARP, RUST, GO, SWIFT, SCALA, GROOVY, DART,
                PYTHON, JSON, XML, HTML, CSS, MARKDOWN, SHELL, PROPERTIES, TOML, YAML, SQL, DOCKERFILE }

    /** Lines longer than this are only tokenized up to here. */
    static final int MAX_LINE = 10_000;

    /** Tests set this so tokenizer bugs surface instead of silently dropping a line's colours. */
    static boolean strict;

    private Syntax() {}

    // ── Palette ───────────────────────────────────────────────────────────

    /** Muted dark palette tuned for a near-black editor (#141414–#161616). */
    private static final int[] COLOURS = {
            0xffd4d4d4, // TEXT
            0xffc0a3dc, // KEYWORD      soft lilac
            0xffe3c28f, // TYPE         muted amber
            0xff8fb7e3, // FUNCTION     soft blue
            0xffa8c98f, // STRING       sage
            0xffe0a37c, // NUMBER       peach
            0xff6c7077, // COMMENT      cool grey
            0xffe0a37c, // CONSTANT
            0xff86c1b9, // ANNOTATION   muted teal
            0xff8f8f8f, // PUNCT
            0xffe39a9a, // TAG          muted rose
            0xffe3c28f, // ATTR
            0xff8fc1d9, // PROPERTY
            0xffd8b88a, // ESCAPE
            0xff8fb7e3, // HEADING
            0xff8fc1d9, // LINK
            0xffe39a9a, // VARIABLE
            0xffa5a5a5, // OPERATOR
    };

    static int colour(int kind) { return kind >= 0 && kind < KINDS ? COLOURS[kind] : COLOURS[TEXT]; }

    // ── Spans ─────────────────────────────────────────────────────────────

    /** Growable list of (start, end, kind) triples, kept sorted and non-overlapping. */
    static final class Spans {
        int[] data = new int[48];
        int size;

        void clear() { size = 0; }

        void add(int start, int end, int kind) {
            if (size > 0) start = Math.max(start, data[size * 3 - 2]);
            if (start < 0) start = 0;
            if (end <= start) return;
            int last = (size - 1) * 3;
            if (size > 0 && data[last + 2] == kind && data[last + 1] == start) { data[last + 1] = end; return; }
            if ((size + 1) * 3 > data.length) data = Arrays.copyOf(data, data.length * 2);
            int i = size++ * 3;
            data[i] = start;
            data[i + 1] = end;
            data[i + 2] = kind;
        }

        int count() { return size; }
        int start(int i) { return data[i * 3]; }
        int end(int i) { return data[i * 3 + 1]; }
        int kind(int i) { return data[i * 3 + 2]; }
        int[] toArray() { return Arrays.copyOf(data, size * 3); }
    }

    // ── Languages ─────────────────────────────────────────────────────────

    static Lang detect(String fileName) {
        if (fileName == null) return Lang.PLAIN;
        String name = fileName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.toLowerCase(Locale.ROOT);
        switch (name) {
            case "dockerfile", "containerfile" -> { return Lang.DOCKERFILE; }
            case "makefile", "gnumakefile", ".bashrc", ".zshrc", ".profile", ".bash_profile", "pkgbuild", "config.fish" -> { return Lang.SHELL; }
            case ".gitignore", ".dockerignore", ".gitattributes", ".editorconfig", ".npmrc", ".env" -> { return Lang.PROPERTIES; }
            case "cargo.lock", "poetry.lock", "pipfile" -> { return Lang.TOML; }
            default -> { }
        }
        if (name.startsWith("dockerfile.") || name.endsWith(".dockerfile")) return Lang.DOCKERFILE;
        if (name.startsWith(".env.")) return Lang.PROPERTIES;
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1);
        return switch (ext) {
            case "java" -> Lang.JAVA;
            case "kt", "kts" -> Lang.KOTLIN;
            case "js", "mjs", "cjs", "jsx" -> Lang.JAVASCRIPT;
            case "ts", "tsx", "mts", "cts" -> Lang.TYPESCRIPT;
            case "c", "h" -> Lang.C;
            case "cpp", "cc", "cxx", "c++", "hpp", "hh", "hxx", "ino" -> Lang.CPP;
            case "cs" -> Lang.CSHARP;
            case "rs" -> Lang.RUST;
            case "go" -> Lang.GO;
            case "swift" -> Lang.SWIFT;
            case "scala", "sc" -> Lang.SCALA;
            case "gradle", "groovy" -> Lang.GROOVY;
            case "dart" -> Lang.DART;
            case "py", "pyw", "pyi" -> Lang.PYTHON;
            case "json", "jsonc", "jsonl", "json5" -> Lang.JSON;
            case "xml", "iml", "svg", "xsd", "xsl", "fxml", "plist", "csproj", "pom" -> Lang.XML;
            case "html", "htm", "xhtml", "vue", "svelte" -> Lang.HTML;
            case "css", "scss", "less" -> Lang.CSS;
            case "md", "markdown", "mdx" -> Lang.MARKDOWN;
            case "sh", "bash", "zsh", "fish", "mk", "ksh" -> Lang.SHELL;
            case "properties", "ini", "cfg", "conf", "env" -> Lang.PROPERTIES;
            case "toml" -> Lang.TOML;
            case "yaml", "yml" -> Lang.YAML;
            case "sql" -> Lang.SQL;
            default -> Lang.PLAIN;
        };
    }

    static String displayName(Lang lang) {
        return switch (lang) {
            case PLAIN -> "Plain text";
            case JAVA -> "Java";
            case KOTLIN -> "Kotlin";
            case JAVASCRIPT -> "JavaScript";
            case TYPESCRIPT -> "TypeScript";
            case C -> "C";
            case CPP -> "C++";
            case CSHARP -> "C#";
            case RUST -> "Rust";
            case GO -> "Go";
            case SWIFT -> "Swift";
            case SCALA -> "Scala";
            case GROOVY -> "Groovy";
            case DART -> "Dart";
            case PYTHON -> "Python";
            case JSON -> "JSON";
            case XML -> "XML";
            case HTML -> "HTML";
            case CSS -> "CSS";
            case MARKDOWN -> "Markdown";
            case SHELL -> "Shell";
            case PROPERTIES -> "Properties";
            case TOML -> "TOML";
            case YAML -> "YAML";
            case SQL -> "SQL";
            case DOCKERFILE -> "Dockerfile";
        };
    }

    static String fence(Lang lang) {
        return switch (lang) {
            case PLAIN -> "";
            case JAVA -> "java";
            case KOTLIN -> "kotlin";
            case JAVASCRIPT -> "javascript";
            case TYPESCRIPT -> "typescript";
            case C -> "c";
            case CPP -> "cpp";
            case CSHARP -> "csharp";
            case RUST -> "rust";
            case GO -> "go";
            case SWIFT -> "swift";
            case SCALA -> "scala";
            case GROOVY -> "groovy";
            case DART -> "dart";
            case PYTHON -> "python";
            case JSON -> "json";
            case XML -> "xml";
            case HTML -> "html";
            case CSS -> "css";
            case MARKDOWN -> "markdown";
            case SHELL -> "bash";
            case PROPERTIES -> "properties";
            case TOML -> "toml";
            case YAML -> "yaml";
            case SQL -> "sql";
            case DOCKERFILE -> "dockerfile";
        };
    }

    static String lineComment(Lang lang) {
        return switch (lang) {
            case JAVA, KOTLIN, JAVASCRIPT, TYPESCRIPT, C, CPP, CSHARP, RUST, GO, SWIFT, SCALA, GROOVY, DART -> "//";
            case PYTHON, SHELL, PROPERTIES, TOML, YAML, DOCKERFILE -> "#";
            case SQL -> "--";
            default -> null;
        };
    }

    /** Language named by a Markdown fence info string, or PLAIN. */
    private static Lang fenceLang(String info) {
        return switch (info.toLowerCase(Locale.ROOT)) {
            case "java" -> Lang.JAVA;
            case "kotlin", "kt", "kts" -> Lang.KOTLIN;
            case "js", "javascript", "jsx", "mjs", "node" -> Lang.JAVASCRIPT;
            case "ts", "typescript", "tsx" -> Lang.TYPESCRIPT;
            case "c", "h" -> Lang.C;
            case "cpp", "c++", "cc", "hpp", "cxx" -> Lang.CPP;
            case "cs", "csharp", "c#" -> Lang.CSHARP;
            case "rust", "rs" -> Lang.RUST;
            case "go", "golang" -> Lang.GO;
            case "swift" -> Lang.SWIFT;
            case "scala" -> Lang.SCALA;
            case "groovy", "gradle" -> Lang.GROOVY;
            case "dart" -> Lang.DART;
            case "python", "py", "python3" -> Lang.PYTHON;
            case "json", "jsonc", "json5" -> Lang.JSON;
            case "xml", "svg" -> Lang.XML;
            case "html", "htm", "vue" -> Lang.HTML;
            case "css", "scss", "less" -> Lang.CSS;
            case "sh", "bash", "shell", "zsh", "fish", "console", "shellsession", "make", "makefile" -> Lang.SHELL;
            case "properties", "ini", "env", "dotenv", "cfg" -> Lang.PROPERTIES;
            case "toml" -> Lang.TOML;
            case "yaml", "yml" -> Lang.YAML;
            case "sql" -> Lang.SQL;
            case "dockerfile", "docker" -> Lang.DOCKERFILE;
            default -> Lang.PLAIN;
        };
    }

    // ── State encoding ────────────────────────────────────────────────────

    private static final int M_NORMAL = 0, M_BLOCK = 1, M_TRIPLE_DQ = 2, M_TEMPLATE = 3, M_GO_RAW = 4, M_RUST_RAW = 5,
            M_RUST_STR = 6, M_TRIPLE_SQ = 7, M_CS_VERBATIM = 8,
            M_XML_COMMENT = 10, M_CDATA = 11, M_TAG = 12, M_DECL = 13,
            M_FENCE = 20, M_SH_DQ = 30, M_SH_SQ = 31;

    private static int mode(int state) { return state & 0xFF; }
    private static int aux(int state) { return (state >>> 8) & 0xFF; }
    private static int state(int mode, int aux) { return mode | (Math.max(0, Math.min(aux, 255)) << 8); }

    // ── Entry point ───────────────────────────────────────────────────────

    /**
     * Tokenizes one line (no line terminator) starting in {@code state} (0 = start of file). Appends spans to
     * {@code out} (sorted, non-overlapping, adjacent same-kind spans merged; gaps are TEXT). Returns the state at end of line.
     */
    static int tokenize(Lang lang, String line, int state, Spans out) {
        if (lang == null || line == null || lang == Lang.PLAIN) return 0;
        int n = Math.min(line.length(), MAX_LINE);
        try {
            return switch (lang) {
                case PLAIN -> 0;
                case PYTHON -> python(line, n, state, out);
                case JSON -> json(line, n, state, out);
                case XML, HTML -> xml(line, n, state, out);
                case CSS -> css(line, n, state, out);
                case MARKDOWN -> markdown(line, n, state, out);
                case SHELL -> shell(line, 0, n, state, out, true);
                case DOCKERFILE -> dockerfile(line, n, state, out);
                case PROPERTIES -> properties(line, n, out);
                case TOML -> toml(line, n, state, out);
                case YAML -> yaml(line, n, out);
                case SQL -> sql(line, n, state, out);
                default -> cLike(CONF.get(lang), line, n, state, out);
            };
        } catch (RuntimeException e) {
            if (strict) throw e;
            return 0; // a tokenizer bug must never take the editor down; the line just loses colour
        }
    }

    // ── Shared scanning helpers ───────────────────────────────────────────

    private static boolean isIdentStart(char c) { return c == '_' || c == '$' || Character.isLetter(c); }
    private static boolean isIdentPart(char c) { return c == '_' || c == '$' || Character.isLetterOrDigit(c); }
    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    private static boolean isHex(char c) { return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'); }
    private static boolean isSpace(char c) { return c == ' ' || c == '\t'; }

    private static boolean at(String s, int i, int n, String token) {
        int len = token.length();
        if (i < 0 || i + len > n) return false;
        return s.startsWith(token, i);
    }

    private static char charAt(String s, int i, int n) { return i >= 0 && i < n ? s.charAt(i) : '\0'; }

    private static int skipSpaces(String s, int i, int n) {
        while (i < n && isSpace(s.charAt(i))) i++;
        return i;
    }

    /** Index of the first non-space character after {@code i}, or n. */
    private static char nextNonSpace(String s, int i, int n) { return charAt(s, skipSpaces(s, i, n), n); }

    private static boolean isOperator(char c) { return "+-*/%=<>!&|^~?:".indexOf(c) >= 0; }
    private static boolean isPunct(char c) { return "(){}[];,.".indexOf(c) >= 0; }

    /** Operator or punctuation span for a single character, if it is one. */
    private static void symbol(char c, int i, Spans out) {
        if (isPunct(c)) out.add(i, i + 1, PUNCT);
        else if (isOperator(c)) out.add(i, i + 1, OPERATOR);
    }

    /** True when every letter in s[from, to) is upper case and there is at least one letter and two chars. */
    private static boolean allCaps(String s, int from, int to) {
        if (to - from < 2) return false;
        boolean letter = false;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (Character.isLowerCase(c)) return false;
            if (Character.isLetter(c)) letter = true;
        }
        return letter;
    }

    /** End of a numeric literal starting at i (digits, hex/bin/octal prefixes, separators, fraction, exponent, suffix). */
    private static int number(String s, int i, int n) {
        int j = i;
        char c = s.charAt(j);
        char next = charAt(s, j + 1, n);
        if (c == '0' && (next == 'x' || next == 'X')) {
            j += 2;
            while (j < n && (isHex(s.charAt(j)) || s.charAt(j) == '_')) j++;
        } else if (c == '0' && (next == 'b' || next == 'B' || next == 'o' || next == 'O') && isDigit(charAt(s, j + 2, n))) {
            j += 2;
            while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
        } else {
            while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
            if (j < n && s.charAt(j) == '.' && isDigit(charAt(s, j + 1, n))) {
                j++;
                while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
            }
            if (j < n && (s.charAt(j) == 'e' || s.charAt(j) == 'E')) {
                int k = j + 1;
                if (k < n && (s.charAt(k) == '+' || s.charAt(k) == '-')) k++;
                if (k < n && isDigit(s.charAt(k))) {
                    j = k;
                    while (j < n && isDigit(s.charAt(j))) j++;
                }
            }
        }
        while (j < n && Character.isLetterOrDigit(s.charAt(j))) j++; // suffixes: L f u32 i64 n UL
        return Math.max(j, i + 1);
    }

    /**
     * Scans a quoted string body from {@code from} (just after the opening quote) to its closing
     * {@code quote}, emitting STRING and ESCAPE spans (backslash escapes when {@code escapes}).
     * Returns the index just past the closing quote, or -1 when the line ends first (spans cover to n).
     */
    private static int quoted(String s, int start, int from, int n, char quote, boolean escapes, Spans out) {
        int j = from, segment = start;
        while (j < n) {
            char c = s.charAt(j);
            if (escapes && c == '\\') {
                out.add(segment, j, STRING);
                int end = escapeEnd(s, j, n);
                out.add(j, end, ESCAPE);
                j = segment = end;
                continue;
            }
            if (c == quote) {
                out.add(segment, j + 1, STRING);
                return j + 1;
            }
            j++;
        }
        out.add(segment, n, STRING);
        return -1;
    }

    /** End of a backslash escape at i: newline/tab letters, hex (x41), unicode (u0041, u{1F600}) and octal (077) forms. */
    private static int escapeEnd(String s, int i, int n) {
        int j = i + 1;
        if (j >= n) return n;
        char c = s.charAt(j);
        if (c == 'u' && charAt(s, j + 1, n) == '{') {
            int close = s.indexOf('}', j);
            return close >= 0 && close < n && close - j < 10 ? close + 1 : j + 1;
        }
        if (c == 'u' || c == 'x' || c == 'U') {
            int limit = c == 'x' ? 2 : c == 'u' ? 4 : 8, k = j + 1;
            while (k < n && k - j - 1 < limit && isHex(s.charAt(k))) k++;
            return k;
        }
        if (c >= '0' && c <= '7') {
            int k = j;
            while (k < n && k - j < 3 && s.charAt(k) >= '0' && s.charAt(k) <= '7') k++;
            return k;
        }
        return j + 1;
    }

    // ── C family ──────────────────────────────────────────────────────────

    /** Per-language switches for the shared C-family lexer. */
    private static final class Conf {
        final Set<String> keywords = new HashSet<>(), constants = new HashSet<>();
        boolean nested, triple, tripleRaw, tripleSingle, template, goRaw, rust, preprocessor, hashDirective,
                annotations, charLiterals, singleStrings, csharp, backtickIdent, cTypes;

        Conf(String keywordList, String constantList) {
            keywords.addAll(Arrays.asList(keywordList.split(" +")));
            constants.addAll(Arrays.asList(constantList.split(" +")));
        }
    }

    /** Keywords that stay keywords after a dot (Foo.class, Outer.this, outer.new Inner()). */
    private static final Set<String> MEMBER_KEYWORDS = Set.of("class", "this", "super", "new");
    /** Keywords whose following identifier is a declaration name. */
    private static final Set<String> DECLARES_FUNCTION = Set.of("fn", "fun", "func", "def", "function");
    private static final Set<String> DECLARES_TYPE = Set.of("class", "struct", "interface", "enum", "trait", "record", "object", "union", "protocol", "extension", "typealias", "namespace", "new", "extends", "implements");

    private static final EnumMap<Lang, Conf> CONF = new EnumMap<>(Lang.class);

    static {
        Conf java = new Conf("abstract assert boolean break byte case catch char class const continue default do double else enum extends final finally float for goto if implements import instanceof int interface long native new package permits private protected public record return sealed short static strictfp switch synchronized throw throws transient try var void volatile when while yield",
                "true false null this super");
        java.triple = java.charLiterals = java.annotations = true;
        CONF.put(Lang.JAVA, java);

        Conf kotlin = new Conf("abstract annotation as break by catch class companion const constructor continue crossinline do else enum external final finally for fun if import in infix init inline inner interface internal is lateinit noinline object open operator out override package private protected public reified return sealed suspend tailrec throw try typealias typeof val var vararg when where while",
                "true false null this super it");
        kotlin.triple = kotlin.tripleRaw = kotlin.charLiterals = kotlin.annotations = kotlin.nested = kotlin.backtickIdent = true;
        CONF.put(Lang.KOTLIN, kotlin);

        String js = "as async await break case catch class const continue debugger default delete do else export extends finally for from function if import in instanceof let new of return static switch throw try typeof var void while with yield";
        Conf javascript = new Conf(js, "true false null undefined NaN Infinity this super");
        javascript.template = javascript.singleStrings = javascript.annotations = true;
        CONF.put(Lang.JAVASCRIPT, javascript);

        Conf typescript = new Conf(js + " abstract accessor any asserts bigint boolean declare enum implements infer interface is keyof module namespace never number object override private protected public readonly satisfies string symbol type unique unknown",
                "true false null undefined NaN Infinity this super");
        typescript.template = typescript.singleStrings = typescript.annotations = true;
        CONF.put(Lang.TYPESCRIPT, typescript);

        String c = "auto break case char const continue default do double else enum extern float for goto if inline int long register restrict return short signed sizeof static struct switch typedef union unsigned void volatile while _Bool _Complex _Atomic _Generic _Noreturn _Static_assert _Thread_local bool";
        Conf cc = new Conf(c, "true false NULL nullptr");
        cc.preprocessor = cc.charLiterals = cc.cTypes = true;
        CONF.put(Lang.C, cc);

        Conf cpp = new Conf(c + " alignas alignof and bitand bitor catch char8_t char16_t char32_t class co_await co_return co_yield compl concept const_cast constexpr constinit decltype delete dynamic_cast explicit export final friend mutable namespace new noexcept not operator or override private protected public reinterpret_cast requires static_assert static_cast template thread_local throw try typeid typename using virtual wchar_t xor",
                "true false nullptr NULL this");
        cpp.preprocessor = cpp.charLiterals = cpp.cTypes = true;
        CONF.put(Lang.CPP, cpp);

        Conf csharp = new Conf("abstract as async await bool break byte case catch char checked class const continue decimal default delegate do double dynamic else enum event explicit extern finally fixed float for foreach get global goto if implicit in init int interface internal is lock long nameof namespace new object operator out override params partial private protected public readonly record ref required return sbyte sealed set short sizeof stackalloc static string struct switch throw try typeof uint ulong unchecked unsafe ushort using var virtual void volatile when where while yield",
                "true false null this base");
        csharp.preprocessor = csharp.charLiterals = csharp.csharp = csharp.triple = csharp.tripleRaw = true;
        CONF.put(Lang.CSHARP, csharp);

        Conf rust = new Conf("as async await break const continue crate dyn else enum extern fn for if impl in let loop match mod move mut pub ref return static struct super trait type union unsafe use where while macro_rules i8 i16 i32 i64 i128 isize u8 u16 u32 u64 u128 usize f32 f64 bool char str",
                "true false self");
        rust.rust = rust.nested = rust.charLiterals = true;
        CONF.put(Lang.RUST, rust);

        Conf go = new Conf("break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var any bool byte complex64 complex128 error float32 float64 int int8 int16 int32 int64 rune string uint uint8 uint16 uint32 uint64 uintptr",
                "true false nil iota");
        go.goRaw = go.charLiterals = true;
        CONF.put(Lang.GO, go);

        Conf swift = new Conf("any as associatedtype async await break case catch class continue convenience default defer deinit do dynamic else enum extension fallthrough fileprivate final for func guard if import in indirect init inout internal is lazy let mutating nonmutating open operator override precedencegroup private protocol public repeat required rethrows return some static struct subscript switch throw throws try typealias unowned var weak where while",
                "true false nil self super");
        swift.triple = swift.nested = swift.hashDirective = swift.annotations = swift.backtickIdent = true;
        CONF.put(Lang.SWIFT, swift);

        Conf scala = new Conf("abstract case catch class def do else enum export extends extension final finally for forSome given if implicit import lazy match new object override package private protected return sealed then throw trait try type using val var while with yield",
                "true false null this super");
        scala.triple = scala.tripleRaw = scala.nested = scala.charLiterals = scala.annotations = scala.backtickIdent = true;
        CONF.put(Lang.SCALA, scala);

        Conf groovy = new Conf("abstract as assert boolean break byte case catch char class const continue def default do double else enum extends final finally float for goto if implements import in instanceof int interface long native new package private protected public return short static strictfp switch synchronized throw throws trait transient try var void volatile while",
                "true false null this super it");
        groovy.triple = groovy.tripleSingle = groovy.singleStrings = groovy.annotations = true;
        CONF.put(Lang.GROOVY, groovy);

        Conf dart = new Conf("abstract as assert async await base break case catch class const continue covariant default deferred do dynamic else enum export extends extension external factory final finally for if implements import in interface is late library mixin new on operator part required rethrow return sealed static switch sync throw try typedef var void when while with yield int double num bool",
                "true false null this super");
        dart.triple = dart.tripleSingle = dart.singleStrings = dart.annotations = true;
        CONF.put(Lang.DART, dart);
    }

    /** A language's keywords and constant words, for completion; empty for languages without a list. */
    static Set<String> keywords(Lang lang) {
        Conf c = CONF.get(lang);
        if (c != null) {
            Set<String> out = new TreeSet<>(c.keywords);
            out.addAll(c.constants);
            out.remove("");
            return out;
        }
        return switch (lang) {
            case PYTHON -> { Set<String> out = new TreeSet<>(PY_KEYWORDS); out.addAll(PY_CONSTANTS); yield out; }
            case SHELL -> new TreeSet<>(SH_KEYWORDS);
            case SQL -> new TreeSet<>(SQL_KEYWORDS);
            default -> Set.of();
        };
    }

    private static int cLike(Conf c, String s, int n, int state, Spans out) {
        int i = 0, mode = mode(state), aux = aux(state);
        // Finish a construct carried over from the previous line.
        switch (mode) {
            case M_BLOCK -> {
                long r = blockComment(s, 0, n, Math.max(1, aux), c.nested);
                int end = (int) (r >>> 32), depth = (int) r;
                out.add(0, end, COMMENT);
                if (depth > 0) return state(M_BLOCK, depth);
                i = end;
            }
            case M_TRIPLE_DQ, M_TRIPLE_SQ -> {
                int end = triple(s, 0, 0, n, mode == M_TRIPLE_DQ ? '"' : '\'', !c.tripleRaw, out);
                if (end < 0) return state(mode, 0);
                i = end;
            }
            case M_TEMPLATE -> {
                int end = template(s, 0, 0, n, out);
                if (end < 0) return state(M_TEMPLATE, 0);
                i = end;
            }
            case M_GO_RAW -> {
                int close = s.indexOf('`');
                if (close < 0 || close >= n) { out.add(0, n, STRING); return state(M_GO_RAW, 0); }
                out.add(0, close + 1, STRING);
                i = close + 1;
            }
            case M_RUST_RAW -> {
                int end = rawEnd(s, 0, n, aux);
                if (end < 0) { out.add(0, n, STRING); return state(M_RUST_RAW, aux); }
                out.add(0, end, STRING);
                i = end;
            }
            case M_RUST_STR -> {
                int end = quoted(s, 0, 0, n, '"', true, out);
                if (end < 0) return state(M_RUST_STR, 0);
                i = end;
            }
            case M_CS_VERBATIM -> {
                int end = verbatim(s, 0, 0, n, out);
                if (end < 0) return state(M_CS_VERBATIM, 0);
                i = end;
            }
            default -> { }
        }

        int indent = skipSpaces(s, 0, n);
        int pending = -1;     // kind for the identifier right after fn/class/...
        char previous = '\0'; // last non-space character consumed
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);

            if (ch == '#' && i == indent && c.preprocessor) {
                int comment = s.indexOf("//", i);
                int end = comment >= 0 && comment < n ? comment : n;
                out.add(i, end, ANNOTATION);
                out.add(end, n, COMMENT);
                return 0;
            }
            if (ch == '/' && next == '/') { out.add(i, n, COMMENT); return 0; }
            if (ch == '/' && next == '*') {
                long r = blockComment(s, i + 2, n, 1, c.nested);
                int end = (int) (r >>> 32), depth = (int) r;
                out.add(i, end, COMMENT);
                if (depth > 0) return state(M_BLOCK, depth);
                i = end;
                continue;
            }
            if (c.rust && ch == '#' && (next == '[' || (next == '!' && charAt(s, i + 2, n) == '['))) {
                int end = bracketEnd(s, i, n);
                out.add(i, end, ANNOTATION);
                i = end;
                pending = -1;
                continue;
            }
            if (c.hashDirective && ch == '#' && isIdentStart(next)) {
                int j = i + 1;
                while (j < n && isIdentPart(s.charAt(j))) j++;
                out.add(i, j, ANNOTATION);
                i = j;
                continue;
            }
            if (c.annotations && ch == '@' && isIdentStart(next)) {
                int j = i + 1;
                while (j < n && (isIdentPart(s.charAt(j)) || (s.charAt(j) == '.' && isIdentStart(charAt(s, j + 1, n))))) j++;
                out.add(i, j, ANNOTATION);
                i = j;
                previous = 'a';
                continue;
            }
            if (c.csharp && (ch == '@' || ch == '$')) {
                int j = i;
                boolean verbatim = false;
                while (j < n && j - i < 3 && (s.charAt(j) == '@' || s.charAt(j) == '$')) { if (s.charAt(j) == '@') verbatim = true; j++; }
                if (charAt(s, j, n) == '"') {
                    int end = verbatim ? verbatim(s, i, j + 1, n, out) : quoted(s, i, j + 1, n, '"', true, out);
                    if (end < 0) return verbatim ? state(M_CS_VERBATIM, 0) : 0;
                    i = end;
                    previous = '"';
                    continue;
                }
                if (ch == '@') { i++; continue; } // @identifier
            }
            if (ch == '"') {
                if (c.triple && at(s, i, n, "\"\"\"")) {
                    int end = triple(s, i, i + 3, n, '"', !c.tripleRaw, out);
                    if (end < 0) return state(M_TRIPLE_DQ, 0);
                    i = end;
                } else {
                    int end = quoted(s, i, i + 1, n, '"', true, out);
                    if (end < 0) return c.rust ? state(M_RUST_STR, 0) : 0;
                    i = end;
                }
                previous = '"';
                pending = -1;
                continue;
            }
            if (ch == '\'') {
                if (c.tripleSingle && at(s, i, n, "'''")) {
                    int end = triple(s, i, i + 3, n, '\'', true, out);
                    if (end < 0) return state(M_TRIPLE_SQ, 0);
                    i = end;
                    continue;
                }
                if (c.singleStrings) {
                    int end = quoted(s, i, i + 1, n, '\'', true, out);
                    if (end < 0) return 0;
                    i = end;
                    previous = '"';
                    continue;
                }
                if (c.charLiterals || c.rust) {
                    int end = charLiteral(s, i, n);
                    if (end > 0) {
                        quoted(s, i, i + 1, end, '\'', true, out);
                        i = end;
                        previous = '"';
                        continue;
                    }
                    if (isIdentStart(next)) { // Rust lifetime / Scala symbol
                        int j = i + 1;
                        while (j < n && isIdentPart(s.charAt(j))) j++;
                        out.add(i, j, ANNOTATION);
                        i = j;
                        continue;
                    }
                }
                i++;
                continue;
            }
            if (ch == '`') {
                if (c.template) {
                    int end = template(s, i, i + 1, n, out);
                    if (end < 0) return state(M_TEMPLATE, 0);
                    i = end;
                    continue;
                }
                int close = s.indexOf('`', i + 1);
                if (c.goRaw) {
                    if (close < 0 || close >= n) { out.add(i, n, STRING); return state(M_GO_RAW, 0); }
                    out.add(i, close + 1, STRING);
                }
                i = close < 0 || close >= n ? n : close + 1; // quoted identifier in Kotlin/Swift/Scala
                continue;
            }
            if (c.rust && (ch == 'r' || ch == 'b')) {
                int j = i + (ch == 'b' && next == 'r' ? 2 : 1);
                if (ch == 'r' || j == i + 2) {
                    int k = j;
                    while (k < n && s.charAt(k) == '#') k++;
                    if (charAt(s, k, n) == '"') {
                        int hashes = Math.min(255, k - j), end = rawEnd(s, k + 1, n, hashes);
                        if (end < 0) { out.add(i, n, STRING); return state(M_RUST_RAW, hashes); }
                        out.add(i, end, STRING);
                        i = end;
                        continue;
                    }
                }
                if (ch == 'b' && next == '"') {
                    int end = quoted(s, i, i + 2, n, '"', true, out);
                    if (end < 0) return state(M_RUST_STR, 0);
                    i = end;
                    continue;
                }
                if (ch == 'b' && next == '\'') {
                    int end = charLiteral(s, i + 1, n);
                    if (end > 0) { quoted(s, i, i + 2, end, '\'', true, out); i = end; continue; }
                }
            }
            if (isDigit(ch) || (ch == '.' && isDigit(next) && (i == 0 || !isIdentPart(s.charAt(i - 1))))) {
                int end = number(s, i, n);
                out.add(i, end, NUMBER);
                i = end;
                previous = '0';
                pending = -1;
                continue;
            }
            if (isIdentStart(ch)) {
                int j = i + 1;
                while (j < n && isIdentPart(s.charAt(j))) j++;
                String word = s.substring(i, j);
                boolean member = previous == '.';
                char after = nextNonSpace(s, j, n);
                boolean upper = Character.isUpperCase(ch);
                int kind = TEXT, end = j;
                if ((!member || MEMBER_KEYWORDS.contains(word)) && c.keywords.contains(word)) {
                    kind = KEYWORD;
                    pending = DECLARES_FUNCTION.contains(word) ? FUNCTION : DECLARES_TYPE.contains(word) ? TYPE : -1;
                } else {
                    if (c.constants.contains(word)) kind = CONSTANT;
                    else if (c.rust && after == '!' && "([{".indexOf(charAt(s, skipSpaces(s, j, n) + 1, n)) >= 0) {
                        kind = FUNCTION;
                        end = skipSpaces(s, j, n) + 1;
                    } else if (pending == TYPE || (pending == FUNCTION && !upper)) kind = pending;
                    else if (after == '(') kind = FUNCTION;
                    else if (allCaps(s, i, j)) kind = CONSTANT;
                    else if (upper) kind = TYPE;
                    else if (c.cTypes && word.endsWith("_t") && word.length() > 2) kind = TYPE;
                    pending = -1;
                }
                out.add(i, end, kind);
                i = end;
                previous = 'a';
                continue;
            }
            symbol(ch, i, out);
            if (!isSpace(ch)) previous = ch;
            pending = -1;
            i++;
        }
        return 0;
    }

    /** Scans a block comment body; returns (end index << 32) | remaining depth (0 when closed). */
    private static long blockComment(String s, int from, int n, int depth, boolean nested) {
        int j = from;
        while (j < n) {
            char ch = s.charAt(j);
            if (ch == '*' && j + 1 < n && s.charAt(j + 1) == '/') {
                j += 2;
                if (!nested || --depth <= 0) return (long) j << 32;
                continue;
            }
            if (nested && ch == '/' && j + 1 < n && s.charAt(j + 1) == '*') {
                j += 2;
                depth = Math.min(depth + 1, 255);
                continue;
            }
            j++;
        }
        return ((long) n << 32) | Math.max(1, depth);
    }

    /** Triple-quoted body from {@code from}; returns the index past the closing delimiter, or -1 when the line ends first. */
    private static int triple(String s, int start, int from, int n, char quote, boolean escapes, Spans out) {
        int j = from, segment = start;
        while (j < n) {
            char ch = s.charAt(j);
            if (escapes && ch == '\\') {
                out.add(segment, j, STRING);
                int end = escapeEnd(s, j, n);
                out.add(j, end, ESCAPE);
                j = segment = end;
                continue;
            }
            if (ch == quote && j + 2 < n && s.charAt(j + 1) == quote && s.charAt(j + 2) == quote) {
                int end = j + 3;
                while (end < n && s.charAt(end) == quote && end - j < 5) end++;
                out.add(segment, end, STRING);
                return end;
            }
            j++;
        }
        out.add(segment, n, STRING);
        return -1;
    }

    /** JS/TS template literal body; {@code ${...}} on the same line is shown as an interpolation. */
    private static int template(String s, int start, int from, int n, Spans out) {
        int j = from, segment = start;
        while (j < n) {
            char ch = s.charAt(j);
            if (ch == '\\') {
                out.add(segment, j, STRING);
                int end = escapeEnd(s, j, n);
                out.add(j, end, ESCAPE);
                j = segment = end;
                continue;
            }
            if (ch == '`') {
                out.add(segment, j + 1, STRING);
                return j + 1;
            }
            if (ch == '$' && j + 1 < n && s.charAt(j + 1) == '{') {
                out.add(segment, j, STRING);
                int depth = 0, k = j + 1;
                for (; k < n; k++) {
                    char d = s.charAt(k);
                    if (d == '{') depth++;
                    else if (d == '}' && --depth == 0) break;
                }
                out.add(j, j + 2, PUNCT);
                out.add(j + 2, Math.min(k, n), VARIABLE);
                if (k < n) out.add(k, k + 1, PUNCT);
                j = segment = Math.min(n, k + 1);
                continue;
            }
            j++;
        }
        out.add(segment, n, STRING);
        return -1;
    }

    /** C# verbatim string body ({@code ""} is an escaped quote). */
    private static int verbatim(String s, int start, int from, int n, Spans out) {
        int j = from, segment = start;
        while (j < n) {
            if (s.charAt(j) == '"') {
                if (j + 1 < n && s.charAt(j + 1) == '"') {
                    out.add(segment, j, STRING);
                    out.add(j, j + 2, ESCAPE);
                    j = segment = j + 2;
                    continue;
                }
                out.add(segment, j + 1, STRING);
                return j + 1;
            }
            j++;
        }
        out.add(segment, n, STRING);
        return -1;
    }

    /** End of a Rust raw string body closed by {@code "} plus {@code hashes} hash signs, or -1. */
    private static int rawEnd(String s, int from, int n, int hashes) {
        for (int j = from; j < n; j++) {
            if (s.charAt(j) != '"') continue;
            int k = j + 1, count = 0;
            while (k < n && count < hashes && s.charAt(k) == '#') { k++; count++; }
            if (count == hashes) return k;
        }
        return -1;
    }

    /** End of a character literal starting at the quote at i, or -1 when it is not one. */
    private static int charLiteral(String s, int i, int n) {
        char c1 = charAt(s, i + 1, n);
        if (i + 1 >= n || c1 == '\'') return -1;
        if (c1 == '\\') {
            for (int k = i + 3; k < n && k < i + 14; k++) if (s.charAt(k) == '\'') return k + 1;
            return -1;
        }
        int k = i + 1 + (Character.isHighSurrogate(c1) ? 2 : 1);
        return k < n && s.charAt(k) == '\'' ? k + 1 : -1;
    }

    /** End of a bracketed group starting at i (Rust attributes), or n when unclosed. */
    private static int bracketEnd(String s, int i, int n) {
        int depth = 0;
        boolean string = false;
        for (int j = i; j < n; j++) {
            char ch = s.charAt(j);
            if (string) {
                if (ch == '\\') j++;
                else if (ch == '"') string = false;
            } else if (ch == '"') string = true;
            else if (ch == '[') depth++;
            else if (ch == ']' && --depth == 0) return j + 1;
        }
        return n;
    }

    // ── Python ────────────────────────────────────────────────────────────

    private static final Set<String> PY_KEYWORDS = Set.of("and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del",
            "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal", "not", "or",
            "pass", "raise", "return", "try", "while", "with", "yield", "match", "case");
    private static final Set<String> PY_CONSTANTS = Set.of("True", "False", "None", "self", "cls", "NotImplemented", "Ellipsis");

    private static int python(String s, int n, int state, Spans out) {
        int i = 0, mode = mode(state);
        if (mode == M_TRIPLE_DQ || mode == M_TRIPLE_SQ) {
            int end = triple(s, 0, 0, n, mode == M_TRIPLE_DQ ? '"' : '\'', aux(state) == 0, out);
            if (end < 0) return state(mode, aux(state));
            i = end;
        }
        int indent = skipSpaces(s, 0, n), pending = -1;
        char previous = '\0';
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);
            if (ch == '#') { out.add(i, n, COMMENT); return 0; }
            if (ch == '@' && i == indent && isIdentStart(next)) {
                int j = i + 1;
                while (j < n && (isIdentPart(s.charAt(j)) || s.charAt(j) == '.')) j++;
                out.add(i, j, ANNOTATION);
                i = j;
                continue;
            }
            int quoteAt = -1;
            if (ch == '"' || ch == '\'') quoteAt = i;
            else if ("rRbBuUfF".indexOf(ch) >= 0 && (i == 0 || !isIdentPart(s.charAt(i - 1)))) {
                if (next == '"' || next == '\'') quoteAt = i + 1;
                else if ("rRbBfF".indexOf(next) >= 0 && Character.toLowerCase(next) != Character.toLowerCase(ch)) {
                    char third = charAt(s, i + 2, n);
                    if (third == '"' || third == '\'') quoteAt = i + 2;
                }
            }
            if (quoteAt >= 0) {
                boolean raw = false;
                for (int k = i; k < quoteAt; k++) if (s.charAt(k) == 'r' || s.charAt(k) == 'R') raw = true;
                char q = s.charAt(quoteAt);
                if (at(s, quoteAt, n, q == '"' ? "\"\"\"" : "'''")) {
                    int end = triple(s, i, quoteAt + 3, n, q, !raw, out);
                    if (end < 0) return state(q == '"' ? M_TRIPLE_DQ : M_TRIPLE_SQ, raw ? 1 : 0);
                    i = end;
                } else {
                    int end = quoted(s, i, quoteAt + 1, n, q, !raw, out);
                    if (end < 0) return 0;
                    i = end;
                }
                previous = '"';
                pending = -1;
                continue;
            }
            if (isDigit(ch) || (ch == '.' && isDigit(next) && (i == 0 || !isIdentPart(s.charAt(i - 1))))) {
                int end = number(s, i, n);
                out.add(i, end, NUMBER);
                i = end;
                previous = '0';
                continue;
            }
            if (ch != '$' && isIdentStart(ch)) {
                int j = i + 1;
                while (j < n && s.charAt(j) != '$' && isIdentPart(s.charAt(j))) j++;
                String word = s.substring(i, j);
                char after = nextNonSpace(s, j, n);
                boolean soft = word.equals("match") || word.equals("case");
                boolean keyword = previous != '.' && PY_KEYWORDS.contains(word)
                        && (!soft || (i == indent && "(=.:,)".indexOf(after) < 0 && after != '\0'));
                int kind = TEXT;
                if (keyword) {
                    kind = KEYWORD;
                    pending = word.equals("def") ? FUNCTION : word.equals("class") ? TYPE : -1;
                } else {
                    if (PY_CONSTANTS.contains(word)) kind = CONSTANT;
                    else if (pending >= 0) kind = pending;
                    else if (after == '(') kind = FUNCTION;
                    else if (allCaps(s, i, j)) kind = CONSTANT;
                    else if (Character.isUpperCase(ch)) kind = TYPE;
                    pending = -1;
                }
                out.add(i, j, kind);
                i = j;
                previous = 'a';
                continue;
            }
            if (ch == '@') out.add(i, i + 1, OPERATOR);
            else symbol(ch, i, out);
            previous = ch;
            pending = -1;
            i++;
        }
        return 0;
    }

    // ── JSON ──────────────────────────────────────────────────────────────

    private static int json(String s, int n, int state, Spans out) {
        int i = 0;
        if (mode(state) == M_BLOCK) {
            long r = blockComment(s, 0, n, 1, false);
            int end = (int) (r >>> 32);
            out.add(0, end, COMMENT);
            if ((int) r > 0) return state(M_BLOCK, 1);
            i = end;
        }
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);
            if (ch == '/' && next == '/') { out.add(i, n, COMMENT); return 0; }
            if (ch == '/' && next == '*') {
                long r = blockComment(s, i + 2, n, 1, false);
                int end = (int) (r >>> 32);
                out.add(i, end, COMMENT);
                if ((int) r > 0) return state(M_BLOCK, 1);
                i = end;
                continue;
            }
            if (ch == '"' || ch == '\'') {
                int end = stringEnd(s, i + 1, n, ch);
                if (nextNonSpace(s, end, n) == ':') out.add(i, end, PROPERTY);
                else quoted(s, i, i + 1, end, ch, true, out);
                i = end;
                continue;
            }
            if (isDigit(ch) || ((ch == '-' || ch == '+') && isDigit(next))) {
                int end = number(s, isDigit(ch) ? i : i + 1, n);
                out.add(i, end, NUMBER);
                i = end;
                continue;
            }
            if (isIdentStart(ch)) {
                int j = i + 1;
                while (j < n && isIdentPart(s.charAt(j))) j++;
                String word = s.substring(i, j);
                if (word.equals("true") || word.equals("false") || word.equals("null") || word.equals("NaN") || word.equals("Infinity")) out.add(i, j, CONSTANT);
                else if (nextNonSpace(s, j, n) == ':') out.add(i, j, PROPERTY);
                i = j;
                continue;
            }
            if ("{}[],:".indexOf(ch) >= 0) out.add(i, i + 1, PUNCT);
            i++;
        }
        return 0;
    }

    /** Index just past the closing quote of a backslash-escaped string body, or n. */
    private static int stringEnd(String s, int from, int n, char quote) {
        for (int j = from; j < n; j++) {
            char c = s.charAt(j);
            if (c == '\\') j++;
            else if (c == quote) return j + 1;
        }
        return n;
    }

    // ── SQL ───────────────────────────────────────────────────────────────

    private static final Set<String> SQL_KEYWORDS = Set.of("select", "from", "where", "and", "or", "not", "insert", "into", "values",
            "update", "set", "delete", "create", "table", "drop", "alter", "add", "column", "index", "primary", "key", "foreign",
            "references", "join", "inner", "left", "right", "outer", "full", "cross", "on", "as", "distinct", "group", "by", "order",
            "having", "limit", "offset", "union", "all", "exists", "in", "is", "like", "ilike", "between", "case", "when", "then", "else",
            "end", "begin", "commit", "rollback", "transaction", "view", "trigger", "procedure", "function", "returns", "return",
            "declare", "if", "unique", "default", "check", "constraint", "cascade", "asc", "desc", "with", "recursive", "over",
            "partition", "window", "using", "natural", "grant", "revoke", "database", "schema", "replace", "temporary", "temp",
            "explain", "analyze", "vacuum", "pragma", "returning", "conflict", "do", "nothing", "int", "integer", "bigint", "smallint",
            "varchar", "char", "text", "boolean", "bool", "date", "time", "timestamp", "float", "double", "real", "decimal", "numeric",
            "serial", "bigserial", "blob", "json", "jsonb", "uuid", "auto_increment", "autoincrement");

    private static int sql(String s, int n, int state, Spans out) {
        int i = 0;
        if (mode(state) == M_BLOCK) {
            long r = blockComment(s, 0, n, 1, false);
            int end = (int) (r >>> 32);
            out.add(0, end, COMMENT);
            if ((int) r > 0) return state(M_BLOCK, 1);
            i = end;
        }
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);
            if (ch == '-' && next == '-') { out.add(i, n, COMMENT); return 0; }
            if (ch == '/' && next == '*') {
                long r = blockComment(s, i + 2, n, 1, false);
                int end = (int) (r >>> 32);
                out.add(i, end, COMMENT);
                if ((int) r > 0) return state(M_BLOCK, 1);
                i = end;
                continue;
            }
            if (ch == '\'') {
                int j = i + 1;
                while (j < n) {
                    if (s.charAt(j) == '\'') {
                        if (j + 1 < n && s.charAt(j + 1) == '\'') { j += 2; continue; }
                        j++;
                        break;
                    }
                    j++;
                }
                out.add(i, j, STRING);
                i = j;
                continue;
            }
            if (ch == '"' || ch == '`') {
                int close = s.indexOf(ch, i + 1);
                int end = close < 0 || close >= n ? n : close + 1;
                out.add(i, end, PROPERTY);
                i = end;
                continue;
            }
            if ((ch == '@' || ch == ':' || ch == '$') && (isIdentStart(next) || isDigit(next))) {
                int j = i + 1;
                while (j < n && isIdentPart(s.charAt(j))) j++;
                out.add(i, j, VARIABLE);
                i = j;
                continue;
            }
            if (isDigit(ch)) {
                int end = number(s, i, n);
                out.add(i, end, NUMBER);
                i = end;
                continue;
            }
            if (isIdentStart(ch)) {
                int j = i + 1;
                while (j < n && isIdentPart(s.charAt(j))) j++;
                String word = s.substring(i, j).toLowerCase(Locale.ROOT);
                if (word.equals("null") || word.equals("true") || word.equals("false")) out.add(i, j, CONSTANT);
                else if (SQL_KEYWORDS.contains(word)) out.add(i, j, KEYWORD);
                else if (nextNonSpace(s, j, n) == '(') out.add(i, j, FUNCTION);
                i = j;
                continue;
            }
            symbol(ch, i, out);
            i++;
        }
        return 0;
    }

    // ── XML / HTML ────────────────────────────────────────────────────────

    private static boolean isNameChar(char c) { return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == ':' || c == '.'; }

    private static int xml(String s, int n, int state, Spans out) {
        int i = 0, mode = mode(state), aux = aux(state);
        if (mode != M_XML_COMMENT && mode != M_CDATA && mode != M_DECL && mode != M_TAG) { mode = M_NORMAL; aux = 0; }
        while (i < n) {
            switch (mode) {
                case M_XML_COMMENT -> {
                    int close = s.indexOf("-->", i);
                    if (close < 0 || close + 3 > n) { out.add(i, n, COMMENT); return state(M_XML_COMMENT, 0); }
                    out.add(i, close + 3, COMMENT);
                    i = close + 3;
                    mode = M_NORMAL;
                }
                case M_CDATA -> {
                    int close = s.indexOf("]]>", i);
                    if (close < 0 || close + 3 > n) { out.add(i, n, STRING); return state(M_CDATA, 0); }
                    out.add(i, close, STRING);
                    out.add(close, close + 3, PUNCT);
                    i = close + 3;
                    mode = M_NORMAL;
                }
                case M_DECL -> {
                    int close = s.indexOf('>', i);
                    if (close < 0 || close >= n) { out.add(i, n, ANNOTATION); return state(M_DECL, 0); }
                    out.add(i, close + 1, ANNOTATION);
                    i = close + 1;
                    mode = M_NORMAL;
                }
                case M_TAG -> {
                    if (aux == 1 || aux == 2) { // inside a quoted attribute value
                        int close = s.indexOf(aux == 1 ? '"' : '\'', i);
                        if (close < 0 || close >= n) { out.add(i, n, STRING); return state(M_TAG, aux); }
                        out.add(i, close + 1, STRING);
                        i = close + 1;
                        aux = 0;
                        continue;
                    }
                    char ch = s.charAt(i);
                    if (isSpace(ch)) i++;
                    else if (ch == '>') { out.add(i, i + 1, PUNCT); i++; mode = M_NORMAL; }
                    else if (ch == '/' && charAt(s, i + 1, n) == '>') { out.add(i, i + 2, PUNCT); i += 2; mode = M_NORMAL; }
                    else if (ch == '=') { out.add(i, i + 1, OPERATOR); i++; }
                    else if (ch == '"' || ch == '\'') { out.add(i, i + 1, STRING); aux = ch == '"' ? 1 : 2; i++; }
                    else if (ch == '<') mode = M_NORMAL; // malformed: a new tag starts
                    else if (isNameChar(ch) || ch == '@' || ch == '#' || ch == '*' || ch == '[' || ch == '(') {
                        int j = i + 1;
                        while (j < n && (isNameChar(s.charAt(j)) || "@#*[]()".indexOf(s.charAt(j)) >= 0)) j++;
                        out.add(i, j, ATTR);
                        i = j;
                    } else i++;
                }
                default -> {
                    char ch = s.charAt(i);
                    char next = charAt(s, i + 1, n);
                    if (ch == '<') {
                        if (at(s, i, n, "<!--")) { out.add(i, i + 4, COMMENT); i += 4; mode = M_XML_COMMENT; continue; }
                        if (at(s, i, n, "<![CDATA[")) { out.add(i, i + 9, PUNCT); i += 9; mode = M_CDATA; continue; }
                        if (next == '?' || next == '!') { out.add(i, i + 2, ANNOTATION); i += 2; mode = M_DECL; continue; }
                        int j = i + 1;
                        if (charAt(s, j, n) == '/') j++;
                        if (j < n && (Character.isLetter(s.charAt(j)) || s.charAt(j) == '_')) {
                            out.add(i, j, PUNCT);
                            int k = j;
                            while (k < n && isNameChar(s.charAt(k))) k++;
                            out.add(j, k, TAG);
                            i = k;
                            mode = M_TAG;
                            aux = 0;
                            continue;
                        }
                        i++;
                        continue;
                    }
                    if (ch == '&') {
                        int j = i + 1;
                        while (j < n && j - i < 12 && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '#')) j++;
                        if (j > i + 1 && charAt(s, j, n) == ';') { out.add(i, j + 1, ESCAPE); i = j + 1; continue; }
                    }
                    i++;
                }
            }
        }
        return mode == M_NORMAL ? 0 : state(mode, aux);
    }

    // ── CSS / SCSS ────────────────────────────────────────────────────────

    private static int css(String s, int n, int state, Spans out) {
        int i = 0, depth = aux(state), parens = 0;
        if (mode(state) == M_BLOCK) {
            long r = blockComment(s, 0, n, 1, false);
            int end = (int) (r >>> 32);
            out.add(0, end, COMMENT);
            if ((int) r > 0) return state(M_BLOCK, depth);
            i = end;
        }
        boolean value = false, afterProperty = false;
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);
            if (ch == '/' && next == '*') {
                long r = blockComment(s, i + 2, n, 1, false);
                int end = (int) (r >>> 32);
                out.add(i, end, COMMENT);
                if ((int) r > 0) return state(M_BLOCK, depth);
                i = end;
                continue;
            }
            if (ch == '/' && next == '/' && (i == 0 || s.charAt(i - 1) != ':')) { out.add(i, n, COMMENT); break; }
            if (ch == '"' || ch == '\'') {
                int end = quoted(s, i, i + 1, n, ch, true, out);
                i = end < 0 ? n : end;
                continue;
            }
            if (ch == '{' || ch == '}' || ch == ';') {
                out.add(i, i + 1, PUNCT);
                if (ch == '{') depth = Math.min(depth + 1, 255);
                else if (ch == '}') depth = Math.max(depth - 1, 0);
                value = afterProperty = false;
                i++;
                continue;
            }
            if (ch == '@' && isIdentStart(next)) {
                int j = cssIdent(s, i + 1, n);
                out.add(i, j, ANNOTATION);
                i = j;
                continue;
            }
            if ((ch == '$' && isIdentStart(next)) || (ch == '-' && next == '-')) {
                int j = cssIdent(s, i + 1, n);
                out.add(i, j, VARIABLE);
                if (!value && nextNonSpace(s, j, n) == ':') afterProperty = true;
                i = j;
                continue;
            }
            if (ch == '!' && Character.isLetter(next)) {
                int j = cssIdent(s, i + 1, n);
                out.add(i, j, KEYWORD);
                i = j;
                continue;
            }
            if (value) {
                if (ch == '#' && isHex(next)) {
                    int j = i + 1;
                    while (j < n && Character.isLetterOrDigit(s.charAt(j))) j++;
                    out.add(i, j, NUMBER);
                    i = j;
                } else if (isDigit(ch) || (ch == '.' && isDigit(next)) || ((ch == '-' || ch == '+') && (isDigit(next) || (next == '.' && isDigit(charAt(s, i + 2, n)))))) {
                    int j = i + 1;
                    while (j < n && (isDigit(s.charAt(j)) || s.charAt(j) == '.')) j++;
                    while (j < n && (Character.isLetter(s.charAt(j)) || s.charAt(j) == '%')) j++;
                    out.add(i, j, NUMBER);
                    i = j;
                } else if (isIdentStart(ch) || ch == '-') {
                    int j = cssIdent(s, i + 1, n);
                    if (charAt(s, j, n) == '(') out.add(i, j, FUNCTION);
                    i = j;
                } else {
                    if (ch == '(') parens++;
                    else if (ch == ')') parens = Math.max(0, parens - 1);
                    symbol(ch, i, out);
                    i++;
                }
                continue;
            }
            if (isIdentStart(ch) || (ch == '-' && Character.isLetter(next))) {
                int j = cssIdent(s, i + 1, n);
                if (nextNonSpace(s, j, n) == ':' && (parens > 0 || (depth > 0 && declaration(s, j, n)))) {
                    out.add(i, j, PROPERTY);
                    afterProperty = true;
                } else out.add(i, j, TAG);
                i = j;
                continue;
            }
            if ((ch == '.' || ch == '#') && (isIdentStart(next) || next == '-')) {
                int j = cssIdent(s, i + 1, n);
                out.add(i, j, TYPE);
                i = j;
                continue;
            }
            if (ch == ':') {
                if (afterProperty) {
                    out.add(i, i + 1, PUNCT);
                    value = true;
                    afterProperty = false;
                    i++;
                } else {
                    int j = i + 1;
                    if (charAt(s, j, n) == ':') j++;
                    int k = cssIdent(s, j, n);
                    out.add(i, Math.max(k, j), KEYWORD);
                    i = Math.max(k, i + 1);
                }
                continue;
            }
            if (ch == '[') {
                int close = s.indexOf(']', i);
                int end = close < 0 || close >= n ? n : close + 1;
                out.add(i, end, ATTR);
                i = end;
                continue;
            }
            if (ch == '(') parens++;
            else if (ch == ')') parens = Math.max(0, parens - 1);
            if (ch == '&' || ch == '>' || ch == '+' || ch == '~' || ch == '*') out.add(i, i + 1, OPERATOR);
            else symbol(ch, i, out);
            i++;
        }
        return depth == 0 ? 0 : state(M_NORMAL, depth);
    }

    private static int cssIdent(String s, int j, int n) {
        while (j < n && (isIdentPart(s.charAt(j)) || s.charAt(j) == '-')) j++;
        return j;
    }

    /** After {@code name}: a colon starts a declaration unless a '{' opens before the next ';' (a nested selector). */
    private static boolean declaration(String s, int from, int n) {
        for (int j = from; j < n; j++) {
            char c = s.charAt(j);
            if (c == ';' || c == '}') return true;
            if (c == '{') return false;
        }
        return true;
    }

    // ── Markdown ──────────────────────────────────────────────────────────

    private static final Lang[] LANGS = Lang.values();

    private static int markdown(String s, int n, int state, Spans out) {
        int indent = skipSpaces(s, 0, n);
        if (mode(state) == M_FENCE) {
            boolean tilde = ((state >>> 8) & 1) != 0;
            int ordinal = (state >>> 9) & 0x1F;
            Lang inner = ordinal < LANGS.length ? LANGS[ordinal] : Lang.PLAIN;
            if (indent <= 3 && fenceClose(s, indent, n, tilde ? '~' : '`')) {
                out.add(indent, n, PUNCT);
                return 0;
            }
            if (inner == Lang.PLAIN || inner == Lang.MARKDOWN) return state;
            int innerState = tokenize(inner, s, (state >>> 14) & 0xFFFF, out);
            if (innerState < 0 || innerState > 0xFFFF) innerState = 0;
            return M_FENCE | (tilde ? 1 << 8 : 0) | (ordinal << 9) | (innerState << 14);
        }
        char first = charAt(s, indent, n);
        if (indent <= 3 && (first == '`' || first == '~')) {
            int j = indent;
            while (j < n && s.charAt(j) == first) j++;
            int backtick = first == '`' ? s.indexOf('`', j) : -1;
            if (j - indent >= 3 && (backtick < 0 || backtick >= n)) {
                out.add(indent, j, PUNCT);
                int k = skipSpaces(s, j, n), e = k;
                while (e < n && !isSpace(s.charAt(e)) && s.charAt(e) != '{' && s.charAt(e) != ',') e++;
                out.add(k, e, KEYWORD);
                Lang inner = fenceLang(s.substring(k, e));
                return M_FENCE | (first == '~' ? 1 << 8 : 0) | (inner.ordinal() << 9);
            }
        }
        if (first == '#') {
            int j = indent;
            while (j < n && s.charAt(j) == '#') j++;
            if (j - indent <= 6 && (j == n || isSpace(s.charAt(j)))) { out.add(indent, n, HEADING); return 0; }
        }
        if (first == '>') { out.add(indent, n, COMMENT); return 0; }
        if (first == '-' || first == '*' || first == '_' || first == '=') {
            int count = 0;
            boolean rule = true;
            for (int j = indent; j < n; j++) {
                char c = s.charAt(j);
                if (c == first) count++;
                else if (!isSpace(c)) { rule = false; break; }
            }
            if (rule && (count >= 3 || (first == '=' && count >= 1))) { out.add(indent, n, PUNCT); return 0; }
        }
        int i = indent;
        char next = charAt(s, indent + 1, n);
        if ((first == '-' || first == '*' || first == '+') && (isSpace(next) || indent + 1 == n)) {
            out.add(indent, indent + 1, PUNCT);
            i = indent + 1;
        } else if (isDigit(first)) {
            int j = indent;
            while (j < n && j - indent < 9 && isDigit(s.charAt(j))) j++;
            if ((charAt(s, j, n) == '.' || charAt(s, j, n) == ')') && (j + 1 == n || isSpace(charAt(s, j + 1, n)))) {
                out.add(indent, j + 1, PUNCT);
                i = j + 1;
            }
        }
        if (i > indent) {
            int k = skipSpaces(s, i, n);
            if (k + 2 < n && s.charAt(k) == '[' && s.charAt(k + 2) == ']' && " xX".indexOf(s.charAt(k + 1)) >= 0) {
                out.add(k, k + 3, PUNCT);
                i = k + 3;
            }
        }
        inline(s, i, n, out);
        return 0;
    }

    private static boolean fenceClose(String s, int i, int n, char fence) {
        int j = i;
        while (j < n && s.charAt(j) == fence) j++;
        if (j - i < 3) return false;
        return skipSpaces(s, j, n) == n;
    }

    /** Inline Markdown: code spans, links, autolinks, bold markers and escapes. */
    private static void inline(String s, int i, int n, Spans out) {
        while (i < n) {
            char ch = s.charAt(i);
            char next = charAt(s, i + 1, n);
            if (ch == '\\' && next != '\0' && "\\`*_{}[]()#+-.!<>|~".indexOf(next) >= 0) {
                out.add(i, i + 2, ESCAPE);
                i += 2;
                continue;
            }
            if (ch == '`') {
                int run = i;
                while (run < n && s.charAt(run) == '`') run++;
                int length = run - i, j = run, end = -1;
                while (j < n) {
                    if (s.charAt(j) == '`') {
                        int k = j;
                        while (k < n && s.charAt(k) == '`') k++;
                        if (k - j == length) { end = k; break; }
                        j = k;
                    } else j++;
                }
                if (end < 0) { i = run; continue; }
                out.add(i, end, STRING);
                i = end;
                continue;
            }
            if (ch == '[' || (ch == '!' && next == '[')) {
                int open = ch == '!' ? i + 1 : i;
                int close = s.indexOf(']', open + 1);
                if (close > 0 && close < n) {
                    char after = charAt(s, close + 1, n);
                    char closer = after == '(' ? ')' : after == '[' ? ']' : '\0';
                    int targetEnd = closer == '\0' ? -1 : s.indexOf(closer, close + 2);
                    if (targetEnd > 0 && targetEnd < n) {
                        out.add(i, close + 1, LINK);
                        out.add(close + 1, targetEnd + 1, COMMENT);
                        i = targetEnd + 1;
                        continue;
                    }
                }
                i++;
                continue;
            }
            if (ch == '<' && (at(s, i + 1, n, "http://") || at(s, i + 1, n, "https://") || at(s, i + 1, n, "mailto:"))) {
                int close = s.indexOf('>', i);
                if (close > 0 && close < n) { out.add(i, close + 1, LINK); i = close + 1; continue; }
            }
            if ((ch == 'h') && (i == 0 || isSpace(s.charAt(i - 1)) || s.charAt(i - 1) == '(') && (at(s, i, n, "http://") || at(s, i, n, "https://"))) {
                int j = i;
                while (j < n && !isSpace(s.charAt(j)) && s.charAt(j) != ')') j++;
                out.add(i, j, LINK);
                i = j;
                continue;
            }
            if ((ch == '*' || ch == '_') && next == ch && (ch == '*' || i == 0 || !isIdentPart(s.charAt(i - 1)))) {
                int close = s.indexOf(ch == '*' ? "**" : "__", i + 2);
                if (close > i + 2 && close < n) {
                    out.add(i, i + 2, PUNCT);
                    out.add(close, close + 2, PUNCT);
                    i += 2;
                    continue;
                }
            }
            i++;
        }
    }

    // ── Shell / Dockerfile ────────────────────────────────────────────────

    private static final Set<String> SH_KEYWORDS = Set.of("if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done",
            "case", "esac", "in", "function", "return", "local", "export", "readonly", "declare", "typeset", "set", "unset", "source",
            "alias", "exit", "break", "continue", "end", "begin", "switch", "not", "and", "or", "select", "time", "trap", "shift", "eval", "exec");
    /** Keywords after which the next word is again a command name. */
    private static final Set<String> SH_COMMAND_NEXT = Set.of("if", "then", "else", "elif", "do", "while", "until", "time", "exec", "eval", "not", "and", "or", "begin");

    /** Shell lexer from {@code start}; {@code command} is true when the first word names a command. */
    private static int shell(String s, int start, int n, int state, Spans out, boolean command) {
        int i = start, mode = mode(state);
        if (mode == M_SH_SQ) {
            int close = s.indexOf('\'', i);
            if (close < 0 || close >= n) { out.add(i, n, STRING); return state(M_SH_SQ, 0); }
            out.add(i, close + 1, STRING);
            i = close + 1;
            command = false;
        } else if (mode == M_SH_DQ) {
            int end = shellDouble(s, i, i, n, out);
            if (end < 0) return state(M_SH_DQ, 0);
            i = end;
            command = false;
        }
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);
            boolean wordStart = i == 0 || isSpace(s.charAt(i - 1)) || ";|&(){}".indexOf(s.charAt(i - 1)) >= 0;
            if (ch == '#' && wordStart) { out.add(i, n, COMMENT); return 0; }
            if (ch == '\'') {
                int close = s.indexOf('\'', i + 1);
                if (close < 0 || close >= n) { out.add(i, n, STRING); return state(M_SH_SQ, 0); }
                out.add(i, close + 1, STRING);
                i = close + 1;
                command = false;
                continue;
            }
            if (ch == '"') {
                int end = shellDouble(s, i, i + 1, n, out);
                if (end < 0) return state(M_SH_DQ, 0);
                i = end;
                command = false;
                continue;
            }
            if (ch == '$') {
                int end = shellVariable(s, i, n, out);
                command = end == i + 2 && next == '(';
                i = end;
                continue;
            }
            if (ch == '`') { out.add(i, i + 1, PUNCT); i++; command = true; continue; }
            if (ch == '\\') { out.add(i, Math.min(n, i + 2), ESCAPE); i += 2; continue; }
            if (";|&(){}".indexOf(ch) >= 0) {
                out.add(i, i + 1, "(){}".indexOf(ch) >= 0 ? PUNCT : OPERATOR);
                i++;
                command = true;
                continue;
            }
            if ("<>=!".indexOf(ch) >= 0) { out.add(i, i + 1, OPERATOR); i++; continue; }
            if (ch == '[' || ch == ']') { out.add(i, i + 1, PUNCT); i++; command = false; continue; }
            if (ch == '-' && wordStart && (next == '-' || Character.isLetter(next))) {
                int j = i + 1;
                while (j < n && !isSpace(s.charAt(j)) && ";|&(){}<>\"'`$=".indexOf(s.charAt(j)) < 0) j++;
                out.add(i, j, ATTR);
                i = j;
                command = false;
                continue;
            }
            int j = i;
            while (j < n && !isSpace(s.charAt(j)) && ";|&(){}<>\"'`$=\\".indexOf(s.charAt(j)) < 0) j++;
            if (j == i) { i++; continue; }
            String word = s.substring(i, j);
            if (charAt(s, j, n) == '=' && validName(s, i, j)) out.add(i, j, VARIABLE);
            else if (allDigits(s, i, j)) out.add(i, j, NUMBER);
            else if ((command || word.equals("in") || word.equals("do") || word.equals("then")) && SH_KEYWORDS.contains(word)) {
                out.add(i, j, KEYWORD);
                command = SH_COMMAND_NEXT.contains(word);
                i = j;
                continue;
            } else if (command || charAt(s, j, n) == '(') out.add(i, j, FUNCTION);
            command = false;
            i = j;
        }
        return 0;
    }

    /** Double-quoted shell string body; returns the index past the closing quote or -1 at end of line. */
    private static int shellDouble(String s, int start, int from, int n, Spans out) {
        int j = from, segment = start;
        while (j < n) {
            char ch = s.charAt(j);
            if (ch == '\\') {
                out.add(segment, j, STRING);
                out.add(j, Math.min(n, j + 2), ESCAPE);
                j = segment = Math.min(n, j + 2);
                continue;
            }
            if (ch == '$' && j + 1 < n && s.charAt(j + 1) != '"' && !isSpace(s.charAt(j + 1))) {
                out.add(segment, j, STRING);
                int end = shellVariable(s, j, n, out);
                if (end == j + 2 && s.charAt(j + 1) == '(') { // $(command) inside quotes: colour to the closing paren
                    int close = s.indexOf(')', end);
                    end = close < 0 || close >= n ? n : close + 1;
                    out.add(j, end, VARIABLE);
                }
                j = segment = Math.max(end, j + 1);
                continue;
            }
            if (ch == '"') {
                out.add(segment, j + 1, STRING);
                return j + 1;
            }
            j++;
        }
        out.add(segment, n, STRING);
        return -1;
    }

    /** $NAME, ${...}, $1, $@, $? and $( openers; returns the end index. */
    private static int shellVariable(String s, int i, int n, Spans out) {
        char next = charAt(s, i + 1, n);
        if (next == '{') {
            int close = s.indexOf('}', i);
            int end = close < 0 || close >= n ? n : close + 1;
            out.add(i, end, VARIABLE);
            return end;
        }
        if (next == '(') { out.add(i, i + 2, PUNCT); return i + 2; }
        if (next != '\0' && (isDigit(next) || "@#?$!*-".indexOf(next) >= 0)) { out.add(i, i + 2, VARIABLE); return i + 2; }
        if (next == '_' || Character.isLetter(next)) {
            int j = i + 1;
            while (j < n && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
            out.add(i, j, VARIABLE);
            return j;
        }
        return i + 1;
    }

    private static boolean validName(String s, int from, int to) {
        if (to <= from || !(Character.isLetter(s.charAt(from)) || s.charAt(from) == '_')) return false;
        for (int k = from; k < to; k++) if (!(Character.isLetterOrDigit(s.charAt(k)) || s.charAt(k) == '_')) return false;
        return true;
    }

    private static boolean allDigits(String s, int from, int to) {
        for (int k = from; k < to; k++) if (!isDigit(s.charAt(k))) return false;
        return to > from;
    }

    private static final Set<String> DOCKER = Set.of("from", "run", "cmd", "label", "maintainer", "expose", "env", "add", "copy",
            "entrypoint", "volume", "user", "workdir", "arg", "onbuild", "stopsignal", "healthcheck", "shell");

    private static int dockerfile(String s, int n, int state, Spans out) {
        if (mode(state) != M_NORMAL) return shell(s, 0, n, state, out, false);
        int indent = skipSpaces(s, 0, n);
        if (charAt(s, indent, n) == '#') { out.add(indent, n, COMMENT); return 0; }
        int j = indent;
        while (j < n && Character.isLetter(s.charAt(j))) j++;
        String word = s.substring(indent, j).toLowerCase(Locale.ROOT);
        if (j > indent && DOCKER.contains(word)) {
            out.add(indent, j, KEYWORD);
            if (word.equals("from")) {
                int k = skipSpaces(s, j, n), e = k;
                while (e < n && !isSpace(s.charAt(e))) e++;
                out.add(k, e, TYPE);
                int as = skipSpaces(s, e, n), asEnd = as;
                while (asEnd < n && Character.isLetter(s.charAt(asEnd))) asEnd++;
                if (asEnd - as == 2 && s.substring(as, asEnd).equalsIgnoreCase("as")) {
                    out.add(as, asEnd, KEYWORD);
                    int name = skipSpaces(s, asEnd, n);
                    out.add(name, n, FUNCTION);
                }
                return 0;
            }
            return shell(s, j, n, 0, out, word.equals("run") || word.equals("cmd") || word.equals("entrypoint"));
        }
        return shell(s, indent, n, 0, out, true);
    }

    // ── Properties / INI / .env ───────────────────────────────────────────

    private static int properties(String s, int n, Spans out) {
        int i = skipSpaces(s, 0, n);
        if (i >= n) return 0;
        char ch = s.charAt(i);
        if (ch == '#' || ch == ';' || (ch == '!' && (i + 1 == n || isSpace(s.charAt(i + 1))))) { out.add(i, n, COMMENT); return 0; }
        if (ch == '[') {
            int close = s.indexOf(']', i);
            out.add(i, close < 0 || close >= n ? n : close + 1, TYPE);
            return 0;
        }
        if (at(s, i, n, "export ")) {
            out.add(i, i + 6, KEYWORD);
            i = skipSpaces(s, i + 6, n);
        }
        int separator = -1;
        for (int j = i; j < n; j++) {
            char c = s.charAt(j);
            if (c == '\\') j++;
            else if (c == '=' || c == ':') { separator = j; break; }
        }
        if (separator < 0) return 0; // ignore-file patterns and bare words stay plain
        int keyEnd = separator;
        while (keyEnd > i && isSpace(s.charAt(keyEnd - 1))) keyEnd--;
        out.add(i, keyEnd, PROPERTY);
        out.add(separator, separator + 1, OPERATOR);
        int from = skipSpaces(s, separator + 1, n), to = n;
        while (to > from && isSpace(s.charAt(to - 1))) to--;
        scalar(s, from, to, out);
        return 0;
    }

    /** Colours a whole scalar value: quoted string, number, boolean/null, or ${placeholders} inside text. */
    private static void scalar(String s, int from, int to, Spans out) {
        if (to <= from) return;
        char first = s.charAt(from), last = s.charAt(to - 1);
        if ((first == '"' || first == '\'') && last == first && to - from >= 2) { out.add(from, to, STRING); return; }
        if (numeric(s, from, to)) { out.add(from, to, NUMBER); return; }
        if (constantWord(s, from, to)) { out.add(from, to, CONSTANT); return; }
        for (int j = from; j + 1 < to; j++) {
            if (s.charAt(j) == '$' && s.charAt(j + 1) == '{') {
                int close = s.indexOf('}', j);
                int end = close < 0 || close >= to ? to : close + 1;
                out.add(j, end, VARIABLE);
                j = end - 1;
            }
        }
    }

    private static boolean numeric(String s, int from, int to) {
        if (to <= from) return false;
        int k = from;
        char c = s.charAt(k);
        if (c == '+' || c == '-') { k++; if (k >= to) return false; c = s.charAt(k); }
        if (c == '.' && k + 1 < to) c = s.charAt(k + 1);
        if (!isDigit(c)) return false;
        for (int j = k; j < to; j++) if ("0123456789._+-eExXabcdefABCDEFoO".indexOf(s.charAt(j)) < 0) return false;
        return true;
    }

    private static final Set<String> CONSTANT_WORDS = Set.of("true", "false", "null", "yes", "no", "on", "off", "~", "none", "nil", "inf", "nan", ".inf", "-.inf", ".nan");

    private static boolean constantWord(String s, int from, int to) {
        return to - from <= 5 && CONSTANT_WORDS.contains(s.substring(from, to).toLowerCase(Locale.ROOT));
    }

    // ── TOML ──────────────────────────────────────────────────────────────

    private static int toml(String s, int n, int state, Spans out) {
        int i = 0, mode = mode(state);
        if (mode == M_TRIPLE_DQ || mode == M_TRIPLE_SQ) {
            int end = triple(s, 0, 0, n, mode == M_TRIPLE_DQ ? '"' : '\'', mode == M_TRIPLE_DQ, out);
            if (end < 0) return state(mode, 0);
            i = end;
        } else {
            int k = skipSpaces(s, 0, n);
            if (charAt(s, k, n) == '[') {
                boolean array = charAt(s, k + 1, n) == '[';
                int close = s.indexOf(array ? "]]" : "]", k);
                int end = close < 0 || close >= n ? n : close + (array ? 2 : 1);
                out.add(k, end, TYPE);
                i = end;
            }
        }
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            if (ch == '#') { out.add(i, n, COMMENT); return 0; }
            if (ch == '"' || ch == '\'') {
                if (at(s, i, n, ch == '"' ? "\"\"\"" : "'''")) {
                    int end = triple(s, i, i + 3, n, ch, ch == '"', out);
                    if (end < 0) return state(ch == '"' ? M_TRIPLE_DQ : M_TRIPLE_SQ, 0);
                    i = end;
                    continue;
                }
                int end = ch == '"' ? stringEnd(s, i + 1, n, '"') : literalEnd(s, i + 1, n);
                char after = nextNonSpace(s, end, n);
                if (after == '=' || after == '.') out.add(i, end, PROPERTY);
                else if (ch == '"') quoted(s, i, i + 1, end, '"', true, out);
                else out.add(i, end, STRING);
                i = end;
                continue;
            }
            if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '-' || ch == '+') {
                int j = i + 1;
                while (j < n && (Character.isLetterOrDigit(s.charAt(j)) || "_-+.:".indexOf(s.charAt(j)) >= 0)) j++;
                if (nextNonSpace(s, j, n) == '=') out.add(i, j, PROPERTY);
                else if (constantWord(s, i, j) || at(s, i, n, "+inf") || at(s, i, n, "-inf")) out.add(i, j, CONSTANT);
                else if (isDigit(ch) || ((ch == '+' || ch == '-') && j > i + 1)) out.add(i, j, NUMBER);
                i = j;
                continue;
            }
            if (ch == '=') out.add(i, i + 1, OPERATOR);
            else if ("[]{},.".indexOf(ch) >= 0) out.add(i, i + 1, PUNCT);
            i++;
        }
        return 0;
    }

    /** Index past the closing quote of a literal (no escapes) single-quoted string, or n. */
    private static int literalEnd(String s, int from, int n) {
        int close = s.indexOf('\'', from);
        return close < 0 || close >= n ? n : close + 1;
    }

    // ── YAML ──────────────────────────────────────────────────────────────

    private static int yaml(String s, int n, Spans out) {
        int i = skipSpaces(s, 0, n);
        if (i >= n) return 0;
        if (i == 0 && (at(s, 0, n, "---") || at(s, 0, n, "...")) && (n == 3 || isSpace(s.charAt(3)))) {
            out.add(0, 3, PUNCT);
            i = skipSpaces(s, 3, n);
        }
        while (i < n && (s.charAt(i) == '-' || s.charAt(i) == '?') && (i + 1 == n || isSpace(s.charAt(i + 1)))) {
            out.add(i, i + 1, PUNCT);
            i = skipSpaces(s, i + 1, n);
        }
        if (i >= n) return 0;
        if (s.charAt(i) == '#') { out.add(i, n, COMMENT); return 0; }
        int colon = yamlKey(s, i, n);
        if (colon >= 0) {
            out.add(i, colon, PROPERTY);
            out.add(colon, colon + 1, PUNCT);
            i = colon + 1;
        }
        yamlValue(s, i, n, out);
        return 0;
    }

    /** Index of the ':' ending a mapping key that starts at i, or -1. */
    private static int yamlKey(String s, int i, int n) {
        char ch = s.charAt(i);
        if (ch == '"' || ch == '\'') {
            int end = ch == '"' ? stringEnd(s, i + 1, n, '"') : literalEnd(s, i + 1, n);
            return end < n && s.charAt(end) == ':' && (end + 1 == n || isSpace(s.charAt(end + 1))) ? end : -1;
        }
        if ("[]{}&*!|>%@`#,".indexOf(ch) >= 0) return -1;
        for (int j = i; j < n; j++) {
            char c = s.charAt(j);
            if (c == ':' && (j + 1 == n || isSpace(s.charAt(j + 1)))) return j;
            if (c == '#' && j > i && isSpace(s.charAt(j - 1))) return -1;
        }
        return -1;
    }

    private static void yamlValue(String s, int i, int n, Spans out) {
        int flow = 0;
        while (i < n) {
            char ch = s.charAt(i);
            if (isSpace(ch)) { i++; continue; }
            char next = charAt(s, i + 1, n);
            if (ch == '#' && (i == 0 || isSpace(s.charAt(i - 1)))) { out.add(i, n, COMMENT); return; }
            if (ch == '"') {
                int end = quoted(s, i, i + 1, n, '"', true, out);
                i = end < 0 ? n : end;
                continue;
            }
            if (ch == '\'') {
                int j = i + 1;
                while (j < n) {
                    if (s.charAt(j) == '\'') {
                        if (j + 1 < n && s.charAt(j + 1) == '\'') { j += 2; continue; }
                        j++;
                        break;
                    }
                    j++;
                }
                out.add(i, j, STRING);
                i = j;
                continue;
            }
            if ((ch == '&' || ch == '*' || ch == '!') && next != '\0' && !isSpace(next)) {
                int j = i + 1;
                while (j < n && !isSpace(s.charAt(j)) && ",[]{}".indexOf(s.charAt(j)) < 0) j++;
                out.add(i, j, ch == '!' ? ANNOTATION : VARIABLE);
                i = j;
                continue;
            }
            if ((ch == '|' || ch == '>') && flow == 0) {
                int j = i + 1;
                while (j < n && "+-0123456789".indexOf(s.charAt(j)) >= 0) j++;
                if (j == n || isSpace(s.charAt(j))) { out.add(i, j, OPERATOR); i = j; continue; }
            }
            if ("[]{},".indexOf(ch) >= 0) {
                if (ch == '[' || ch == '{') flow++;
                else if ((ch == ']' || ch == '}') && flow > 0) flow--;
                out.add(i, i + 1, PUNCT);
                i++;
                continue;
            }
            int j = i;
            while (j < n) {
                char c = s.charAt(j);
                if (c == '#' && j > i && isSpace(s.charAt(j - 1))) break;
                if (flow > 0 && ",[]{}".indexOf(c) >= 0) break;
                if (flow > 0 && c == ':' && (j + 1 == n || isSpace(s.charAt(j + 1)) || ",]}".indexOf(s.charAt(j + 1)) >= 0)) break;
                j++;
            }
            int end = j;
            while (end > i && isSpace(s.charAt(end - 1))) end--;
            if (flow > 0 && j < n && s.charAt(j) == ':') {
                out.add(i, end, PROPERTY);
                out.add(j, j + 1, PUNCT);
                i = j + 1;
                continue;
            }
            if (numeric(s, i, end)) out.add(i, end, NUMBER);
            else if (constantWord(s, i, end)) out.add(i, end, CONSTANT);
            i = Math.max(j, i + 1);
        }
    }
}
