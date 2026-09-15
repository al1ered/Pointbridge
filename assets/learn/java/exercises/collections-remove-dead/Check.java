import java.util.ArrayList;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("removes in place", () -> {
            List<Entity> list = new ArrayList<>(List.of(new Entity("zombie", 0), new Entity("steve", 20), new Entity("skeleton", -2), new Entity("alex", 0.5)));
            Main.removeDead(list);
            Harness.expect("size after removeDead", 2, list.size());
        });
        Harness.check("keeps the order", () -> {
            List<Entity> list = new ArrayList<>(List.of(new Entity("a", 1), new Entity("b", 0), new Entity("c", 3), new Entity("d", 0)));
            Main.removeDead(list);
            Harness.expect("remaining entities", List.of(new Entity("a", 1), new Entity("c", 3)), list);
        });
        Harness.check("names", () -> {
            Harness.expect("names([x, y])", List.of("x", "y"), Main.names(List.of(new Entity("x", 1), new Entity("y", 0))));
            Harness.expect("names([])", List.of(), Main.names(List.of()));
        });
        Harness.finish();
    }
}
