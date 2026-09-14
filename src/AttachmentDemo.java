import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Demo attachments for the smoke render and POINTBRIDGE_DEMO=remote (never saved to a project): generated screenshots
 * of a checkout page, a short test video when ffmpeg is installed and a test log, posted into the demo chats. One agent
 * reply shares its pictures through ATTACH lines, read exactly as a real reply is.
 */
final class AttachmentDemo {
    /** Where the pictures went, a picture to open in the viewer, and files to leave waiting in a composer. */
    record Seeded(String key, Attachments.Attachment picture, List<Attachments.Attachment> pending) {}

    private AttachmentDemo() {}

    static Seeded seed(GpuWorkspace app, boolean video) throws IOException {
        Attachments store = app.attachments;
        Conversations c = app.conversations;
        long now = System.currentTimeMillis();
        String direct = Conversations.agentKey("ui"), main = Conversations.bubbleKey("b1");

        Attachments.Attachment phone = store.saveImage(checkout(false, true), "checkout-phone.png");
        post(c, direct, "user", "The checkout page on my phone: the pay button is cut off and the header takes half the screen.", Conversations.Kind.TEXT, now - 7 * 60_000, List.of(phone));

        Path temp = Files.createTempDirectory("pointbridge-demo-share-");
        try {
            ImageIO.write(checkout(false, false), "png", temp.resolve("checkout-before.png").toFile());
            ImageIO.write(checkout(true, false), "png", temp.resolve("checkout-after.png").toFile());
            Attachments.Shared reply = store.extract("""
                    Fixed both in src/checkout.css: the header is 56 px now and the pay button stays above the fold. Before and after at 1280 wide:
                    ATTACH: checkout-before.png
                    - `ATTACH: checkout-after.png`""", temp);
            post(c, direct, "ui", reply.text(), Conversations.Kind.TEXT, now - 4 * 60_000, reply.files());
        } finally {
            Attachments.deleteTree(temp);
        }

        List<Attachments.Attachment> report = new ArrayList<>();
        if (video) {
            Path clip = Files.createTempFile("pointbridge-demo-", ".mp4");
            try {
                byte[] ok = Attachments.run(List.of("ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=960x540:rate=30", "-t", "3",
                        "-pix_fmt", "yuv420p", "-movflags", "+faststart", clip.toString()), 30, 1000);
                if (ok != null && Files.size(clip) > 0) {
                    Path named = clip.resolveSibling("checkout-flow.mp4");
                    Files.move(clip, named, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    report.add(store.importFile(named));
                    Files.deleteIfExists(named);
                }
            } finally {
                Files.deleteIfExists(clip);
            }
        }
        report.add(store.save(testLog().getBytes(StandardCharsets.UTF_8), "checkout-tests.log"));
        post(c, main, "bubble:b2", "- Checkout header and pay button fixed (src/checkout.css)\n- Recorded the flow on a 390 px viewport\n- Tests pass; the log is attached",
                Conversations.Kind.REPORT, now - 60_000, report);

        List<Attachments.Attachment> pending = List.of(
                store.saveImage(crop(checkout(true, true), 0, 0, 780, 420), "header-closeup.png"),
                store.save("# Checkout follow-ups\n\n- Promo code field\n- Apple Pay button\n".getBytes(StandardCharsets.UTF_8), "follow-ups.md"));
        return new Seeded(direct, phone, pending);
    }

    /** The simulated run's report, sharing a picture through an ATTACH line the way a real agent does. */
    static Attachments.Shared report(GpuWorkspace app, String text) {
        try {
            Path dir = Files.createTempDirectory("pointbridge-demo-share-");
            try {
                ImageIO.write(checkout(true, false), "png", dir.resolve("settings-after.png").toFile());
                return app.attachments.extract(text + "\nATTACH: settings-after.png", dir);
            } finally {
                Attachments.deleteTree(dir);
            }
        } catch (IOException e) {
            return new Attachments.Shared(text, List.of());
        }
    }

    private static void post(Conversations c, String key, String author, String text, Conversations.Kind kind, long at, List<Attachments.Attachment> files) {
        c.thread(key).messages.add(new Conversations.Message(author, text, kind, at, -10, files));
    }

    private static String testLog() {
        return """
                > checkout@1.4.0 test
                > vitest run

                 ✓ src/checkout/cart.test.ts (12 tests) 41ms
                 ✓ src/checkout/pay-button.test.ts (6 tests) 18ms
                 ✓ src/checkout/header.test.ts (4 tests) 9ms

                 Test Files  3 passed (3)
                      Tests  22 passed (22)
                   Duration  1.12s
                """;
    }

    private static BufferedImage crop(BufferedImage image, int x, int y, int w, int h) {
        return image.getSubimage(x, y, Math.min(w, image.getWidth() - x), Math.min(h, image.getHeight() - y));
    }

    /** A plausible checkout page: on a phone (780 × 1688, 2×) or a laptop (1280 × 800); {@code fixed} has the short header. */
    static BufferedImage checkout(boolean fixed, boolean phone) {
        int w = phone ? 780 : 1280, h = phone ? 1688 : 800;
        float s = phone ? 2 : 1;
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0xf6f5f2));
        g.fillRect(0, 0, w, h);
        int header = Math.round((fixed ? 56 : phone ? 380 : 150) * s);
        g.setColor(new Color(0x1f2937));
        g.fillRect(0, 0, w, header);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(20 * s)));
        g.drawString("northwind", 20 * s, Math.min(header - 18 * s, 36 * s));
        if (!fixed) {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(13 * s)));
            g.setColor(new Color(0x9ca3af));
            g.drawString("Free shipping on orders over $50", 20 * s, 66 * s);
        }
        int col = phone ? w : Math.round(w * .62f);
        int y = header + Math.round(28 * s);
        g.setColor(new Color(0x111827));
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(24 * s)));
        g.drawString("Checkout", 20 * s, y + 22 * s);
        y += Math.round(48 * s);
        String[][] items = {{"Linen overshirt", "M, sand", "$48.00"}, {"Canvas tote", "One size", "$18.00"}, {"Wool socks", "Pack of 3", "$16.00"}};
        int[] swatches = {0xd6c7a1, 0x8a9a7b, 0x6b7280};
        for (int i = 0; i < items.length; i++) {
            g.setColor(Color.WHITE);
            g.fill(new RoundRectangle2D.Float(16 * s, y, col - 32 * s, 84 * s, 14 * s, 14 * s));
            g.setColor(new Color(swatches[i]));
            g.fill(new RoundRectangle2D.Float(28 * s, y + 12 * s, 60 * s, 60 * s, 10 * s, 10 * s));
            g.setColor(new Color(0x111827));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(15 * s)));
            g.drawString(items[i][0], 104 * s, y + 36 * s);
            g.setColor(new Color(0x6b7280));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(13 * s)));
            g.drawString(items[i][1], 104 * s, y + 58 * s);
            g.setColor(new Color(0x111827));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(15 * s)));
            FontMetrics fm = g.getFontMetrics();
            g.drawString(items[i][2], col - 32 * s - fm.stringWidth(items[i][2]), y + 36 * s);
            y += Math.round(96 * s);
        }
        int summaryX = phone ? 0 : col, summaryY = phone ? y + Math.round(8 * s) : header + Math.round(76 * s);
        int summaryW = phone ? w : w - col;
        g.setColor(new Color(0x111827));
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(14 * s)));
        g.drawString("Subtotal", summaryX + 20 * s, summaryY + 20 * s);
        g.drawString("Shipping", summaryX + 20 * s, summaryY + 48 * s);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(17 * s)));
        g.drawString("Total", summaryX + 20 * s, summaryY + 84 * s);
        FontMetrics fm = g.getFontMetrics();
        g.drawString("$82.00", summaryX + summaryW - 20 * s - fm.stringWidth("$82.00"), summaryY + 84 * s);
        // Unfixed on a phone, the pay button runs off the bottom of the screen.
        int buttonY = fixed || !phone ? summaryY + Math.round(104 * s) : h - Math.round(26 * s);
        g.setColor(new Color(0x16a34a));
        g.fill(new RoundRectangle2D.Float(summaryX + 16 * s, buttonY, summaryW - 32 * s, 52 * s, 14 * s, 14 * s));
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(17 * s)));
        fm = g.getFontMetrics();
        g.drawString("Pay $82.00", summaryX + (summaryW - fm.stringWidth("Pay $82.00")) / 2f, buttonY + 33 * s);
        g.dispose();
        return image;
    }
}
