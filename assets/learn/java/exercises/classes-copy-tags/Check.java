public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("same names", () -> {
            java.util.List<String> names = new java.util.ArrayList<>(java.util.List.of("Steve", "Alex"));
            Harness.expect("frozenCopy([Steve, Alex])", java.util.List.of("Steve", "Alex"), Main.frozenCopy(names));
        });
        Harness.check("independent of the original", () -> {
            java.util.List<String> names = new java.util.ArrayList<>(java.util.List.of("Steve"));
            java.util.List<String> copy = Main.frozenCopy(names);
            names.add("Alex");
            Harness.expect("the copy after adding Alex to the original", java.util.List.of("Steve"), copy);
        });
        Harness.check("can't be changed", () -> {
            java.util.List<String> copy = Main.frozenCopy(new java.util.ArrayList<>(java.util.List.of("Steve")));
            Harness.expectThrows("copy.add(\"Alex\")", UnsupportedOperationException.class, () -> copy.add("Alex"));
        });
        Harness.finish();
    }
}
