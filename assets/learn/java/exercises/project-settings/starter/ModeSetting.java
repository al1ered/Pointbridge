import java.util.List;

public class ModeSetting extends Setting {
    ModeSetting(String name, List<String> modes, String value) {
        super(name);
    }

    String get() {
        return "";
    }

    void set(String mode) {
    }

    void cycle() {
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
