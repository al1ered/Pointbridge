import java.util.Optional;

public class Main {
    static String nameOrUnknown(Optional<String> name) {
        return name.orElse("unknown");
    }

    static int lengthOrZero(Optional<String> text) {
        return text.map(String::length).orElse(0);
    }
}
