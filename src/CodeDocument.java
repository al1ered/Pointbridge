import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Text model of one open file: lines, caret and selection, edits with coalescing undo/redo, and
 * disk I/O that keeps the file's line endings, BOM and trailing newline. Pure logic without GL,
 * so every editing rule is unit-tested directly.
 *
 * Positions are (line, column) where the column is a UTF-16 index into the line. Tabs are kept
 * as characters and expand to {@link #TAB} visual columns when drawn.
 */
final class CodeDocument {
    static final int TAB = 4;
    static final long MAX_BYTES = 2_000_000;
    static final int MAX_LINES = 100_000;
    private static final int HISTORY = 1000;
    private static final long COALESCE_MS = 1500;

    /** A file read from disk; safe to build on a background thread and apply on the UI thread. */
    record Loaded(List<String> lines, String lineEnding, boolean bom, boolean readOnly, String notice, long stamp, long size, boolean missing) {}

    private record Edit(int line, int col, String removed, String inserted) {}

    private static final class Group {
        final int id;
        final String kind;
        long time;
        final List<Edit> edits = new ArrayList<>();
        int beforeLine, beforeCol, beforeAnchorLine, beforeAnchorCol, afterLine, afterCol, afterAnchorLine, afterAnchorCol;
        Group(int id, String kind, long time) { this.id = id; this.kind = kind; this.time = time; }
    }

    final Path path;
    private final ArrayList<String> lines = new ArrayList<>(List.of(""));
    String lineEnding = "\n";
    boolean bom, readOnly, missing;
    /** Why the file is read-only (binary, too large, not UTF-8), or null. */
    String notice;
    /** Modification stamp (µs) and size of the file as last read or written. */
    long stamp = -1, size = -1;
    /** One level of indentation: a tab or 2/4 spaces, detected from the file. */
    String indentUnit = "    ";
    /** Whether a line ending in ':' indents the next one (code and YAML, not prose). */
    boolean indentAfterColon = true;
    LongSupplier clock = System::currentTimeMillis;

    int line, col, anchorLine, anchorCol;
    private int preferredVisual = -1;
    /** Bumped on every text change; views compare it to refresh caches. */
    int version;
    private int changedFrom = 0;

    private final ArrayDeque<Group> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private Group open;
    private boolean openMerged;
    private int nextId = 1, savedId, floorId;
    private boolean mayCoalesce;

    CodeDocument(Path path) { this.path = path; }

    /** A scratch document holding {@code text}, used by tests. */
    static CodeDocument of(String text) {
        CodeDocument doc = new CodeDocument(null);
        doc.setLines(split(text).lines(), false);
        return doc;
    }

    // ── Queries ───────────────────────────────────────────────────────────

    int lineCount() { return lines.size(); }
    String line(int index) { return lines.get(index); }
    List<String> snapshot() { return List.copyOf(lines); }
    String text() { return String.join("\n", lines); }
    boolean dirty() { return topId() != savedId; }
    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }
    boolean hasTrailingNewline() { return lines.size() > 1 && lines.getLast().isEmpty(); }

    /** Lowest line changed since the last call (Integer.MAX_VALUE when nothing changed). */
    int takeChangedFrom() {
        int from = changedFrom;
        changedFrom = Integer.MAX_VALUE;
        return from;
    }

    boolean hasSelection() { return line != anchorLine || col != anchorCol; }
    boolean caretFirst() { return line < anchorLine || (line == anchorLine && col <= anchorCol); }
    int startLine() { return caretFirst() ? line : anchorLine; }
    int startCol() { return caretFirst() ? col : anchorCol; }
    int endLine() { return caretFirst() ? anchorLine : line; }
    int endCol() { return caretFirst() ? anchorCol : col; }

    String selectedText() { return textBetween(startLine(), startCol(), endLine(), endCol()); }

    String textBetween(int sl, int sc, int el, int ec) {
        if (sl == el) return lines.get(sl).substring(sc, ec);
        StringBuilder out = new StringBuilder(lines.get(sl).substring(sc));
        for (int i = sl + 1; i < el; i++) out.append('\n').append(lines.get(i));
        return out.append('\n').append(lines.get(el), 0, ec).toString();
    }

    /** Last line touched by the selection, ignoring a selection that ends at column 0 of the next line. */
    int lastSelectedLine() {
        int end = endLine();
        return hasSelection() && endCol() == 0 && end > startLine() ? end - 1 : end;
    }

    /** Visual column (tabs expanded) of a character index. */
    static int visualColumn(String text, int col) {
        int v = 0, n = Math.min(col, text.length());
        for (int i = 0; i < n; i++) v = text.charAt(i) == '\t' ? (v / TAB + 1) * TAB : v + 1;
        return v;
    }

    /** Character index whose visual column is nearest {@code visual}, never inside a surrogate pair. */
    static int columnAt(String text, float visual) {
        int v = 0;
        for (int i = 0; i < text.length(); i++) {
            int next = text.charAt(i) == '\t' ? (v / TAB + 1) * TAB : v + 1;
            if (visual < (v + next) / 2f) return Character.isLowSurrogate(text.charAt(i)) && i > 0 ? i - 1 : i;
            v = next;
        }
        return text.length();
    }

    static int visualWidth(String text) { return visualColumn(text, text.length()); }

    // ── Agent references ──────────────────────────────────────────────────

    /**
     * Code to hand to an agent: a selection within one line as-is, otherwise the whole selected
     * lines (or the caret line) with their shared indentation removed, capped at {@code maxLines}.
     */
    String referenceCode(int maxLines) {
        if (hasSelection() && startLine() == endLine()) return selectedText();
        int first = hasSelection() ? startLine() : line, last = hasSelection() ? lastSelectedLine() : line;
        int shown = Math.min(last, first + maxLines - 1);
        String common = null;
        for (int i = first; i <= shown; i++) {
            String text = lines.get(i);
            if (text.isBlank()) continue;
            String indent = text.substring(0, indentLength(text));
            if (common == null) common = indent;
            else {
                int k = 0;
                while (k < common.length() && k < indent.length() && common.charAt(k) == indent.charAt(k)) k++;
                common = common.substring(0, k);
            }
        }
        int cut = common == null ? 0 : common.length();
        StringBuilder out = new StringBuilder();
        for (int i = first; i <= shown; i++) {
            String text = lines.get(i);
            if (i > first) out.append('\n');
            out.append(text.isBlank() ? "" : text.substring(Math.min(cut, text.length())));
        }
        if (shown < last) out.append("\n… (").append(last - shown).append(" more lines)");
        return out.toString();
    }

    /** Chat message pointing an agent at code: a path:line reference and a fenced block. */
    static String askMessage(String reference, String fence, String code) {
        return "In `" + reference + "`:\n```" + (fence == null ? "" : fence) + "\n" + code + "\n```\n";
    }

    // ── Caret movement ────────────────────────────────────────────────────

    void setCaret(int newLine, int newCol, boolean extend) {
        line = Math.max(0, Math.min(lines.size() - 1, newLine));
        col = Math.max(0, Math.min(lines.get(line).length(), newCol));
        if (col > 0 && col < lines.get(line).length() && Character.isLowSurrogate(lines.get(line).charAt(col))) col--;
        if (!extend) { anchorLine = line; anchorCol = col; }
        preferredVisual = -1;
        mayCoalesce = false;
    }

    void select(int fromLine, int fromCol, int toLine, int toCol) {
        setCaret(fromLine, fromCol, false);
        setCaret(toLine, toCol, true);
    }

    void selectAll() { select(0, 0, lines.size() - 1, lines.getLast().length()); }

    void collapse() { setCaret(line, col, false); }

    void left(boolean extend, boolean word) {
        if (!extend && hasSelection() && !word) { setCaret(startLine(), startCol(), false); return; }
        if (col == 0) { if (line > 0) setCaret(line - 1, lines.get(line - 1).length(), extend); return; }
        String text = lines.get(line);
        setCaret(line, word ? wordLeft(text, col) : text.offsetByCodePoints(col, -1), extend);
    }

    void right(boolean extend, boolean word) {
        if (!extend && hasSelection() && !word) { setCaret(endLine(), endCol(), false); return; }
        String text = lines.get(line);
        if (col >= text.length()) { if (line < lines.size() - 1) setCaret(line + 1, 0, extend); return; }
        setCaret(line, word ? wordRight(text, col) : text.offsetByCodePoints(col, 1), extend);
    }

    /** Moves by {@code delta} lines keeping the visual column (arrow keys and Page Up/Down). */
    void vertical(int delta, boolean extend) {
        int visual = preferredVisual >= 0 ? preferredVisual : visualColumn(lines.get(line), col);
        int target = line + delta;
        if (target < 0) { setCaret(0, 0, extend); return; }
        if (target >= lines.size()) { setCaret(lines.size() - 1, lines.getLast().length(), extend); return; }
        setCaret(target, columnAt(lines.get(target), visual), extend);
        preferredVisual = visual;
    }

    /** Smart Home: first non-blank character, then column 0. */
    void home(boolean extend) {
        int indent = indentLength(lines.get(line));
        setCaret(line, col == indent ? 0 : indent, extend);
    }

    void end(boolean extend) { setCaret(line, lines.get(line).length(), extend); }
    void documentStart(boolean extend) { setCaret(0, 0, extend); }
    void documentEnd(boolean extend) { setCaret(lines.size() - 1, lines.getLast().length(), extend); }

    /** [start, end) of the word, whitespace run or punctuation run at a position. */
    int[] wordRange(int atLine, int atCol) {
        String text = lines.get(atLine);
        if (text.isEmpty()) return new int[]{0, 0};
        int c = Math.min(atCol, text.length() - 1);
        if (atCol == text.length() || (c > 0 && charClass(text.charAt(c)) != 0 && charClass(text.charAt(c - 1)) == 0)) c = Math.max(0, atCol - 1);
        int kind = charClass(text.charAt(c)), start = c, end = c + 1;
        while (start > 0 && charClass(text.charAt(start - 1)) == kind) start--;
        while (end < text.length() && charClass(text.charAt(end)) == kind) end++;
        return new int[]{start, end};
    }

    void selectWord(int atLine, int atCol) {
        int[] range = wordRange(atLine, atCol);
        select(atLine, range[0], atLine, range[1]);
    }

    /** 0 = identifier character, 1 = whitespace, 2 = punctuation. */
    static int charClass(char c) {
        if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || Character.isSurrogate(c)) return 0;
        return Character.isWhitespace(c) ? 1 : 2;
    }

    private static int wordLeft(String text, int from) {
        int i = from;
        while (i > 0 && charClass(text.charAt(i - 1)) == 1) i--;
        if (i == 0) return 0;
        int kind = charClass(text.charAt(i - 1));
        while (i > 0 && charClass(text.charAt(i - 1)) == kind) i--;
        return i;
    }

    private static int wordRight(String text, int from) {
        int i = from, n = text.length();
        while (i < n && charClass(text.charAt(i)) == 1) i++;
        if (i == n) return n;
        int kind = charClass(text.charAt(i));
        while (i < n && charClass(text.charAt(i)) == kind) i++;
        return i;
    }

    static int indentLength(String text) {
        int i = 0;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return i;
    }

    // ── Edits ─────────────────────────────────────────────────────────────

    /** Inserts text (a paste or programmatic insert) in place of the selection. */
    void insert(String text) {
        if (readOnly || text == null) return;
        String clean = text.replace("\r\n", "\n").replace('\r', '\n');
        edit("paste", false, () -> {
            int sl = startLine(), sc = startCol();
            int[] end = replace(sl, sc, endLine(), endCol(), clean);
            caret(end[0], end[1]);
        });
    }

    /**
     * Accepts a completion as one undo step: replaces the {@code prefixLength} characters before the caret with
     * {@code text} (one line), puts the caret {@code caretOffset} characters into it (-1: after it) and, when
     * {@code importText} is given, inserts it as its own line(s) at the start of line {@code importAt}.
     */
    void complete(int prefixLength, String text, int caretOffset, String importText, int importAt) {
        if (readOnly || text == null || hasSelection()) return;
        edit("complete", false, () -> {
            int l = line, from = Math.max(0, col - prefixLength);
            int[] end = replace(l, from, l, col, text);
            int caretLine = l, caretCol = caretOffset < 0 ? end[1] : from + Math.min(caretOffset, text.length());
            if (importText != null && importAt >= 0 && importAt <= l) {
                replace(importAt, 0, importAt, 0, importText + "\n");
                caretLine += (int) importText.chars().filter(ch -> ch == '\n').count() + 1;
            }
            caret(caretLine, caretCol);
        });
    }

    /**
     * Expands a template as one undo step: replaces the {@code replace} characters before the caret on its line with
     * {@code text} (which may span lines) and puts the caret after it. Returns where the text starts, {line, col}.
     */
    int[] expand(int replace, String text, String importText, int importAt) {
        if (readOnly || text == null) return null;
        int[] start = new int[2];
        edit("complete", false, () -> {
            if (hasSelection()) collapse();
            int l = line, from = Math.max(0, col - replace);
            int[] end = replace(l, from, l, col, text);
            start[0] = l;
            start[1] = from;
            if (importText != null && importAt >= 0 && importAt <= l) {
                replace(importAt, 0, importAt, 0, importText + "\n");
                int added = (int) importText.chars().filter(ch -> ch == '\n').count() + 1;
                start[0] += added;
                end[0] += added;
            }
            caret(end[0], end[1]);
        });
        return start;
    }

    /**
     * Replaces {@code length} characters at line:col with {@code text} as part of the last undo step (a template's
     * mirrored variable following what was just typed), keeping the caret and anchor where they are in the text.
     */
    void mirror(int atLine, int atCol, int length, String text) {
        if (readOnly || atLine < 0 || atLine >= lines.size() || atCol + length > lines.get(atLine).length()) return;
        Group top = undo.peek();
        int keepLine = line, keepCol = col, keepAnchorLine = anchorLine, keepAnchorCol = anchorCol;
        edit(top == null ? "type" : top.kind, true, () -> {
            replace(atLine, atCol, atLine, atCol + length, text);
            int delta = text.length() - length;
            line = keepLine;
            col = keepLine == atLine && keepCol >= atCol + length ? keepCol + delta : keepCol;
            anchorLine = keepAnchorLine;
            anchorCol = keepAnchorLine == atLine && keepAnchorCol >= atCol + length ? keepAnchorCol + delta : keepAnchorCol;
        });
    }

    /** Inserts whole lines above the caret line (pasting a line copied without a selection). */
    void insertLinesAbove(String text) {
        if (readOnly || text == null) return;
        String clean = text.replace("\r\n", "\n").replace('\r', '\n');
        String block = clean.endsWith("\n") ? clean : clean + "\n";
        int keep = col;
        edit("paste", false, () -> {
            replace(line, 0, line, 0, block);
            caret(line + (int) block.chars().filter(ch -> ch == '\n').count(), keep);
        });
    }

    /** Typed text with bracket/quote pairing, overtyping of closers, selection wrapping and electric '}'. */
    void type(String s) {
        if (readOnly || s == null || s.isEmpty()) return;
        String text = lines.get(line);
        char c = s.charAt(0);
        String closer = s.length() == 1 ? closerOf(c) : null;
        boolean quote = c == '"' || c == '\'' || c == '`';
        if (hasSelection() && closer != null) {
            String inner = selectedText();
            boolean sameLine = startLine() == endLine();
            edit("type", false, () -> {
                int sl = startLine(), sc = startCol(), el = endLine(), ec = endCol();
                replace(sl, sc, el, ec, s + inner + closer);
                int endL = el, endC = sameLine ? ec + 1 : ec;
                select(sl, sc + 1, endL, endC);
            });
            return;
        }
        char next = col < text.length() ? text.charAt(col) : 0;
        char previous = col > 0 ? text.charAt(col - 1) : 0;
        if (!hasSelection() && s.length() == 1 && (c == ')' || c == ']' || c == '}' || quote) && next == c) {
            setCaret(line, col + 1, false);
            mayCoalesce = true;
            return;
        }
        boolean breakWord = Character.isWhitespace(c) && previous != 0 && !Character.isWhitespace(previous);
        if (closer != null && !hasSelection()) {
            boolean freeAfter = next == 0 || Character.isWhitespace(next) || ")]};,".indexOf(next) >= 0;
            boolean freeBefore = !quote || (charClass(previous) != 0 && previous != c && previous != '\\');
            if (freeAfter && freeBefore) {
                edit("type", !breakWord, () -> {
                    replace(line, col, line, col, s + closer);
                    caret(line, col + 1);
                });
                return;
            }
        }
        if (c == '}' && s.length() == 1 && !hasSelection() && text.substring(0, col).isBlank() && col > 0) {
            edit("type", false, () -> {
                String indent = text.substring(0, col);
                String outdented = indent.substring(0, Math.max(0, indent.length() - unitWidthAt(indent)));
                replace(line, 0, line, col, outdented + "}");
                caret(line, outdented.length() + 1);
            });
            return;
        }
        edit("type", !breakWord, () -> {
            int sl = startLine(), sc = startCol();
            int[] end = replace(sl, sc, endLine(), endCol(), s);
            caret(end[0], end[1]);
        });
    }

    private static String closerOf(char c) {
        return switch (c) {
            case '(' -> ")";
            case '[' -> "]";
            case '{' -> "}";
            case '"' -> "\"";
            case '\'' -> "'";
            case '`' -> "`";
            default -> null;
        };
    }

    /** Enter: keeps indentation, indents after an opener or ':', and splits a {} pair onto three lines. */
    void newline() {
        if (readOnly) return;
        edit("newline", false, () -> {
            int sl = startLine(), sc = startCol();
            replace(sl, sc, endLine(), endCol(), "");
            String text = lines.get(sl);
            String before = text.substring(0, sc), after = text.substring(sc);
            String indent = text.substring(0, Math.min(indentLength(text), sc));
            String trimmed = before.stripTrailing();
            char last = trimmed.isEmpty() ? 0 : trimmed.charAt(trimmed.length() - 1);
            boolean opens = last == '{' || last == '[' || last == '(' || (last == ':' && indentAfterColon);
            if (before.isBlank() && after.isBlank()) {
                replace(sl, 0, sl, text.length(), "\n" + indent);
                caret(sl + 1, indent.length());
                return;
            }
            String inner = opens ? indent + indentUnit : indent;
            char first = after.isEmpty() ? 0 : after.charAt(0);
            boolean pair = opens && ((last == '{' && first == '}') || (last == '[' && first == ']') || (last == '(' && first == ')'));
            int stripAfter = indentLength(after);
            if (pair) {
                replace(sl, sc, sl, sc + stripAfter, "\n" + inner + "\n" + indent);
            } else {
                replace(sl, before.stripTrailing().length(), sl, sc + stripAfter, "\n" + inner);
            }
            caret(sl + 1, inner.length());
        });
    }

    /** Tab: indents selected lines, or inserts spaces to the next tab stop (or a tab in tab-indented files). */
    void tab() {
        if (readOnly) return;
        if (hasSelection()) { indentLines(1); return; }
        edit("type", false, () -> {
            String unit = indentUnit.equals("\t") ? "\t" : " ".repeat(indentUnit.length() - visualColumn(lines.get(line), col) % indentUnit.length());
            replace(line, col, line, col, unit);
            caret(line, col + unit.length());
        });
    }

    /** Shift+Tab: removes one level of indentation from the caret line or selected lines. */
    void shiftTab() { if (!readOnly) indentLines(-1); }

    private void indentLines(int direction) {
        int first = startLine(), last = lastSelectedLine();
        edit("indent", false, () -> {
            int[] shift = new int[lines.size()];
            for (int i = first; i <= last; i++) {
                String text = lines.get(i);
                if (direction > 0) {
                    if (text.isBlank() && first != last) continue;
                    replace(i, 0, i, 0, indentUnit);
                    shift[i] = indentUnit.length();
                } else {
                    int indent = indentLength(text);
                    if (indent == 0) continue;
                    int remove = unitWidthAt(text.substring(0, indent));
                    replace(i, 0, i, remove, "");
                    shift[i] = -remove;
                }
            }
            boolean wholeLineStart = hasSelection();
            int caretShift = line < shift.length ? shift[line] : 0, anchorShift = anchorLine < shift.length ? shift[anchorLine] : 0;
            int newCol = shiftColumn(col, caretShift, wholeLineStart && caretFirst()), newAnchor = shiftColumn(anchorCol, anchorShift, wholeLineStart && !caretFirst());
            anchorCol = Math.min(newAnchor, lines.get(anchorLine).length());
            col = Math.min(newCol, lines.get(line).length());
            preferredVisual = -1;
        });
    }

    private static int shiftColumn(int column, int shift, boolean selectionStart) {
        if (shift > 0) return column == 0 && selectionStart ? 0 : column + shift;
        return Math.max(0, column + shift);
    }

    /** Characters to remove for one outdent step from a run of indentation. */
    private int unitWidthAt(String indent) {
        if (indent.isEmpty()) return 0;
        if (indent.endsWith("\t")) return 1;
        int spaces = 0;
        for (int i = indent.length() - 1; i >= 0 && indent.charAt(i) == ' '; i--) spaces++;
        int unit = indentUnit.equals("\t") ? TAB : indentUnit.length();
        return Math.max(1, Math.min(spaces, (spaces - 1) % unit + 1));
    }

    void backspace(boolean word) {
        if (readOnly) return;
        if (hasSelection()) { deleteSelection("delete"); return; }
        if (line == 0 && col == 0) return;
        String text = lines.get(line);
        edit("backspace", true, () -> {
            if (col == 0) {
                int previous = lines.get(line - 1).length();
                replace(line - 1, previous, line, 0, "");
                caret(line - 1, previous);
                return;
            }
            int from;
            if (word) from = wordLeft(text, col);
            else if (text.substring(0, col).isBlank() && !indentUnit.equals("\t") && text.charAt(col - 1) == ' ') from = col - unitWidthAt(text.substring(0, col));
            else from = text.offsetByCodePoints(col, -1);
            int to = col;
            if (!word && to - from == 1 && to < text.length()) {
                String closer = closerOf(text.charAt(from));
                if (closer != null && text.charAt(to) == closer.charAt(0)) to++;
            }
            replace(line, from, line, to, "");
            caret(line, from);
        });
    }

    void delete(boolean word) {
        if (readOnly) return;
        if (hasSelection()) { deleteSelection("delete"); return; }
        String text = lines.get(line);
        if (col >= text.length() && line >= lines.size() - 1) return;
        edit("delete", true, () -> {
            if (col >= text.length()) replace(line, col, line + 1, 0, "");
            else replace(line, col, line, word ? wordRight(text, col) : text.offsetByCodePoints(col, 1), "");
            caret(line, col);
        });
    }

    void deleteSelection(String kind) {
        if (readOnly || !hasSelection()) return;
        edit(kind, false, () -> {
            int sl = startLine(), sc = startCol();
            replace(sl, sc, endLine(), endCol(), "");
            caret(sl, sc);
        });
    }

    /** Removes the caret line or every selected line. */
    void deleteLines() {
        if (readOnly) return;
        int first = startLine(), last = lastSelectedLine();
        edit("lines", false, () -> {
            if (last < lines.size() - 1) replace(first, 0, last + 1, 0, "");
            else if (first > 0) replace(first - 1, lines.get(first - 1).length(), last, lines.get(last).length(), "");
            else replace(0, 0, last, lines.get(last).length(), "");
            int target = Math.min(first, lines.size() - 1);
            caret(target, Math.min(indentLength(lines.get(target)), lines.get(target).length()));
        });
    }

    /** Copies the caret line or selected lines below themselves. */
    void duplicateLines() {
        if (readOnly) return;
        int first = startLine(), last = lastSelectedLine();
        String block = textBetween(first, 0, last, lines.get(last).length());
        int span = last - first + 1;
        edit("lines", false, () -> {
            replace(last, lines.get(last).length(), last, lines.get(last).length(), "\n" + block);
            line += span;
            anchorLine += span;
        });
    }

    /** Alt+Up/Down: moves the caret line or selected lines by one line. */
    void moveLines(int direction) {
        if (readOnly) return;
        int first = startLine(), last = lastSelectedLine();
        if (direction < 0 ? first == 0 : last >= lines.size() - 1) return;
        edit("move", false, () -> {
            if (direction < 0) {
                String above = lines.get(first - 1);
                replace(first - 1, 0, first, 0, "");
                replace(last - 1, lines.get(last - 1).length(), last - 1, lines.get(last - 1).length(), "\n" + above);
            } else {
                String below = lines.get(last + 1);
                replace(last, lines.get(last).length(), last + 1, below.length(), "");
                replace(first, 0, first, 0, below + "\n");
            }
            line += direction;
            anchorLine += direction;
        });
    }

    /** Adds or removes a line-comment prefix on the caret line or selected lines. */
    void toggleComment(String prefix) {
        if (readOnly || prefix == null) return;
        int first = startLine(), last = lastSelectedLine();
        boolean all = true;
        int minIndent = Integer.MAX_VALUE;
        for (int i = first; i <= last; i++) {
            String text = lines.get(i);
            if (text.isBlank()) continue;
            minIndent = Math.min(minIndent, indentLength(text));
            if (!text.stripLeading().startsWith(prefix)) all = false;
        }
        if (minIndent == Integer.MAX_VALUE) return;
        boolean remove = all;
        int indentAt = minIndent;
        edit("comment", false, () -> {
            int[] shift = new int[lines.size()];
            int[] at = new int[lines.size()];
            for (int i = first; i <= last; i++) {
                String text = lines.get(i);
                if (text.isBlank()) continue;
                if (remove) {
                    int start = indentLength(text);
                    int length = prefix.length() + (text.startsWith(" ", start + prefix.length()) ? 1 : 0);
                    replace(i, start, i, start + length, "");
                    shift[i] = -length;
                    at[i] = start;
                } else {
                    replace(i, indentAt, i, indentAt, prefix + " ");
                    shift[i] = prefix.length() + 1;
                    at[i] = indentAt;
                }
            }
            col = adjust(col, line, shift, at);
            anchorCol = adjust(anchorCol, anchorLine, shift, at);
        });
    }

    private int adjust(int column, int atLine, int[] shift, int[] at) {
        if (atLine >= shift.length || shift[atLine] == 0 || column < at[atLine]) return Math.min(column, lines.get(atLine).length());
        return Math.max(at[atLine], Math.min(lines.get(atLine).length(), column + shift[atLine]));
    }

    // ── Undo ──────────────────────────────────────────────────────────────

    boolean undo() {
        Group g = undo.poll();
        if (g == null) return false;
        for (int i = g.edits.size() - 1; i >= 0; i--) {
            Edit e = g.edits.get(i);
            int[] end = endOf(e.line(), e.col(), e.inserted());
            rawReplace(e.line(), e.col(), end[0], end[1], e.removed());
        }
        restore(g.beforeLine, g.beforeCol, g.beforeAnchorLine, g.beforeAnchorCol);
        redo.push(g);
        return true;
    }

    boolean redo() {
        Group g = redo.poll();
        if (g == null) return false;
        for (Edit e : g.edits) {
            int[] end = endOf(e.line(), e.col(), e.removed());
            rawReplace(e.line(), e.col(), end[0], end[1], e.inserted());
        }
        restore(g.afterLine, g.afterCol, g.afterAnchorLine, g.afterAnchorCol);
        undo.push(g);
        return true;
    }

    private void restore(int l, int c, int al, int ac) {
        setCaret(al, ac, false);
        setCaret(l, c, true);
    }

    /** Stops the next edit from merging into the previous undo step. */
    void breakUndo() { mayCoalesce = false; }

    private int topId() { return undo.isEmpty() ? floorId : undo.peek().id; }

    /**
     * Runs an edit as one undo step. Consecutive edits of the same kind merge when {@code merge}
     * is set, the caret has not moved since, the step is not the saved state and little time passed.
     */
    private void edit(String kind, boolean merge, Runnable body) {
        long now = clock.getAsLong();
        Group top = undo.peek();
        if (merge && mayCoalesce && top != null && top.kind.equals(kind) && top.id != savedId && now - top.time < COALESCE_MS
                && top.afterLine == line && top.afterCol == col && !hasSelection()) {
            open = top;
            openMerged = true;
        } else {
            open = new Group(nextId++, kind, now);
            open.beforeLine = line; open.beforeCol = col; open.beforeAnchorLine = anchorLine; open.beforeAnchorCol = anchorCol;
            openMerged = false;
        }
        int versionBefore = version;
        body.run();
        Group g = open;
        open = null;
        g.time = now;
        g.afterLine = line; g.afterCol = col; g.afterAnchorLine = anchorLine; g.afterAnchorCol = anchorCol;
        if (version != versionBefore && !openMerged) {
            undo.push(g);
            if (undo.size() > HISTORY) floorId = undo.pollLast().id;
        }
        if (version != versionBefore && !redo.isEmpty()) {
            for (Group r : redo) if (r.id == savedId) savedId = -1;
            redo.clear();
        }
        preferredVisual = -1;
        mayCoalesce = version != versionBefore;
    }

    private void caret(int l, int c) {
        line = l; col = c; anchorLine = l; anchorCol = c;
    }

    /** Replaces a range with text (may contain '\n'), recording it in the open undo step. Returns the end of the insertion. */
    private int[] replace(int sl, int sc, int el, int ec, String text) {
        String removed = textBetween(sl, sc, el, ec);
        if (removed.isEmpty() && text.isEmpty()) return new int[]{sl, sc};
        if (open != null) open.edits.add(new Edit(sl, sc, removed, text));
        return rawReplace(sl, sc, el, ec, text);
    }

    private int[] rawReplace(int sl, int sc, int el, int ec, String text) {
        String prefix = lines.get(sl).substring(0, sc), suffix = lines.get(el).substring(ec);
        int[] end;
        if (text.indexOf('\n') < 0) {
            lines.set(sl, prefix + text + suffix);
            if (el > sl) lines.subList(sl + 1, el + 1).clear();
            end = new int[]{sl, sc + text.length()};
        } else {
            String[] parts = text.split("\n", -1);
            List<String> replacement = new ArrayList<>(parts.length);
            replacement.add(prefix + parts[0]);
            for (int i = 1; i < parts.length - 1; i++) replacement.add(parts[i]);
            replacement.add(parts[parts.length - 1] + suffix);
            lines.subList(sl, el + 1).clear();
            lines.addAll(sl, replacement);
            end = new int[]{sl + parts.length - 1, parts[parts.length - 1].length()};
        }
        version++;
        changedFrom = Math.min(changedFrom, sl);
        return end;
    }

    private static int[] endOf(int l, int c, String text) {
        int newline = text.lastIndexOf('\n');
        if (newline < 0) return new int[]{l, c + text.length()};
        int count = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') count++;
        return new int[]{l + count, text.length() - newline - 1};
    }

    // ── Disk ──────────────────────────────────────────────────────────────

    /** Reads a file, detecting binary content, invalid UTF-8, oversized files, BOM and line endings. */
    static Loaded read(Path path) throws IOException {
        if (!Files.exists(path)) return new Loaded(List.of(""), "\n", false, false, null, -1, -1, true);
        long stamp = stamp(path), size = Files.size(path);
        byte[] bytes;
        try (InputStream in = Files.newInputStream(path)) { bytes = in.readNBytes((int) Math.min(size, MAX_BYTES) + 1); }
        boolean truncated = bytes.length > MAX_BYTES;
        int length = bytes.length;
        if (truncated) {
            length = (int) MAX_BYTES;
            while (length > 0 && bytes[length - 1] != '\n') length--;
            if (length == 0) length = (int) MAX_BYTES;
        }
        int probe = Math.min(length, 65536);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) return new Loaded(List.of(""), "\n", false, true, "Binary file — not shown", stamp, size, false);
        }
        boolean bom = length >= 3 && (bytes[0] & 255) == 0xef && (bytes[1] & 255) == 0xbb && (bytes[2] & 255) == 0xbf;
        int offset = bom ? 3 : 0;
        String text;
        String notice = null;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, length - offset)).toString();
        } catch (CharacterCodingException e) {
            CharBuffer chars = StandardCharsets.ISO_8859_1.decode(ByteBuffer.wrap(bytes, offset, length - offset));
            text = chars.toString();
            notice = "Not UTF-8 — shown as Latin-1, read-only";
        }
        Loaded split = split(text);
        List<String> lines = split.lines();
        if (lines.size() > MAX_LINES) {
            lines = new ArrayList<>(lines.subList(0, MAX_LINES));
            truncated = true;
        }
        if (truncated) notice = String.format(Locale.ROOT, "Large file (%.1f MB) — showing the first %,d lines, read-only", size / 1e6, lines.size());
        return new Loaded(lines, split.lineEnding(), bom, notice != null, notice, stamp, size, false);
    }

    /** Splits text into lines, remembering whether CRLF or LF dominates. */
    static Loaded split(String text) {
        ArrayList<String> out = new ArrayList<>();
        int crlf = 0, lf = 0, start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != '\n') continue;
            boolean cr = i > start && text.charAt(i - 1) == '\r';
            if (cr) crlf++; else lf++;
            out.add(text.substring(start, cr ? i - 1 : i));
            start = i + 1;
        }
        out.add(text.substring(start));
        return new Loaded(out, crlf > lf ? "\r\n" : "\n", false, false, null, -1, -1, false);
    }

    /** Modification time in microseconds (nanosecond clocks are truncated consistently). */
    static long stamp(Path path) throws IOException {
        FileTime time = Files.getLastModifiedTime(path);
        return time.to(TimeUnit.MICROSECONDS);
    }

    /** Loads a file into a fresh document. */
    static CodeDocument open(Path path) throws IOException {
        CodeDocument doc = new CodeDocument(path);
        doc.apply(read(path));
        return doc;
    }

    private void apply(Loaded loaded) {
        setLines(loaded.lines(), true);
        lineEnding = loaded.lineEnding();
        bom = loaded.bom();
        readOnly = loaded.readOnly();
        notice = loaded.notice();
        stamp = loaded.stamp();
        size = loaded.size();
        missing = loaded.missing();
    }

    private void setLines(List<String> content, boolean detect) {
        lines.clear();
        lines.addAll(content.isEmpty() ? List.of("") : content);
        undo.clear();
        redo.clear();
        nextId = 1; savedId = 0; floorId = 0;
        version++;
        changedFrom = 0;
        setCaret(0, 0, false);
        if (detect) detectIndent();
    }

    private void detectIndent() {
        int tabs = 0, spaced = 0, previous = 0;
        int[] deltas = new int[9];
        for (int i = 0; i < Math.min(lines.size(), 10000); i++) {
            String text = lines.get(i);
            if (text.isBlank()) continue;
            int indent = indentLength(text);
            if (text.charAt(0) == '\t') { tabs++; continue; }
            if (indent > 0) spaced++;
            int delta = Math.abs(indent - previous);
            if (delta >= 2 && delta <= 8) deltas[delta]++;
            previous = indent;
        }
        if (tabs > spaced) indentUnit = "\t";
        else if (deltas[2] > deltas[4] && deltas[2] >= deltas[8]) indentUnit = "  ";
        else indentUnit = "    ";
    }

    /** Atomically writes the document (temp file + rename), keeping permissions, BOM and line endings. */
    void save() throws IOException {
        if (readOnly) throw new IOException(notice != null ? notice : "This file is read-only");
        if (path == null) throw new IOException("No file");
        Path target = Files.isSymbolicLink(path) ? path.toRealPath() : path;
        Path dir = target.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        byte[] body = String.join(lineEnding, lines).getBytes(StandardCharsets.UTF_8);
        Path temp = dir.resolve("." + target.getFileName() + ".pointbridge-" + Long.toHexString(System.nanoTime()) + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                if (bom) channel.write(ByteBuffer.wrap(new byte[]{(byte) 0xef, (byte) 0xbb, (byte) 0xbf}));
                ByteBuffer buffer = ByteBuffer.wrap(body);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            if (Files.exists(target)) {
                try { Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target)); } catch (UnsupportedOperationException | IOException ignored) { }
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        stamp = stamp(target);
        size = Files.size(target);
        missing = false;
        savedId = topId();
        mayCoalesce = false;
    }

    /** True when the file on disk no longer matches what was last read or written. */
    boolean changedOnDisk() {
        if (path == null) return false;
        try {
            if (!Files.exists(path)) return !missing;
            return stamp(path) != stamp || Files.size(path) != size;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Applies content that changed on disk as one undoable step covering only the lines that
     * differ, then marks the result as saved. Returns {first, end} of the new lines that changed
     * (end exclusive, equal to first for a pure deletion), or null when the text is identical.
     */
    int[] reload(Loaded loaded) {
        missing = loaded.missing();
        if (loaded.missing()) return null;
        if (loaded.readOnly() || readOnly) {
            int keepLine = line, keepCol = col;
            apply(loaded);
            setCaret(keepLine, keepCol, false);
            return new int[]{0, lines.size()};
        }
        lineEnding = loaded.lineEnding();
        bom = loaded.bom();
        stamp = loaded.stamp();
        size = loaded.size();
        List<String> next = loaded.lines().isEmpty() ? List.of("") : loaded.lines();
        int oldSize = lines.size(), newSize = next.size();
        int same = 0;
        while (same < oldSize && same < newSize && lines.get(same).equals(next.get(same))) same++;
        if (same == oldSize && same == newSize) { savedId = topId(); return null; }
        int tail = 0;
        while (tail < oldSize - same && tail < newSize - same && lines.get(oldSize - 1 - tail).equals(next.get(newSize - 1 - tail))) tail++;
        int prefix = same, suffix = tail;
        int oldEnd = oldSize - suffix, newEnd = newSize - suffix;
        List<String> inserted = next.subList(prefix, newEnd);
        int keepLine = line, keepCol = col, keepAnchorLine = anchorLine, keepAnchorCol = anchorCol;
        edit("reload", false, () -> {
            if (suffix > 0) {
                replace(prefix, 0, oldEnd, 0, inserted.isEmpty() ? "" : String.join("\n", inserted) + "\n");
            } else if (prefix > 0) {
                replace(prefix - 1, lines.get(prefix - 1).length(), oldSize - 1, lines.get(oldSize - 1).length(), inserted.isEmpty() ? "" : "\n" + String.join("\n", inserted));
            } else {
                replace(0, 0, oldSize - 1, lines.get(oldSize - 1).length(), String.join("\n", inserted));
            }
            int delta = newEnd - oldEnd;
            anchorLine = shiftLine(keepAnchorLine, prefix, oldEnd, newEnd, delta);
            anchorCol = Math.min(keepAnchorCol, lines.get(anchorLine).length());
            line = shiftLine(keepLine, prefix, oldEnd, newEnd, delta);
            col = Math.min(keepCol, lines.get(line).length());
        });
        savedId = topId();
        mayCoalesce = false;
        return new int[]{prefix, newEnd};
    }

    private int shiftLine(int l, int prefix, int oldEnd, int newEnd, int delta) {
        int shifted = l >= oldEnd ? l + delta : l >= prefix ? Math.min(l, Math.max(prefix, newEnd - 1)) : l;
        return Math.max(0, Math.min(lines.size() - 1, shifted));
    }
}
