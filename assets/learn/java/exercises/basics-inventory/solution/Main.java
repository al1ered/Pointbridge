public class Main {
    static int totalItems(int[] slots) {
        int total = 0;
        for (int count : slots) total += count;
        return total;
    }

    static int firstEmptySlot(int[] slots) {
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] == 0) return i;
        }
        return -1;
    }

    public static void main(String[] args) {
        int[] slots = {64, 12, 0, 3};
        System.out.println(totalItems(slots) + " items, first empty slot " + firstEmptySlot(slots));
    }
}
