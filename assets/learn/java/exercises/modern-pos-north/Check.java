public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("one block north", () -> {
            Harness.expect("new Pos(3, 5).north()", new Pos(3, 4), new Pos(3, 5).north());
            Harness.expect("new Pos(0, 0).north()", new Pos(0, -1), new Pos(0, 0).north());
        });
        Harness.check("the original doesn't change", () -> {
            Pos start = new Pos(1, 1);
            start.north();
            Harness.expect("start after start.north()", new Pos(1, 1), start);
        });
        Harness.finish();
    }
}
