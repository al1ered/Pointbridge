import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The terminal (REMOTE.md, Terminal): the emulator on recorded sequences, key and paste encoding per mode, the pty
 * helper end to end, sessions, the phone's line encoding and the endpoints (with the phone switch off and on).
 */
public class TerminalTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        printingAndWrapping();
        cursorAndErase();
        scrollRegions();
        alternateScreen();
        colours();
        unicode();
        titlesAndReplies();
        resizing();
        keys();
        TerminalSessionTests.run();
        System.out.println("TerminalTests passed");
    }

    static TerminalEmulator term(int cols, int rows) { return new TerminalEmulator(cols, rows, 100, null); }

    static String row(TerminalEmulator t, int r) { return t.line(r).text(0, t.cols()).stripTrailing(); }

    static void printingAndWrapping() {
        TerminalEmulator t = term(10, 4);
        t.feed("hello\r\nworld");
        check(row(t, 0).equals("hello") && row(t, 1).equals("world"), "two lines: " + row(t, 0) + "/" + row(t, 1));
        check(t.cursorX() == 5 && t.cursorY() == 1, "cursor after text");
        t.feed("\r\n0123456789AB");
        check(row(t, 2).equals("0123456789") && row(t, 3).equals("AB") && t.line(2).wrapped, "autowrap marks the row: " + row(t, 3));
        t.feed("\r\nscroll");
        check(t.scrollbackSize() == 1 && t.scrollbackLine(0).text(0, 10).equals("hello") && row(t, 3).equals("scroll"), "a full screen scrolls into the scrollback");
        // Exactly filling a row doesn't wrap until the next character (xterm's pending wrap).
        TerminalEmulator p = term(10, 4);
        p.feed("0123456789");
        check(p.cursorY() == 0 && p.cursorX() == 9, "pending wrap keeps the cursor on the last column");
        p.feed("\r\n");
        check(p.cursorY() == 1 && row(p, 1).isEmpty(), "CR LF after a full row doesn't add a blank line");
        p.feed("ab\bX\tY");
        check(row(p, 1).equals("aX      Y"), "backspace and tab stops: [" + row(p, 1) + "]");
        // Disabled autowrap overwrites the last column.
        TerminalEmulator n = term(10, 4);
        n.feed("\u001b[?7l0123456789XYZ");
        check(row(n, 0).equals("012345678Z") && n.cursorY() == 0, "no autowrap: " + row(n, 0));
        // Unknown sequences are swallowed whole.
        TerminalEmulator u = term(20, 4);
        u.feed("a\u001b[?9999z\u001b]1337;File=x\u0007\u001bP1$r\u001b\\b\u001b[>4;2m\u001b#5c");
        check(row(u, 0).equals("abc"), "unknown sequences consumed: [" + row(u, 0) + "]");
        // Insert mode shifts the rest of the row right.
        TerminalEmulator ins = term(10, 4);
        ins.feed("abcdef\r\u001b[4hXY\u001b[4l");
        check(row(ins, 0).equals("XYabcdef"), "insert mode: " + row(ins, 0));
    }

    static void cursorAndErase() {
        TerminalEmulator t = term(10, 5);
        t.feed("aaaaaaaaaa\r\nbbbbbbbbbb\r\ncccccccccc\r\ndddddddddd");
        t.feed("\u001b[2;3H");
        check(t.cursorX() == 2 && t.cursorY() == 1, "CUP is 1-based");
        t.feed("\u001b[K");
        check(row(t, 1).equals("bb"), "erase to end of line: " + row(t, 1));
        t.feed("\u001b[3;5H\u001b[1K");
        check(row(t, 2).equals("     ccccc"), "erase to start of line: [" + row(t, 2) + "]");
        t.feed("\u001b[1;1H\u001b[2P");
        check(row(t, 0).equals("aaaaaaaa"), "delete characters: " + row(t, 0));
        t.feed("\u001b[3@");
        check(row(t, 0).equals("   aaaaaaa"), "insert blanks: [" + row(t, 0) + "]");
        t.feed("\u001b[4;4H\u001b[2X");
        check(row(t, 3).equals("ddd  ddddd"), "erase characters: [" + row(t, 3) + "]");
        t.feed("\u001b[2;1H\u001b[J");
        check(row(t, 0).equals("   aaaaaaa") && row(t, 1).isEmpty() && row(t, 3).isEmpty(), "erase below");
        t.feed("\u001b[5;10H\u001b[10A\u001b[20C");
        check(t.cursorY() == 0 && t.cursorX() == 9, "moves clamp to the screen");
        t.feed("\u001b[3;7r");
        check(t.cursorX() == 0 && t.cursorY() == 0, "DECSTBM homes the cursor");
        t.feed("\u001b7\u001b[4;4H\u001b8");
        check(t.cursorX() == 0 && t.cursorY() == 0, "save and restore cursor");
        t.feed("\u001b[2;3Hxy\u001b[6n");
    }

    static void scrollRegions() {
        TerminalEmulator t = term(10, 6);
        for (int i = 0; i < 6; i++) t.feed((i == 0 ? "" : "\r\n") + "line" + i);
        t.feed("\u001b[2;4r"); // rows 2..4
        t.feed("\u001b[4;1H\nnew");
        check(row(t, 0).equals("line0") && row(t, 1).equals("line2") && row(t, 2).equals("line3") && row(t, 3).equals("new") && row(t, 4).equals("line4"),
                "LF at the region's bottom scrolls only the region: " + row(t, 1) + "," + row(t, 3) + "," + row(t, 4));
        check(t.scrollbackSize() == 0, "a region that doesn't start at the top feeds no scrollback");
        t.feed("\u001b[2;1H\u001bM");
        check(row(t, 1).isEmpty() && row(t, 2).equals("line2") && row(t, 4).equals("line4"), "reverse index at the top scrolls down: " + row(t, 2));
        t.feed("\u001b[3;1H\u001b[L");
        check(row(t, 2).isEmpty() && row(t, 3).equals("line2") && row(t, 4).equals("line4"), "insert line pushes the region down");
        t.feed("\u001b[2;1H\u001b[2M");
        check(row(t, 1).equals("line2") && row(t, 2).isEmpty() && row(t, 3).isEmpty() && row(t, 5).equals("line5"), "delete lines pulls the region up: " + row(t, 1));
        t.feed("\u001b[r\u001b[S");
        check(row(t, 0).equals("line2") && t.scrollbackSize() == 1, "SU scrolls the whole screen into the scrollback");
        // Generations: only touched rows change.
        TerminalEmulator g = term(10, 4);
        long[] before = new long[4];
        for (int r = 0; r < 4; r++) before[r] = g.line(r).gen;
        g.feed("\u001b[3;1Hx");
        check(g.line(2).gen != before[2] && g.line(0).gen == before[0] && g.line(3).gen == before[3], "only the written row is marked changed");
    }

    static void alternateScreen() {
        TerminalEmulator t = term(10, 4);
        t.feed("shell$ ls\r\nfile");
        t.feed("\u001b[?1049h");
        check(t.altScreen() && row(t, 0).isEmpty() && row(t, 1).isEmpty(), "1049 enters a clear alternate screen");
        t.feed("\u001b[1;1HVIM\r\n~\r\n~\r\n~\r\n~\r\n~");
        check(t.scrollbackSize() == 0, "the alternate screen never scrolls into the scrollback");
        t.feed("\u001b[?1049l");
        check(!t.altScreen() && row(t, 0).equals("shell$ ls") && row(t, 1).equals("file") && t.cursorX() == 4 && t.cursorY() == 1, "leaving restores the screen and cursor");
        t.feed("\u001b[?47hX\u001b[?47l");
        check(row(t, 1).equals("file"), "47 switches without clearing the main screen");
        t.feed("\u001b[?1h\u001b[?2004h\u001b[?25l");
        check(t.appCursorKeys() && t.bracketedPaste() && !t.cursorVisible(), "modes on");
        t.feed("\u001bc");
        check(!t.appCursorKeys() && !t.bracketedPaste() && t.cursorVisible() && row(t, 0).isEmpty(), "RIS resets");
    }

    static void colours() {
        TerminalEmulator t = term(20, 4);
        t.feed("\u001b[1;31ma\u001b[0;4;42mb\u001b[38;5;208;48;2;1;2;3mc\u001b[38:2::10:20:30md\u001b[7;9me\u001b[22;27;29;39;49mf\u001b[95;103mg\u001b[mh");
        TerminalEmulator.Line l = t.line(0);
        check(l.fg[0] == 1 && (l.flags[0] & TerminalEmulator.BOLD) != 0, "bold red");
        check(l.fg[1] == -1 && l.bg[1] == 2 && (l.flags[1] & TerminalEmulator.UNDERLINE) != 0 && (l.flags[1] & TerminalEmulator.BOLD) == 0, "reset, underline, green background");
        check(l.fg[2] == 208 && l.bg[2] == (TerminalEmulator.TRUECOLOR | 0x010203), "256-colour foreground and truecolor background");
        check(l.fg[3] == (TerminalEmulator.TRUECOLOR | 0x0a141e), "colon truecolor with an empty colour space");
        check((l.flags[4] & (TerminalEmulator.INVERSE | TerminalEmulator.STRIKE)) == (TerminalEmulator.INVERSE | TerminalEmulator.STRIKE), "inverse and strike");
        check(l.fg[5] == -1 && l.bg[5] == -1 && (l.flags[5] & ~TerminalEmulator.UNDERLINE) == 0, "individual resets");
        check(l.fg[6] == 13 && l.bg[6] == 11, "bright colours");
        check(l.fg[7] == -1 && l.bg[7] == -1 && l.flags[7] == 0, "SGR with no parameters resets");
        // Erase uses the current background (bce).
        t.feed("\r\n\u001b[44m\u001b[K");
        check(t.line(1).bg[19] == 4 && t.line(1).used() == 20, "erase fills with the background colour");
        // DEC line drawing.
        TerminalEmulator d = term(10, 2);
        d.feed("\u001b(0lqk\u001b(Bx");
        check(row(d, 0).equals("┌─┐x"), "DEC special graphics: " + row(d, 0));
    }

    static void unicode() {
        TerminalEmulator t = term(10, 4);
        byte[] bytes = "é漢😀x".getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) t.feed(new byte[]{b}); // one byte per read
        TerminalEmulator.Line l = t.line(0);
        check(l.cp[0] == 'é' && l.cp[1] == '漢' && l.cp[2] == TerminalEmulator.WIDE_TAIL && (l.flags[1] & TerminalEmulator.WIDE) != 0, "split UTF-8 and a wide CJK character");
        check(l.cp[3] == 0x1f600 && l.cp[4] == TerminalEmulator.WIDE_TAIL && l.cp[5] == 'x' && t.cursorX() == 6, "emoji takes two cells");
        t.feed("\r\né");
        check(t.line(1).cp[0] == 'e' && t.cursorX() == 1, "combining marks take no cell");
        t.feed(new byte[]{(byte) 0xff, 'a', (byte) 0xe6, 'b'});
        check(t.line(1).cp[1] == 0xfffd && t.line(1).cp[2] == 'a' && t.line(1).cp[3] == 0xfffd && t.line(1).cp[4] == 'b', "invalid bytes become U+FFFD");
        // A wide character that doesn't fit wraps; overwriting half of one blanks the other half.
        TerminalEmulator w = term(10, 4);
        w.feed("123456789漢");
        check(row(w, 0).equals("123456789") && w.line(1).cp[0] == '漢', "wide at the last column wraps");
        w.feed("\u001b[2;2Hx");
        check(w.line(1).cp[0] == 0 && w.line(1).cp[1] == 'x', "overwriting the tail blanks the head");
        check(TerminalEmulator.width('a') == 1 && TerminalEmulator.width('漢') == 2 && TerminalEmulator.width(0x0301) == 0 && TerminalEmulator.width(0x1f680) == 2 && TerminalEmulator.width('─') == 1, "widths");
    }

    static void titlesAndReplies() {
        ByteArrayOutputStream replies = new ByteArrayOutputStream();
        TerminalEmulator t = new TerminalEmulator(20, 5, 100, replies::writeBytes);
        t.feed("\u001b]0;vim README\u0007\u001b]7;file://host/home/me/my%20dir\u001b\\");
        check(t.title().equals("vim README") && "/home/me/my dir".equals(t.cwd()), "OSC 0 title and OSC 7 directory: " + t.title() + " " + t.cwd());
        t.feed("\u001b]2;second\u001b\\\u0007\u0007");
        check(t.title().equals("second") && t.bells() == 2, "OSC 2 with ST, and bells");
        t.feed("\u001b[3;4H\u001b[6n\u001b[c\u001b[5n");
        String r = replies.toString(StandardCharsets.UTF_8);
        check(r.equals("\u001b[3;4R\u001b[?62;22c\u001b[0n"), "cursor report, device attributes and status: " + r.replace("\u001b", "ESC"));
    }

    static void resizing() {
        TerminalEmulator t = term(20, 6);
        for (int i = 0; i < 6; i++) t.feed((i == 0 ? "" : "\r\n") + "row" + i);
        t.resize(10, 4);
        check(t.cols() == 10 && t.rows() == 4 && row(t, 3).equals("row5") && t.cursorY() == 3, "shrinking keeps the cursor row: " + row(t, 3));
        check(t.scrollbackSize() == 2 && t.scrollbackLine(1).text(0, 10).equals("row1"), "rows cut off above go to the scrollback");
        t.resize(10, 5);
        check(row(t, 0).equals("row1") && row(t, 4).equals("row5") && t.cursorY() == 4 && t.scrollbackSize() == 1, "growing pulls them back: " + row(t, 0));
        // With the cursor near the top, shrinking cuts blank rows below it instead.
        TerminalEmulator top = term(20, 8);
        top.feed("prompt$ ");
        top.resize(20, 4);
        check(row(top, 0).equals("prompt$") && top.cursorY() == 0 && top.scrollbackSize() == 0, "blank rows below the cursor go first");
        t.resize(3, 3);
        check(t.cols() == TerminalEmulator.MIN_COLS && t.rows() == TerminalEmulator.MIN_ROWS, "sizes are clamped");
        // Absolute numbering spans scrollback and screen.
        TerminalEmulator a = term(10, 4);
        for (int i = 0; i < 10; i++) a.feed((i == 0 ? "" : "\r\n") + "n" + i);
        check(a.pushed() == 6 && a.absolute(6).text(0, 2).equals("n6") && a.absolute(0).text(0, 2).equals("n0") && a.absolute(10) == null, "absolute line numbers");
        TerminalEmulator cap = new TerminalEmulator(10, 4, 3, null);
        for (int i = 0; i < 10; i++) cap.feed((i == 0 ? "" : "\r\n") + "n" + i);
        check(cap.scrollbackSize() == 3 && cap.absolute(2) == null && cap.absolute(3).text(0, 2).equals("n3"), "scrollback limit drops the oldest");
    }

    static String esc(byte[] b) { return b == null ? "null" : new String(b, StandardCharsets.UTF_8).replace("\u001b", "ESC"); }

    static void keys() {
        TerminalEmulator t = term(20, 4);
        check(esc(t.encodeKey("up", false, false, false)).equals("ESC[A"), "up");
        check(esc(t.encodeKey("up", true, false, false)).equals("ESC[1;5A"), "ctrl up");
        check(esc(t.encodeKey("right", false, true, true)).equals("ESC[1;4C"), "alt shift right");
        t.feed("\u001b[?1h");
        check(esc(t.encodeKey("up", false, false, false)).equals("ESCOA") && esc(t.encodeKey("home", false, false, false)).equals("ESCOH"), "application cursor keys");
        check(esc(t.encodeKey("c", true, false, false)).equals("\u0003") && esc(t.encodeKey("D", true, false, false)).equals("\u0004"), "ctrl letters");
        check(esc(t.encodeKey("x", false, true, false)).equals("ESCx"), "alt prefixes ESC");
        check(esc(t.encodeKey("[", true, false, false)).equals("ESC") && esc(t.encodeKey("space", true, false, false)).equals("\u0000"), "ctrl [ and ctrl space");
        check(esc(t.encodeKey("enter", false, false, false)).equals("\r") && esc(t.encodeKey("backspace", false, false, false)).equals("\u007f") && esc(t.encodeKey("tab", false, false, true)).equals("ESC[Z"), "enter, backspace, shift tab");
        check(esc(t.encodeKey("f1", false, false, false)).equals("ESCOP") && esc(t.encodeKey("f5", false, false, false)).equals("ESC[15~") && esc(t.encodeKey("f12", true, false, false)).equals("ESC[24;5~"), "function keys");
        check(esc(t.encodeKey("delete", false, false, false)).equals("ESC[3~") && esc(t.encodeKey("pageup", false, false, true)).equals("ESC[5;2~"), "editing keys");
        check(esc(t.encodeKey("é", false, false, false)).equals("é") && t.encodeKey("nope", false, false, false) == null, "characters and unknown keys");
        check(esc(t.encodePaste("a\nb")).equals("a\rb"), "plain paste turns newlines into Enter");
        t.feed("\u001b[?2004h");
        check(esc(t.encodePaste("x\u001b[201~y")).equals("ESC[200~xyESC[201~"), "bracketed paste strips an embedded end marker");
        t.feed("\u001b[?1000h\u001b[?1006h");
        check(t.mouseMode() == 1000 && esc(t.encodeWheel(true, 4, 2)).equals("ESC[<64;5;3M"), "SGR wheel report");
    }
}

