public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("slot count", () -> {
            Harness.expect("slotCount({64, 12, 0, 3})", 4, Main.slotCount(new int[]{64, 12, 0, 3}));
            Harness.expect("slotCount(new int[9])", 9, Main.slotCount(new int[9]));
        });
        Harness.check("last slot", () -> {
            Harness.expect("lastSlot({64, 12, 0, 3})", 3, Main.lastSlot(new int[]{64, 12, 0, 3}));
            Harness.expect("lastSlot({7})", 7, Main.lastSlot(new int[]{7}));
        });
        Harness.finish();
    }
}
