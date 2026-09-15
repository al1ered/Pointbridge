public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("finds the first match", () -> {
            java.util.List<Object> items = java.util.List.of(1, "torch", 2.5, "bread");
            Harness.expect("firstOfType([1, torch, 2.5, bread], String.class)", "torch", Main.firstOfType(items, String.class));
            Harness.expect("firstOfType([1, torch, 2.5, bread], Double.class)", 2.5, Main.firstOfType(items, Double.class));
        });
        Harness.check("no match", () -> {
            Harness.expect("firstOfType([1, 2], String.class)", null, Main.firstOfType(java.util.List.of(1, 2), String.class));
        });
        Harness.finish();
    }
}
