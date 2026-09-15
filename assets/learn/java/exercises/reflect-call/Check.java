public class Check {
    static class Base {
        private String secret() { return "base secret"; }
    }

    static class KillAura extends Base {
        public int range() { return 4; }
        private String mode() { return "Single"; }
        void explode() { throw new IllegalStateException("boom"); }
        void nothing() {}
    }

    public static void main(String[] args) {
        Harness.check("public methods", () -> Harness.expect("callNoArgs(aura, \"range\")", 4, Main.callNoArgs(new KillAura(), "range")));
        Harness.check("private methods", () -> Harness.expect("callNoArgs(aura, \"mode\")", "Single", Main.callNoArgs(new KillAura(), "mode")));
        Harness.check("inherited methods", () -> {
            Harness.expect("callNoArgs(aura, \"secret\") declared in the superclass", "base secret", Main.callNoArgs(new KillAura(), "secret"));
            Harness.expect("callNoArgs(aura, \"nothing\") for a void method", null, Main.callNoArgs(new KillAura(), "nothing"));
        });
        Harness.check("missing methods", () -> {
            try {
                Main.callNoArgs(new KillAura(), "fly");
                Harness.fail("callNoArgs(aura, \"fly\") should throw IllegalArgumentException");
            } catch (IllegalArgumentException e) {
                Harness.expectTrue("the message should mention \"fly\", it was: " + e.getMessage(), e.getMessage() != null && e.getMessage().contains("fly"));
            }
        });
        Harness.check("exceptions pass through", () -> {
            try {
                Main.callNoArgs(new KillAura(), "explode");
                Harness.fail("callNoArgs(aura, \"explode\") should rethrow the IllegalStateException");
            } catch (IllegalStateException e) {
                Harness.expect("the rethrown message", "boom", e.getMessage());
            }
        });
        Harness.finish();
    }
}
