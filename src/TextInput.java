/** Editable text buffer with a caret and selection. Pure logic, so it is unit-testable without a window. */
final class TextInput {
    private final StringBuilder text = new StringBuilder();
    private final int limit;
    final boolean multiline;
    int caret, anchor;
    /** Time of the last edit or caret move, used to keep the caret solid while typing. */
    double touched;
    /** Vertical scroll of a multiline field, in UI units. */
    float scroll;

    TextInput(String initial, int limit, boolean multiline) {
        this.limit = limit;
        this.multiline = multiline;
        set(initial);
    }

    String value() { return text.toString(); }
    int length() { return text.length(); }
    boolean isBlank() { return text.toString().isBlank(); }

    void set(String value) {
        text.setLength(0);
        insertRaw(value == null ? "" : value);
        caret = anchor = text.length();
    }

    boolean hasSelection() { return caret != anchor; }
    int selectionStart() { return Math.min(caret, anchor); }
    int selectionEnd() { return Math.max(caret, anchor); }
    String selected() { return text.substring(selectionStart(), selectionEnd()); }

    void selectAll() { anchor = 0; caret = text.length(); }

    void insert(String value) {
        if (value == null) return;
        deleteSelection();
        int before = text.length();
        text.insert(caret, clean(value));
        if (text.length() > limit) text.setLength(limit);
        caret = Math.min(text.length(), caret + (text.length() - before));
        anchor = caret;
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
        int start = selectionStart();
        text.delete(start, selectionEnd());
        caret = anchor = start;
        return true;
    }

    void backspace(boolean word) {
        if (deleteSelection() || caret == 0) return;
        int start = word ? wordLeft(caret) : text.offsetByCodePoints(caret, -1);
        text.delete(start, caret);
        caret = anchor = start;
    }

    void delete(boolean word) {
        if (deleteSelection() || caret >= text.length()) return;
        int end = word ? wordRight(caret) : text.offsetByCodePoints(caret, 1);
        text.delete(caret, end);
        anchor = caret;
    }

    void left(boolean extend, boolean word) {
        if (!extend && hasSelection()) { caret = anchor = selectionStart(); return; }
        if (caret > 0) caret = word ? wordLeft(caret) : text.offsetByCodePoints(caret, -1);
        if (!extend) anchor = caret;
    }

    void right(boolean extend, boolean word) {
        if (!extend && hasSelection()) { caret = anchor = selectionEnd(); return; }
        if (caret < text.length()) caret = word ? wordRight(caret) : text.offsetByCodePoints(caret, 1);
        if (!extend) anchor = caret;
    }

    void home(boolean extend) {
        caret = multiline ? text.lastIndexOf("\n", caret - 1) + 1 : 0;
        if (!extend) anchor = caret;
    }

    void end(boolean extend) {
        int next = multiline ? text.indexOf("\n", caret) : -1;
        caret = next < 0 ? text.length() : next;
        if (!extend) anchor = caret;
    }

    /** Moves to the same column on the previous (-1) or next (+1) logical line. */
    void vertical(int direction, boolean extend) {
        if (!multiline) { if (direction < 0) home(extend); else end(extend); return; }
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
        if (!extend) anchor = caret;
    }

    void place(int index, boolean extend) {
        caret = Math.max(0, Math.min(text.length(), index));
        if (!extend) anchor = caret;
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
