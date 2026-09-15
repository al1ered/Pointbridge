import java.util.List;
import java.util.Map;

public class Check {
    static final List<Kill> KILLS = List.of(new Kill("alex", "sword"), new Kill("steve", "bow"), new Kill("alex", "bow"), new Kill("alex", "sword"), new Kill("notch", "sword"));

    public static void main(String[] args) {
        Harness.check("counts per player", () -> Harness.expect("killsByPlayer", Map.of("alex", 3, "steve", 1, "notch", 1), Main.killsByPlayer(KILLS)));
        Harness.check("grouping by weapon", () -> Harness.expect("killersByWeapon", Map.of("sword", List.of("alex", "alex", "notch"), "bow", List.of("steve", "alex")), Main.killersByWeapon(KILLS)));
        Harness.check("empty input", () -> {
            Harness.expect("killsByPlayer([])", Map.of(), Main.killsByPlayer(List.of()));
            Harness.expect("killersByWeapon([])", Map.of(), Main.killersByWeapon(List.of()));
        });
        Harness.finish();
    }
}
