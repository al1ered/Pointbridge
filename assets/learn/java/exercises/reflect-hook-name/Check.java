public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("finds the hooked method", () -> {
            Harness.expect("hookedMethod(Aura.class, \"onAttack\")", "a", Main.hookedMethod(Aura.class, "onAttack"));
        });
        Harness.check("unknown hook", () -> {
            Harness.expect("hookedMethod(Aura.class, \"onJump\")", null, Main.hookedMethod(Aura.class, "onJump"));
        });
        Harness.finish();
    }

    static class Aura {
        @Hook("onAttack")
        void a() {}

        void b() {}
    }
}
