public class Main {
    static String bar(int filled, int total) {
        int n = Math.max(0, Math.min(total, filled));
        return "[" + "#".repeat(n) + "-".repeat(total - n) + "]";
    }

    public static void main(String[] args) {
    }
}
