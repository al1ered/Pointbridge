import java.util.Iterator;
import java.util.List;

public class Main {
    static void removeDead(List<Entity> entities) {
        Iterator<Entity> it = entities.iterator();
        while (it.hasNext()) {
            if (it.next().health() <= 0) it.remove();
        }
    }

    static List<String> names(List<Entity> entities) {
        return entities.stream().map(Entity::name).toList();
    }
}
