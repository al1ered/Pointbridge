public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("numbers", () -> {
            Harness.expect("bigger(3, 9)", 9, Main.bigger(3, 9));
            Harness.expect("bigger(9, 3)", 9, Main.bigger(9, 3));
        });
        Harness.check("text", () -> {
            Harness.expect("bigger(\"apple\", \"pear\")", "pear", Main.bigger("apple", "pear"));
        });
        Harness.check("ties", () -> {
            String first = new String("same"), second = new String("same");
            Harness.expectTrue("bigger(a, b) with equal values should return a itself", Main.bigger(first, second) == first);
        });
        Harness.finish();
    }
}
