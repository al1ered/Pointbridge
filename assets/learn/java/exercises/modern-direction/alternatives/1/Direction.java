public enum Direction {
    NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);

    private final int dx, dz;

    Direction(int dx, int dz) {
        this.dx = dx;
        this.dz = dz;
    }

    int dx() { return dx; }

    int dz() { return dz; }

    Direction clockwise() {
        return switch (this) {
            case NORTH -> EAST;
            case EAST -> SOUTH;
            case SOUTH -> WEST;
            case WEST -> NORTH;
        };
    }

    Direction opposite() {
        return fromStep(-dx, -dz);
    }

    static Direction fromStep(int dx, int dz) {
        return java.util.Arrays.stream(values()).filter(d -> d.dx == dx && d.dz == dz).findFirst().orElse(null);
    }
}