/** Sessions with real helpers and shells, the phone's encoding and the HTTP endpoints. */
class TerminalSessionTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static final List<String> SHELL = List.of("bash", "--norc", "--noprofile", "-i");

    static void run() throws Exception {
        encoding();
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("pointbridge-terminal-");
        Terminals terminals = new Terminals(Assets.path("terminal", "pty_host.py"), Runnable::run);
        terminals.stateDir(dir.resolve("state")); // never the user's own registry of running shells
        terminals.shellOverride = SHELL;
        try {
            sessions(terminals, dir);
            restart(dir);
        } finally {
            terminals.closeAll();
            Attachments.deleteTree(dir);
        }
        endpoints();
    }

    static String screen(Terminals.Session s) {
        StringBuilder b = new StringBuilder();
        synchronized (s.emu) {
            for (int r = 0; r < s.emu.rows(); r++) b.append(s.emu.line(r).text(0, s.emu.cols()).stripTrailing()).append('\n');
        }
        return b.toString();
    }

    /** Waits for the screen to contain {@code text}. */
    static void await(Terminals.Session s, String text, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000, seen = -1;
        while (System.currentTimeMillis() < until) {
            if (screen(s).contains(text)) return;
            seen = s.awaitChange(seen, 200);
        }
        throw new AssertionError(what + ": no \"" + text + "\" on the screen:\n" + screen(s));
    }

    /** Waits until the shell has asked for bracketed paste (its prompt does, just after what it last printed). */
    static void awaitBracketed(Terminals.Session s) throws InterruptedException {
        long until = System.currentTimeMillis() + 5000, seen = -1;
        while (System.currentTimeMillis() < until) {
            synchronized (s.emu) { if (s.emu.bracketedPaste()) return; }
            seen = s.awaitChange(seen, 100);
        }
        throw new AssertionError("the shell never asked for bracketed paste");
    }

    static void awaitExit(Terminals.Session s, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + 8000;
        while (s.running() && System.currentTimeMillis() < until) s.awaitChange(s.changes(), 200);
        check(!s.running(), what + ": still running");
    }

    static void encoding() {
        TerminalEmulator t = new TerminalEmulator(20, 4, 10, null);
        t.feed("\u001b[1;31mab\u001b[0m \u6f22\u001b[44m \u001b[0m");
        String json = Terminals.lineJson(t.line(0));
        check(json.equals("[[\"ab\",1,-1,1],[\" \",-1,-1,0],[\"\u6f22\",-1,-1,64],[\" \",-1,4,0]]"), "runs, a wide run and a coloured blank: " + json);
        check(Terminals.lineJson(t.line(1)).equals("[]"), "a blank row has no runs");
        t.feed("\r\n\u001b[38;2;1;2;3mx");
        check(Terminals.lineJson(t.line(1)).equals("[[\"x\"," + (TerminalEmulator.TRUECOLOR | 0x010203) + ",-1,0]]"), "truecolor: " + Terminals.lineJson(t.line(1)));
        Map<String, Object> parsed = Json.object("{\"l\":" + json + "}");
        check(((List<?>) parsed.get("l")).size() == 4, "the encoding is valid JSON");
    }

    static void sessions(Terminals terminals, java.nio.file.Path dir) throws Exception {
        Terminals.Session s = terminals.open(Terminals.DESKTOP, 80, 24, dir, null);
        check(s.running() && s.cols() == 80 && s.rows() == 24 && s.owner().equals(Terminals.DESKTOP), "opened 80x24 for the desktop");
        s.type(Terminals.DESKTOP, "printf 'A\\033[31mB\\033[0m%s\\n' -MARK; stty size; echo $TERM $POINTBRIDGE_TERMINAL $POINTBRIDGE_REMOTE_TOKEN end\r");
        await(s, "AB-MARK", "printf through the pty");
        await(s, "24 80", "the pty has the session's size");
        await(s, "xterm-256color 1 end", "the environment");
        synchronized (s.emu) {
            boolean red = false;
            for (int r = 0; r < s.emu.rows(); r++) {
                String text = s.emu.line(r).text(0, 80);
                int at = text.indexOf("AB-MARK");
                if (at >= 0 && !text.contains("printf") && s.emu.line(r).fg[at + 1] == 1) red = true;
            }
            check(red, "colours arrive through the pty");
        }
        check(s.cwd().equals(dir.toRealPath().toString()), "cwd from the shell's folder: " + s.cwd());
        check(s.title().equals(dir.getFileName() + ": bash"), "title falls back to folder and shell: " + s.title());

        // Size ownership: the last client to resize or type decides.
        s.resize(Terminals.PHONE, 50, 20);
        check(s.cols() == 50 && s.rows() == 20 && s.owner().equals(Terminals.PHONE), "the phone's resize applies");
        s.want(Terminals.DESKTOP, 100, 30);
        check(s.cols() == 50, "the desktop's wish waits while the phone owns the size");
        s.type(Terminals.PHONE, "clear; stty size\r");
        await(s, "20 50", "SIGWINCH reached the shell");
        s.type(Terminals.DESKTOP, "clear; stty size\r");
        check(s.cols() == 100 && s.rows() == 30 && s.owner().equals(Terminals.DESKTOP), "typing on the desktop takes its size back");
        await(s, "30 100", "the desktop size reached the shell");

        // A full-screen program: the alternate screen, then back.
        s.type(Terminals.DESKTOP, "clear; tput smcup; printf 'IN-ALT'; sleep 0.4; tput rmcup; echo BACK-$((1+1))MAIN\r");
        long until = System.currentTimeMillis() + 8000;
        boolean sawAlt = false;
        while (System.currentTimeMillis() < until && !screen(s).contains("BACK-2MAIN")) {
            synchronized (s.emu) { if (s.emu.altScreen()) sawAlt = true; }
            s.awaitChange(s.changes(), 50);
        }
        check(sawAlt && !s.emu.altScreen(), "tput smcup/rmcup switch screens");

        // Ctrl+C interrupts the foreground job.
        s.type(Terminals.DESKTOP, "sleep 30; echo NOT-$((0+1))INTERRUPTED\r");
        Thread.sleep(400);
        check(s.key(Terminals.DESKTOP, "c", true, false, false), "ctrl+c is a key");
        s.type(Terminals.DESKTOP, "echo AFTER-$((6*7))\r");
        await(s, "AFTER-42", "the shell took input after Ctrl+C");
        check(!screen(s).contains("NOT-1INTERRUPTED"), "Ctrl+C stopped the job");
        // Bash asks for bracketed paste: the pasted line waits for Enter instead of running. Its prompt turns the mode on,
        // which can land just after the line the await above matched, so wait for the mode rather than race it.
        awaitBracketed(s);
        s.paste(Terminals.DESKTOP, "echo PASTED-$((1+1))\n");
        await(s, "$ echo PASTED-$((1+1))", "the paste arrived");
        check(!screen(s).contains("PASTED-2"), "a bracketed paste doesn't run by itself");
        s.key(Terminals.DESKTOP, "enter", false, false, false);
        await(s, "PASTED-2", "Enter runs the pasted line");

        s.type(Terminals.DESKTOP, "exit 7\r");
        awaitExit(s, "exit 7");
        check(Integer.valueOf(7).equals(s.exit()), "exit status: " + s.exit());

        Terminals.Session killed = terminals.open(Terminals.PHONE, 80, 24, dir, "kill -9 $$");
        awaitExit(killed, "killed by a signal");
        check(killed.exit() == null, "a signal death has no exit code");

        Terminals.Session sleeper = terminals.open(Terminals.DESKTOP, 80, 24, dir, "trap '' HUP; sleep 100");
        Thread.sleep(300);
        long started = System.currentTimeMillis();
        check(terminals.close(sleeper.id) && terminals.get(sleeper.id) == null && sleeper.closed(), "close removes the session");
        awaitExit(sleeper, "hang-up escalates to SIGKILL");
        check(System.currentTimeMillis() - started < 5000, "closed within the grace period");

        Terminals.Session hup = terminals.open(Terminals.DESKTOP, 80, 24, dir, "sleep 100");
        Thread.sleep(300);
        started = System.currentTimeMillis();
        terminals.close(hup.id);
        awaitExit(hup, "SIGHUP ends sleep");
        check(System.currentTimeMillis() - started < 1500, "SIGHUP needs no escalation");

        List<Terminals.Session> many = new ArrayList<>();
        while (terminals.refusal() == null) many.add(terminals.open(Terminals.DESKTOP, 80, 24, dir, "sleep 100"));
        check(terminals.sessions().size() == Terminals.MAX_SESSIONS, "at most " + Terminals.MAX_SESSIONS + " sessions");
        boolean refused = false;
        try { terminals.open(Terminals.DESKTOP, 80, 24, dir, null); } catch (java.io.IOException e) { refused = true; }
        check(refused, "the ninth is refused");
        for (Terminals.Session m : new ArrayList<>(terminals.sessions())) terminals.close(m.id);
    }

    /**
     * A shell outlives Pointbridge: the helper is detached, the registry keeps it, and the next start takes it back with
     * its screen. Nothing here closes a session but an explicit close.
     */
    static void restart(java.nio.file.Path parent) throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createDirectories(parent.resolve("restart"));
        java.nio.file.Path state = dir.resolve("state");
        Terminals before = new Terminals(Assets.path("terminal", "pty_host.py"), Runnable::run);
        before.stateDir(state);
        before.shellOverride = SHELL;
        Terminals after = new Terminals(Assets.path("terminal", "pty_host.py"), Runnable::run);
        after.stateDir(state);
        after.shellOverride = SHELL;
        try {
            Terminals.Session s = before.open(Terminals.DESKTOP, 80, 24, dir, null);
            s.type(Terminals.DESKTOP, "echo BEFORE-RESTART-$((6*7))\r");
            await(s, "BEFORE-RESTART-42", "the shell ran before the restart");
            check(java.nio.file.Files.exists(state.resolve(s.id + ".json")) && java.nio.file.Files.exists(state.resolve(s.id + ".sock")),
                    "the session is in the registry: " + java.nio.file.Files.list(state).toList());

            // Nothing closes a terminal on its own: no idle timeout, no eviction.
            Thread.sleep(1200);
            check(s.running() && before.get(s.id) != null && !s.closed(), "an idle terminal is left alone");

            before.detachAll(); // Pointbridge quits
            check(before.sessions().isEmpty(), "quitting lets go of every session");
            Thread.sleep(300);
            check(s.running() && !s.closed(), "without hanging up the shell");
            check(java.nio.file.Files.exists(state.resolve(s.id + ".json")), "and leaves the registry entry for the next start");

            // An entry whose helper has gone is dropped instead of shown.
            java.nio.file.Files.writeString(state.resolve("t-gone.json"),
                    "{\"id\":\"t-gone\",\"socket\":\"" + state.resolve("t-gone.sock") + "\"}");

            check(after.adopt() == 1, "the next start takes the shell back: " + after.sessions());
            Terminals.Session back = after.get(s.id);
            check(back != null && back.running(), "as a running session");
            check(!java.nio.file.Files.exists(state.resolve("t-gone.json")), "and drops the entry whose helper has gone");
            await(back, "BEFORE-RESTART-42", "the replay redraws what was on the screen"); // the replay arrives on the reader thread
            back.type(Terminals.DESKTOP, "echo AFTER-RESTART-$((6*8))\r");
            await(back, "AFTER-RESTART-48", "and typing still reaches the shell");
            check(after.adopt() == 0, "adopting again doesn't double it");

            // Only an explicit close ends it, and then the registry is cleaned up.
            check(after.close(back.id), "the user closes it");
            awaitExit(back, "closing hangs the shell up");
            long until = System.currentTimeMillis() + 3000;
            while (java.nio.file.Files.exists(state.resolve(s.id + ".json")) && System.currentTimeMillis() < until) Thread.sleep(50);
            check(!java.nio.file.Files.exists(state.resolve(s.id + ".json")) && !java.nio.file.Files.exists(state.resolve(s.id + ".sock")),
                    "and its registry entry and socket go with it");
            check(after.adopt() == 0, "so the next start finds nothing");
        } finally {
            before.closeAll();
            after.closeAll();
        }
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    /** Reads SSE events from a stream on a thread. */
    static final class Events implements AutoCloseable {
        final java.util.concurrent.LinkedBlockingQueue<String[]> events = new java.util.concurrent.LinkedBlockingQueue<>();
        final java.io.InputStream in;
        /** Every event name {@link #next} has passed over or returned. */
        final Set<String> seen = ConcurrentHashMap.newKeySet();
        volatile boolean ended;

        Events(java.io.InputStream in) {
            this.in = in;
            Thread.ofVirtual().start(() -> {
                try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
                    String event = null;
                    for (String line; (line = r.readLine()) != null; ) {
                        if (line.startsWith("event: ")) event = line.substring(7);
                        else if (line.startsWith("data: ") && event != null) { events.add(new String[]{event, line.substring(6)}); event = null; }
                    }
                } catch (java.io.IOException ignored) {
                    // closed
                }
                ended = true;
            });
        }

        /** The next event named {@code name} whose data contains {@code text}, skipping others. */
        Map<String, Object> next(String name, String text) throws InterruptedException {
            long until = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < until) {
                String[] e = events.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (e != null) seen.add(e[0]);
                if (e != null && e[0].equals(name) && (text == null || e[1].contains(text))) return Json.object(e[1]);
            }
            throw new AssertionError("no " + name + " event" + (text == null ? "" : " with " + text));
        }

        @Override public void close() throws java.io.IOException { in.close(); }
    }

    static Events stream(RemoteTests.Rig rig, String id) throws Exception {
        var response = RemoteTests.HTTP.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(rig.base + "/v1/terminal/stream?id=" + id))
                .header("Authorization", "Bearer " + RemoteTests.TOKEN).build(), java.net.http.HttpResponse.BodyHandlers.ofInputStream());
        check(response.statusCode() == 200, "stream opens: " + response.statusCode());
        return new Events(response.body());
    }

    static String input(RemoteTests.Rig rig, String id, String json) throws Exception {
        return rig.post("/v1/terminal/input", "{\"id\":\"" + id + "\"," + json + "}").body();
    }

    static void endpoints() throws Exception {
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            rig.app.terminals.shellOverride = SHELL;
            check(rig.get("/v1/terminal/stream?id=t1").statusCode() == 403 && rig.post("/v1/terminal/open", "{\"cols\":80,\"rows\":24}").statusCode() == 403,
                    "403 while the Terminal switch is off");
            Map<String, Object> state = rig.json(rig.get("/v1/state"));
            check(Boolean.FALSE.equals(Json.at(state, "terminals", "enabled")) && Json.list(state, "terminals", "sessions").isEmpty(), "snapshot while off");
            Terminals.Session desktop = rig.app.terminals.open(Terminals.DESKTOP, 90, 25, rig.app.projectPath(), null);
            check(Json.list(rig.json(rig.get("/v1/state")), "terminals", "sessions").isEmpty(), "sessions hidden while off");
            rig.ui(() -> { rig.server.setTerminalEnabled(true); return null; });

            state = rig.json(rig.get("/v1/state"));
            List<Object> listed = Json.list(state, "terminals", "sessions");
            check(Boolean.TRUE.equals(Json.at(state, "terminals", "enabled")) && listed.size() == 1 && desktop.id.equals(Json.at(listed.getFirst(), "id"))
                    && ((Number) Json.at(listed.getFirst(), "cols")).intValue() == 90 && Boolean.TRUE.equals(Json.at(listed.getFirst(), "running")), "snapshot lists the desktop session: " + listed);

            Map<String, Object> opened = rig.json(rig.post("/v1/terminal/open", "{\"cols\":60,\"rows\":20}"));
            check(Boolean.TRUE.equals(opened.get("ok")), "open: " + opened);
            String id = Json.str(opened, "data", "id");
            try (Events events = stream(rig, id)) {
                Map<String, Object> screen = events.next("screen", null);
                check(((Number) screen.get("cols")).intValue() == 60 && ((Number) screen.get("rows")).intValue() == 20 && ((List<?>) screen.get("lines")).size() == 20
                        && screen.get("cursor") instanceof Map, "the first event is the whole screen: " + screen.keySet());
                check(input(rig, id, "\"text\":\"echo hi-$((20+1))-phone\\r\"").contains("\"ok\":true"), "input text");
                Map<String, Object> lines = events.next("lines", "hi-21-phone");
                check(lines.get("lines") instanceof Map && lines.get("cursor") instanceof Map, "changed rows by index");

                check(rig.json(rig.post("/v1/terminal/resize", "{\"id\":\"" + id + "\",\"cols\":70,\"rows\":22}")).get("ok").equals(true), "resize");
                screen = events.next("screen", "\"cols\":70");
                check(((Number) screen.get("rows")).intValue() == 22, "a resize sends the whole screen again");

                check(rig.post("/v1/terminal/input", "{\"id\":\"" + id + "\",\"key\":\"hyperspace\"}").statusCode() == 400, "unknown key is 400");
                check(rig.post("/v1/terminal/input", "{\"id\":\"nope\",\"text\":\"x\"}").statusCode() == 404, "unknown session is 404");
                check(rig.post("/v1/terminal/input", "{\"id\":\"" + id + "\"}").statusCode() == 400, "input needs text or key");
                input(rig, id, "\"text\":\"sleep 30\\r\"");
                Thread.sleep(300);
                check(input(rig, id, "\"key\":\"c\",\"mods\":[\"ctrl\"]").contains("\"ok\":true"), "ctrl+c from the phone");
                input(rig, id, "\"text\":\"printf '\\\\a'; for i in $(seq 1 40); do echo line-$i; done; echo ok-$((3*3))\\r\"");
                events.next("lines", "ok-9");
                if (!events.seen.contains("bell")) events.next("bell", null);
                Map<String, Object> back = rig.json(rig.get("/v1/terminal/scrollback?id=" + id + "&limit=5"));
                check(((Number) back.get("total")).intValue() > 5 && ((List<?>) back.get("lines")).size() == 5, "scrollback page: " + back.get("total"));

                Map<String, Object> outside = rig.json(rig.post("/v1/terminal/open", "{\"cols\":60,\"rows\":20,\"cwd\":\"/etc\"}"));
                check(Boolean.FALSE.equals(outside.get("ok")), "a folder outside home is refused: " + outside);

                input(rig, id, "\"text\":\"exit 5\\r\"");
                Map<String, Object> exit = events.next("exit", null);
                check(((Number) exit.get("code")).intValue() == 5, "exit event: " + exit);
                long until = System.currentTimeMillis() + 5000;
                Object row = null;
                while (System.currentTimeMillis() < until) {
                    row = null;
                    for (Object o : Json.list(rig.json(rig.get("/v1/state")), "terminals", "sessions")) if (id.equals(Json.at(o, "id"))) row = o;
                    if (row != null && Boolean.FALSE.equals(Json.at(row, "running"))) break;
                    Thread.sleep(50);
                }
                check(row != null && Boolean.FALSE.equals(Json.at(row, "running")) && ((Number) Json.at(row, "exit")).intValue() == 5, "an exited session stays listed: " + row);
                check(input(rig, id, "\"text\":\"x\"").contains("exited"), "input to an exited shell is refused");

                check(rig.json(rig.post("/v1/terminal/close", "{\"id\":\"" + id + "\"}")).get("ok").equals(true), "close");
                until = System.currentTimeMillis() + 3000;
                while (!events.ended && System.currentTimeMillis() < until) Thread.sleep(20);
                check(events.ended, "closing ends the stream");
            }

            // Turning the switch off closes open streams; the desktop's session keeps running.
            try (Events events = stream(rig, desktop.id)) {
                events.next("screen", null);
                rig.ui(() -> { rig.server.setTerminalEnabled(false); return null; });
                long until = System.currentTimeMillis() + 3000;
                while (!events.ended && System.currentTimeMillis() < until) Thread.sleep(20);
                check(events.ended, "switching off ends phone streams");
            }
            check(desktop.running() && rig.app.terminals.get(desktop.id) != null, "the desktop session keeps running");
            rig.app.terminals.closeAll();
        }
    }
}
