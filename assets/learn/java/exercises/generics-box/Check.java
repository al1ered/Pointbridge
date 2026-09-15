public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("stores and returns a value", () -> {
            Box<String> name = new Box<>();
            Harness.expect("a new Box's get()", null, name.get());
            name.set("Steve");
            Harness.expect("get() after set(\"Steve\")", "Steve", name.get());
            Box<Integer> count = new Box<>();
            count.set(64);
            Harness.expect("an Integer box's get() after set(64)", 64, count.get());
        });
        Harness.finish();
    }
}
