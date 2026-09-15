public abstract class Module {
    Module(String name) {
        // TODO
    }

    String name() {
        return null;
    }

    boolean isEnabled() {
        return false;
    }

    final void toggle() {
        // TODO
    }

    protected abstract void onEnable();

    protected void onDisable() {
    }
}
