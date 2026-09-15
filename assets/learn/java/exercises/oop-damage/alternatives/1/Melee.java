public class Melee implements DamageSource {
    private final double base;

    Melee(double base) {
        this.base = base;
    }

    @Override
    public double damageAgainst(double armor) {
        double d = base - armor / 2;
        return d < 0 ? 0 : d;
    }
}
