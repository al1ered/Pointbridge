public class Melee implements DamageSource {
    private final double base;

    Melee(double base) {
        this.base = base;
    }

    @Override
    public double damageAgainst(double armor) {
        return Math.max(0, base - armor * 0.5);
    }
}
