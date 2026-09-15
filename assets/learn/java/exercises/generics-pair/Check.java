public class Check {
    public static void main(String[] args) {
        Harness.check("holds two values", () -> {
            Pair<String, Integer> p = new Pair<>("kills", 12);
            String name = p.first();
            int count = p.second();
            Harness.expect("first()", "kills", name);
            Harness.expect("second()", 12, count);
        });
        Harness.check("swap", () -> {
            Pair<String, Integer> p = new Pair<>("kills", 12);
            Pair<Integer, String> s = p.swap();
            Harness.expectTrue("swap() should return a pair", s != null);
            Harness.expect("swap().first()", 12, s.first());
            Harness.expect("swap().second()", "kills", s.second());
            Harness.expect("original first() after swap", "kills", p.first());
        });
        Harness.check("factory", () -> {
            Pair<Double, Boolean> p = Pair.of(2.5, true);
            Harness.expectTrue("Pair.of should return a pair", p != null);
            Harness.expect("Pair.of(2.5, true).second()", true, p.second());
        });
        Harness.check("compares by value", () -> {
            Pair<String, Integer> a = Pair.of("x", 1), b = new Pair<>("x", 1);
            Harness.expect("equal pairs", true, a.equals(b));
            Harness.expect("equal hash codes", true, a.hashCode() == b.hashCode());
            Harness.expect("different pairs", false, a.equals(Pair.of("x", 2)));
        });
        Harness.finish();
    }
}
