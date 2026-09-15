public class Check {
    public static void main(String[] args) {
        Harness.check("partly filled", () -> {
            Harness.expect("bar(3, 5)", "[###--]", Main.bar(3, 5));
            Harness.expect("bar(1, 10)", "[#---------]", Main.bar(1, 10));
        });
        Harness.check("empty and full", () -> {
            Harness.expect("bar(0, 4)", "[----]", Main.bar(0, 4));
            Harness.expect("bar(4, 4)", "[####]", Main.bar(4, 4));
            Harness.expect("bar(0, 0)", "[]", Main.bar(0, 0));
        });
        Harness.check("out of range", () -> {
            Harness.expect("bar(-2, 3)", "[---]", Main.bar(-2, 3));
            Harness.expect("bar(9, 3)", "[###]", Main.bar(9, 3));
        });
        Harness.finish();
    }
}
