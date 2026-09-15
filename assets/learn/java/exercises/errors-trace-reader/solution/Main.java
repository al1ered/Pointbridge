public class Main {
    static String rootCause(String trace) {
        String[] lines = trace.strip().split("\n");
        String root = lines.length == 0 ? "" : lines[0].strip();
        for (String line : lines) {
            String t = line.strip();
            if (t.startsWith("Caused by: ")) root = t.substring("Caused by: ".length()).strip();
        }
        return root;
    }

    static String firstFrame(String trace, String packagePrefix) {
        for (String line : trace.split("\n")) {
            String t = line.strip();
            if (!t.startsWith("at ")) continue;
            String frame = t.substring(3).strip();
            int slash = frame.indexOf('/');
            int paren = frame.indexOf('(');
            String className = slash >= 0 && (paren < 0 || slash < paren) ? frame.substring(slash + 1) : frame;
            if (className.startsWith(packagePrefix)) return frame;
        }
        return null;
    }
}
