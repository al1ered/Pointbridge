import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Main {
    static long longShots(List<Kill> kills, double minDistance) {
        long n = 0;
        for (Kill k : kills) if (k.distance() >= minDistance) n++;
        return n;
    }

    static Map<String, Long> killsByWeapon(List<Kill> kills) {
        Map<String, Long> m = new HashMap<>();
        for (Kill k : kills) m.merge(k.weapon(), 1L, Long::sum);
        return m;
    }

    static String topPlayer(List<Kill> kills) {
        Map<String, Integer> counts = new HashMap<>();
        for (Kill k : kills) counts.merge(k.player(), 1, Integer::sum);
        String best = "";
        int bestCount = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount || (e.getValue() == bestCount && e.getKey().compareTo(best) < 0)) {
                best = e.getKey();
                bestCount = e.getValue();
            }
        }
        return best;
    }
}
