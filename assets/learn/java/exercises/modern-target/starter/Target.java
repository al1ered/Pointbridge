public record Target(String name, double health, double distance) {
    boolean inRange(double range) {
        // TODO
        return false;
    }

    Target withHealth(double health) {
        // TODO
        return this;
    }
}
