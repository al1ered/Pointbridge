public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("adding and counting", () -> {
            Backpack b = new Backpack();
            Harness.expect("size() of a new backpack", 0, b.size());
            b.add("torch");
            b.add("bread");
            Harness.expect("size() after adding torch and bread", 2, b.size());
        });
        Harness.check("finding items", () -> {
            Backpack b = new Backpack();
            b.add("torch");
            Harness.expect("has(\"torch\")", true, b.has("torch"));
            Harness.expect("has(\"sword\")", false, b.has("sword"));
        });
        Harness.finish();
    }
}
