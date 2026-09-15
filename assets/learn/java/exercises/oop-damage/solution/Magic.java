public class Magic implements DamageSource {
    private final double base;

    Magic(double base) {
        this.base = base;
    }

    @Override
    public double damageAgainst(double armor) {
        return base;
    }
}
