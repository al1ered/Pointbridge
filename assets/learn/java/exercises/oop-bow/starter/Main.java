interface Weapon {
    int damage();
}

class Bow implements Weapon {
    private final int power;

    Bow(int power) {
        this.power = power;
    }

    @Override
    public int damage() {
        // TODO
        return 0;
    }
}

public class Main {
    public static void main(String[] args) {
        Weapon weapon = new Bow(3);
        System.out.println(weapon.damage());
    }
}
