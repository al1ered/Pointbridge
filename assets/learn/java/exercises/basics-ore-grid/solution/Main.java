public class Main {
    static int countBlocks(char[][] grid, char block) {
        int count = 0;
        for (int y = 0; y < grid.length; y++) {
            for (int x = 0; x < grid[y].length; x++) {
                if (grid[y][x] == block) count++;
            }
        }
        return count;
    }

    public static void main(String[] args) {
        char[][] grid = {
            {'s', 's', 'd'},
            {'s', 'd'},
            {'d', 's', 's', 's'}
        };
        System.out.println(countBlocks(grid, 'd'));
    }
}
