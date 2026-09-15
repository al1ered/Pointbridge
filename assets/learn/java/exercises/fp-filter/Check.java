import java.util.List;
import java.util.function.Predicate;

public class Check {
    public static void main(String[] args) {
        Harness.check("filter keeps matches", () -> {
            Harness.expect("filter([aa, b, cc, d], length 2)", List.of("aa", "cc"), Main.filter(List.of("aa", "b", "cc", "d"), s -> s.length() == 2));
            Harness.expect("filter([], anything)", List.of(), Main.filter(List.of(), s -> true));
        });
        Harness.check("prefix predicate", () -> {
            Predicate<String> kill = Main.startsWithIgnoringCase("Kill");
            Harness.expect("startsWithIgnoringCase(\"Kill\").test(\"killaura\")", true, kill.test("killaura"));
            Harness.expect("test(\"KILLFEED\")", true, kill.test("KILLFEED"));
            Harness.expect("test(\"skill\")", false, kill.test("skill"));
        });
        Harness.check("all rules must pass", () -> {
            Predicate<String> rule = Main.all(List.of(s -> !s.isBlank(), s -> s.length() < 6, Main.startsWithIgnoringCase("a")));
            Harness.expect("all(...).test(\"aim\")", true, rule.test("aim"));
            Harness.expect("all(...).test(\"aimbot\")", false, rule.test("aimbot"));
            Harness.expect("all(...).test(\"zoom\")", false, rule.test("zoom"));
            Harness.expect("all([]).test(\"anything\")", true, Main.all(List.of()).test("anything"));
        });
        Harness.finish();
    }
}
