import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("melee uses armor", () -> Harness.expectNear("new Melee(10).damageAgainst(4)", 8, new Melee(10).damageAgainst(4), 1e-9));
        Harness.check("melee never negative", () -> Harness.expectNear("new Melee(3).damageAgainst(20)", 0, new Melee(3).damageAgainst(20), 1e-9));
        Harness.check("magic ignores armor", () -> {
            Harness.expectNear("new Magic(6).damageAgainst(0)", 6, new Magic(6).damageAgainst(0), 1e-9);
            Harness.expectNear("new Magic(6).damageAgainst(100)", 6, new Magic(6).damageAgainst(100), 1e-9);
        });
        Harness.check("total mixes kinds", () -> {
            List<DamageSource> hits = List.of(new Melee(10), new Magic(5), new Melee(1));
            Harness.expectNear("total(melee 10, magic 5, melee 1; armor 4)", 13, Main.total(hits, 4), 1e-9);
            Harness.expectNear("total(no hits)", 0, Main.total(List.of(), 4), 1e-9);
        });
        Harness.finish();
    }
}
