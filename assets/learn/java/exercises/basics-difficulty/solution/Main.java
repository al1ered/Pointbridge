public class Main {
    static double damageMultiplier(String difficulty) {
        return switch (difficulty.toLowerCase()) {
            case "peaceful" -> 0.0;
            case "easy" -> 0.5;
            case "hard" -> 1.5;
            default -> 1.0;
        };
    }

    public static void main(String[] args) {
        System.out.println(damageMultiplier("hard"));
    }
}
