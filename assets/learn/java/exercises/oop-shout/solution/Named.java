public interface Named {
    String name();

    default String shout() {
        return name().toUpperCase() + "!";
    }
}
