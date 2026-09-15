public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("tests against the minimum", () -> {
            Harness.expect("atLeast(10).test(12)", true, Main.atLeast(10).test(12));
            Harness.expect("atLeast(10).test(10)", true, Main.atLeast(10).test(10));
            Harness.expect("atLeast(10).test(9)", false, Main.atLeast(10).test(9));
        });
        Harness.finish();
    }
}
