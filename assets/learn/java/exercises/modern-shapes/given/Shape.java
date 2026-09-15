public sealed interface Shape permits Shape.Circle, Shape.Rect, Shape.Triangle {
    record Circle(double radius) implements Shape {}

    record Rect(double width, double height) implements Shape {}

    record Triangle(double base, double height) implements Shape {}
}
