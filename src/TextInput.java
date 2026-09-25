import java.util.ArrayDeque;
import java.util.List;

/** Editable text buffer with a caret and selection. Pure logic, so it is unit-testable without a window. */
final class TextInput {
    /** How many edits back undo reaches. */
    private static final int HISTORY = 200;

    private final StringBuilder text = new StringBuilder();
    private final int limit;
    final boolean multiline;
    int caret, anchor;
    /** Time of the last edit or caret move, used to keep the caret solid while typing. */
    double touched;
    /** Vertical scroll of a multiline field, in UI units. */
    float scroll;

    /**
     * Ranges of the value that behave as one character: a folded paste's placeholder, which the caret can't enter and
     * backspace removes whole. Null in an ordinary field.
     */
    interface Atoms {
        List<int[]> in(String value);
    }

    /** Rewrites clipboard text on its way in (a long paste becomes a short placeholder). Null in an ordinary field. */
    interface Paste {
        String rewrite(String clipboard);
    }

    Atoms atoms;
    Paste onPaste;
    private String atomsFor;
    private List<int[]> atomsCache = List.of();

    private record Snapshot(String text, int caret, int anchor) {}

    private final ArrayDeque<Snapshot> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    /** What the last edit was, so a run of typing collapses into one undo step. */
    private String lastEdit = "";

    TextInput(String initial, int limit, boolean multiline) {
        this.limit = limit;
        this.multiline = multiline;
        set(initial);
    }

    String value() { return text.toString(); }
    int length() { return text.length(); }
    int limit() { return limit; }
    boolean isBlank() { return text.toString().isBlank(); }

    void set(String value) {
        text.setLength(0);
        insertRaw(value == null ? "" : value);
        caret = anchor = text.length();
        undo.clear();
        redo.clear();
        lastEdit = "";
        atomsFor = null;
    }

    boolean hasSelection() { return caret != anchor; }
    int selectionStart() { return Math.min(caret, anchor); }
    int selectionEnd() { return Math.max(caret, anchor); }
    String selected() { return text.substring(selectionStart(), selectionEnd()); }

    void selectAll() {
        anchor = 0;
        caret = text.length();
        lastEdit = "";
    }

    void insert(String value) {
        if (value == null) return;
        boolean typing = value.length() == 1 && value.charAt(0) != '\n' && !hasSelection();
        mark(typing ? "type" : "insert", typing);
        deleteSelection();
        caret = anchor = edge(caret, 0);
        int before = text.length();
        text.insert(caret, clean(value));
        if (text.length() > limit) text.setLength(limit);
        caret = Math.min(text.length(), caret + (text.length() - before));
        anchor = caret;
    }

    /**
     * Replaces a range as one undo step: a folded paste shown in the field in full, or taken out of it. The text goes
     * through the field's own cleaning, so tabs become spaces the way typed text does.
     */
    void replace(int start, int end, String value) {
        mark("replace", false);
        int s = Math.max(0, Math.min(text.length(), start)), e = Math.max(s, Math.min(text.length(), end));
        text.delete(s, e);
        String cleaned = clean(value == null ? "" : value);
        text.insert(s, cleaned);
        if (text.length() > limit) text.setLength(limit);
        caret = anchor = Math.min(text.length(), s + cleaned.length());
    }

    /** Clipboard text on its way in; a composer folds a long paste into a placeholder first, as one undo step. */
    void paste(String clipboard) {
        if (clipboard == null) return;
        insert(onPaste == null ? clipboard : onPaste.rewrite(clipboard));
    }

    private void insertRaw(String value) {
        text.append(clean(value));
        if (text.length() > limit) text.setLength(limit);
    }

    private String clean(String value) {
        String normalized = value.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ");
        return multiline ? normalized : normalized.replace('\n', ' ');
    }

    private boolean deleteSelection() {
        if (!hasSelection()) return false;
        // A selection that clips a placeholder takes all of it: half a placeholder would be text nobody meant to write.
        int start = edge(selectionStart(), -1), end = edge(selectionEnd(), 1);
        text.delete(start, end);
        caret = anchor = start;
        return true;
    }

    void backspace(boolean word) {
        if (hasSelection()) { mark("cut", false); deleteSelection(); return; }
        if (caret == 0) return;
        int[] atom = atomEnding(caret);
        mark(atom != null ? "cut" : "backspace", atom == null);
        int start = atom != null ? atom[0] : edge(word ? wordLeft(caret) : text.offsetByCodePoints(caret, -1), -1);
        text.delete(start, caret);
        caret = anchor = start;
    }

    void delete(boolean word) {
        if (hasSelection()) { mark("cut", false); deleteSelection(); return; }
        if (caret >= text.length()) return;
        int[] atom = atomStarting(caret);
        mark(atom != null ? "cut" : "delete", atom == null);
        int end = atom != null ? atom[1] : edge(word ? wordRight(caret) : text.offsetByCodePoints(caret, 1), 1);
        text.delete(caret, end);
        anchor = caret;
    }

