public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("keeps the last three", () -> {
            Harness.expect("lastThree([a, b, c, d, e])", java.util.List.of("c", "d", "e"), Main.lastThree(java.util.List.of("a", "b", "c", "d", "e")));
        });
        Harness.check("fewer than three", () -> {
            Harness.expect("lastThree([hi, gg])", java.util.List.of("hi", "gg"), Main.lastThree(java.util.List.of("hi", "gg")));
        });
        Harness.finish();
    }
}
