public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("melee damage", () -> {
            Harness.expect("damage(new Melee(7))", 7, Main.damage(new Melee(7)));
        });
        Harness.check("arrow damage", () -> {
            Harness.expect("damage(new Arrow(3.0))", 6, Main.damage(new Arrow(3.0)));
            Harness.expect("damage(new Arrow(1.3))", 3, Main.damage(new Arrow(1.3)));
        });
        Harness.finish();
    }
}
