import java.util.List;

public class Main {
    static double total(List<DamageSource> hits, double armor) {
        return hits.stream().mapToDouble(h -> h.damageAgainst(armor)).sum();
    }
}
