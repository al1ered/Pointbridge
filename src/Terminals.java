import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Shell sessions in pseudo-terminals (REMOTE.md, Terminal), shared by the desktop's Terminal panel and the phone. Each
 * session is a {@code pty_host.py} helper running the user's shell, a reader thread feeding its output into a
 * {@link TerminalEmulator}, and a change counter that phone streams wait on. The desktop hears about output through one
 * coalesced post per burst, so an idle terminal never wakes the frame loop.
 *
 * <p>Sessions belong to the Pointbridge instance, not to a project, and hang up when Pointbridge quits.
 */
final class Terminals {
    static final int MAX_SESSIONS = 8, SCROLLBACK = 5000, MAX_INPUT = 64_000;
    static final String DESKTOP = "desktop", PHONE = "phone";
    /** Environment the shell doesn't inherit: GPU offload for Pointbridge's own window, and Pointbridge's own settings (the demo token). */
    private static final Set<String> DROPPED = Set.of("__NV_PRIME_RENDER_OFFLOAD", "__EGL_VENDOR_LIBRARY_FILENAMES", "__GLX_VENDOR_LIBRARY_NAME",
            "__VK_LAYER_NV_optimus", "_JAVA_AWT_WM_NONREPARENTING", "COLUMNS", "LINES");

    private final Path helper;
    private final Consumer<Runnable> post;
    private final List<Session> sessions = new CopyOnWriteArrayList<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private int nextId = 1;
    /** Whether the desktop draws a terminal now; output only wakes its frame loop then. */
    volatile boolean desktopWatching;
    /** Replaces the user's shell (tests): the program and its arguments for an interactive session. */
    volatile List<String> shellOverride;

    /** {@code post} runs a task on the UI thread and wakes it (GpuWorkspace#post). */
    Terminals(Path helper, Consumer<Runnable> post) {
        this.helper = helper;
        this.post = post;
    }

    List<Session> sessions() { return sessions; }

    Session get(String id) {
        for (Session s : sessions) if (s.id.equals(id)) return s;
        return null;
    }

    /** Why a session can't be opened now (null when it can). */
    String refusal() {
        if (sessions.size() >= MAX_SESSIONS) return "Pointbridge runs at most " + MAX_SESSIONS + " terminals. Close one first.";
        if (helper == null || !Files.isRegularFile(helper)) return "Pointbridge's terminal helper is missing (assets/terminal/pty_host.py).";
        return null;
    }

    /**
     * Starts a session {@code cols}×{@code rows} in {@code cwd}: the login shell, or {@code command} run by it. The size
     * belongs to {@code owner}. Throws IOException when the helper can't start (no python3).
     */
    synchronized Session open(String owner, int cols, int rows, Path cwd, String command) throws IOException {
        String refused = refusal();
        if (refused != null) throw new IOException(refused);
        cols = TerminalEmulator.clampCols(cols);
        rows = TerminalEmulator.clampRows(rows);
        String shell = loginShell();
        List<String> program;
        String name;
        if (shellOverride != null) {
            program = new ArrayList<>(shellOverride);
            if (command != null) program = List.of("/bin/sh", "-c", command);
            name = Path.of(program.getFirst()).getFileName().toString();
        } else if (command != null) {
            program = List.of(shell, "-lc", command);
            name = command.strip().split("\\s+", 2)[0];
        } else {
            program = List.of(shell, "-l");
            name = Path.of(shell).getFileName().toString();
        }
        List<String> cmd = new ArrayList<>(List.of("python3", helper.toString(), Integer.toString(cols), Integer.toString(rows), cwd.toString(), "--"));
        cmd.addAll(program);
        ProcessBuilder builder = new ProcessBuilder(cmd).directory(cwd.toFile());
        Map<String, String> env = builder.environment();
        env.keySet().removeIf(k -> k.startsWith("POINTBRIDGE_") || DROPPED.contains(k));
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("TERM_PROGRAM", "Pointbridge");
        env.put("POINTBRIDGE_TERMINAL", "1");
        Process process = builder.start();
        Session s = new Session("t" + nextId++, cwd, name, process, cols, rows, owner);
        sessions.add(s);
        s.start();
        wakeDesktop();
        return s;
    }

    /**
     * The user's login shell: the password database's, since Pointbridge may have been started from somewhere with a
     * different {@code $SHELL}; then {@code $SHELL}; then bash.
     */
    static String loginShell() {
        String user = System.getProperty("user.name");
        try {
            for (String line : Files.readAllLines(Path.of("/etc/passwd"))) {
                String[] f = line.split(":", -1);
                if (f.length >= 7 && f[0].equals(user) && !f[6].isBlank() && Files.isExecutable(Path.of(f[6])) && !f[6].endsWith("/nologin") && !f[6].endsWith("/false"))
                    return f[6];
            }
        } catch (IOException | RuntimeException ignored) {
            // no /etc/passwd (or a directory service): fall back
        }
        String shell = System.getenv("SHELL");
        if (shell != null && !shell.isBlank() && Files.isExecutable(Path.of(shell))) return shell;
        return Files.isExecutable(Path.of("/bin/bash")) ? "/bin/bash" : "/bin/sh";
    }

