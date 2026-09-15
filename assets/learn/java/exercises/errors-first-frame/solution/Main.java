public class Main {
    static String firstFrame(String trace) {
        for (String line : trace.split("\n")) {
            String t = line.strip();
            if (t.startsWith("at ")) return t;
        }
        return null;
    }
}
