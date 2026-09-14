import com.formdev.flatlaf.FlatDarkLaf;
import javax.swing.*;
import javax.swing.border.AbstractBorder;
import java.awt.*;
import java.awt.geom.Line2D;

/** Same rendering stack as NilwareExecutor: FlatLaf + Swing + Java2D. */
final class Theme {
    private Theme() {}
    static void configureRendering() {
        // Match NilwareExecutor's 2x default for the primary 4K display.
        // Must be configured before Swing initializes the graphics toolkit.
        String scale = System.getenv("POINTBRIDGE_SCALE");
        System.setProperty("sun.java2d.uiScale", "2");
        if (scale != null && !scale.isBlank()) {
            try {
                double value = Double.parseDouble(scale);
                if (!Double.isFinite(value) || value < .5 || value > 4) throw new NumberFormatException();
                System.setProperty("sun.java2d.uiScale", scale);
            } catch (NumberFormatException e) {
                System.err.println("POINTBRIDGE_SCALE must be between 0.5 and 4; using 2x scaling.");
            }
        }
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");
    }
    private static boolean installed;

    static void install() {
        if (installed) return;
        installed = true;
        if (!FlatDarkLaf.setup()) throw new IllegalStateException("Could not initialize FlatLaf.");
        UIManager.put("Component.arc", 8);
        UIManager.put("Button.arc", 8);
        UIManager.put("TextComponent.arc", 6);
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("ScrollBar.thumbArc", 8);
        UIManager.put("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2));
        UIManager.put("Panel.background", new Color(0x151515));
        UIManager.put("TextArea.background", new Color(0x101010));
        UIManager.put("TextField.background", new Color(0x1c1c1c));
        UIManager.put("Tree.background", new Color(0x151515));
        UIManager.put("Component.borderColor", new Color(0x383838));
        UIManager.put("defaultFont", new Font(Font.SANS_SERIF, Font.PLAIN, 13));
    }
    /** Paint dividers at one device pixel, independent of logical UI scaling. */
    static AbstractBorder bottomDivider() {
        return new AbstractBorder() {
            @Override public Insets getBorderInsets(Component c) { return new Insets(0, 0, 1, 0); }
            @Override public Insets getBorderInsets(Component c, Insets i) { i.set(0, 0, 1, 0); return i; }
            @Override public void paintBorder(Component c, Graphics original, int x, int y, int w, int h) {
                Graphics2D g = (Graphics2D) original.create();
                try {
                    double pixel = 1 / Math.max(.01, Math.abs(g.getTransform().getScaleY()));
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(new Color(0x383838));
                    g.setStroke(new BasicStroke((float) pixel));
                    g.draw(new Line2D.Double(x, y + h - pixel / 2, x + w, y + h - pixel / 2));
                } finally { g.dispose(); }
            }
        };
    }
}
