public class Particles {
    private final float[] x, y, vx, vy, life;
    private int count;

    Particles(int capacity) {
        x = new float[capacity];
        y = new float[capacity];
        vx = new float[capacity];
        vy = new float[capacity];
        life = new float[capacity];
    }

    boolean spawn(float px, float py, float pvx, float pvy, float plife) {
        if (count == x.length) return false;
        x[count] = px;
        y[count] = py;
        vx[count] = pvx;
        vy[count] = pvy;
        life[count] = plife;
        count++;
        return true;
    }

    void update(float dt) {
        for (int i = 0; i < count; ) {
            life[i] -= dt;
            if (life[i] <= 0) {
                int last = --count;
                x[i] = x[last];
                y[i] = y[last];
                vx[i] = vx[last];
                vy[i] = vy[last];
                life[i] = life[last];
                continue;
            }
            x[i] += vx[i] * dt;
            y[i] += vy[i] * dt;
            i++;
        }
    }

    int count() {
        return count;
    }

    float x(int index) {
        return x[index];
    }

    float y(int index) {
        return y[index];
    }
}
