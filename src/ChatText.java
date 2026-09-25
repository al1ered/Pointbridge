import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Selecting the chat's text. The chat draws its words itself, so there is nothing for the system to
 * select: this keeps a note of every run of text as it is drawn, works out which character a point
 * lands on, and hands back the rectangle to paint behind the glyphs.
 *
 * <p>A place in the text is a {@link Spot}: which item (a message, a service note, a live turn, the
 * question card), which run inside it, and which character. A run's key comes from the content's own
 * coordinates — which part of the item, then two levels of index — never from the order things were
 * drawn, so a selection stays where it is while the view scrolls and draws only what shows. Copying
 * reads the text from the layout instead of from what was drawn, so runs scrolled out of view still
 * come out whole.
 */
final class ChatText {
    /** Measures text the way the renderer does (a stand-in in tests). */
    interface Measure { float width(String text, float size, int face); }

    /** A run of text and where the last frame put it. */
    record Run(int item, long key, String text, float x, float y, float h, float w, float size, int face, boolean breakAfter) {}

    /** A character in the chat: which item, which run in it, which character in that. */
    record Spot(int item, long run, int ch) implements Comparable<Spot> {
        public int compareTo(Spot o) {
            if (item != o.item) return Integer.compare(item, o.item);
            if (run != o.run) return Long.compare(run, o.run);
            return Integer.compare(ch, o.ch);
        }
    }

    /** One run's text as the chat shows it, for copying. */
    record Frag(int item, long key, String text, boolean breakAfter) {}

    /** Characters that hold a word together, and those a word doesn't end on. */
    private static final String EXTRA = "_-./~:@%+=#'", EDGE = "-./:@%+=#'";
    /** How long a second click still counts as a double click. */
    private static final double AGAIN = .4;

    private final Measure measure;
    private List<Run> runs = new ArrayList<>(), shown = new ArrayList<>();
    private int item = -1;
    private Spot anchor, head, from, to;
    private boolean selecting, dragged;
    private float clipTop = Float.NEGATIVE_INFINITY, clipBottom = Float.POSITIVE_INFINITY;
    private int clicks;
    private double lastClick = -10;
    private Spot lastSpot;

    ChatText(Measure measure) { this.measure = measure; }

    /** Packs a run's key: which part of its item, then two levels of content index. */
    static long key(int section, int a, int b, int c) {
        return (long) clamp(section) << 48 | (long) clamp(a) << 32 | (long) clamp(b) << 16 | clamp(c);
    }

    private static int clamp(int v) { return Math.max(0, Math.min(0xffff, v)); }

    /** Which part of its item a run belongs to. */
    private static int section(long key) { return (int) (key >>> 48); }

    // ── Recording ─────────────────────────────────────────────────────────

    /** A new frame: what was drawn last time becomes what points are tested against. */
    void frame() {
        List<Run> swap = shown;
        shown = runs;
        runs = swap;
        runs.clear();
        item = -1;
        clipTop = Float.NEGATIVE_INFINITY;
        clipBottom = Float.POSITIVE_INFINITY;
    }

    /** Runs recorded until the next call are clipped to this band, as the drawing is: nothing outside it is there to hit. */
    void clip(float top, float bottom) {
        clipTop = top;
        clipBottom = bottom;
    }

    /** Everything recorded until the next call belongs to item {@code ordinal} (its place in the message list). */
    void item(int ordinal) { item = ordinal; }

    /**
     * Notes a run of text about to be drawn and returns {@code {x0, x1}} of the highlight to paint behind it,
     * or null when none of it is selected.
     */
    float[] record(long key, String text, float x, float y, float h, float size, int face, boolean breakAfter) {
        if (text == null || text.isEmpty() || item < 0) return null;
        if (y + h <= clipTop || y >= clipBottom) return null; // clipped away: not drawn, so not selectable either
        float w = measure.width(text, size, face);
        runs.add(new Run(item, key, text, x, y, h, w, size, face, breakAfter));
        if (!has()) return null;
        Spot s = start(), e = end();
        if (item < s.item() || item > e.item()) return null;
        if (item == s.item() && key < s.run() || item == e.item() && key > e.run()) return null;
        int a = item == s.item() && key == s.run() ? Math.min(s.ch(), text.length()) : 0;
        int b = item == e.item() && key == e.run() ? Math.min(e.ch(), text.length()) : text.length();
        if (b <= a) return null;
        float x0 = x + measure.width(text.substring(0, a), size, face);
        float x1 = x + measure.width(text.substring(0, b), size, face);
        // A selection that carries on past this run reaches a little further, so the line break shows.
        boolean more = e.item() > item || e.run() > key;
        return new float[]{x0, more ? x1 + 7 : x1}; // 7 is the gap a bullet marker leaves, so a list reads as one band
    }

    // ── The selection ─────────────────────────────────────────────────────

