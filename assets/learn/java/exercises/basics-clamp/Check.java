public class Check {
    public static void main(String[] args) {
        Harness.check("inside the range", () -> {
            Harness.expect("clamp(5, 0, 10)", 5, Main.clamp(5, 0, 10));
            Harness.expect("clamp(0, 0, 10)", 0, Main.clamp(0, 0, 10));
            Harness.expect("clamp(10, 0, 10)", 10, Main.clamp(10, 0, 10));
        });
        Harness.check("below the range", () -> {
            Harness.expect("clamp(-3, 0, 10)", 0, Main.clamp(-3, 0, 10));
            Harness.expect("clamp(1, 5, 7)", 5, Main.clamp(1, 5, 7));
        });
        Harness.check("above the range", () -> {
            Harness.expect("clamp(15, 0, 10)", 10, Main.clamp(15, 0, 10));
            Harness.expect("clamp(Integer.MAX_VALUE, -1, 1)", 1, Main.clamp(Integer.MAX_VALUE, -1, 1));
        });
        Harness.finish();
    }
}