    void left(boolean extend, boolean word) {
        lastEdit = "";
        if (!extend && hasSelection()) { caret = anchor = selectionStart(); return; }
        if (caret > 0) caret = edge(word ? wordLeft(caret) : text.offsetByCodePoints(caret, -1), -1);
        if (!extend) anchor = caret;
    }

    void right(boolean extend, boolean word) {
        lastEdit = "";
        if (!extend && hasSelection()) { caret = anchor = selectionEnd(); return; }
        if (caret < text.length()) caret = edge(word ? wordRight(caret) : text.offsetByCodePoints(caret, 1), 1);
        if (!extend) anchor = caret;
    }

    void home(boolean extend) {
        lastEdit = "";
        caret = multiline ? text.lastIndexOf("\n", caret - 1) + 1 : 0;
        if (!extend) anchor = caret;
    }

    void end(boolean extend) {
        lastEdit = "";
        int next = multiline ? text.indexOf("\n", caret) : -1;
        caret = next < 0 ? text.length() : next;
        if (!extend) anchor = caret;
    }

    /** Moves to the same column on the previous (-1) or next (+1) logical line. */
    void vertical(int direction, boolean extend) {
        if (!multiline) { if (direction < 0) home(extend); else end(extend); return; }
        lastEdit = "";
        int lineStart = text.lastIndexOf("\n", caret - 1) + 1, column = caret - lineStart;
        if (direction < 0) {
            if (lineStart == 0) caret = 0;
            else {
                int previousStart = text.lastIndexOf("\n", lineStart - 2) + 1;
                caret = Math.min(previousStart + column, lineStart - 1);
            }
        } else {
            int lineEnd = text.indexOf("\n", caret);
            if (lineEnd < 0) caret = text.length();
            else {
                int nextEnd = text.indexOf("\n", lineEnd + 1);
                caret = Math.min(lineEnd + 1 + column, nextEnd < 0 ? text.length() : nextEnd);
            }
        }
        caret = extend ? edge(caret, caret >= anchor ? 1 : -1) : edge(caret, 0);
        if (!extend) anchor = caret;
    }

    void place(int index, boolean extend) {
        lastEdit = "";
        int at = Math.max(0, Math.min(text.length(), index));
        // Clicking inside a placeholder goes to its nearer end; dragging across one goes to the far end, so it is covered.
        caret = extend ? edge(at, at >= anchor ? 1 : -1) : edge(at, 0);
        if (!extend) anchor = caret;
    }

    // ── Placeholders ──────────────────────────────────────────────────────

    /** The placeholder ranges of the current value, recomputed when it changes. */
    List<int[]> atoms() {
        if (atoms == null) return List.of();
        String value = text.toString();
        if (!value.equals(atomsFor)) {
            atomsFor = value;
            atomsCache = atoms.in(value);
        }
        return atomsCache;
    }

    /**
     * Moves an index out of the middle of a placeholder: to its start when {@code direction} is negative, its end when
     * positive, the nearer end when zero. Indexes outside one are returned unchanged.
     */
    private int edge(int index, int direction) {
        for (int[] a : atoms()) {
            if (index <= a[0] || index >= a[1]) continue;
            if (direction < 0) return a[0];
            if (direction > 0) return a[1];
            return index - a[0] <= a[1] - index ? a[0] : a[1];
        }
        return index;
    }

    private int[] atomEnding(int index) {
        for (int[] a : atoms()) if (a[1] == index) return a;
        return null;
    }

    private int[] atomStarting(int index) {
        for (int[] a : atoms()) if (a[0] == index) return a;
        return null;
    }

    // ── Undo ──────────────────────────────────────────────────────────────

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }

    boolean undo() {
        Snapshot before = undo.poll();
        if (before == null) return false;
        redo.push(new Snapshot(text.toString(), caret, anchor));
        restore(before);
        return true;
    }

    boolean redo() {
        Snapshot after = redo.poll();
        if (after == null) return false;
        undo.push(new Snapshot(text.toString(), caret, anchor));
        restore(after);
        return true;
    }

    private void restore(Snapshot s) {
        text.setLength(0);
        text.append(s.text());
        caret = Math.min(s.caret(), text.length());
        anchor = Math.min(s.anchor(), text.length());
        lastEdit = "";
    }

    /**
     * Remembers the state before an edit. Consecutive edits of the same kind merge into one step, so a run of typing
     * comes back in one press; a paste, and removing a whole placeholder, are always steps of their own.
     */
    private void mark(String kind, boolean merge) {
        redo.clear();
        if (merge && kind.equals(lastEdit) && !undo.isEmpty()) return;
        undo.push(new Snapshot(text.toString(), caret, anchor));
        while (undo.size() > HISTORY) undo.removeLast();
        lastEdit = merge ? kind : "";
    }

    private int wordLeft(int from) {
        int i = from;
        while (i > 0 && Character.isWhitespace(text.charAt(i - 1))) i--;
        while (i > 0 && !Character.isWhitespace(text.charAt(i - 1))) i--;
        return i;
    }

    private int wordRight(int from) {
        int i = from, n = text.length();
        while (i < n && Character.isWhitespace(text.charAt(i))) i++;
        while (i < n && !Character.isWhitespace(text.charAt(i))) i++;
        return i;
    }
}
