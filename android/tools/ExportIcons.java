import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Regenerates the app's icon resources from the desktop assets: lucide SVGs (assets/icons/ui plus the
 * phone-only ones in android/tools/icons) become stroke vector drawables, provider logos are rendered
 * with the desktop's own SVG rasterizer, and the glyph of desctopicon.png (the app icon, white on a black plate)
 * becomes the adaptive launcher foreground and the in-app logo.
 *
 * <p>Run from the repository root with {@code android/tools/export-icons.sh}.
 */
public final class ExportIcons {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : ".");
        Path res = root.resolve("android/app/src/main/res");
        Path drawable = Files.createDirectories(res.resolve("drawable"));
        Path nodpi = Files.createDirectories(res.resolve("drawable-nodpi"));

        int vectors = 0;
        for (Path dir : List.of(root.resolve("assets/icons/ui"), root.resolve("android/tools/icons"))) {
            if (!Files.isDirectory(dir)) continue;
            try (var files = Files.list(dir)) {
                for (Path svg : files.filter(f -> f.toString().endsWith(".svg")).sorted().toList()) {
                    String name = "ic_" + svg.getFileName().toString().replace(".svg", "").replace('-', '_');
                    Files.writeString(drawable.resolve(name + ".xml"), vector(svg));
                    vectors++;
                }
            }
        }

        int providers = 0;
        try (var files = Files.list(root.resolve("assets/icons/providers"))) {
            for (Path svg : files.filter(f -> f.toString().endsWith(".svg")).sorted().toList()) {
                String name = svg.getFileName().toString().replace(".svg", "");
                BufferedImage image = Svg.load(svg).render(192, 192, 0xffffffff);
                ImageIO.write(image, "png", nodpi.resolve("provider_" + name + ".png").toFile());
                providers++;
            }
        }

        BufferedImage glyph = glyph(ImageIO.read(root.resolve("desctopicon.png").toFile()));
        ImageIO.write(centered(glyph, 432, 208), "png", nodpi.resolve("ic_launcher_foreground.png").toFile());
        ImageIO.write(centered(glyph, 256, 256), "png", nodpi.resolve("logo.png").toFile());
        // The desktop's copies: the launcher icon as drawn, and the rail's logo (the glyph alone, tinted at runtime).
        Files.copy(root.resolve("desctopicon.png"), root.resolve("packaging/pointbridge.png"), StandardCopyOption.REPLACE_EXISTING);
        ImageIO.write(centered(glyph, 100, 100), "png", root.resolve("logo.png").toFile());
        System.out.println("Exported " + vectors + " vector icons, " + providers + " provider logos and the launcher icon.");
    }

    /**
     * The white glyph of an icon drawn on a dark plate, cut out: brightness becomes alpha, so the soft glow keeps
     * its gradient and the plate disappears. Cropped to the glyph's bounds.
     */
    private static final int PLATE_FLOOR = 8;

    static BufferedImage glyph(BufferedImage icon) {
        int w = icon.getWidth(), h = icon.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int c = icon.getRGB(x, y);
                int bright = Math.max((c >> 16) & 255, Math.max((c >> 8) & 255, c & 255));
                int alpha = ((c >>> 24) * bright + 127) / 255;
                // The plate isn't pure black everywhere (a faint inner shade): drop that floor so no ghost square shows.
                alpha = Math.max(0, alpha - PLATE_FLOOR) * 255 / (255 - PLATE_FLOOR);
                out.setRGB(x, y, alpha << 24 | 0xffffff);
                if (alpha > 8) { minX = Math.min(minX, x); minY = Math.min(minY, y); maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); }
            }
        return maxX < 0 ? out : out.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    /** The image scaled so its longer side is {@code inner} pixels, in the middle of a transparent {@code size} square. */
    private static BufferedImage centered(BufferedImage logo, int size, int inner) {
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        // Two bicubic steps keep the soft gradient smooth when enlarging a 100 px source.
        BufferedImage mid = new BufferedImage(logo.getWidth() * 2, logo.getHeight() * 2, BufferedImage.TYPE_INT_ARGB);
        var gm = mid.createGraphics();
        gm.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        gm.drawImage(logo, 0, 0, mid.getWidth(), mid.getHeight(), null);
        gm.dispose();
        float scale = inner / (float) Math.max(logo.getWidth(), logo.getHeight());
        int dw = Math.round(logo.getWidth() * scale), dh = Math.round(logo.getHeight() * scale);
        g.drawImage(mid, (size - dw) / 2, (size - dh) / 2, dw, dh, null);
        g.dispose();
        return out;
    }

    // ── Lucide SVG to VectorDrawable ──────────────────────────────────────

    private static String vector(Path svg) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Element root = factory.newDocumentBuilder().parse(svg.toFile()).getDocumentElement();
        double stroke = number(root.getAttribute("stroke-width"), 2);
        StringBuilder out = new StringBuilder();
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        out.append("<!-- Generated from ").append(svg.getFileName()).append(" (lucide, ISC) by android/tools/ExportIcons.java -->\n");
        out.append("<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"\n");
        out.append("    android:width=\"24dp\" android:height=\"24dp\" android:viewportWidth=\"24\" android:viewportHeight=\"24\">\n");
        List<String> paths = new ArrayList<>();
        collect(root, paths);
        for (String d : paths) {
            out.append("    <path android:pathData=\"").append(d).append("\"\n");
            out.append("        android:strokeColor=\"#FFFFFFFF\" android:strokeWidth=\"").append(fmt(stroke)).append("\"\n");
            out.append("        android:strokeLineCap=\"round\" android:strokeLineJoin=\"round\" android:fillColor=\"#00000000\" />\n");
        }
        return out.append("</vector>\n").toString();
    }

    private static void collect(Element e, List<String> paths) throws IOException {
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element c)) continue;
            String d = switch (c.getLocalName() == null ? c.getTagName() : c.getLocalName()) {
                case "path" -> c.getAttribute("d");
                case "circle" -> ellipse(n(c, "cx"), n(c, "cy"), n(c, "r"), n(c, "r"));
                case "ellipse" -> ellipse(n(c, "cx"), n(c, "cy"), n(c, "rx"), n(c, "ry"));
                case "rect" -> rect(n(c, "x"), n(c, "y"), n(c, "width"), n(c, "height"), c.hasAttribute("rx") ? n(c, "rx") : n(c, "ry"), c.hasAttribute("ry") ? n(c, "ry") : n(c, "rx"));
                case "line" -> "M" + fmt(n(c, "x1")) + "," + fmt(n(c, "y1")) + " L" + fmt(n(c, "x2")) + "," + fmt(n(c, "y2"));
                case "polyline" -> poly(c.getAttribute("points"), false);
                case "polygon" -> poly(c.getAttribute("points"), true);
                case "g" -> { collect(c, paths); yield null; }
                case "title", "desc" -> null;
                default -> throw new IOException("Unsupported SVG element <" + c.getTagName() + ">");
            };
            if (d != null && !d.isBlank()) paths.add(d.strip());
        }
    }

    private static String ellipse(double cx, double cy, double rx, double ry) {
        return "M" + fmt(cx - rx) + "," + fmt(cy) + " a" + fmt(rx) + "," + fmt(ry) + " 0 1,0 " + fmt(rx * 2) + ",0"
                + " a" + fmt(rx) + "," + fmt(ry) + " 0 1,0 " + fmt(-rx * 2) + ",0 Z";
    }

    private static String rect(double x, double y, double w, double h, double rx, double ry) {
        rx = Math.min(Math.max(0, rx), w / 2);
        ry = Math.min(Math.max(0, ry), h / 2);
        if (rx == 0 || ry == 0) return "M" + fmt(x) + "," + fmt(y) + " h" + fmt(w) + " v" + fmt(h) + " h" + fmt(-w) + " Z";
        return "M" + fmt(x + rx) + "," + fmt(y) + " h" + fmt(w - 2 * rx)
                + " a" + fmt(rx) + "," + fmt(ry) + " 0 0,1 " + fmt(rx) + "," + fmt(ry) + " v" + fmt(h - 2 * ry)
                + " a" + fmt(rx) + "," + fmt(ry) + " 0 0,1 " + fmt(-rx) + "," + fmt(ry) + " h" + fmt(-(w - 2 * rx))
                + " a" + fmt(rx) + "," + fmt(ry) + " 0 0,1 " + fmt(-rx) + "," + fmt(-ry) + " v" + fmt(-(h - 2 * ry))
                + " a" + fmt(rx) + "," + fmt(ry) + " 0 0,1 " + fmt(rx) + "," + fmt(-ry) + " Z";
    }

    private static String poly(String points, boolean close) {
        double[] v = Svg.parseNumbers(points);
        StringBuilder d = new StringBuilder();
        for (int i = 0; i + 1 < v.length; i += 2) d.append(i == 0 ? "M" : " L").append(fmt(v[i])).append(',').append(fmt(v[i + 1]));
        return close ? d.append(" Z").toString() : d.toString();
    }

    private static double n(Element e, String name) { return number(e.getAttribute(name), 0); }

    private static double number(String s, double fallback) {
        try { return s == null || s.isBlank() ? fallback : Double.parseDouble(s.strip()); } catch (NumberFormatException ex) { return fallback; }
    }

    private static String fmt(double v) {
        String s = String.format(Locale.ROOT, "%.3f", v);
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }
}
