import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("circle", () -> Harness.expectNear("area(new Circle(3))", Math.PI * 9, Main.area(new Shape.Circle(3)), 1e-9));
        Harness.check("rect", () -> Harness.expectNear("area(new Rect(2, 7))", 14, Main.area(new Shape.Rect(2, 7)), 1e-9));
        Harness.check("triangle", () -> Harness.expectNear("area(new Triangle(4, 5))", 10, Main.area(new Shape.Triangle(4, 5)), 1e-9));
        Harness.check("total", () -> {
            List<Shape> shapes = List.of(new Shape.Rect(1, 1), new Shape.Triangle(2, 2), new Shape.Circle(1));
            Harness.expectNear("totalArea(rect 1x1, triangle 2x2, circle r=1)", 3 + Math.PI, Main.totalArea(shapes), 1e-9);
        });
        Harness.finish();
    }
}
