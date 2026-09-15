public interface Named {
    String name();

    default String shout() {
        // TODO
        return "";
    }
}
