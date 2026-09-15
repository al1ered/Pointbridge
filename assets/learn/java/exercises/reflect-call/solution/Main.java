import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

public class Main {
    static Object callNoArgs(Object target, String methodName) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            Method method;
            try {
                method = c.getDeclaredMethod(methodName);
            } catch (NoSuchMethodException e) {
                continue;
            }
            method.setAccessible(true);
            try {
                return method.invoke(target);
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException r) throw r;
                throw new RuntimeException(e.getCause());
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        }
        throw new IllegalArgumentException("No method named " + methodName + " on " + target.getClass().getSimpleName());
    }
}
