public class Color {
    static final Color BLACK = rgb(0, 0, 0);
    static final Color WHITE = rgb(255, 255, 255);

    private final int r, g, b;

    private Color(int r, int g, int b) {
        this.r = r;
        this.g = g;
        this.b = b;
    }

    static Color rgb(int r, int g, int b) {
        return new Color(part(r), part(g), part(b));
    }

    private static int part(int value) {
        if (value < 0 || value > 255) throw new IllegalArgumentException("colour parts are 0..255: " + value);
        return value;
    }

    static Color fromHex(String hex) {
        if (hex == null || hex.length() != 7 || hex.charAt(0) != '#') throw new IllegalArgumentException("expected #RRGGBB: " + hex);
        try {
            int packed = Integer.parseInt(hex.substring(1), 16);
            if (hex.charAt(1) == '+' || hex.charAt(1) == '-') throw new NumberFormatException();
            return new Color((packed >> 16) & 0xFF, (packed >> 8) & 0xFF, packed & 0xFF);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("expected #RRGGBB: " + hex, e);
        }
    }

    int red() {
        return r;
    }

    int green() {
        return g;
    }

    int blue() {
        return b;
    }

    String toHex() {
        return "#%02X%02X%02X".formatted(r, g, b);
    }
}
