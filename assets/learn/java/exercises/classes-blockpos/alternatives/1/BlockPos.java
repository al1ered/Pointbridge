public class BlockPos {
    final int x, y, z;

    BlockPos(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public boolean equals(Object o) {
        return o != null && o.getClass() == BlockPos.class && ((BlockPos) o).x == x && ((BlockPos) o).y == y && ((BlockPos) o).z == z;
    }

    @Override
    public int hashCode() {
        return 31 * (31 * x + y) + z;
    }

    @Override
    public String toString() {
        return String.format("BlockPos(%d, %d, %d)", x, y, z);
    }
}
