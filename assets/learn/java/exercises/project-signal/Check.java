public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("fires listeners in order", () -> {
            java.util.List<String> calls = new java.util.ArrayList<>();
            Signal signal = new Signal();
            signal.subscribe(() -> calls.add("hud"));
            signal.subscribe(() -> calls.add("aura"));
            signal.fire();
            signal.fire();
            Harness.expect("calls after firing twice", java.util.List.of("hud", "aura", "hud", "aura"), calls);
        });
        Harness.finish();
    }
}