    boolean has() { return anchor != null && head != null && !anchor.equals(head); }
    boolean selecting() { return selecting; }
    Spot start() { return anchor.compareTo(head) <= 0 ? anchor : head; }
    Spot end() { return anchor.compareTo(head) <= 0 ? head : anchor; }

    /** Drops the selection; the click history stays, so a double click still counts as one. */
    void clear() {
        anchor = head = from = to = null;
        selecting = dragged = false;
    }

    /** Whether a point is over words (the pointer turns into an I-beam there). */
    boolean overText(float mx, float my) {
        for (Run r : shown) if (mx >= r.x() - 2 && mx <= r.x() + r.w() + 2 && my >= r.y() && my <= r.y() + r.h()) return true;
        return false;
    }

    /** The character under a point, from the runs the last frame drew. */
    Spot spotAt(float mx, float my) {
        if (shown.isEmpty()) return null;
        Run first = shown.getFirst(), lastRun = shown.getLast();
        if (my < first.y()) return new Spot(first.item(), first.key(), 0);
        if (my > lastRun.y() + lastRun.h()) return new Spot(lastRun.item(), lastRun.key(), lastRun.text().length());
        Run best = null;
        float bestD = Float.MAX_VALUE;
        for (Run r : shown) {
            float dy = my < r.y() ? r.y() - my : my > r.y() + r.h() ? my - r.y() - r.h() : 0;
            float dx = mx < r.x() ? r.x() - mx : mx > r.x() + r.w() ? mx - r.x() - r.w() : 0;
            float d = dy * 4000 + dx; // the right line first, then the nearest run on it
            if (d < bestD) { bestD = d; best = r; }
        }
        return best == null ? null : new Spot(best.item(), best.key(), charAt(best, mx));
    }

