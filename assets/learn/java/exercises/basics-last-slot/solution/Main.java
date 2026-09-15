public class Main {
    static int slotCount(int[] slots) {
        return slots.length;
    }

    static int lastSlot(int[] slots) {
        return slots[slots.length - 1];
    }

    public static void main(String[] args) {
        int[] hotbar = {64, 12, 0, 3};
        System.out.println(slotCount(hotbar) + " slots, last holds " + lastSlot(hotbar));
    }
}
