public class Main {
    static int countBlocks(char[][] grid, char block) {
        int count = 0;
        for (char[] row : grid) {
            for (char cell : row) {
                if (cell == block) count++;
            }
        }
        return count;
    }

    public static void main(String[] args) {
    }
}
