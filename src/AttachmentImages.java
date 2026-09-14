import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.List;

/**
 * Attachment pictures as GL textures: chat thumbnails (cropped to the cell they fill, with their rounded corners
 * baked in so they sit flush in a message bubble) and full images for the viewer. Decoding runs on a virtual thread
 * and the upload happens on the UI thread; until then callers get null and draw a placeholder. UI thread only.
 */
final class AttachmentImages {
    record Image(int texture, int width, int height) {}

    private static final int LIMIT = 96, FULL_SIDE = 4096;
    private final GpuWorkspace app;
    private final LinkedHashMap<String, Image> ready = new LinkedHashMap<>(32, .75f, true);
    private final Set<String> loading = new HashSet<>();
    private final Map<String, Double> failed = new HashMap<>();
    /** Decode on the calling thread: the offscreen smoke render has no loop to hand results back to. */
    boolean synchronous;

    AttachmentImages(GpuWorkspace app) { this.app = app; }

    /**
     * A thumbnail for a {@code w} × {@code h} cell in UI units: at least that many device pixels, centre-cropped to the
     * cell's shape, with corners of {@code radius} units. Null while it loads or when there is no picture.
     */
    Image thumbnail(Attachments.Attachment a, float w, float h, float radius) {
        float scale = app.gpu.pixelScale();
        int px = Attachments.thumbnailSizeFor(Math.round(Math.max(w, h) * scale));
        // Shape and radius are quantised so a panel resize by a pixel doesn't reload every picture.
        int aspect = Math.round(w / Math.max(1, h) * 100), corner = Math.round(radius / Math.max(1, w) * 400);
        String key = a.id() + "@" + px + "/" + aspect + "/" + corner;
        return get(key, () -> {
            byte[] jpeg = app.attachments.thumbnail(a.id(), px);
            if (jpeg == null) return null;
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpeg));
            return image == null ? null : shape(image, aspect / 100f, corner / 400f);
        });
    }

    /** The whole picture (at most 4096 px on its longer side) for the viewer, or null while it loads. */
    Image full(Attachments.Attachment a) {
        return get(a.id() + "@full", () -> app.attachments.image(a, FULL_SIDE));
    }

    /** A picture that is already decoded, without starting a load. */
    Image cachedFull(Attachments.Attachment a) { return ready.get(a.id() + "@full"); }

    private interface Decode { BufferedImage run() throws Exception; }

    private Image get(String key, Decode decode) {
        Image image = ready.get(key);
        if (image != null) return image;
        if (loading.contains(key)) return null;
        Double failedAt = failed.get(key);
        if (failedAt != null && app.ui.time - failedAt < 30) return null;
        loading.add(key);
        if (synchronous) {
            BufferedImage decoded = null;
            try { decoded = decode.run(); } catch (Exception ignored) { /* stays a placeholder */ }
            return finish(key, decoded);
        }
        Thread.ofVirtual().name("pointbridge-thumbnail").start(() -> {
            BufferedImage decoded = null;
            try { decoded = decode.run(); } catch (Exception | OutOfMemoryError ignored) { /* stays a placeholder */ }
            BufferedImage result = decoded;
            app.post(() -> finish(key, result));
        });
        return null;
    }

    private Image finish(String key, BufferedImage decoded) {
        loading.remove(key);
        if (decoded == null) {
            failed.put(key, app.ui == null ? 0 : app.ui.time);
            return null;
        }
        Image image = new Image(app.gpu.texture(decoded, true, 1), decoded.getWidth(), decoded.getHeight());
        ready.put(key, image);
        // Full pictures are big: keep the last two; thumbnails, the last LIMIT used.
        List<String> fulls = ready.keySet().stream().filter(k -> k.endsWith("@full")).toList();
        for (int i = 0; i < fulls.size() - 2; i++) app.gpu.deleteTexture(ready.remove(fulls.get(i)).texture());
        while (ready.size() > LIMIT) {
            var eldest = ready.entrySet().iterator().next();
            app.gpu.deleteTexture(eldest.getValue().texture());
            ready.remove(eldest.getKey());
        }
        return image;
    }

    /** Centre-crops to {@code aspect} (width / height) and rounds the corners by {@code corner} × width, anti-aliased. */
    static BufferedImage shape(BufferedImage source, float aspect, float corner) {
        int sw = source.getWidth(), sh = source.getHeight();
        int cw = sw, ch = sh;
        if (aspect > 0) {
            if (sw / (float) sh > aspect) cw = Math.max(1, Math.round(sh * aspect));
            else ch = Math.max(1, Math.round(sw / aspect));
        }
        BufferedImage out = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        float r = corner * cw * 2;
        if (r > .5f) {
            g.setColor(Color.WHITE);
            g.fill(new RoundRectangle2D.Float(0, 0, cw, ch, r, r));
            g.setComposite(AlphaComposite.SrcIn);
        }
        g.drawImage(source, -(sw - cw) / 2, -(sh - ch) / 2, null);
        g.dispose();
        return out;
    }

    void close() {
        for (Image image : ready.values()) app.gpu.deleteTexture(image.texture());
        ready.clear();
    }
}
