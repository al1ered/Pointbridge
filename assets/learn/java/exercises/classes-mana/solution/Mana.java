public class Mana {
    private int current;

    Mana(int start) {
        current = start;
    }

    int current() {
        return current;
    }

    boolean spend(int amount) {
        if (amount > current) return false;
        current -= amount;
        return true;
    }
}
