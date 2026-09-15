import java.util.ArrayList;
import java.util.List;

public class Check {
    static double area(Object o) {
        if (!(o instanceof Shape s)) throw new Harness.Failure(o.getClass().getSimpleName() + " should implement Shape");
        return s.area();
    }

    public static void main(String[] args) {
        Harness.check("circle area", () -> Harness.expectNear("new Circle(2).area()", Math.PI * 4, area(new Circle(2)), 1e-9));
        Harness.check("rect area", () -> Harness.expectNear("new Rect(3, 4.5).area()", 13.5, area(new Rect(3, 4.5)), 1e-9));
        Harness.check("total area", () -> {
            List<Shape> shapes = new ArrayList<>();
            Object c = new Circle(1), r = new Rect(2, 5);
            if (!(c instanceof Shape cs) || !(r instanceof Shape rs)) throw new Harness.Failure("Circle and Rect should implement Shape");
            shapes.add(cs);
            shapes.add(rs);
            Harness.expectNear("totalArea(circle r=1, rect 2x5)", Math.PI + 10, Main.totalArea(shapes), 1e-9);
            Harness.expectNear("totalArea(empty list)", 0, Main.totalArea(List.of()), 1e-9);
        });
        Harness.finish();
    }
}
