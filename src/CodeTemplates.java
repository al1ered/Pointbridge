import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Live templates ({@code sout}, {@code fori}, {@code psvm}…) and postfix templates ({@code expr.var}, {@code expr.if}…)
 * for Java and Kotlin, as IntelliJ has them. A template's body marks variables as {@code $NAME$}: each becomes a tab
 * stop with a default worked out from the code around the caret (the nearest array, a free index name, the enclosing
 * method…), a name used twice is mirrored, {@code $END$} is where the caret ends, {@code $$} is a dollar sign, a
 * newline keeps the line's indentation and a tab is one indent unit. Suggestions come back as {@link Completion.Item}s
 * holding their {@link Expansion}.
 */
final class CodeTemplates {
    /** One editable variable: its ranges ([start, end) offsets into the expansion's text), the first being the one typed in. */
    record Stop(String name, List<int[]> ranges) {}

    /** A template filled in with defaults: the text to insert, its tab stops in order, and where {@code $END$} is (-1: the end). */
    record Expansion(String text, List<Stop> stops, int end) {
        /** Where the caret goes when the stops aren't walked (the phone): the end marker, else after the text. */
        int caret() { return end >= 0 ? end : text.length(); }
    }

    /**
     * A template. {@code vars} lists the variables in tab order with how to fill each: a function such as
     * {@code index()} or {@code elementType(ITERABLE)}, or plain default text; a leading {@code =} makes it computed
     * text rather than a stop.
     */
    record Template(String key, String description, String body, LinkedHashMap<String, String> vars, Set<Syntax.Lang> langs, boolean postfix, String importName) {}

    /** What a template can see: the language, the text and caret, the parsed buffer, and for postfix the expression. */
    record Context(Syntax.Lang lang, String text, int cursor, SymbolIndex.Parsed buffer, String indent, String unit, String expr, String exprType) {}

    private static final Set<Syntax.Lang> JAVA = EnumSet.of(Syntax.Lang.JAVA), KOTLIN = EnumSet.of(Syntax.Lang.KOTLIN);
    private static final Set<String> JAVA_KEYWORDS = Set.of("abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import",
            "instanceof", "int", "interface", "long", "native", "new", "package", "private", "protected", "public", "return", "short", "static",
            "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile", "while", "var", "record",
            "yield", "in", "is", "object", "fun", "val", "when", "typealias", "as");
    private static final List<String> ITERABLE_TYPES = List.of("List", "ArrayList", "LinkedList", "Set", "HashSet", "LinkedHashSet", "TreeSet",
            "Collection", "Iterable", "Queue", "Deque", "ArrayDeque", "CopyOnWriteArrayList", "SortedSet", "NavigableSet", "MutableList", "MutableSet",
            "Sequence", "Array");
    private static final List<String> LIST_TYPES = List.of("List", "ArrayList", "LinkedList", "CopyOnWriteArrayList", "MutableList");

    private static final List<Template> BUILT_IN = new ArrayList<>();
    private static volatile List<Template> user = List.of();
    private static volatile Path userFile;
    private static volatile long userStamp = -1;

