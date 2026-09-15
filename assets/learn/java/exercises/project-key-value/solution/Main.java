public class Main {
    static String[] keyValue(String line) {
        int eq = line.indexOf('=');
        if (eq < 0) return null;
        String key = line.substring(0, eq).strip();
        if (key.isEmpty()) return null;
        return new String[]{key, line.substring(eq + 1).strip()};
    }
}
