public class Check {
    public static void main(String[] args) {
        Harness.check("steps", () -> {
            Harness.expect("NORTH.dz()", -1, Direction.NORTH.dz());
            Harness.expect("NORTH.dx()", 0, Direction.NORTH.dx());
            Harness.expect("EAST.dx()", 1, Direction.EAST.dx());
            Harness.expect("WEST.dx()", -1, Direction.WEST.dx());
            Harness.expect("SOUTH.dz()", 1, Direction.SOUTH.dz());
        });
        Harness.check("clockwise", () -> {
            Harness.expect("NORTH.clockwise()", Direction.EAST, Direction.NORTH.clockwise());
            Harness.expect("SOUTH.clockwise()", Direction.WEST, Direction.SOUTH.clockwise());
            Harness.expect("WEST.clockwise()", Direction.NORTH, Direction.WEST.clockwise());
        });
        Harness.check("opposite", () -> {
            Harness.expect("NORTH.opposite()", Direction.SOUTH, Direction.NORTH.opposite());
            Harness.expect("EAST.opposite()", Direction.WEST, Direction.EAST.opposite());
        });
        Harness.check("from a step", () -> {
            Harness.expect("fromStep(0, 1)", Direction.SOUTH, Direction.fromStep(0, 1));
            Harness.expect("fromStep(-1, 0)", Direction.WEST, Direction.fromStep(-1, 0));
            Harness.expect("fromStep(1, 1)", null, Direction.fromStep(1, 1));
        });
        Harness.finish();
    }
}
