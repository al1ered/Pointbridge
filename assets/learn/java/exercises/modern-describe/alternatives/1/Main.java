import java.util.List;

public class Main {
    static String describe(Object value) {
        if (value == null) return "nothing";
        if (value instanceof Integer n) return n < 0 ? "negative number" : "number " + n;
        if (value instanceof String s) return s.isBlank() ? "blank text" : "text of " + s.length() + " characters";
        if (value instanceof List<?> list) return "list of " + list.size();
        return "something else";
    }
}
