public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("cancels when freecam is on", () -> {
            CallbackInfo ci = new CallbackInfo();
            Main.onTick(ci, true);
            Harness.expect("isCancelled() after onTick(ci, true)", true, ci.isCancelled());
        });
        Harness.check("leaves it alone otherwise", () -> {
            CallbackInfo ci = new CallbackInfo();
            Main.onTick(ci, false);
            Harness.expect("isCancelled() after onTick(ci, false)", false, ci.isCancelled());
        });
        Harness.finish();
    }
}
