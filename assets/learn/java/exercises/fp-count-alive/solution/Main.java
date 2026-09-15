public class Main {
    static int countAlive(int[] health) {
        int count = 0;
        for (int h : health) {
            if (h > 0) count++;
        }
        return count;
    }
}
