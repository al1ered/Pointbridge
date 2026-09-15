import java.util.LinkedHashMap;
import java.util.Map;

public class SavedModule {
    private final String name;
    private boolean enabled;
    private int key = -1;
    private final Map<String, String> settings = new LinkedHashMap<>();

    public SavedModule(String name) {
        this.name = name;
    }

    public String name() { return name; }

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public int key() { return key; }

    public void setKey(int key) { this.key = key; }

    public Map<String, String> settings() { return settings; }
}
