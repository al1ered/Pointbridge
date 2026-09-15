import java.util.ArrayList;
import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("no injections", () -> Harness.expect("invoke(\"tick\", () -> 42)", 42, new Injector().invoke("tick", () -> 42)));
        Harness.check("head runs first", () -> {
            Injector in = new Injector();
            List<String> order = new ArrayList<>();
            in.inject("tick", At.HEAD, info -> order.add("head 1"));
            in.inject("tick", At.HEAD, info -> order.add("head 2"));
            in.invoke("tick", () -> { order.add("original"); return null; });
            Harness.expect("call order", List.of("head 1", "head 2", "original"), order);
        });
        Harness.check("cancel skips the rest", () -> {
            Injector in = new Injector();
            List<String> order = new ArrayList<>();
            in.inject("tick", At.HEAD, info -> { order.add("freecam"); info.setReturnValue("cancelled"); info.cancel(); });
            in.inject("tick", At.HEAD, info -> order.add("later head"));
            in.inject("tick", At.RETURN, info -> order.add("return"));
            Object result = in.invoke("tick", () -> { order.add("original"); return "ran"; });
            Harness.expect("call order when the first HEAD cancels", List.of("freecam"), order);
            Harness.expect("the returned value", "cancelled", result);
        });
        Harness.check("return can replace the value", () -> {
            Injector in = new Injector();
            in.inject("getFov", At.RETURN, info -> info.setReturnValue(((Integer) info.getReturnValue()) * 2));
            in.inject("getFov", At.RETURN, info -> info.setReturnValue(((Integer) info.getReturnValue()) + 1));
            Harness.expect("invoke(\"getFov\", () -> 70) with *2 then +1", 141, in.invoke("getFov", () -> 70));
        });
        Harness.check("methods are separate", () -> {
            Injector in = new Injector();
            in.inject("render", At.HEAD, CallbackInfo::cancel);
            Harness.expect("invoke(\"tick\", ...) with a HEAD cancel on render", "ticked", in.invoke("tick", () -> "ticked"));
            Harness.expect("invoke(\"render\", ...)", null, in.invoke("render", () -> "rendered"));
        });
        Harness.finish();
    }
}
