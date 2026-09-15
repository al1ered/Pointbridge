public class Check {
    public static void main(String[] args) {
        Harness.check("starts at the default", () -> {
            Setting<Double> range = new Setting<>("Range", 4.0);
            Harness.expect("name()", "Range", range.name());
            Harness.expect("get()", 4.0, range.get());
            Harness.expect("isDefault()", true, range.isDefault());
        });
        Harness.check("set and reset", () -> {
            Setting<Integer> cps = new Setting<>("CPS", 10);
            cps.set(14);
            Harness.expect("get() after set(14)", 14, cps.get());
            Harness.expect("isDefault() after set(14)", false, cps.isDefault());
            cps.reset();
            Harness.expect("get() after reset()", 10, cps.get());
        });
        Harness.check("equality not identity", () -> {
            Setting<String> mode = new Setting<>("Mode", "Single");
            mode.set(new StringBuilder("Sin").append("gle").toString());
            Harness.expect("isDefault() for an equal but different String", true, mode.isDefault());
            Setting<String> empty = new Setting<>("Empty", null);
            Harness.expect("isDefault() with a null default", true, empty.isDefault());
            empty.set("x");
            Harness.expect("isDefault() after setting a value over a null default", false, empty.isDefault());
        });
        Harness.check("works with any type", () -> {
            Setting<Boolean> on = new Setting<>("On", false);
            on.set(true);
            boolean value = on.get();
            Harness.expect("Setting<Boolean>.get()", true, value);
        });
        Harness.finish();
    }
}
