import java.util.List;

public class Main {
    static double total(List<DamageSource> hits, double armor) {
        double sum = 0;
        for (DamageSource hit : hits) sum += hit.damageAgainst(armor);
        return sum;
    }
}
