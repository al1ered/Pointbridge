import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Check {
    static List<String> numbers(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("-?\\d+(\\.\\d+)?").matcher(text == null ? "" : text);
        while (m.find()) out.add(m.group());
        return out;
    }

    static void values(double x, double y, double z, double ex, double ey, double ez) {
        String text = Main.formatCoords(x, y, z);
        List<String> found = numbers(text);
        String what = "the numbers in formatCoords(" + x + ", " + y + ", " + z + ") = " + Harness.show(text);
        Harness.expect("how many numbers are in " + Harness.show(text), 3, found.size());
        Harness.expectNear(what + " (x)", ex, Double.parseDouble(found.get(0)), 1e-9);
        Harness.expectNear(what + " (y)", ey, Double.parseDouble(found.get(1)), 1e-9);
        Harness.expectNear(what + " (z)", ez, Double.parseDouble(found.get(2)), 1e-9);
    }

    public static void main(String[] args) {
        Harness.check("values and rounding", () -> {
            values(12.5, 64, 3, 12.5, 64, 3);
            values(1.26, 70.04, 0.96, 1.3, 70.0, 1.0);
            values(-3.2, -60, -0.44, -3.2, -60, -0.4);
        });
        Harness.check("one decimal each", () -> {
            String text = Main.formatCoords(12.5, 64, -3);
            List<String> found = numbers(text);
            Harness.expect("how many numbers are in " + Harness.show(text), 3, found.size());
            for (String n : found) Harness.expectTrue(Harness.show(n) + " in " + Harness.show(text) + " should have exactly one digit after the dot", n.matches("-?\\d+\\.\\d"));
        });
        Harness.check("exact layout", () -> Harness.expect("formatCoords(12.5, 64, 3)", "X: 12.5 Y: 64.0 Z: 3.0", Main.formatCoords(12.5, 64, 3).strip()));
        Harness.finish();
    }
}
