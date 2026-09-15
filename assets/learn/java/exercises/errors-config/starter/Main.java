import java.util.Map;

public class Main {
    static int readInt(Map<String, String> config, String key) throws ConfigException {
        // TODO
        return Integer.parseInt(config.get(key));
    }
}