    /** Hangs up and removes a session. */
    boolean close(String id) {
        Session s = get(id);
        if (s == null) return false;
        sessions.remove(s);
        s.hangUp();
        wakeDesktop();
        return true;
    }

    /** Pointbridge quits: every shell gets SIGHUP (the helpers see their stdin close). */
    void closeAll() {
        for (Session s : sessions) s.hangUp();
        for (Session s : sessions) {
            try { s.process.waitFor(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        sessions.clear();
    }

    /** One UI-thread post per burst of output: the loop redraws once and the next output posts again. */
    private void wakeDesktop() {
        if (desktopWatching && wakePending.compareAndSet(false, true)) post.accept(() -> wakePending.set(false));
    }

    // ── A session ─────────────────────────────────────────────────────────

    final class Session {
        final String id, name;
        final Path startDir;
        final long created = System.currentTimeMillis();
        /** Guarded by itself: the reader feeds it, the panel and the phone streams read it. */
        final TerminalEmulator emu;
        private final Process process;
        private final OutputStream control;
        private final Object signal = new Object();
        private long changes;
        private volatile boolean running = true, hungUp;
        private volatile Integer exit;
        private volatile String owner;
        private final Map<String, int[]> wanted = new ConcurrentHashMap<>();
        private long shellPid = -1;
        private Thread reader;

        private Session(String id, Path startDir, String name, Process process, int cols, int rows, String owner) {
            this.id = id;
            this.startDir = startDir;
            this.name = name;
            this.process = process;
            this.control = process.getOutputStream();
            this.owner = owner;
            wanted.put(owner, new int[]{cols, rows});
            emu = new TerminalEmulator(cols, rows, SCROLLBACK, this::write);
        }

        private void start() {
            reader = Thread.ofPlatform().daemon().name("pointbridge-terminal-" + id).start(this::read);
            Thread.ofVirtual().name("pointbridge-terminal-exit-" + id).start(this::watchExit);
        }

        private void read() {
            byte[] buffer = new byte[65536];
            try (InputStream in = process.getInputStream()) {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    synchronized (emu) { emu.feed(buffer, 0, n); }
                    changed();
                }
            } catch (IOException ignored) {
                // the helper went away
            }
        }

        private void watchExit() {
            String last = null;
            try (BufferedReader err = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = err.readLine()) != null; ) if (line.startsWith("exit:") || line.startsWith("signal:")) last = line;
            } catch (IOException ignored) {
                // closed
            }
            try {
                process.waitFor();
                if (reader != null) reader.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Integer code = null;
            if (last != null && last.startsWith("exit:")) {
                try { code = Integer.parseInt(last.substring(5).strip()); } catch (NumberFormatException ignored) { }
            } else if (last == null && process.exitValue() != 0) {
                code = process.exitValue(); // the helper itself failed (usage, python error)
            }
            exit = code;
            running = false;
            try { control.close(); } catch (IOException ignored) { }
            changed();
        }

        private void changed() {
            synchronized (signal) {
                changes++;
                signal.notifyAll();
            }
            wakeDesktop();
        }

        /** Wakes phone streams without a change (the switch turned off, the session closed). */
        void poke() { changed(); }

        /** Blocks until the change counter passes {@code seen} or the timeout; returns the counter. */
        long awaitChange(long seen, long timeoutMillis) throws InterruptedException {
            long until = System.currentTimeMillis() + timeoutMillis;
            synchronized (signal) {
                while (changes == seen) {
                    long left = until - System.currentTimeMillis();
                    if (left <= 0) break;
                    signal.wait(left);
                }
                return changes;
            }
        }

        long changes() { synchronized (signal) { return changes; } }

        boolean running() { return running; }

        /** The exit status once the shell has exited; null while running or when a signal killed it. */
        Integer exit() { return exit; }

        boolean closed() { return hungUp; }

        int cols() { synchronized (emu) { return emu.cols(); } }

        int rows() { synchronized (emu) { return emu.rows(); } }

        String owner() { return owner; }

        /** The program's title, else the working folder's name and the shell's. */
        String title() {
            String t;
            synchronized (emu) { t = emu.title(); }
            if (t != null && !t.isBlank()) return t.strip();
            Path dir = Path.of(cwd());
            String folder = dir.getFileName() == null ? dir.toString() : dir.getFileName().toString();
            return folder + ": " + name;
        }

        /** OSC 7's folder, else the shell's current folder, else where the session started. */
        String cwd() {
            String reported;
            synchronized (emu) { reported = emu.cwd(); }
            if (reported != null && !reported.isBlank()) return reported;
            if (running) {
                try {
                    if (shellPid < 0) shellPid = process.toHandle().children().findFirst().map(ProcessHandle::pid).orElse(-1L);
                    if (shellPid > 0) {
                        Path link = Path.of("/proc", Long.toString(shellPid), "cwd");
                        if (Files.exists(link)) return link.toRealPath().toString();
                    }
                } catch (IOException | SecurityException | UnsupportedOperationException ignored) {
                    // not Linux, or the shell just exited
                }
            }
            return startDir.toString();
        }

        // ── Input ─────────────────────────────────────────────────────────

        /** Bytes typed into the terminal, in helper frames. */
        void write(byte[] data) {
            if (data == null || data.length == 0) return;
            frame('d', data);
        }

        /** Text typed by {@code who} (control characters included); makes it the size owner. */
        void type(String who, String text) {
            claim(who);
            write(text.getBytes(StandardCharsets.UTF_8));
        }

        /** Text pasted by {@code who}: Enter for newlines, bracketed when the program asked. */
        void paste(String who, String text) {
            claim(who);
            byte[] bytes;
            synchronized (emu) { bytes = emu.encodePaste(text); }
            write(bytes);
        }

        /** A named key or character with modifiers; false when the key is unknown. */
        boolean key(String who, String key, boolean ctrl, boolean alt, boolean shift) {
            byte[] bytes;
            synchronized (emu) { bytes = emu.encodeKey(key, ctrl, alt, shift); }
            if (bytes == null) return false;
            claim(who);
            write(bytes);
            return true;
        }

        /** {@code who} resized its view: it becomes the owner and the session takes its size. */
        void resize(String who, int cols, int rows) {
            wanted.put(who, new int[]{TerminalEmulator.clampCols(cols), TerminalEmulator.clampRows(rows)});
            owner = who;
            apply(who);
        }

        /** Records the size {@code who} would like without taking ownership (applied if it already owns the session). */
        void want(String who, int cols, int rows) {
            int[] size = {TerminalEmulator.clampCols(cols), TerminalEmulator.clampRows(rows)};
            int[] before = wanted.put(who, size);
            if (who.equals(owner) && (before == null || before[0] != size[0] || before[1] != size[1])) apply(who);
        }

        /** {@code who} typed or opened: its last wanted size applies. */
        void claim(String who) {
            if (who.equals(owner)) return;
            owner = who;
            apply(who);
        }

        private void apply(String who) {
            int[] size = wanted.get(who);
            if (size == null) return;
            boolean changedSize;
            synchronized (emu) {
                changedSize = emu.cols() != size[0] || emu.rows() != size[1];
                if (changedSize) emu.resize(size[0], size[1]);
            }
            if (!changedSize) return;
            byte[] payload = {(byte) (size[0] >> 8), (byte) size[0], (byte) (size[1] >> 8), (byte) size[1]};
            frame('r', payload);
            changed();
        }

        /** Sends a signal to the terminal's foreground process group. */
        void signal(int number) { frame('k', new byte[]{(byte) number}); }

        private void frame(char kind, byte[] payload) {
            if (!running || hungUp) return;
            byte[] header = {(byte) kind, (byte) (payload.length >>> 24), (byte) (payload.length >>> 16), (byte) (payload.length >>> 8), (byte) payload.length};
            synchronized (control) {
                try {
                    control.write(header);
                    control.write(payload);
                    control.flush();
                } catch (IOException ignored) {
                    // the helper exited; the exit watcher reports it
                }
            }
        }

        /** Closes the helper's stdin: SIGHUP to the shell, SIGKILL two seconds later if it's still there. */
        void hangUp() {
            if (hungUp) return;
            hungUp = true;
            synchronized (control) {
                try { control.close(); } catch (IOException ignored) { }
            }
            changed();
        }
    }

    // ── The phone's line encoding (REMOTE.md, GET /v1/terminal/stream) ────

    /**
     * What one phone stream has been sent: turns the session's current screen into {@code screen}, {@code lines},
     * {@code bell} and {@code exit} events, sending only rows whose line or generation changed since the last call.
     */
    static final class StreamView {
        private int cols = -1, rows = -1, cursorX = -1, cursorY = -1, scrollback = -1;
        private boolean alt, cursorVisible, exitSent;
        private TerminalEmulator.Line[] lines;
        private long[] gens;
        private String title;
        private long bells = -1;

        String frames(Session s) {
            StringBuilder out = new StringBuilder();
            String currentTitle = s.title();
            synchronized (s.emu) {
                TerminalEmulator e = s.emu;
                boolean full = lines == null || e.cols() != cols || e.rows() != rows || e.altScreen() != alt;
                if (full) {
                    cols = e.cols();
                    rows = e.rows();
                    alt = e.altScreen();
                    lines = new TerminalEmulator.Line[rows];
                    gens = new long[rows];
                    StringBuilder data = new StringBuilder("{\"cols\":").append(cols).append(",\"rows\":").append(rows).append(",\"cursor\":");
                    cursor(data, e);
                    data.append(",\"alt\":").append(alt).append(",\"title\":").append(Conversations.quote(currentTitle))
                            .append(",\"scrollback\":").append(e.scrollbackSize()).append(",\"lines\":[");
                    for (int r = 0; r < rows; r++) {
                        if (r > 0) data.append(',');
                        lines[r] = e.line(r);
                        gens[r] = lines[r].gen;
                        lineJson(data, lines[r]);
                    }
                    event(out, "screen", data.append("]}"));
                } else {
                    StringBuilder changed = new StringBuilder();
                    int count = 0;
                    for (int r = 0; r < rows; r++) {
                        TerminalEmulator.Line l = e.line(r);
                        if (l == lines[r] && l.gen == gens[r]) continue;
                        if (count++ > 0) changed.append(',');
                        changed.append('"').append(r).append("\":");
                        lineJson(changed, l);
                        lines[r] = l;
                        gens[r] = l.gen;
                    }
                    boolean moved = e.cursorX() != cursorX || e.cursorY() != cursorY || e.cursorVisible() != cursorVisible;
                    boolean titled = !currentTitle.equals(title), scrolled = e.scrollbackSize() != scrollback;
                    if (count > 0 || moved || titled || scrolled) {
                        StringBuilder data = new StringBuilder("{\"cursor\":");
                        cursor(data, e);
                        if (titled) data.append(",\"title\":").append(Conversations.quote(currentTitle));
                        if (scrolled) data.append(",\"scrollback\":").append(e.scrollbackSize());
                        event(out, "lines", data.append(",\"lines\":{").append(changed).append("}}"));
                    }
                }
                cursorX = e.cursorX();
                cursorY = e.cursorY();
                cursorVisible = e.cursorVisible();
                title = currentTitle;
                scrollback = e.scrollbackSize();
                if (bells >= 0 && e.bells() > bells) event(out, "bell", new StringBuilder("{}"));
                bells = e.bells();
            }
            if (!s.running() && !exitSent) {
                exitSent = true;
                Integer code = s.exit();
                event(out, "exit", new StringBuilder("{\"code\":").append(code == null ? "null" : code.toString()).append('}'));
            }
            return out.toString();
        }

        private static void cursor(StringBuilder b, TerminalEmulator e) {
            b.append("{\"x\":").append(e.cursorX()).append(",\"y\":").append(e.cursorY()).append(",\"visible\":").append(e.cursorVisible()).append('}');
        }

        private static void event(StringBuilder out, String name, CharSequence data) {
            out.append("event: ").append(name).append("\ndata: ").append(data).append("\n\n");
        }
    }

    /** A line as runs {@code ["text", fg, bg, flags]}; trailing default blanks left out, a wide character a run of its own. */
    static void lineJson(StringBuilder out, TerminalEmulator.Line line) {
        out.append('[');
        int used = line.used();
        boolean first = true;
        int i = 0;
        StringBuilder text = new StringBuilder();
        while (i < used) {
            int cp = line.cp[i];
            if (cp == TerminalEmulator.WIDE_TAIL) { i++; continue; }
            int fg = line.fg[i], bg = line.bg[i], flags = line.flags[i] & 0xff;
            text.setLength(0);
            if ((flags & TerminalEmulator.WIDE) != 0) {
                text.appendCodePoint(cp);
                i += 2;
            } else {
                while (i < used) {
                    int c = line.cp[i];
                    if (c == TerminalEmulator.WIDE_TAIL || line.fg[i] != fg || line.bg[i] != bg || (line.flags[i] & 0xff) != flags) break;
                    text.appendCodePoint(c == 0 ? ' ' : c);
                    i++;
                }
            }
            if (!first) out.append(',');
            first = false;
            out.append('[').append(Conversations.quote(text.toString())).append(',').append(fg).append(',').append(bg).append(',').append(flags).append(']');
        }
        out.append(']');
    }

    static String lineJson(TerminalEmulator.Line line) {
        StringBuilder b = new StringBuilder();
        lineJson(b, line);
        return b.toString();
    }
}
