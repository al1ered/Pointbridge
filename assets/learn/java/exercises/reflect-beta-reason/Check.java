public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("annotated class", () -> {
            Harness.expect("betaReason(Blink.class)", "rubber-bands on servers", Main.betaReason(Blink.class));
        });
        Harness.check("plain class", () -> {
            Harness.expect("betaReason(Sprint.class)", null, Main.betaReason(Sprint.class));
        });
        Harness.finish();
    }

    @Beta(reason = "rubber-bands on servers")
    static class Blink {}

    static class Sprint {}
}
