public enum Direction {
    NORTH, EAST, SOUTH, WEST;

    int dx() {
        return 0;
    }

    int dz() {
        return 0;
    }

    Direction clockwise() {
        return this;
    }

    Direction opposite() {
        return this;
    }

    static Direction fromStep(int dx, int dz) {
        return null;
    }
}
