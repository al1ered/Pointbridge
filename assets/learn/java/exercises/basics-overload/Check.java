public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("one argument", () -> {
            Harness.expect("damage(5)", 5, Main.damage(5));
            Harness.expect("damage(0)", 0, Main.damage(0));
        });
        Harness.check("two arguments", () -> {
            Harness.expect("damage(5, 2)", 7, Main.damage(5, 2));
            Harness.expect("damage(3, -1)", 2, Main.damage(3, -1));
        });
        Harness.finish();
    }
}
