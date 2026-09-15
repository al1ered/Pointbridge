public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("shouts the name", () -> {
            Named steve = () -> "steve";
            Harness.expect("shout() for \"steve\"", "STEVE!", steve.shout());
            Named alex = () -> "Alex";
            Harness.expect("shout() for \"Alex\"", "ALEX!", alex.shout());
        });
        Harness.finish();
    }
}
