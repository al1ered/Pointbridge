import java.util.*;

/**
 * Minimal JSON reader for CLI event streams: objects become {@link LinkedHashMap}, arrays
 * {@link List}, integers {@link Long}, other numbers {@link Double}. Malformed input throws
 * {@link IllegalArgumentException}; callers reading line-oriented streams skip such lines.
 */
final class Json {
    private final String s;
    private int i;

    private Json(String s) { this.s = s; }

    static Object parse(String text) {
        if (text == null) throw new IllegalArgumentException("null JSON");
        Json p = new Json(text);
        p.space();
        Object value = p.value(0);
        p.space();
        if (p.i != p.s.length()) throw p.error("trailing characters");
        return value;
    }

    /** Parses a JSON object, or returns null when the text is not one (e.g. a plain log line). */
    static Map<String, Object> object(String text) {
        if (text == null) return null;
        String t = text.strip();
        if (!t.startsWith("{")) return null;
        try {
            return parse(t) instanceof Map<?, ?> m ? cast(m) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ── Path helpers: keys for objects, integer indices for arrays ────────

    static Object at(Object root, Object... path) {
        Object cur = root;
        for (Object key : path) {
            if (cur instanceof Map<?, ?> m && key instanceof String k) cur = m.get(k);
            else if (cur instanceof List<?> l && key instanceof Integer n) cur = n >= 0 && n < l.size() ? l.get(n) : null;
            else return null;
            if (cur == null) return null;
        }
        return cur;
    }

    static String str(Object root, Object... path) {
        Object v = at(root, path);
        return v instanceof String t ? t : v instanceof Number || v instanceof Boolean ? String.valueOf(v) : null;
    }

    static String strOr(Object root, String fallback, Object... path) {
        String v = str(root, path);
        return v == null ? fallback : v;
    }

    static boolean bool(Object root, Object... path) { return at(root, path) instanceof Boolean b && b; }

    static Double num(Object root, Object... path) { return at(root, path) instanceof Number n ? n.doubleValue() : null; }

    static List<Object> list(Object root, Object... path) {
        return at(root, path) instanceof List<?> l ? cast(l) : List.of();
    }

    static Map<String, Object> map(Object root, Object... path) {
        return at(root, path) instanceof Map<?, ?> m ? cast(m) : null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object o) { return (T) o; }

    // ── Writer ────────────────────────────────────────────────────────────

    /** Serializes what {@link #parse} produces (maps, lists, strings, numbers, booleans, null) back to compact JSON. */
    static String write(Object value) {
        StringBuilder b = new StringBuilder();
        write(b, value);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v) {
        if (v == null) b.append("null");
        else if (v instanceof String t) b.append(Conversations.quote(t));
        else if (v instanceof Boolean || v instanceof Long || v instanceof Integer) b.append(v);
        else if (v instanceof Number n) b.append(Double.isFinite(n.doubleValue()) ? String.valueOf(n) : "null");
        else if (v instanceof Map<?, ?> m) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) b.append(',');
                first = false;
                b.append(Conversations.quote(String.valueOf(e.getKey()))).append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof Collection<?> c) {
            b.append('[');
            boolean first = true;
            for (Object o : c) {
                if (!first) b.append(',');
                first = false;
                write(b, o);
            }
            b.append(']');
        } else b.append(Conversations.quote(String.valueOf(v)));
    }

    // ── Parser ────────────────────────────────────────────────────────────

    private IllegalArgumentException error(String what) {
        return new IllegalArgumentException("JSON " + what + " at " + i);
    }

    private void space() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++; else break;
        }
    }

    private Object value(int depth) {
        if (depth > 512) throw error("nesting too deep");
        if (i >= s.length()) throw error("unexpected end");
        char c = s.charAt(i);
        return switch (c) {
            case '{' -> object(depth);
            case '[' -> array(depth);
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) yield number();
                throw error("unexpected '" + c + "'");
            }
        };
    }

    private Object literal(String word, Object v) {
        if (!s.startsWith(word, i)) throw error("bad literal");
        i += word.length();
        return v;
    }

    private Map<String, Object> object(int depth) {
        Map<String, Object> out = new LinkedHashMap<>();
        i++;
        space();
        if (peek('}')) { i++; return out; }
        while (true) {
            space();
            if (!peek('"')) throw error("expected key");
            String key = string();
            space();
            if (!peek(':')) throw error("expected ':'");
            i++;
            space();
            out.put(key, value(depth + 1));
            space();
            if (peek(',')) { i++; continue; }
            if (peek('}')) { i++; return out; }
            throw error("expected ',' or '}'");
        }
    }

    private List<Object> array(int depth) {
        List<Object> out = new ArrayList<>();
        i++;
        space();
        if (peek(']')) { i++; return out; }
        while (true) {
            space();
            out.add(value(depth + 1));
            space();
            if (peek(',')) { i++; continue; }
            if (peek(']')) { i++; return out; }
            throw error("expected ',' or ']'");
        }
    }

    private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }

    private String string() {
        i++;
        StringBuilder b = null;
        int start = i;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '"') {
                String out = b == null ? s.substring(start, i) : b.append(s, start, i).toString();
                i++;
                return out;
            }
            if (c == '\\') {
                if (b == null) b = new StringBuilder();
                b.append(s, start, i);
                if (++i >= s.length()) break;
                char e = s.charAt(i++);
                switch (e) {
                    case '"' -> b.append('"');
                    case '\\' -> b.append('\\');
                    case '/' -> b.append('/');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'n' -> b.append('\n');
                    case 'r' -> b.append('\r');
                    case 't' -> b.append('\t');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw error("bad unicode escape");
                        try {
                            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw error("bad unicode escape");
                        }
                        i += 4; // Surrogate pairs arrive as two escapes and combine naturally in UTF-16.
                    }
                    default -> throw error("bad escape");
                }
                start = i;
                continue;
            }
            if (c < 0x20) throw error("control character in string");
            i++;
        }
        throw error("unterminated string");
    }

    private Object number() {
        int start = i;
        if (peek('-')) i++;
        if (peek('0')) i++;
        else if (i < s.length() && Character.isDigit(s.charAt(i))) while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        else throw error("bad number");
        boolean fraction = false;
        if (peek('.')) {
            fraction = true;
            i++;
            if (!(i < s.length() && Character.isDigit(s.charAt(i)))) throw error("bad fraction");
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        }
        if (peek('e') || peek('E')) {
            fraction = true;
            i++;
            if (peek('+') || peek('-')) i++;
            if (!(i < s.length() && Character.isDigit(s.charAt(i)))) throw error("bad exponent");
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        }
        String text = s.substring(start, i);
        if (!fraction) {
            try { return Long.parseLong(text); } catch (NumberFormatException ignored) { /* too large: fall through */ }
        }
        return Double.parseDouble(text);
    }
}
