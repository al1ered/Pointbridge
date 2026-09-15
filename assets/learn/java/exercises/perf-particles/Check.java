import java.util.HashSet;
import java.util.Set;

public class Check {
    public static void main(String[] args) {
        Harness.check("spawn and read", () -> {
            Particles p = new Particles(4);
            Harness.expect("spawn(...)", true, p.spawn(1, 2, 0, 0, 5));
            Harness.expect("count()", 1, p.count());
            Harness.expectNear("x(0)", 1, p.x(0), 1e-6);
            Harness.expectNear("y(0)", 2, p.y(0), 1e-6);
        });
        Harness.check("capacity limit", () -> {
            Particles p = new Particles(2);
            p.spawn(0, 0, 0, 0, 1);
            p.spawn(0, 0, 0, 0, 1);
            Harness.expect("spawn(...) when full", false, p.spawn(0, 0, 0, 0, 1));
            Harness.expect("count() after a failed spawn", 2, p.count());
        });
        Harness.check("movement", () -> {
            Particles p = new Particles(4);
            p.spawn(10, 20, 2, -4, 5);
            p.update(0.5f);
            Harness.expectNear("x(0) after update(0.5)", 11, p.x(0), 1e-5);
            Harness.expectNear("y(0) after update(0.5)", 18, p.y(0), 1e-5);
        });
        Harness.check("removal", () -> {
            Particles p = new Particles(8);
            p.spawn(1, 0, 0, 0, 0.2f);
            p.spawn(2, 0, 0, 0, 5);
            p.spawn(3, 0, 0, 0, 0.1f);
            p.spawn(4, 0, 0, 0, 5);
            p.update(0.3f);
            Harness.expect("count() after two particles die", 2, p.count());
            Set<Float> xs = new HashSet<>();
            for (int i = 0; i < p.count(); i++) xs.add(p.x(i));
            Harness.expect("x values of the survivors", Set.of(2f, 4f), xs);
        });
        Harness.check("no allocation", () -> {
            Particles p = new Particles(2000);
            for (int i = 0; i < 2000; i++) p.spawn(i, i, 1, 1, 1e9f);
            for (int i = 0; i < 2000; i++) p.update(0.001f);
            long bytes = Harness.allocated(() -> {
                for (int i = 0; i < 5000; i++) p.update(0.001f);
            });
            Harness.expect("count() after updates", 2000, p.count());
            Harness.expectTrue("5,000 updates of 2,000 particles allocated " + bytes + " bytes; arrays updated in place allocate nothing", bytes >= 0 && bytes < 100_000);
        });
        Harness.finish();
    }
}
