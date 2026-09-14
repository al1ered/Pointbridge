import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * The laptop's screen and input for the phone (REMOTE.md, Screen). Owns the capture helper (assets/screen/capture.py:
 * the desktop portal's screen cast encoded to H.264), the relay that fans its frames out, the input helper
 * (assets/screen/input.py: uinput devices) and the session the desktop's indicator shows. The capture starts with the
 * first viewer and stops {@link #IDLE_STOP_MS} after the last one leaves; nothing ever asks for permission while
 * streaming: without the permission saved by {@link #setup} the stream just reports why it can't start.
 */
final class ScreenShare {
    static final long IDLE_STOP_MS = 20_000, CONTROL_WINDOW_MS = 10_000, START_TIMEOUT_MS = 25_000, INPUT_IDLE_MS = 5 * 60_000;
    static final int DEFAULT_MAX = 1920, MIN_MAX = 320;
    static final String TOKEN_FILE = "screencast-token", SIZE_FILE = "screencast-size";

    /** Why a stream or input can't start, in words for the phone. */
    static final class Unavailable extends Exception {
        Unavailable(String message) { super(message); }
    }

    /** A running capture: length-prefixed access units on {@link #frames}. */
    interface Capture {
        InputStream frames();
        boolean alive();
        void stop();
    }

    /** Starts captures and input devices. {@code events} gets the helper's JSON progress lines. */
    interface Backend {
        Capture capture(int max, Consumer<Map<String, Object>> events) throws IOException;
        /** Installed pieces and readiness: null when ready to try, else the reason. Called once, off the UI thread. */
        String probe();
        /** Whether a saved permission exists (the test source needs none). */
        boolean permitted();
        ScreenInput.Device inputDevice() throws IOException, Unavailable;
        /** Runs the portal once at the laptop; returns {width, height} or throws with the reason. */
        int[] setup() throws IOException, Unavailable;
        default void closeInputDevice(ScreenInput.Device device) { }
    }

    private final Backend backend;
    private final Runnable changed;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> Thread.ofPlatform().daemon().name("pointbridge-screen").unstarted(r));
    private final ScreenRelay relay = new ScreenRelay();

    private Capture capture;
    private int captureMax;
    private volatile boolean live, captureFailed;
    private volatile String lastError, probeResult = "Checking screen sharing…";
    private volatile boolean probed, settingUp;
    private volatile int width, height;
    private volatile long lastViewerLeft, sessionStarted;
    private ScreenInput input;
    private ScreenInput.Device device;
    private volatile long inputOpenedAt;
    private volatile ScreenInput.PointerSpeed pointerSpeed = ScreenInput.PointerSpeed.NORMAL;

    ScreenShare(Backend backend, Runnable changed) {
        this.backend = backend;
        this.changed = changed == null ? () -> { } : changed;
        timer.scheduleWithFixedDelay(this::housekeeping, 1, 1, TimeUnit.SECONDS);
        Thread.ofVirtual().start(() -> {
            probeResult = backend.probe();
            probed = true;
            this.changed.run();
        });
    }

    // ── Status (the snapshot's `screen`) ──────────────────────────────────

    /** Set up and installed: a stream can be tried. */
    boolean ready() { return probed && probeResult == null && backend.permitted(); }

    /** Why it isn't ready or why the last start failed; null when fine. */
    String reason() {
        if (!probed) return probeResult;
        if (probeResult != null) return probeResult;
        if (!backend.permitted()) return "Set up screen sharing in Pointbridge on the laptop first";
        return live ? null : lastError;
    }

    boolean live() { return live; }

    int viewers() { return relay.viewers(); }

    /** Input arrived in the last {@link #CONTROL_WINDOW_MS}. */
    boolean control() {
        ScreenInput in = input;
        return in != null && System.currentTimeMillis() - in.lastInputMillis() < CONTROL_WINDOW_MS;
    }

    int width() { return width; }

    int height() { return height; }

    boolean settingUp() { return settingUp; }

    /** A phone is watching or has control right now (the desktop's indicator). */
    boolean session() { return sessionStarted != 0; }

    void setSize(int w, int h) {
        if (w > 0 && h > 0) { width = w; height = h; }
    }

    // ── Streaming ─────────────────────────────────────────────────────────

    /**
     * A new viewer of the capture, started if needed; waits until the first picture is there (or the capture fails).
     * {@code max} only changes a running capture when nobody else is watching.
     */
    ScreenRelay.Viewer watch(int max) throws Unavailable {
        max = Math.max(MIN_MAX, Math.min(DEFAULT_MAX, max <= 0 ? DEFAULT_MAX : max));
        ScreenRelay.Viewer viewer;
        synchronized (this) {
            if (!probed || probeResult != null || !backend.permitted()) throw new Unavailable(reason() == null ? "Screen sharing isn't ready" : reason());
            if (capture != null && (!capture.alive() || (relay.viewers() == 0 && max != captureMax))) stopCaptureLocked();
            if (capture == null) startCaptureLocked(max);
            viewer = relay.join();
            if (sessionStarted == 0) sessionStarted = System.currentTimeMillis();
        }
        changed.run();
        long until = System.currentTimeMillis() + START_TIMEOUT_MS;
        while (!relay.hasPicture() && viewer.queued() == 0) {
            if (captureFailed || System.currentTimeMillis() > until) {
                leave(viewer);
                String why = lastError != null ? lastError : captureFailed ? "The capture stopped" : "The screen didn't start in time";
                throw new Unavailable(why);
            }
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); leave(viewer); throw new Unavailable("Interrupted"); }
        }
        return viewer;
    }

    void leave(ScreenRelay.Viewer viewer) {
        relay.leave(viewer);
        if (relay.viewers() == 0) {
            lastViewerLeft = System.currentTimeMillis();
            ScreenInput in = input;
            if (in != null) in.release(); // nothing stays held once nobody can see it
        }
        changed.run();
    }

    private void startCaptureLocked(int max) throws Unavailable {
        captureFailed = false;
        lastError = null;
        Capture started;
        try {
            started = backend.capture(max, this::onEvent);
        } catch (IOException e) {
            lastError = "The capture couldn't start: " + e.getMessage();
            throw new Unavailable(lastError);
        }
        capture = started;
        captureMax = max;
        live = true;
        Thread.ofPlatform().daemon().name("pointbridge-screen-frames").start(() -> read(started));
    }

    private void read(Capture c) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(c.frames(), 1 << 16))) {
            while (true) {
                int length = in.readInt();
                if (length <= 0 || length > 32 * 1024 * 1024) throw new IOException("bad frame length " + length);
                byte[] unit = new byte[length];
                in.readFully(unit);
                relay.accept(unit);
            }
        } catch (IOException ignored) {
            // the helper exited or was stopped
        } finally {
            synchronized (this) {
                if (capture == c) {
                    capture = null;
                    live = false;
                    captureFailed = true;
                    relay.closeAll();
                    endSessionIfIdle();
                }
            }
            c.stop();
            changed.run();
        }
    }

    private void onEvent(Map<String, Object> event) {
        switch (Json.strOr(event, "", "event")) {
            case "ready" -> {
                Double w = Json.num(event, "width"), h = Json.num(event, "height");
                if (w != null && h != null) setSize(w.intValue(), h.intValue());
            }
            case "error" -> lastError = Json.strOr(event, "The capture stopped", "message");
            default -> { }
        }
        changed.run();
    }

    /** Ends the stream for every viewer and releases input. */
    void stop() {
        synchronized (this) {
            stopCaptureLocked();
            relay.closeAll();
            sessionStarted = 0;
        }
        ScreenInput in = input;
        if (in != null) in.release();
        changed.run();
    }

    private void stopCaptureLocked() {
        Capture c = capture;
        capture = null;
        live = false;
        if (c != null) c.stop();
        relay.closeAll();
    }

    private synchronized void endSessionIfIdle() {
        if (relay.viewers() == 0 && capture == null && !control()) sessionStarted = 0;
    }

    private void housekeeping() {
        try {
            boolean stopped = false;
            synchronized (this) {
                if (capture != null && relay.viewers() == 0 && System.currentTimeMillis() - lastViewerLeft > IDLE_STOP_MS) {
                    stopCaptureLocked();
                    stopped = true;
                }
                if (capture == null && relay.viewers() == 0 && sessionStarted != 0 && !control()) { sessionStarted = 0; stopped = true; }
                if (device != null && input != null && System.currentTimeMillis() - Math.max(inputOpenedAt, input.lastInputMillis()) > INPUT_IDLE_MS && !input.holding()) {
                    closeInputLocked();
                }
            }
            if (stopped) changed.run();
        } catch (RuntimeException e) {
            System.err.println("Pointbridge screen: " + e);
        }
    }

    // ── Input ─────────────────────────────────────────────────────────────

    /** The input that phones drive, creating the devices on first use. */
    synchronized ScreenInput input() throws Unavailable {
        if (input != null && device != null) return input;
        try {
            device = backend.inputDevice();
        } catch (IOException e) {
            throw new Unavailable("Input can't be injected: " + e.getMessage());
        }
        input = new ScreenInput(device);
        input.setTopSpeed(pointerSpeed.topSpeed);
        inputOpenedAt = System.currentTimeMillis();
        if (sessionStarted == 0) sessionStarted = System.currentTimeMillis();
        return input;
    }

    /** The Pointer speed setting, applied to the stick at once. */
    void setPointerSpeed(ScreenInput.PointerSpeed speed) {
        pointerSpeed = speed;
        ScreenInput in = input;
        if (in != null) in.setTopSpeed(speed.topSpeed);
    }

    private void closeInputLocked() {
        if (input != null) input.close();
        if (device != null) backend.closeInputDevice(device);
        input = null;
        device = null;
    }

    // ── Setup and shutdown ────────────────────────────────────────────────

    /** Runs the portal once (a dialog on the laptop), off the calling thread; {@code done} gets a toast line and success. */
    void setup(java.util.function.BiConsumer<String, Boolean> done) {
        if (settingUp) return;
        settingUp = true;
        changed.run();
        Thread.ofVirtual().start(() -> {
            String message;
            boolean ok = false;
            try {
                int[] size = backend.setup();
                setSize(size[0], size[1]);
                lastError = null;
                message = "Screen sharing is set up: the phone can watch " + size[0] + " × " + size[1];
                ok = true;
            } catch (Unavailable | IOException e) {
                message = e.getMessage();
            } finally {
                settingUp = false;
            }
            done.accept(message, ok);
            changed.run();
        });
    }

    /** Stops everything and removes the input devices (the switch went off, or Pointbridge is closing). */
    void shutdown() {
        stop();
        synchronized (this) { closeInputLocked(); }
        sessionStarted = 0;
        changed.run();
    }

    void close() {
        shutdown();
        timer.shutdownNow();
    }

    // ── The real helpers ──────────────────────────────────────────────────

    /** Where the permission and screen size live: $XDG_STATE_HOME/pointbridge or ~/.local/state/pointbridge. */
    static Path stateDir() {
        String xdg = System.getenv("XDG_STATE_HOME");
        Path base = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".local", "state");
        return base.resolve("pointbridge");
    }

    /** The helpers in assets/screen. {@code test} streams a test pattern and logs input instead of injecting it. */
    static final class Helpers implements Backend {
        final Path scripts, state;
        final boolean test;
        final List<String> testInput = new CopyOnWriteArrayList<>();

        Helpers(Path scripts, Path state, boolean test) {
            this.scripts = scripts;
            this.state = state;
            this.test = test;
        }

        public boolean permitted() { return test || Files.isRegularFile(state.resolve(TOKEN_FILE)); }

        /** The saved screen size, {0, 0} before setup. */
        int[] savedSize() {
            try {
                String[] parts = Files.readString(state.resolve(SIZE_FILE)).strip().split("\\s+");
                return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
            } catch (IOException | RuntimeException e) {
                return test ? new int[]{1920, 1200} : new int[]{0, 0};
            }
        }

        public String probe() {
            try {
                List<Map<String, Object>> events = new ArrayList<>();
                int code = run(List.of("python3", scripts.resolve("capture.py").toString(), "probe"), events::add, 20);
                Map<String, Object> probe = events.stream().filter(e -> "probe".equals(e.get("event"))).findFirst().orElse(null);
                if (probe == null) return code == 127 ? "Screen sharing needs Python 3" : "Screen sharing needs Python 3 with PyGObject and GStreamer";
                if (!test && !Boolean.TRUE.equals(probe.get("pipewiresrc"))) return "GStreamer's PipeWire plugin isn't installed";
                if (!(probe.get("encoder") instanceof String)) return "No H.264 encoder: install GStreamer's nvcodec or x264 plugin";
                if (!Boolean.TRUE.equals(probe.get("h264parse"))) return "GStreamer's h264parse (gst-plugins-bad) isn't installed";
                if (!test && !Boolean.TRUE.equals(probe.get("dbus"))) return "Screen sharing needs dbus-python";
                return null;
            } catch (IOException e) {
                return "Screen sharing needs Python 3 with PyGObject and GStreamer";
            }
        }

        public Capture capture(int max, Consumer<Map<String, Object>> events) throws IOException {
            Files.createDirectories(state);
            List<String> command = new ArrayList<>(List.of("python3", scripts.resolve("capture.py").toString(), "stream",
                    "--state", state.toString(), "--max", Integer.toString(max)));
            if (test) command.add("--test");
            ProcessBuilder builder = new ProcessBuilder(command);
            // PRIME offload (Graphics: NVIDIA) would make the helper's OpenGL NVIDIA's, which can't import the
            // compositor's buffers from the integrated GPU; capture.py drops these too.
            builder.environment().keySet().removeAll(GpuChoice.OFFLOAD_VARIABLES);
            Process p = builder.start();
            Thread.ofVirtual().start(() -> lines(p.getErrorStream(), events));
            return new Capture() {
                public InputStream frames() { return p.getInputStream(); }
                public boolean alive() { return p.isAlive(); }
                public void stop() {
                    try { p.getOutputStream().close(); } catch (IOException ignored) { }
                    try {
                        if (!p.waitFor(2, TimeUnit.SECONDS)) { p.destroy(); if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly(); }
                    } catch (InterruptedException e) {
                        p.destroyForcibly();
                        Thread.currentThread().interrupt();
                    }
                }
            };
        }

        public int[] setup() throws IOException, Unavailable {
            if (test) return savedSize();
            Files.createDirectories(state);
            List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
            run(List.of("python3", scripts.resolve("capture.py").toString(), "setup", "--state", state.toString()), events::add, 240);
            for (Map<String, Object> e : events) {
                if ("saved".equals(e.get("event"))) {
                    Double w = Json.num(e, "width"), h = Json.num(e, "height");
                    return new int[]{w == null ? 0 : w.intValue(), h == null ? 0 : h.intValue()};
                }
                if ("error".equals(e.get("event"))) throw new Unavailable(Json.strOr(e, "Screen sharing wasn't set up", "message"));
            }
            throw new Unavailable("Screen sharing wasn't set up");
        }

        public ScreenInput.Device inputDevice() throws IOException, Unavailable {
            if (test) return logging(testInput);
            if (!Files.isWritable(Path.of("/dev/uinput"))) throw new Unavailable("Input can't be injected: no write access to /dev/uinput");
            Process p = new ProcessBuilder("python3", scripts.resolve("input.py").toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            BufferedReader err = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8));
            String first = err.readLine();
            Map<String, Object> ready = first == null ? null : Json.object(first);
            if (ready == null || !"ready".equals(ready.get("event"))) {
                p.destroy();
                throw new Unavailable(ready != null ? Json.strOr(ready, "Input devices couldn't be created", "message") : "Input devices couldn't be created");
            }
            Thread.ofVirtual().start(() -> { try { while (err.readLine() != null) { } } catch (IOException ignored) { } });
            Writer out = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.US_ASCII));
            return new ProcessDevice(p, out);
        }

        public void closeInputDevice(ScreenInput.Device device) {
            if (device instanceof ProcessDevice d) d.close();
        }
    }

    /** Commands to the uinput helper, one line each, flushed at once. */
    static final class ProcessDevice implements ScreenInput.Device {
        private final Process process;
        private final Writer out;

        ProcessDevice(Process process, Writer out) {
            this.process = process;
            this.out = out;
        }

        private synchronized void send(String line) {
            try {
                out.write(line);
                out.write('\n');
                out.flush();
            } catch (IOException ignored) {
                // the helper died: events are dropped; the next session starts a new one
            }
        }

        public void move(int dx, int dy) { send("m " + dx + " " + dy); }
        public void moveTo(int x, int y) { send("a " + x + " " + y); }
        public void wheel(int v, int h) { send("w " + v + " " + h); }
        public void button(int code, boolean down) { send("b " + code + " " + (down ? 1 : 0)); }
        public void key(int code, boolean down) { send("k " + code + " " + (down ? 1 : 0)); }

        void close() {
            send("q");
            try { out.close(); } catch (IOException ignored) { }
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroy();
            } catch (InterruptedException e) {
                process.destroy();
                Thread.currentThread().interrupt();
            }
        }
    }

    /** A device that records events as text (the test source: nothing reaches the real session). */
    static ScreenInput.Device logging(List<String> log) {
        return new ScreenInput.Device() {
            void add(String s) { log.add(s); if (log.size() > 200) log.removeFirst(); }
            public void move(int dx, int dy) { add("move " + dx + " " + dy); }
            public void moveTo(int x, int y) { add("to " + x + " " + y); }
            public void wheel(int v, int h) { add("wheel " + v + " " + h); }
            public void button(int code, boolean down) { add("button " + code + " " + down); }
            public void key(int code, boolean down) { add("key " + code + " " + down); }
        };
    }

    private static void lines(InputStream in, Consumer<Map<String, Object>> events) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                Map<String, Object> o = line.startsWith("{") ? Json.object(line) : null;
                if (o != null) events.accept(o);
            }
        } catch (IOException ignored) {
            // the helper exited
        }
    }

    /** Runs a helper to completion, collecting its JSON progress lines; returns the exit code (127 when it can't start). */
    private static int run(List<String> command, Consumer<Map<String, Object>> events, int timeoutSeconds) throws IOException {
        Process p;
        try {
            p = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return 127;
        }
        p.getOutputStream().close();
        Thread reader = Thread.ofVirtual().start(() -> lines(p.getErrorStream(), events));
        try {
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1; }
            reader.join(2000);
            return p.exitValue();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            return -1;
        }
    }
}
