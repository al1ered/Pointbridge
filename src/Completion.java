import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Code completion at a cursor (REMOTE.md, Editing, {@code /v1/complete}): identifiers and declarations in the unsaved
 * text, the project's own declarations from {@link SymbolIndex}, JDK classes and their members for Java and Kotlin, and
 * the language's keywords. After a {@code .} the receiver's type is worked out from the text where it can be (a local,
 * a parameter, a field, a class name, {@code this}, {@code super}, or a call whose return type is known) and its
 * members come first.
 */
final class Completion {
    /** One suggestion. {@code insert} replaces the prefix; {@code caret} is where the caret goes inside it (-1: at its end). */
    record Item(String label, String insert, String kind, String detail, String importName, int caret, double score,
                CodeTemplates.Expansion expansion, int replace) {
        Item(String label, String insert, String kind, String detail, String importName, int caret, double score) {
            this(label, insert, kind, detail, importName, caret, score, null, -1);
        }

        /** How many characters before the caret accepting replaces: the prefix, or for a postfix template the expression too. */
        int replaced(String prefix) { return replace >= 0 ? replace : prefix.length(); }
    }

    record Result(String prefix, List<Item> items) {}

    static final int MAX_ITEMS = 50;

    private Completion() {}

    /** A resolved type: a project declaration, a JDK class, or both unknown (null result instead). */
    private record TypeRef(String name, SymbolIndex.Symbol project, Class<?> jdk, boolean statics) {}

    /** Context shared while completing one request. */
    private static final class Ctx {
        Syntax.Lang lang;
        SymbolIndex.Family family;
        SymbolIndex.GroupView group;
        SymbolIndex.Parsed buffer;
        Path file;
        String text;
        int cursor;
        String prefix;
        final Map<String, Item> items = new HashMap<>();
        final Set<String> importedTypes = new HashSet<>(), importedPackages = new HashSet<>();
        final Map<String, String> importedFqcn = new HashMap<>();
    }

    static Result complete(SymbolIndex index, Syntax.Lang lang, Path file, String text, int line, int col) {
        return completeIn(index == null ? null : family(lang) == null ? SymbolIndex.GroupView.EMPTY : index.view().group(SymbolIndex.group(family(lang))), lang, file, text, line, col);
    }

    /**
     * Completion against a given world instead of the project's index: a learn exercise's own files, say
     * ({@link #worldOf}). {@code indexed} null means no index at all.
     */
    static Result completeIn(SymbolIndex.GroupView indexed, Syntax.Lang lang, Path file, String text, int line, int col) {
        SymbolIndex.Family family = family(lang);
        Ctx c = new Ctx();
        c.lang = lang;
        c.family = family;
        c.file = file == null ? null : file.toAbsolutePath().normalize();
        c.text = text;
        c.cursor = offsetOf(text, line, col);
        int start = c.cursor;
        while (start > 0 && isIdent(text.charAt(start - 1))) start--;
        c.prefix = text.substring(start, c.cursor);
        if (family == null) {
            words(c, start);
            return finish(c);
        }
        c.buffer = SymbolIndex.parse(family, c.file, text);
        c.group = indexed == null ? SymbolIndex.GroupView.EMPTY : withBuffer(indexed, c);
        return completeParsed(c, start);
    }

    /** The symbols of a few in-memory files (each named by {@code path} under {@code root}), as completion's world. */
    static SymbolIndex.GroupView worldOf(Syntax.Lang lang, Path root, Map<String, String> files) {
        SymbolIndex.Family family = family(lang);
        if (family == null) return SymbolIndex.GroupView.EMPTY;
        List<SymbolIndex.Symbol> all = new ArrayList<>();
        for (var f : files.entrySet()) {
            Syntax.Lang fileLang = Syntax.detect(f.getKey());
            if (family(fileLang) != family) continue;
            all.addAll(SymbolIndex.parse(family, root.resolve(f.getKey()).toAbsolutePath().normalize(), f.getValue()).symbols());
        }
        return SymbolIndex.groupView(all);
    }

    private static SymbolIndex.Family family(Syntax.Lang lang) {
        return switch (lang) {
            case JAVA -> SymbolIndex.Family.JAVA;
            case KOTLIN -> SymbolIndex.Family.KOTLIN;
            case GROOVY -> SymbolIndex.Family.GROOVY;
            case JAVASCRIPT, TYPESCRIPT -> SymbolIndex.Family.JS;
            case PYTHON -> SymbolIndex.Family.PYTHON;
            default -> null;
        };
    }

