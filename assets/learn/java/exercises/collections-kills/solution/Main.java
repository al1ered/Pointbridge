import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Main {
    static Map<String, Integer> killsByPlayer(List<Kill> kills) {
        Map<String, Integer> counts = new HashMap<>();
        for (Kill k : kills) counts.merge(k.killer(), 1, Integer::sum);
        return counts;
    }

    static Map<String, List<String>> killersByWeapon(List<Kill> kills) {
        Map<String, List<String>> groups = new HashMap<>();
        for (Kill k : kills) groups.computeIfAbsent(k.weapon(), w -> new ArrayList<>()).add(k.killer());
        return groups;
    }
}
