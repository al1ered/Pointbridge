public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("bow damage", () -> {
            Harness.expect("new Bow(3).damage()", 6, new Bow(3).damage());
            Harness.expect("new Bow(0).damage()", 0, new Bow(0).damage());
        });
        Harness.check("used through the interface", () -> {
            Weapon w = new Bow(5);
            Harness.expect("Weapon w = new Bow(5); w.damage()", 10, w.damage());
        });
        Harness.finish();
    }
}
