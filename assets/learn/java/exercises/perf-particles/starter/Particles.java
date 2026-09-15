import java.util.ArrayList;
import java.util.List;

public class Particles {
    private record Particle(float x, float y, float vx, float vy, float life) {}

    private final int capacity;
    private List<Particle> particles = new ArrayList<>();

    Particles(int capacity) {
        this.capacity = capacity;
    }

    boolean spawn(float x, float y, float vx, float vy, float life) {
        if (particles.size() >= capacity) return false;
        particles.add(new Particle(x, y, vx, vy, life));
        return true;
    }

    void update(float dt) {
        // TODO: correct, but allocates a new list and new particles every frame
        List<Particle> next = new ArrayList<>();
        for (Particle p : particles) {
            float life = p.life() - dt;
            if (life > 0) next.add(new Particle(p.x() + p.vx() * dt, p.y() + p.vy() * dt, p.vx(), p.vy(), life));
        }
        particles = next;
    }

    int count() {
        return particles.size();
    }

    float x(int index) {
        return particles.get(index).x();
    }

    float y(int index) {
        return particles.get(index).y();
    }
}
