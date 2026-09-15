import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("lengths", () -> Harness.expect("lengths([nil, killaura, \"\"])", List.of(3, 8, 0), Main.lengths(List.of("nil", "killaura", ""))));
        Harness.check("cleaned lines", () -> Harness.expect("cleaned([\"  a \", \"\", \"   \", \"b\"])", List.of("a", "b"), Main.cleaned(List.of("  a ", "", "   ", "b"))));
        Harness.check("parsing", () -> Harness.expect("parseAll([\"7\", \"-3\", \"120\"])", List.of(7, -3, 120), Main.parseAll(List.of("7", "-3", "120"))));
        Harness.finish();
    }
}
