import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public class Main {
    static Method findHook(Class<?> type, String hookName) {
        for (Method m : type.getDeclaredMethods()) {
            Hook hook = m.getAnnotation(Hook.class);
            if (hook != null && hook.value().equals(hookName)) return m;
        }
        return null;
    }

    static List<String> hookNames(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Method m : type.getDeclaredMethods()) {
            Hook hook = m.getAnnotation(Hook.class);
            if (hook != null) names.add(hook.value());
        }
        names.sort(null);
        return names;
    }

    static Object callHook(Object target, String hookName) {
        Method m = findHook(target.getClass(), hookName);
        if (m == null) throw new IllegalArgumentException("No hook " + hookName);
        m.setAccessible(true);
        try {
            return m.invoke(target);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new RuntimeException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }
}