    /** Everything after the buffer is parsed and the world is set: members after a dot, else names in scope. */
    private static Result completeParsed(Ctx c, int start) {
        Syntax.Lang lang = c.lang;
        SymbolIndex.Family family = c.family;
        String text = c.text;
        readImports(c);

        int dot = start - 1;
        while (dot >= 0 && (text.charAt(dot) == ' ' || text.charAt(dot) == '\t')) dot--;
        boolean member = dot >= 0 && text.charAt(dot) == '.' && !(dot > 0 && text.charAt(dot - 1) == '.');
        boolean safeCall = member && dot > 0 && text.charAt(dot - 1) == '?';
        if (member) {
            String receiver = text.substring(Math.max(0, dot - 400), safeCall ? dot - 1 : dot);
            List<String> chain = chain(receiver);
            TypeRef type = chain.isEmpty() ? null : resolveChain(c, chain);
            if (type != null) membersOf(c, type, 1000, new HashSet<>(), 0);
            if (type == null || c.items.isEmpty()) {
                // Unknown receiver (a library type, say): what this file already uses on the same expression, then any
                // project member with the prefix.
                if (!chain.isEmpty()) usedMembers(c, chain.getLast(), dot);
                if (!c.prefix.isEmpty()) for (SymbolIndex.Symbol s : c.group.members()) offerSymbol(c, s, 300, null);
            }
            if (type != null && type.statics() && family != SymbolIndex.Family.PYTHON) offer(c, "class", "class", "keyword", null, null, -1, 200);
            for (Item t : CodeTemplates.postfix(lang, text, dot, c.cursor, c.prefix, type == null ? null : type.name(), c.buffer)) c.items.put("template:" + t.label(), t);
            return finish(c);
        }

        // Locals and parameters declared before the cursor, nearest first.
        List<SymbolIndex.Local> locals = new ArrayList<>(c.buffer.locals());
        locals.sort(Comparator.comparingInt(SymbolIndex.Local::offset).reversed());
        for (SymbolIndex.Local l : locals) if (l.offset() <= c.cursor && !atCursor(c, l.offset(), l.name())) offer(c, l.name(), l.name(), "variable", simple(l.type()), null, -1, 900);

        // The enclosing type's members (and its supertypes'), then everything the file itself declares.
        String enclosing = enclosingType(c);
        if (enclosing != null) {
            TypeRef self = resolveType(c, enclosing);
            if (self != null) membersOf(c, self, 800, new HashSet<>(), 0);
        }
        for (SymbolIndex.Symbol s : c.buffer.symbols()) if (s.container() == null || s.isType()) offerSymbol(c, s, 700, null);

        // Project types and top-level declarations.
        for (SymbolIndex.Symbol s : c.group.types()) offerSymbol(c, s, 600, importFor(c, s));
        for (SymbolIndex.Symbol s : c.group.globals()) offerSymbol(c, s, 550, null);

        if (family == SymbolIndex.Family.JAVA || family == SymbolIndex.Family.KOTLIN || family == SymbolIndex.Family.GROOVY) jdkTypes(c);
        for (String k : keywords(lang)) if (matchScore(c.prefix, k) >= 0 && !k.equals(c.prefix)) offer(c, k, k, "keyword", null, null, -1, 300);
        words(c, start);
        for (Item t : CodeTemplates.live(lang, text, c.cursor, c.prefix, c.buffer)) c.items.put("template:" + t.label(), t);
        return finish(c);
    }

    // ── Results ───────────────────────────────────────────────────────────

    private static Result finish(Ctx c) {
        List<Item> list = new ArrayList<>(c.items.values());
        list.sort(Comparator.comparingDouble(Item::score).reversed().thenComparing(Item::label));
        // Templates ranked below the cut still come at the end (postfix templates after a bare dot).
        List<Item> kept = new ArrayList<>(list.subList(0, Math.min(MAX_ITEMS, list.size())));
        for (Item i : list.subList(kept.size(), list.size())) if (i.expansion() != null) kept.add(i);
        return new Result(c.prefix, List.copyOf(kept));
    }

    /** Adds a suggestion when it matches the prefix, keeping the best score per label. */
    private static void offer(Ctx c, String name, String label, String kind, String detail, String importName, int caret, double base) {
        double match = matchScore(c.prefix, name);
        if (match < 0) return;
        String insert = label;
        double score = base + match - (c.prefix.isEmpty() ? 0 : Math.min(name.length(), 40) * .3) - (name.startsWith("_") && !c.prefix.startsWith("_") ? 5 : 0);
        if (kind.equals("method") || kind.equals("function")) {
            boolean hasParams = label.indexOf('(') >= 0 && !label.endsWith("()");
            boolean parenFollows = c.cursor < c.text.length() && c.text.charAt(c.cursor) == '(';
            insert = parenFollows ? name : name + "()";
            caret = parenFollows ? -1 : hasParams ? name.length() + 1 : -1;
        } else {
            insert = name;
        }
        Item item = new Item(label, insert, kind, detail, importName, caret, score);
        Item old = c.items.get(label);
        if (old == null || old.score() < score) c.items.put(label, item);
    }

