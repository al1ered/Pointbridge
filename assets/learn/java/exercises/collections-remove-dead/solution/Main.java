import java.util.ArrayList;
import java.util.List;

public class Main {
    static void removeDead(List<Entity> entities) {
        entities.removeIf(e -> e.health() <= 0);
    }

    static List<String> names(List<Entity> entities) {
        List<String> names = new ArrayList<>();
        for (Entity e : entities) names.add(e.name());
        return names;
    }
}
