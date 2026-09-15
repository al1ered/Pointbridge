import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public class Injector {
    private final Map<String, EnumMap<At, List<Callback>>> callbacks = new HashMap<>();

    void inject(String method, At at, Callback callback) {
        callbacks.computeIfAbsent(method, m -> new EnumMap<>(At.class)).computeIfAbsent(at, a -> new ArrayList<>()).add(callback);
    }

    Object invoke(String method, Supplier<Object> original) {
        EnumMap<At, List<Callback>> points = callbacks.getOrDefault(method, new EnumMap<>(At.class));
        CallbackInfo info = new CallbackInfo();
        for (Callback head : points.getOrDefault(At.HEAD, List.of())) {
            head.run(info);
            if (info.isCancelled()) return info.getReturnValue();
        }
        info.setReturnValue(original.get());
        for (Callback ret : points.getOrDefault(At.RETURN, List.of())) ret.run(info);
        return info.getReturnValue();
    }
}
