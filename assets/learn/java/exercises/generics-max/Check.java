import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("max of numbers", () -> {
            Harness.expect("max([3, 9, 4])", 9, Main.max(List.of(3, 9, 4)));
            Harness.expect("max([-5, -2, -9])", -2, Main.max(List.of(-5, -2, -9)));
        });
        Harness.check("max of strings", () -> Harness.expect("max([\"apple\", \"pear\", \"banana\"])", "pear", Main.max(List.of("apple", "pear", "banana"))));
        Harness.check("empty list", () -> Harness.expectThrows("max([])", IllegalArgumentException.class, () -> Main.max(List.<Integer>of())));
        Harness.check("is sorted", () -> {
            Harness.expect("isSorted([1, 2, 2, 5])", true, Main.isSorted(List.of(1, 2, 2, 5)));
            Harness.expect("isSorted([1, 3, 2])", false, Main.isSorted(List.of(1, 3, 2)));
            Harness.expect("isSorted([])", true, Main.isSorted(List.<String>of()));
        });
        Harness.finish();
    }
}
