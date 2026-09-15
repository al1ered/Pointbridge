import java.util.function.Function;

public class Main {
    static Function<String, Integer> lengthOf() {
        return String::length;
    }
}
