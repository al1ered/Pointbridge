public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("constructor stores the values", () -> {
            Point p = new Point(3, -4);
            if (p.x == 0 && p.z == 0) Harness.fail("new Point(3, -4) still has x 0 and z 0: the constructor has to copy its parameters into the fields with this.x = x.");
            Harness.expect("new Point(3, -4).x", 3, p.x);
            Harness.expect("new Point(3, -4).z", -4, p.z);
        });
        Harness.check("manhattan distance", () -> {
            Harness.expect("new Point(3, -4).manhattan()", 7, new Point(3, -4).manhattan());
            Harness.expect("new Point(0, 0).manhattan()", 0, new Point(0, 0).manhattan());
            Harness.expect("new Point(-2, -5).manhattan()", 7, new Point(-2, -5).manhattan());
        });
        Harness.finish();
    }
}
