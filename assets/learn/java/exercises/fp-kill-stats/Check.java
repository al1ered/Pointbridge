import java.util.List;
import java.util.Map;

public class Check {
    public static void main(String[] args) {
        List<Kill> kills = List.of(new Kill("steve", "bow", 40), new Kill("alex", "sword", 2), new Kill("alex", "bow", 25), new Kill("steve", "sword", 3), new Kill("alex", "bow", 60));
        Harness.check("long shots", () -> {
            Harness.expect("longShots(kills, 25)", 3L, Main.longShots(kills, 25));
            Harness.expect("longShots(kills, 100)", 0L, Main.longShots(kills, 100));
        });
        Harness.check("per weapon", () -> Harness.expect("killsByWeapon(kills)", Map.of("bow", 3L, "sword", 2L), Main.killsByWeapon(kills)));
        Harness.check("top player", () -> Harness.expect("topPlayer(kills)", "alex", Main.topPlayer(kills)));
        Harness.check("ties and empty", () -> {
            List<Kill> tie = List.of(new Kill("zed", "bow", 1), new Kill("bob", "bow", 1), new Kill("zed", "axe", 1), new Kill("bob", "axe", 1));
            Harness.expect("topPlayer with a tie between zed and bob", "bob", Main.topPlayer(tie));
            Harness.expect("topPlayer([])", "", Main.topPlayer(List.of()));
        });
        Harness.finish();
    }
}
