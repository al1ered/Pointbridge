import java.util.List;

public class Main {
    static void removeShort(List<String> names) {
        names.removeIf(name -> name.length() < 3);
    }
}
