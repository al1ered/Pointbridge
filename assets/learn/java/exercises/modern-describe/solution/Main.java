import java.util.List;

public class Main {
    static String describe(Object value) {
        return switch (value) {
            case null -> "nothing";
            case Integer n when n < 0 -> "negative number";
            case Integer n -> "number " + n;
            case String s when s.isBlank() -> "blank text";
            case String s -> "text of " + s.length() + " characters";
            case List<?> list -> "list of " + list.size();
            default -> "something else";
        };
    }
}
