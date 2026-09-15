public class Main {
    static double ticksToSeconds(int ticks) {
        return ticks / 20.0;
    }

    static int secondsToTicks(double seconds) {
        return (int) Math.round(seconds * 20);
    }

    public static void main(String[] args) {
        System.out.println(ticksToSeconds(30));
        System.out.println(secondsToTicks(1.5));
    }
}
