import java.util.*;

public class CodeSyntaxTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static final String[] NAMES = {"TEXT", "KEYWORD", "TYPE", "FUNCTION", "STRING", "NUMBER", "COMMENT", "CONSTANT",
            "ANNOTATION", "PUNCT", "TAG", "ATTR", "PROPERTY", "ESCAPE", "HEADING", "LINK", "VARIABLE", "OPERATOR"};

    /** Kind of the character at (line, column) after tokenizing every line from state 0. */
    static int kindAt(Syntax.Lang lang, String[] lines, int line, int column) {
        int state = 0;
        var spans = new Syntax.Spans();
        for (int i = 0; i <= line; i++) {
            spans.clear();
            state = Syntax.tokenize(lang, lines[i], state, spans);
        }
        for (int i = 0; i < spans.count(); i++) if (column >= spans.start(i) && column < spans.end(i)) return spans.kind(i);
        return Syntax.TEXT;
    }

    /** State after tokenizing lines [0, line]. */
    static int stateAfter(Syntax.Lang lang, String[] lines, int line) {
        int state = 0;
        var spans = new Syntax.Spans();
        for (int i = 0; i <= line; i++) { spans.clear(); state = Syntax.tokenize(lang, lines[i], state, spans); }
        return state;
    }

    /** Asserts the kind at the first occurrence of {@code needle} (plus {@code offset}) on a line. */
    static void expect(Syntax.Lang lang, String[] lines, int line, String needle, int offset, int kind) {
        int column = lines[line].indexOf(needle);
        check(column >= 0, lang + " sample line " + line + " lacks " + needle);
        int actual = kindAt(lang, lines, line, column + offset);
        check(actual == kind, lang + " line " + line + " '" + needle + "' expected " + NAMES[kind] + " but was " + NAMES[actual] + " in: " + lines[line]);
    }

    static void expect(Syntax.Lang lang, String[] lines, int line, String needle, int kind) { expect(lang, lines, line, needle, 0, kind); }

    static void run() {
        Syntax.strict = true;
        try {
            detection();
            spans();
            java();
            python();
            json();
            xml();
            markdown();
            shell();
            yaml();
            toml();
            rust();
            javascriptAndCss();
            fuzz();
        } finally {
            Syntax.strict = false;
        }
    }

    static void detection() {
        check(Syntax.detect("src/CodeView.java") == Syntax.Lang.JAVA, "detect java");
        check(Syntax.detect("run.sh") == Syntax.Lang.SHELL, "detect shell");
        check(Syntax.detect("Dockerfile") == Syntax.Lang.DOCKERFILE, "detect dockerfile");
        check(Syntax.detect("README.md") == Syntax.Lang.MARKDOWN, "detect markdown");
        check(Syntax.detect("pointbridge.iml") == Syntax.Lang.XML, "detect iml as xml");
        check(Syntax.detect(".gitignore") == Syntax.Lang.PROPERTIES, "detect gitignore");
        check(Syntax.detect("Cargo.toml") == Syntax.Lang.TOML && Syntax.detect("a.yml") == Syntax.Lang.YAML, "detect toml/yaml");
        check(Syntax.detect("notes.unknown") == Syntax.Lang.PLAIN && Syntax.detect(null) == Syntax.Lang.PLAIN, "unknown is plain");
        check("//".equals(Syntax.lineComment(Syntax.Lang.KOTLIN)) && "#".equals(Syntax.lineComment(Syntax.Lang.PYTHON))
                && "--".equals(Syntax.lineComment(Syntax.Lang.SQL)) && Syntax.lineComment(Syntax.Lang.JSON) == null, "line comments");
        check(Syntax.fence(Syntax.Lang.TYPESCRIPT).equals("typescript") && Syntax.fence(Syntax.Lang.PLAIN).isEmpty(), "fence names");
        check(Syntax.displayName(Syntax.Lang.CPP).equals("C++") && Syntax.displayName(Syntax.Lang.PLAIN).equals("Plain text"), "display names");
        for (int k = 0; k < Syntax.KINDS; k++) check((Syntax.colour(k) >>> 24) == 0xff, "opaque palette colour " + k);
    }

    static void spans() {
        var s = new Syntax.Spans();
        s.add(0, 2, Syntax.KEYWORD);
        s.add(2, 4, Syntax.KEYWORD);
        s.add(4, 4, Syntax.STRING);
        s.add(5, 7, Syntax.STRING);
        check(s.count() == 2 && s.end(0) == 4 && s.start(1) == 5 && s.kind(1) == Syntax.STRING, "spans merge and skip empties");
        check(Arrays.equals(s.toArray(), new int[]{0, 4, Syntax.KEYWORD, 5, 7, Syntax.STRING}), "spans toArray");
        s.clear();
        check(s.count() == 0, "spans clear");
    }

    static void java() {
        var J = Syntax.Lang.JAVA;
        String[] lines = {
                "@Override",
                "public String foo(int x) {",
                "    return \"a\\tb\" + 0x1F + CONST_VALUE + Foo.class;",
                "    /* start",
                "       middle",
                "       end */ int y = 42; // tail",
                "    String t = \"\"\"",
                "        text \"block\" here",
                "        \"\"\";",
                "    char c = '\\n'; return null;",
                "}",
        };
        expect(J, lines, 0, "@Override", Syntax.ANNOTATION);
        expect(J, lines, 1, "public", Syntax.KEYWORD);
        expect(J, lines, 1, "String", Syntax.TYPE);
        expect(J, lines, 1, "foo", Syntax.FUNCTION);
        expect(J, lines, 1, "int", Syntax.KEYWORD);
        expect(J, lines, 1, "x)", Syntax.TEXT);
        expect(J, lines, 1, "(", Syntax.PUNCT);
        expect(J, lines, 2, "return", Syntax.KEYWORD);
        expect(J, lines, 2, "\"a", Syntax.STRING);
        expect(J, lines, 2, "\\t", Syntax.ESCAPE);
        expect(J, lines, 2, "0x1F", Syntax.NUMBER);
        expect(J, lines, 2, "+", Syntax.OPERATOR);
        expect(J, lines, 2, "CONST_VALUE", Syntax.CONSTANT);
        expect(J, lines, 2, "class", Syntax.KEYWORD);
        check(stateAfter(J, lines, 3) != 0, "block comment carries");
        expect(J, lines, 4, "middle", Syntax.COMMENT);
        expect(J, lines, 5, "end", Syntax.COMMENT);
        expect(J, lines, 5, "*/", Syntax.COMMENT);
        expect(J, lines, 5, "int", Syntax.KEYWORD);
        expect(J, lines, 5, "42", Syntax.NUMBER);
        expect(J, lines, 5, "// tail", Syntax.COMMENT);
        check(stateAfter(J, lines, 5) == 0, "code after */ resets the state");
        check(stateAfter(J, lines, 6) != 0, "text block carries");
        expect(J, lines, 7, "block", Syntax.STRING);
        expect(J, lines, 8, "\"\"\"", Syntax.STRING);
        expect(J, lines, 8, ";", Syntax.PUNCT);
        expect(J, lines, 9, "'", Syntax.STRING);
        expect(J, lines, 9, "\\n", Syntax.ESCAPE);
        expect(J, lines, 9, "null", Syntax.CONSTANT);
        check(stateAfter(J, lines, 10) == 0, "java ends in normal state");
    }

    static void python() {
        var P = Syntax.Lang.PYTHON;
        String[] lines = {
                "@dataclass",
                "class Point(Base):",
                "    def norm(self, other=None):",
                "        \"\"\"Docs start",
                "        still docs \"quoted\"",
                "        end\"\"\"  # trailing",
                "        return True if x else f'{y}'  # done",
                "value = r'\\d+' + 12.5e3",
        };
        expect(P, lines, 0, "@dataclass", Syntax.ANNOTATION);
        expect(P, lines, 1, "class", Syntax.KEYWORD);
        expect(P, lines, 1, "Point", Syntax.TYPE);
        expect(P, lines, 1, "Base", Syntax.TYPE);
        expect(P, lines, 2, "def", Syntax.KEYWORD);
        expect(P, lines, 2, "norm", Syntax.FUNCTION);
        expect(P, lines, 2, "self", Syntax.CONSTANT);
        expect(P, lines, 2, "None", Syntax.CONSTANT);
        check(stateAfter(P, lines, 3) != 0, "python docstring carries");
        expect(P, lines, 3, "Docs", Syntax.STRING);
        expect(P, lines, 4, "quoted", Syntax.STRING);
        expect(P, lines, 5, "end", Syntax.STRING);
        expect(P, lines, 5, "# trailing", Syntax.COMMENT);
        expect(P, lines, 6, "return", Syntax.KEYWORD);
        expect(P, lines, 6, "True", Syntax.CONSTANT);
        expect(P, lines, 6, "f'", Syntax.STRING);
        expect(P, lines, 6, "# done", Syntax.COMMENT);
        expect(P, lines, 7, "\\d", Syntax.STRING);
        expect(P, lines, 7, "12.5e3", Syntax.NUMBER);
        check(stateAfter(P, lines, 7) == 0, "python ends in normal state");
    }

    static void json() {
        var J = Syntax.Lang.JSON;
        String[] lines = {
                "{",
                "  \"name\": \"pointbridge\",",
                "  \"count\" : -12.5,",
                "  \"ok\": true, \"none\": null,",
                "  \"list\": [1, 2e3, \"a\\\"b\"] // jsonc",
                "}",
        };
        expect(J, lines, 0, "{", Syntax.PUNCT);
        expect(J, lines, 1, "\"name\"", Syntax.PROPERTY);
        expect(J, lines, 1, "\"pointbridge\"", Syntax.STRING);
        expect(J, lines, 2, "\"count\"", Syntax.PROPERTY);
        expect(J, lines, 2, "-12.5", Syntax.NUMBER);
        expect(J, lines, 3, "true", Syntax.CONSTANT);
        expect(J, lines, 3, "\"none\"", Syntax.PROPERTY);
        expect(J, lines, 3, "null", Syntax.CONSTANT);
        expect(J, lines, 4, "2e3", Syntax.NUMBER);
        expect(J, lines, 4, "\"a", Syntax.STRING);
        expect(J, lines, 4, "\\\"", Syntax.ESCAPE);
        expect(J, lines, 4, "// jsonc", Syntax.COMMENT);
    }

    static void xml() {
        var X = Syntax.Lang.XML;
        String[] lines = {
                "<?xml version=\"1.0\"?>",
                "<!-- a comment",
                "  <b>not a tag</b>",
                "-->  <item id=\"7\" enabled='yes'",
                "      name=\"multi\">text &amp; more</item>",
        };
        expect(X, lines, 0, "<?xml", Syntax.ANNOTATION);
        check(stateAfter(X, lines, 1) != 0, "xml comment carries");
        expect(X, lines, 2, "<b>", Syntax.COMMENT);
        expect(X, lines, 3, "-->", Syntax.COMMENT);
        expect(X, lines, 3, "<", Syntax.PUNCT);
        expect(X, lines, 3, "item", Syntax.TAG);
        expect(X, lines, 3, "id", Syntax.ATTR);
        expect(X, lines, 3, "\"7\"", Syntax.STRING);
        expect(X, lines, 3, "'yes'", Syntax.STRING);
        check(stateAfter(X, lines, 3) != 0, "open tag carries to the next line");
        expect(X, lines, 4, "name", Syntax.ATTR);
        expect(X, lines, 4, "\"multi\"", Syntax.STRING);
        expect(X, lines, 4, "text", Syntax.TEXT);
        expect(X, lines, 4, "&amp;", Syntax.ESCAPE);
        expect(X, lines, 4, "item>", Syntax.TAG);
        check(stateAfter(X, lines, 4) == 0, "xml ends in text state");
    }

    static void markdown() {
        var M = Syntax.Lang.MARKDOWN;
        String[] lines = {
                "# Title",
                "Some `code` and [link](http://x.y).",
                "```java",
                "int x = 1; // hi",
                "```",
                "- item **bold**",
                "> quote",
        };
        expect(M, lines, 0, "Title", Syntax.HEADING);
        expect(M, lines, 1, "`code`", Syntax.STRING);
        expect(M, lines, 1, "[link]", Syntax.LINK);
        expect(M, lines, 1, "(http", Syntax.COMMENT);
        expect(M, lines, 1, "Some", Syntax.TEXT);
        expect(M, lines, 2, "```", Syntax.PUNCT);
        expect(M, lines, 2, "java", Syntax.KEYWORD);
        check(stateAfter(M, lines, 2) != 0 && stateAfter(M, lines, 3) != 0, "fence carries");
        expect(M, lines, 3, "int", Syntax.KEYWORD);
        expect(M, lines, 3, "1", Syntax.NUMBER);
        expect(M, lines, 3, "// hi", Syntax.COMMENT);
        expect(M, lines, 4, "```", Syntax.PUNCT);
        check(stateAfter(M, lines, 4) == 0, "fence closes");
        expect(M, lines, 5, "-", Syntax.PUNCT);
        expect(M, lines, 5, "item", Syntax.TEXT);
        expect(M, lines, 5, "**", Syntax.PUNCT);
        expect(M, lines, 6, "quote", Syntax.COMMENT);

        // The fenced body keeps its own language state across lines (a Python docstring here).
        String[] fenced = {"~~~python", "s = \"\"\"doc", "``` still doc", "end\"\"\"; x = 1", "~~~", "plain"};
        expect(M, fenced, 1, "doc", Syntax.STRING);
        expect(M, fenced, 2, "still", Syntax.STRING);
        expect(M, fenced, 3, "1", Syntax.NUMBER);
        expect(M, fenced, 4, "~~~", Syntax.PUNCT);
        check(stateAfter(M, fenced, 4) == 0, "tilde fence closes only on tildes");
        expect(M, fenced, 5, "plain", Syntax.TEXT);

        String[] newType = {"var b = new StringBuilder();"};
        expect(Syntax.Lang.JAVA, newType, 0, "StringBuilder", Syntax.TYPE);
    }

    static void shell() {
        var S = Syntax.Lang.SHELL;
        String[] lines = {
                "#!/bin/sh",
                "export NAME=\"hello $USER and ${HOME}\" # note",
                "if [ -f \"$1\" ]; then echo 'single $NOPE'; fi",
                "echo \"multi",
                "line $VAR\" $# a#b",
        };
        expect(S, lines, 0, "#!", Syntax.COMMENT);
        expect(S, lines, 1, "export", Syntax.KEYWORD);
        expect(S, lines, 1, "NAME", Syntax.VARIABLE);
        expect(S, lines, 1, "hello", Syntax.STRING);
        expect(S, lines, 1, "$USER", Syntax.VARIABLE);
        expect(S, lines, 1, "${HOME}", Syntax.VARIABLE);
        expect(S, lines, 1, "# note", Syntax.COMMENT);
        expect(S, lines, 2, "if", Syntax.KEYWORD);
        expect(S, lines, 2, "-f", Syntax.ATTR);
        expect(S, lines, 2, "$1", Syntax.VARIABLE);
        expect(S, lines, 2, "then", Syntax.KEYWORD);
        expect(S, lines, 2, "echo", Syntax.FUNCTION);
        expect(S, lines, 2, "$NOPE", Syntax.STRING);
        expect(S, lines, 2, "fi", Syntax.KEYWORD);
        check(stateAfter(S, lines, 3) != 0, "double-quoted string carries");
        expect(S, lines, 4, "line", Syntax.STRING);
        expect(S, lines, 4, "$VAR", Syntax.VARIABLE);
        expect(S, lines, 4, "$#", Syntax.VARIABLE);
        expect(S, lines, 4, "#b", Syntax.TEXT);
        check(stateAfter(S, lines, 4) == 0, "shell string closes");
    }

    static void yaml() {
        var Y = Syntax.Lang.YAML;
        String[] lines = {
                "server:",
                "  port: 8080",
                "  - name: \"web\"  # comment",
                "  enabled: true",
                "  anchors: &base",
                "  tags: [a, b]",
                "  url: http://x:80/y",
        };
        expect(Y, lines, 0, "server", Syntax.PROPERTY);
        expect(Y, lines, 1, "port", Syntax.PROPERTY);
        expect(Y, lines, 1, "8080", Syntax.NUMBER);
        expect(Y, lines, 2, "-", Syntax.PUNCT);
        expect(Y, lines, 2, "name", Syntax.PROPERTY);
        expect(Y, lines, 2, "\"web\"", Syntax.STRING);
        expect(Y, lines, 2, "# comment", Syntax.COMMENT);
        expect(Y, lines, 3, "true", Syntax.CONSTANT);
        expect(Y, lines, 4, "&base", Syntax.VARIABLE);
        expect(Y, lines, 5, "[", Syntax.PUNCT);
        expect(Y, lines, 6, "url", Syntax.PROPERTY);
        expect(Y, lines, 6, "http", Syntax.TEXT);
    }

    static void toml() {
        var T = Syntax.Lang.TOML;
        String[] lines = {
                "[package]",
                "name = \"pointbridge\"",
                "version = 1.2  # c",
                "[[bin]]",
                "enabled = true",
                "desc = \"\"\"",
                "multi = line",
                "\"\"\"",
                "date = 1979-05-27T07:32:00Z",
        };
        expect(T, lines, 0, "[package]", Syntax.TYPE);
        expect(T, lines, 1, "name", Syntax.PROPERTY);
        expect(T, lines, 1, "\"pointbridge\"", Syntax.STRING);
        expect(T, lines, 2, "1.2", Syntax.NUMBER);
        expect(T, lines, 2, "# c", Syntax.COMMENT);
        expect(T, lines, 3, "[[bin]]", Syntax.TYPE);
        expect(T, lines, 4, "true", Syntax.CONSTANT);
        check(stateAfter(T, lines, 5) != 0, "toml multi-line string carries");
        expect(T, lines, 6, "multi", Syntax.STRING);
        expect(T, lines, 7, "\"\"\"", Syntax.STRING);
        expect(T, lines, 8, "date", Syntax.PROPERTY);
        expect(T, lines, 8, "1979", Syntax.NUMBER);
    }

    static void rust() {
        var R = Syntax.Lang.RUST;
        String[] lines = {
                "#[derive(Debug)]",
                "fn longest<'a>(x: &'a str, y: &'a str) -> &'a str { println!(\"{}\", 'c'); x }",
                "let raw = r#\"has \"quotes\"\"#; let n: u32 = 1_000u32;",
                "/* outer /* inner */ still */ let after = 1;",
        };
        expect(R, lines, 0, "#[derive", Syntax.ANNOTATION);
        expect(R, lines, 1, "fn", Syntax.KEYWORD);
        expect(R, lines, 1, "longest", Syntax.FUNCTION);
        expect(R, lines, 1, "'a", Syntax.ANNOTATION);
        expect(R, lines, 1, "str", Syntax.KEYWORD);
        expect(R, lines, 1, "println!", Syntax.FUNCTION);
        expect(R, lines, 1, "\"{}\"", Syntax.STRING);
        expect(R, lines, 1, "'c'", Syntax.STRING);
        expect(R, lines, 1, "->", Syntax.OPERATOR);
        check(stateAfter(R, lines, 1) == 0, "lifetimes do not open a string");
        expect(R, lines, 2, "r#\"", Syntax.STRING);
        expect(R, lines, 2, "quotes", Syntax.STRING);
        expect(R, lines, 2, "u32 ", Syntax.KEYWORD);
        expect(R, lines, 2, "1_000u32", Syntax.NUMBER);
        expect(R, lines, 3, "inner", Syntax.COMMENT);
        expect(R, lines, 3, "still", Syntax.COMMENT);
        expect(R, lines, 3, "after", Syntax.TEXT);
        check(stateAfter(R, lines, 3) == 0, "nested comment closes");
    }

    static void javascriptAndCss() {
        var JS = Syntax.Lang.JAVASCRIPT;
        String[] js = {"const s = `hello ${name}", "world` + foo('x');"};
        expect(JS, js, 0, "const", Syntax.KEYWORD);
        expect(JS, js, 0, "hello", Syntax.STRING);
        expect(JS, js, 0, "name", Syntax.VARIABLE);
        check(stateAfter(JS, js, 0) != 0, "template literal carries");
        expect(JS, js, 1, "world", Syntax.STRING);
        expect(JS, js, 1, "foo", Syntax.FUNCTION);
        expect(JS, js, 1, "'x'", Syntax.STRING);

        var C = Syntax.Lang.CSS;
        String[] css = {
                ".card:hover > a, #main {",
                "  color: #fff !important;",
                "  margin: 0 12px; --gap: 4px;",
                "}",
                "@media (max-width: 600px) { div { display: none } }",
        };
        expect(C, css, 0, ".card", Syntax.TYPE);
        expect(C, css, 0, ":hover", Syntax.KEYWORD);
        expect(C, css, 0, ">", Syntax.OPERATOR);
        expect(C, css, 0, "a,", Syntax.TAG);
        expect(C, css, 0, "#main", Syntax.TYPE);
        expect(C, css, 1, "color", Syntax.PROPERTY);
        expect(C, css, 1, "#fff", Syntax.NUMBER);
        expect(C, css, 1, "!important", Syntax.KEYWORD);
        expect(C, css, 2, "12px", Syntax.NUMBER);
        expect(C, css, 2, "--gap", Syntax.VARIABLE);
        expect(C, css, 2, "4px", Syntax.NUMBER);
        check(stateAfter(C, css, 3) == 0, "css block closes");
        expect(C, css, 4, "@media", Syntax.ANNOTATION);
        expect(C, css, 4, "max-width", Syntax.PROPERTY);
        expect(C, css, 4, "600px", Syntax.NUMBER);
        expect(C, css, 4, "div", Syntax.TAG);
        expect(C, css, 4, "display", Syntax.PROPERTY);
    }

    /** Random lines in every language and many states: no exceptions, spans stay sorted, disjoint and in range. */
    static void fuzz() {
        Random random = new Random(42);
        String alphabet = "\"'`/*#<>!-{}[]()$@\\:;=.,  \t\tabcXYZ019_rRbBfF~?&|%^+é中😀 ";
        var spans = new Syntax.Spans();
        for (Syntax.Lang lang : Syntax.Lang.values()) {
            int state = 0;
            for (int line = 0; line < 1500; line++) {
                int length = random.nextInt(60);
                StringBuilder text = new StringBuilder(length);
                for (int k = 0; k < length; k++) text.append(alphabet.charAt(random.nextInt(alphabet.length())));
                if (line % 7 == 0) state = random.nextInt(4) == 0 ? random.nextInt() : random.nextInt(64) | (random.nextInt(4) << 8);
                spans.clear();
                String s = text.toString();
                state = Syntax.tokenize(lang, s, state, spans);
                verify(lang, s, spans);
            }
        }
        // Very long lines are capped rather than scanned in full.
        String huge = "x = \"" + "a".repeat(50_000);
        for (Syntax.Lang lang : Syntax.Lang.values()) {
            spans.clear();
            Syntax.tokenize(lang, huge, 0, spans);
            verify(lang, huge, spans);
            check(spans.count() == 0 || spans.end(spans.count() - 1) <= Syntax.MAX_LINE, lang + " caps long lines");
        }
    }

    static void verify(Syntax.Lang lang, String s, Syntax.Spans spans) {
        int previousEnd = 0;
        for (int i = 0; i < spans.count(); i++) {
            int start = spans.start(i), end = spans.end(i), kind = spans.kind(i);
            check(start >= previousEnd && start < end && end <= s.length(), lang + " span out of order/range [" + start + "," + end + ") in: " + s);
            check(kind >= 0 && kind < Syntax.KINDS, lang + " bad kind " + kind);
            previousEnd = end;
        }
    }

    public static void main(String[] args) {
        run();
        System.out.println("PASS: syntax detection, spans, Java/Python/JSON/XML/Markdown/shell/YAML/TOML/Rust/JS/CSS tokens, carried state and fuzzing");
    }
}
