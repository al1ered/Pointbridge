public record Target(String name, double health, double distance) {
    public Target {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        if (health < 0) throw new IllegalArgumentException("health can't be negative: " + health);
        if (distance < 0) throw new IllegalArgumentException("distance can't be negative: " + distance);
    }

    boolean inRange(double range) {
        return distance <= range;
    }

    Target withHealth(double health) {
        return new Target(name, health, distance);
    }
}
