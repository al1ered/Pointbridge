import java.lang.reflect.Method;
import java.util.List;

public class Main {
    static Method findHook(Class<?> type, String hookName) {
        // TODO: finding by name breaks after obfuscation
        try {
            return type.getDeclaredMethod(hookName);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    static List<String> hookNames(Class<?> type) {
        // TODO
        return List.of();
    }

    static Object callHook(Object target, String hookName) {
        // TODO
        return null;
    }
}
