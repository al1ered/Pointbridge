public abstract class Module {
    private final String name;
    private boolean enabled;

    Module(String name) {
        this.name = name;
    }

    String name() {
        return name;
    }

    boolean isEnabled() {
        return enabled;
    }

    final void toggle() {
        enabled = !enabled;
        if (enabled) onEnable();
        else onDisable();
    }

    protected abstract void onEnable();

    protected void onDisable() {
    }
}
