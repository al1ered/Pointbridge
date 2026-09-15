public class ConfigException extends Exception {
    private final String key;

    ConfigException(String key, String reason, Throwable cause) {
        super("Bad value for " + key + ": " + reason, cause);
        this.key = key;
    }

    String key() {
        return key;
    }
}
