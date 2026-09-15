import java.util.Objects;

public final class Pair<A, B> {
    private final A first;
    private final B second;

    Pair(A first, B second) {
        this.first = first;
        this.second = second;
    }

    A first() { return first; }

    B second() { return second; }

    Pair<B, A> swap() { return new Pair<>(second, first); }

    static <A, B> Pair<A, B> of(A first, B second) { return new Pair<>(first, second); }

    @Override
    public boolean equals(Object o) {
        return o instanceof Pair<?, ?> p && Objects.equals(first, p.first) && Objects.equals(second, p.second);
    }

    @Override
    public int hashCode() {
        return Objects.hash(first, second);
    }
}
