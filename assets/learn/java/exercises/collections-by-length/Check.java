public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("sorted by length", () -> {
            Harness.expect("byLength([Steve, Al, Alex, Bo])", java.util.List.of("Al", "Bo", "Alex", "Steve"), Main.byLength(java.util.List.of("Steve", "Al", "Alex", "Bo")));
        });
        Harness.check("original untouched", () -> {
            java.util.List<String> names = new java.util.ArrayList<>(java.util.List.of("Steve", "Al"));
            Main.byLength(names);
            Harness.expect("the original list after byLength", java.util.List.of("Steve", "Al"), names);
        });
        Harness.finish();
    }
}
