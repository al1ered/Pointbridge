public class Main {
    static int textLength(Object value) {
        if (value instanceof String s) return s.length();
        return -1;
    }
}
