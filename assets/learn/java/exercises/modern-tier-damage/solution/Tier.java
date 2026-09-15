public enum Tier {
    WOOD(2), STONE(4), IRON(6);

    private final int damage;

    Tier(int damage) {
        this.damage = damage;
    }

    int damage() {
        return damage;
    }
}
