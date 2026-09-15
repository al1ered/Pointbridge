public class Main {
    static String saveLine(String name, boolean enabled, int key) {
        return name + "|" + enabled + "|" + key;
    }

    static boolean enabledFrom(String line) {
        String[] parts = line.split("\\|", -1);
        return parts.length == 3 && Boolean.parseBoolean(parts[1]);
    }
}
