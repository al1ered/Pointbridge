public class NumberSetting extends Setting {
    private final double min, max, step;
    private double value;

    NumberSetting(String name, double value, double min, double max, double step) {
        super(name);
        this.min = min;
        this.max = max;
        this.step = step;
        set(value);
    }

    double get() {
        return value;
    }

    void set(double v) {
        double snapped = step > 0 ? min + Math.round((v - min) / step) * step : v;
        value = Math.max(min, Math.min(max, snapped));
    }

    @Override
    public String serialize() {
        return Double.toString(value);
    }

    @Override
    public boolean deserialize(String text) {
        try {
            double parsed = Double.parseDouble(text.strip());
            if (Double.isNaN(parsed)) return false;
            set(parsed);
            return true;
        } catch (NumberFormatException | NullPointerException e) {
            return false;
        }
    }
}
