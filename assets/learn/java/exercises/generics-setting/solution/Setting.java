import java.util.Objects;

public class Setting<T> {
    private final String name;
    private final T defaultValue;
    private T value;

    Setting(String name, T defaultValue) {
        this.name = name;
        this.defaultValue = defaultValue;
        this.value = defaultValue;
    }

    String name() {
        return name;
    }

    T get() {
        return value;
    }

    void set(T value) {
        this.value = value;
    }

    void reset() {
        value = defaultValue;
    }

    boolean isDefault() {
        return Objects.equals(value, defaultValue);
    }
}
