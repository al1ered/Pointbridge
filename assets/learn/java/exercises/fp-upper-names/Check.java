public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("upper-cases every name", () -> {
            Harness.expect("upperNames([steve, Alex])", java.util.List.of("STEVE", "ALEX"), Main.upperNames(java.util.List.of("steve", "Alex")));
            Harness.expect("upperNames([])", java.util.List.of(), Main.upperNames(java.util.List.of()));
        });
        Harness.finish();
    }
}
