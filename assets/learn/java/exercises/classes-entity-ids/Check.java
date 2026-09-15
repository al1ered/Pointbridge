public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("ids count up", () -> {
            Entity a = new Entity(), b = new Entity(), c = new Entity();
            Harness.expect("the first entity's id", 1, a.id);
            Harness.expect("the second entity's id", 2, b.id);
            Harness.expect("the third entity's id", 3, c.id);
        });
        Harness.finish();
    }
}
