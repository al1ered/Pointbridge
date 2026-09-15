public class Main {
    static void move(double[] x, double[] vx, double dt) {
        for (int i = 0; i < x.length; i++) x[i] += vx[i] * dt;
    }
}
