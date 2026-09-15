public interface Toggleable {
    boolean isOn();

    void setOn(boolean on);

    // TODO: default void toggle()

    static Toggleable of(boolean on) {
        // TODO
        return null;
    }
}
