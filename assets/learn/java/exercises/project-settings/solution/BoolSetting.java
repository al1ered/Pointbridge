public class BoolSetting extends Setting {
    private boolean value;

    BoolSetting(String name, boolean value) {
        super(name);
        this.value = value;
    }

    boolean get() {
        return value;
    }

    void set(boolean value) {
        this.value = value;
    }

    void toggle() {
        value = !value;
    }

    @Override
    public String serialize() {
        return Boolean.toString(value);
    }

    @Override
    public boolean deserialize(String text) {
        String t = text == null ? "" : text.strip();
        if (t.equalsIgnoreCase("true")) set(true);
        else if (t.equalsIgnoreCase("false")) set(false);
        else return false;
        return true;
    }
}
