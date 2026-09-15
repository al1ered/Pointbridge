public interface Toggleable {
    boolean isOn();

    void setOn(boolean on);

    default void toggle() {
        setOn(!isOn());
    }

    static Toggleable of(boolean on) {
        Switch s = new Switch();
        s.setOn(on);
        return s;
    }
}
