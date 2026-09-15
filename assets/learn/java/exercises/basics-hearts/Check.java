public class Check {
    public static void main(String[] args) {
        Harness.check("exact hearts keep the half", () -> {
            Harness.expectNear("hearts(20)", 10.0, Main.hearts(20), 1e-9);
            double seven = Main.hearts(7);
            if (Math.abs(seven - 3.0) < 1e-9)
                Harness.fail("hearts(7) gave 3.0, not 3.5: dividing two ints drops the half. Divide by 2.0 instead (see Converting between numbers).");
            Harness.expectNear("hearts(7)", 3.5, seven, 1e-9);
            Harness.expectNear("hearts(1)", 0.5, Main.hearts(1), 1e-9);
        });
        Harness.check("full hearts drop the half", () -> {
            Harness.expect("fullHearts(20)", 10, Main.fullHearts(20));
            Harness.expect("fullHearts(7)", 3, Main.fullHearts(7));
            Harness.expect("fullHearts(1)", 0, Main.fullHearts(1));
        });
        Harness.finish();
    }
}
