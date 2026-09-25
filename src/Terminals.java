import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Shell sessions in pseudo-terminals (REMOTE.md, Terminal; NATIVE.md, Terminals), shared by the desktop's Terminal panel
 * and the phone. Each session is a detached {@code pty_host.py} helper running the user's shell, a unix socket to it, a
 * reader thread feeding its output into a {@link TerminalEmulator}, and a change counter that phone streams wait on. The
 * desktop hears about output through one coalesced post per burst, so an idle terminal never wakes the frame loop.
 *
 * <p>Nothing here ever closes a shell on its own. A session ends when the user closes it ({@link #close}, the panel's ×
 * or {@code /v1/terminal/close}) or when the program exits: there is no idle timeout, no eviction when
 * {@link #MAX_SESSIONS} is reached (a ninth is refused instead), and switching project does nothing to a terminal.
 * Quitting Pointbridge {@link #detachAll() lets go of the sockets} and leaves the shells running; {@link #adopt()} takes
 * them back at the next start, replaying their screens, and drops registry entries whose helper has gone.
 */
final class Terminals {
    // Claude mode gives every session a terminal of its own, so the limit has to leave room for a few besides the dock's.
    static final int MAX_SESSIONS = 16, SCROLLBACK = 5000, MAX_INPUT = 64_000;
    static final String DESKTOP = "desktop", PHONE = "phone";
    /**
     * Environment the shell doesn't inherit: GPU offload for Pointbridge's own window, Pointbridge's own settings (the
     * demo token), and — through {@link CliAgent#CLAUDE_SESSION_MARKERS} — the markers another Claude Code session
     * leaves behind, which would otherwise turn a session's transcript off and keep it out of {@code claude --resume}.
     */
    private static final Set<String> DROPPED = Set.of("__NV_PRIME_RENDER_OFFLOAD", "__EGL_VENDOR_LIBRARY_FILENAMES", "__GLX_VENDOR_LIBRARY_NAME",
            "__VK_LAYER_NV_optimus", "_JAVA_AWT_WM_NONREPARENTING", "COLUMNS", "LINES");
    /** How long a helper has to answer: starting one, and saying hello on its socket. */
    private static final long START_MILLIS = 20_000, HELLO_MILLIS = 3_000;

    private final Path helper;
    private final Consumer<Runnable> post;
    private final List<Session> sessions = new CopyOnWriteArrayList<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    /** Where the registry of running shells lives; tests and the smoke run point it somewhere of their own. */
    private volatile Path stateDir = defaultStateDir();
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

    /** {@code $POINTBRIDGE_TERMINAL_STATE}, else {@code $XDG_STATE_HOME/pointbridge/terminals} or {@code ~/.local/state/pointbridge/terminals}. */
    static Path defaultStateDir() {
        String own = System.getenv("POINTBRIDGE_TERMINAL_STATE");
        if (own != null && !own.isBlank()) return Path.of(own);
        return ScreenShare.stateDir().resolve("terminals");
    }

    Path stateDir() { return stateDir; }

    /** Points the registry somewhere else (tests and the smoke run keep out of the user's shells). */
    void stateDir(Path dir) { stateDir = dir; }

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
     * belongs to {@code owner}. The helper detaches, so the shell outlives Pointbridge. Throws IOException when it can't
     * start (no python3, no socket).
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
        Files.createDirectories(stateDir);
        String id = freshId();
        Path socket = socketOf(id), registry = registryOf(id);
        List<String> cmd = new ArrayList<>(List.of("python3", helper.toString(), "--socket", socket.toString(),
                "--registry", registry.toString(), Integer.toString(cols), Integer.toString(rows), cwd.toString(), "--"));
        cmd.addAll(program);
        ProcessBuilder builder = new ProcessBuilder(cmd).directory(cwd.toFile());
        Map<String, String> env = builder.environment();
        env.keySet().removeIf(k -> k.startsWith("POINTBRIDGE_") || DROPPED.contains(k) || CliAgent.CLAUDE_SESSION_MARKERS.contains(k));
        env.put("TERM", "xterm-256color");
        env.put("COLORTERM", "truecolor");
        env.put("TERM_PROGRAM", "Pointbridge");
        env.put("POINTBRIDGE_TERMINAL", "1");
        // Kept out of the sweep above: where a detached helper writes its own errors, when the user asked for a log.
        String log = System.getenv("POINTBRIDGE_TERMINAL_LOG");
        if (log != null && !log.isBlank()) env.put("POINTBRIDGE_TERMINAL_LOG", log);
        String trouble = await(builder.start());
        if (trouble != null) {
            forget(registry, socket);
            throw new IOException(trouble);
        }
        Session s;
        try {
            s = attach(id, socket, registry, owner, name);
        } catch (IOException e) {
            forget(registry, socket);
            throw new IOException("Pointbridge couldn't reach the new terminal: " + e.getMessage());
        }
        sessions.add(s);
        s.start();
        wakeDesktop();
        return s;
    }

    /**
     * Takes back the shells an earlier Pointbridge left running: every registry entry whose helper still answers comes
     * back as a session with its screen replayed, and entries whose helper has gone are dropped. Returns how many came
     * back. Safe to call once at startup; a second Pointbridge attaching to the same shell takes them over.
     */
    synchronized int adopt() {
        Path dir = stateDir;
        if (dir == null || !Files.isDirectory(dir)) return 0;
        List<Path> entries = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".json")).forEach(entries::add);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
        entries.sort(Comparator.comparing(p -> p.getFileName().toString()));
        int back = 0;
        for (Path entry : entries) {
            String file = entry.getFileName().toString();
            String id = file.substring(0, file.length() - ".json".length());
            if (id.isBlank() || get(id) != null) continue;
            Path socket = dir.resolve(id + ".sock");
            try {
                Map<String, Object> said = Json.object(Files.readString(entry));
                String where = said == null ? null : Json.str(said, "socket");
                if (where != null && !where.isBlank()) socket = Path.of(where);
            } catch (IOException | RuntimeException ignored) {
                // a half-written entry still has its socket beside it
            }
            if (!Files.exists(socket)) {
                forget(entry, socket);
                continue;
            }
            if (sessions.size() >= MAX_SESSIONS) continue; // leave it running; the user can close one and restart
            Session s;
            try {
                s = attach(id, socket, entry, DESKTOP, null);
            } catch (IOException e) {
                forget(entry, socket);
                continue;
            }
            sessions.add(s);
            s.start();
            back++;
        }
        if (back > 0) wakeDesktop();
        return back;
    }

    /**
     * The user's login shell: the password database's, since Pointbridge may have been started from somewhere with a
     * different {@code $SHELL}; then {@code $SHELL}; then bash.
     */
    /** The shell a session falls back to when its command ends; tests' {@link #shellOverride} stands in for the user's. */
    String interactiveShell() {
        List<String> override = shellOverride;
        return override != null && !override.isEmpty() ? override.getFirst() : loginShell();
    }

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

    /** The user closed a terminal: it goes, and its shell is hung up (SIGHUP, then SIGKILL). */
    boolean close(String id) {
        Session s = get(id);
        if (s == null) return false;
        sessions.remove(s);
        s.hangUp();
        wakeDesktop();
        return true;
    }

    /** Hangs up every shell and waits for them; only an explicit "close all" and the tests do this. */
    void closeAll() {
        List<Session> all = new ArrayList<>(sessions);
        sessions.clear();
        for (Session s : all) s.hangUp();
        long until = System.currentTimeMillis() + 8_000;
        for (Session s : all) {
            while (s.running() && System.currentTimeMillis() < until) {
                try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
        }
        for (Session s : all) s.closeChannel();
        wakeDesktop();
    }

    /**
     * Pointbridge is quitting: it lets go of every socket and leaves the shells running. The helpers keep the programs
     * alive, buffer their output, and wait for {@link #adopt()} to connect again.
     */
    void detachAll() {
        for (Session s : sessions) s.detach();
        sessions.clear();
    }

    /** One UI-thread post per burst of output: the loop redraws once and the next output posts again. */
    private void wakeDesktop() {
        if (desktopWatching && wakePending.compareAndSet(false, true)) post.accept(() -> wakePending.set(false));
    }

    // ── Talking to a helper ───────────────────────────────────────────────

    private Path socketOf(String id) { return stateDir.resolve(id + ".sock"); }

    private Path registryOf(String id) { return stateDir.resolve(id + ".json"); }

    /** An id no running session and no registry entry uses; it also names the socket, so it stays filename-safe. */
    private String freshId() {
        while (true) {
            String id = "t" + Long.toString(System.currentTimeMillis(), 36) + Integer.toString(nextId++, 36);
            if (get(id) == null && !Files.exists(socketOf(id)) && !Files.exists(registryOf(id))) return id;
        }
    }

    /** Waits for the helper's launcher, which exits as soon as the terminal is up; null when it did, else what went wrong. */
    private static String await(Process process) {
        byte[] complaint = new byte[0];
        try {
            complaint = process.getErrorStream().readAllBytes(); // the detached helper drops stderr, so this ends
        } catch (IOException ignored) {
            // nothing to say
        }
        try {
            if (!process.waitFor(START_MILLIS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return "Pointbridge's terminal helper didn't start.";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Interrupted while starting the terminal.";
        }
        if (process.exitValue() == 0) return null;
        String text = new String(complaint, StandardCharsets.UTF_8).strip();
        if (text.isBlank()) return "Pointbridge's terminal helper failed to start (is python3 installed?).";
        return text.lines().reduce((first, last) -> last).orElse(text).strip();
    }

    /** Connects to a helper and reads its hello; {@code preferredName} keeps a session's nicer name over the program's. */
    private Session attach(String id, Path socket, Path registry, String owner, String preferredName) throws IOException {
        SocketChannel channel = SocketChannel.open(UnixDomainSocketAddress.of(socket));
        InputStream in = Channels.newInputStream(channel);
        Frame hello;
        AtomicBoolean spoke = new AtomicBoolean();
        Thread guard = Thread.ofVirtual().name("pointbridge-terminal-hello-" + id).start(() -> {
            try { Thread.sleep(HELLO_MILLIS); } catch (InterruptedException e) { return; }
            if (!spoke.get()) try { channel.close(); } catch (IOException ignored) { }
        });
        try {
            hello = readFrame(in);
        } catch (IOException e) {
            try { channel.close(); } catch (IOException ignored) { }
            throw e;
        } finally {
            spoke.set(true);
            guard.interrupt();
        }
        if (hello == null || hello.kind != 'i') {
            try { channel.close(); } catch (IOException ignored) { }
            throw new IOException("the terminal helper didn't say hello");
        }
        Map<String, Object> said = Json.object(new String(hello.payload, StandardCharsets.UTF_8));
        if (said == null) {
            try { channel.close(); } catch (IOException ignored) { }
            throw new IOException("the terminal helper said something unreadable");
        }
        String cwd = Json.strOr(said, ".", "cwd");
        String name = preferredName != null ? preferredName : Json.strOr(said, "shell", "name");
        int cols = TerminalEmulator.clampCols((int) number(said, "cols", 80)), rows = TerminalEmulator.clampRows((int) number(said, "rows", 24));
        return new Session(id, Path.of(cwd), name, channel, in, cols, rows, owner,
                (long) number(said, "created", System.currentTimeMillis()), (long) number(said, "shell", -1), socket, registry);
    }

    private static double number(Map<String, Object> said, String key, double fallback) {
        Double value = Json.num(said, key);
        return value == null ? fallback : value;
    }

    /** Drops a registry entry and its socket: the helper behind them has gone. */
    private static void forget(Path registry, Path socket) {
        for (Path p : new Path[]{registry, socket}) {
            if (p == null) continue;
            try { Files.deleteIfExists(p); } catch (IOException | RuntimeException ignored) { }
        }
    }

    private record Frame(char kind, byte[] payload) { }

    /** One helper frame, or null at the end of the socket. */
    private static Frame readFrame(InputStream in) throws IOException {
        byte[] head = new byte[5];
        if (!readFully(in, head)) return null;
        int length = ((head[1] & 0xff) << 24) | ((head[2] & 0xff) << 16) | ((head[3] & 0xff) << 8) | (head[4] & 0xff);
        if (length < 0 || length > 64 << 20) throw new IOException("a terminal frame made no sense");
        byte[] payload = new byte[length];
        if (!readFully(in, payload)) return null;
        return new Frame((char) (head[0] & 0xff), payload);
    }

    private static boolean readFully(InputStream in, byte[] into) throws IOException {
        int done = 0;
        while (done < into.length) {
            int n = in.read(into, done, into.length - done);
            if (n < 0) return false;
            done += n;
        }
        return true;
    }

    // ── A session ─────────────────────────────────────────────────────────

    final class Session {
        final String id, name;
        final Path startDir;
        final long created;
        /** Guarded by itself: the reader feeds it, the panel and the phone streams read it. */
        final TerminalEmulator emu;
        /** Where its helper lives, so a restart can find it again. */
        final Path socketPath, registryPath;
        private final SocketChannel channel;
        private final InputStream in;
        private final OutputStream control;
        private final Object signal = new Object();
        private long changes;
        private volatile boolean running = true, hungUp, detached;
        private volatile Integer exit;
        private volatile String owner;
        private final Map<String, int[]> wanted = new ConcurrentHashMap<>();
        private final long shellPid;
        private Thread reader;

        private Session(String id, Path startDir, String name, SocketChannel channel, InputStream in, int cols, int rows,
                        String owner, long created, long shellPid, Path socketPath, Path registryPath) {
            this.id = id;
            this.startDir = startDir;
            this.name = name;
            this.channel = channel;
            this.in = in;
            this.control = Channels.newOutputStream(channel);
            this.owner = owner;
            this.created = created;
            this.shellPid = shellPid;
            this.socketPath = socketPath;
            this.registryPath = registryPath;
            wanted.put(owner, new int[]{cols, rows});
            emu = new TerminalEmulator(cols, rows, SCROLLBACK, this::write);
        }

        private void start() {
            reader = Thread.ofPlatform().daemon().name("pointbridge-terminal-" + id).start(this::read);
        }

        /** The helper's frames: output into the emulator, and the program's status when it has gone. */
        private void read() {
            try {
                for (Frame f; (f = readFrame(in)) != null; ) {
                    switch (f.kind) {
                        case 'o' -> {
                            synchronized (emu) { emu.feed(f.payload, 0, f.payload.length); }
                            changed();
                        }
                        case 'x' -> status(new String(f.payload, StandardCharsets.UTF_8));
                        default -> { } // the hello only comes first, and attach() has read it
                    }
                }
            } catch (IOException ignored) {
                // the socket went away
            }
            if (!detached && running) {
                running = false; // the helper died without a word; the shell went with it
                changed();
            }
            if (!detached) closeChannel();
        }

        /** "exit:N" or "signal:N" from the helper: the program has gone. */
        private void status(String line) {
            if (line.startsWith("exit:")) {
                try { exit = Integer.valueOf(line.substring(5).strip()); } catch (NumberFormatException ignored) { }
            }
            running = false;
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
            if (running && shellPid > 0) {
                try {
                    Path link = Path.of("/proc", Long.toString(shellPid), "cwd");
                    if (Files.exists(link)) return link.toRealPath().toString();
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
            if (!running || hungUp || detached) return;
            byte[] message = new byte[5 + payload.length];
            message[0] = (byte) kind;
            message[1] = (byte) (payload.length >>> 24);
            message[2] = (byte) (payload.length >>> 16);
            message[3] = (byte) (payload.length >>> 8);
            message[4] = (byte) payload.length;
            System.arraycopy(payload, 0, message, 5, payload.length);
            synchronized (control) {
                try {
                    control.write(message);
                    control.flush();
                } catch (IOException ignored) {
                    // the helper exited; the reader reports it
                }
            }
        }

        /** The user closed this terminal: SIGHUP to the shell, SIGKILL two seconds later if it ignores it. */
        void hangUp() {
            if (hungUp) return;
            frame('q', new byte[0]);
            hungUp = true;
            changed();
            Thread.ofVirtual().name("pointbridge-terminal-hangup-" + id).start(() -> {
                long until = System.currentTimeMillis() + 10_000;
                while (running && System.currentTimeMillis() < until) {
                    try { Thread.sleep(25); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
                if (running) { // the helper never answered: nothing more we can do from here
                    running = false;
                    changed();
                }
                closeChannel();
            });
        }

        /** Pointbridge is quitting: let go of the socket and leave the shell running for the next start. */
        void detach() {
            if (detached) return;
            detached = true;
            closeChannel();
        }

        private void closeChannel() {
            try { channel.close(); } catch (IOException ignored) { }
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
