public class Check {
    public static void main(String[] args) {
        Harness.check("display names", () -> {
            Harness.expect("COMBAT.displayName()", "Combat", Category.COMBAT.displayName());
            Harness.expect("MOVEMENT.displayName()", "Movement", Category.MOVEMENT.displayName());
            Harness.expect("MISC.displayName()", "Misc", Category.MISC.displayName());
        });
        Harness.check("lookup ignores case", () -> {
            Harness.expect("byName(\"render\")", Category.RENDER, Category.byName("render"));
            Harness.expect("byName(\"  Player \")", Category.PLAYER, Category.byName("  Player "));
            Harness.expect("byName(\"COMBAT\")", Category.COMBAT, Category.byName("COMBAT"));
        });
        Harness.check("unknown names throw", () -> Harness.expectThrows("byName(\"exploits\")", IllegalArgumentException.class, () -> Category.byName("exploits")));
        Harness.check("message names the input", () -> {
            try {
                Category.byName("exploits");
                Harness.fail("byName(\"exploits\") should throw IllegalArgumentException");
            } catch (IllegalArgumentException e) {
                Harness.expectTrue("the exception message should mention \"exploits\", it was: " + e.getMessage(), e.getMessage() != null && e.getMessage().contains("exploits"));
            }
        });
        Harness.finish();
    }
}
