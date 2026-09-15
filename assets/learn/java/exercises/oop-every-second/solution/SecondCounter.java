public class SecondCounter extends Timer {
    int seconds;

    @Override
    protected void onTick(int ticks) {
        if (ticks % 20 == 0) seconds++;
    }
}
