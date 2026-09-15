public class Main {
    static void onTick(CallbackInfo ci, boolean freecamOn) {
        if (freecamOn) ci.cancel();
    }
}