    /** Which character boundary of {@code r} a point is nearest. */
    private int charAt(Run r, float mx) {
        String t = r.text();
        if (mx <= r.x()) return 0;
        if (mx >= r.x() + r.w()) return t.length();
        int lo = 0, hi = t.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (r.x() + measure.width(t.substring(0, mid), r.size(), r.face()) <= mx) lo = mid; else hi = mid - 1;
        }
        if (lo < t.length()) {
            float left = measure.width(t.substring(0, lo), r.size(), r.face());
            float right = measure.width(t.substring(0, lo + 1), r.size(), r.face());
            if (mx - (r.x() + left) > r.x() + right - mx) lo++;
        }
        return lo;
    }

    /**
     * A press in the chat: starts a selection, or extends one with Shift. A second click takes the word
     * under it and a third the whole paragraph, as in the code editor.
     */
    void press(float mx, float my, boolean shift, double time) {
        Spot at = spotAt(mx, my);
        if (at == null) {
            // Nothing to select here (the list of chats): the click history goes too, so the next one counts as a first.
            clear();
            clicks = 1;
            lastSpot = null;
            return;
        }
        if (shift && anchor != null) {
            head = at;
            selecting = true;
            dragged = true;
            clicks = 1;
            lastClick = time;
            lastSpot = at;
            return;
        }
        boolean again = lastSpot != null && lastSpot.item() == at.item() && lastSpot.run() == at.run() && Math.abs(lastSpot.ch() - at.ch()) <= 1;
        clicks = time - lastClick < AGAIN && again ? clicks % 3 + 1 : 1;
        lastClick = time;
        lastSpot = at;
        selecting = true;
        dragged = false;
        Spot[] range = clicks == 2 ? wordRange(at) : clicks == 3 ? lineRange(at) : null;
        if (range != null) {
            anchor = from = range[0];
            head = to = range[1];
            return;
        }
        anchor = head = from = to = at;
    }

    /** The mouse moved (or the view scrolled) while pressed: the selection follows it. */
    void drag(float mx, float my) {
        if (!selecting) return;
        Spot at = spotAt(mx, my);
        if (at == null) return;
        Spot[] range = clicks == 2 ? wordRange(at) : clicks == 3 ? lineRange(at) : null;
        if (range == null) head = at;
        else if (at.compareTo(from) < 0) { anchor = to; head = range[0]; }
        else { anchor = from; head = range[1]; }
        if (!Objects.equals(anchor, head)) dragged = true;
    }

    /** Lets go: a plain click with no drag clears the selection. Returns whether the click should be swallowed. */
    boolean release() {
        boolean swallow = selecting && (dragged || clicks >= 2) && has();
        selecting = false;
        if (clicks <= 1 && !dragged) clear();
        return swallow;
    }

    private static int indexOf(List<Run> in, Spot at) {
        for (int i = 0; i < in.size(); i++) {
            Run r = in.get(i);
            if (r.item() == at.item() && r.key() == at.run()) return i;
        }
        return -1;
    }

    private Spot[] wordRange(Spot at) { return wordRange(shown, at); }

    private Spot[] lineRange(Spot at) { return lineRange(shown, at); }

    /** The word around a spot, or null when it lands on nothing. */
    private static Spot[] wordRange(List<Run> in, Spot at) {
        int i = indexOf(in, at);
        if (i < 0) return null;
        Run r = in.get(i);
        String t = r.text();
        if (t.isEmpty()) return null;
        int ch = Math.min(at.ch(), t.length() - 1);
        if (!word(t.charAt(ch)) && ch > 0 && word(t.charAt(ch - 1))) ch--;
        int a = ch, b = ch + 1;
        if (word(t.charAt(ch))) {
            while (a > 0 && word(t.charAt(a - 1))) a--;
            while (b < t.length() && word(t.charAt(b))) b++;
            // A word doesn't end on a full stop or a slash, so "done." and "src/Ui.java." come out clean.
            while (b > a + 1 && EDGE.indexOf(t.charAt(b - 1)) >= 0) b--;
            while (a < b - 1 && EDGE.indexOf(t.charAt(a)) >= 0) a++;
        }
        return new Spot[]{new Spot(r.item(), r.key(), a), new Spot(r.item(), r.key(), b)};
    }

    /** The whole paragraph around a spot: the wrapped runs from one line break to the next. */
    private static Spot[] lineRange(List<Run> in, Spot at) {
        int i = indexOf(in, at);
        if (i < 0) return null;
        int a = i, b = i;
        while (a > 0 && in.get(a - 1).item() == at.item() && !in.get(a - 1).breakAfter()) a--;
        while (b + 1 < in.size() && !in.get(b).breakAfter() && in.get(b + 1).item() == at.item()) b++;
        Run ra = in.get(a), rb = in.get(b);
        return new Spot[]{new Spot(ra.item(), ra.key(), 0), new Spot(rb.item(), rb.key(), rb.text().length())};
    }

    private static boolean word(char c) { return Character.isLetterOrDigit(c) || EXTRA.indexOf(c) >= 0; }

    // ── Copying ───────────────────────────────────────────────────────────

    /**
     * The selected text of {@code frags} (every run of the items the selection touches, in order).
     * Wrapped runs join with a space, a line of their own ends with a newline, and items are a blank line apart.
     */
    static String join(List<Frag> frags, Spot from, Spot to) {
        StringBuilder out = new StringBuilder();
        int at = Integer.MIN_VALUE, section = -1;
        boolean hardBreak = false, wrapped = false;
        for (Frag f : frags) {
            if (f.item() < from.item() || f.item() > to.item()) continue;
            if (f.item() == from.item() && f.key() < from.run()) continue;
            if (f.item() == to.item() && f.key() > to.run()) continue;
            String text = f.text() == null ? "" : f.text();
            if (f.item() == to.item() && f.key() == to.run()) text = text.substring(0, Math.min(text.length(), to.ch()));
            if (f.item() == from.item() && f.key() == from.run()) text = text.substring(Math.min(text.length(), from.ch()));
            if (at != Integer.MIN_VALUE) {
                // Another item, or another part of this one (a turn's steps and the message under them), stands apart.
                if (f.item() != at || section(f.key()) != section) out.append("\n\n");
                else if (hardBreak) out.append('\n');
                else if (wrapped && !text.isEmpty() && !out.isEmpty()) out.append(' ');
            }
            out.append(text);
            at = f.item();
            section = section(f.key());
            hardBreak = f.breakAfter();
            wrapped = !f.breakAfter();
        }
        return out.toString().strip().replaceAll("\n{3,}", "\n\n");
    }

    // ── Smoke renders ─────────────────────────────────────────────────────

    /** Selects from the first run holding {@code a} to the end of {@code b} in a later run. */
    boolean select(String a, String b) {
        Run ra = find(a), rb = find(b);
        if (ra == null || rb == null) return false;
        anchor = from = new Spot(ra.item(), ra.key(), ra.text().indexOf(a));
        head = to = new Spot(rb.item(), rb.key(), rb.text().indexOf(b) + b.length());
        clicks = 1;
        return has();
    }

    /** Selects the word {@code at} sits in, as a double click would. */
    boolean selectWord(String at) {
        Run r = find(at);
        if (r == null) return false;
        Spot[] range = wordRange(runs.isEmpty() ? shown : runs, new Spot(r.item(), r.key(), r.text().indexOf(at)));
        if (range == null) return false;
        anchor = from = range[0];
        head = to = range[1];
        clicks = 2;
        return has();
    }

    /** The middle of the run holding {@code needle}, or null (smoke renders). */
    float[] spotOf(String needle) {
        Run r = find(needle);
        if (r == null) return null;
        float at = measure.width(r.text().substring(0, r.text().indexOf(needle)), r.size(), r.face());
        return new float[]{r.x() + at + measure.width(needle, r.size(), r.face()) / 2, r.y() + r.h() / 2};
    }

    private Run find(String needle) {
        List<Run> where = runs.isEmpty() ? shown : runs;
        for (Run r : where) if (r.text().contains(needle)) return r;
        return null;
    }
}
