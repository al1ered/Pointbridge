import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("null", () -> Harness.expect("describe(null)", "nothing", Main.describe(null)));
        Harness.check("integers", () -> {
            Harness.expect("describe(-4)", "negative number", Main.describe(-4));
            Harness.expect("describe(7)", "number 7", Main.describe(7));
            Harness.expect("describe(0)", "number 0", Main.describe(0));
        });
        Harness.check("strings", () -> {
            Harness.expect("describe(\"   \")", "blank text", Main.describe("   "));
            Harness.expect("describe(\"hello\")", "text of 5 characters", Main.describe("hello"));
        });
        Harness.check("lists", () -> Harness.expect("describe(List.of(1, 2, 3))", "list of 3", Main.describe(List.of(1, 2, 3))));
        Harness.check("anything else", () -> {
            Harness.expect("describe(2.5)", "something else", Main.describe(2.5));
            Harness.expect("describe(7L)", "something else", Main.describe(7L));
        });
        Harness.finish();
    }
}