    private static void offerSymbol(Ctx c, SymbolIndex.Symbol s, double base, String importName) {
        if (s.name().startsWith("__") && !c.prefix.startsWith("_")) return; // Python's dunder methods only when asked for
        String kind = kindName(s);
        String label = s.isFunction() ? s.name() + (s.params() == null ? "()" : shortParams(s.params())) : s.name();
        String detail;
        if (s.isType()) detail = s.pkg();
        else if (s.container() == null) detail = simple(s.type());
        else detail = join(simple(s.type()), s.container());
        offer(c, s.name(), label, kind, detail, importName, -1, base + (s.file() != null && s.file().equals(c.file) ? 20 : 0));
    }

    static String kindName(SymbolIndex.Symbol s) {
        return switch (s.kind()) {
            case CLASS -> "class";
            case INTERFACE -> "interface";
            case ENUM -> "enum";
            case METHOD -> "method";
            case FIELD -> "field";
            case CONSTANT -> "constant";
            case PROPERTY -> "property";
            case FUNCTION -> "function";
            case VARIABLE -> "variable";
        };
    }

    /**
     * How well {@code name} matches {@code prefix}: 60 same-case prefix, 40 any-case prefix, 15 camel humps ("gNa"
     * matches getName), -1 no match. An empty prefix matches everything at 0.
     */
    static double matchScore(String prefix, String name) {
        if (prefix.isEmpty()) return 0;
        if (name.length() < prefix.length()) return -1;
        if (name.startsWith(prefix)) return name.length() == prefix.length() ? 55 : 60;
        if (name.regionMatches(true, 0, prefix, 0, prefix.length())) return 40;
        return camelHumps(prefix, name) ? 15 : -1;
    }

    /** Each character of {@code prefix} matches in order, starting the name and jumping only to word starts (capitals, after _). */
    static boolean camelHumps(String prefix, String name) {
        if (Character.toLowerCase(prefix.charAt(0)) != Character.toLowerCase(name.charAt(0))) return false;
        int p = 1, n = 1;
        while (p < prefix.length()) {
            char want = prefix.charAt(p);
            // Continue the current word if it matches, else jump to the next word start that does.
            if (n < name.length() && Character.toLowerCase(name.charAt(n)) == Character.toLowerCase(want) && !Character.isUpperCase(want)) { p++; n++; continue; }
            int next = -1;
            for (int k = n; k < name.length(); k++) {
                char ch = name.charAt(k);
                boolean wordStart = Character.isUpperCase(ch) || (k > 0 && name.charAt(k - 1) == '_');
                if (wordStart && Character.toLowerCase(ch) == Character.toLowerCase(want)) { next = k; break; }
            }
            if (next < 0) return false;
            n = next + 1;
            p++;
        }
        return true;
    }

    // ── Receivers and types ───────────────────────────────────────────────

    /**
     * The receiver before a dot as parts, innermost last: {@code a.b().c} gives [a, b(), c]. Call arguments are dropped;
     * anything else (a cast, an array index, a literal) ends the chain.
     */
    static List<String> chain(String before) {
        LinkedList<String> parts = new LinkedList<>();
        int i = before.length();
        while (i > 0) {
            boolean call = false;
            if (before.charAt(i - 1) == ')') {
                int depth = 0, j = i - 1;
                for (; j >= 0; j--) {
                    char ch = before.charAt(j);
                    if (ch == ')') depth++;
                    else if (ch == '(' && --depth == 0) break;
                }
                if (j < 0) return List.of();
                i = j;
                call = true;
            }
            int end = i;
            while (i > 0 && isIdent(before.charAt(i - 1))) i--;
            if (i == end) return call ? List.of() : List.copyOf(parts);
            String name = before.substring(i, end);
            if (Character.isDigit(name.charAt(0))) return List.of();
            parts.addFirst(call ? name + "()" : name);
            int k = i - 1;
            while (k >= 0 && (before.charAt(k) == ' ' || before.charAt(k) == '\t')) k--;
            if (k >= 0 && before.charAt(k) == '.') {
                // Kotlin's a?.b and a!!.b are plain member access for completion.
                int m = k;
                if (m > 0 && before.charAt(m - 1) == '?') m--;
                while (m >= 2 && before.charAt(m - 1) == '!' && before.charAt(m - 2) == '!') m -= 2;
                i = m;
                continue;
            }
            break;
        }
        return List.copyOf(parts);
    }

    private static TypeRef resolveChain(Ctx c, List<String> chain) {
        TypeRef type = null;
        for (int i = 0; i < chain.size() && i < 6; i++) {
            String part = chain.get(i);
            boolean call = part.endsWith("()");
            String name = call ? part.substring(0, part.length() - 2) : part;
            if (i == 0) {
                type = first(c, name, call);
            } else {
                if (type == null) return null;
                type = memberType(c, type, name, call);
            }
            if (type == null) return null;
        }
        return type;
    }

