import java.util.List;

public class Main {
    static String findIgnoringCase(List<String> names, String wanted) {
        for (String name : names) {
            if (name.equalsIgnoreCase(wanted)) return name;
        }
        return null;
    }
}
