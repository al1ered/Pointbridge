import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.imageio.ImageIO;

public class SvgTests {
    static final String NS = "xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\"";
    static final double FIDELITY_LIMIT = 6.0; // mean absolute difference per channel, in 1/255 units

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        tokenizer();
        paths();
        arcs();
        transforms();
        colours();
        gradients();
        rendering();
        Path assets = Path.of("assets");
        if (!Files.isDirectory(assets.resolve("icons"))) throw new AssertionError("Run from the repository root (assets/icons missing)");
        List<Path> icons;
        try (Stream<Path> files = Files.walk(assets.resolve("icons"))) {
            icons = files.filter(p -> p.toString().endsWith(".svg")).sorted().toList();
        }
        if (icons.size() < 51) throw new AssertionError("Expected at least 51 icons, found " + icons.size());
        Font label = fonts(assets.resolve("fonts"));
        Path out = Path.of("out", "svg-agent");
        Files.createDirectories(out);
        String fidelity = fidelity(icons, out.resolve("rsvg-reference"));
        contactSheet(icons, label, out.resolve("contact-sheet.png"));
        System.out.println("PASS: svg number tokenizer, path grammar, arc conversion, transforms, colours, gradient stops, "
                + "fill rules/clip/mask/opacity, " + icons.size() + " asset icons render, fonts load, " + fidelity
                + ", contact sheet " + out.resolve("contact-sheet.png"));
    }

    // ---------------------------------------------------------------- unit checks

    static void tokenizer() {
        numbers("1.5.5", 1.5, .5);
        numbers("-1-2", -1, -2);
        numbers("5-3", 5, -3);
        numbers("1e-3", 0.001);
        numbers("1.5e3.5", 1500, .5);
        numbers("2E+2,-.5e1 +3", 200, -5, 3);
        numbers(" 10 , 20,30 ", 10, 20, 30);
        numbers("0.0.0", 0, 0);
        numbers("4-.5.5", 4, -.5, .5);
        numbers("1e", 1);
        numbers("7.", 7);
        numbers("");
        numbers("-", new double[0]);
    }

    static void paths() {
        bounds(Svg.parsePath("M1 1H5V5h-4z"), 1, 1, 4, 4, "H/V/z");
        // Packed arc flags: "0 1020 0" is large=1, sweep=0, x=20, y=0.
        bounds(Svg.parsePath("M0 0a10 10 0 1020 0"), 0, 0, 20, 10, "packed arc flags (sweep 0)");
        bounds(Svg.parsePath("M0 0a10 10 0 0120 0"), 0, -10, 20, 10, "packed arc flags (sweep 1)");
        // Implicit lineto after moveto (absolute and relative).
        bounds(Svg.parsePath("M0 0 10 0 10 10z"), 0, 0, 10, 10, "implicit lineto");
        List<double[]> rel = segments(Svg.parsePath("m1 1 2 2 0 3"));
        check(rel.size() == 3 && same(rel.get(2), 3, 6), "implicit relative lineto");
        // S reflects the previous cubic control point; relative and absolute forms agree.
        List<double[]> abs = segments(Svg.parsePath("M0 0 C0 10 10 10 10 0 S20 -10 20 0"));
        check(same(abs.get(2), 10, -10, 20, -10, 20, 0), "S reflection");
        check(sameSegments(abs, segments(Svg.parsePath("m0 0c0 10 10 10 10 0s10-10 10 0"))), "relative C/S");
        List<double[]> quad = segments(Svg.parsePath("M0 0 Q5 10 10 0 T20 0"));
        check(same(quad.get(2), 15, -10, 20, 0), "T reflection");
        check(sameSegments(quad, segments(Svg.parsePath("M0 0q5 10 10 0t10 0"))), "relative Q/T");
        // A drawing command after Z starts from the subpath start.
        List<double[]> afterClose = segments(Svg.parsePath("M5 5 L10 5 Z l0 5"));
        check(afterClose.size() == 5 && same(afterClose.get(3), 5, 5) && same(afterClose.get(4), 5, 10), "subpath after closepath");
        // Malformed data keeps the valid prefix.
        bounds(Svg.parsePath("M0 0 L10 10 L20"), 0, 0, 10, 10, "malformed tail");
        check(Svg.parsePath("L10 10").getCurrentPoint() == null, "path must start with moveto");
    }

    static void arcs() {
        // Semicircle with sweep=1 bulges to negative y (verified against rsvg-convert).
        Path2D semi = Svg.parsePath("M0,0 A50,50 0 0 1 100,0");
        bounds(semi, 0, -50, 100, 50, "semicircle arc");
        onCircle(semi, 50, 0, 50, "semicircle arc");
        // Radii too small are scaled up to fit the endpoints (spec F.6.6).
        bounds(Svg.parsePath("M0,0 A1,1 0 0 1 100,0"), 0, -50, 100, 50, "arc radius scaling");
        // Large-arc quarter circle: 270 degrees around (0,0) from (10,0) to (0,-10) the long way.
        Path2D large = Svg.parsePath("M10 0 A10 10 0 1 1 0 -10");
        bounds(large, -10, -10, 20, 20, "large arc");
        onCircle(large, 0, 0, 10, "large arc");
        // Rotated ellipse: rx=10, ry=20, rotated 90° gives a horizontal semi-axis of 20.
        bounds(Svg.parsePath("M0 0 A10 20 90 0 1 40 0"), 0, -10, 40, 10, "rotated arc");
        // Zero radius degrades to a straight line; identical endpoints draw nothing.
        List<double[]> line = segments(Svg.parsePath("M0 0 A0 5 0 0 1 10 10"));
        check(line.size() == 2 && line.get(1).length == 2 && same(line.get(1), 10, 10), "zero-radius arc is a line");
        check(segments(Svg.parsePath("M3 3 A5 5 0 0 1 3 3")).size() == 1, "degenerate arc omitted");
    }

    static void transforms() {
        maps(Svg.parseTransform("translate(10 20) scale(2)"), 1, 1, 12, 22, "translate+scale");
        maps(Svg.parseTransform("rotate(90 10 10)"), 20, 10, 10, 20, "rotate about centre");
        maps(Svg.parseTransform("rotate(-90)"), 1, 0, 0, -1, "rotate");
        maps(Svg.parseTransform("matrix(1,0,0,1,5,6)"), 0, 0, 5, 6, "matrix");
        maps(Svg.parseTransform("skewX(45)"), 0, 10, 10, 10, "skewX");
        maps(Svg.parseTransform("skewY(45)"), 10, 0, 10, 10, "skewY");
        maps(Svg.parseTransform("translate(1,2),scale(3)"), 1, 1, 4, 5, "comma separated list");
        maps(Svg.parseTransform("scale(2,3)translate(1)"), 1, 1, 4, 3, "unseparated list");
        maps(Svg.parseTransform(" matrix( 2 0 0 2 -1-1 ) "), 1, 1, 1, 1, "compact matrix numbers");
        check(Svg.parseTransform("translate(5) bogus(1)").isIdentity(), "invalid list is identity");
    }

    static void colours() {
        colour("gold", 0xffffd700);
        colour("#abc", 0xffaabbcc);
        colour("#abcd", 0xddaabbcc);
        colour("#11223344", 0x44112233);
        colour("RED", 0xffff0000);
        colour("rgb(255, 0, 0)", 0xffff0000);
        colour("rgba(0,0,255,.5)", 0x800000ff);
        colour("rgb(100%,50%,0%)", 0xffff8000);
        colour("rgb(0 128 0 / 25%)", 0x40008000);
        colour("hsl(120, 100%, 50%)", 0xff00ff00);
        colour("currentColor", 0x12345678);
        check(Svg.parseColor("none", 0) == null && Svg.parseColor("notacolour", 0) == null && Svg.parseColor("#12", 0) == null,
                "invalid colours");
    }

    static void gradients() throws IOException {
        Svg svg = Svg.parse("""
                <svg %s viewBox="0 0 10 10" color="#00ff00">
                  <defs>
                    <linearGradient id="base">
                      <stop offset="0" stop-color="#f00"/>
                      <stop offset="50%%" style="stop-color: rgba(0,0,255,.5)"/>
                      <stop offset="0.25" stop-color="currentColor" stop-opacity="25%%"/>
                      <stop offset="1.5" style="stop-color:white;stop-opacity:.5"/>
                    </linearGradient>
                    <radialGradient id="child" xlink:href="#base" r="1"/>
                    <linearGradient id="h" href="#child" x2="1"/>
                    <linearGradient id="empty"/>
                  </defs>
                  <rect width="10" height="10" fill="url(#h)"/>
                </svg>""".formatted(NS));
        List<Svg.Stop> expected = List.of(new Svg.Stop(0, 0xffff0000), new Svg.Stop(.5f, 0x800000ff),
                new Svg.Stop(.5f, 0x4000ff00), new Svg.Stop(1, 0x80ffffff));
        check(svg.stops("base", 0xff000000).equals(expected), "gradient stops: " + svg.stops("base", 0xff000000));
        check(svg.stops("child", 0xff000000).equals(expected), "xlink:href stop inheritance");
        check(svg.stops("h", 0xff000000).equals(expected), "chained href stop inheritance");
        check(svg.stops("empty", 0).isEmpty() && svg.stops("missing", 0).isEmpty(), "gradient without stops");

        BufferedImage img = svg.render(100, 100, 0xff000000);
        int left = img.getRGB(0, 50), quarter = img.getRGB(25, 50), right = img.getRGB(99, 50);
        check(near(alpha(left), 255, 6) && near(red(left), 255, 6) && near(blue(left), 0, 6), "gradient start colour " + hex(left));
        check(near(alpha(quarter), 191, 5), "gradient midpoint alpha " + hex(quarter));
        check(near(alpha(right), 128, 5) && near(red(right), 255, 8), "gradient end colour " + hex(right));

        // userSpaceOnUse + gradientTransform, radial with focus, percentage units in objectBoundingBox.
        Svg radial = Svg.parse("""
                <svg %s viewBox="0 0 20 20">
                  <radialGradient id="r" gradientUnits="userSpaceOnUse" cx="5" cy="5" r="5" gradientTransform="translate(5 5)">
                    <stop offset="0" stop-color="black"/><stop offset="1" stop-color="white"/>
                  </radialGradient>
                  <linearGradient id="v" x1="0%%" y1="0%%" x2="0%%" y2="100%%">
                    <stop stop-color="#000"/><stop offset="1" stop-color="#fff"/>
                  </linearGradient>
                  <rect width="20" height="20" fill="url(#r)"/>
                  <rect x="0" y="0" width="2" height="20" fill="url(#v)"/>
                </svg>""".formatted(NS));
        BufferedImage r = radial.render(20, 20, 0);
        check(red(r.getRGB(10, 10)) < 60 && red(r.getRGB(15, 10)) > 200 && red(r.getRGB(4, 4)) > 200, "radial gradient with gradientTransform");
        check(red(r.getRGB(0, 0)) < 20 && red(r.getRGB(0, 19)) > 230, "objectBoundingBox percentage gradient");
    }

    static void rendering() throws IOException {
        // Inherited style="" fill-rule, currentColor, aspect-ratio centring.
        String square = "M0 0H10V10H0Z M3 3H7V7H3Z";
        Svg evenodd = Svg.parse("<svg %s viewBox='0 0 10 10'><g style='fill-rule:evenodd;fill:currentColor'><path d='%s'/></g></svg>"
                .formatted(NS, square));
        BufferedImage e = evenodd.render(10, 10, 0xff336699);
        check(e.getRGB(5, 5) >>> 24 == 0 && e.getRGB(1, 1) == 0xff336699, "evenodd + currentColor");
        Svg nonzero = Svg.parse("<svg %s viewBox='0 0 10 10'><path d='%s'/></svg>".formatted(NS, square));
        check(nonzero.render(10, 10, 0).getRGB(5, 5) == 0xff000000, "nonzero default fill black");

        Svg wide = Svg.parse("<svg %s viewBox='0 0 20 10'><rect width='20' height='10' fill='#fff'/></svg>".formatted(NS));
        check(wide.viewWidth() == 20 && wide.viewHeight() == 10, "viewBox size");
        BufferedImage w = wide.render(20, 20, 0);
        check(alpha(w.getRGB(10, 2)) == 0 && alpha(w.getRGB(10, 10)) == 255 && alpha(w.getRGB(10, 17)) == 0, "xMidYMid meet");
        Svg sized = Svg.parse("<svg %s width='32px' height='16'/>".formatted(NS));
        check(sized.viewWidth() == 32 && sized.viewHeight() == 16, "width/height without viewBox");

        // Stroke inheritance from the root element, transforms on groups.
        Svg stroked = Svg.parse("""
                <svg %s viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
                  <g transform="translate(12 0)"><line x1="0" y1="4" x2="0" y2="20"/></g>
                </svg>""".formatted(NS));
        BufferedImage s = stroked.render(24, 24, 0xffffffff);
        check(alpha(s.getRGB(11, 12)) == 255 && alpha(s.getRGB(12, 12)) == 255 && alpha(s.getRGB(5, 12)) == 0, "inherited stroke");

        // clipPath (userSpaceOnUse and objectBoundingBox), group opacity, mask.
        Svg clipped = Svg.parse("""
                <svg %s viewBox="0 0 100 100">
                  <defs>
                    <clipPath id="c"><circle cx="50" cy="50" r="20"/></clipPath>
                    <clipPath id="b" clipPathUnits="objectBoundingBox"><rect width=".5" height="1"/></clipPath>
                    <mask id="m"><rect x="0" y="0" width="100" height="50" fill="white"/></mask>
                  </defs>
                  <rect width="100" height="100" fill="red" clip-path="url(#c)"/>
                </svg>""".formatted(NS));
        BufferedImage c = clipped.render(100, 100, 0);
        check(c.getRGB(50, 50) == 0xffff0000 && alpha(c.getRGB(5, 5)) == 0 && alpha(c.getRGB(50, 25)) == 0, "clip-path circle");
        Svg bbox = Svg.parse(("<svg %s viewBox='0 0 100 100'><defs><clipPath id='b' clipPathUnits='objectBoundingBox'>"
                + "<rect width='.5' height='1'/></clipPath></defs><rect x='20' y='0' width='60' height='100' clip-path='url(#b)'/></svg>")
                .formatted(NS));
        BufferedImage b = bbox.render(100, 100, 0);
        check(alpha(b.getRGB(30, 50)) == 255 && alpha(b.getRGB(70, 50)) == 0 && alpha(b.getRGB(10, 50)) == 0, "objectBoundingBox clip");
        Svg opacity = Svg.parse(("<svg %s viewBox='0 0 10 10'><g opacity='.5'><rect width='10' height='10'/>"
                + "<rect width='10' height='10'/></g><rect opacity='.5' width='1' height='1' fill='red' stroke='blue' stroke-width='0'/></svg>")
                .formatted(NS));
        BufferedImage o = opacity.render(10, 10, 0);
        check(near(alpha(o.getRGB(5, 5)), 128, 1), "group opacity composites as a layer " + hex(o.getRGB(5, 5)));
        Svg masked = Svg.parse(("<svg %s viewBox='0 0 100 100'><mask id='m'><rect width='100' height='50' fill='white'/></mask>"
                + "<rect width='100' height='100' fill='blue' mask='url(#m)'/></svg>").formatted(NS));
        BufferedImage m = masked.render(100, 100, 0);
        check(m.getRGB(50, 25) == 0xff0000ff && alpha(m.getRGB(50, 75)) == 0, "luminance mask");

        // Robustness: unknown elements, missing references, use, bad input.
        Svg odd = Svg.parse(("<svg %s viewBox='0 0 10 10'><title>t</title><text>hi</text><foo/><use href='#nope'/>"
                + "<rect id='r' width='2' height='2' fill='url(#missing) #0f0'/><use href='#r' x='5' y='5'/>"
                + "<path d='M0 0' fill='url(#nothing)'/></svg>").formatted(NS));
        BufferedImage u = odd.render(10, 10, 0);
        check(u.getRGB(1, 1) == 0xff00ff00 && u.getRGB(6, 6) == 0xff00ff00, "paint fallback and use");
        for (String bad : List.of("not xml", "<html/>", "<svg")) {
            try {
                Svg.parse(bad);
                throw new AssertionError("Accepted invalid document: " + bad);
            } catch (IOException expected) {
            }
        }
        try {
            Svg.parse("<!DOCTYPE svg [<!ENTITY x SYSTEM \"file:///etc/hostname\">]><svg " + NS + ">&x;</svg>").render(4, 4, 0);
        } catch (IOException rejected) {
            // Either rejected or parsed without resolving the external entity.
        }
    }

    // ---------------------------------------------------------------- assets

    static Font fonts(Path dir) throws Exception {
        Font label = null;
        for (String name : List.of("Inter-Regular.ttf", "Inter-Medium.ttf", "Inter-SemiBold.ttf", "JetBrainsMono-Regular.ttf")) {
            Font font = Font.createFont(Font.TRUETYPE_FONT, dir.resolve(name).toFile());
            check(font.canDisplayUpTo("Pointbridge…·→") == -1, name + " cannot display \"Pointbridge…·→\" (index "
                    + font.canDisplayUpTo("Pointbridge…·→") + ")");
            if (label == null) label = font;
        }
        check(Files.exists(dir.resolve("Inter-OFL.txt")) && Files.exists(dir.resolve("JetBrainsMono-OFL.txt")), "font licences");
        return label.deriveFont(11f);
    }

    /** Compares every icon against rsvg-convert at 64×64 (currentColor white). */
    static String fidelity(List<Path> icons, Path work) throws Exception {
        for (Path icon : icons) {
            Svg svg = Svg.load(icon);
            check(svg.viewWidth() == svg.viewHeight(), icon + " is not square; reference comparison assumes square icons");
            BufferedImage img = svg.render(64, 64, 0xffffffff);
            long covered = 0;
            for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) if (alpha(img.getRGB(x, y)) > 0) covered++;
            check(covered > 40, icon + " rendered (almost) nothing: " + covered + " pixels");
        }
        if (!onPath("rsvg-convert")) {
            System.out.println("NOTE: rsvg-convert not on PATH; skipping reference fidelity comparison");
            return "fidelity skipped (no rsvg-convert)";
        }
        Files.createDirectories(work);
        Path css = work.resolve("white.css");
        Files.writeString(css, "svg { color: #ffffff; }\n");
        List<String> failures = new ArrayList<>();
        String worstName = "";
        double worst = -1;
        for (Path icon : icons) {
            String name = icon.getParent().getFileName() + "-" + icon.getFileName().toString().replace(".svg", "");
            Path ref = work.resolve(name + ".png");
            Process p = new ProcessBuilder("rsvg-convert", "-w", "64", "-h", "64", "-s", css.toString(), "-o", ref.toString(),
                    icon.toString()).redirectErrorStream(true).start();
            String log = new String(p.getInputStream().readAllBytes());
            if (p.waitFor() != 0) throw new AssertionError("rsvg-convert failed for " + icon + ": " + log);
            BufferedImage theirs = ImageIO.read(ref.toFile());
            BufferedImage mine = Svg.load(icon).render(64, 64, 0xffffffff);
            ImageIO.write(mine, "png", work.resolve(name + ".mine.png").toFile());
            double[] mad = meanAbsoluteDifference(mine, theirs);
            double max = Math.max(mad[0], Math.max(mad[1], Math.max(mad[2], mad[3])));
            if (max > worst) { worst = max; worstName = name; }
            if (max > FIDELITY_LIMIT) {
                failures.add(String.format("%s A=%.2f R=%.2f G=%.2f B=%.2f", name, mad[0], mad[1], mad[2], mad[3]));
            }
        }
        if (!failures.isEmpty()) throw new AssertionError("Fidelity vs rsvg-convert above " + FIDELITY_LIMIT + "/255: " + failures);
        return String.format("fidelity vs rsvg-convert worst %s %.2f/255", worstName, worst);
    }

    /** Per-channel MAD: alpha, then premultiplied R, G, B (colour under near-zero alpha is meaningless). */
    static double[] meanAbsoluteDifference(BufferedImage a, BufferedImage b) {
        check(a.getWidth() == b.getWidth() && a.getHeight() == b.getHeight(), "reference size mismatch");
        double[] sum = new double[4];
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                int p = a.getRGB(x, y), q = b.getRGB(x, y);
                double pa = alpha(p) / 255.0, qa = alpha(q) / 255.0;
                sum[0] += Math.abs(alpha(p) - alpha(q));
                sum[1] += Math.abs(red(p) * pa - red(q) * qa);
                sum[2] += Math.abs(green(p) * pa - green(q) * qa);
                sum[3] += Math.abs(blue(p) * pa - blue(q) * qa);
            }
        }
        int n = a.getWidth() * a.getHeight();
        for (int i = 0; i < 4; i++) sum[i] /= n;
        return sum;
    }

    /** Every icon at 16, 24 and 48 px, white currentColor on #161616, labelled with its file name. */
    static void contactSheet(List<Path> icons, Font font, Path file) throws IOException {
        int columns = 6, cellW = 210, cellH = 84, pad = 12;
        int rows = (icons.size() + columns - 1) / columns;
        BufferedImage sheet = new BufferedImage(columns * cellW + pad * 2, rows * cellH + pad * 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sheet.createGraphics();
        try {
            g.setColor(new Color(0x161616));
            g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setFont(font);
            for (int i = 0; i < icons.size(); i++) {
                Path icon = icons.get(i);
                Svg svg = Svg.load(icon);
                int x = pad + (i % columns) * cellW, y = pad + (i / columns) * cellH;
                int baseline = y + 48;
                int cx = x + 4;
                for (int size : new int[] {16, 24, 48}) {
                    g.drawImage(svg.render(size, size, 0xffffffff), cx, baseline - size, null);
                    cx += size + 12;
                }
                g.setColor(new Color(0x9a9a9a));
                g.drawString(icon.getParent().getFileName() + "/" + icon.getFileName(), x + 4, baseline + 20);
            }
        } finally {
            g.dispose();
        }
        Files.createDirectories(file.getParent());
        ImageIO.write(sheet, "png", file.toFile());
    }

    // ---------------------------------------------------------------- helpers

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static boolean near(double a, double b, double eps) {
        return Math.abs(a - b) <= eps;
    }

    static void numbers(String s, double... expected) {
        double[] got = Svg.parseNumbers(s);
        boolean ok = got.length == expected.length;
        for (int i = 0; ok && i < got.length; i++) ok = near(got[i], expected[i], 1e-9);
        check(ok, "parseNumbers(\"" + s + "\") = " + java.util.Arrays.toString(got));
    }

    static void colour(String s, int argb) {
        Integer got = Svg.parseColor(s, 0x12345678);
        check(got != null && got == argb, "parseColor(\"" + s + "\") = " + (got == null ? "null" : hex(got)));
    }

    static void bounds(Path2D p, double x, double y, double w, double h, String what) {
        Rectangle2D b = p.getBounds2D();
        check(near(b.getX(), x, 1e-3) && near(b.getY(), y, 1e-3) && near(b.getWidth(), w, 1e-3) && near(b.getHeight(), h, 1e-3),
                what + " bounds " + b);
    }

    static void onCircle(Path2D p, double cx, double cy, double r, String what) {
        double[] c = new double[6];
        for (PathIterator it = p.getPathIterator(null, 0.001); !it.isDone(); it.next()) {
            it.currentSegment(c);
            double d = Math.hypot(c[0] - cx, c[1] - cy);
            check(near(d, r, r * 1e-3), what + " deviates from circle: " + d);
        }
    }

    static void maps(AffineTransform t, double x, double y, double ex, double ey, String what) {
        Point2D p = t.transform(new Point2D.Double(x, y), null);
        check(near(p.getX(), ex, 1e-9) && near(p.getY(), ey, 1e-9), what + " mapped to " + p);
    }

    /** Path segments as coordinate arrays (moveTo/lineTo: 2, quadTo: 4, curveTo: 6, close: 0). */
    static List<double[]> segments(Path2D p) {
        List<double[]> out = new ArrayList<>();
        double[] c = new double[6];
        for (PathIterator it = p.getPathIterator(null); !it.isDone(); it.next()) {
            int type = it.currentSegment(c);
            int n = switch (type) {
                case PathIterator.SEG_MOVETO, PathIterator.SEG_LINETO -> 2;
                case PathIterator.SEG_QUADTO -> 4;
                case PathIterator.SEG_CUBICTO -> 6;
                default -> 0;
            };
            out.add(java.util.Arrays.copyOf(c, n));
        }
        return out;
    }

    static boolean same(double[] got, double... expected) {
        if (got.length != expected.length) return false;
        for (int i = 0; i < got.length; i++) if (!near(got[i], expected[i], 1e-9)) return false;
        return true;
    }

    static boolean sameSegments(List<double[]> a, List<double[]> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!same(a.get(i), b.get(i))) return false;
        return true;
    }

    static boolean onPath(String exe) {
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String dir : path.split(File.pathSeparator)) if (Files.isExecutable(Path.of(dir, exe))) return true;
        return false;
    }

    static int alpha(int argb) { return argb >>> 24; }
    static int red(int argb) { return (argb >> 16) & 255; }
    static int green(int argb) { return (argb >> 8) & 255; }
    static int blue(int argb) { return argb & 255; }
    static String hex(int argb) { return String.format("#%08x", argb); }
}
