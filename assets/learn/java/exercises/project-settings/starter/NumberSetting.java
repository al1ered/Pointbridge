public class NumberSetting extends Setting {
    NumberSetting(String name, double value, double min, double max, double step) {
        super(name);
    }

    double get() {
        return 0;
    }

    void set(double value) {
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
