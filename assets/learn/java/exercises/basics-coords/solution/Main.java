public class Main {
    static String formatCoords(double x, double y, double z) {
        return "X: %.1f Y: %.1f Z: %.1f".formatted(x, y, z);
    }

    public static void main(String[] args) {
        System.out.println(formatCoords(12.5, 64, -3.2));
    }
}
