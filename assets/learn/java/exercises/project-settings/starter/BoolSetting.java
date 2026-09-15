public class BoolSetting extends Setting {
    BoolSetting(String name, boolean value) {
        super(name);
    }

    boolean get() {
        return false;
    }

    void set(boolean value) {
    }

    void toggle() {
    }

    @Override
    public String serialize() {
        return "";
    }

    @Override
    public boolean deserialize(String text) {
        return false;
    }
}
