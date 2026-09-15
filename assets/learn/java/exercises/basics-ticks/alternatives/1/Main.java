public class Main {
    static final int TICKS_PER_SECOND = 20;

    static double ticksToSeconds(int ticks) {
        return (double) ticks / TICKS_PER_SECOND;
    }

    static int secondsToTicks(double seconds) {
        double exact = seconds * TICKS_PER_SECOND;
        return (int) Math.floor(exact + 0.5);
    }

    public static void main(String[] args) {
    }
}