    static {
        // Java live templates (IntelliJ's names and wording).
        live(JAVA, "sout", "Prints a string to System.out", "System.out.println($END$);");
        live(JAVA, "soutv", "Prints a value to System.out", "System.out.println(\"$EXPR$ = \" + $EXPR$);$END$", "EXPR", "variable()");
        live(JAVA, "soutm", "Prints the current class and method names to System.out", "System.out.println(\"$CLASS$.$METHOD$\");$END$", "CLASS", "=className()", "METHOD", "=methodName()");
        live(JAVA, "soutp", "Prints the method's parameter names and values to System.out", "System.out.println($FORMAT$);$END$", "FORMAT", "=params()");
        live(JAVA, "serr", "Prints a string to System.err", "System.err.println($END$);");
        live(JAVA, "psvm", "main() method declaration", "public static void main(String[] args) {\n\t$END$\n}");
        live(JAVA, "main", "main() method declaration", "public static void main(String[] args) {\n\t$END$\n}");
        live(JAVA, "psfs", "public static final String", "public static final String $END$");
        live(JAVA, "psfi", "public static final int", "public static final int $END$");
        live(JAVA, "psf", "public static final", "public static final $END$");
        live(JAVA, "prsf", "private static final", "private static final $END$");
        live(JAVA, "fori", "Creates an iteration loop", "for (int $INDEX$ = 0; $INDEX$ < $LIMIT$; $INDEX$++) {\n\t$END$\n}", "INDEX", "index()", "LIMIT", "limit()");
        live(JAVA, "iter", "Iterates over an Iterable or array", "for ($TYPE$ $VAR$ : $ITERABLE$) {\n\t$END$\n}", "ITERABLE", "iterable()", "TYPE", "elementType(ITERABLE)", "VAR", "elementName(ITERABLE)");
        live(JAVA, "foreach", "Creates a for-each loop", "for ($TYPE$ $VAR$ : $ITERABLE$) {\n\t$END$\n}", "ITERABLE", "iterable()", "TYPE", "elementType(ITERABLE)", "VAR", "elementName(ITERABLE)");
        live(JAVA, "itar", "Iterates over the elements of an array", "for (int $INDEX$ = 0; $INDEX$ < $ARRAY$.length; $INDEX$++) {\n\t$TYPE$ $VAR$ = $ARRAY$[$INDEX$];\n\t$END$\n}",
                "ARRAY", "array()", "INDEX", "index()", "TYPE", "elementType(ARRAY)", "VAR", "elementName(ARRAY)");
        live(JAVA, "itli", "Iterates over the elements of a java.util.List", "for (int $INDEX$ = 0; $INDEX$ < $LIST$.size(); $INDEX$++) {\n\t$TYPE$ $VAR$ = $LIST$.get($INDEX$);\n\t$END$\n}",
                "LIST", "list()", "INDEX", "index()", "TYPE", "elementType(LIST)", "VAR", "elementName(LIST)");
        live(JAVA, "ifn", "Inserts an 'if null' statement", "if ($VAR$ == null) {\n\t$END$\n}", "VAR", "variable()");
        live(JAVA, "inn", "Inserts an 'if not null' statement", "if ($VAR$ != null) {\n\t$END$\n}", "VAR", "variable()");
        live(JAVA, "thr", "throw new", "throw new $END$");
        live(JAVA, "St", "String", "String $END$");
        live(JAVA, "todo", "Adds a // TODO comment", "// TODO: $END$");

        // Kotlin live templates.
        live(KOTLIN, "main", "main() function", "fun main(args: Array<String>) {\n\t$END$\n}");
        live(KOTLIN, "sout", "Prints a value to System.out", "println($END$)");
        live(KOTLIN, "soutv", "Prints a value to System.out", "println(\"$EXPR$ = $${$EXPR$}\")$END$", "EXPR", "variable()");
        live(KOTLIN, "fun0", "Function with no parameters", "fun $NAME$() {\n\t$END$\n}", "NAME", "");
        live(KOTLIN, "fun1", "Function with one parameter", "fun $NAME$($PARAM$: $TYPE$) {\n\t$END$\n}", "NAME", "", "PARAM", "", "TYPE", "");
        live(KOTLIN, "iter", "Iterates over the elements of an iterable (for-in loop)", "for ($VAR$ in $ITERABLE$) {\n\t$END$\n}", "ITERABLE", "iterable()", "VAR", "elementName(ITERABLE)");
        live(KOTLIN, "ifn", "Inserts an 'if null' expression", "if ($VAR$ == null) {\n\t$END$\n}", "VAR", "variable()");
        live(KOTLIN, "inn", "Inserts an 'if not null' expression", "if ($VAR$ != null) {\n\t$END$\n}", "VAR", "variable()");

        // Java postfix templates: EXPR is the expression before the dot.
        postfix(JAVA, "var", "Introduces a local variable", "$TYPE$ $NAME$ = $EXPR$;$END$", null, "TYPE", "exprType()", "NAME", "varName()");
        postfix(JAVA, "if", "if (expr) {}", "if ($EXPR$) {\n\t$END$\n}", null);
        postfix(JAVA, "else", "if (!expr) {}", "if ($NEGATED$) {\n\t$END$\n}", null, "NEGATED", "=negated()");
        postfix(JAVA, "not", "Negates the expression", "$NEGATED$$END$", null, "NEGATED", "=negated()");
        postfix(JAVA, "null", "if (expr == null) {}", "if ($EXPR$ == null) {\n\t$END$\n}", null);
        postfix(JAVA, "nn", "if (expr != null) {}", "if ($EXPR$ != null) {\n\t$END$\n}", null);
        postfix(JAVA, "for", "Iterates with a for-each loop", "for ($TYPE$ $NAME$ : $EXPR$) {\n\t$END$\n}", null, "TYPE", "elementType(EXPR)", "NAME", "elementName(EXPR)");
        postfix(JAVA, "fori", "for (int i = 0; i < expr.length; i++)", "for (int $INDEX$ = 0; $INDEX$ < $EXPR$$SIZE$; $INDEX$++) {\n\t$END$\n}", null, "INDEX", "index()", "SIZE", "=sizeSuffix()");
        postfix(JAVA, "forr", "for (int i = expr.length - 1; i >= 0; i--)", "for (int $INDEX$ = $EXPR$$SIZE$ - 1; $INDEX$ >= 0; $INDEX$--) {\n\t$END$\n}", null, "INDEX", "index()", "SIZE", "=sizeSuffix()");
        postfix(JAVA, "return", "Returns the expression", "return $EXPR$;$END$", null);
        postfix(JAVA, "sout", "System.out.println(expr)", "System.out.println($EXPR$);$END$", null);
        postfix(JAVA, "soutv", "System.out.println(\"expr = \" + expr)", "System.out.println(\"$QUOTED$ = \" + $EXPR$);$END$", null, "QUOTED", "=quoted()");
        postfix(JAVA, "try", "Surrounds with try / catch", "try {\n\t$EXPR$;$END$\n} catch (Exception e) {\n\tthrow new RuntimeException(e);\n}", null);
        postfix(JAVA, "cast", "Surrounds with a cast", "(($TYPE$) $EXPR$)$END$", null, "TYPE", "");
        postfix(JAVA, "par", "Parenthesizes the expression", "($EXPR$)$END$", null);
        postfix(JAVA, "new", "Inserts a new call for the class", "new $EXPR$($END$)", null);
        postfix(JAVA, "throw", "Throws the expression", "throw $EXPR$;$END$", null);
        postfix(JAVA, "while", "while (expr) {}", "while ($EXPR$) {\n\t$END$\n}", null);
        postfix(JAVA, "stream", "Arrays.stream(expr)", "$STREAM$$END$", null, "STREAM", "=stream()");
        postfix(JAVA, "opt", "Optional.ofNullable(expr)", "Optional.ofNullable($EXPR$)$END$", "java.util.Optional");

        // Kotlin postfix templates.
        postfix(KOTLIN, "var", "Introduces a variable", "val $NAME$ = $EXPR$$END$", null, "NAME", "varName()");
        postfix(KOTLIN, "if", "if (expr) {}", "if ($EXPR$) {\n\t$END$\n}", null);
        postfix(KOTLIN, "else", "if (!expr) {}", "if ($NEGATED$) {\n\t$END$\n}", null, "NEGATED", "=negated()");
        postfix(KOTLIN, "not", "Negates the expression", "$NEGATED$$END$", null, "NEGATED", "=negated()");
        postfix(KOTLIN, "null", "if (expr == null) {}", "if ($EXPR$ == null) {\n\t$END$\n}", null);
        postfix(KOTLIN, "nn", "if (expr != null) {}", "if ($EXPR$ != null) {\n\t$END$\n}", null);
        postfix(KOTLIN, "for", "Iterates with a for-in loop", "for ($NAME$ in $EXPR$) {\n\t$END$\n}", null, "NAME", "elementName(EXPR)");
        postfix(KOTLIN, "return", "Returns the expression", "return $EXPR$$END$", null);
        postfix(KOTLIN, "sout", "println(expr)", "println($EXPR$)$END$", null);
        postfix(KOTLIN, "try", "Surrounds with try / catch", "try {\n\t$EXPR$$END$\n} catch (e: Exception) {\n\tthrow RuntimeException(e)\n}", null);
        postfix(KOTLIN, "par", "Parenthesizes the expression", "($EXPR$)$END$", null);
        postfix(KOTLIN, "throw", "Throws the expression", "throw $EXPR$$END$", null);
        postfix(KOTLIN, "while", "while (expr) {}", "while ($EXPR$) {\n\t$END$\n}", null);
    }

