public class Point {
    int x;
    int z;

    Point(int x, int z) {
        this.x = x;
        this.z = z;
    }

    int manhattan() {
        return Math.abs(x) + Math.abs(z);
    }
}
