public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("counts alive entries", () -> {
            Harness.expect("countAlive({20, 0, 5, -1})", 2, Main.countAlive(new int[]{20, 0, 5, -1}));
            Harness.expect("countAlive({})", 0, Main.countAlive(new int[0]));
        });
        Harness.check("no allocation", () -> {
            int[] health = new int[1000];
            java.util.Arrays.fill(health, 3);
            for (int i = 0; i < 20_000; i++) Main.countAlive(health);
            long bytes = Harness.allocated(() -> { for (int i = 0; i < 1000; i++) Main.countAlive(health); });
            Harness.expectTrue("1000 calls to countAlive allocated " + bytes + " bytes; a plain loop allocates nothing", bytes < 64_000);
        });
        Harness.finish();
    }
}
