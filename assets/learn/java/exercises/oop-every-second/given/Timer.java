public abstract class Timer {
    private int ticks;

    public final void tick() {
        ticks++;
        onTick(ticks);
    }

    protected abstract void onTick(int ticks);
}
