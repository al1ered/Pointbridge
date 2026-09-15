public class Check {
    public static void main(String[] args) {
        Harness.check("total items", () -> {
            Harness.expect("totalItems({64, 12, 0, 3})", 79, Main.totalItems(new int[]{64, 12, 0, 3}));
            Harness.expect("totalItems({1})", 1, Main.totalItems(new int[]{1}));
        });
        Harness.check("empty inventory", () -> {
            Harness.expect("totalItems({})", 0, Main.totalItems(new int[0]));
            Harness.expect("firstEmptySlot({})", -1, Main.firstEmptySlot(new int[0]));
        });
        Harness.check("first empty slot", () -> {
            Harness.expect("firstEmptySlot({64, 12, 0, 3, 0})", 2, Main.firstEmptySlot(new int[]{64, 12, 0, 3, 0}));
            Harness.expect("firstEmptySlot({0, 5})", 0, Main.firstEmptySlot(new int[]{0, 5}));
        });
        Harness.check("no empty slot", () -> Harness.expect("firstEmptySlot({1, 2, 3})", -1, Main.firstEmptySlot(new int[]{1, 2, 3})));
        Harness.finish();
    }
}
