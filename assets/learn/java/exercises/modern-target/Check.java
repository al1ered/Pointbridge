public class Check {
    public static void main(String[] args) {
        Harness.check("components", () -> {
            Target t = new Target("Steve", 20, 3.5);
            Harness.expect("name()", "Steve", t.name());
            Harness.expectNear("health()", 20, t.health(), 1e-9);
            Harness.expectNear("distance()", 3.5, t.distance(), 1e-9);
        });
        Harness.check("validation", () -> {
            Harness.expectThrows("new Target(\" \", 1, 1)", IllegalArgumentException.class, () -> new Target(" ", 1, 1));
            Harness.expectThrows("new Target(null, 1, 1)", IllegalArgumentException.class, () -> new Target(null, 1, 1));
            Harness.expectThrows("new Target(\"A\", -1, 1)", IllegalArgumentException.class, () -> new Target("A", -1, 1));
            Harness.expectThrows("new Target(\"A\", 1, -0.5)", IllegalArgumentException.class, () -> new Target("A", 1, -0.5));
        });
        Harness.check("in range", () -> {
            Target t = new Target("A", 1, 4);
            Harness.expect("inRange(4) at distance 4", true, t.inRange(4));
            Harness.expect("inRange(3.9) at distance 4", false, t.inRange(3.9));
        });
        Harness.check("withHealth", () -> {
            Target t = new Target("A", 20, 2);
            Target hurt = t.withHealth(5);
            Harness.expectNear("withHealth(5).health()", 5, hurt.health(), 1e-9);
            Harness.expectNear("original health() after withHealth", 20, t.health(), 1e-9);
            Harness.expectThrows("withHealth(-1)", IllegalArgumentException.class, () -> t.withHealth(-1));
        });
        Harness.check("records compare by value", () -> Harness.expect("new Target(\"A\", 5, 1).equals(new Target(\"A\", 5, 1))", true, new Target("A", 5, 1).equals(new Target("A", 5, 1))));
        Harness.finish();
    }
}
