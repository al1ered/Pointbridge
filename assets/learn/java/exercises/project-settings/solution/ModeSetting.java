import java.util.List;

public class ModeSetting extends Setting {
    private final List<String> modes;
    private int index;

    ModeSetting(String name, List<String> modes, String value) {
        super(name);
        this.modes = List.copyOf(modes);
        set(value);
    }

    String get() {
        return modes.get(index);
    }

    void set(String mode) {
        int found = find(mode);
        if (found < 0) throw new IllegalArgumentException("Unknown mode " + mode + " for " + name());
        index = found;
    }

    private int find(String mode) {
        for (int i = 0; i < modes.size(); i++) if (modes.get(i).equalsIgnoreCase(mode == null ? "" : mode.strip())) return i;
        return -1;
    }

    void cycle() {
        index = (index + 1) % modes.size();
    }

    @Override
    public String serialize() {
        return get();
    }

    @Override
    public boolean deserialize(String text) {
        int found = find(text);
        if (found < 0) return false;
        index = found;
        return true;
    }
}
