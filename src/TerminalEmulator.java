import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * The xterm subset REMOTE.md's Terminal section lists: a screen of cells fed with a program's output bytes. UTF-8 is
 * decoded across reads; the parser follows the VT500 state machine (ground, escape, CSI, OSC and ignored strings), so an
 * unknown sequence is consumed whole and never printed. Cells carry a code point, a foreground and background colour and
 * attribute flags in the same encoding the phone receives ({@link #FG_DEFAULT}, palette index, {@code 0x1000000 | rgb}).
 *
 * <p>Every change stamps the touched {@link Line} with a new generation, so readers (the desktop panel, each phone
 * stream) find changed rows by comparing (line identity, generation) pairs instead of cell contents. Not thread-safe by
 * itself: {@link Terminals} feeds and reads it under the emulator's monitor.
 */
final class TerminalEmulator {
    static final int FG_DEFAULT = -1, BG_DEFAULT = -1, TRUECOLOR = 0x1000000;
    static final int BOLD = 1, DIM = 2, ITALIC = 4, UNDERLINE = 8, INVERSE = 16, STRIKE = 32, WIDE = 64, INVISIBLE = 128;
    /** The code point of the right half of a double-width character. */
    static final int WIDE_TAIL = -1;
    static final int MIN_COLS = 10, MAX_COLS = 500, MIN_ROWS = 4, MAX_ROWS = 200;

    /** One row of cells. Screen rows are exactly {@code cols} wide; scrollback rows are trimmed to their last used cell. */
    static final class Line {
        int[] cp, fg, bg;
        byte[] flags;
        /** The row continues on the next one (it was filled and wrapped), so copying joins them. */
        boolean wrapped;
        long gen;

        Line(int width, int bg) {
            cp = new int[width];
            fg = new int[width];
            this.bg = new int[width];
            flags = new byte[width];
            Arrays.fill(fg, FG_DEFAULT);
            Arrays.fill(this.bg, bg);
        }

        int width() { return cp.length; }

        void clear(int from, int to, int background) {
            from = Math.max(0, from);
            to = Math.min(cp.length, to);
            if (from >= to) return;
            Arrays.fill(cp, from, to, 0);
            Arrays.fill(fg, from, to, FG_DEFAULT);
            Arrays.fill(bg, from, to, background);
            Arrays.fill(flags, from, to, (byte) 0);
        }

        void resize(int width) {
            if (width == cp.length) return;
            int old = cp.length;
            cp = Arrays.copyOf(cp, width);
            fg = Arrays.copyOf(fg, width);
            bg = Arrays.copyOf(bg, width);
            flags = Arrays.copyOf(flags, width);
            if (width > old) {
                Arrays.fill(fg, old, width, FG_DEFAULT);
                Arrays.fill(bg, old, width, BG_DEFAULT);
            } else if (width > 0 && (flags[width - 1] & WIDE) != 0) {
                cp[width - 1] = 0; // a wide character cut in half
                flags[width - 1] = 0;
            }
            wrapped = false;
        }

        /** Cells up to the last one that shows anything (a character, a colour or a line). */
        int used() {
            for (int i = cp.length - 1; i >= 0; i--)
                if ((cp[i] != 0 && cp[i] != ' ') || bg[i] != BG_DEFAULT || (flags[i] & (INVERSE | UNDERLINE | STRIKE)) != 0) return i + 1;
            return 0;
        }

        Line trimmed() {
            int n = used();
            Line copy = new Line(0, BG_DEFAULT);
            copy.cp = Arrays.copyOf(cp, n);
            copy.fg = Arrays.copyOf(fg, n);
            copy.bg = Arrays.copyOf(bg, n);
            copy.flags = Arrays.copyOf(flags, n);
            copy.wrapped = wrapped;
            copy.gen = gen;
            return copy;
        }

        /** The row's text from {@code from} to {@code to} (cells), blanks as spaces, wide tails skipped. */
        String text(int from, int to) {
            StringBuilder b = new StringBuilder();
            for (int i = Math.max(0, from); i < Math.min(to, cp.length); i++) {
                int c = cp[i];
                if (c == WIDE_TAIL) continue;
                b.appendCodePoint(c == 0 ? ' ' : c);
            }
            return b.toString();
        }
    }

    // ── State ─────────────────────────────────────────────────────────────

    private int cols, rows;
    private Line[] main, alt, screen;
    private final ArrayDeque<Line> scrollback = new ArrayDeque<>();
    private final int scrollbackLimit;
    /** Lines ever pushed into the scrollback: row r of the screen is absolute line {@code pushed + r}. */
    private long pushed;
    private long gen;
    /** Bumped by every feed, resize or reset: a cheap "anything may have changed" check. */
    private long version;

    private int x, y;
    private boolean pendingWrap;
    private int fg = FG_DEFAULT, bg = BG_DEFAULT, flags;
    private int top, bottom;
    private boolean[] tabs;

    private boolean autowrap = true, originMode, insertMode, cursorVisible = true;
    private boolean appCursorKeys, appKeypad, bracketedPaste;
    private int mouseMode;          // 0 off, 1000, 1002 or 1003
    private boolean mouseSgr;
    private int cursorStyle;        // DECSCUSR 0..6
    private int[] charsets = {'B', 'B'};
    private int shift;              // 0 = G0, 1 = G1
    private int lastPrinted = -1;

    private final int[] saved = new int[8];
    private boolean hasSaved;
    private final int[] savedAlt = new int[8];
    private boolean hasSavedAlt;

    private String title = "", cwd;
    private long bells;

    // Parser.
    private static final int GROUND = 0, ESCAPE = 1, ESC_INTERMEDIATE = 2, CSI = 3, OSC = 4, STRING_IGNORE = 5, CSI_IGNORE = 6;
    private int state = GROUND;
    private final int[] params = new int[32];
    private final boolean[] sub = new boolean[32];
    private int paramCount;
    private boolean paramStarted;
    private int privateMarker;      // '?', '>', '<', '=' or 0
    private int intermediate;       // one intermediate byte, or 0
    private final StringBuilder osc = new StringBuilder();
    private boolean stringEsc;      // an ESC seen inside a string: '\' ends it
    private int utf8Need, utf8Code, utf8Min;

    /** Where replies to the program's queries (cursor position, device attributes) go: the pty. */
    private final Consumer<byte[]> reply;

    TerminalEmulator(int cols, int rows, int scrollbackLimit, Consumer<byte[]> reply) {
        this.cols = clampCols(cols);
        this.rows = clampRows(rows);
        this.scrollbackLimit = Math.max(0, scrollbackLimit);
        this.reply = reply == null ? bytes -> { } : reply;
        main = blankScreen(this.cols, this.rows);
        alt = blankScreen(this.cols, this.rows);
        screen = main;
        top = 0;
        bottom = this.rows - 1;
        resetTabs();
    }

    static int clampCols(int c) { return Math.max(MIN_COLS, Math.min(MAX_COLS, c)); }
    static int clampRows(int r) { return Math.max(MIN_ROWS, Math.min(MAX_ROWS, r)); }

    private Line[] blankScreen(int width, int height) {
        Line[] s = new Line[height];
        for (int i = 0; i < height; i++) s[i] = fresh(width, BG_DEFAULT);
        return s;
    }

    private Line fresh(int width, int background) {
        Line l = new Line(width, background);
        l.gen = ++gen;
        return l;
    }

    // ── Reading ───────────────────────────────────────────────────────────

    int cols() { return cols; }
    int rows() { return rows; }
    int cursorX() { return Math.min(x, cols - 1); }
    int cursorY() { return y; }
    boolean cursorVisible() { return cursorVisible; }
    int cursorStyle() { return cursorStyle; }
    boolean altScreen() { return screen == alt; }
    boolean appCursorKeys() { return appCursorKeys; }
    boolean bracketedPaste() { return bracketedPaste; }
    int mouseMode() { return mouseMode; }
    boolean mouseSgr() { return mouseSgr; }
    String title() { return title; }
    String cwd() { return cwd; }
    long bells() { return bells; }
    long version() { return version; }
    int scrollbackSize() { return scrollback.size(); }
    long pushed() { return pushed; }

    /** Screen row {@code r} (0 at the top). */
    Line line(int r) { return screen[r]; }

    /** Scrollback line {@code i}, 0 the oldest kept. */
    Line scrollbackLine(int i) {
        if (i < 0 || i >= scrollback.size()) return null;
        // ArrayDeque has no index access; scrollback reads are rare (scrolling back, phone history), so walk from the nearer end.
        if (i < scrollback.size() / 2) {
            var it = scrollback.iterator();
            for (int k = 0; k < i; k++) it.next();
            return it.next();
        }
        var it = scrollback.descendingIterator();
        for (int k = scrollback.size() - 1; k > i; k--) it.next();
        return it.next();
    }

    /**
     * A line by its absolute number: scrollback lines from {@code pushed - scrollbackSize}, then the screen. Null when
     * it has been dropped from the scrollback or is below the screen. The alternate screen has no scrollback above it.
     */
    Line absolute(long n) {
        long firstScreen = pushed;
        if (n >= firstScreen && n < firstScreen + rows) return screen[(int) (n - firstScreen)];
        if (screen == alt) return null;
        long firstKept = pushed - scrollback.size();
        if (n < firstKept || n >= firstScreen) return null;
        return scrollbackLine((int) (n - firstKept));
    }

    /** Scrollback lines [from, to) copied out (for walking many at once). */
    Line[] scrollbackRange(int from, int to) {
        from = Math.max(0, from);
        to = Math.min(scrollback.size(), to);
        if (to <= from) return new Line[0];
        Line[] out = new Line[to - from];
        int i = 0, k = 0;
        for (Line l : scrollback) {
            if (i >= from && i < to) out[k++] = l;
            if (++i >= to) break;
        }
        return out;
    }

    // ── Feeding ───────────────────────────────────────────────────────────

    void feed(byte[] data) { feed(data, 0, data.length); }

    void feed(byte[] data, int offset, int length) {
        version++;
        for (int i = offset; i < offset + length; i++) {
            int b = data[i] & 0xff;
            if (utf8Need > 0) {
                if ((b & 0xc0) == 0x80) {
                    utf8Code = (utf8Code << 6) | (b & 0x3f);
                    if (--utf8Need == 0) {
                        int c = utf8Code;
                        if (c < utf8Min || c > 0x10ffff || (c >= 0xd800 && c <= 0xdfff)) c = 0xfffd;
                        codepoint(c);
                    }
                    continue;
                }
                utf8Need = 0;
                codepoint(0xfffd);
                // fall through: this byte starts something new
            }
            if (b < 0x80) codepoint(b);
            else if ((b & 0xe0) == 0xc0) { utf8Need = 1; utf8Code = b & 0x1f; utf8Min = 0x80; }
            else if ((b & 0xf0) == 0xe0) { utf8Need = 2; utf8Code = b & 0x0f; utf8Min = 0x800; }
            else if ((b & 0xf8) == 0xf0) { utf8Need = 3; utf8Code = b & 0x07; utf8Min = 0x10000; }
            else codepoint(0xfffd);
        }
    }

    void feed(String text) { feed(text.getBytes(StandardCharsets.UTF_8)); }

    private void codepoint(int c) {
        // Controls act in every state except inside strings (where only ESC, BEL, CAN and SUB matter).
        if (state == OSC || state == STRING_IGNORE) {
            if (c == 0x07) { if (state == OSC) oscDone(); state = GROUND; return; }
            if (c == 0x1b) { stringEsc = true; return; }
            if (stringEsc) {
                stringEsc = false;
                if (c == '\\') { if (state == OSC) oscDone(); state = GROUND; return; }
                // ESC followed by something else aborts the string and starts an escape sequence.
                state = ESCAPE;
                intermediate = 0;
                escape(c);
                return;
            }
            if (c == 0x18 || c == 0x1a) { state = GROUND; return; }
            if (state == OSC && osc.length() < 4096) osc.appendCodePoint(c);
            return;
        }
        if (c == 0x1b) { state = ESCAPE; intermediate = 0; return; }
        if (c == 0x18 || c == 0x1a) { state = GROUND; return; }
        if (c < 0x20 || c == 0x7f) {
            if (c != 0x7f) control(c);
            return;
        }
        if (c >= 0x80 && c < 0xa0) return; // C1 controls: not used in UTF-8 mode
        switch (state) {
            case ESCAPE -> escape(c);
            case ESC_INTERMEDIATE -> escapeIntermediate(c);
            case CSI -> csiByte(c);
            case CSI_IGNORE -> { if (c >= 0x40 && c <= 0x7e) state = GROUND; }
            default -> print(c);
        }
    }

    private void control(int c) {
        switch (c) {
            case 0x07 -> bells++;
            case 0x08 -> { x = Math.max(0, Math.min(x, cols - 1) - 1); pendingWrap = false; }
            case 0x09 -> tab(1);
            case 0x0a, 0x0b, 0x0c -> index();
            case 0x0d -> { x = 0; pendingWrap = false; }
            case 0x0e -> shift = 1;
            case 0x0f -> shift = 0;
            default -> { }
        }
    }

    // ── Escape sequences ──────────────────────────────────────────────────

    private void escape(int c) {
        state = GROUND;
        switch (c) {
            case '[' -> { state = CSI; paramCount = 0; paramStarted = false; privateMarker = 0; intermediate = 0; Arrays.fill(params, 0); Arrays.fill(sub, false); }
            case ']' -> { state = OSC; osc.setLength(0); stringEsc = false; }
            case 'P', 'X', '^', '_' -> { state = STRING_IGNORE; stringEsc = false; }
            case '7' -> saveCursor();
            case '8' -> restoreCursor();
            case 'D' -> index();
            case 'E' -> { x = 0; pendingWrap = false; index(); }
            case 'M' -> reverseIndex();
            case 'H' -> { if (x < cols) tabs[x] = true; }
            case 'c' -> reset();
            case '=' -> appKeypad = true;
            case '>' -> appKeypad = false;
            case '(', ')', '*', '+', '#', ' ', '%' -> { intermediate = c; state = ESC_INTERMEDIATE; }
            default -> { }
        }
    }

    private void escapeIntermediate(int c) {
        if (c >= 0x20 && c <= 0x2f) return; // further intermediates
        state = GROUND;
        switch (intermediate) {
            case '(' -> charsets[0] = c;
            case ')' -> charsets[1] = c;
            case '#' -> { if (c == '8') alignmentTest(); }
            default -> { }
        }
    }

    private void csiByte(int c) {
        if (c >= '0' && c <= '9') {
            if (paramCount == 0) paramCount = 1;
            int i = paramCount - 1;
            if (i < params.length) params[i] = Math.min(99999, params[i] * 10 + (c - '0'));
            paramStarted = true;
            return;
        }
        if (c == ';' || c == ':') {
            if (paramCount == 0) paramCount = 1;
            if (paramCount < params.length) {
                sub[paramCount] = c == ':';
                paramCount++;
            }
            paramStarted = true;
            return;
        }
        if (c >= '<' && c <= '?') {
            if (paramStarted || privateMarker != 0) { state = CSI_IGNORE; return; }
            privateMarker = c;
            return;
        }
        if (c >= 0x20 && c <= 0x2f) { intermediate = c; return; }
        if (c >= 0x40 && c <= 0x7e) {
            state = GROUND;
            csi(c);
            return;
        }
        state = CSI_IGNORE;
    }

    private int param(int i, int fallback) {
        if (i >= paramCount) return fallback;
        int v = params[i];
        return v == 0 ? fallback : v;
    }

    private void csi(int finalByte) {
        if (intermediate == ' ' && finalByte == 'q') { cursorStyle = Math.min(6, param(0, 0)); return; }
        if (intermediate != 0 || privateMarker == '<' || privateMarker == '=') return; // DECSTR, DECRQM, … not supported
        if (privateMarker == '>') {
            if (finalByte == 'c') send("\u001b[>0;276;0c");
            return;
        }
        if (privateMarker == '?') {
            switch (finalByte) {
                case 'h' -> { for (int i = 0; i < Math.max(1, paramCount); i++) privateMode(params[i], true); }
                case 'l' -> { for (int i = 0; i < Math.max(1, paramCount); i++) privateMode(params[i], false); }
                case 'J' -> eraseDisplay(param(0, 0));
                case 'K' -> eraseLine(param(0, 0));
                default -> { }
            }
            return;
        }
        int n = param(0, 1);
        switch (finalByte) {
            case '@' -> insertChars(n);
            case 'A' -> moveTo(x, y - n, true);
            case 'B', 'e' -> moveTo(x, y + n, true);
            case 'C', 'a' -> moveTo(x + n, y, false);
            case 'D' -> moveTo(x - n, y, false);
            case 'E' -> moveTo(0, y + n, true);
            case 'F' -> moveTo(0, y - n, true);
            case 'G', '`' -> moveTo(n - 1, y, false);
            case 'H', 'f' -> cursorPosition(param(0, 1), param(1, 1));
            case 'I' -> tab(n);
            case 'J' -> eraseDisplay(param(0, 0));
            case 'K' -> eraseLine(param(0, 0));
            case 'L' -> insertLines(n);
            case 'M' -> deleteLines(n);
            case 'P' -> deleteChars(n);
            case 'S' -> scrollUp(top, bottom, n);
            case 'T' -> scrollDown(top, bottom, n);
            case 'X' -> eraseChars(n);
            case 'Z' -> tab(-n);
            case 'b' -> { if (lastPrinted >= 0) for (int i = 0; i < Math.min(n, 65535); i++) print(lastPrinted); }
            case 'c' -> { if (param(0, 0) == 0) send("\u001b[?62;22c"); }
            case 'd' -> moveTo(x, (originMode ? top : 0) + n - 1, false);
            case 'g' -> { int mode = param(0, 0); if (mode == 0 && x < cols) tabs[x] = false; else if (mode == 3) Arrays.fill(tabs, false); }
            case 'h' -> { for (int i = 0; i < Math.max(1, paramCount); i++) if (params[i] == 4) insertMode = true; }
            case 'l' -> { for (int i = 0; i < Math.max(1, paramCount); i++) if (params[i] == 4) insertMode = false; }
            case 'm' -> sgr();
            case 'n' -> {
                int q = param(0, 0);
                if (q == 5) send("\u001b[0n");
                else if (q == 6) send("\u001b[" + (y - (originMode ? top : 0) + 1) + ";" + (Math.min(x, cols - 1) + 1) + "R");
            }
            case 'r' -> setScrollRegion(param(0, 1), param(1, rows));
            case 's' -> { if (paramCount == 0) saveCursor(); }
            case 'u' -> { if (paramCount == 0) restoreCursor(); }
            default -> { }
        }
    }

    private void privateMode(int mode, boolean on) {
        switch (mode) {
            case 1 -> appCursorKeys = on;
            case 6 -> { originMode = on; cursorPosition(1, 1); }
            case 7 -> { autowrap = on; if (!on) pendingWrap = false; }
            case 25 -> cursorVisible = on;
            case 47, 1047 -> useAlternate(on, false);
            case 1048 -> { if (on) saveCursor(); else restoreCursor(); }
            case 1049 -> useAlternate(on, true);
            case 1000, 1002, 1003 -> mouseMode = on ? mode : (mouseMode == mode ? 0 : mouseMode);
            case 1006 -> mouseSgr = on;
            case 2004 -> bracketedPaste = on;
            default -> { }
        }
        touchAll();
    }

    private void oscDone() {
        String text = osc.toString();
        int semi = text.indexOf(';');
        String code = semi < 0 ? text : text.substring(0, semi), value = semi < 0 ? "" : text.substring(semi + 1);
        switch (code) {
            case "0", "2" -> title = value.length() > 256 ? value.substring(0, 256) : value;
            case "7" -> cwd = fileUrlPath(value);
            default -> { }
        }
        osc.setLength(0);
    }

    /** {@code file://host/some%20path} → {@code /some path}; null when it isn't a file URL. */
    static String fileUrlPath(String url) {
        if (url == null || !url.startsWith("file://")) return null;
        int slash = url.indexOf('/', 7);
        if (slash < 0) return null;
        try {
            return java.net.URLDecoder.decode(url.substring(slash).replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return url.substring(slash);
        }
    }

    private void send(String s) { reply.accept(s.getBytes(StandardCharsets.UTF_8)); }

    // ── Printing ──────────────────────────────────────────────────────────

    private void print(int c) {
        int set = charsets[shift];
        if (set == '0' && c >= 0x5f && c <= 0x7e) c = DEC_GRAPHICS[c - 0x5f];
        int w = width(c);
        if (w == 0) return; // combining marks and zero-width characters aren't drawn separately
        lastPrinted = c;
        if (pendingWrap) {
            if (autowrap) {
                screen[y].wrapped = true;
                touch(y);
                x = 0;
                index();
            }
            pendingWrap = false;
        }
        if (w == 2 && x >= cols - 1) {
            if (autowrap) {
                screen[y].clear(x, cols, bg);
                screen[y].wrapped = true;
                touch(y);
                x = 0;
                index();
            } else {
                x = cols - 2;
            }
        }
        Line line = screen[y];
        if (insertMode) shiftRight(line, x, w);
        breakWide(line, x);
        if (w == 2) breakWide(line, x + 1);
        line.cp[x] = c;
        line.fg[x] = fg;
        line.bg[x] = bg;
        line.flags[x] = (byte) (flags | (w == 2 ? WIDE : 0));
        if (w == 2) {
            line.cp[x + 1] = WIDE_TAIL;
            line.fg[x + 1] = fg;
            line.bg[x + 1] = bg;
            line.flags[x + 1] = (byte) flags;
        }
        touch(y);
        x += w;
        if (x >= cols) {
            x = cols - 1;
            pendingWrap = autowrap;
        }
    }

    /** Overwriting either half of a wide character blanks the other half. */
    private void breakWide(Line line, int at) {
        if (at < 0 || at >= cols) return;
        if (line.cp[at] == WIDE_TAIL && at > 0) { line.cp[at - 1] = 0; line.flags[at - 1] &= ~WIDE; }
        if ((line.flags[at] & WIDE) != 0 && at + 1 < cols) { line.cp[at + 1] = 0; }
        line.flags[at] &= ~WIDE;
    }

    private void shiftRight(Line line, int from, int n) {
        if (from >= cols) return;
        n = Math.min(n, cols - from);
        System.arraycopy(line.cp, from, line.cp, from + n, cols - from - n);
        System.arraycopy(line.fg, from, line.fg, from + n, cols - from - n);
        System.arraycopy(line.bg, from, line.bg, from + n, cols - from - n);
        System.arraycopy(line.flags, from, line.flags, from + n, cols - from - n);
        line.clear(from, from + n, bg);
    }

    private void tab(int n) {
        pendingWrap = false;
        int col = Math.min(x, cols - 1);
        if (n > 0) {
            for (int k = 0; k < n; k++) {
                col++;
                while (col < cols - 1 && !tabs[col]) col++;
                if (col >= cols - 1) { col = cols - 1; break; }
            }
        } else {
            for (int k = 0; k < -n; k++) {
                col--;
                while (col > 0 && !tabs[col]) col--;
                if (col <= 0) { col = 0; break; }
            }
        }
        x = col;
    }

    // ── Cursor and scrolling ──────────────────────────────────────────────

    private void moveTo(int nx, int ny, boolean clampToRegion) {
        pendingWrap = false;
        x = Math.max(0, Math.min(cols - 1, nx));
        int lo = 0, hi = rows - 1;
        if (clampToRegion || originMode) {
            // Vertical moves stop at the scroll region's edges when the cursor starts inside it.
            if (originMode || (y >= top && y <= bottom)) { lo = top; hi = bottom; }
        }
        y = Math.max(lo, Math.min(hi, ny));
    }

    private void cursorPosition(int row, int col) {
        pendingWrap = false;
        int base = originMode ? top : 0, limit = originMode ? bottom : rows - 1;
        y = Math.max(base, Math.min(limit, base + row - 1));
        x = Math.max(0, Math.min(cols - 1, col - 1));
    }

    private void index() {
        pendingWrap = false;
        if (y == bottom) scrollUp(top, bottom, 1);
        else if (y < rows - 1) y++;
    }

    private void reverseIndex() {
        pendingWrap = false;
        if (y == top) scrollDown(top, bottom, 1);
        else if (y > 0) y--;
    }

    private void scrollUp(int from, int to, int n) {
        n = Math.min(n, to - from + 1);
        for (int k = 0; k < n; k++) {
            Line gone = screen[from];
            if (screen == main && from == 0) {
                scrollback.addLast(gone.trimmed());
                pushed++;
                while (scrollback.size() > scrollbackLimit) scrollback.removeFirst();
            }
            System.arraycopy(screen, from + 1, screen, from, to - from);
            screen[to] = fresh(cols, bg);
        }
        touchRange(from, to);
    }

    private void scrollDown(int from, int to, int n) {
        n = Math.min(n, to - from + 1);
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, from, screen, from + 1, to - from);
            screen[from] = fresh(cols, bg);
        }
        touchRange(from, to);
    }

    private void setScrollRegion(int t, int b) {
        t = Math.max(1, t);
        b = Math.min(rows, b);
        if (t >= b) return;
        top = t - 1;
        bottom = b - 1;
        cursorPosition(1, 1);
    }

    private void insertLines(int n) {
        if (y < top || y > bottom) return;
        scrollDown(y, bottom, n);
        x = 0;
        pendingWrap = false;
    }

    private void deleteLines(int n) {
        if (y < top || y > bottom) return;
        // Deleting lines inside the screen never feeds the scrollback.
        n = Math.min(n, bottom - y + 1);
        for (int k = 0; k < n; k++) {
            System.arraycopy(screen, y + 1, screen, y, bottom - y);
            screen[bottom] = fresh(cols, bg);
        }
        touchRange(y, bottom);
        x = 0;
        pendingWrap = false;
    }

    private void insertChars(int n) {
        pendingWrap = false;
        Line line = screen[y];
        breakWide(line, x);
        shiftRight(line, x, n);
        touch(y);
    }

    private void deleteChars(int n) {
        pendingWrap = false;
        Line line = screen[y];
        int from = Math.min(x, cols - 1);
        n = Math.min(n, cols - from);
        breakWide(line, from);
        if (from + n < cols) breakWide(line, from + n);
        System.arraycopy(line.cp, from + n, line.cp, from, cols - from - n);
        System.arraycopy(line.fg, from + n, line.fg, from, cols - from - n);
        System.arraycopy(line.bg, from + n, line.bg, from, cols - from - n);
        System.arraycopy(line.flags, from + n, line.flags, from, cols - from - n);
        line.clear(cols - n, cols, bg);
        touch(y);
    }

    private void eraseChars(int n) {
        pendingWrap = false;
        Line line = screen[y];
        int from = Math.min(x, cols - 1);
        breakWide(line, from);
        if (from + n < cols) breakWide(line, from + n);
        line.clear(from, from + n, bg);
        touch(y);
    }

    private void eraseLine(int mode) {
        Line line = screen[y];
        int col = Math.min(x, cols - 1);
        switch (mode) {
            case 0 -> { breakWide(line, col); line.clear(col, cols, bg); line.wrapped = false; }
            case 1 -> { if (col + 1 < cols) breakWide(line, col + 1); line.clear(0, col + 1, bg); }
            case 2 -> { line.clear(0, cols, bg); line.wrapped = false; }
            default -> { return; }
        }
        touch(y);
    }

    private void eraseDisplay(int mode) {
        switch (mode) {
            case 0 -> {
                eraseLine(0);
                for (int r = y + 1; r < rows; r++) { screen[r].clear(0, cols, bg); screen[r].wrapped = false; }
                touchRange(y, rows - 1);
            }
            case 1 -> {
                eraseLine(1);
                for (int r = 0; r < y; r++) { screen[r].clear(0, cols, bg); screen[r].wrapped = false; }
                touchRange(0, y);
            }
            case 2 -> {
                for (int r = 0; r < rows; r++) { screen[r].clear(0, cols, bg); screen[r].wrapped = false; }
                touchRange(0, rows - 1);
            }
            case 3 -> { scrollback.clear(); version++; }
            default -> { }
        }
    }

    private void alignmentTest() {
        for (int r = 0; r < rows; r++) {
            screen[r].clear(0, cols, BG_DEFAULT);
            Arrays.fill(screen[r].cp, 'E');
        }
        touchRange(0, rows - 1);
        top = 0;
        bottom = rows - 1;
        cursorPosition(1, 1);
    }

    private void saveCursor() {
        int[] s = screen == alt ? savedAlt : saved;
        s[0] = x; s[1] = y; s[2] = fg; s[3] = bg; s[4] = flags; s[5] = pendingWrap ? 1 : 0; s[6] = originMode ? 1 : 0; s[7] = charsets[0];
        if (screen == alt) hasSavedAlt = true; else hasSaved = true;
    }

    private void restoreCursor() {
        boolean onAlt = screen == alt;
        if (!(onAlt ? hasSavedAlt : hasSaved)) { cursorPosition(1, 1); return; }
        int[] s = onAlt ? savedAlt : saved;
        x = Math.min(s[0], cols - 1); y = Math.min(s[1], rows - 1); fg = s[2]; bg = s[3]; flags = s[4];
        pendingWrap = s[5] == 1 && x == cols - 1; originMode = s[6] == 1; charsets[0] = s[7];
    }

    private void useAlternate(boolean on, boolean saveAndClear) {
        if (on == (screen == alt)) return;
        if (on) {
            if (saveAndClear) saveCursor();
            screen = alt;
            if (saveAndClear) for (Line l : alt) { l.clear(0, cols, BG_DEFAULT); l.wrapped = false; }
        } else {
            screen = main;
            if (saveAndClear) restoreCursor();
        }
        top = 0;
        bottom = rows - 1;
        x = Math.min(x, cols - 1);
        touchAll();
    }

    private void reset() {
        screen = main;
        for (Line l : main) { l.clear(0, cols, BG_DEFAULT); l.wrapped = false; }
        for (Line l : alt) { l.clear(0, cols, BG_DEFAULT); l.wrapped = false; }
        scrollback.clear();
        x = y = 0;
        pendingWrap = false;
        fg = FG_DEFAULT; bg = BG_DEFAULT; flags = 0;
        top = 0; bottom = rows - 1;
        autowrap = true; originMode = false; insertMode = false; cursorVisible = true;
        appCursorKeys = false; appKeypad = false; bracketedPaste = false; mouseMode = 0; mouseSgr = false; cursorStyle = 0;
        charsets = new int[]{'B', 'B'};
        shift = 0;
        hasSaved = hasSavedAlt = false;
        title = "";
        resetTabs();
        touchAll();
    }

    private void resetTabs() {
        tabs = new boolean[cols];
        for (int i = 8; i < cols; i += 8) tabs[i] = true;
    }

    private void touch(int r) { screen[r].gen = ++gen; }

    private void touchRange(int from, int to) { for (int r = Math.max(0, from); r <= Math.min(rows - 1, to); r++) screen[r].gen = ++gen; }

    private void touchAll() { touchRange(0, rows - 1); }

    // ── SGR ───────────────────────────────────────────────────────────────

    private void sgr() {
        if (paramCount == 0) { fg = FG_DEFAULT; bg = BG_DEFAULT; flags = 0; return; }
        for (int i = 0; i < paramCount; i++) {
            int p = params[i];
            // A colon sub-parameter belongs to the parameter before it (38:2::r:g:b, 4:3); skip strays.
            if (sub[i]) continue;
            int subs = 0;
            while (i + 1 + subs < paramCount && sub[i + 1 + subs]) subs++;
            switch (p) {
                case 0 -> { fg = FG_DEFAULT; bg = BG_DEFAULT; flags = 0; }
                case 1 -> flags |= BOLD;
                case 2 -> flags |= DIM;
                case 3 -> flags |= ITALIC;
                case 4 -> { if (subs > 0 && params[i + 1] == 0) flags &= ~UNDERLINE; else flags |= UNDERLINE; }
                case 7 -> flags |= INVERSE;
                case 8 -> flags |= INVISIBLE;
                case 9 -> flags |= STRIKE;
                case 21 -> flags |= UNDERLINE;
                case 22 -> flags &= ~(BOLD | DIM);
                case 23 -> flags &= ~ITALIC;
                case 24 -> flags &= ~UNDERLINE;
                case 27 -> flags &= ~INVERSE;
                case 28 -> flags &= ~INVISIBLE;
                case 29 -> flags &= ~STRIKE;
                case 39 -> fg = FG_DEFAULT;
                case 49 -> bg = BG_DEFAULT;
                case 38, 48, 58 -> {
                    int[] colour = new int[1];
                    int used = subs > 0 ? extendedColourColon(i + 1, subs, colour) : extendedColour(i + 1, colour);
                    if (used < 0) return; // malformed: stop, as xterm does
                    if (p == 38) fg = colour[0]; else if (p == 48) bg = colour[0];
                    i += subs > 0 ? subs : used;
                    continue;
                }
                case 59 -> { }
                default -> {
                    if (p >= 30 && p <= 37) fg = p - 30;
                    else if (p >= 40 && p <= 47) bg = p - 40;
                    else if (p >= 90 && p <= 97) fg = p - 90 + 8;
                    else if (p >= 100 && p <= 107) bg = p - 100 + 8;
                }
            }
            i += subs;
        }
    }

    /** 38;5;n or 38;2;r;g;b: the colour into out[0]; returns how many parameters after 38 it used, or -1. */
    private int extendedColour(int at, int[] out) {
        if (at >= paramCount) return -1;
        int kind = params[at];
        if (kind == 5) {
            if (at + 1 >= paramCount) return -1;
            out[0] = Math.min(255, params[at + 1]);
            return 2;
        }
        if (kind == 2) {
            if (at + 3 >= paramCount) return -1;
            out[0] = TRUECOLOR | (Math.min(255, params[at + 1]) << 16) | (Math.min(255, params[at + 2]) << 8) | Math.min(255, params[at + 3]);
            return 4;
        }
        return -1;
    }

    /** 38:5:n, 38:2:r:g:b or 38:2:colourspace:r:g:b. */
    private int extendedColourColon(int at, int subs, int[] out) {
        int kind = params[at];
        if (kind == 5 && subs >= 2) { out[0] = Math.min(255, params[at + 1]); return subs; }
        if (kind == 2 && subs >= 4) {
            int base = subs >= 5 ? at + 2 : at + 1;
            out[0] = TRUECOLOR | (Math.min(255, params[base]) << 16) | (Math.min(255, params[base + 1]) << 8) | Math.min(255, params[base + 2]);
            return subs;
        }
        return -1;
    }

    // ── Resizing ──────────────────────────────────────────────────────────

    /** Resizes like xterm: rows cut off above the cursor go to the scrollback, growing pulls them back; no reflow. */
    void resize(int newCols, int newRows) {
        newCols = clampCols(newCols);
        newRows = clampRows(newRows);
        if (newCols == cols && newRows == rows) return;
        version++;
        for (Line l : main) l.resize(newCols);
        for (Line l : alt) l.resize(newCols);
        boolean onAlt = screen == alt;
        main = resizeRows(main, newCols, newRows, !onAlt);
        alt = resizeRows(alt, newCols, newRows, false);
        screen = onAlt ? alt : main;
        // The saved main-screen cursor follows the rows the main screen gained or lost.
        cols = newCols;
        rows = newRows;
        x = Math.min(x, cols - 1);
        y = Math.max(0, Math.min(y, rows - 1));
        pendingWrap = false;
        top = 0;
        bottom = rows - 1;
        boolean[] old = tabs;
        resetTabs();
        System.arraycopy(old, 0, tabs, 0, Math.min(old.length, tabs.length));
        for (int i = old.length; i < tabs.length; i++) tabs[i] = i % 8 == 0;
        touchAll();
    }

    private Line[] resizeRows(Line[] s, int newCols, int newRows, boolean moveCursor) {
        int oldRows = s.length;
        if (newRows == oldRows) return s;
        Line[] out = new Line[newRows];
        if (newRows < oldRows) {
            int cursorRow = moveCursor ? y : 0;
            // Keep the cursor's row on screen: drop from the top (into the scrollback) only as much as needed.
            int dropTop = s == main ? Math.max(0, cursorRow - newRows + 1) : 0;
            for (int i = 0; i < dropTop; i++) {
                scrollback.addLast(s[i].trimmed());
                pushed++;
            }
            while (scrollback.size() > scrollbackLimit) scrollback.removeFirst();
            // Blank rows below the cursor go first, then rows from the top.
            int keepFrom = dropTop;
            int available = oldRows - keepFrom;
            if (available > newRows) {
                int extra = available - newRows;
                int below = oldRows - 1 - Math.max(cursorRow, keepFrom);
                int cutBottom = Math.min(extra, Math.max(0, below));
                int cutTop = extra - cutBottom;
                if (s == main) for (int i = 0; i < cutTop; i++) { scrollback.addLast(s[keepFrom + i].trimmed()); pushed++; }
                keepFrom += cutTop;
            }
            System.arraycopy(s, keepFrom, out, 0, newRows);
            if (moveCursor) y = Math.max(0, cursorRow - keepFrom);
            while (scrollback.size() > scrollbackLimit) scrollback.removeFirst();
        } else {
            int grow = newRows - oldRows;
            int pull = s == main ? Math.min(grow, scrollback.size()) : 0;
            // xterm pulls lines back from the scrollback when the cursor sits at the bottom.
            if (moveCursor && y < oldRows - 1) pull = 0;
            for (int i = pull - 1; i >= 0; i--) {
                Line back = scrollback.removeLast();
                pushed--;
                back.resize(newCols);
                out[i] = back;
            }
            System.arraycopy(s, 0, out, pull, oldRows);
            for (int i = pull + oldRows; i < newRows; i++) out[i] = fresh(newCols, BG_DEFAULT);
            if (moveCursor) y += pull;
        }
        return out;
    }

    // ── Keys the program receives ─────────────────────────────────────────

    /**
     * What xterm sends for {@code key} with modifiers in this terminal's modes (REMOTE.md, /v1/terminal/input): named keys
     * or a single character. Null for an unknown key.
     */
    byte[] encodeKey(String key, boolean ctrl, boolean alt, boolean shift) {
        if (key == null || key.isEmpty()) return null;
        int mods = 1 + (shift ? 1 : 0) + (alt ? 2 : 0) + (ctrl ? 4 : 0);
        String out = switch (key) {
            case "enter" -> alt ? "\u001b\r" : "\r";
            case "tab" -> shift ? "\u001b[Z" : alt ? "\u001b\t" : "\t";
            case "backspace" -> (alt ? "\u001b" : "") + (ctrl ? "\b" : "\u007f");
            case "escape" -> alt ? "\u001b\u001b" : "\u001b";
            case "up" -> cursorKey('A', mods);
            case "down" -> cursorKey('B', mods);
            case "right" -> cursorKey('C', mods);
            case "left" -> cursorKey('D', mods);
            case "home" -> cursorKey('H', mods);
            case "end" -> cursorKey('F', mods);
            case "insert" -> tilde(2, mods);
            case "delete" -> tilde(3, mods);
            case "pageup" -> tilde(5, mods);
            case "pagedown" -> tilde(6, mods);
            case "f1" -> function('P', mods);
            case "f2" -> function('Q', mods);
            case "f3" -> function('R', mods);
            case "f4" -> function('S', mods);
            case "f5" -> tilde(15, mods);
            case "f6" -> tilde(17, mods);
            case "f7" -> tilde(18, mods);
            case "f8" -> tilde(19, mods);
            case "f9" -> tilde(20, mods);
            case "f10" -> tilde(21, mods);
            case "f11" -> tilde(23, mods);
            case "f12" -> tilde(24, mods);
            case "space" -> ctrl ? "\u0000" : (alt ? "\u001b " : " ");
            default -> character(key, ctrl, alt, shift);
        };
        return out == null ? null : out.getBytes(StandardCharsets.UTF_8);
    }

    private String cursorKey(char c, int mods) {
        if (mods > 1) return "\u001b[1;" + mods + c;
        return (appCursorKeys ? "\u001bO" : "\u001b[") + c;
    }

    private static String tilde(int code, int mods) { return "\u001b[" + code + (mods > 1 ? ";" + mods : "") + "~"; }

    private static String function(char c, int mods) { return mods > 1 ? "\u001b[1;" + mods + c : "\u001bO" + c; }

    private static String character(String key, boolean ctrl, boolean alt, boolean shift) {
        if (key.codePointCount(0, key.length()) != 1) return null;
        int c = key.codePointAt(0);
        String prefix = alt ? "\u001b" : "";
        if (ctrl) {
            int lower = Character.toLowerCase(c);
            int code;
            if (lower >= 'a' && lower <= 'z') code = lower - 'a' + 1;
            else code = switch (c) {
                case '@', ' ', '2', '`' -> 0;
                case '[', '3', '{' -> 27;
                case '\\', '4', '|' -> 28;
                case ']', '5', '}' -> 29;
                case '^', '6', '~' -> 30;
                case '_', '-', '7', '/' -> 31;
                case '8', '?' -> 127;
                default -> -1;
            };
            if (code >= 0) return prefix + (char) code;
        }
        if (shift && c < 128 && Character.isLetter(c)) c = Character.toUpperCase(c);
        return prefix + new String(Character.toChars(c));
    }

    /** Pasted text as the program should get it: newlines as Enter, wrapped in bracketed-paste markers when asked for. */
    byte[] encodePaste(String text) {
        String body = text.replace("\r\n", "\r").replace('\n', '\r');
        if (bracketedPaste) body = "\u001b[200~" + body.replace("\u001b[201~", "") + "\u001b[201~";
        return body.getBytes(StandardCharsets.UTF_8);
    }

    /** The wheel over the grid for a program that asked for mouse reports: one SGR (or X10) wheel event at a cell. */
    byte[] encodeWheel(boolean up, int col, int row) {
        int button = up ? 64 : 65;
        String s = mouseSgr ? "\u001b[<" + button + ";" + (col + 1) + ";" + (row + 1) + "M"
                : "\u001b[M" + (char) (32 + button) + (char) (33 + Math.min(col, 222)) + (char) (33 + Math.min(row, 222));
        return s.getBytes(mouseSgr ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1);
    }

    // ── Character widths ──────────────────────────────────────────────────

    /** Cells a code point takes: 0 for combining marks and format characters, 2 for East Asian wide and emoji, else 1. */
    static int width(int c) {
        if (c < 0x300) return c == 0xad ? 1 : 1;
        int type = Character.getType(c);
        if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK || (type == Character.FORMAT && c != 0x600)) return 0;
        if (c >= 0x1160 && c <= 0x11ff) return 0; // Hangul medial vowels and final consonants combine
        int lo = 0, hi = WIDE_RANGES.length / 2 - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (c < WIDE_RANGES[mid * 2]) hi = mid - 1;
            else if (c > WIDE_RANGES[mid * 2 + 1]) lo = mid + 1;
            else return 2;
        }
        return 1;
    }

    private static final int[] WIDE_RANGES = {
            0x1100, 0x115f, 0x231a, 0x231b, 0x2329, 0x232a, 0x23e9, 0x23ec, 0x23f0, 0x23f0, 0x23f3, 0x23f3, 0x25fd, 0x25fe,
            0x2614, 0x2615, 0x2648, 0x2653, 0x267f, 0x267f, 0x2693, 0x2693, 0x26a1, 0x26a1, 0x26aa, 0x26ab, 0x26bd, 0x26be,
            0x26c4, 0x26c5, 0x26ce, 0x26ce, 0x26d4, 0x26d4, 0x26ea, 0x26ea, 0x26f2, 0x26f3, 0x26f5, 0x26f5, 0x26fa, 0x26fa,
            0x26fd, 0x26fd, 0x2705, 0x2705, 0x270a, 0x270b, 0x2728, 0x2728, 0x274c, 0x274c, 0x274e, 0x274e, 0x2753, 0x2755,
            0x2757, 0x2757, 0x2795, 0x2797, 0x27b0, 0x27b0, 0x27bf, 0x27bf, 0x2b1b, 0x2b1c, 0x2b50, 0x2b50, 0x2b55, 0x2b55,
            0x2e80, 0x303e, 0x3041, 0x33ff, 0x3400, 0x4dbf, 0x4e00, 0x9fff, 0xa000, 0xa4cf, 0xa960, 0xa97f, 0xac00, 0xd7a3,
            0xf900, 0xfaff, 0xfe10, 0xfe19, 0xfe30, 0xfe6f, 0xff00, 0xff60, 0xffe0, 0xffe6, 0x16fe0, 0x16fe4, 0x17000, 0x18aff,
            0x1b000, 0x1b2ff, 0x1f004, 0x1f004, 0x1f0cf, 0x1f0cf, 0x1f18e, 0x1f18e, 0x1f191, 0x1f19a, 0x1f200, 0x1f251,
            0x1f300, 0x1f320, 0x1f32d, 0x1f335, 0x1f337, 0x1f37c, 0x1f37e, 0x1f393, 0x1f3a0, 0x1f3ca, 0x1f3cf, 0x1f3d3,
            0x1f3e0, 0x1f3f0, 0x1f3f4, 0x1f3f4, 0x1f3f8, 0x1f43e, 0x1f440, 0x1f440, 0x1f442, 0x1f4fc, 0x1f4ff, 0x1f53d,
            0x1f54b, 0x1f54e, 0x1f550, 0x1f567, 0x1f57a, 0x1f57a, 0x1f595, 0x1f596, 0x1f5a4, 0x1f5a4, 0x1f5fb, 0x1f64f,
            0x1f680, 0x1f6c5, 0x1f6cc, 0x1f6cc, 0x1f6d0, 0x1f6d2, 0x1f6d5, 0x1f6d7, 0x1f6dc, 0x1f6df, 0x1f6eb, 0x1f6ec,
            0x1f6f4, 0x1f6fc, 0x1f7e0, 0x1f7eb, 0x1f7f0, 0x1f7f0, 0x1f90c, 0x1f93a, 0x1f93c, 0x1f945, 0x1f947, 0x1f9ff,
            0x1fa70, 0x1faff, 0x20000, 0x2fffd, 0x30000, 0x3fffd,
    };

    /** DEC special graphics for 0x5f..0x7e (line drawing in ESC ( 0). */
    private static final int[] DEC_GRAPHICS = {
            ' ', '◆', '▒', '␉', '␌', '␍', '␊', '°', '±', '␤', '␋', '┘', '┐', '┌', '└', '┼',
            '⎺', '⎻', '─', '⎼', '⎽', '├', '┤', '┴', '┬', '│', '≤', '≥', 'π', '≠', '£', '·',
    };
}
