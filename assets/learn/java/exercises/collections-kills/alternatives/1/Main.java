import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class Main {
    static Map<String, Integer> killsByPlayer(List<Kill> kills) {
        return kills.stream().collect(Collectors.groupingBy(Kill::killer, Collectors.summingInt(k -> 1)));
    }

    static Map<String, List<String>> killersByWeapon(List<Kill> kills) {
        return kills.stream().collect(Collectors.groupingBy(Kill::weapon, Collectors.mapping(Kill::killer, Collectors.toList())));
    }
}
