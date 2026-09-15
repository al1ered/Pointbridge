import java.util.Objects;

public class Enchantment {
    final String name;
    final int level;

    Enchantment(String name, int level) {
        this.name = name;
        this.level = level;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Enchantment other)) return false;
        return Objects.equals(name, other.name) && level == other.level;
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, level);
    }
}
