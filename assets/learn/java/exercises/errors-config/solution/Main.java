import java.util.Map;

public class Main {
    static int readInt(Map<String, String> config, String key) throws ConfigException {
        String value = config.get(key);
        if (value == null) throw new ConfigException(key, "missing", null);
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            throw new ConfigException(key, "not a number", e);
        }
    }
}