    /** The first part of a chain: this/super/self, a local, a field of the enclosing type, a class name, or a function. */
    private static TypeRef first(Ctx c, String name, boolean call) {
        String enclosing = enclosingType(c);
        if (!call && (name.equals("this") || name.equals("self"))) return enclosing == null ? null : instance(resolveType(c, enclosing));
        if (!call && name.equals("super") && enclosing != null) {
            TypeRef self = resolveType(c, enclosing);
            if (self != null && self.project() != null && !self.project().supers().isEmpty()) return instance(resolveType(c, self.project().supers().getFirst()));
            if (self != null && self.jdk() != null && self.jdk().getSuperclass() != null) return new TypeRef(self.jdk().getSuperclass().getSimpleName(), null, self.jdk().getSuperclass(), false);
            return null;
        }
        if (!call) {
            SymbolIndex.Local nearest = null;
            for (SymbolIndex.Local l : c.buffer.locals()) if (l.name().equals(name) && l.offset() <= c.cursor && (nearest == null || l.offset() > nearest.offset())) nearest = l;
            if (nearest != null) return nearest.type() == null ? null : instance(resolveType(c, simple(nearest.type())));
        }
        if (enclosing != null) {
            TypeRef self = resolveType(c, enclosing);
            if (self != null) {
                TypeRef viaSelf = memberType(c, instance(self), name, call);
                if (viaSelf != null) return viaSelf;
            }
        }
        if (!call) {
            for (SymbolIndex.Symbol s : c.group.globals()) if (s.name().equals(name) && s.type() != null) return instance(resolveType(c, simple(s.type())));
            if (!name.isEmpty() && (Character.isUpperCase(name.charAt(0)) || c.family == SymbolIndex.Family.PYTHON || c.family == SymbolIndex.Family.JS)) {
                TypeRef t = resolveType(c, name);
                if (t != null) return new TypeRef(t.name(), t.project(), t.jdk(), true);
            }
        } else {
            for (SymbolIndex.Symbol s : c.group.globals()) if (s.name().equals(name) && s.isFunction() && s.type() != null) return instance(resolveType(c, simple(s.type())));
            // Kotlin and Python construct without `new`: Foo() is a Foo.
            if (!name.isEmpty() && Character.isUpperCase(name.charAt(0))) return instance(resolveType(c, name));
        }
        return null;
    }

    private static TypeRef instance(TypeRef t) { return t == null ? null : new TypeRef(t.name(), t.project(), t.jdk(), false); }

    /** The type of {@code name} (a field, property or method's return) on {@code owner}, searching supertypes. */
    private static TypeRef memberType(Ctx c, TypeRef owner, String name, boolean call) {
        return memberType(c, owner, name, call, new HashSet<>(), 0);
    }

