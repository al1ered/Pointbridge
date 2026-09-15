sealed interface Hit permits Melee, Arrow {}

record Melee(int strength) implements Hit {}

record Arrow(double speed) implements Hit {}

public class Main {
    static int damage(Hit hit) {
        // TODO
        return 0;
    }
}
