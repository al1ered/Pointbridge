public class Check {
    public static class Sprint {
        public Sprint() {}
    }

    static class Hidden {
        final String label;
        private Hidden() { label = "made privately"; }
    }

    static class NeedsName {
        NeedsName(String name) {}
    }

    static class Broken {
        Broken() { throw new IllegalStateException("config missing"); }
    }

    public static void main(String[] args) {
        Harness.check("public constructors", () -> Harness.expectTrue("create(Sprint.class) should return a Sprint", Main.create(Sprint.class) instanceof Sprint));
        Harness.check("private constructors", () -> {
            Hidden h = Main.create(Hidden.class);
            Harness.expectTrue("create(Hidden.class) should return an object", h != null);
            Harness.expect("label", "made privately", h.label);
        });
        Harness.check("no such constructor", () -> {
            try {
                Main.create(NeedsName.class);
                Harness.fail("create(NeedsName.class) should throw IllegalArgumentException");
            } catch (IllegalArgumentException e) {
                Harness.expectTrue("the message should contain \"NeedsName\", it was: " + e.getMessage(), e.getMessage() != null && e.getMessage().contains("NeedsName"));
            }
        });
        Harness.check("constructor failures pass through", () -> {
            try {
                Main.create(Broken.class);
                Harness.fail("create(Broken.class) should rethrow the IllegalStateException");
            } catch (IllegalStateException e) {
                Harness.expect("the rethrown message", "config missing", e.getMessage());
            }
        });
        Harness.finish();
    }
}
