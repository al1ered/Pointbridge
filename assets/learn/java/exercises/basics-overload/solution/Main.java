public class Main {
    static int damage(int base) {
        return base;
    }

    static int damage(int base, int bonus) {
        return base + bonus;
    }

    public static void main(String[] args) {
        System.out.println(damage(5) + " and " + damage(5, 2));
    }
}
