public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("removes short names", () -> {
            java.util.List<String> names = new java.util.ArrayList<>(java.util.List.of("Al", "Steve", "Jo", "Alex", "Bob"));
            Main.removeShort(names);
            Harness.expect("names after removeShort([Al, Steve, Jo, Alex, Bob])", java.util.List.of("Steve", "Alex", "Bob"), names);
        });
        Harness.finish();
    }
}