    private CodeTemplates() {}

    private static LinkedHashMap<String, String> vars(String... pairs) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    private static void live(Set<Syntax.Lang> langs, String key, String description, String body, String... pairs) {
        BUILT_IN.add(new Template(key, description, body, vars(pairs), langs, false, null));
    }

    private static void postfix(Set<Syntax.Lang> langs, String key, String description, String body, String importName, String... pairs) {
        LinkedHashMap<String, String> v = vars(pairs);
        v.putIfAbsent("EXPR", "=expr()");
        BUILT_IN.add(new Template(key, description, body, v, langs, true, importName));
    }

    static List<Template> builtIn() { return List.copyOf(BUILT_IN); }

    // ── User templates ────────────────────────────────────────────────────

    /**
     * Extra templates from a JSON file, {@code templates-code.json} at the data folder's root: an array of
     * {@code {"lang": "java"|"kotlin", "key", "description", "body", "postfix": false, "import": null, "variables": {"NAME": "default"}}}.
     * The file is re-read when it changes; a broken file is ignored.
     */
    static void useUserFile(Path file) {
        userFile = file;
        userStamp = -1;
        user = List.of();
    }

    static List<Template> parseUser(String json) {
        List<Template> out = new ArrayList<>();
        Object root = Json.parse(json);
        if (!(root instanceof List<?> list)) return out;
        for (Object o : list) {
            String key = Json.str(o, "key"), body = Json.str(o, "body");
            if (key == null || body == null || key.isBlank() || !key.chars().allMatch(ch -> Character.isLetterOrDigit(ch) || ch == '_')) continue;
            Syntax.Lang lang = "kotlin".equalsIgnoreCase(Json.strOr(o, "java", "lang")) ? Syntax.Lang.KOTLIN : Syntax.Lang.JAVA;
            LinkedHashMap<String, String> v = new LinkedHashMap<>();
            if (Json.at(o, "variables") instanceof Map<?, ?> m) for (var e : m.entrySet()) if (e.getValue() instanceof String s) v.put(String.valueOf(e.getKey()), s);
            boolean postfix = Json.bool(o, "postfix");
            if (postfix) v.putIfAbsent("EXPR", "=expr()");
            out.add(new Template(key, Json.strOr(o, key, "description"), body, v, EnumSet.of(lang), postfix, Json.str(o, "import")));
        }
        return out;
    }

