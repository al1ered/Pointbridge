public record Pos(int x, int z) {
    Pos north() {
        return new Pos(x, z - 1);
    }
}
