public enum Direction {
    NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);

    private final int dx, dz;

    Direction(int dx, int dz) {
        this.dx = dx;
        this.dz = dz;
    }

    int dx() {
        return dx;
    }

    int dz() {
        return dz;
    }

    Direction clockwise() {
        return values()[(ordinal() + 1) % values().length];
    }

    Direction opposite() {
        return clockwise().clockwise();
    }

    static Direction fromStep(int dx, int dz) {
        for (Direction d : values()) {
            if (d.dx == dx && d.dz == dz) return d;
        }
        return null;
    }
}
