public class Check {
    public static void main(String[] args) {
        Harness.check("constructor stores values", () -> {
            Vec3 v = new Vec3(1.5, -2, 64);
            Harness.expectNear("new Vec3(1.5, -2, 64).x", 1.5, v.x, 1e-9);
            Harness.expectNear("new Vec3(1.5, -2, 64).y", -2, v.y, 1e-9);
            Harness.expectNear("new Vec3(1.5, -2, 64).z", 64, v.z, 1e-9);
        });
        Harness.check("length", () -> {
            Harness.expectNear("new Vec3(2, 3, 6).length()", 7, new Vec3(2, 3, 6).length(), 1e-9);
            Harness.expectNear("new Vec3(0, 0, 0).length()", 0, new Vec3(0, 0, 0).length(), 1e-9);
        });
        Harness.check("add returns a new vector", () -> {
            Vec3 a = new Vec3(1, 2, 3), b = new Vec3(10, 20, 30);
            Vec3 sum = a.add(b);
            Harness.expectTrue("add should return a new Vec3, not one of the originals", sum != a && sum != b);
            Harness.expectNear("sum.x", 11, sum.x, 1e-9);
            Harness.expectNear("sum.y", 22, sum.y, 1e-9);
            Harness.expectNear("sum.z", 33, sum.z, 1e-9);
            Harness.expectNear("a.x after add", 1, a.x, 1e-9);
        });
        Harness.check("scale returns a new vector", () -> {
            Vec3 a = new Vec3(1, -2, 0.5);
            Vec3 s = a.scale(4);
            Harness.expectTrue("scale should return a new Vec3", s != a);
            Harness.expectNear("scaled.x", 4, s.x, 1e-9);
            Harness.expectNear("scaled.y", -8, s.y, 1e-9);
            Harness.expectNear("scaled.z", 2, s.z, 1e-9);
            Harness.expectNear("a.y after scale", -2, a.y, 1e-9);
        });
        Harness.finish();
    }
}
