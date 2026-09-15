public class Switch implements Toggleable {
    private boolean on;
    private int changes;

    @Override
    public boolean isOn() {
        return on;
    }

    @Override
    public void setOn(boolean on) {
        this.on = on;
        changes++;
    }

    int changes() {
        return changes;
    }
}
