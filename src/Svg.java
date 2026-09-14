import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.MultipleGradientPaint;
import java.awt.Paint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Small, dependency-free SVG renderer on Java2D, sized for icon sets and brand marks.
 *
 * Supported: svg/g/a/switch/use/symbol, path (full grammar incl. arcs), rect, circle, ellipse, line,
 * polyline, polygon, transforms, inherited presentation attributes and style="" declarations, colours,
 * linear/radial gradients (href inheritance), clipPath, luminance masks, opacity (offscreen layers),
 * stroke dashes. Ignored: text, image, pattern, marker, filter, CSS &lt;style&gt; sheets, foreignObject.
 */
final class Svg {
    private static final String SVG_NS = "http://www.w3.org/2000/svg";
    private static final String XLINK_NS = "http://www.w3.org/1999/xlink";
    private static final int MAX_DEPTH = 48;
    /** Cubic Bézier constant for quarter circles. */
    private static final double KAPPA = 0.5522847498307936;

    private static final Set<String> SHAPES = Set.of("path", "rect", "circle", "ellipse", "line", "polyline", "polygon");
    private static final Set<String> CONTAINERS = Set.of("svg", "g", "a", "switch");
    private static final Set<String> PROPERTIES = Set.of(
            "fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit",
            "stroke-dasharray", "stroke-dashoffset", "fill-rule", "clip-rule", "opacity", "fill-opacity",
            "stroke-opacity", "color", "display", "visibility", "stop-color", "stop-opacity", "clip-path", "mask");

    /** A resolved gradient stop: offset in [0,1] and straight-alpha ARGB. */
    record Stop(float offset, int argb) {}

    private final Element root;
    private final Map<String, Element> ids = new HashMap<>();
    private final double vbX, vbY, vbW, vbH;

    private Svg(Element root) {
        this.root = root;
        index(root);
        double[] vb = parseNumbers(root.getAttribute("viewBox"));
        if (vb.length == 4 && vb[2] > 0 && vb[3] > 0) {
            vbX = vb[0]; vbY = vb[1]; vbW = vb[2]; vbH = vb[3];
        } else {
            vbX = 0; vbY = 0;
            double w = absoluteLength(root.getAttribute("width"), 300);
            double h = absoluteLength(root.getAttribute("height"), 150);
            vbW = w > 0 ? w : 300;
            vbH = h > 0 ? h : 150;
        }
    }

    static Svg load(Path file) throws IOException {
        return parse(new InputSource(new ByteArrayInputStream(Files.readAllBytes(file))));
    }

    static Svg parse(String xml) throws IOException {
        return parse(new InputSource(new StringReader(xml)));
    }

    float viewWidth() { return (float) vbW; }

    float viewHeight() { return (float) vbH; }

    /**
     * Rasterize into a w×h ARGB image (TYPE_INT_ARGB, straight alpha), preserving aspect ratio centred
     * ("xMidYMid meet"). currentColor resolves to argb.
     */
    BufferedImage render(int w, int h, int currentColorArgb) { return render(w, h, currentColorArgb, 0, 0, w, h); }

