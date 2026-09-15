import java.util.Objects;

public class Level {
    final int value;

    Level(int value) {
        this.value = value;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Level other && value == other.value;
    }

    @Override
    public int hashCode() {
        return Objects.hash(value);
    }
}
