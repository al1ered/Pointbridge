public class Main {
    static boolean parseBool(String text) {
        String t = text.strip();
        if (t.equalsIgnoreCase("true") || t.equalsIgnoreCase("on")) return true;
        if (t.equalsIgnoreCase("false") || t.equalsIgnoreCase("off")) return false;
        throw new IllegalArgumentException("not a boolean: " + text);
    }
}