    private static List<Template> all() {
        Path file = userFile;
        if (file != null) {
            try {
                long stamp = Files.exists(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
                if (stamp != userStamp) {
                    userStamp = stamp;
                    user = stamp == 0 ? List.of() : parseUser(Files.readString(file));
                }
            } catch (Exception e) {
                user = List.of();
            }
        }
        List<Template> list = user;
        if (list.isEmpty()) return BUILT_IN;
        List<Template> merged = new ArrayList<>(list);
        for (Template t : BUILT_IN) if (list.stream().noneMatch(u -> u.key().equals(t.key()) && u.postfix() == t.postfix() && u.langs().equals(t.langs()))) merged.add(t);
        return merged;
    }

    // ── Suggestions ───────────────────────────────────────────────────────

    /** Live templates whose key matches the identifier being typed ({@code prefix}, ending at {@code cursor}). */
    static List<Completion.Item> live(Syntax.Lang lang, String text, int cursor, String prefix, SymbolIndex.Parsed buffer) {
        List<Completion.Item> out = new ArrayList<>();
        if (prefix.length() < 2 || inCommentOrString(lang, text, cursor)) return out;
        Context ctx = context(lang, text, cursor, buffer, null, null);
        for (Template t : all()) {
            if (t.postfix() || !t.langs().contains(lang)) continue;
            double match = Completion.matchScore(prefix, t.key());
            if (match < 0 || !t.key().startsWith(prefix.substring(0, 1))) continue;
            Expansion e = expand(t, ctx);
            double score = t.key().equals(prefix) ? 2000 : 850 + match;
            out.add(new Completion.Item(t.key(), e.text(), "template", t.description(), t.importName(), e.caret(), score, e, prefix.length()));
        }
        return out;
    }

    /**
     * Postfix templates after {@code expr.}: {@code dot} is the dot's offset, {@code prefix} what follows it up to the
     * caret, {@code type} the expression's type when known. Empty when there's no expression right before the dot.
     */
    static List<Completion.Item> postfix(Syntax.Lang lang, String text, int dot, int cursor, String prefix, String type, SymbolIndex.Parsed buffer) {
        List<Completion.Item> out = new ArrayList<>();
        if (lang != Syntax.Lang.JAVA && lang != Syntax.Lang.KOTLIN) return out;
        int start = expressionStart(text, dot);
        if (start < 0 || inCommentOrString(lang, text, start)) return out;
        String expr = text.substring(start, dot);
        boolean number = isNumberLike(expr);
        if (expr.isBlank() || number && prefix.isEmpty()) return out;
        Context ctx = context(lang, text, start, buffer, expr, type);
        for (Template t : all()) {
            if (!t.postfix() || !t.langs().contains(lang)) continue;
            if (number && !Set.of("fori", "forr", "var", "return", "sout", "par").contains(t.key())) continue;
            double match = prefix.isEmpty() ? 0 : Completion.matchScore(prefix, t.key());
            if (match < 0 || !prefix.isEmpty() && !t.key().startsWith(prefix.substring(0, 1))) continue;
            Expansion e = expand(t, ctx);
            double score = t.key().equals(prefix) ? 2000 : prefix.isEmpty() ? 90 : 700 + match;
            out.add(new Completion.Item(t.key(), e.text(), "template", t.description(), t.importName(), e.caret(), score, e, cursor - start));
        }
        return out;
    }

    /** The start of the expression ending just before {@code dot} on the same line: a chain of names, calls, indexes, literals or a parenthesized group; -1 when there's none. */
    static int expressionStart(String text, int dot) {
        int i = dot;
        int lineStart = text.lastIndexOf('\n', Math.max(0, dot - 1)) + 1;
        boolean any = false;
        while (i > lineStart) {
            char ch = text.charAt(i - 1);
            if (ch == ')' || ch == ']') {
                char open = ch == ')' ? '(' : '[';
                int depth = 0, j = i - 1;
                for (; j >= lineStart; j--) {
                    char c = text.charAt(j);
                    if (c == '"' || c == '\'') { int q = skipQuoteBack(text, j, lineStart); if (q < 0) return -1; j = q; continue; }
                    if (c == ch) depth++;
                    else if (c == open && --depth == 0) break;
                }
                if (j < lineStart) return -1;
                i = j;
                any = true;
                continue;
            }
            if (ch == '"' || ch == '\'') {
                int q = skipQuoteBack(text, i - 1, lineStart);
                if (q < 0) return -1;
                i = q;
                any = true;
                continue;
            }
            if (ch == '>' && i - 2 >= lineStart && text.charAt(i - 2) == '<') { i -= 2; continue; } // new ArrayList<>()
            if (ch == '>') {
                int depth = 0, j = i - 1;
                for (; j >= lineStart; j--) {
                    char c = text.charAt(j);
                    if (c == '>') depth++;
                    else if (c == '<' && --depth == 0) break;
                    else if (!(Completion.isIdent(c) || c == ',' || c == ' ' || c == '.' || c == '?' || c == '[' || c == ']')) { j = lineStart - 1; break; }
                }
                if (j < lineStart) break;
                i = j;
                continue;
            }
            if (Completion.isIdent(ch)) {
                int end = i;
                while (i > lineStart && Completion.isIdent(text.charAt(i - 1))) i--;
                any = true;
                String word = text.substring(i, end);
                // "new Foo" belongs together.
                int k = i;
                while (k > lineStart && text.charAt(k - 1) == ' ') k--;
                if (k >= lineStart + 3 && text.startsWith("new", k - 3) && (k - 3 == lineStart || !Completion.isIdent(text.charAt(k - 4))) && k < i) { i = k - 3; break; }
                if (word.equals("return") || word.equals("new")) return -1;
                if (i >= lineStart + 2 && text.startsWith("?.", i - 2)) { i -= 2; continue; }
                if (i >= lineStart + 3 && text.startsWith("!!.", i - 3)) { i -= 3; continue; }
                if (i >= lineStart + 2 && text.startsWith("::", i - 2)) { i -= 2; continue; }
                if (i > lineStart && text.charAt(i - 1) == '.') { i--; continue; }
                break;
            }
            if (ch == '.' && any) { i--; continue; }
            break;
        }
        if (!any) return -1;
        String expr = text.substring(i, dot).strip();
        if (expr.isEmpty() || JAVA_KEYWORDS.contains(expr) && !expr.equals("this")) return -1;
        return i + (text.substring(i, dot).length() - text.substring(i, dot).stripLeading().length());
    }

    private static int skipQuoteBack(String text, int closing, int lineStart) {
        char q = text.charAt(closing);
        for (int j = closing - 1; j >= lineStart; j--) {
            if (text.charAt(j) == q && (j == lineStart || text.charAt(j - 1) != '\\')) return j;
        }
        return -1;
    }

    private static boolean isNumberLike(String expr) {
        return !expr.isEmpty() && (Character.isDigit(expr.charAt(0)) || expr.charAt(0) == '-');
    }

    /** True inside a // or # line comment, a /* block comment, or a string on the caret's line (a cheap check). */
    static boolean inCommentOrString(Syntax.Lang lang, String text, int cursor) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, cursor - 1)) + 1;
        String line = text.substring(lineStart, Math.min(text.length(), cursor));
        boolean dq = false, sq = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (!dq && !sq && c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') return true;
            if (c == '\\') { i++; continue; }
            if (c == '"' && !sq) dq = !dq;
            else if (c == '\'' && !dq) sq = !sq;
        }
        if (dq || sq) return true;
        int open = text.lastIndexOf("/*", cursor), close = text.lastIndexOf("*/", cursor);
        return open >= 0 && open > close;
    }

    // ── Expansion ─────────────────────────────────────────────────────────

    static Context context(Syntax.Lang lang, String text, int cursor, SymbolIndex.Parsed buffer, String expr, String exprType) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, cursor - 1)) + 1;
        int k = lineStart;
        while (k < text.length() && (text.charAt(k) == ' ' || text.charAt(k) == '\t')) k++;
        return new Context(lang, text, cursor, buffer, text.substring(lineStart, Math.min(k, cursor)), indentUnitOf(text), expr, exprType);
    }

    /** The file's indent unit: a tab when more lines start with tabs than spaces, else the smallest space step seen (4 when unsure). */
    static String indentUnitOf(String text) {
        int tabs = 0, spaced = 0, step = 0;
        int i = 0;
        while (i < text.length()) {
            int end = text.indexOf('\n', i);
            if (end < 0) end = text.length();
            if (i < end && text.charAt(i) == '\t') tabs++;
            else {
                int s = 0;
                while (i + s < end && text.charAt(i + s) == ' ') s++;
                if (s > 0 && i + s < end) { spaced++; step = step == 0 ? s : Math.min(step, s); }
            }
            i = end + 1;
        }
        if (tabs > spaced) return "\t";
        return step == 2 ? "  " : "    ";
    }

    /** Fills {@code t} in for {@code ctx}. */
    static Expansion expand(Template t, Context ctx) {
        Map<String, String> values = new HashMap<>();
        for (var e : t.vars().entrySet()) values.put(e.getKey(), resolve(e.getValue(), ctx, values));
        StringBuilder out = new StringBuilder();
        Map<String, List<int[]>> ranges = new LinkedHashMap<>();
        int end = -1;
        String body = t.body();
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '$') {
                if (i + 1 < body.length() && body.charAt(i + 1) == '$') { out.append('$'); i++; continue; }
                int close = body.indexOf('$', i + 1);
                if (close < 0) { out.append(c); continue; }
                String name = body.substring(i + 1, close);
                i = close;
                if (name.equals("END")) { end = out.length(); continue; }
                String value = values.containsKey(name) ? values.get(name) : "";
                int start = out.length();
                out.append(value);
                String spec = t.vars().get(name);
                if (spec == null || !spec.startsWith("=")) ranges.computeIfAbsent(name, n -> new ArrayList<>()).add(new int[]{start, out.length()});
            } else if (c == '\n') {
                out.append('\n').append(ctx.indent());
            } else if (c == '\t') {
                out.append(ctx.unit());
            } else {
                out.append(c);
            }
        }
        List<Stop> stops = new ArrayList<>();
        for (String name : t.vars().keySet()) if (ranges.containsKey(name)) stops.add(new Stop(name, List.copyOf(ranges.get(name))));
        for (var e : ranges.entrySet()) if (!t.vars().containsKey(e.getKey())) stops.add(new Stop(e.getKey(), List.copyOf(e.getValue())));
        return new Expansion(out.toString(), List.copyOf(stops), end);
    }

    private static String resolve(String spec, Context ctx, Map<String, String> earlier) {
        String s = spec.startsWith("=") ? spec.substring(1) : spec;
        int paren = s.indexOf('(');
        if (paren < 0 || !s.endsWith(")")) return s; // plain default text
        String fn = s.substring(0, paren), arg = s.substring(paren + 1, s.length() - 1).strip();
        String argValue = arg.isEmpty() ? null : arg.equals("EXPR") ? ctx.expr() : earlier.getOrDefault(arg, "");
        return switch (fn) {
            case "expr" -> ctx.expr() == null ? "" : ctx.expr();
            case "exprType" -> exprTypeName(ctx);
            case "varName" -> varName(ctx);
            case "negated" -> negate(ctx.expr());
            case "quoted" -> ctx.expr() == null ? "" : ctx.expr().replace("\\", "\\\\").replace("\"", "\\\"");
            case "sizeSuffix" -> sizeSuffix(ctx);
            case "stream" -> isArrayType(typeOf(ctx, ctx.expr())) ? "Arrays.stream(" + ctx.expr() + ")" : ctx.expr() + ".stream()";
            case "index" -> index(ctx);
            case "limit" -> limit(ctx);
            case "variable" -> nearest(ctx, l -> true);
            case "iterable" -> nearest(ctx, l -> isArrayType(l.type()) || isIterableType(l.type()) || (l.type() == null || l.type().isBlank()) && pluralName(l.name()));
            case "array" -> nearest(ctx, l -> isArrayType(l.type()));
            case "list" -> nearest(ctx, l -> isListType(l.type()));
            case "elementType" -> elementType(typeOf(ctx, argValue));
            case "elementName" -> elementName(argValue, typeOf(ctx, argValue), ctx);
            case "className" -> className(ctx);
            case "methodName" -> methodName(ctx);
            case "params" -> params(ctx);
            default -> "";
        };
    }

    // ── Context helpers ───────────────────────────────────────────────────

    /** Locals and parameters declared before the caret in the enclosing method, nearest first. */
    private static List<SymbolIndex.Local> locals(Context ctx) {
        if (ctx.buffer() == null) return List.of();
        int from = methodOffset(ctx);
        List<SymbolIndex.Local> list = new ArrayList<>();
        for (SymbolIndex.Local l : ctx.buffer().locals()) if (l.offset() < ctx.cursor() && l.offset() >= from) list.add(l);
        list.sort(Comparator.comparingInt(SymbolIndex.Local::offset).reversed());
        return list;
    }

    private static String nearest(Context ctx, java.util.function.Predicate<SymbolIndex.Local> test) {
        for (SymbolIndex.Local l : locals(ctx)) {
            SymbolIndex.Local typed = l.type() == null ? new SymbolIndex.Local(l.name(), "", l.offset()) : l;
            if (!l.name().isEmpty() && test.test(typed)) return l.name();
        }
        if (ctx.buffer() != null) {
            String cls = className(ctx);
            for (SymbolIndex.Symbol s : ctx.buffer().symbols())
                if ((s.kind() == SymbolIndex.Kind.FIELD || s.kind() == SymbolIndex.Kind.PROPERTY) && Objects.equals(s.container(), cls)
                        && test.test(new SymbolIndex.Local(s.name(), s.type() == null ? "" : s.type(), s.offset()))) return s.name();
        }
        return "";
    }

    /** The declared type of a name visible at the caret (a local, parameter or field), else the expression's known type. */
    private static String typeOf(Context ctx, String name) {
        if (name == null || name.isEmpty()) return null;
        if (name.equals(ctx.expr()) && ctx.exprType() != null && !isIdentifier(name)) return ctx.exprType();
        if (isIdentifier(name)) {
            for (SymbolIndex.Local l : locals(ctx)) if (l.name().equals(name)) return l.type();
            if (ctx.buffer() != null) for (SymbolIndex.Symbol s : ctx.buffer().symbols())
                if ((s.kind() == SymbolIndex.Kind.FIELD || s.kind() == SymbolIndex.Kind.PROPERTY) && s.name().equals(name)) return s.type();
        }
        if (name.equals(ctx.expr())) {
            if (ctx.exprType() != null) return ctx.exprType();
            String e = name.strip();
            if (e.startsWith("new ")) {
                String rest = e.substring(4).strip();
                int cut = rest.indexOf('(');
                if (cut > 0) return rest.substring(0, cut).replace("<>", "").strip();
            }
            if (e.startsWith("\"")) return "String";
        }
        return null;
    }

    private static boolean isIdentifier(String s) {
        if (s.isEmpty() || !Character.isJavaIdentifierStart(s.charAt(0))) return false;
        for (int i = 1; i < s.length(); i++) if (!Character.isJavaIdentifierPart(s.charAt(i))) return false;
        return true;
    }

    static boolean isArrayType(String type) {
        return type != null && (type.strip().endsWith("[]") || type.startsWith("Array<") || type.endsWith("Array") && !type.equals("Array") && Character.isUpperCase(type.charAt(0)) && type.length() <= 12);
    }

    static boolean isIterableType(String type) {
        if (type == null) return false;
        String raw = type.strip();
        int lt = raw.indexOf('<');
        String base = (lt < 0 ? raw : raw.substring(0, lt)).strip();
        base = base.substring(base.lastIndexOf('.') + 1);
        return ITERABLE_TYPES.contains(base);
    }

    static boolean isListType(String type) {
        if (type == null) return false;
        String raw = type.strip();
        int lt = raw.indexOf('<');
        String base = (lt < 0 ? raw : raw.substring(0, lt)).strip();
        return LIST_TYPES.contains(base.substring(base.lastIndexOf('.') + 1));
    }

    /** The element type of an array or collection type ({@code String[]} → String, {@code List<Foo>} → Foo); {@code var} when unknown. */
    static String elementType(String type) {
        if (type == null || type.isBlank()) return "var";
        String t = type.strip();
        if (t.endsWith("[]")) return t.substring(0, t.length() - 2).strip();
        int lt = t.indexOf('<'), gt = t.lastIndexOf('>');
        if (lt > 0 && gt > lt && isIterableType(t)) {
            String inner = t.substring(lt + 1, gt).strip();
            if (inner.startsWith("? extends ")) inner = inner.substring(10).strip();
            if (!inner.contains(",") && !inner.equals("?")) return inner;
        }
        return "var";
    }

    /** A name for one element: players → player, entries → entry, else from the element type, else "item". */
    static String elementName(String collection, String type, Context ctx) {
        String base = null;
        if (collection != null && !collection.isEmpty()) {
            String last = lastName(collection);
            if (last != null && last.length() > 2) base = singular(last);
        }
        if (base == null || base.equals(lastName(collection))) {
            String element = elementType(type);
            if (!element.equals("var")) base = decapitalize(simpleName(element));
            else if (base == null || base.equals(lastName(collection))) base = "item";
        }
        return unique(base, ctx);
    }

    /** A name that reads like a collection when its type isn't known (Kotlin's {@code val items = listOf(…)}): players, entries, itemList. */
    static boolean pluralName(String name) {
        return name.length() > 2 && (name.endsWith("s") && !name.endsWith("ss") || name.endsWith("List") || name.endsWith("Set") || name.endsWith("Array"));
    }

    static String singular(String word) {
        if (word.endsWith("ies") && word.length() > 3) return word.substring(0, word.length() - 3) + "y";
        if (word.endsWith("xes") || word.endsWith("ches") || word.endsWith("shes") || word.endsWith("sses")) return word.substring(0, word.length() - 2);
        if (word.endsWith("s") && !word.endsWith("ss") && word.length() > 1) return word.substring(0, word.length() - 1);
        if (word.endsWith("List") && word.length() > 4) return word.substring(0, word.length() - 4);
        if (word.endsWith("Array") && word.length() > 5) return word.substring(0, word.length() - 5);
        return word;
    }

    /** The last plain name in an expression: {@code mc.player} → player, {@code getItems()} → items, {@code new Foo()} → foo. */
    static String lastName(String expr) {
        if (expr == null) return null;
        String e = expr.strip();
        if (e.startsWith("new ")) {
            String rest = e.substring(4).strip();
            int cut = rest.indexOf('(');
            String type = (cut > 0 ? rest.substring(0, cut) : rest).replace("<>", "");
            int lt = type.indexOf('<');
            if (lt > 0) type = type.substring(0, lt);
            return decapitalize(simpleName(type.strip()));
        }
        int end = e.length();
        while (end > 0 && (e.charAt(end - 1) == ')' || e.charAt(end - 1) == ']')) {
            char close = e.charAt(end - 1), open = close == ')' ? '(' : '[';
            int depth = 0, j = end - 1;
            for (; j >= 0; j--) {
                if (e.charAt(j) == close) depth++;
                else if (e.charAt(j) == open && --depth == 0) break;
            }
            if (j < 0) return null;
            end = j;
        }
        int start = end;
        while (start > 0 && Completion.isIdent(e.charAt(start - 1))) start--;
        if (start == end) return null;
        String name = e.substring(start, end);
        for (String p : List.of("get", "is", "has", "to", "as", "find", "create", "load", "read", "compute", "build")) {
            if (name.length() > p.length() && name.startsWith(p) && Character.isUpperCase(name.charAt(p.length()))) {
                name = decapitalize(name.substring(p.length()));
                break;
            }
        }
        return name;
    }

    private static String simpleName(String type) {
        String t = type.strip();
        int lt = t.indexOf('<');
        if (lt > 0) t = t.substring(0, lt);
        return t.substring(t.lastIndexOf('.') + 1).replace("[]", "");
    }

    static String decapitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        int upper = 0;
        while (upper < s.length() && Character.isUpperCase(s.charAt(upper))) upper++;
        if (upper == 0) return s;
        if (upper == s.length()) return s.toLowerCase(Locale.ROOT);
        if (upper == 1) return Character.toLowerCase(s.charAt(0)) + s.substring(1);
        return s.substring(0, upper - 1).toLowerCase(Locale.ROOT) + s.substring(upper - 1);
    }

    private static String unique(String base, Context ctx) {
        if (base == null || base.isEmpty()) base = "item";
        if (JAVA_KEYWORDS.contains(base)) base = base + "Value";
        Set<String> taken = new HashSet<>();
        for (SymbolIndex.Local l : locals(ctx)) taken.add(l.name());
        String name = base;
        for (int n = 2; taken.contains(name) && n < 50; n++) name = base + n;
        return name;
    }

    private static String varName(Context ctx) {
        String last = lastName(ctx.expr());
        String name = last;
        if (name == null || name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) {
            String type = typeOf(ctx, ctx.expr());
            if (type != null && !type.isBlank()) name = decapitalize(simpleName(type));
        }
        if (name == null || name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) name = ctx.expr() != null && ctx.expr().startsWith("\"") ? "text" : "value";
        if (name.equals(ctx.expr())) name = name + "Copy";
        return unique(name, ctx);
    }

    private static String exprTypeName(Context ctx) {
        String type = typeOf(ctx, ctx.expr());
        if (type == null || type.isBlank()) return "var";
        return type.strip();
    }

    private static String negate(String expr) {
        if (expr == null) return "";
        String e = expr.strip();
        if (e.startsWith("!") && !e.startsWith("!=")) {
            String inner = e.substring(1).strip();
            if (inner.startsWith("(") && inner.endsWith(")")) inner = inner.substring(1, inner.length() - 1);
            return inner;
        }
        boolean simple = e.chars().allMatch(c -> Completion.isIdent((char) c) || c == '.' || c == '(' || c == ')' || c == '[' || c == ']' || c == '"' || c == ',' || c == ' ' || c == '!');
        return simple && !e.contains(" ") ? "!" + e : "!(" + e + ")";
    }

    private static String sizeSuffix(Context ctx) {
        String type = typeOf(ctx, ctx.expr());
        if (isArrayType(type)) return ".length";
        if (isIterableType(type)) return ".size()";
        if (type != null && Set.of("int", "long", "short", "byte", "Integer", "Long").contains(type.strip())) return "";
        if (isNumberLike(ctx.expr())) return "";
        if (ctx.expr() != null && (ctx.expr().endsWith("length") || ctx.expr().endsWith("size()") || ctx.expr().endsWith("count()"))) return "";
        return ".size()";
    }

    private static String index(Context ctx) {
        Set<String> taken = new HashSet<>();
        for (SymbolIndex.Local l : locals(ctx)) taken.add(l.name());
        for (String n : List.of("i", "j", "k", "m", "n")) if (!taken.contains(n)) return n;
        return "index";
    }

    private static String limit(Context ctx) {
        for (SymbolIndex.Local l : locals(ctx)) {
            if (isArrayType(l.type())) return l.name() + ".length";
            if (isIterableType(l.type())) return l.name() + ".size()";
        }
        return "";
    }

    /** The offset where the method around the caret is declared (0 when not inside one). */
    private static int methodOffset(Context ctx) {
        if (ctx.buffer() == null) return 0;
        int best = 0;
        String cls = classAt(ctx);
        for (SymbolIndex.Symbol s : ctx.buffer().symbols())
            if ((s.kind() == SymbolIndex.Kind.METHOD || s.kind() == SymbolIndex.Kind.FUNCTION) && s.offset() < ctx.cursor() && s.offset() > best
                    && (cls == null || Objects.equals(s.container(), cls) || s.container() == null)) best = s.offset();
        return best;
    }

    private static String classAt(Context ctx) {
        if (ctx.buffer() == null) return null;
        SymbolIndex.Range best = null;
        for (SymbolIndex.Range r : ctx.buffer().types()) if (r.start() <= ctx.cursor() && ctx.cursor() <= r.end() && (best == null || r.start() > best.start())) best = r;
        return best == null ? null : best.name();
    }

    private static String className(Context ctx) {
        String c = classAt(ctx);
        return c == null ? "" : c;
    }

    private static String methodName(Context ctx) {
        SymbolIndex.Symbol m = methodSymbol(ctx);
        return m == null ? "" : m.name();
    }

    private static SymbolIndex.Symbol methodSymbol(Context ctx) {
        if (ctx.buffer() == null) return null;
        int at = methodOffset(ctx);
        if (at == 0) return null;
        for (SymbolIndex.Symbol s : ctx.buffer().symbols()) if (s.offset() == at && (s.kind() == SymbolIndex.Kind.METHOD || s.kind() == SymbolIndex.Kind.FUNCTION)) return s;
        return null;
    }

    /** {@code "a = " + a + ", b = " + b} for the enclosing method's parameters, or {@code ""}. */
    private static String params(Context ctx) {
        SymbolIndex.Symbol m = methodSymbol(ctx);
        if (m == null || m.params() == null) return "\"\"";
        String p = m.params().strip();
        if (p.startsWith("(")) p = p.substring(1);
        if (p.endsWith(")")) p = p.substring(0, p.length() - 1);
        List<String> names = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i <= p.length(); i++) {
            char c = i < p.length() ? p.charAt(i) : ',';
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                String part = p.substring(from, i).strip();
                from = i + 1;
                if (part.isEmpty()) continue;
                String name;
                if (part.contains(":")) name = part.substring(0, part.indexOf(':')).strip();
                else {
                    String[] words = part.split("\\s+");
                    name = words[words.length - 1];
                }
                name = name.replace("...", "");
                if (!name.isEmpty()) names.add(name);
            }
        }
        if (names.isEmpty()) return "\"\"";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            b.append(i == 0 ? "\"" : " + \", ").append(names.get(i)).append(" = \" + ").append(names.get(i));
        }
        return b.toString();
    }
}
