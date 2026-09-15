public class Module {
    private final String name, category;
    private boolean enabled;
    private int key = -1;

    public Module(String name, String category) {
        this.name = name;
        this.category = category;
    }

    public String name() { return name; }

    public String category() { return category; }

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public void toggle() { enabled = !enabled; }

    public int key() { return key; }

    public void setKey(int key) { this.key = key; }

    @Override
    public String toString() { return name; }
}
