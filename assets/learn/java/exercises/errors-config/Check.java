import java.util.Map;

public class Check {
    static Throwable thrown(Map<String, String> config, String key) {
        try {
            Main.readInt(config, key);
        } catch (Throwable t) {
            return t;
        }
        throw new Harness.Failure("readInt(" + config + ", \"" + key + "\") should throw ConfigException, but it returned normally");
    }

    public static void main(String[] args) {
        Map<String, String> config = Map.of("range", " 6 ", "cps", "fast");
        Harness.check("reads numbers", () -> Harness.expect("readInt(config, \"range\")", 6, Main.readInt(config, "range")));
        Harness.check("missing key", () -> {
            Throwable t = thrown(config, "fov");
            Harness.expectTrue("the exception should be a ConfigException, it was " + t, t instanceof ConfigException);
            ConfigException e = (ConfigException) t;
            Harness.expect("key()", "fov", e.key());
            Harness.expect("getCause()", null, e.getCause());
        });
        Harness.check("bad number", () -> {
            Throwable t = thrown(config, "cps");
            Harness.expectTrue("the exception should be a ConfigException, it was " + t, t instanceof ConfigException);
            Harness.expect("key()", "cps", ((ConfigException) t).key());
            Harness.expectTrue("the cause should be a NumberFormatException, it was " + t.getCause(), t.getCause() instanceof NumberFormatException);
        });
        Harness.check("message wording", () -> {
            Harness.expect("the message for a missing key", "Bad value for fov: missing", thrown(config, "fov").getMessage());
            Harness.expect("the message for a bad number", "Bad value for cps: not a number", thrown(config, "cps").getMessage());
        });
        Harness.check("checked exception", () -> Harness.expectTrue("ConfigException should extend Exception but not RuntimeException", Exception.class.isAssignableFrom(ConfigException.class) && !RuntimeException.class.isAssignableFrom(ConfigException.class)));
        Harness.finish();
    }
}
