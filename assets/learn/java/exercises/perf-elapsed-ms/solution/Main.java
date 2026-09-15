public class Main {
    static double elapsedMs(long startNs, long endNs) {
        return (endNs - startNs) / 1_000_000.0;
    }
}
