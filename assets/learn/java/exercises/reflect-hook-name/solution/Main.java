import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;

@Retention(RetentionPolicy.RUNTIME)
@interface Hook {
    String value();
}

public class Main {
    static String hookedMethod(Class<?> type, String hook) {
        for (Method m : type.getDeclaredMethods()) {
            Hook h = m.getAnnotation(Hook.class);
            if (h != null && h.value().equals(hook)) return m.getName();
        }
        return null;
    }
}
