public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("each tier's damage", () -> {
            Harness.expect("Tier.WOOD.damage()", 2, Tier.WOOD.damage());
            Harness.expect("Tier.STONE.damage()", 4, Tier.STONE.damage());
            Harness.expect("Tier.IRON.damage()", 6, Tier.IRON.damage());
        });
        Harness.finish();
    }
}
