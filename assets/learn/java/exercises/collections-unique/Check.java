import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("removes duplicates", () -> Harness.expect("uniqueInOrder([a, b, a, c, b])", List.of("a", "b", "c"), Main.uniqueInOrder(List.of("a", "b", "a", "c", "b"))));
        Harness.check("keeps first order", () -> Harness.expect("uniqueInOrder([pear, apple, pear, fig])", List.of("pear", "apple", "fig"), Main.uniqueInOrder(List.of("pear", "apple", "pear", "fig"))));
        Harness.check("ignores case", () -> {
            Harness.expect("uniqueInOrder([Sword, bow, sword, BOW])", List.of("Sword", "bow"), Main.uniqueInOrder(List.of("Sword", "bow", "sword", "BOW")));
            Harness.expect("uniqueInOrder([])", List.of(), Main.uniqueInOrder(List.of()));
        });
        Harness.finish();
    }
}
