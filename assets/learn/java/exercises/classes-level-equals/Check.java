public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("equal values are equal", () -> {
            Harness.expect("new Level(3).equals(new Level(3))", true, new Level(3).equals(new Level(3)));
        });
        Harness.check("works in a HashSet", () -> {
            java.util.Set<Level> set = new java.util.HashSet<>();
            set.add(new Level(5));
            Harness.expect("a set holding Level 5 contains new Level(5)", true, set.contains(new Level(5)));
        });
        Harness.check("different values differ", () -> {
            Harness.expect("new Level(3).equals(new Level(4))", false, new Level(3).equals(new Level(4)));
            Harness.expect("new Level(3).equals(null)", false, new Level(3).equals(null));
        });
        Harness.finish();
    }
}
