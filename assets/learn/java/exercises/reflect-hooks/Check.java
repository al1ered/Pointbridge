import java.lang.reflect.Method;
import java.util.List;

public class Check {
    static class a {
        @Hook("onAttack")
        private String b() { return "attacked"; }

        @Hook("onTick")
        void c() {}

        @Hook("onEnable")
        public int d() { return 1; }

        String onAttack() { return "decoy with the hook's name but no annotation"; }
    }

    public static void main(String[] args) {
        Harness.check("finds by annotation", () -> {
            Method m = Main.findHook(a.class, "onAttack");
            Harness.expectTrue("findHook(a.class, \"onAttack\") should find a method", m != null);
            Harness.expect("the found method's name (obfuscated)", "b", m.getName());
        });
        Harness.check("missing hook", () -> Harness.expect("findHook(a.class, \"onJump\")", null, Main.findHook(a.class, "onJump")));
        Harness.check("hook names", () -> Harness.expect("hookNames(a.class)", List.of("onAttack", "onEnable", "onTick"), Main.hookNames(a.class)));
        Harness.check("calls hooks", () -> {
            Harness.expect("callHook(new a(), \"onAttack\")", "attacked", Main.callHook(new a(), "onAttack"));
            Harness.expectThrows("callHook(new a(), \"onJump\")", IllegalArgumentException.class, () -> Main.callHook(new a(), "onJump"));
        });
        Harness.finish();
    }
}