    /**
     * Renders the image into a {@code w}×{@code h} box (fractional sizes allowed) moved {@code dx},{@code dy} pixels on a
     * {@code canvasW}×{@code canvasH} canvas, so a raster can be made at any sub-pixel size and phase.
     */
    BufferedImage render(double w, double h, int currentColorArgb, double dx, double dy, int canvasW, int canvasH) {
        if (!(w > 0 && h > 0) || canvasW <= 0 || canvasH <= 0) throw new IllegalArgumentException("Bad render size " + w + "x" + h);
        BufferedImage image = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            hints(g);
            double s = Math.min(w / vbW, h / vbH);
            AffineTransform base = new AffineTransform();
            base.translate((w - vbW * s) / 2 + dx, (h - vbH * s) / 2 + dy);
            base.scale(s, s);
            base.translate(-vbX, -vbY);
            g.setTransform(base);
            g.clip(new Rectangle2D.Double(vbX, vbY, vbW, vbH)); // root viewport overflow is hidden
            new Renderer((int) Math.ceil(w), (int) Math.ceil(h), currentColorArgb).render(root, g, base, initialStyle(currentColorArgb), 0);
        } finally {
            g.dispose();
        }
        return image;
    }

    /** Resolved stops of the gradient with the given id (following href), or empty. */
    List<Stop> stops(String id, int currentColorArgb) {
        Element e = ids.get(id);
        if (e == null || !isGradient(e)) return List.of();
        return new Renderer(1, 1, currentColorArgb).stops(hrefChain(e));
    }

    // ------------------------------------------------------------------ parsing

    private static Svg parse(InputSource source) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setValidating(false);
            f.setXIncludeAware(false);
            // No external DTDs or entities; secure processing caps internal entity expansion.
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            feature(f, "http://xml.org/sax/features/external-general-entities", false);
            feature(f, "http://xml.org/sax/features/external-parameter-entities", false);
            feature(f, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            attribute(f, XMLConstants.ACCESS_EXTERNAL_DTD, "");
            attribute(f, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder b = f.newDocumentBuilder();
            b.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            b.setErrorHandler(new ErrorHandler() {
                public void warning(SAXParseException e) {}
                public void error(SAXParseException e) throws SAXException { throw e; }
                public void fatalError(SAXParseException e) throws SAXException { throw e; }
            });
            Element root = b.parse(source).getDocumentElement();
            if (!"svg".equals(localName(root))) throw new IOException("Not an SVG document: <" + root.getTagName() + ">");
            return new Svg(root);
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Invalid SVG: " + e.getMessage(), e);
        }
    }

    private static void feature(DocumentBuilderFactory f, String name, boolean value) {
        try { f.setFeature(name, value); } catch (ParserConfigurationException ignored) {}
    }

    private static void attribute(DocumentBuilderFactory f, String name, String value) {
        try { f.setAttribute(name, value); } catch (IllegalArgumentException ignored) {}
    }

    private void index(Element e) {
        String id = e.getAttribute("id").trim();
        if (!id.isEmpty()) ids.putIfAbsent(id, e);
        for (Element child : children(e)) index(child);
    }

    /** Local name of an SVG (or un-namespaced) element; null for foreign namespaces. */
    private static String localName(Node n) {
        String ns = n.getNamespaceURI();
        if (ns != null && !ns.equals(SVG_NS)) return null;
        return n.getLocalName() != null ? n.getLocalName() : n.getNodeName();
    }

    private static List<Element> children(Element e) {
        List<Element> out = new ArrayList<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) out.add(child);
        }
        return out;
    }

    private static String attr(Element e, String name) {
        String v = e.getAttribute(name).trim();
        return v.isEmpty() ? null : v;
    }

    private static String hrefId(Element e) {
        String v = e.getAttributeNS(XLINK_NS, "href").trim();
        if (v.isEmpty()) v = e.getAttribute("href").trim();
        return v.startsWith("#") ? v.substring(1) : null;
    }

    /** Presentation attributes overridden by style="" declarations. */
    private static Map<String, String> properties(Element e) {
        Map<String, String> p = new HashMap<>();
        NamedNodeMap attrs = e.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node a = attrs.item(i);
            String name = a.getLocalName() != null ? a.getLocalName() : a.getNodeName();
            if (a.getNamespaceURI() == null && PROPERTIES.contains(name)) p.put(name, a.getNodeValue().trim());
        }
        for (String decl : e.getAttribute("style").split(";")) {
            int colon = decl.indexOf(':');
            if (colon <= 0) continue;
            String name = decl.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = decl.substring(colon + 1).trim();
            if (value.toLowerCase(Locale.ROOT).endsWith("!important")) value = value.substring(0, value.length() - 10).trim();
            if (PROPERTIES.contains(name)) p.put(name, value);
        }
        return p;
    }

    // ------------------------------------------------------------------ numbers, lengths, transforms

    /** Tokenizer for SVG number lists: handles "1.5.5", "-1-2", exponents and comma/space separators. */
    private static final class Lexer {
        final String s;
        int pos;

        Lexer(String s) { this.s = s; }

        void skipSpace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ',' || Character.isWhitespace(c)) pos++; else break;
            }
        }

        boolean atEnd() { skipSpace(); return pos >= s.length(); }

        boolean startsNumber() {
            skipSpace();
            if (pos >= s.length()) return false;
            char c = s.charAt(pos);
            return (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+';
        }

        double number() {
            skipSpace();
            int start = pos, digits = 0;
            if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
            while (pos < s.length() && isDigit(s.charAt(pos))) { pos++; digits++; }
            if (pos < s.length() && s.charAt(pos) == '.') {
                pos++;
                while (pos < s.length() && isDigit(s.charAt(pos))) { pos++; digits++; }
            }
            if (digits == 0) {
                pos = start;
                throw new IllegalStateException("Number expected at " + start + " in \"" + s + "\"");
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                int mark = pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (pos < s.length() && isDigit(s.charAt(pos))) {
                    while (pos < s.length() && isDigit(s.charAt(pos))) pos++;
                } else {
                    pos = mark; // "e" not followed by digits is not an exponent (e.g. "1em")
                }
            }
            return Double.parseDouble(s.substring(start, pos));
        }

        /** Arc flags are single characters and may be packed against the next number ("0 01.5"). */
        boolean flag() {
            skipSpace();
            if (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == '0' || c == '1') { pos++; return c == '1'; }
            }
            throw new IllegalStateException("Flag expected at " + pos + " in \"" + s + "\"");
        }

        private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    }

    /** All leading numbers in a list such as "1.5.5 -1-2,3e2". Stops at the first non-number. */
    static double[] parseNumbers(String s) {
        if (s == null) return new double[0];
        Lexer lx = new Lexer(s);
        double[] out = new double[8];
        int n = 0;
        while (lx.startsNumber()) {
            double v;
            try { v = lx.number(); } catch (IllegalStateException e) { break; }
            if (n == out.length) out = Arrays.copyOf(out, n * 2);
            out[n++] = v;
        }
        return Arrays.copyOf(out, n);
    }

    /** Length in user units without percentage support (used before the viewport is known). */
    private static double absoluteLength(String v, double def) {
        if (v == null || v.isBlank()) return def;
        Lexer lx = new Lexer(v.trim());
        double n;
        try { n = lx.number(); } catch (IllegalStateException e) { return def; }
        return switch (v.trim().substring(lx.pos).trim().toLowerCase(Locale.ROOT)) {
            case "", "px" -> n;
            case "pt" -> n * 4 / 3;
            case "pc" -> n * 16;
            case "in" -> n * 96;
            case "cm" -> n * 96 / 2.54;
            case "mm" -> n * 96 / 25.4;
            case "q" -> n * 96 / 101.6;
            case "em", "rem" -> n * 16;
            case "ex" -> n * 8;
            default -> def;
        };
    }

    /** Length in user units; percentages resolve against the root viewBox (axis 0=x, 1=y, 2=diagonal). */
    private double length(String v, double def, int axis) {
        if (v == null || v.isBlank()) return def;
        String t = v.trim();
        if (t.endsWith("%")) {
            double[] n = parseNumbers(t.substring(0, t.length() - 1));
            if (n.length != 1) return def;
            double ref = axis == 0 ? vbW : axis == 1 ? vbH : Math.sqrt((vbW * vbW + vbH * vbH) / 2);
            return n[0] / 100 * ref;
        }
        return absoluteLength(t, def);
    }

    /** Number or percentage clamped to [0,1] (opacities, offsets). */
    private static double unit(String v, double def) {
        if (v == null || v.isBlank()) return def;
        String t = v.trim();
        boolean pct = t.endsWith("%");
        double[] n = parseNumbers(pct ? t.substring(0, t.length() - 1) : t);
        if (n.length == 0) return def;
        return Math.clamp(pct ? n[0] / 100 : n[0], 0.0, 1.0);
    }

    /** Parses a transform list such as "translate(10 20) rotate(45, 5, 5) scale(2)". Invalid lists yield identity. */
    static AffineTransform parseTransform(String v) {
        AffineTransform t = new AffineTransform();
        if (v == null || v.isBlank()) return t;
        int i = 0;
        while (i < v.length()) {
            int open = v.indexOf('(', i);
            if (open < 0) {
                if (!v.substring(i).replaceAll("[\\s,]", "").isEmpty()) return new AffineTransform();
                break;
            }
            int close = v.indexOf(')', open);
            if (close < 0) return new AffineTransform();
            String name = v.substring(i, open).replaceAll("[\\s,]", "");
            double[] a = parseNumbers(v.substring(open + 1, close));
            AffineTransform m = switch (name) {
                case "matrix" -> a.length == 6 ? new AffineTransform(a[0], a[1], a[2], a[3], a[4], a[5]) : null;
                case "translate" -> a.length == 1 || a.length == 2
                        ? AffineTransform.getTranslateInstance(a[0], a.length == 2 ? a[1] : 0) : null;
                case "scale" -> a.length == 1 || a.length == 2
                        ? AffineTransform.getScaleInstance(a[0], a.length == 2 ? a[1] : a[0]) : null;
                case "rotate" -> a.length == 1 ? AffineTransform.getRotateInstance(Math.toRadians(a[0]))
                        : a.length == 3 ? AffineTransform.getRotateInstance(Math.toRadians(a[0]), a[1], a[2]) : null;
                case "skewX" -> a.length == 1 ? new AffineTransform(1, 0, Math.tan(Math.toRadians(a[0])), 1, 0, 0) : null;
                case "skewY" -> a.length == 1 ? new AffineTransform(1, Math.tan(Math.toRadians(a[0])), 0, 1, 0, 0) : null;
                default -> null;
            };
            if (m == null) return new AffineTransform();
            t.concatenate(m);
            i = close + 1;
        }
        return t;
    }

    // ------------------------------------------------------------------ path data

    /** Parses SVG path data. On malformed input, returns the path up to the last complete segment (per spec). */
    static Path2D.Double parsePath(String d) {
        Path2D.Double p = new Path2D.Double();
        if (d == null) return p;
        Lexer lx = new Lexer(d);
        double cx = 0, cy = 0;   // current point
        double sx = 0, sy = 0;   // start of current subpath
        double qx = 0, qy = 0;   // last control point (for S/T reflection)
        char cmd = 0, prev = 0;
        boolean started = false, closed = false;
        try {
            while (!lx.atEnd()) {
                char c = lx.s.charAt(lx.pos);
                if (Character.isLetter(c)) {
                    if ("MmLlHhVvCcSsQqTtAaZz".indexOf(c) < 0) break;
                    cmd = c;
                    lx.pos++;
                } else if (cmd == 0 || cmd == 'Z' || cmd == 'z' || !lx.startsNumber()) {
                    break;
                } else if (cmd == 'M') {
                    cmd = 'L'; // implicit lineto after moveto
                } else if (cmd == 'm') {
                    cmd = 'l';
                }
                char up = Character.toUpperCase(cmd);
                if (!started && up != 'M') break; // path data must begin with a moveto
                boolean rel = cmd != up;
                double ox = rel ? cx : 0, oy = rel ? cy : 0;
                if (closed && up != 'M' && up != 'Z') { p.moveTo(sx, sy); closed = false; }
                switch (up) {
                    case 'M' -> {
                        cx = ox + lx.number();
                        cy = oy + lx.number();
                        p.moveTo(cx, cy);
                        sx = cx; sy = cy;
                        started = true;
                        closed = false;
                    }
                    case 'L' -> {
                        double x = ox + lx.number(), y = oy + lx.number();
                        p.lineTo(cx = x, cy = y);
                    }
                    case 'H' -> p.lineTo(cx = ox + lx.number(), cy);
                    case 'V' -> p.lineTo(cx, cy = oy + lx.number());
                    case 'C' -> {
                        double x1 = ox + lx.number(), y1 = oy + lx.number();
                        double x2 = ox + lx.number(), y2 = oy + lx.number();
                        double x = ox + lx.number(), y = oy + lx.number();
                        p.curveTo(x1, y1, x2, y2, x, y);
                        qx = x2; qy = y2; cx = x; cy = y;
                    }
                    case 'S' -> {
                        double x2 = ox + lx.number(), y2 = oy + lx.number();
                        double x = ox + lx.number(), y = oy + lx.number();
                        boolean reflect = "CcSs".indexOf(prev) >= 0;
                        double x1 = reflect ? 2 * cx - qx : cx, y1 = reflect ? 2 * cy - qy : cy;
                        p.curveTo(x1, y1, x2, y2, x, y);
                        qx = x2; qy = y2; cx = x; cy = y;
                    }
                    case 'Q' -> {
                        double x1 = ox + lx.number(), y1 = oy + lx.number();
                        double x = ox + lx.number(), y = oy + lx.number();
                        p.quadTo(x1, y1, x, y);
                        qx = x1; qy = y1; cx = x; cy = y;
                    }
                    case 'T' -> {
                        double x = ox + lx.number(), y = oy + lx.number();
                        boolean reflect = "QqTt".indexOf(prev) >= 0;
                        double x1 = reflect ? 2 * cx - qx : cx, y1 = reflect ? 2 * cy - qy : cy;
                        p.quadTo(x1, y1, x, y);
                        qx = x1; qy = y1; cx = x; cy = y;
                    }
                    case 'A' -> {
                        double rx = lx.number(), ry = lx.number(), angle = lx.number();
                        boolean large = lx.flag(), sweep = lx.flag();
                        double x = ox + lx.number(), y = oy + lx.number();
                        arcTo(p, cx, cy, rx, ry, angle, large, sweep, x, y);
                        cx = x; cy = y;
                    }
                    case 'Z' -> {
                        p.closePath();
                        cx = sx; cy = sy;
                        closed = true;
                    }
                    default -> throw new IllegalStateException();
                }
                prev = cmd;
            }
        } catch (IllegalStateException malformed) {
            // Keep everything parsed so far.
        }
        return p;
    }

    /**
     * Appends an elliptical arc from (x1,y1) to (x2,y2) as cubic Béziers, using the SVG spec's
     * endpoint-to-centre conversion (appendix F.6.5) with out-of-range radius correction (F.6.6).
     */
    static void arcTo(Path2D p, double x1, double y1, double rx, double ry, double angleDeg,
                      boolean largeArc, boolean sweep, double x2, double y2) {
        if (x1 == x2 && y1 == y2) return;
        rx = Math.abs(rx);
        ry = Math.abs(ry);
        if (rx == 0 || ry == 0) {
            p.lineTo(x2, y2);
            return;
        }
        double phi = Math.toRadians(angleDeg % 360);
        double cos = Math.cos(phi), sin = Math.sin(phi);
        double dx = (x1 - x2) / 2, dy = (y1 - y2) / 2;
        double x1p = cos * dx + sin * dy;
        double y1p = -sin * dx + cos * dy;
        double lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry);
        if (lambda > 1) {
            double scale = Math.sqrt(lambda);
            rx *= scale;
            ry *= scale;
        }
        double rx2 = rx * rx, ry2 = ry * ry;
        double num = rx2 * ry2 - rx2 * y1p * y1p - ry2 * x1p * x1p;
        double den = rx2 * y1p * y1p + ry2 * x1p * x1p;
        double coef = den == 0 ? 0 : Math.sqrt(Math.max(0, num / den));
        if (largeArc == sweep) coef = -coef;
        double cxp = coef * rx * y1p / ry;
        double cyp = -coef * ry * x1p / rx;
        double cx = cos * cxp - sin * cyp + (x1 + x2) / 2;
        double cy = sin * cxp + cos * cyp + (y1 + y2) / 2;

        double ux = (x1p - cxp) / rx, uy = (y1p - cyp) / ry;
        double vx = (-x1p - cxp) / rx, vy = (-y1p - cyp) / ry;
        double theta1 = Math.atan2(uy, ux);
        double delta = Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
        if (!sweep && delta > 0) delta -= 2 * Math.PI;
        else if (sweep && delta < 0) delta += 2 * Math.PI;

        int segments = Math.max(1, (int) Math.ceil(Math.abs(delta) / (Math.PI / 2) - 1e-7));
        double step = delta / segments;
        double k = 4.0 / 3.0 * Math.tan(step / 4);
        double a = theta1;
        for (int i = 0; i < segments; i++) {
            double b = a + step;
            double cosA = Math.cos(a), sinA = Math.sin(a), cosB = Math.cos(b), sinB = Math.sin(b);
            // Control points on the unit circle, then mapped through scale(rx,ry), rotate(phi), translate(c).
            double c1x = cosA - k * sinA, c1y = sinA + k * cosA;
            double c2x = cosB + k * sinB, c2y = sinB - k * cosB;
            double ex = i == segments - 1 ? x2 : cx + rx * cos * cosB - ry * sin * sinB;
            double ey = i == segments - 1 ? y2 : cy + rx * sin * cosB + ry * cos * sinB;
            p.curveTo(cx + rx * cos * c1x - ry * sin * c1y, cy + rx * sin * c1x + ry * cos * c1y,
                      cx + rx * cos * c2x - ry * sin * c2y, cy + rx * sin * c2x + ry * cos * c2y,
                      ex, ey);
            a = b;
        }
    }

    // ------------------------------------------------------------------ colours

    private static final Map<String, Integer> NAMED = new HashMap<>();

    static {
        String table = "aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc "
                + "bisque ffe4c4 black 000000 blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a "
                + "burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00 chocolate d2691e coral ff7f50 "
                + "cornflowerblue 6495ed cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b darkcyan 008b8b "
                + "darkgoldenrod b8860b darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 darkkhaki bdb76b "
                + "darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 "
                + "darksalmon e9967a darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f "
                + "darkslategrey 2f4f4f darkturquoise 00ced1 darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff "
                + "dimgray 696969 dimgrey 696969 dodgerblue 1e90ff firebrick b22222 floralwhite fffaf0 "
                + "forestgreen 228b22 fuchsia ff00ff gainsboro dcdcdc ghostwhite f8f8ff gold ffd700 goldenrod daa520 "
                + "gray 808080 green 008000 greenyellow adff2f grey 808080 honeydew f0fff0 hotpink ff69b4 "
                + "indianred cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c lavender e6e6fa lavenderblush fff0f5 "
                + "lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 lightcoral f08080 lightcyan e0ffff "
                + "lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3 lightpink ffb6c1 "
                + "lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 "
                + "lightslategrey 778899 lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 "
                + "linen faf0e6 magenta ff00ff maroon 800000 mediumaquamarine 66cdaa mediumblue 0000cd "
                + "mediumorchid ba55d3 mediumpurple 9370db mediumseagreen 3cb371 mediumslateblue 7b68ee "
                + "mediumspringgreen 00fa9a mediumturquoise 48d1cc mediumvioletred c71585 midnightblue 191970 "
                + "mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 "
                + "olive 808000 olivedrab 6b8e23 orange ffa500 orangered ff4500 orchid da70d6 palegoldenrod eee8aa "
                + "palegreen 98fb98 paleturquoise afeeee palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 "
                + "peru cd853f pink ffc0cb plum dda0dd powderblue b0e0e6 purple 800080 rebeccapurple 663399 "
                + "red ff0000 rosybrown bc8f8f royalblue 4169e1 saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 "
                + "seagreen 2e8b57 seashell fff5ee sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd "
                + "slategray 708090 slategrey 708090 snow fffafa springgreen 00ff7f steelblue 4682b4 tan d2b48c "
                + "teal 008080 thistle d8bfd8 tomato ff6347 turquoise 40e0d0 violet ee82ee wheat f5deb3 "
                + "white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32";
        String[] parts = table.split(" ");
        for (int i = 0; i + 1 < parts.length; i += 2) NAMED.put(parts[i], 0xff000000 | Integer.parseInt(parts[i + 1], 16));
    }

    /** Parses a CSS colour to straight ARGB; null for "none" or anything unparseable. */
    static Integer parseColor(String value, int currentColor) {
        if (value == null) return null;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty() || v.equals("none")) return null;
        if (v.equals("currentcolor")) return currentColor;
        if (v.equals("transparent")) return 0;
        if (v.startsWith("#")) return hexColor(v.substring(1));
        int open = v.indexOf('(');
        if (open > 0 && v.endsWith(")")) {
            String fn = v.substring(0, open).trim();
            String[] a = v.substring(open + 1, v.length() - 1).trim().split("[\\s,/]+");
            if (a.length != 3 && a.length != 4) return null;
            try {
                int alpha = (int) Math.round(255 * (a.length == 4 ? fractionOrPercent(a[3]) : 1));
                if (fn.equals("rgb") || fn.equals("rgba")) {
                    return argb(alpha, channel(a[0]), channel(a[1]), channel(a[2]));
                }
                if (fn.equals("hsl") || fn.equals("hsla")) {
                    double h = Double.parseDouble(a[0].replace("deg", "")) / 360;
                    double s = fractionOrPercent(a[1]), l = fractionOrPercent(a[2]);
                    h -= Math.floor(h);
                    double q = l < 0.5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
                    return argb(alpha, (int) Math.round(255 * hue(p, q, h + 1 / 3.0)),
                            (int) Math.round(255 * hue(p, q, h)), (int) Math.round(255 * hue(p, q, h - 1 / 3.0)));
                }
            } catch (NumberFormatException e) {
                return null;
            }
            return null;
        }
        return NAMED.get(v);
    }

    private static Integer hexColor(String h) {
        if (!h.matches("[0-9a-f]{3,8}")) return null;
        int v = (int) Long.parseLong(h, 16);
        return switch (h.length()) {
            case 3 -> argb(255, ((v >> 8) & 15) * 17, ((v >> 4) & 15) * 17, (v & 15) * 17);
            case 4 -> argb((v & 15) * 17, ((v >> 12) & 15) * 17, ((v >> 8) & 15) * 17, ((v >> 4) & 15) * 17);
            case 6 -> 0xff000000 | v;
            case 8 -> (v >>> 8) | ((v & 255) << 24);
            default -> null;
        };
    }

    private static int channel(String s) {
        double v = s.endsWith("%") ? Double.parseDouble(s.substring(0, s.length() - 1)) / 100 * 255 : Double.parseDouble(s);
        return (int) Math.round(Math.clamp(v, 0.0, 255.0));
    }

    private static double fractionOrPercent(String s) {
        double v = s.endsWith("%") ? Double.parseDouble(s.substring(0, s.length() - 1)) / 100 : Double.parseDouble(s);
        return Math.clamp(v, 0.0, 1.0);
    }

    private static double hue(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1 / 6.0) return p + (q - p) * 6 * t;
        if (t < 1 / 2.0) return q;
        if (t < 2 / 3.0) return p + (q - p) * (2 / 3.0 - t) * 6;
        return p;
    }

    private static int argb(int a, int r, int g, int b) {
        return (Math.clamp(a, 0, 255) << 24) | (r << 16) | (g << 8) | b;
    }

    private static Color withAlpha(int argb, double alpha) {
        int a = (int) Math.round(((argb >>> 24) & 255) * Math.clamp(alpha, 0.0, 1.0));
        return new Color((argb & 0xffffff) | (a << 24), true);
    }

    private static String urlId(String v) {
        if (v == null) return null;
        String t = v.trim();
        if (!t.startsWith("url(")) return null;
        int close = t.indexOf(')');
        if (close < 0) return null;
        String inner = t.substring(4, close).trim().replace("\"", "").replace("'", "");
        int hash = inner.indexOf('#');
        return hash < 0 ? null : inner.substring(hash + 1);
    }

    // ------------------------------------------------------------------ styles

    /** Inherited presentation state. */
    private static final class Style implements Cloneable {
        String fill = "black", stroke = "none";
        int color;
        double strokeWidth = 1, miterLimit = 4, dashOffset = 0, fillOpacity = 1, strokeOpacity = 1;
        float[] dashes;
        int cap = BasicStroke.CAP_BUTT, join = BasicStroke.JOIN_MITER;
        int fillRule = Path2D.WIND_NON_ZERO, clipRule = Path2D.WIND_NON_ZERO;
        boolean visible = true;

        Style copy() {
            try { return (Style) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); }
        }
    }

    private static Style initialStyle(int color) {
        Style s = new Style();
        s.color = color;
        return s;
    }

    private Style derive(Style parent, Map<String, String> props) {
        Style s = parent.copy();
        for (Map.Entry<String, String> e : props.entrySet()) {
            String v = e.getValue();
            String k = v.toLowerCase(Locale.ROOT);
            if (k.isEmpty() || k.equals("inherit")) continue;
            switch (e.getKey()) {
                case "color" -> { Integer c = parseColor(v, parent.color); if (c != null) s.color = c; }
                case "fill" -> { if (validPaint(v)) s.fill = v; }
                case "stroke" -> { if (validPaint(v)) s.stroke = v; }
                case "stroke-width" -> { double w = length(v, -1, 2); if (w >= 0) s.strokeWidth = w; }
                case "stroke-linecap" -> s.cap = switch (k) {
                    case "butt" -> BasicStroke.CAP_BUTT;
                    case "round" -> BasicStroke.CAP_ROUND;
                    case "square" -> BasicStroke.CAP_SQUARE;
                    default -> s.cap;
                };
                case "stroke-linejoin" -> s.join = switch (k) {
                    case "miter", "miter-clip", "arcs" -> BasicStroke.JOIN_MITER;
                    case "round" -> BasicStroke.JOIN_ROUND;
                    case "bevel" -> BasicStroke.JOIN_BEVEL;
                    default -> s.join;
                };
                case "stroke-miterlimit" -> { double[] n = parseNumbers(v); if (n.length == 1 && n[0] >= 1) s.miterLimit = n[0]; }
                case "stroke-dasharray" -> s.dashes = dashes(v);
                case "stroke-dashoffset" -> s.dashOffset = length(v, 0, 2);
                case "fill-rule" -> s.fillRule = windingRule(k, s.fillRule);
                case "clip-rule" -> s.clipRule = windingRule(k, s.clipRule);
                case "fill-opacity" -> s.fillOpacity = unit(v, s.fillOpacity);
                case "stroke-opacity" -> s.strokeOpacity = unit(v, s.strokeOpacity);
                case "visibility" -> s.visible = k.equals("visible") || !(k.equals("hidden") || k.equals("collapse")) && s.visible;
                default -> {}
            }
        }
        return s;
    }

    private static boolean validPaint(String v) {
        String k = v.trim().toLowerCase(Locale.ROOT);
        return k.equals("none") || k.startsWith("url(") || parseColor(k, 0) != null;
    }

    private static int windingRule(String k, int fallback) {
        return k.equals("evenodd") ? Path2D.WIND_EVEN_ODD : k.equals("nonzero") ? Path2D.WIND_NON_ZERO : fallback;
    }

    private float[] dashes(String v) {
        String t = v.trim();
        if (t.equalsIgnoreCase("none")) return null;
        String[] parts = t.split("[\\s,]+");
        float[] d = new float[parts.length];
        double sum = 0;
        for (int i = 0; i < parts.length; i++) {
            double x = length(parts[i], -1, 2);
            if (x < 0) return null;
            d[i] = (float) x;
            sum += x;
        }
        if (sum <= 0) return null;
        if (d.length % 2 == 1) {
            float[] twice = Arrays.copyOf(d, d.length * 2);
            System.arraycopy(d, 0, twice, d.length, d.length);
            d = twice;
        }
        return d;
    }

    private static BasicStroke stroke(Style s) {
        float[] dash = s.dashes;
        float phase = 0;
        if (dash != null) {
            double total = 0;
            for (float f : dash) total += f;
            phase = (float) (((s.dashOffset % total) + total) % total);
        }
        return new BasicStroke((float) s.strokeWidth, s.cap, s.join, (float) Math.max(1, s.miterLimit), dash, phase);
    }

    private static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_COLOR_RENDERING, RenderingHints.VALUE_COLOR_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_DITHERING, RenderingHints.VALUE_DITHER_DISABLE);
    }

    // ------------------------------------------------------------------ geometry

    private Shape geometry(Element e, String name) {
        return switch (name) {
            case "path" -> parsePath(e.getAttribute("d"));
            case "rect" -> rect(e);
            case "circle" -> {
                double r = length(attr(e, "r"), 0, 2);
                yield r > 0 ? ellipse(length(attr(e, "cx"), 0, 0), length(attr(e, "cy"), 0, 1), r, r) : null;
            }
            case "ellipse" -> {
                double rx = autoLength(attr(e, "rx"), 0), ry = autoLength(attr(e, "ry"), 1);
                if (rx < 0) rx = ry;
                if (ry < 0) ry = rx;
                yield rx > 0 && ry > 0 ? ellipse(length(attr(e, "cx"), 0, 0), length(attr(e, "cy"), 0, 1), rx, ry) : null;
            }
            case "line" -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(length(attr(e, "x1"), 0, 0), length(attr(e, "y1"), 0, 1));
                p.lineTo(length(attr(e, "x2"), 0, 0), length(attr(e, "y2"), 0, 1));
                yield p;
            }
            case "polyline", "polygon" -> {
                double[] pts = parseNumbers(e.getAttribute("points"));
                if (pts.length < 2) yield null;
                Path2D.Double p = new Path2D.Double();
                p.moveTo(pts[0], pts[1]);
                for (int i = 2; i + 1 < pts.length; i += 2) p.lineTo(pts[i], pts[i + 1]);
                if (name.equals("polygon")) p.closePath();
                yield p;
            }
            default -> null;
        };
    }

    /** Length for rx/ry where absent, "auto" or negative means -1 (auto). */
    private double autoLength(String v, int axis) {
        if (v == null || v.equalsIgnoreCase("auto")) return -1;
        double d = length(v, -1, axis);
        return d < 0 ? -1 : d;
    }

    private Shape rect(Element e) {
        double x = length(attr(e, "x"), 0, 0), y = length(attr(e, "y"), 0, 1);
        double w = length(attr(e, "width"), 0, 0), h = length(attr(e, "height"), 0, 1);
        if (w <= 0 || h <= 0) return null;
        double rx = autoLength(attr(e, "rx"), 0), ry = autoLength(attr(e, "ry"), 1);
        if (rx < 0 && ry < 0) { rx = 0; ry = 0; }
        else if (rx < 0) rx = ry;
        else if (ry < 0) ry = rx;
        rx = Math.min(rx, w / 2);
        ry = Math.min(ry, h / 2);
        Path2D.Double p = new Path2D.Double();
        if (rx <= 0 || ry <= 0) {
            p.moveTo(x, y);
            p.lineTo(x + w, y);
            p.lineTo(x + w, y + h);
            p.lineTo(x, y + h);
            p.closePath();
            return p;
        }
        double kx = KAPPA * rx, ky = KAPPA * ry;
        p.moveTo(x + rx, y);
        p.lineTo(x + w - rx, y);
        p.curveTo(x + w - rx + kx, y, x + w, y + ry - ky, x + w, y + ry);
        p.lineTo(x + w, y + h - ry);
        p.curveTo(x + w, y + h - ry + ky, x + w - rx + kx, y + h, x + w - rx, y + h);
        p.lineTo(x + rx, y + h);
        p.curveTo(x + rx - kx, y + h, x, y + h - ry + ky, x, y + h - ry);
        p.lineTo(x, y + ry);
        p.curveTo(x, y + ry - ky, x + rx - kx, y, x + rx, y);
        p.closePath();
        return p;
    }

    private static Path2D.Double ellipse(double cx, double cy, double rx, double ry) {
        double kx = KAPPA * rx, ky = KAPPA * ry;
        Path2D.Double p = new Path2D.Double();
        p.moveTo(cx + rx, cy);
        p.curveTo(cx + rx, cy + ky, cx + kx, cy + ry, cx, cy + ry);
        p.curveTo(cx - kx, cy + ry, cx - rx, cy + ky, cx - rx, cy);
        p.curveTo(cx - rx, cy - ky, cx - kx, cy - ry, cx, cy - ry);
        p.curveTo(cx + kx, cy - ry, cx + rx, cy - ky, cx + rx, cy);
        p.closePath();
        return p;
    }

    private static boolean isGradient(Element e) {
        String n = localName(e);
        return "linearGradient".equals(n) || "radialGradient".equals(n);
    }

    private List<Element> hrefChain(Element e) {
        List<Element> chain = new ArrayList<>();
        for (Element cur = e; cur != null && isGradient(cur) && !chain.contains(cur) && chain.size() < MAX_DEPTH;
             cur = ids.get(hrefId(cur))) {
            chain.add(cur);
        }
        return chain;
    }

    private static String inherited(List<Element> chain, String name) {
        for (Element e : chain) {
            String v = attr(e, name);
            if (v != null) return v;
        }
        return null;
    }

    private Element reference(String value, String expected) {
        Element e = ids.get(urlId(value));
        return e != null && expected.equals(localName(e)) ? e : null;
    }

    // ------------------------------------------------------------------ rendering

    /** Per-render state: output size and the host's currentColor. */
    private final class Renderer {
        private final int width, height, currentColor;

        Renderer(int width, int height, int currentColor) {
            this.width = width;
            this.height = height;
            this.currentColor = currentColor;
        }

        void render(Element e, Graphics2D g, AffineTransform ctm, Style parent, int depth) {
            String name = localName(e);
            if (depth > MAX_DEPTH || name == null || !renderable(name)) return;
            Map<String, String> props = properties(e);
            if ("none".equalsIgnoreCase(props.get("display"))) return;
            Style style = derive(parent, props);

            AffineTransform local = new AffineTransform(ctm);
            local.concatenate(parseTransform(e.getAttribute("transform")));
            if (name.equals("svg") && e != root) local.concatenate(nestedViewport(e));
            if (name.equals("use")) local.translate(length(attr(e, "x"), 0, 0), length(attr(e, "y"), 0, 1));

            double opacity = unit(props.get("opacity"), 1);
            if (opacity <= 0) return;
            Element clip = reference(props.get("clip-path"), "clipPath");
            Element mask = reference(props.get("mask"), "mask");
            // A lone fill or lone stroke can fold opacity into its paint; anything else needs a layer.
            boolean foldable = SHAPES.contains(name) && !(!"none".equalsIgnoreCase(style.fill) && strokes(style));
            if (clip == null && mask == null && (opacity >= 1 || foldable)) {
                draw(e, name, g, local, style, opacity, depth);
                return;
            }
            BufferedImage layer = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D lg = layer.createGraphics();
            try {
                hints(lg);
                draw(e, name, lg, local, style, 1, depth);
                if (clip != null) intersect(lg, clipMask(clip, e, local, depth));
                if (mask != null) intersect(lg, luminanceMask(mask, e, local, depth));
            } finally {
                lg.dispose();
            }
            g.setTransform(new AffineTransform());
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) opacity));
            g.drawImage(layer, 0, 0, null);
            g.setComposite(AlphaComposite.SrcOver);
        }

        private boolean renderable(String name) {
            return CONTAINERS.contains(name) || SHAPES.contains(name) || name.equals("use");
        }

        private void draw(Element e, String name, Graphics2D g, AffineTransform ctm, Style style, double opacity, int depth) {
            switch (name) {
                case "svg", "g", "a" -> {
                    for (Element child : children(e)) render(child, g, ctm, style, depth + 1);
                }
                case "switch" -> {
                    for (Element child : children(e)) {
                        String n = localName(child);
                        if (n != null && renderable(n)) { render(child, g, ctm, style, depth + 1); break; }
                    }
                }
                case "use" -> {
                    Element ref = ids.get(hrefId(e));
                    if (ref == null || contains(ref, e)) return;
                    if ("symbol".equals(localName(ref))) {
                        Style symbol = derive(style, properties(ref));
                        for (Element child : children(ref)) render(child, g, ctm, symbol, depth + 1);
                    } else {
                        render(ref, g, ctm, style, depth + 1);
                    }
                }
                default -> fillAndStroke(e, name, g, ctm, style, opacity);
            }
        }

        private void fillAndStroke(Element e, String name, Graphics2D g, AffineTransform ctm, Style style, double opacity) {
            Shape shape = geometry(e, name);
            if (shape == null || !style.visible) return;
            g.setTransform(ctm);
            if (!"none".equalsIgnoreCase(style.fill)) {
                if (shape instanceof Path2D p) p.setWindingRule(style.fillRule);
                Paint paint = paint(style.fill, style.fillOpacity * opacity, style.color, shape);
                if (paint != null) {
                    g.setPaint(paint);
                    g.fill(shape);
                }
            }
            if (strokes(style)) {
                Paint paint = paint(style.stroke, style.strokeOpacity * opacity, style.color, shape);
                if (paint != null) {
                    g.setStroke(stroke(style));
                    g.setPaint(paint);
                    g.draw(shape);
                }
            }
        }

        private boolean strokes(Style s) {
            return s.strokeWidth > 0 && !"none".equalsIgnoreCase(s.stroke);
        }

        private boolean contains(Element ancestor, Node n) {
            for (Node cur = n; cur != null; cur = cur.getParentNode()) if (cur == ancestor) return true;
            return false;
        }

        private AffineTransform nestedViewport(Element e) {
            AffineTransform t = AffineTransform.getTranslateInstance(length(attr(e, "x"), 0, 0), length(attr(e, "y"), 0, 1));
            double[] vb = parseNumbers(e.getAttribute("viewBox"));
            if (vb.length == 4 && vb[2] > 0 && vb[3] > 0) {
                double w = length(attr(e, "width"), vbW, 0), h = length(attr(e, "height"), vbH, 1);
                double s = Math.min(w / vb[2], h / vb[3]);
                t.translate((w - vb[2] * s) / 2, (h - vb[3] * s) / 2);
                t.scale(s, s);
                t.translate(-vb[0], -vb[1]);
            }
            return t;
        }

        /** Computed style of an element from its document ancestors (for clip/mask content and stops). */
        private Style computedStyle(Element e) {
            Style base = e.getParentNode() instanceof Element parent ? computedStyle(parent) : initialStyle(currentColor);
            return derive(base, properties(e));
        }

        // -------------------------------------------------------------- paints

        private Paint paint(String spec, double alpha, int color, Shape shape) {
            String t = spec.trim();
            if (t.regionMatches(true, 0, "url(", 0, 4)) {
                Element ref = ids.get(urlId(t));
                if (ref != null && isGradient(ref)) return gradient(ref, shape, alpha);
                int close = t.indexOf(')');
                String fallback = close < 0 ? "" : t.substring(close + 1).trim();
                return fallback.isEmpty() ? null : paint(fallback, alpha, color, shape);
            }
            Integer argb = parseColor(t, color);
            return argb == null ? null : withAlpha(argb, alpha);
        }

        List<Stop> stops(List<Element> chain) {
            for (Element g : chain) {
                List<Element> stopElements = children(g).stream().filter(c -> "stop".equals(localName(c))).toList();
                if (stopElements.isEmpty()) continue;
                List<Stop> out = new ArrayList<>();
                float previous = 0;
                for (Element s : stopElements) {
                    float offset = Math.max(previous, (float) unit(s.getAttribute("offset"), 0));
                    previous = offset;
                    Map<String, String> p = properties(s);
                    Integer c = parseColor(p.getOrDefault("stop-color", "black"), computedStyle(s).color);
                    if (c == null) c = 0xff000000;
                    out.add(new Stop(offset, withAlpha(c, unit(p.get("stop-opacity"), 1)).getRGB()));
                }
                return out;
            }
            return List.of();
        }

        private Paint gradient(Element ge, Shape shape, double alpha) {
            List<Element> chain = hrefChain(ge);
            List<Stop> stops = stops(chain);
            if (stops.isEmpty()) return null;
            Color last = withAlpha(stops.getLast().argb(), alpha);
            if (stops.size() == 1) return last;

            boolean obb = !"userSpaceOnUse".equals(inherited(chain, "gradientUnits"));
            AffineTransform t = new AffineTransform();
            if (obb) {
                Rectangle2D b = shape.getBounds2D();
                if (b.getWidth() <= 0 || b.getHeight() <= 0) return null; // spec: not rendered for empty bbox
                t.translate(b.getX(), b.getY());
                t.scale(b.getWidth(), b.getHeight());
            }
            t.concatenate(parseTransform(inherited(chain, "gradientTransform")));
            if (Math.abs(t.getDeterminant()) < 1e-12) return last;

            float[] fractions = new float[stops.size()];
            Color[] colors = new Color[stops.size()];
            for (int i = 0; i < fractions.length; i++) {
                fractions[i] = stops.get(i).offset();
                colors[i] = withAlpha(stops.get(i).argb(), alpha);
            }
            strictlyIncreasing(fractions);
            String spread = String.valueOf(inherited(chain, "spreadMethod"));
            MultipleGradientPaint.CycleMethod cycle = spread.equals("reflect") ? MultipleGradientPaint.CycleMethod.REFLECT
                    : spread.equals("repeat") ? MultipleGradientPaint.CycleMethod.REPEAT
                    : MultipleGradientPaint.CycleMethod.NO_CYCLE;
            MultipleGradientPaint.ColorSpaceType space = MultipleGradientPaint.ColorSpaceType.SRGB;
            try {
                if ("linearGradient".equals(localName(ge))) {
                    double x1 = coord(chain, "x1", "0%", 0, obb), y1 = coord(chain, "y1", "0%", 1, obb);
                    double x2 = coord(chain, "x2", "100%", 0, obb), y2 = coord(chain, "y2", "0%", 1, obb);
                    if (x1 == x2 && y1 == y2) return last;
                    return new LinearGradientPaint(new Point2D.Double(x1, y1), new Point2D.Double(x2, y2),
                            fractions, colors, cycle, space, t);
                }
                double cx = coord(chain, "cx", "50%", 0, obb), cy = coord(chain, "cy", "50%", 1, obb);
                double r = coord(chain, "r", "50%", 2, obb);
                double fx = inherited(chain, "fx") == null ? cx : coord(chain, "fx", "50%", 0, obb);
                double fy = inherited(chain, "fy") == null ? cy : coord(chain, "fy", "50%", 1, obb);
                if (r <= 0) return last;
                return new RadialGradientPaint(new Point2D.Double(cx, cy), (float) r, new Point2D.Double(fx, fy),
                        fractions, colors, cycle, space, t);
            } catch (IllegalArgumentException degenerate) {
                return last;
            }
        }

        /** Gradient coordinate: bbox fractions for objectBoundingBox, user units otherwise. */
        private double coord(List<Element> chain, String name, String def, int axis, boolean obb) {
            String v = inherited(chain, name);
            if (v == null) v = def;
            if (!obb) return length(v, 0, axis);
            String t = v.trim();
            boolean pct = t.endsWith("%");
            double[] n = parseNumbers(pct ? t.substring(0, t.length() - 1) : t);
            if (n.length == 0) return coord(List.of(), name, def, axis, true);
            return pct ? n[0] / 100 : n[0];
        }

        private static void strictlyIncreasing(float[] f) {
            final float eps = 1e-4f;
            for (int i = 0; i < f.length; i++) {
                f[i] = Math.clamp(f[i], 0f, 1f);
                if (i > 0 && f[i] <= f[i - 1]) f[i] = f[i - 1] + eps;
            }
            if (f[f.length - 1] > 1f) {
                f[f.length - 1] = 1f;
                for (int i = f.length - 2; i >= 0; i--) if (f[i] >= f[i + 1]) f[i] = f[i + 1] - eps;
            }
        }

        // -------------------------------------------------------------- clipping and masking

        /** Multiplies the layer's alpha by the mask's alpha. */
        private void intersect(Graphics2D layer, BufferedImage mask) {
            layer.setTransform(new AffineTransform());
            layer.setComposite(AlphaComposite.DstIn);
            layer.drawImage(mask, 0, 0, null);
            layer.setComposite(AlphaComposite.SrcOver);
        }

        private BufferedImage clipMask(Element clip, Element target, AffineTransform ctm, int depth) {
            BufferedImage m = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            AffineTransform base = new AffineTransform(ctm);
            if ("objectBoundingBox".equals(attr(clip, "clipPathUnits"))) {
                Rectangle2D b = bounds(target, depth);
                if (b == null || b.isEmpty()) return m; // empty clip hides the element
                base.translate(b.getX(), b.getY());
                base.scale(b.getWidth(), b.getHeight());
            }
            base.concatenate(parseTransform(clip.getAttribute("transform")));
            Graphics2D g = m.createGraphics();
            try {
                hints(g);
                g.setColor(Color.WHITE);
                Style clipStyle = computedStyle(clip);
                for (Element child : children(clip)) clipChild(child, g, base, clipStyle);
                Element nested = reference(properties(clip).get("clip-path"), "clipPath");
                if (nested != null && nested != clip && depth < MAX_DEPTH) intersect(g, clipMask(nested, target, ctm, depth + 1));
            } finally {
                g.dispose();
            }
            return m;
        }

        private void clipChild(Element child, Graphics2D g, AffineTransform base, Style parent) {
            String name = localName(child);
            if (name == null) return;
            Map<String, String> props = properties(child);
            if ("none".equalsIgnoreCase(props.get("display"))) return;
            Style style = derive(parent, props);
            AffineTransform t = new AffineTransform(base);
            t.concatenate(parseTransform(child.getAttribute("transform")));
            Element shapeElement = child;
            if (name.equals("use")) {
                Element ref = ids.get(hrefId(child));
                if (ref == null || (name = localName(ref)) == null) return;
                t.translate(length(attr(child, "x"), 0, 0), length(attr(child, "y"), 0, 1));
                t.concatenate(parseTransform(ref.getAttribute("transform")));
                style = derive(style, properties(ref));
                shapeElement = ref;
            }
            if (!SHAPES.contains(name) || !style.visible) return;
            Shape shape = geometry(shapeElement, name);
            if (shape == null) return;
            if (shape instanceof Path2D p) p.setWindingRule(style.clipRule);
            g.setTransform(t);
            g.fill(shape);
        }

        private BufferedImage luminanceMask(Element mask, Element target, AffineTransform ctm, int depth) {
            BufferedImage m = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            boolean regionObb = !"userSpaceOnUse".equals(attr(mask, "maskUnits"));
            boolean contentObb = "objectBoundingBox".equals(attr(mask, "maskContentUnits"));
            Rectangle2D box = regionObb || contentObb ? bounds(target, depth) : null;
            if ((regionObb || contentObb) && (box == null || box.isEmpty())) return m;
            Rectangle2D region;
            if (regionObb) {
                region = new Rectangle2D.Double(
                        box.getX() + fraction(attr(mask, "x"), -0.1) * box.getWidth(),
                        box.getY() + fraction(attr(mask, "y"), -0.1) * box.getHeight(),
                        fraction(attr(mask, "width"), 1.2) * box.getWidth(),
                        fraction(attr(mask, "height"), 1.2) * box.getHeight());
            } else {
                region = new Rectangle2D.Double(
                        length(attr(mask, "x"), -0.1 * vbW, 0), length(attr(mask, "y"), -0.1 * vbH, 1),
                        length(attr(mask, "width"), 1.2 * vbW, 0), length(attr(mask, "height"), 1.2 * vbH, 1));
            }
            Graphics2D g = m.createGraphics();
            try {
                hints(g);
                g.setTransform(ctm);
                g.clip(region);
                AffineTransform content = new AffineTransform(ctm);
                if (contentObb) {
                    content.translate(box.getX(), box.getY());
                    content.scale(box.getWidth(), box.getHeight());
                }
                Style maskStyle = computedStyle(mask);
                for (Element child : children(mask)) render(child, g, content, maskStyle, depth + 1);
            } finally {
                g.dispose();
            }
            int[] px = m.getRGB(0, 0, width, height, null, 0, width);
            for (int i = 0; i < px.length; i++) {
                int p = px[i];
                double luminance = (0.2125 * ((p >> 16) & 255) + 0.7154 * ((p >> 8) & 255) + 0.0721 * (p & 255)) / 255;
                px[i] = ((int) Math.round(luminance * (p >>> 24)) << 24) | 0xffffff;
            }
            m.setRGB(0, 0, width, height, px, 0, width);
            return m;
        }

        private double fraction(String v, double def) {
            if (v == null) return def;
            boolean pct = v.endsWith("%");
            double[] n = parseNumbers(pct ? v.substring(0, v.length() - 1) : v);
            return n.length == 0 ? def : pct ? n[0] / 100 : n[0];
        }

        /** Geometry bounds of an element in its own user space (excluding its own transform). */
        private Rectangle2D bounds(Element e, int depth) {
            String name = localName(e);
            if (name == null || depth > MAX_DEPTH) return null;
            if (SHAPES.contains(name)) {
                Shape s = geometry(e, name);
                return s == null ? null : s.getBounds2D();
            }
            if (name.equals("use")) {
                Element ref = ids.get(hrefId(e));
                return ref == null || contains(ref, e) ? null : boundsInParent(ref, depth + 1);
            }
            Rectangle2D union = null;
            for (Element child : children(e)) {
                Rectangle2D b = boundsInParent(child, depth + 1);
                if (b != null) union = union == null ? b : union.createUnion(b);
            }
            return union;
        }

        private Rectangle2D boundsInParent(Element e, int depth) {
            String name = localName(e);
            if (name == null || !(renderable(name) || name.equals("symbol"))) return null;
            Rectangle2D b = bounds(e, depth);
            if (b == null) return null;
            AffineTransform t = parseTransform(e.getAttribute("transform"));
            if (name.equals("use")) t.translate(length(attr(e, "x"), 0, 0), length(attr(e, "y"), 0, 1));
            return t.createTransformedShape(b).getBounds2D();
        }
    }
}