    private static TypeRef memberType(Ctx c, TypeRef owner, String name, boolean call, Set<String> seen, int depth) {
        if (owner == null || depth > 6 || !seen.add(owner.name())) return null;
        if (owner.project() != null) {
            for (SymbolIndex.Symbol s : c.group.membersByType().getOrDefault(owner.name(), List.of())) {
                if (!s.name().equals(name) || s.isFunction() != call || s.type() == null) continue;
                TypeRef t = resolveType(c, simple(s.type()));
                if (t != null) return instance(t);
            }
            // An enum constant or a nested type.
            for (SymbolIndex.Symbol s : c.group.membersByType().getOrDefault(owner.name(), List.of()))
                if (!call && s.name().equals(name) && s.kind() == SymbolIndex.Kind.CONSTANT && s.type() != null) return instance(resolveType(c, simple(s.type())));
            for (String sup : owner.project().supers()) {
                TypeRef t = memberType(c, resolveType(c, sup), name, call, seen, depth + 1);
                if (t != null) return t;
            }
        }
        if (owner.jdk() != null) {
            try {
                if (call) {
                    for (Method m : owner.jdk().getMethods()) if (m.getName().equals(name)) return jdkRef(m.getReturnType());
                } else {
                    Field f = owner.jdk().getField(name);
                    return jdkRef(f.getType());
                }
            } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) { }
        }
        return null;
    }

    private static TypeRef jdkRef(Class<?> type) {
        if (type == null || type.isPrimitive() || type.isArray()) return null;
        return new TypeRef(type.getSimpleName(), null, type, false);
    }

    /** A type by simple name: the file's own, the project's (same package or imported first), then the JDK's. */
    private static TypeRef resolveType(Ctx c, String name) {
        if (name == null || name.isEmpty()) return null;
        name = simple(name);
        if (name == null) return null;
        switch (name) {
            // Kotlin's and Groovy's names for JDK types.
            case "Any" -> name = "Object";
            case "Int" -> name = "Integer";
            case "MutableList", "ArrayList" -> name = name.equals("ArrayList") ? "ArrayList" : "List";
            case "MutableMap" -> name = "Map";
            case "MutableSet" -> name = "Set";
            default -> { }
        }
        List<SymbolIndex.Symbol> candidates = c.group.typesByName().getOrDefault(name, List.of());
        if (!candidates.isEmpty()) {
            SymbolIndex.Symbol best = candidates.getFirst();
            for (SymbolIndex.Symbol s : candidates) {
                String fq = s.pkg() == null ? s.name() : s.pkg() + "." + s.name();
                if (Objects.equals(s.pkg(), c.buffer.pkg()) || c.importedFqcn.containsValue(fq) || (s.file() != null && s.file().equals(c.file))) { best = s; break; }
            }
            return new TypeRef(name, best, null, false);
        }
        if (c.family == SymbolIndex.Family.JS || c.family == SymbolIndex.Family.PYTHON) return null;
        Class<?> jdk = jdkClass(c, name);
        return jdk == null ? null : new TypeRef(name, null, jdk, false);
    }

    /** The JDK class a simple name means in this file: explicitly imported, from a wildcard import, java.lang, or a common package. */
    private static Class<?> jdkClass(Ctx c, String name) {
        List<String> tries = new ArrayList<>();
        String explicit = c.importedFqcn.get(name);
        if (explicit != null) tries.add(explicit);
        for (String pkg : c.importedPackages) tries.add(pkg + "." + name);
        tries.add("java.lang." + name);
        tries.add("java.util." + name);
        for (String fq : tries) {
            if (!fq.startsWith("java.") && !fq.startsWith("javax.")) continue;
            try {
                Class<?> k = Class.forName(fq, false, ClassLoader.getPlatformClassLoader());
                if (Modifier.isPublic(k.getModifiers())) return k;
            } catch (ClassNotFoundException | LinkageError ignored) { }
        }
        return null;
    }

    /** Offers the members of {@code type}: statics for a class name, instance members for a value; supertypes after. */
    private static void membersOf(Ctx c, TypeRef type, double base, Set<String> seen, int depth) {
        if (type == null || depth > 6 || !seen.add(type.name() + (type.project() != null ? "#p" : "#j"))) return;
        if (type.project() != null) {
            boolean inside = type.name().equals(enclosingType(c));
            for (SymbolIndex.Symbol s : c.group.membersByType().getOrDefault(type.name(), List.of())) {
                if (s.isPrivate() && !inside) continue;
                boolean java = c.family == SymbolIndex.Family.JAVA || c.family == SymbolIndex.Family.GROOVY;
                if (java && type.statics() && !s.isStatic() && s.kind() != SymbolIndex.Kind.CONSTANT) continue;
                // Statics through an instance compile in Java but aren't what anyone wants first.
                offerSymbol(c, s, java && !type.statics() && s.isStatic() ? base - 300 : base, null);
            }
            if (type.statics()) for (SymbolIndex.Symbol s : c.group.types()) if (type.name().equals(s.container())) offerSymbol(c, s, base - 5, null);
            for (String sup : type.project().supers()) {
                TypeRef t = resolveType(c, sup);
                if (t != null) membersOf(c, new TypeRef(t.name(), t.project(), t.jdk(), type.statics()), base - 10, seen, depth + 1);
            }
            if (type.project().kind() == SymbolIndex.Kind.ENUM && !type.statics()) {
                offer(c, "name", "name()", "method", "String", null, -1, base - 20);
                offer(c, "ordinal", "ordinal()", "method", "int", null, -1, base - 20);
            }
        }
        if (type.jdk() != null) jdkMembers(c, type.jdk(), type.statics(), base - (type.project() != null ? 10 : 0));
    }

    private static void jdkMembers(Ctx c, Class<?> k, boolean statics, double base) {
        Map<String, Integer> overloads = new HashMap<>();
        try {
            for (Method m : k.getMethods()) {
                if (Modifier.isStatic(m.getModifiers()) != statics || m.isSynthetic() || m.isBridge()) continue;
                overloads.merge(m.getName(), 1, Integer::sum);
            }
            Set<String> offered = new HashSet<>();
            for (Method m : k.getMethods()) {
                if (Modifier.isStatic(m.getModifiers()) != statics || m.isSynthetic() || m.isBridge()) continue;
                if (m.getDeclaringClass() == Object.class && !statics) base -= 0; // keep Object's methods but below the class's own
                StringJoiner params = new StringJoiner(", ", "(", ")");
                for (Class<?> p : m.getParameterTypes()) params.add(p.getSimpleName());
                String label = m.getName() + params;
                if (!offered.add(label)) continue;
                double own = m.getDeclaringClass() == Object.class ? -15 : 0;
                offer(c, m.getName(), label, "method", m.getReturnType().getSimpleName(), null, -1, base + own);
            }
            for (Field f : k.getFields()) {
                if (Modifier.isStatic(f.getModifiers()) != statics) continue;
                boolean constant = Modifier.isStatic(f.getModifiers()) && Modifier.isFinal(f.getModifiers());
                offer(c, f.getName(), f.getName(), constant ? "constant" : "field", f.getType().getSimpleName(), null, -1, base);
            }
        } catch (LinkageError | SecurityException ignored) { }
    }

    /**
     * Members used elsewhere in the text on the same receiver ({@code mc.player}, {@code mc.getWindow()}): for types the
     * index can't see, the file itself is the best guide. Calls come back as methods, the rest as fields.
     */
    private static void usedMembers(Ctx c, String receiver, int dot) {
        String name = receiver.endsWith("()") ? receiver.substring(0, receiver.length() - 2) : receiver;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![\\w$.])" + java.util.regex.Pattern.quote(name)
                + (receiver.endsWith("()") ? "\\s*\\([^()]*\\)" : "") + "\\s*\\??\\.\\s*([A-Za-z_$][\\w$]*)(\\s*\\()?").matcher(c.text);
        Map<String, Integer> counts = new HashMap<>();
        Map<String, Boolean> calls = new HashMap<>();
        while (m.find()) {
            if (m.start(1) <= c.cursor && m.end(1) >= dot && m.start(1) >= dot) continue; // the one being typed
            counts.merge(m.group(1), 1, Integer::sum);
            if (m.group(2) != null) calls.put(m.group(1), true);
        }
        for (var e : counts.entrySet()) {
            boolean call = calls.getOrDefault(e.getKey(), false);
            offer(c, e.getKey(), call ? e.getKey() + "()" : e.getKey(), call ? "method" : "field", null, null, -1, 700 + Math.min(e.getValue(), 20));
        }
    }

    // ── File context ──────────────────────────────────────────────────────

    private static void readImports(Ctx c) {
        for (String imp : c.buffer.imports()) {
            String clean = imp.replace(" ", "");
            if (clean.endsWith(".*")) c.importedPackages.add(clean.substring(0, clean.length() - 2));
            else {
                int dot = clean.lastIndexOf('.');
                String simple = dot < 0 ? clean : clean.substring(dot + 1);
                c.importedTypes.add(simple);
                c.importedFqcn.put(simple, clean);
            }
        }
    }

    /** The innermost type whose body holds the cursor. */
    private static String enclosingType(Ctx c) {
        SymbolIndex.Range best = null;
        for (SymbolIndex.Range r : c.buffer.types())
            if (r.start() < c.cursor && c.cursor <= r.end() && (best == null || r.start() >= best.start())) best = r;
        return best == null ? null : best.name();
    }

    /** The project index view with this file's saved declarations replaced by the ones in the unsaved text. */
    private static SymbolIndex.GroupView withBuffer(SymbolIndex.GroupView indexed, Ctx c) {
        if (c.file == null) return mergeOnly(indexed, c.buffer.symbols());
        boolean fromFile = false;
        for (SymbolIndex.Symbol s : indexed.types()) if (c.file.equals(s.file())) { fromFile = true; break; }
        if (!fromFile) for (SymbolIndex.Symbol s : indexed.members()) if (c.file.equals(s.file())) { fromFile = true; break; }
        if (!fromFile) for (SymbolIndex.Symbol s : indexed.globals()) if (c.file.equals(s.file())) { fromFile = true; break; }
        if (!fromFile) return mergeOnly(indexed, c.buffer.symbols());
        List<SymbolIndex.Symbol> all = new ArrayList<>(indexed.types().size() + indexed.members().size() + indexed.globals().size() + c.buffer.symbols().size());
        for (List<SymbolIndex.Symbol> list : List.of(indexed.types(), indexed.members(), indexed.globals()))
            for (SymbolIndex.Symbol s : list) if (!c.file.equals(s.file())) all.add(s);
        all.addAll(c.buffer.symbols());
        return SymbolIndex.groupView(all);
    }

    private static SymbolIndex.GroupView mergeOnly(SymbolIndex.GroupView indexed, List<SymbolIndex.Symbol> extra) {
        if (extra.isEmpty()) return indexed;
        List<SymbolIndex.Symbol> all = new ArrayList<>(indexed.types());
        all.addAll(indexed.members());
        all.addAll(indexed.globals());
        all.addAll(extra);
        return SymbolIndex.groupView(all);
    }

    /** The import to add for a project type used from this file, or null (same package, already imported, not Java/Kotlin). */
    private static String importFor(Ctx c, SymbolIndex.Symbol type) {
        if (c.family != SymbolIndex.Family.JAVA && c.family != SymbolIndex.Family.KOTLIN) return null;
        if (type.pkg() == null || type.pkg().isEmpty() || type.container() != null) return null;
        if (type.pkg().equals(c.buffer.pkg()) || c.importedPackages.contains(type.pkg())) return null;
        String fq = type.pkg() + "." + type.name();
        if (fq.equals(c.importedFqcn.get(type.name()))) return null;
        if (c.importedTypes.contains(type.name())) return null; // another type with that name is imported
        return fq;
    }

    /** JDK classes by simple name, from the java.base module, for Java, Kotlin and Groovy files. */
    private static void jdkTypes(Ctx c) {
        if (c.prefix.length() < 2 || !Character.isUpperCase(c.prefix.charAt(0))) return;
        for (var e : JdkIndex.byName().entrySet()) {
            if (matchScore(c.prefix, e.getKey()) < 0) continue;
            for (String fq : e.getValue()) {
                String pkg = fq.substring(0, fq.lastIndexOf('.'));
                boolean visible = pkg.equals("java.lang") || c.importedPackages.contains(pkg) || fq.equals(c.importedFqcn.get(e.getKey()))
                        || (c.family == SymbolIndex.Family.GROOVY && (pkg.equals("java.util") || pkg.equals("java.io")));
                boolean imports = c.family == SymbolIndex.Family.JAVA || c.family == SymbolIndex.Family.KOTLIN;
                String importName = visible || !imports || c.importedTypes.contains(e.getKey()) ? null : fq;
                offer(c, e.getKey(), e.getKey(), "class", pkg, importName, -1, pkg.equals("java.lang") ? 610 : visible ? 600 : 400);
            }
        }
    }

    /** Public top-level classes of java.base, java.net.http, java.sql and java.desktop's java.awt.geom, built once in the background. */
    static final class JdkIndex {
        private static volatile Map<String, List<String>> names;
        private static final AtomicBoolean started = new AtomicBoolean();

        static Map<String, List<String>> byName() {
            Map<String, List<String>> n = names;
            if (n != null) return n;
            if (started.compareAndSet(false, true)) Thread.ofVirtual().name("pointbridge-jdk-index").start(JdkIndex::build);
            return Map.of();
        }

        /** Builds on the calling thread (tests and the first request of a benchmark). */
        static Map<String, List<String>> buildNow() {
            if (names == null) build();
            return names;
        }

        private static synchronized void build() {
            if (names != null) return;
            TreeMap<String, List<String>> out = new TreeMap<>();
            try {
                FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
                for (String module : List.of("java.base", "java.net.http", "java.sql", "java.logging")) {
                    Path root = jrt.getPath("/modules", module);
                    if (!Files.isDirectory(root)) continue;
                    try (var walk = Files.walk(root)) {
                        walk.forEach(p -> {
                            String rel = root.relativize(p).toString();
                            if (!rel.endsWith(".class") || rel.contains("$") || rel.endsWith("module-info.class") || rel.endsWith("package-info.class")) return;
                            if (!(rel.startsWith("java/") || rel.startsWith("javax/"))) return;
                            String fq = rel.substring(0, rel.length() - 6).replace('/', '.');
                            String pkg = fq.substring(0, fq.lastIndexOf('.'));
                            if (pkg.contains(".internal") || pkg.startsWith("java.lang.invoke") || pkg.startsWith("java.lang.constant")) return;
                            try {
                                if (!publicClass(Files.readAllBytes(p))) return;
                            } catch (java.io.IOException e) {
                                return;
                            }
                            out.computeIfAbsent(fq.substring(fq.lastIndexOf('.') + 1), k -> new ArrayList<>()).add(fq);
                        });
                    }
                }
            } catch (Exception | LinkageError ignored) {
                // No jrt file system (an unusual runtime): no JDK class names.
            }
            TreeMap<String, List<String>> visible = new TreeMap<>();
            for (var e : out.entrySet()) visible.put(e.getKey(), List.copyOf(e.getValue()));
            names = Collections.unmodifiableMap(visible);
        }

        /**
         * Whether class file bytes declare a public class: the access flags follow the constant pool, which is skipped
         * entry by entry. Reading the flags this way avoids loading thousands of classes into the JVM.
         */
        static boolean publicClass(byte[] b) {
            try {
                if (b.length < 10 || (b[0] & 255) != 0xca || (b[1] & 255) != 0xfe) return false;
                int count = u2(b, 8), i = 10;
                for (int k = 1; k < count; k++) {
                    int tag = b[i] & 255;
                    switch (tag) {
                        case 1 -> i += 3 + u2(b, i + 1);
                        case 3, 4, 9, 10, 11, 12, 17, 18 -> i += 5;
                        case 5, 6 -> { i += 9; k++; }
                        case 7, 8, 16, 19, 20 -> i += 3;
                        case 15 -> i += 4;
                        default -> { return false; }
                    }
                }
                return (u2(b, i) & 0x0001) != 0;
            } catch (ArrayIndexOutOfBoundsException e) {
                return false;
            }
        }

        private static int u2(byte[] b, int i) { return ((b[i] & 255) << 8) | (b[i + 1] & 255); }
    }

    /** An import to add: {@code text} goes in as its own line(s) at the start of line {@code line}. */
    record ImportEdit(int line, String text) {}

    /**
     * Where the import of {@code fqcn} goes in a Java or Kotlin file: after the last import, else after the package line
     * (with a blank line between), else at the top. Null when the file already imports it.
     */
    static ImportEdit importEdit(Syntax.Lang lang, List<String> lines, String fqcn) {
        boolean kotlin = lang == Syntax.Lang.KOTLIN;
        String statement = "import " + fqcn + (kotlin ? "" : ";");
        int lastImport = -1, pkg = -1;
        for (int i = 0; i < lines.size() && i < 3000; i++) {
            String t = lines.get(i).strip();
            if (t.equals("import " + fqcn) || t.equals("import " + fqcn + ";")) return null;
            if (t.startsWith("import ")) lastImport = i;
            else if (t.startsWith("package ") && pkg < 0) pkg = i;
            else if (!t.isEmpty() && !t.startsWith("//") && !t.startsWith("/*") && !t.startsWith("*") && !t.startsWith("@file:") && lastImport >= 0) break;
        }
        if (lastImport >= 0) return new ImportEdit(lastImport + 1, statement);
        if (pkg >= 0) return new ImportEdit(pkg + 1, "\n" + statement);
        return new ImportEdit(0, statement);
    }

    // ── Words and keywords ────────────────────────────────────────────────

    /** Identifiers used in the text that nothing else suggested, as plain words (the one being typed doesn't count). */
    private static void words(Ctx c, int prefixStart) {
        if (c.prefix.isEmpty()) return;
        String s = c.text;
        Map<String, Integer> counts = new HashMap<>();
        int n = s.length();
        for (int i = 0; i < n; ) {
            char ch = s.charAt(i);
            if (Character.isJavaIdentifierStart(ch) && ch != '$') {
                int j = i + 1;
                while (j < n && isIdent(s.charAt(j))) j++;
                if (j - i >= 3 && !(i == prefixStart && j == c.cursor)) counts.merge(s.substring(i, j), 1, Integer::sum);
                i = j;
            } else i++;
        }
        Set<String> known = new HashSet<>();
        for (Item it : c.items.values()) known.add(it.insert().endsWith("()") ? it.insert().substring(0, it.insert().length() - 2) : it.insert());
        for (var e : counts.entrySet()) {
            String w = e.getKey();
            if (known.contains(w) || w.equals(c.prefix)) continue;
            offer(c, w, w, "word", null, null, -1, 100 + Math.min(e.getValue(), 10));
        }
    }

    static List<String> keywords(Syntax.Lang lang) {
        return new ArrayList<>(Syntax.keywords(lang));
    }

    // ── Small helpers ─────────────────────────────────────────────────────

    static boolean isIdent(char c) { return Character.isJavaIdentifierPart(c) && c != 0; }

    /** A 0-based line and column to an offset, clamped to the text. */
    static int offsetOf(String text, int line, int col) {
        int offset = 0;
        for (int l = 0; l < line; l++) {
            int nl = text.indexOf('\n', offset);
            if (nl < 0) return text.length();
            offset = nl + 1;
        }
        int lineEnd = text.indexOf('\n', offset);
        if (lineEnd < 0) lineEnd = text.length();
        return Math.min(offset + Math.max(0, col), lineEnd);
    }

    /** Whether a declaration at {@code offset} is the very word under the cursor (being typed), not a real one. */
    private static boolean atCursor(Ctx c, int offset, String name) {
        return offset <= c.cursor && offset + name.length() >= c.cursor;
    }

    /** "java.util.List<String>[]?" to "List". */
    static String simple(String type) {
        if (type == null) return null;
        String t = type.strip();
        int angle = t.indexOf('<');
        if (angle >= 0) t = t.substring(0, angle);
        t = t.replace("[]", "").replace("?", "").replace("...", "").strip();
        int dot = t.lastIndexOf('.');
        if (dot >= 0) t = t.substring(dot + 1);
        if (t.isEmpty() || !Character.isJavaIdentifierStart(t.charAt(0))) return null;
        return t;
    }

    private static String shortParams(String params) {
        return params.length() > 60 ? params.substring(0, 57) + "…)" : params;
    }

    private static String join(String a, String b) {
        if (a == null || a.isEmpty()) return b;
        if (b == null || b.isEmpty()) return a;
        return a + "  " + b;
    }
}
