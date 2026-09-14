import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/**
 * Marked-up feedback on an image (REMOTE.md {@code /v1/feedback}): numbered boxes drawn onto a copy of the picture, and
 * the notes written out with each box's region in the image's pixels so an agent can act on coordinates without
 * re-reading the picture. The desktop viewer and the phone go through the same two functions.
 */
final class Feedback {
    static final int MAX_MARKS = 50, MAX_NOTE = 2000;
    /** Box and tag colour: a saturated rose that reads on light pages and dark ones. */
    static final int COLOUR = 0xffff3d6e;

    /** A region in image pixels and what should change there. */
    record Mark(int x, int y, int w, int h, String note) {}

    private Feedback() {}

    /** The mark kept inside a {@code width} × {@code height} image (at least 1 × 1), or null when it misses the image entirely. */
    static Mark clamp(Mark m, int width, int height) {
        int x0 = Math.max(0, Math.min(m.x(), m.x() + m.w())), y0 = Math.max(0, Math.min(m.y(), m.y() + m.h()));
        int x1 = Math.min(width, Math.max(m.x(), m.x() + m.w())), y1 = Math.min(height, Math.max(m.y(), m.y() + m.h()));
        if (x0 >= width || y0 >= height || x1 <= 0 || y1 <= 0) return null;
        String note = m.note() == null ? "" : m.note().strip();
        if (note.length() > MAX_NOTE) note = note.substring(0, MAX_NOTE);
        return new Mark(x0, y0, Math.max(1, x1 - x0), Math.max(1, y1 - y0), note);
    }

    /**
     * The message an agent gets: the optional text, then "Feedback on name:" and one line per mark,
     * {@code 1. x,y wxh: note}.
     */
    static String text(String message, String name, List<Mark> marks) {
        StringBuilder b = new StringBuilder();
        if (message != null && !message.isBlank()) b.append(message.strip()).append("\n\n");
        b.append("Feedback on ").append(name).append(" (numbered boxes on the attached image; regions are x,y widthxheight in its pixels):");
        for (int i = 0; i < marks.size(); i++) {
            Mark m = marks.get(i);
            String note = m.note() == null || m.note().isBlank() ? "(no note)" : m.note().strip().replaceAll("\\s*\\R\\s*", " ");
            b.append('\n').append(i + 1).append(". ").append(m.x()).append(',').append(m.y()).append(' ').append(m.w()).append('x').append(m.h()).append(": ").append(note);
        }
        return b.toString();
    }

    /** Stroke width in image pixels for boxes on an image this size. */
    static int stroke(int width, int height) { return Math.max(2, Math.round(Math.max(width, height) / 480f)); }

    /** A numbered tag's square side in image pixels. */
    static int tagSize(int width, int height) { return Math.max(18, stroke(width, height) * 9); }

    /**
     * Where mark {@code m}'s tag goes: just above its top-left corner when there is room, else inside it; always inside
     * the image. {x, y, side}.
     */
    static int[] tag(Mark m, int width, int height) {
        int side = Math.min(tagSize(width, height), Math.min(width, height));
        int x = Math.max(0, Math.min(width - side, m.x()));
        int y = m.y() - side >= 0 ? m.y() - side : m.y();
        y = Math.max(0, Math.min(height - side, y));
        return new int[]{x, y, side};
    }

    /** A copy of {@code source} with every mark drawn as an outlined box and a filled, numbered square tag. */
    static BufferedImage render(BufferedImage source, List<Mark> marks) {
        int w = source.getWidth(), h = source.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(source, 0, 0, null);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        int stroke = stroke(w, h);
        Color colour = new Color(COLOUR, true);
        for (int i = 0; i < marks.size(); i++) {
            Mark m = marks.get(i);
            // A thin dark halo under the box keeps it visible on pages the same colour as the box.
            g.setStroke(new BasicStroke(stroke + 2f));
            g.setColor(new Color(0, 0, 0, 90));
            g.drawRect(m.x() + stroke / 2, m.y() + stroke / 2, Math.max(1, m.w() - stroke), Math.max(1, m.h() - stroke));
            g.setStroke(new BasicStroke(stroke));
            g.setColor(colour);
            g.drawRect(m.x() + stroke / 2, m.y() + stroke / 2, Math.max(1, m.w() - stroke), Math.max(1, m.h() - stroke));
            int[] tag = tag(m, w, h);
            g.setColor(colour);
            g.fillRect(tag[0], tag[1], tag[2], tag[2]);
            String label = String.valueOf(i + 1);
            Font font = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(10, Math.round(tag[2] * (label.length() > 1 ? .52f : .64f))));
            g.setFont(font);
            FontMetrics fm = g.getFontMetrics();
            g.setColor(Color.WHITE);
            g.drawString(label, tag[0] + (tag[2] - fm.stringWidth(label)) / 2f, tag[1] + (tag[2] - fm.getHeight()) / 2f + fm.getAscent());
        }
        g.dispose();
        return out;
    }

    /** The stored marked-up copy and the marks as drawn (kept inside the image; marks that missed it are dropped). */
    record Marked(Attachments.Attachment image, List<Mark> marks) {}

    /**
     * Draws {@code marks} onto a copy of an image attachment and stores the copy as a new attachment. Throws when the
     * attachment isn't a readable image or no mark lands on it. Slow for big images: never call it on the UI thread.
     */
    static Marked markUp(Attachments store, Attachments.Attachment source, List<Mark> marks) throws java.io.IOException {
        if (source == null || !source.image()) throw new java.io.IOException("feedback needs an image");
        if ((long) source.w() * source.h() > 120_000_000L) throw new java.io.IOException("that image is too large to mark up");
        BufferedImage image = Attachments.readImage(store.path(source), 1 << 20);
        if (image == null) throw new java.io.IOException("the image couldn't be read");
        List<Mark> kept = new ArrayList<>();
        for (Mark m : marks) {
            Mark c = clamp(m, image.getWidth(), image.getHeight());
            if (c != null) kept.add(c);
        }
        if (kept.isEmpty()) throw new java.io.IOException("no mark is inside the image");
        Attachments.Attachment saved = store.saveImage(render(image, kept), markedName(source.name()));
        return new Marked(saved, List.copyOf(kept));
    }

    /** "shot.png" → "shot-feedback.png". */
    static String markedName(String name) {
        int dot = name.lastIndexOf('.');
        return (dot > 0 ? name.substring(0, dot) : name) + "-feedback.png";
    }
}
