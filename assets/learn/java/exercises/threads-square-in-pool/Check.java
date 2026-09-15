public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("computes the square", () -> {
            Harness.expect("squareInPool(7)", 49, Main.squareInPool(7));
            Harness.expect("squareInPool(-3)", 9, Main.squareInPool(-3));
        });
        Harness.finish();
    }
}
