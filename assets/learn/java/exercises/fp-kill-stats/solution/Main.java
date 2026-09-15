import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class Main {
    static long longShots(List<Kill> kills, double minDistance) {
        return kills.stream().filter(k -> k.distance() >= minDistance).count();
    }

    static Map<String, Long> killsByWeapon(List<Kill> kills) {
        return kills.stream().collect(Collectors.groupingBy(Kill::weapon, Collectors.counting()));
    }

    static String topPlayer(List<Kill> kills) {
        return kills.stream()
                .collect(Collectors.groupingBy(Kill::player, Collectors.counting()))
                .entrySet().stream()
                .min(Comparator.comparing((Map.Entry<String, Long> e) -> -e.getValue()).thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .orElse("");
    }
}
