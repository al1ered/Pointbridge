public class Check {
    public static void main(String[] args) {
        Harness.check("starts full", () -> {
            Health h = new Health(20);
            Harness.expect("new Health(20).current()", 20, h.current());
            Harness.expect("new Health(20).max()", 20, h.max());
        });
        Harness.check("damage and heal", () -> {
            Health h = new Health(20);
            h.damage(7);
            Harness.expect("current() after damage(7)", 13, h.current());
            h.heal(3);
            Harness.expect("current() after heal(3)", 16, h.current());
        });
        Harness.check("bounds", () -> {
            Health h = new Health(10);
            h.damage(50);
            Harness.expect("current() after damage(50) on 10", 0, h.current());
            h.heal(99);
            Harness.expect("current() after heal(99)", 10, h.current());
        });
        Harness.check("dead at zero", () -> {
            Health h = new Health(5);
            Harness.expect("isDead() at full health", false, h.isDead());
            h.damage(4);
            Harness.expect("isDead() at 1", false, h.isDead());
            h.damage(1);
            Harness.expect("isDead() at 0", true, h.isDead());
        });
        Harness.check("bad input", () -> {
            Harness.expectThrows("new Health(0)", IllegalArgumentException.class, () -> new Health(0));
            Health h = new Health(5);
            Harness.expectThrows("damage(-1)", IllegalArgumentException.class, () -> h.damage(-1));
            Harness.expectThrows("heal(-1)", IllegalArgumentException.class, () -> h.heal(-1));
            Harness.expect("current() after rejected calls", 5, h.current());
        });
        Harness.finish();
    }
}
