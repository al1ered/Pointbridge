sealed interface Hit permits Melee, Arrow {}

record Melee(int strength) implements Hit {}

record Arrow(double speed) implements Hit {}

public class Main {
    static int damage(Hit hit) {
        return switch (hit) {
            case Melee m -> m.strength();
            case Arrow a -> (int) Math.round(a.speed() * 2);
        };
    }
}
