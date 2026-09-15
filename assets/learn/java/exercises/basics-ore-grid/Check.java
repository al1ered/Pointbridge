public class Check {
    public static void main(String[] args) {
        Harness.check("counts matches", () -> {
            char[][] grid = {{'s', 'd', 's'}, {'d', 'd', 's'}};
            Harness.expect("countBlocks(2x3 grid with 3 'd')", 3, Main.countBlocks(grid, 'd'));
            Harness.expect("countBlocks(2x3 grid with 3 's')", 3, Main.countBlocks(grid, 's'));
        });
        Harness.check("jagged rows", () -> {
            char[][] grid = {{'s', 's', 'd'}, {'s', 'd'}, {'d', 's', 's', 's', 'd'}, {}};
            Harness.expect("countBlocks(jagged grid, 'd')", 4, Main.countBlocks(grid, 'd'));
        });
        Harness.check("nothing found", () -> {
            Harness.expect("countBlocks({{'s'}}, 'd')", 0, Main.countBlocks(new char[][]{{'s'}}, 'd'));
            Harness.expect("countBlocks(empty grid, 'd')", 0, Main.countBlocks(new char[0][], 'd'));
        });
        Harness.finish();
    }
}
