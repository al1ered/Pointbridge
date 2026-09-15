import java.util.List;

public class Main {
    static double area(Shape shape) {
        return switch (shape) {
            case Shape.Circle(double r) -> Math.PI * r * r;
            case Shape.Rect(double w, double h) -> w * h;
            case Shape.Triangle(double b, double h) -> b * h / 2;
        };
    }

    static double totalArea(List<Shape> shapes) {
        double total = 0;
        for (Shape s : shapes) total += area(s);
        return total;
    }
}
