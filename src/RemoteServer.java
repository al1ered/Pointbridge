import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.geom.Point2D;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * The phone remote (REMOTE.md): an HTTP API with a Server-Sent Events stream, served on loopback and on this
 * machine's Tailscale addresses only. Handlers never touch workspace state directly: every read and every
 * command runs on the UI thread through {@link GpuWorkspace#post}, and the main loop calls {@link #tick} to turn
 * state changes into events. Nothing here depends on GL, so tests drive it with a plain thread as the UI thread.
 */
final class RemoteServer {
    static final int PROTOCOL = 1, DEFAULT_PORT = 47821;
    private static final long TICK_NANOS = 250_000_000L;
    private static final int UI_TIMEOUT_MS = 5000, MAX_BODY = 256_000, QUEUE = 2048;
    /** A chat message can carry a pasted chunk of reference code, so it is allowed far more than an ordinary field. */
    static final int MESSAGE_CHARS = 1_000_000;
    private static final int CHAT_LIMIT = 200, CHAT_MAX = 500, ACTIVITY_LIMIT = 300, OUTPUT_LIMIT = 400, OUTPUT_LINE = 2000, PROCESS_STEPS_PER_EVENT = 40;
    private static final int FILE_LINES = 20_000, FILE_BYTES = 2_000_000, BINARY_PROBE = 8192, RAW_MAX = 8_000_000, DIFF_MAX = 400_000;
    /** Files larger than this get no {@code hash} in /v1/file (they can't be saved from the phone anyway). */
    private static final long HASH_MAX = 64_000_000L;
    private static final int SNAPSHOT_FILES = 100, LAST_TEXT = 300;
    private static final Map<String, String> IMAGE_TYPES = Map.of("png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg", "gif", "image/gif", "webp", "image/webp");

    /**
     * How a server runs. {@code persist} reads and writes remote.properties; {@code bind} opens sockets at all;
     * {@code tailscale} also binds Tailscale addresses; {@code token} fixes the token (demo and tests);
     * {@code hosts} replaces the detected Tailscale hosts in the pairing link (smoke renders).
     */
    record Options(boolean persist, boolean bind, boolean tailscale, String token, int port, List<String> hosts, String note) {
        static Options normal() { return new Options(true, true, true, null, DEFAULT_PORT, null, null); }
    }

    private record Toast(String text, int kind) {}

    /** Reports an HTTP failure from anywhere in a handler. */
    static final class HttpError extends RuntimeException {
        final int status;
        HttpError(int status, String message) { super(message); this.status = status; }
    }

    /** A command Pointbridge refuses (answered 200 with ok:false). */
    /**
     * What this desktop understands beyond 0.9.9, for phones that talk to both. Only what is actually implemented belongs
     * here: a phone gates its new screens on these.
     */
    static final List<String> CAPS = List.of("stopModes", "limits", "questions", "claudeMode", "claudeTerminals", "sessionViews", "sessionPermissions");

    private static final class Refused extends RuntimeException {
        Refused(String message) { super(message); }
    }

    /** Turns a desktop refusal ("why not", or null when it went through) into the command's {@code ok:false}. */
    private static void refuseWith(String refusal) {
        if (refusal != null) throw new Refused(refusal);
    }

    /** Where an append-only, front-capped list was last seen: sequence numbers stay stable as old items drop off. */
    static final class Cursor {
        Object owner, last;
        long total;

        /** Updates the cursor for {@code list} and returns the index of its first new item (list.size() when none). */
        int advance(Object owner, List<?> list) {
            int n = list.size();
            if (owner != this.owner) { this.owner = owner; last = null; total = 0; }
            Object end = n == 0 ? null : list.get(n - 1);
            if (end == last) return n;
            int found = -1;
            if (last != null) for (int i = n - 1; i >= 0; i--) if (list.get(i) == last) { found = i; break; }
            int fresh = found < 0 ? (end == null ? 0 : n) : n - 1 - found;
            total += fresh;
            last = end;
            return n - fresh;
        }

        /** Marks everything in {@code list} as already seen. */
        void baseline(Object owner, List<?> list) {
            this.owner = owner;
            total = list.size();
            last = list.isEmpty() ? null : list.getLast();
        }

        long seq(List<?> list, int index) { return total - list.size() + index; }
    }

    private final class Client {
        /** Compared by identity: a queued frame can never be this exact object. */
        static final String CLOSE = new String("close");
        final String address;
        final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(QUEUE);
        volatile boolean closed;

        Client(String address) { this.address = address; }

        void offer(String frame) {
            if (closed) return;
            if (!queue.offer(frame)) close(); // too slow to keep up: it reconnects and reloads the state
        }

        void close() {
            closed = true;
            queue.clear();
            queue.offer(CLOSE);
        }
    }

    private final GpuWorkspace app;
    /** remote.properties in the data folder; moves with it (see {@link #relocate}). */
    private volatile Path file;
    final Options options;
    final String instance;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<InetAddress, HttpServer> servers = new LinkedHashMap<>();
    private final List<Client> clients = new CopyOnWriteArrayList<>();
    private final Map<String, long[]> failures = new ConcurrentHashMap<>();
    private final Object wake = new Object();
    private volatile boolean enabled, closed, rebindNow;
    /** The Screen switch (REMOTE.md): whether phones may watch and control this laptop. */
    private volatile boolean screenEnabled;
    /** The Terminal switch (REMOTE.md, Terminal): whether phones may use the laptop's terminals. */
    private volatile boolean terminalEnabled;
    /** Open terminal streams, closed when the Terminal switch goes off. */
    private final Set<HttpExchange> terminalStreams = ConcurrentHashMap.newKeySet();
    /** Created when the Screen switch first goes on. */
    private volatile ScreenShare screen;
    /** The stick's top speed for every phone (Connect phone, Pointer speed). */
    private volatile ScreenInput.PointerSpeed pointerSpeed = ScreenInput.PointerSpeed.NORMAL;
    /** Notifications about phones watching or controlling the laptop, and the phones trusted not to notify. */
    final PhoneNotices notices = new PhoneNotices(System::currentTimeMillis, this::notifyDesktop);
    /** Phone names by address, from Tailscale, for notifications and the indicator. */
    private final Map<String, String> phoneNames = new ConcurrentHashMap<>();
    /** Replaces the real capture and input helpers (tests); set before the Screen switch goes on. */
    volatile ScreenShare.Backend screenBackend;
    private volatile String token = "";
    private volatile int port;
    private volatile List<String> tailscaleHosts = List.of();
    private volatile String dnsName, bindError, hostname = "Pointbridge";
    private long dnsCheckedAt;
    private Thread watcher;

    // UI-thread state: observation cursors, the last state sent, run timing and toast capture.
    private final Map<String, Cursor> chatCursors = new HashMap<>();
    /** Per chat key, how many times its thread was rebuilt; phones reload a chat whose epoch changed. */
    private final Map<String, Integer> epochs = new HashMap<>();
    private final Cursor activityCursor = new Cursor(), logCursor = new Cursor();
    /** The revision of each agent turn last sent as a process event. */
    private final Map<String, Integer> processSent = new HashMap<>();
    private boolean baselined, lastBusy;
    /** The newest build output line and the build count phones have been sent. */
    private long buildSeqSeen = -1, buildsSeen, asksSeen;
    private long nextTick, runStartedAt, runEndedAt;
    private boolean ticked;
    private String lastState, lastPositions;
    private GitChanges.Snapshot changesFor;
    private boolean changesApplyable;
    private String changesJson;
    private boolean capturing;
    private Toast captured;
    private String cachedBranch;
    private long branchReadAt;

    RemoteServer(GpuWorkspace app, Path file, Options options) {
        this.app = app;
        this.file = file;
        this.options = options;
        this.port = options.port();
        byte[] id = new byte[6];
        new SecureRandom().nextBytes(id);
        this.instance = HexFormat.of().formatHex(id);
        if (options.token() != null) token = options.token();
        if (options.persist()) load();
        notices.changed = () -> app.post(this::save);
        if (token.isEmpty()) token = newToken();
        if (options.hosts() != null) tailscaleHosts = List.copyOf(options.hosts());
        hostname = readHostname();
    }

    /**
     * POINTBRIDGE_DEMO=remote: loopback only, token from POINTBRIDGE_REMOTE_TOKEN, nothing written. POINTBRIDGE_REMOTE_PORT
     * moves it off the default port so it can run beside a real Pointbridge with phone access on.
     */
    static RemoteServer demo(GpuWorkspace app) {
        String token = System.getenv().getOrDefault("POINTBRIDGE_REMOTE_TOKEN", "demo-token");
        int port = DEFAULT_PORT;
        try { port = Integer.parseInt(System.getenv().getOrDefault("POINTBRIDGE_REMOTE_PORT", String.valueOf(DEFAULT_PORT))); } catch (NumberFormatException ignored) { }
        RemoteServer server = new RemoteServer(app, null, new Options(false, true, false, token, port, null, "Demo: loopback only, the emulator reaches it at 10.0.2.2:" + port));
        server.enabled = true;
        // POINTBRIDGE_SCREEN_TEST=1: the Screen switch is on with a test pattern, and input is only logged.
        if (screenTest()) server.screenEnabled = true;
        server.terminalEnabled = true; // the phone's terminal is testable against the demo's own sessions
        return server;
    }

    // ── Settings file ─────────────────────────────────────────────────────

    private void load() {
        if (file == null || !Files.exists(file)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
            enabled = Boolean.parseBoolean(p.getProperty("enabled", "false"));
            screenEnabled = Boolean.parseBoolean(p.getProperty("screen", "false"));
            terminalEnabled = Boolean.parseBoolean(p.getProperty("terminal", "false"));
            token = p.getProperty("token", "").strip();
            port = Integer.parseInt(p.getProperty("port", Integer.toString(DEFAULT_PORT)).strip());
            if (port <= 0 || port > 65535) port = DEFAULT_PORT;
            pointerSpeed = ScreenInput.PointerSpeed.parse(p.getProperty("pointerSpeed", "normal"));
            Map<String, String> trusted = new TreeMap<>();
            for (String key : p.stringPropertyNames()) {
                if (key.startsWith(TRUSTED_PREFIX) && key.length() > TRUSTED_PREFIX.length()) trusted.put(key.substring(TRUSTED_PREFIX.length()), p.getProperty(key).strip());
            }
            notices.load(trusted);
        } catch (IOException | NumberFormatException e) {
            System.err.println("Pointbridge remote: could not read " + file + ": " + e.getMessage());
        }
    }

    private void save() {
        if (!options.persist() || file == null) return;
        try {
            Files.createDirectories(file.getParent());
            if (!Files.exists(file)) {
                try {
                    Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException e) {
                    Files.createFile(file);
                }
            }
            Properties p = new Properties();
            p.setProperty("enabled", Boolean.toString(enabled));
            p.setProperty("screen", Boolean.toString(screenEnabled));
            p.setProperty("terminal", Boolean.toString(terminalEnabled));
            p.setProperty("token", token);
            p.setProperty("port", Integer.toString(port));
            p.setProperty("pointerSpeed", pointerSpeed.id);
            notices.trustedPhones().forEach((address, name) -> p.setProperty(TRUSTED_PREFIX + address, name));
            try (Writer w = Files.newBufferedWriter(file)) { p.store(w, "Pointbridge phone remote (keep private: the token controls this PC)"); }
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // not a POSIX file system
            }
        } catch (IOException e) {
            if (app.overlays != null) app.overlays.toast("Could not save phone settings: " + e.getMessage(), Overlays.ERROR);
        }
    }

    /** The data folder moved: pairing now lives in {@code next} (already copied there); later changes are written to it. */
    void relocate(Path next) {
        if (!options.persist() || next == null) return;
        file = next;
        if (!Files.exists(next)) save();
    }

    /** remote.properties keys of trusted phones: {@code trusted.<address>=<name>}. */
    private static final String TRUSTED_PREFIX = "trusted.";

    static String newToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────

    /** Starts the address watcher (binds when enabled). Safe to call once. */
    void start() {
        if (!options.bind() || watcher != null) return;
        watcher = Thread.ofPlatform().daemon().name("pointbridge-remote").start(this::watch);
        if (screenEnabled) screen();
    }

    boolean enabled() { return enabled; }

    /** Turns phone access on or off, persists it and (re)binds. UI thread. */
    void setEnabled(boolean on) {
        if (on == enabled) return;
        enabled = on;
        save();
        if (!on) {
            disconnectAll();
            ScreenShare s = screen;
            if (s != null) s.shutdown();
        }
        requestRebind();
    }

    // ── Screen (REMOTE.md, Screen) ────────────────────────────────────────

    static boolean screenTest() { return "1".equals(System.getenv("POINTBRIDGE_SCREEN_TEST")); }

    boolean screenEnabled() { return screenEnabled; }

    /** The Screen switch: persists it; turning it off ends every stream and removes the input devices. UI thread. */
    void setScreenEnabled(boolean on) {
        if (on == screenEnabled) return;
        screenEnabled = on;
        save();
        ScreenShare s = screen;
        if (!on) { if (s != null) s.shutdown(); }
        else screen();
    }

    /** The screen share, created on first use (it probes the installed helpers once in the background). */
    ScreenShare screen() {
        ScreenShare s = screen;
        if (s != null) return s;
        synchronized (this) {
            if (screen != null) return screen;
            ScreenShare.Backend backend = screenBackend;
            int[] saved = null;
            if (backend == null) {
                ScreenShare.Helpers helpers = new ScreenShare.Helpers(Assets.root().resolve("screen"), ScreenShare.stateDir(), screenTest());
                saved = helpers.savedSize();
                backend = helpers;
            }
            s = new ScreenShare(backend, () -> app.post(() -> { }));
            if (saved != null) s.setSize(saved[0], saved[1]);
            s.setPointerSpeed(pointerSpeed);
            screen = s;
            return s;
        }
    }

    /** The screen share if it exists (the desktop indicator), without creating it. */
    ScreenShare screenIfStarted() { return screen; }

    // ── Terminal (REMOTE.md, Terminal) ────────────────────────────────────

    boolean terminalEnabled() { return terminalEnabled; }

    /** The Terminal switch: persists it; turning it off ends every phone stream (the sessions keep running). UI thread. */
    void setTerminalEnabled(boolean on) {
        if (on == terminalEnabled) return;
        terminalEnabled = on;
        save();
        if (!on) {
            for (HttpExchange ex : terminalStreams) ex.close();
            terminalStreams.clear();
            if (app.terminals != null) for (Terminals.Session s : app.terminals.sessions()) s.poke();
        }
    }

    /**
     * A desktop notification that {@code address} is watching or controlling this laptop, with a Trust this phone
     * action (see {@link PhoneNotices} for when one is shown). Off the calling thread.
     */
    private void notifyDesktop(String address, boolean control, Runnable trust) {
        if (!options.persist()) return; // demos and tests don't notify the real desktop
        Thread.ofVirtual().start(() -> {
            String name = phoneName(address);
            String title = name + (control ? " has control of this laptop" : " is watching this laptop");
            String body = "Stop it from the pill at the top of Pointbridge, or trust this phone so it doesn't notify you again";
            try {
                long started = System.nanoTime();
                Process p = new ProcessBuilder("notify-send", "-a", "Pointbridge", "-u", "normal", "-A", "trust=Trust this phone", title, body)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                p.getOutputStream().close();
                // With an action notify-send waits until the notification is closed and prints the action picked.
                String picked;
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    Thread killer = Thread.ofVirtual().start(() -> {
                        try { if (!p.waitFor(30, TimeUnit.MINUTES)) p.destroy(); } catch (InterruptedException ignored) { p.destroy(); }
                    });
                    picked = r.readLine();
                    killer.interrupt();
                }
                boolean quick = System.nanoTime() - started < 3_000_000_000L;
                if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() != 0 && picked == null && quick) {
                    // an older notify-send without actions refuses at once: a plain notification instead
                    new ProcessBuilder("notify-send", "-a", "Pointbridge", "-u", "normal", title, "Stop it from the pill at the top of Pointbridge")
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor(5, TimeUnit.SECONDS);
                    return;
                }
                if ("trust".equals(picked == null ? null : picked.strip())) {
                    notices.trust(address, name);
                    app.post(() -> { if (app.overlays != null) app.overlays.toast("Trusted “" + name + "”: it won't notify you again", Overlays.OK); });
                }
            } catch (IOException | InterruptedException ignored) {
                // no notification daemon: the in-app pill still shows
            }
        });
    }

    /** The phone's name from Tailscale (its machine name), else its address; loopback is an emulator. Blocks up to 3 s once per address. */
    String phoneName(String address) {
        String known = phoneNames.get(address);
        if (known != null) return known;
        String name = address;
        try {
            InetAddress ip = InetAddress.getByName(address);
            if (ip.isLoopbackAddress()) name = "An emulator on this laptop";
            else {
                Process p = new ProcessBuilder("tailscale", "whois", "--json", address).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                p.getOutputStream().close();
                byte[] out = p.getInputStream().readNBytes(256_000);
                if (p.waitFor(3, TimeUnit.SECONDS)) {
                    Map<String, Object> who = Json.object(new String(out, StandardCharsets.UTF_8));
                    String computed = who == null ? "" : Json.strOr(who, "", "Node", "ComputedName");
                    if (computed.isBlank() && who != null) computed = Json.strOr(who, "", "Node", "Hostinfo", "Hostname");
                    if (!computed.isBlank()) name = computed.strip();
                } else p.destroyForcibly();
            }
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            // no Tailscale CLI: the address it is
        }
        phoneNames.put(address, name);
        return name;
    }

    /** Looks the phone's name up in the background the first time it's seen, for the indicator. */
    private void learnPhoneName(String address) {
        if (options.persist() && !phoneNames.containsKey(address)) Thread.ofVirtual().start(() -> phoneName(address));
    }

    /** The phone's name if already known, else its address (never blocks: the indicator draws with it). */
    String phoneLabel(String address) { return phoneNames.getOrDefault(address, address); }

    /** A phone in a watching or control session that isn't trusted, or null (the indicator's Trust). */
    String untrustedPhone() { return notices.untrustedInSession(); }

    void trustPhone(String address) { notices.trust(address, phoneName(address)); }

    void forgetPhone(String address) { notices.forget(address); }

    Map<String, String> trustedPhones() { return notices.trustedPhones(); }

    ScreenInput.PointerSpeed pointerSpeed() { return pointerSpeed; }

    /** The Pointer speed setting: saved and applied to the stick at once. UI thread. */
    void setPointerSpeed(ScreenInput.PointerSpeed speed) {
        if (speed == pointerSpeed) return;
        pointerSpeed = speed;
        save();
        ScreenShare s = screen;
        if (s != null) s.setPointerSpeed(speed);
    }

    /** Issues a new token: every paired phone has to scan the new code. UI thread. */
    void resetPairing() {
        token = newToken();
        notices.forgetAll();
        save();
        disconnectAll();
    }

    String token() { return token; }

    void close() {
        closed = true;
        disconnectAll();
        ScreenShare share = screen;
        if (share != null) share.close();
        synchronized (wake) { wake.notifyAll(); }
        if (watcher != null) {
            try { watcher.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        synchronized (servers) {
            servers.values().forEach(s -> s.stop(0));
            servers.clear();
        }
        executor.shutdownNow();
    }

    private void disconnectAll() {
        for (Client c : clients) c.close();
        clients.clear();
    }

    private void requestRebind() {
        rebindNow = true;
        synchronized (wake) { wake.notifyAll(); }
    }

    private void watch() {
        while (!closed) {
            rebind();
            synchronized (wake) {
                if (!rebindNow && !closed) {
                    try { wake.wait(5000); } catch (InterruptedException e) { return; }
                }
                rebindNow = false;
            }
        }
    }

    /** Binds loopback and every Tailscale address while enabled; releases addresses that went away. */
    private void rebind() {
        List<InetAddress> tailscale = options.tailscale() ? tailscaleAddresses() : List.of();
        if (options.hosts() == null) {
            List<String> v4 = new ArrayList<>();
            for (InetAddress a : tailscale) if (a instanceof Inet4Address) v4.add(a.getHostAddress());
            tailscaleHosts = List.copyOf(v4);
            if (tailscale.isEmpty()) dnsName = null;
            else if (System.currentTimeMillis() - dnsCheckedAt > 30_000) {
                dnsCheckedAt = System.currentTimeMillis();
                dnsName = magicDnsName();
            }
        }
        Set<InetAddress> wanted = new LinkedHashSet<>();
        if (enabled && !closed) {
            try { wanted.add(InetAddress.getByAddress(new byte[]{127, 0, 0, 1})); } catch (UnknownHostException ignored) { }
            wanted.addAll(tailscale);
        }
        String error = null;
        synchronized (servers) {
            for (var it = servers.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                if (!wanted.contains(entry.getKey())) { entry.getValue().stop(0); it.remove(); }
            }
            for (InetAddress address : wanted) {
                if (servers.containsKey(address)) continue;
                try {
                    HttpServer server = HttpServer.create(new InetSocketAddress(address, port), 64);
                    server.createContext("/", this::handle);
                    server.setExecutor(executor);
                    server.start();
                    servers.put(address, server);
                } catch (IOException e) {
                    error = "Couldn't listen on port " + port + ": " + e.getMessage();
                }
            }
        }
        bindError = error;
    }

    /** Addresses in Tailscale's ranges (100.64.0.0/10 and fd7a:115c:a1e0::/48) on interfaces that are up. */
    static List<InetAddress> tailscaleAddresses() {
        List<InetAddress> out = new ArrayList<>();
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp()) continue;
                for (InetAddress a : Collections.list(nic.getInetAddresses())) if (isTailscale(a)) out.add(a);
            }
        } catch (SocketException ignored) {
            // no interfaces readable: nothing to bind besides loopback
        }
        return out;
    }

    static boolean isTailscale(InetAddress address) {
        byte[] b = address.getAddress();
        if (b.length == 4) return (b[0] & 255) == 100 && (b[1] & 0xC0) == 64;
        return b.length == 16 && (b[0] & 255) == 0xfd && (b[1] & 255) == 0x7a && (b[2] & 255) == 0x11 && (b[3] & 255) == 0x5c
                && (b[4] & 255) == 0xa1 && (b[5] & 255) == 0xe0;
    }

    private static String magicDnsName() {
        try {
            Process p = new ProcessBuilder("tailscale", "status", "--json", "--peers=false").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.getOutputStream().close();
            byte[] out;
            try (InputStream in = p.getInputStream()) { out = in.readNBytes(1_000_000); }
            if (!p.waitFor(3, TimeUnit.SECONDS)) { p.destroyForcibly(); return null; }
            String name = Json.str(Json.parse(new String(out, StandardCharsets.UTF_8)), "Self", "DNSName");
            if (name == null || name.isBlank()) return null;
            return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    private static String readHostname() {
        try {
            String name = Files.readString(Path.of("/etc/hostname")).strip();
            if (!name.isEmpty()) return name;
        } catch (IOException ignored) {
            // fall through to the environment
        }
        String env = System.getenv("HOSTNAME");
        return env == null || env.isBlank() ? "Pointbridge" : env;
    }

    // ── What the dialog shows ─────────────────────────────────────────────

    /** The link the QR code carries, or null while no Tailscale address is known. */
    String pairingUrl() {
        List<String> hosts = new ArrayList<>(tailscaleHosts);
        if (dnsName != null && options.hosts() == null) hosts.add(dnsName);
        if (hosts.isEmpty()) return null;
        StringJoiner joined = new StringJoiner(",");
        for (String h : hosts) joined.add(encode(h));
        return "pointbridge://pair?host=" + joined + "&port=" + port + "&token=" + encode(token) + "&name=" + encode(hostname);
    }

    /** "100.101.102.103:47821", or null. */
    String address() { return tailscaleHosts.isEmpty() ? null : tailscaleHosts.getFirst() + ":" + port; }

    int port() { return port; }

    /** The loopback server's actual port (tests bind port 0). */
    int boundPort() {
        synchronized (servers) {
            for (HttpServer s : servers.values()) return s.getAddress().getPort();
        }
        return -1;
    }

    /** Phones with a live event stream (distinct addresses). */
    int phones() {
        Set<String> addresses = new HashSet<>();
        for (Client c : clients) if (!c.closed) addresses.add(c.address);
        return addresses.size();
    }

    /** One status line and whether it is a problem. */
    String status() {
        if (!enabled) return "Phone access is off";
        if (bindError != null) return bindError;
        int phones = phones();
        if (phones > 0) return "Connected: " + phones + (phones == 1 ? " phone" : " phones");
        if (options.note() != null) return options.note();
        if (options.tailscale() && tailscaleHosts.isEmpty()) return "Tailscale isn't running on this PC";
        return "Waiting for your phone";
    }

    boolean statusIsProblem() {
        return enabled && (bindError != null || (phones() == 0 && options.note() == null && options.tailscale() && tailscaleHosts.isEmpty()));
    }

    private static String encode(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    // ── Main loop hooks (UI thread) ───────────────────────────────────────

    /** Detects new messages, activity and output and sends events and changed state; at most four times a second. */
    void tick() {
        if (!enabled) return;
        long now = System.nanoTime();
        if (ticked && now - nextTick < 0) return;
        ticked = true;
        nextTick = now + TICK_NANOS;
        observe();
        if (clients.isEmpty()) { lastState = null; return; }
        // Agents drift all the time: movement goes out as small position events, the full state only when something else changed.
        String structure = state(false);
        if (!structure.equals(lastState)) {
            lastState = structure;
            lastPositions = positions();
            broadcast("state", state(true));
        } else {
            String positions = positions();
            if (!positions.equals(lastPositions)) {
                lastPositions = positions;
                broadcast("positions", positions);
            }
        }
    }

    /** How long the main loop may sleep: a quarter second while a phone is connected, so ticks are not delayed. */
    double idleWait() { return enabled && !clients.isEmpty() ? .25 : 1; }

    /**
     * Another project opened (UI thread): its chats, activity and output are new lists, so every cursor starts over
     * without replaying them, and phones get a fresh state on the next tick (their project id changed, so they reload).
     */
    void projectChanged() {
        chatCursors.clear();
        epochs.clear();
        processSent.clear();
        baselined = false;
        lastState = null;
        lastPositions = null;
        changesFor = null;
        changesJson = null;
        cachedBranch = null;
        branchReadAt = 0;
        nextTick = 0;
    }

    /** Called by Overlays for every toast; a remote command keeps the most severe one it caused. */
    void toasted(String text, int kind) {
        if (capturing && (captured == null || kind >= captured.kind())) captured = new Toast(text, kind);
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    private void handle(HttpExchange ex) {
        boolean stream = false;
        try {
            String address = ex.getRemoteAddress().getAddress().getHostAddress();
            if (blocked(address)) { send(ex, 429, error("Too many failed attempts. Try again in a minute.")); return; }
            if (!authorized(ex)) {
                failed(address);
                send(ex, 401, error("This phone isn't paired with Pointbridge. Scan the code again."));
                return;
            }
            String method = ex.getRequestMethod(), path = ex.getRequestURI().getPath();
            Map<String, String> query = query(ex.getRequestURI().getRawQuery());
            if (path.equals("/v1/events")) {
                requireMethod(method, "GET");
                stream = true;
                events(ex, address);
                return;
            }
            if (path.startsWith("/v1/terminal/")) {
                if (!terminalEnabled) throw new HttpError(403, "Turn on Let the phone use terminals on this laptop in Pointbridge's Connect phone dialog");
                switch (path) {
                    case "/v1/terminal/stream" -> {
                        requireMethod(method, "GET");
                        stream = true;
                        terminalStream(ex, query.get("id"));
                    }
                    case "/v1/terminal/scrollback" -> {
                        requireMethod(method, "GET");
                        send(ex, 200, terminalScrollback(query));
                    }
                    case "/v1/terminal/open", "/v1/terminal/input", "/v1/terminal/resize", "/v1/terminal/close" -> {
                        requireMethod(method, "POST");
                        send(ex, 200, terminalCommand(path, body(ex, 4 * Terminals.MAX_INPUT + 16_000)));
                    }
                    default -> throw new HttpError(404, "Not found");
                }
                return;
            }
            if (path.startsWith("/v1/learn/")) {
                send(ex, 200, learn(method, path, query, address, ex));
                return;
            }
            if (path.startsWith("/v1/screen/")) {
                if (!screenEnabled) throw new HttpError(403, "Turn on Let the phone see and control this laptop in Pointbridge's Connect phone dialog");
                switch (path) {
                    case "/v1/screen/stream" -> {
                        requireMethod(method, "GET");
                        stream = true;
                        screenStream(ex, query);
                    }
                    case "/v1/screen/input" -> {
                        requireMethod(method, "POST");
                        screenInput(ex);
                    }
                    case "/v1/screen/stop" -> {
                        requireMethod(method, "POST");
                        ScreenShare s = screen;
                        if (s != null) s.stop();
                        send(ex, 200, new JsonOut().begin().key("ok").value(true).end().toString());
                    }
                    default -> throw new HttpError(404, "Not found");
                }
                return;
            }
            String body = switch (path) {
                case "/v1/hello", "/v1/state", "/v1/chat", "/v1/chat/process", "/v1/activity", "/v1/output", "/v1/files", "/v1/folders", "/v1/file", "/v1/diff", "/v1/changes", "/v1/build/output", "/v1/build/problems", "/v1/session/conversations" -> {
                    requireMethod(method, "GET");
                    yield read(path, query);
                }
                case "/v1/raw" -> {
                    requireMethod(method, "GET");
                    raw(ex, query.get("path"));
                    yield null;
                }
                case "/v1/attachment" -> {
                    requireMethod(method, "GET");
                    attachment(ex, query.get("id"));
                    yield null;
                }
                case "/v1/attachment/thumb" -> {
                    requireMethod(method, "GET");
                    thumbnail(ex, query);
                    yield null;
                }
                case "/v1/attachments" -> {
                    requireMethod(method, "POST");
                    yield upload(ex);
                }
                case "/v1/file/save", "/v1/file/create" -> {
                    requireMethod(method, "POST");
                    // Escaped JSON can be several times the file it carries.
                    Map<String, Object> request = body(ex, 4 * FileEdits.MAX_BYTES + 64_000);
                    yield path.equals("/v1/file/save") ? saveFile(request) : createFile(request);
                }
                case "/v1/chat/send" -> {
                    requireMethod(method, "POST");
                    // Escaped JSON can be several times the message it carries.
                    yield command(path, body(ex, 4 * MESSAGE_CHARS + 64_000));
                }
                case "/v1/complete" -> {
                    requireMethod(method, "POST");
                    yield complete(body(ex, 4 * COMPLETE_CHARS + 16_000));
                }
                case "/v1/complete/inline" -> {
                    requireMethod(method, "POST");
                    inlineComplete(ex, body(ex, 4 * COMPLETE_CHARS + 16_000));
                    yield null;
                }
                default -> {
                    if (!path.startsWith("/v1/") || method.equals("GET")) throw new HttpError(404, "Not found");
                    requireMethod(method, "POST");
                    yield command(path, body(ex));
                }
            };
            if (body != null) send(ex, 200, body);
        } catch (HttpError e) {
            trySend(ex, e.status, error(e.getMessage()));
        } catch (Exception e) {
            trySend(ex, 500, error("Pointbridge hit an error: " + e));
        } finally {
            if (!stream) ex.close();
        }
    }

    private static void requireMethod(String method, String expected) {
        if (!method.equals(expected)) throw new HttpError(405, "Use " + expected);
    }

    private boolean authorized(HttpExchange ex) {
        String header = ex.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return false;
        byte[] given = header.substring(7).strip().getBytes(StandardCharsets.UTF_8), expected = token.getBytes(StandardCharsets.UTF_8);
        return !token.isEmpty() && MessageDigest.isEqual(given, expected);
    }

    /** Ten failures within a minute block the address for a minute. {time of first failure, count, blocked until}. */
    private void failed(String address) {
        long now = System.currentTimeMillis();
        failures.compute(address, (k, v) -> {
            if (v == null || now - v[0] > 60_000) v = new long[]{now, 0, 0};
            if (++v[1] >= 10) v[2] = now + 60_000;
            return v;
        });
        if (failures.size() > 1000) failures.entrySet().removeIf(e -> now - e.getValue()[0] > 120_000 && e.getValue()[2] < now);
    }

    private boolean blocked(String address) {
        long[] v = failures.get(address);
        return v != null && v[2] > System.currentTimeMillis();
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            String value = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            out.put(key, value);
        }
        return out;
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException { return body(ex, MAX_BODY); }

    private static Map<String, Object> body(HttpExchange ex, int limit) throws IOException {
        byte[] bytes;
        try (InputStream in = ex.getRequestBody()) { bytes = in.readNBytes(limit + 1); }
        if (bytes.length > limit) throw new HttpError(413, "Request too large");
        String text = new String(bytes, StandardCharsets.UTF_8).strip();
        if (text.isEmpty()) return new HashMap<>();
        try {
            if (Json.parse(text) instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) map;
                return m;
            }
        } catch (IllegalArgumentException e) {
            throw new HttpError(400, "Malformed JSON: " + e.getMessage());
        }
        throw new HttpError(400, "Expected a JSON object");
    }

    private static void send(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = ex.getResponseBody()) { out.write(bytes); }
    }

    private static void trySend(HttpExchange ex, int status, String json) {
        try { send(ex, status, json); } catch (IOException ignored) { /* headers already sent or the phone went away */ }
    }

    private static String error(String message) {
        return new JsonOut().begin().key("ok").value(false).key("error").value(message).end().toString();
    }

    /** Runs {@code task} on the UI thread and waits for it. */
    private <T> T onUi(Callable<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        app.post(() -> {
            try { result.complete(task.call()); } catch (Throwable t) { result.completeExceptionally(t); }
        });
        try {
            return result.get(UI_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new HttpError(503, "Pointbridge didn't answer in time. Try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HttpError(503, "Interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new IllegalStateException(e.getCause());
        }
    }

    // ── Events ────────────────────────────────────────────────────────────

    private void events(HttpExchange ex, String address) throws IOException {
        Client client = new Client(address);
        try {
            // Registered on the UI thread together with the first state, so no event can slip in between.
            onUi(() -> {
                observe();
                String structure = state(false), state = state(true);
                if (!structure.equals(lastState)) broadcast("state", state); // phones already listening get the change too
                lastState = structure;
                lastPositions = positions();
                client.offer(frame("state", state));
                clients.add(client);
                return null;
            });
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            out.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            while (!client.closed && !closed) {
                String next;
                try {
                    next = client.queue.poll(15, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    break;
                }
                if (next == Client.CLOSE) break;
                out.write((next == null ? ": ping\n\n" : next).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException ignored) {
            // the phone disconnected
        } finally {
            client.closed = true;
            clients.remove(client);
            ex.close();
        }
    }

    private static String frame(String event, String data) { return "event: " + event + "\ndata: " + data + "\n\n"; }

    /** GET /v1/terminal/stream: the session's screen, then its changes, at most 30 times a second, until it closes. */
    private void terminalStream(HttpExchange ex, String id) {
        Terminals.Session session = app.terminals == null || id == null ? null : app.terminals.get(id);
        try {
            if (session == null) {
                trySend(ex, 404, error("No terminal " + id + " on the laptop"));
                return;
            }
            terminalStreams.add(ex);
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            out.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            Terminals.StreamView view = new Terminals.StreamView();
            long seen = -1, sentAt = 0;
            while (!closed && terminalEnabled && !session.closed()) {
                long now = session.awaitChange(seen, 15_000);
                if (closed || !terminalEnabled || session.closed()) break;
                if (now == seen) {
                    out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    continue;
                }
                // Let a burst of output finish: one frame per 33 ms at most.
                long wait = sentAt + 33 - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                seen = session.changes();
                String frames = view.frames(session);
                if (frames.isEmpty()) continue;
                out.write(frames.getBytes(StandardCharsets.UTF_8));
                out.flush();
                sentAt = System.currentTimeMillis();
            }
        } catch (IOException | InterruptedException ignored) {
            // the phone went away, or the switch went off
        } finally {
            terminalStreams.remove(ex);
            ex.close();
        }
    }

    /** GET /v1/terminal/scrollback: a page of scrollback lines, oldest first, ending before {@code before}. */
    private String terminalScrollback(Map<String, String> query) {
        Terminals.Session session = terminalSession(query.get("id"));
        int limit = 200;
        try { if (query.containsKey("limit")) limit = Integer.parseInt(query.get("limit")); } catch (NumberFormatException e) { throw new HttpError(400, "limit must be a number"); }
        limit = Math.max(1, Math.min(500, limit));
        StringBuilder b = new StringBuilder();
        synchronized (session.emu) {
            int total = session.emu.scrollbackSize(), before = total;
            try { if (query.containsKey("before")) before = Integer.parseInt(query.get("before")); } catch (NumberFormatException e) { throw new HttpError(400, "before must be a number"); }
            before = Math.max(0, Math.min(total, before));
            b.append("{\"total\":").append(total).append(",\"lines\":[");
            TerminalEmulator.Line[] lines = session.emu.scrollbackRange(Math.max(0, before - limit), before);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) b.append(',');
                Terminals.lineJson(b, lines[i]);
            }
        }
        return b.append("]}").toString();
    }

    private Terminals.Session terminalSession(String id) {
        if (id == null || id.isEmpty()) throw new HttpError(400, "id is required");
        Terminals.Session s = app.terminals == null ? null : app.terminals.get(id);
        if (s == null) throw new HttpError(404, "No terminal " + id + " on the laptop");
        return s;
    }

    /** The terminal commands (REMOTE.md, Terminal): open, input, resize and close. */
    private String terminalCommand(String path, Map<String, Object> body) {
        Terminals terminals = app.terminals;
        if (terminals == null) throw new HttpError(503, "Terminals aren't available");
        switch (path) {
            case "/v1/terminal/open" -> {
                int cols = Math.round(number(body, "cols")), rows = Math.round(number(body, "rows"));
                String cwdText = optionalText(body, "cwd", 4096), command = optionalText(body, "command", 4000);
                Path project = onUi(app::projectPath);
                Path cwd = project;
                if (cwdText != null && !cwdText.isBlank()) {
                    try {
                        Path asked = Path.of(cwdText.strip());
                        cwd = (asked.isAbsolute() ? asked : project.resolve(asked)).normalize();
                    } catch (InvalidPathException e) {
                        throw new HttpError(400, "cwd isn't a path");
                    }
                    String problem = terminalFolderProblem(cwd);
                    if (problem != null) return error(problem);
                }
                try {
                    Terminals.Session s = terminals.open(Terminals.PHONE, cols, rows, cwd, command == null || command.isBlank() ? null : command);
                    return new JsonOut().begin().key("ok").value(true).key("message").value((String) null).key("data").begin().key("id").value(s.id).end().end().toString();
                } catch (IOException e) {
                    return error("Couldn't start a terminal: " + e.getMessage());
                }
            }
            case "/v1/terminal/input" -> {
                Terminals.Session s = terminalSession(optionalText(body, "id", 64));
                String text = optionalText(body, "text", Terminals.MAX_INPUT), key = optionalText(body, "key", 20);
                if (text == null && key == null) throw new HttpError(400, "text or key is required");
                boolean ctrl = false, alt = false, shift = false;
                if (body.get("mods") != null) {
                    if (!(body.get("mods") instanceof List<?> mods)) throw new HttpError(400, "mods must list ctrl, alt or shift");
                    for (Object m : mods) {
                        switch (String.valueOf(m)) {
                            case "ctrl" -> ctrl = true;
                            case "alt" -> alt = true;
                            case "shift" -> shift = true;
                            default -> throw new HttpError(400, "mods must list ctrl, alt or shift");
                        }
                    }
                }
                if (!s.running()) return error("The shell in this terminal has exited");
                if (text != null) {
                    if (Boolean.TRUE.equals(body.get("paste"))) s.paste(Terminals.PHONE, text); else s.type(Terminals.PHONE, text);
                }
                if (key != null && !s.key(Terminals.PHONE, key, ctrl, alt, shift)) throw new HttpError(400, "Unknown key " + key);
                return new JsonOut().begin().key("ok").value(true).end().toString();
            }
            case "/v1/terminal/resize" -> {
                Terminals.Session s = terminalSession(optionalText(body, "id", 64));
                s.resize(Terminals.PHONE, Math.round(number(body, "cols")), Math.round(number(body, "rows")));
                return new JsonOut().begin().key("ok").value(true).end().toString();
            }
            case "/v1/terminal/close" -> {
                Terminals.Session s = terminalSession(optionalText(body, "id", 64));
                terminals.close(s.id);
                return new JsonOut().begin().key("ok").value(true).end().toString();
            }
            default -> throw new HttpError(404, "Not found");
        }
    }

    /** Why a terminal can't start in {@code folder} (REMOTE.md: a folder under the home folder), or null. */
    private String terminalFolderProblem(Path folder) {
        try {
            if (!Files.isDirectory(folder)) return "“" + folder + "” isn't a folder on the laptop.";
            Path real = folder.toRealPath(), home = app.projects.home().toRealPath();
            if (!real.startsWith(home)) return "Terminals open in folders under your home folder.";
            return null;
        } catch (IOException e) {
            return "Couldn't open “" + folder + "”: " + e.getMessage();
        }
    }

    /** GET /v1/screen/stream: the capture as raw H.264, one access unit per chunk, until the phone or the capture goes away. */
    private void screenStream(HttpExchange ex, Map<String, String> query) {
        ScreenShare share = screen();
        ScreenRelay.Viewer viewer = null;
        String phone = clientAddress(ex);
        learnPhoneName(phone);
        notices.begin(phone, false);
        try {
            ScreenShare.StreamParams params = ScreenShare.StreamParams.of(query.get("quality"), optionalInt(query, "max"), optionalInt(query, "fps"), optionalInt(query, "bitrate"));
            try {
                viewer = share.watch(params);
            } catch (ScreenShare.Unavailable e) {
                trySend(ex, 503, error(e.getMessage()));
                return;
            }
            ex.getResponseHeaders().set("Content-Type", "video/h264");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("X-Screen-Width", Integer.toString(share.width()));
            ex.getResponseHeaders().set("X-Screen-Height", Integer.toString(share.height()));
            // What this phone actually gets: another phone watching keeps the capture as it started it.
            ScreenShare.StreamParams got = share.params();
            ex.getResponseHeaders().set("X-Stream-Max", Integer.toString(got.max()));
            ex.getResponseHeaders().set("X-Stream-Fps", Integer.toString(got.fps()));
            ex.getResponseHeaders().set("X-Stream-Bitrate", Integer.toString(got.bitrate()));
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            while (!closed && screenEnabled && enabled) {
                byte[] unit = viewer.take(1000);
                if (unit == null) {
                    if (viewer.closed()) break;
                    continue;
                }
                out.write(unit);
                out.flush();
            }
        } catch (IOException ignored) {
            // the phone went away
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (viewer != null) share.leave(viewer);
            notices.end(phone);
            ex.close();
        }
    }

    private static Integer optionalInt(Map<String, String> query, String name) {
        try { return query.containsKey(name) ? Integer.valueOf(query.get(name).strip()) : null; } catch (NumberFormatException e) { return null; }
    }

    private static String clientAddress(HttpExchange ex) {
        InetSocketAddress remote = ex.getRemoteAddress();
        return remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
    }

    /** POST /v1/screen/input: newline-delimited events applied as they arrive; everything held is released at the end. */
    private void screenInput(HttpExchange ex) throws IOException {
        String phone = clientAddress(ex);
        learnPhoneName(phone);
        notices.begin(phone, true);
        try {
            screenInput(ex, phone);
        } finally {
            notices.end(phone);
        }
    }

    private void screenInput(HttpExchange ex, String phone) throws IOException {
        ScreenInput input;
        try {
            input = screen().input();
        } catch (ScreenShare.Unavailable e) {
            try (InputStream drain = ex.getRequestBody()) { drain.readNBytes(MAX_BODY); }
            throw new HttpError(503, e.getMessage());
        }
        int applied = 0, skipped = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(ex.getRequestBody(), StandardCharsets.UTF_8), 8192)) {
            String line;
            while (screenEnabled && enabled && !closed && (line = readLine(reader, 16_000)) != null) {
                if (line.isBlank()) continue;
                Map<String, Object> event = line.length() >= 16_000 ? null : Json.object(line);
                if (event != null && input.apply(event)) applied++; else skipped++;
            }
        } finally {
            input.release();
        }
        send(ex, 200, new JsonOut().begin().key("ok").value(true).key("applied").value(applied).key("skipped").value(skipped).end().toString());
    }

    /** A line of at most {@code max} characters (a longer one is cut there and the rest skipped); null at the end. */
    private static String readLine(BufferedReader reader, int max) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = reader.read()) != -1) {
            if (c == '\n') return b.toString();
            if (b.length() < max) b.append((char) c);
        }
        return b.isEmpty() ? null : b.toString();
    }

    private void broadcast(String event, String data) {
        if (clients.isEmpty()) return;
        String frame = frame(event, data);
        for (Client c : clients) c.offer(frame);
    }

    /** Advances every cursor; new messages, activity, output and run changes become events when a phone listens. */
    private void observe() {
        boolean emit = !clients.isEmpty();
        app.foldSoloThreads();
        Conversations conversations = app.conversations;
        if (!baselined) {
            baselined = true;
            conversations.threads.forEach((key, thread) -> chatCursors.computeIfAbsent(key, k -> new Cursor()).baseline(thread, thread.messages));
            activityCursor.baseline(app.activity, app.activity);
            logCursor.baseline(app.log, app.log);
            for (AgentProcess.Run run : app.processes.all()) processSent.put(run.id, run.rev);
            buildSeqSeen = app.builds.lines().isEmpty() ? -1 : app.builds.lines().getLast().seq();
            buildsSeen = app.builds.finishedCount();
            asksSeen = app.askEndedTotal;
            lastBusy = app.busy;
            if (lastBusy) runStartedAt = runStartMillis();
            return;
        }
        chatCursors.keySet().retainAll(conversations.threads.keySet());
        for (var entry : conversations.threads.entrySet()) {
            var thread = entry.getValue();
            Cursor cursor = chatCursors.computeIfAbsent(entry.getKey(), k -> new Cursor());
            if (cursor.owner != null && cursor.owner != thread) {
                // The thread was rebuilt (a one-agent team's group chat folded in): renumber it and bump its epoch so phones reload it.
                cursor.baseline(thread, thread.messages);
                epochs.merge(entry.getKey(), 1, Integer::sum);
                continue;
            }
            int first = cursor.advance(thread, thread.messages);
            if (emit && first < thread.messages.size()) {
                JsonOut out = new JsonOut().begin().key("key").value(entry.getKey()).key("messages").beginArray();
                for (int i = first; i < thread.messages.size(); i++) message(out, thread.messages.get(i), cursor.seq(thread.messages, i));
                broadcast("messages", out.endArray().end().toString());
            }
        }
        observeProcesses(emit);
        int first = activityCursor.advance(app.activity, app.activity);
        if (emit && first < app.activity.size()) {
            JsonOut out = new JsonOut().begin().key("rows").beginArray();
            for (int i = first; i < app.activity.size(); i++) activity(out, app.activity.get(i), activityCursor.seq(app.activity, i));
            broadcast("activity", out.endArray().end().toString());
        }
        first = logCursor.advance(app.log, app.log);
        for (int start = first; emit && start < app.log.size(); start += OUTPUT_LIMIT) {
            JsonOut out = new JsonOut().begin().key("lines").beginArray();
            for (int i = start; i < Math.min(app.log.size(), start + OUTPUT_LIMIT); i++) output(out, app.log.get(i), logCursor.seq(app.log, i));
            broadcast("output", out.endArray().end().toString());
        }
        observeBuild(emit);
        if (app.askEndedTotal != asksSeen) {
            long fresh = Math.min(app.askEndedTotal - asksSeen, app.askEnded.size());
            asksSeen = app.askEndedTotal;
            for (int i = (int) (app.askEnded.size() - fresh); emit && i < app.askEnded.size(); i++) {
                RunnerHost.Ask ask = app.askEnded.get(i);
                broadcast("ask", new JsonOut().begin().key("id").value(ask.id()).key("state").value(ask.state()).key("from").value(ask.from())
                        .key("fromBubble").value(ask.fromBubble()).key("to").value(ask.to()).key("toBubble").value(ask.toBubble()).key("by").value(ask.by())
                        .key("kind").value(ask.kind()).key("answer").value(ask.answer() == null ? null : CliAgent.clip(ask.answer(), 300))
                        .key("endedAt").value(ask.endedAt()).end().toString());
            }
        }
        if (app.busy != lastBusy) {
            lastBusy = app.busy;
            if (lastBusy) runStartedAt = runStartMillis(); else runEndedAt = System.currentTimeMillis();
            if (emit) broadcast("run", new JsonOut().begin().key("busy").value(lastBusy).key("status").value(app.status)
                    .key("startedAt").value(runStartedAt).key("endedAt").value(lastBusy ? 0 : runEndedAt).end().toString());
        }
    }

    /** Agent turns that changed since the last tick become process events: the summary and the steps that changed. */
    private void observeProcesses(boolean emit) {
        Set<String> seen = new HashSet<>();
        for (AgentProcess.Run run : app.processes.all()) {
            seen.add(run.id);
            Integer sent = processSent.get(run.id);
            if (sent != null && sent == run.rev) continue;
            int from = sent == null ? -1 : sent;
            processSent.put(run.id, run.rev);
            if (!emit) continue;
            List<AgentProcess.Step> changed = new ArrayList<>();
            if (run.steps != null) for (AgentProcess.Step step : run.steps) if (step.rev > from) changed.add(step);
            int start = 0;
            do {
                StringBuilder b = new StringBuilder("{\"key\":").append(Conversations.quote(app.chatKey(run.key))).append(",\"process\":");
                run.summary(b);
                b.append(",\"steps\":[");
                for (int i = start; i < Math.min(changed.size(), start + PROCESS_STEPS_PER_EVENT); i++) {
                    if (i > start) b.append(',');
                    AgentProcess.Run.step(b, changed.get(i));
                }
                broadcast("process", b.append("]}").toString());
                start += PROCESS_STEPS_PER_EVENT;
            } while (start < changed.size());
        }
        processSent.keySet().retainAll(seen);
    }

    private long runStartMillis() {
        if (app.ui == null) return System.currentTimeMillis();
        return System.currentTimeMillis() - Math.max(0, Math.round((app.ui.time - app.runStarted) * 1000));
    }

    // ── Reads ─────────────────────────────────────────────────────────────

    private String read(String path, Map<String, String> query) throws IOException {
        return switch (path) {
            case "/v1/hello" -> onUi(() -> new JsonOut().begin().key("protocol").value(PROTOCOL).key("instance").value(instance)
                    .key("name").value(hostname).key("project").value(projectName()).key("path").value(app.repo).end().toString());
            case "/v1/state" -> onUi(() -> { observe(); return state(true); });
            case "/v1/changes" -> onUi(() -> {
                JsonOut out = new JsonOut();
                changes(out, GitChanges.MAX_CHANGES);
                return out.toString();
            });
            case "/v1/chat" -> chat(query);
            case "/v1/chat/process" -> process(query);
            case "/v1/activity" -> activityRows(query);
            case "/v1/output" -> outputLines(query);
            case "/v1/files" -> files(query.get("path"));
            case "/v1/folders" -> folders(query.get("path"));
            case "/v1/file" -> file(query.get("path"));
            case "/v1/diff" -> diff(query.get("path"));
            case "/v1/build/output" -> buildOutput(query);
            case "/v1/session/conversations" -> claudeConversations(query);
            case "/v1/build/problems" -> onUi(() -> {
                JsonOut out = new JsonOut().begin().key("problems").beginArray();
                for (Builds.Problem p : app.builds.problems())
                    out.begin().key("severity").value(p.severity()).key("path").value(p.path()).key("line").value(p.line()).key("col").value(p.col()).key("message").value(p.message()).end();
                return out.endArray().end().toString();
            });
            default -> throw new HttpError(404, "Not found");
        };
    }

    private String projectName() {
        Path p = Path.of(app.repo).getFileName();
        return p == null ? app.repo : p.toString();
    }

    private static int intParam(Map<String, String> query, String name, int fallback, int max) {
        String v = query.get(name);
        if (v == null || v.isEmpty()) return fallback;
        try {
            return Math.max(1, Math.min(max, Integer.parseInt(v)));
        } catch (NumberFormatException e) {
            throw new HttpError(400, name + " must be a number");
        }
    }

    private String chat(Map<String, String> query) {
        String key = query.get("key");
        if (key == null || !key.contains(":")) throw new HttpError(400, "key is required");
        int limit = intParam(query, "limit", CHAT_LIMIT, CHAT_MAX);
        Long before = null;
        if (query.get("before") != null && !query.get("before").isEmpty()) {
            try { before = Long.parseLong(query.get("before")); } catch (NumberFormatException e) { throw new HttpError(400, "before must be a number"); }
        }
        Long end = before;
        return onUi(() -> {
            observe();
            String resolved = app.chatKey(key); // a one-agent team's group key reads its agent's chat
            JsonOut out = new JsonOut().begin().key("key").value(resolved).key("epoch").value(epochs.getOrDefault(resolved, 0)).key("messages").beginArray();
            var thread = app.conversations.threads.get(resolved);
            boolean more = false;
            if (thread != null) {
                Cursor cursor = chatCursors.get(resolved);
                List<Conversations.Message> messages = thread.messages;
                int n = messages.size();
                long base = cursor == null ? 0 : cursor.seq(messages, 0);
                int stop = end == null ? n : (int) Math.max(0, Math.min(n, end - base));
                int startAt = Math.max(0, stop - limit);
                for (int i = startAt; i < stop; i++) message(out, messages.get(i), base + i);
                more = startAt > 0;
            }
            return out.endArray().key("hasMore").value(more).end().toString();
        });
    }

    private String activityRows(Map<String, String> query) {
        int limit = intParam(query, "limit", ACTIVITY_LIMIT, 3000);
        String agent = query.get("agent");
        return onUi(() -> {
            observe();
            List<GpuWorkspace.Activity> rows = app.activity;
            List<Integer> picked = new ArrayList<>();
            for (int i = rows.size() - 1; i >= 0 && picked.size() < limit; i--)
                if (agent == null || agent.equals(rows.get(i).agentId())) picked.add(i);
            JsonOut out = new JsonOut().begin().key("rows").beginArray();
            for (int j = picked.size() - 1; j >= 0; j--) activity(out, rows.get(picked.get(j)), activityCursor.seq(rows, picked.get(j)));
            return out.endArray().end().toString();
        });
    }

    private String outputLines(Map<String, String> query) {
        int limit = intParam(query, "limit", OUTPUT_LIMIT, 5000);
        String agent = query.get("agent");
        return onUi(() -> {
            observe();
            List<GpuWorkspace.LogLine> lines = app.log;
            List<Integer> picked = new ArrayList<>();
            for (int i = lines.size() - 1; i >= 0 && picked.size() < limit; i--)
                if (agent == null || agent.equals(lines.get(i).agentId())) picked.add(i);
            JsonOut out = new JsonOut().begin().key("lines").beginArray();
            for (int j = picked.size() - 1; j >= 0; j--) output(out, lines.get(picked.get(j)), logCursor.seq(lines, picked.get(j)));
            return out.endArray().end().toString();
        });
    }

    private void message(JsonOut out, Conversations.Message m, long seq) {
        out.begin().key("seq").value(seq).key("author").value(m.author()).key("authorName").value(authorName(m.author()))
                .key("kind").value(m.kind().name()).key("at").value(m.at()).key("text").value(m.text());
        if (!m.attachments().isEmpty()) out.key("attachments").raw(Conversations.attachmentsJson(m.attachments()));
        if (!m.processes().isEmpty()) out.key("processes").raw(Conversations.processesJson(m.processes()));
        out.end();
    }

    /** GET /v1/chat/process: one agent turn with its steps (read from disk for saved turns). */
    private String process(Map<String, String> query) {
        String id = query.get("id"), key = query.get("key");
        if (id == null || id.isBlank()) throw new HttpError(400, "id is required");
        return onUi(() -> {
            String resolved = key == null || key.isBlank() ? null : app.chatKey(key);
            AgentProcess.Run run = app.processes.get(id);
            String thread = resolved;
            if (run == null) {
                for (var entry : app.conversations.threads.entrySet()) {
                    if (resolved != null && !resolved.equals(entry.getKey())) continue;
                    for (Conversations.Message m : entry.getValue().messages)
                        for (AgentProcess.Run r : m.processes()) if (r.id.equals(id)) { run = r; thread = entry.getKey(); }
                }
            }
            if (run == null) throw new HttpError(404, "No such agent turn");
            if (thread == null) thread = app.chatKey(run.key);
            boolean kept = app.loadProcessSteps(thread, run);
            StringBuilder b = new StringBuilder("{\"key\":").append(Conversations.quote(thread)).append(",\"process\":");
            run.summary(b);
            b.append(",\"steps\":[");
            if (kept && run.steps != null) for (int i = 0; i < run.steps.size(); i++) {
                if (i > 0) b.append(',');
                AgentProcess.Run.step(b, run.steps.get(i));
            }
            return b.append("]}").toString();
        });
    }

    private static void activity(JsonOut out, GpuWorkspace.Activity a, long seq) {
        out.begin().key("seq").value(seq).key("agent").value(a.agentId()).key("kind").value(a.kind()).key("detail").value(a.detail())
                .key("path").value(a.path()).key("at").value(a.at()).end();
    }

    private static void output(JsonOut out, GpuWorkspace.LogLine line, long seq) {
        String text = line.text().length() > OUTPUT_LINE ? line.text().substring(0, OUTPUT_LINE) : line.text();
        out.begin().key("seq").value(seq).key("agent").value(line.agentId()).key("text").value(text).end();
    }

    private String authorName(String author) {
        if (author.equals("user")) return "You";
        if (author.equals("system")) return "Pointbridge";
        if (author.startsWith("bubble:")) {
            var b = app.layout.byId(author.substring(7));
            return b == null ? "Another bubble" : b.name;
        }
        Team.Agent a = app.agent(author);
        return a == null ? "Removed agent" : a.name();
    }

    // ── State snapshot ────────────────────────────────────────────────────

    /** Agent and bubble positions: {"agents":{"id":[x,y]},"bubbles":{"id":[x,y]}}. UI thread. */
    String positions() {
        BubbleLayout layout = app.layout;
        JsonOut out = new JsonOut().begin().key("agents").begin();
        for (Team.Agent a : app.agents) {
            Point2D.Float p = layout.positions.get(a.id());
            if (p != null) out.key(a.id()).beginArray().value(half(p.x)).value(half(p.y)).endArray();
        }
        out.end().key("bubbles").begin();
        for (BubbleLayout.Bubble b : layout.bubbles) {
            Point2D.Float anchor = layout.anchor(b);
            out.key(b.id).beginArray().value(half(anchor.x)).value(half(anchor.y)).endArray();
        }
        return out.end().end().toString();
    }

    /** The snapshot's {@code terminals} object: the switch, and the sessions while it's on. */
    private void terminalState(JsonOut out) {
        out.key("terminals").begin().key("enabled").value(terminalEnabled).key("sessions").beginArray();
        if (terminalEnabled && app.terminals != null) {
            for (Terminals.Session s : app.terminals.sessions()) {
                out.begin().key("id").value(s.id).key("title").value(s.title()).key("cwd").value(s.cwd())
                        .key("cols").value(s.cols()).key("rows").value(s.rows()).key("running").value(s.running());
                Integer exit = s.running() ? null : s.exit();
                if (exit == null) out.key("exit").value((String) null); else out.key("exit").value((long) exit);
                out.key("created").value(s.created).end();
            }
        }
        out.endArray().end();
    }

    /** The snapshot's {@code screen} object. */
    private void screenState(JsonOut out) {
        ScreenShare s = screenEnabled ? screen() : screen;
        boolean on = screenEnabled && s != null;
        String reason = !screenEnabled ? "Screen sharing is off on the laptop" : s.reason();
        out.key("screen").begin().key("enabled").value(screenEnabled).key("ready").value(on && s.ready())
                .key("live").value(on && s.live()).key("viewers").value(on ? s.viewers() : 0).key("control").value(on && s.control())
                .key("width").value(s == null ? 0 : s.width()).key("height").value(s == null ? 0 : s.height())
                .key("pointerSpeed").value(pointerSpeed.id).key("reason").value(reason).end();
    }

    /** The snapshot REMOTE.md describes; without {@code positions} the x/y fields are left out (for change detection). UI thread. */
    String state(boolean positions) {
        BubbleLayout layout = app.layout;
        JsonOut out = new JsonOut().begin();
        out.key("instance").value(instance);
        out.key("project").begin().key("id").value(ProjectStore.id(app.projectPath())).key("name").value(projectName()).key("path").value(app.repo).key("branch").value(branch()).end();
        out.key("projects").beginArray();
        for (Projects.Entry e : app.projects.entries(app.projectPath()))
            out.begin().key("id").value(e.id()).key("path").value(e.path().toString()).key("name").value(e.name())
                    .key("current").value(e.path().equals(app.projectPath())).key("opened").value(e.opened()).key("tool").value(e.tool()).end();
        out.endArray();
        out.key("run").begin().key("busy").value(app.busy).key("status").value(app.status)
                .key("startedAt").value(app.busy ? runStartedAt : 0).key("isolated").value(app.runIsolated).key("jobs").beginArray();
        if (app.execution != null) for (Execution.JobInfo j : app.execution.jobs()) {
            out.begin().key("id").value(j.id()).key("key").value(app.chatKey(j.key())).key("title").value(j.title()).key("team").value(j.team()).key("startedAt").value(j.startedAt()).key("working").beginArray();
            for (String a : j.working()) out.value(a);
            out.endArray().key("queued").beginArray();
            for (String a : j.queued()) out.value(a);
            out.endArray().end();
        }
        out.endArray().end();
        out.key("settings").begin().key("theme").value(Palette.current().id()).key("backdrop").value(backdropName(app.backdrop))
                .key("sounds").value(soundsName(app.sounds)).key("reducedMotion").value(app.reducedMotion)
                .key("isolateRuns").value(app.isolateRuns).key("discussionRounds").value(app.discussionRounds).key("budget").value(app.budgetMode)
                .key("nativeDefault").value(app.nativeDefault)
                .key("effortFromDifficulty").value(app.effortFromDifficulty)
                .key("processView").value(GpuWorkspace.processViewName(app.processView))
                .key("sessionChrome").value(app.sessionChrome).key("sessionView").value(app.sessionView).end();

        // Agent turns running now (their steps come from /v1/chat/process and process events).
        out.key("processes").beginArray();
        for (AgentProcess.Run run : app.processes.all()) {
            if (!run.running()) continue;
            out.begin().key("id").value(run.id).key("key").value(app.chatKey(run.key)).key("agent").value(run.agent).key("purpose").value(run.purpose)
                    .key("label").value(run.label).key("startedAt").value(run.startedAt).end();
        }
        out.endArray();

        // Questions agents are asking each other right now (REMOTE.md, Asking for help).
        out.key("asks").beginArray();
        for (RunnerHost.Ask ask : app.asks.values()) {
            out.begin().key("id").value(ask.id()).key("from").value(ask.from()).key("fromBubble").value(ask.fromBubble()).key("to").value(ask.to())
                    .key("toBubble").value(ask.toBubble()).key("by").value(ask.by()).key("question").value(CliAgent.clip(ask.question(), 300))
                    .key("state").value(ask.state()).key("startedAt").value(ask.startedAt()).key("process").value(ask.process())
                    .key("kind").value(ask.kind()).key("header").value(ask.header()).key("multi").value(ask.multi())
                    .key("detail").value(ask.detail()).key("deadlineAt").value(ask.deadlineAt())
                    .key("answer").value(ask.answer() == null ? null : CliAgent.clip(ask.answer(), 300)).key("options").beginArray();
            for (RunnerHost.Ask.Option option : ask.options())
                out.begin().key("label").value(option.label()).key("description").value(option.description()).end();
            out.endArray().end();
        }
        out.endArray();

        // How much of the plan's windows is used, when a CLI has said (REMOTE.md, Limits). Left out until one has, and a
        // window the CLI didn't report is left out of the object too: "0% used" is the most reassuring possible wrong answer.
        if (app.limitFivePct >= 0 || app.limitSevenPct >= 0) {
            out.key("limits").begin();
            if (app.limitFivePct >= 0) out.key("fiveHourPct").value(app.limitFivePct);
            if (app.limitSevenPct >= 0) out.key("sevenDayPct").value(app.limitSevenPct);
            out.key("resetsAt").value(app.limitResetsAt).end();
        }

        // What this desktop can do that an older one couldn't, so a phone can tell the versions apart (REMOTE.md, Capabilities).
        out.key("caps").beginArray();
        for (String cap : CAPS) out.value(cap);
        out.endArray();

        out.key("providers").raw(providers());
        screenState(out);
        terminalState(out);

        // Claude mode: the project is a list of Claude Code sessions instead of a team (REMOTE.md, Claude mode).
        out.key("mode").value(app.claudeMode() ? "claude" : "team");
        out.key("sessions").beginArray();
        for (ClaudeSessions.Session session : app.sessions()) {
            // A session is a terminal running its command: the phone opens that terminal, it doesn't send it messages.
            Terminals.Session shell = app.sessionTerminal(session.id(), false);
            out.begin().key("id").value(session.id()).key("name").value(session.name())
                    .key("dir").value(session.dir()).key("folder").value(session.folder(app.projectPath()).toString())
                    .key("command").value(session.command()).key("permission").value(session.permission())
                    .key("terminal").value(shell == null ? null : shell.id).key("running").value(shell != null && shell.running())
                    .key("model").value(session.model()).key("effort").value(session.effort()).key("args").value(session.args())
                    .key("createdAt").value(session.created()).key("cli").value(app.cliSessionOf(session.id()))
                    .key("status").value(app.statuses.get(session.id())).key("doing").value(app.doing.get(session.id())).end();
        }
        out.endArray();
        // Closed sessions are kept, not deleted: the phone lists them and can reopen or delete one (REMOTE.md, Claude mode).
        out.key("closedSessions").beginArray();
        for (ClaudeSessions.Closed was : app.closedSessions()) {
            ClaudeSessions.Session session = was.session();
            out.begin().key("id").value(session.id()).key("name").value(session.name())
                    .key("dir").value(session.dir()).key("folder").value(session.folder(app.projectPath()).toString())
                    .key("command").value(session.command()).key("permission").value(session.permission())
                    .key("model").value(session.model()).key("effort").value(session.effort()).key("args").value(session.args())
                    .key("createdAt").value(session.created()).key("closedAt").value(was.closedAt())
                    .key("cli").value(app.cliSessionOf(session.id())).end();
        }
        out.endArray();

        BubbleLayout.Bubble root = layout.root();
        out.key("team").begin().key("rootId").value(root == null ? null : root.id).key("unsaved").value(app.unsaved);
        out.key("agents").beginArray();
        for (Team.Agent a : app.agents) {
            Point2D.Float p = layout.positions.get(a.id());
            String icon = Icons.provider(a.provider(), a.model());
            out.begin().key("id").value(a.id()).key("name").value(a.name()).key("provider").value(a.provider()).key("model").value(a.model())
                    .key("role").value(a.role()).key("parent").value(a.parent()).key("effort").value(a.effort()).key("args").value(a.args()).key("routes").value(a.routes())
                    .key("native").value(a.nativeMode())
                    .key("warning").value(Providers.effortWarning(a.provider(), a.model(), a.effort(), a.args()))
                    .key("icon").value(icon.substring(icon.indexOf('/') + 1))
                    .key("status").value(app.statuses.get(a.id())).key("doing").value(app.doing.get(a.id()));
            if (positions) out.key("x").value(p == null ? Float.NaN : half(p.x)).key("y").value(p == null ? Float.NaN : half(p.y));
            // What a native session loaded, once it has run a turn: its commands feed the phone's / menu.
            AgentBackend.Harness h = a.nativeClaude() ? app.execution.harness(a.id()) : null;
            if (h != null) {
                out.key("session").begin().key("id").value(h.sessionId()).key("model").value(h.model())
                        .key("permissionMode").value(h.permissionMode()).key("outputStyle").value(h.outputStyle())
                        .key("memory").value(h.memoryDir() != null && !h.memoryDir().isBlank());
                out.key("commands").beginArray();
                for (AgentBackend.Command c : h.commands()) out.begin().key("name").value(c.name()).key("description").value(c.description()).key("hint").value(c.hint()).end();
                out.endArray();
                out.key("skills").beginArray();
                for (String skill : h.skills()) out.value(skill);
                out.endArray();
                out.key("mcp").beginArray();
                for (String server : h.mcpServers()) out.value(server);
                out.endArray();
                out.end();
            }
            out.end();
        }
        out.endArray().key("bubbles").beginArray();
        for (BubbleLayout.Bubble b : layout.bubbles) {
            Point2D.Float anchor = layout.anchor(b);
            out.begin().key("id").value(b.id).key("name").value(b.name).key("parent").value(b.parent()).key("parents").beginArray();
            for (String id : b.parents) out.value(id);
            out.endArray().key("talk").beginArray();
            for (String id : b.parents) if (b.talk.contains(id)) out.value(id);
            out.endArray().key("lead").value(layout.lead(b));
            out.key("members").beginArray();
            for (String m : b.members) out.value(m);
            out.endArray();
            if (positions) out.key("x").value(half(anchor.x)).key("y").value(half(anchor.y));
            out.end();
        }
        out.endArray().key("peers").beginArray();
        for (String pair : layout.peers) {
            int bar = pair.indexOf('|');
            if (bar > 0) out.beginArray().value(pair.substring(0, bar)).value(pair.substring(bar + 1)).endArray();
        }
        out.endArray().end();

        out.key("chats").beginArray();
        for (BubbleLayout.Bubble b : chatOrder()) {
            if (b.members.size() > 1) chatRow(out, Conversations.bubbleKey(b.id), b, null); // a team of one has no group chat
            for (String id : b.members) {
                Team.Agent a = app.agent(id);
                if (a != null) chatRow(out, Conversations.agentKey(id), b, a);
            }
        }
        out.endArray();

        out.key("build").raw(buildJson());
        out.key("templates").raw(templatesJson());
        out.key("changes");
        GitChanges.Snapshot snap = app.live == null ? null : app.live.changes();
        boolean applyable = snap != null && app.runIsolated && app.runDir != null && !app.busy && snap.ready() && !snap.changes().isEmpty();
        if (snap != changesFor || applyable != changesApplyable || changesJson == null) {
            JsonOut section = new JsonOut();
            changes(section, SNAPSHOT_FILES);
            changesFor = snap;
            changesApplyable = applyable;
            changesJson = section.toString();
        }
        out.raw(changesJson);
        return out.end().toString();
    }

    /** The changes object (or null) with at most {@code maxFiles} files. */
    private void changes(JsonOut out, int maxFiles) {
        GitChanges.Snapshot snap = app.live == null ? null : app.live.changes();
        if (snap == null) { out.value((String) null); return; }
        boolean applyable = app.runIsolated && app.runDir != null && !app.busy && snap.ready() && !snap.changes().isEmpty();
        List<GitChanges.Change> files = snap.changes();
        out.begin().key("state").value(snap.state().name()).key("folder").value(snap.folder() == null ? null : snap.folder().toString())
                .key("branch").value(snap.branch()).key("adds").value(snap.adds()).key("dels").value(snap.dels())
                .key("count").value(files.size()).key("truncated").value(snap.truncated() || files.size() > maxFiles).key("message").value(snap.message())
                .key("applyable").value(applyable).key("files").beginArray();
        for (int i = 0; i < Math.min(files.size(), maxFiles); i++) {
            GitChanges.Change c = files.get(i);
            out.begin().key("code").value(c.code()).key("badge").value(c.badge()).key("path").value(c.path()).key("from").value(c.from())
                    .key("adds").value(c.adds()).key("dels").value(c.dels()).key("binary").value(c.binary()).end();
        }
        out.endArray().end();
    }

    private static float half(float v) { return Math.round(v * 2) / 2f; }

    /** The providers array, serialized again only when opencode's reported models change (they arrive after launch). */
    private record ProvidersCache(List<Providers.Choice> opencode, String json) {}
    private static volatile ProvidersCache providersCache;

    /** Every CLI with its model presets and effort levels. */
    static String providers() {
        Providers.Provider opencode = Providers.byId("opencode");
        List<Providers.Choice> models = opencode == null ? List.of() : opencode.models();
        ProvidersCache cached = providersCache;
        if (cached == null || !cached.opencode().equals(models)) providersCache = cached = new ProvidersCache(models, providersJson());
        return cached.json();
    }

    private static String providersJson() {
        JsonOut out = new JsonOut().beginArray();
        for (Providers.Provider p : Providers.ALL) {
            out.begin().key("id").value(p.id()).key("label").value(p.label()).key("icon").value(p.icon()).key("modelHint").value(p.modelHint()).key("models").beginArray();
            for (Providers.Choice c : p.models()) out.begin().key("label").value(c.label()).key("value").value(c.value()).end();
            out.endArray().key("efforts").beginArray();
            for (Providers.Choice c : p.efforts()) out.begin().key("label").value(c.label()).key("value").value(c.value()).end();
            out.endArray().end();
        }
        return out.endArray().toString();
    }

    private String branch() {
        long now = System.currentTimeMillis();
        if (now - branchReadAt > 5000) {
            branchReadAt = now;
            cachedBranch = ProjectPanel.readBranch(Path.of(app.repo));
        }
        return cachedBranch;
    }

    /** Bubbles from the main bubble down, depth first, as the chat list orders them. */
    private List<BubbleLayout.Bubble> chatOrder() {
        BubbleLayout layout = app.layout;
        List<BubbleLayout.Bubble> order = new ArrayList<>();
        Set<BubbleLayout.Bubble> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var root = layout.root();
        if (root != null) walk(root, order, seen);
        for (var b : layout.bubbles) if (layout.parentOf(b) == null) walk(b, order, seen);
        for (var b : layout.bubbles) walk(b, order, seen);
        return order;
    }

    private void walk(BubbleLayout.Bubble b, List<BubbleLayout.Bubble> order, Set<BubbleLayout.Bubble> seen) {
        if (!seen.add(b)) return;
        order.add(b);
        for (var child : app.layout.children(b)) walk(child, order, seen);
    }

    private void chatRow(JsonOut out, String key, BubbleLayout.Bubble bubble, Team.Agent agent) {
        var thread = app.conversations.threads.get(key);
        List<Conversations.Message> messages = thread == null ? List.of() : thread.messages;
        Cursor cursor = chatCursors.get(key);
        out.begin().key("key").value(key).key("title").value(agent == null ? bubble.name : agent.name()).key("group").value(agent == null)
                .key("bubble").value(bubble.id).key("agent").value(agent == null ? null : agent.id())
                .key("count").value(messages.size()).key("lastSeq").value(messages.isEmpty() || cursor == null ? -1 : cursor.seq(messages, messages.size() - 1))
                .key("epoch").value(epochs.getOrDefault(key, 0));
        BubbleLayout.Bubble team = agent == null ? null : app.teamOfChat(key);
        out.key("team").value(team == null ? null : team.id);
        boolean working = false;
        out.key("typing").beginArray();
        if (thread != null) for (String id : thread.typing) {
            out.value(id);
            if ("Working".equals(app.statuses.get(id))) working = true;
        }
        out.endArray().key("working").value(working).key("last");
        if (messages.isEmpty()) out.value((String) null);
        else {
            Conversations.Message m = messages.getLast();
            String text = m.text().length() > LAST_TEXT ? m.text().substring(0, LAST_TEXT) : m.text();
            out.begin().key("seq").value(cursor == null ? messages.size() - 1 : cursor.seq(messages, messages.size() - 1)).key("author").value(m.author())
                    .key("authorName").value(authorName(m.author())).key("kind").value(m.kind().name()).key("at").value(m.at()).key("text").value(text);
            if (!m.attachments().isEmpty()) out.key("attachments").raw(Conversations.attachmentsJson(m.attachments()));
            out.end();
        }
        out.end();
    }

    static String backdropName(int backdrop) {
        return switch (backdrop) {
            case LiquidGlass.BACKDROP_SMOKE -> "smoke";
            case LiquidGlass.BACKDROP_GRAIN -> "grain";
            case LiquidGlass.BACKDROP_CONTOURS -> "contours";
            case LiquidGlass.BACKDROP_PLAIN -> "plain";
            default -> "gravity";
        };
    }

    static int backdropValue(String name) {
        return switch (name) {
            case "gravity" -> LiquidGlass.BACKDROP_GRAVITY;
            case "smoke" -> LiquidGlass.BACKDROP_SMOKE;
            case "grain" -> LiquidGlass.BACKDROP_GRAIN;
            case "contours" -> LiquidGlass.BACKDROP_CONTOURS;
            case "plain" -> LiquidGlass.BACKDROP_PLAIN;
            default -> -1;
        };
    }

    static String soundsName(int level) { return level == Sounds.OFF ? "off" : level == Sounds.QUIET ? "quiet" : "normal"; }

    static int soundsValue(String name) {
        return switch (name) {
            case "off" -> Sounds.OFF;
            case "quiet" -> Sounds.QUIET;
            case "normal" -> Sounds.NORMAL;
            default -> -1;
        };
    }

    // ── Files ─────────────────────────────────────────────────────────────

    /**
     * Resolves a project-relative path. Absolute paths, {@code ..}, hidden segments (so .git and .pointbridge, where
     * the token lives, stay out of reach) and anything whose real path leaves the project are refused.
     */
    static Path resolveInside(Path root, String relative) throws IOException {
        Path realRoot = root.toRealPath();
        if (relative == null || relative.isEmpty() || relative.equals(".") || relative.equals("/")) return realRoot;
        if (relative.startsWith("/") || relative.indexOf('\\') >= 0 || relative.indexOf('\0') >= 0) throw new HttpError(403, "That path is outside the project");
        for (String segment : relative.split("/")) {
            if (segment.startsWith(".")) throw new HttpError(403, "That path is outside the project");
        }
        Path target;
        try {
            target = realRoot.resolve(relative).normalize();
        } catch (InvalidPathException e) {
            throw new HttpError(400, "Invalid path");
        }
        if (!target.startsWith(realRoot)) throw new HttpError(403, "That path is outside the project");
        if (!Files.exists(target)) throw new HttpError(404, "No such file or folder");
        Path real = target.toRealPath();
        if (!real.startsWith(realRoot)) throw new HttpError(403, "That path is outside the project");
        return real;
    }

    /** Whether a symlink resolves inside the project (links that leave it are not listed). */
    private static boolean insideReal(Path realRoot, Path link) {
        try {
            return link.toRealPath().startsWith(realRoot);
        } catch (IOException e) {
            return false;
        }
    }

    private Path projectRoot() { return onUi(() -> Path.of(app.repo)); }

    /**
     * The conversations Claude Code already has for a session's folder (REMOTE.md, Claude mode), newest first, so the
     * phone can offer "continue an existing one". Read-only: it reads the CLI's own store and never writes there. The
     * store is read on this request's thread, not the UI's, because a long conversation is a big file.
     */
    private String claudeConversations(Map<String, String> query) {
        String id = query.getOrDefault("id", "");
        Object[] about = onUi(() -> new Object[]{app.sessionFolder(id), app.cliSessionOf(id), app.claudeStoreRoot});
        if (about[0] == null) throw new HttpError(404, "There's no such session.");
        Path folder = (Path) about[0], root = (Path) about[2];
        String current = (String) about[1];
        JsonOut out = new JsonOut().begin().key("id").value(id).key("folder").value(folder.toString()).key("cli").value(current)
                .key("store").value(ClaudeStore.folderFor(root, folder).toString()).key("conversations").beginArray();
        for (ClaudeStore.Conversation c : ClaudeStore.list(root, folder, 50)) {
            out.begin().key("id").value(c.id()).key("first").value(c.first()).key("startedAt").value(c.started())
                    .key("when").value(c.when()).key("messages").value(c.messages()).key("more").value(c.more())
                    .key("bytes").value(c.size()).key("current").value(c.id().equals(current)).end();
        }
        return out.endArray().end().toString();
    }

    private static String relative(Path root, Path path) throws IOException {
        return root.toRealPath().relativize(path).toString().replace(File.separatorChar, '/');
    }

    private String files(String path) throws IOException {
        Path root = projectRoot();
        Path dir = resolveInside(root, path);
        if (!Files.isDirectory(dir)) throw new HttpError(400, "That's a file, not a folder");
        Path realRoot = root.toRealPath();
        List<Path> entries;
        try (var stream = Files.list(dir)) {
            entries = stream.filter(p -> !p.getFileName().toString().startsWith(".") && !p.getFileName().toString().endsWith("~"))
                    .filter(p -> !Files.isSymbolicLink(p) || insideReal(realRoot, p))
                    .sorted(Comparator.<Path, Boolean>comparing(p -> !Files.isDirectory(p)).thenComparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .limit(5000).toList();
        }
        JsonOut out = new JsonOut().begin().key("path").value(relative(root, dir)).key("entries").beginArray();
        for (Path p : entries) {
            boolean directory = Files.isDirectory(p);
            long size = 0;
            if (!directory) try { size = Files.size(p); } catch (IOException ignored) { /* unreadable: size unknown */ }
            out.begin().key("name").value(p.getFileName().toString()).key("dir").value(directory).key("size").value(size).end();
        }
        return out.endArray().end().toString();
    }

    /**
     * Folders for the session folder picker: the subfolders of {@code path} (an absolute path; the home folder when
     * absent), with the parent so a phone can walk up. Names only — nothing is read out of them, and files are left out.
     */
    private String folders(String path) throws IOException {
        Path dir;
        try {
            dir = (path == null || path.isBlank() ? Path.of(System.getProperty("user.home", "/")) : Path.of(path)).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new HttpError(400, "That isn't a folder path");
        }
        if (!Files.isDirectory(dir)) throw new HttpError(400, "That isn't a folder");
        if (!Files.isReadable(dir)) throw new HttpError(403, "That folder can't be read");
        List<Path> entries;
        try (var stream = Files.list(dir)) {
            entries = stream.filter(Files::isDirectory)
                    .filter(f -> !f.getFileName().toString().startsWith("."))
                    .sorted(Comparator.comparing(f -> f.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .limit(2000).toList();
        } catch (IOException e) {
            throw new HttpError(403, "That folder can't be read");
        }
        JsonOut out = new JsonOut().begin().key("path").value(dir.toString())
                .key("parent").value(dir.getParent() == null ? null : dir.getParent().toString())
                .key("project").value(projectRoot().toString()).key("home").value(System.getProperty("user.home", ""))
                .key("entries").beginArray();
        for (Path f : entries) out.begin().key("name").value(f.getFileName().toString()).key("path").value(f.toString()).end();
        return out.endArray().end().toString();
    }

    private String file(String path) throws IOException {
        if (path == null || path.isEmpty()) throw new HttpError(400, "path is required");
        Path root = projectRoot();
        Path file = resolveInside(root, path);
        if (Files.isDirectory(file)) throw new HttpError(400, "That's a folder, not a file");
        String name = file.getFileName().toString();
        String ext = name.lastIndexOf('.') < 0 ? "" : name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        boolean image = IMAGE_TYPES.containsKey(ext);
        long size = Files.size(file);
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file)) { bytes = in.readNBytes(FILE_BYTES + 1); }
        boolean binary = false;
        for (int i = 0; i < Math.min(bytes.length, BINARY_PROBE); i++) if (bytes[i] == 0) { binary = true; break; }
        Syntax.Lang lang = Syntax.detect(name);
        JsonOut out = new JsonOut().begin().key("path").value(relative(root, file)).key("lang").value(lang.name())
                .key("langName").value(Syntax.displayName(lang)).key("size").value(size).key("binary").value(binary || image).key("image").value(image);
        // For saving back: the hash of exactly these bytes when the whole file was read, else of the file as it is now.
        String hash = bytes.length <= FILE_BYTES ? FileEdits.sha256(bytes) : size <= HASH_MAX ? FileEdits.sha256(file) : null;
        out.key("hash").value(hash);
        if (binary || image) return out.key("eol").value("\n").key("finalNewline").value(false).key("editable").value(false)
                .key("truncated").value(false).key("lines").beginArray().endArray().key("spans").beginArray().endArray()
                .key("markers").beginArray().endArray().end().toString();

        boolean truncated = bytes.length > FILE_BYTES;
        int length = bytes.length;
        if (truncated) {
            length = FILE_BYTES;
            while (length > 0 && bytes[length - 1] != '\n') length--;
            if (length == 0) length = FILE_BYTES;
        }
        int offset = length >= 3 && (bytes[0] & 255) == 0xef && (bytes[1] & 255) == 0xbb && (bytes[2] & 255) == 0xbf ? 3 : 0;
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
                .decode(ByteBuffer.wrap(bytes, offset, length - offset)).toString();
        List<String> lines = CodeDocument.split(text).lines();
        if (lines.size() > FILE_LINES) {
            lines = lines.subList(0, FILE_LINES);
            truncated = true;
        }
        boolean editable = !truncated && size <= FileEdits.MAX_BYTES && Files.isWritable(file);
        out.key("eol").value(FileEdits.lineEnding(text)).key("finalNewline").value(!truncated && text.endsWith("\n")).key("editable").value(editable);
        byte[] markers = new byte[lines.size()];
        if (!truncated) {
            List<String> base = CodeDiff.gitBase(file);
            if (base != null) {
                CodeDiff.Markers m = CodeDiff.compute(base, lines);
                for (int i = 0; i < markers.length; i++) markers[i] = m.at(i);
            }
        }
        out.key("truncated").value(truncated).key("lines").beginArray();
        for (String line : lines) out.value(line);
        out.endArray().key("spans").beginArray();
        Syntax.Spans spans = new Syntax.Spans();
        int state = 0;
        for (String line : lines) {
            spans.clear();
            state = Syntax.tokenize(lang, line, state, spans);
            out.beginArray();
            for (int i = 0; i < spans.count(); i++) out.value(spans.start(i)).value(spans.end(i)).value(spans.kind(i));
            out.endArray();
        }
        out.endArray().key("markers").beginArray();
        for (byte m : markers) out.value(m);
        return out.endArray().end().toString();
    }

    // ── Editing (REMOTE.md, Editing) ──────────────────────────────────────

    /** Saves never interleave: a conflict check and its write happen together. */
    private final Object saveLock = new Object();

    private static String failure(String error) {
        return new JsonOut().begin().key("ok").value(false).key("error").value(error).end().toString();
    }

    /** /v1/file/save: writes the phone's text over the file if nobody changed it since the phone read it. */
    private String saveFile(Map<String, Object> body) throws IOException {
        String path = text(body, "path", 4096);
        String content = text(body, "text", 4 * FileEdits.MAX_BYTES);
        String hash = optionalText(body, "hash", 128);
        Object forceValue = body.get("force");
        if (forceValue != null && !(forceValue instanceof Boolean)) throw new HttpError(400, "force is true or false");
        boolean force = Boolean.TRUE.equals(forceValue);
        if (hash == null && !force) throw new HttpError(400, "hash is required");
        Path file = resolveInside(projectRoot(), path);
        if (Files.isDirectory(file)) throw new HttpError(400, "That's a folder, not a file");
        String name = file.getFileName().toString();
        if (Boolean.TRUE.equals(onUi(() -> app.code != null && app.code.hasUnsaved(file))))
            return failure(name + " has unsaved changes in Pointbridge on the PC. Save or discard them there first.");
        String saved;
        synchronized (saveLock) {
            if (Files.size(file) > FileEdits.MAX_BYTES) return failure(name + " is over 4 MB, too large to edit from the phone.");
            byte[] current = Files.readAllBytes(file);
            for (int i = 0; i < Math.min(current.length, BINARY_PROBE); i++) if (current[i] == 0) return failure(name + " is a binary file.");
            String currentHash = FileEdits.sha256(current);
            if (!force && !currentHash.equals(hash)) {
                return new JsonOut().begin().key("ok").value(false).key("error").value(name + " changed on the PC since you opened it.")
                        .key("data").begin().key("conflict").value(true).key("hash").value(currentHash).end().end().toString();
            }
            byte[] bytes = FileEdits.encode(content, FileEdits.hasBom(current));
            if (bytes.length > FileEdits.MAX_BYTES) return failure("That's over 4 MB, too large to save from the phone.");
            try {
                FileEdits.writeAtomically(file, bytes);
            } catch (IOException e) {
                return failure("Couldn't save " + name + ": " + e.getMessage());
            }
            saved = FileEdits.sha256(bytes);
        }
        SymbolIndex.saved(file);
        String data = new JsonOut().begin().key("hash").value(saved).end().toString();
        return act(() -> {
            if (app.code != null) app.code.reloadFromDisk(file);
            if (app.live != null) app.live.rescanSoon();
            if (app.overlays != null) app.overlays.toast("Saved " + name + " from the phone", Overlays.INFO);
            return null;
        }, data);
    }

    /** /v1/file/create: a new file (and its missing folders) inside the project. */
    private String createFile(Map<String, Object> body) throws IOException {
        String path = text(body, "path", 4096);
        String content = optionalText(body, "text", 4 * FileEdits.MAX_BYTES);
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > FileEdits.MAX_BYTES) return failure("That's over 4 MB, too large to create from the phone.");
        Path file = resolveNew(projectRoot(), path);
        String name = file.getFileName().toString();
        synchronized (saveLock) {
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return failure(name + " already exists.");
            try {
                Files.createDirectories(file.getParent());
                FileEdits.writeAtomically(file, bytes);
            } catch (IOException e) {
                return failure("Couldn't create " + name + ": " + e.getMessage());
            }
        }
        SymbolIndex.saved(file);
        String data = new JsonOut().begin().key("hash").value(FileEdits.sha256(bytes)).end().toString();
        return act(() -> {
            if (app.project != null) app.project.refresh();
            if (app.live != null) app.live.rescanSoon();
            if (app.overlays != null) app.overlays.toast("Created " + name + " from the phone", Overlays.INFO);
            return null;
        }, data);
    }

    /**
     * A path for a file that doesn't exist yet: the same rules as {@link #resolveInside} (relative, no hidden segments,
     * inside the project through any symlinks of the folders that do exist), and not the project folder itself.
     */
    static Path resolveNew(Path root, String relative) throws IOException {
        Path realRoot = root.toRealPath();
        if (relative == null || relative.isBlank() || relative.endsWith("/")) throw new HttpError(400, "path must name a file");
        if (relative.startsWith("/") || relative.indexOf('\\') >= 0 || relative.indexOf('\0') >= 0) throw new HttpError(403, "That path is outside the project");
        for (String segment : relative.split("/")) {
            if (segment.startsWith(".")) throw new HttpError(403, "That path is outside the project");
            if (segment.isEmpty()) throw new HttpError(400, "Invalid path");
        }
        Path target;
        try {
            target = realRoot.resolve(relative).normalize();
        } catch (InvalidPathException e) {
            throw new HttpError(400, "Invalid path");
        }
        if (!target.startsWith(realRoot) || target.equals(realRoot)) throw new HttpError(403, "That path is outside the project");
        Path existing = target.getParent();
        while (existing != null && !Files.exists(existing)) existing = existing.getParent();
        if (existing == null || !existing.toRealPath().startsWith(realRoot)) throw new HttpError(403, "That path is outside the project");
        if (Files.exists(existing) && !Files.isDirectory(existing)) throw new HttpError(400, existing.getFileName() + " is a file, not a folder");
        return target;
    }

    static final int COMPLETE_CHARS = 1_000_000;

    /** /v1/complete: suggestions at a cursor in unsaved text. */
    /** Where a completion request is: a project file, or a learn exercise's files with nothing of the project (REMOTE.md, Editing). */
    private record CompletionPlace(Path file, String relative, Syntax.Lang lang, SymbolIndex.GroupView world) {}

    /** A learn exercise's files live here for completion: never a real folder, so no project symbol can match them. */
    private static final Path LEARN_ROOT = Path.of("/pointbridge-learn");

    private CompletionPlace completionPlace(Map<String, Object> body) {
        String langName = optionalText(body, "lang", 40);
        if ("learn".equals(optionalText(body, "context", 20))) {
            String name = text(body, "path", 200);
            if (name.isBlank() || name.contains("/") || name.contains("\\") || name.indexOf('\0') >= 0 || name.startsWith(".")) throw new HttpError(400, "path is the exercise file's name");
            Map<String, String> others = new LinkedHashMap<>();
            if (body.get("files") instanceof List<?> list) {
                if (list.size() > 20) throw new HttpError(400, "At most 20 files");
                int total = 0;
                for (Object f : list) {
                    String n = Json.str(f, "name"), code = Json.str(f, "code");
                    if (n == null || code == null || n.contains("/") || n.startsWith(".")) throw new HttpError(400, "files are {name, code}");
                    total += code.length();
                    if (total > COMPLETE_CHARS) throw new HttpError(413, "The files are too large");
                    if (!n.equals(name)) others.put(n, code);
                }
            }
            Syntax.Lang lang = langFor(name, langName);
            return new CompletionPlace(LEARN_ROOT.resolve(name), name, lang, Completion.worldOf(lang, LEARN_ROOT, others));
        }
        String path = text(body, "path", 4096);
        Path root = projectRoot();
        if (path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) throw new HttpError(403, "That path is outside the project");
        for (String segment : path.split("/")) if (segment.startsWith(".")) throw new HttpError(403, "That path is outside the project");
        Path file;
        try {
            file = root.toRealPath().resolve(path).normalize();
            if (!file.startsWith(root.toRealPath())) throw new HttpError(403, "That path is outside the project");
        } catch (InvalidPathException e) {
            throw new HttpError(400, "Invalid path");
        } catch (IOException e) {
            throw new HttpError(404, "The project folder isn't there");
        }
        Syntax.Lang lang = langFor(file.getFileName() == null ? "" : file.getFileName().toString(), langName);
        SymbolIndex index = SymbolIndex.forProject(root);
        SymbolIndex.Family family = switch (lang) { case JAVA, KOTLIN, GROOVY -> SymbolIndex.Family.JAVA; case JAVASCRIPT, TYPESCRIPT -> SymbolIndex.Family.JS; case PYTHON -> SymbolIndex.Family.PYTHON; default -> null; };
        return new CompletionPlace(file, path, lang, family == null ? SymbolIndex.GroupView.EMPTY : index.view().group(SymbolIndex.group(family)));
    }

    private static Syntax.Lang langFor(String fileName, String langName) {
        Syntax.Lang lang = Syntax.detect(fileName);
        if (langName != null) {
            Syntax.Lang named = null;
            for (Syntax.Lang l : Syntax.Lang.values()) if (l.name().equalsIgnoreCase(langName) || Syntax.displayName(l).equalsIgnoreCase(langName)) named = l;
            if (named == null) throw new HttpError(400, "Unknown lang " + langName);
            lang = named;
        }
        return lang;
    }

    private String complete(Map<String, Object> body) throws IOException {
        String content = text(body, "text", COMPLETE_CHARS);
        float line = number(body, "line"), col = number(body, "col");
        if (line < 0 || col < 0) throw new HttpError(400, "line and col are 0 or more");
        if ("learn".equals(optionalText(body, "context", 20))) {
            CompletionPlace place = completionPlace(body);
            return completionJson(Completion.completeIn(place.world(), place.lang(), place.file(), content, (int) line, (int) col));
        }
        String path = text(body, "path", 4096);
        String langName = optionalText(body, "lang", 40);
        Path root = projectRoot();
        // The file may not exist yet (a new, unsaved one): check the path's shape only.
        if (path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) throw new HttpError(403, "That path is outside the project");
        for (String segment : path.split("/")) if (segment.startsWith(".")) throw new HttpError(403, "That path is outside the project");
        Path file;
        try {
            file = root.toRealPath().resolve(path).normalize();
        } catch (InvalidPathException e) {
            throw new HttpError(400, "Invalid path");
        }
        if (!file.startsWith(root.toRealPath())) throw new HttpError(403, "That path is outside the project");
        Syntax.Lang lang = Syntax.detect(file.getFileName() == null ? "" : file.getFileName().toString());
        if (langName != null) {
            Syntax.Lang named = null;
            for (Syntax.Lang l : Syntax.Lang.values()) if (l.name().equalsIgnoreCase(langName) || Syntax.displayName(l).equalsIgnoreCase(langName)) named = l;
            if (named == null) throw new HttpError(400, "Unknown lang " + langName);
            lang = named;
        }
        return completionJson(Completion.complete(SymbolIndex.forProject(root), lang, file, content, (int) line, (int) col));
    }

    /** The model behind {@code /v1/complete/inline}; tests put a stand-in here, null asks the PC's Ollama. */
    volatile InlineCompletion.Transport inlineTransport;

    /** How long an inline answer may take before the phone gets an empty one. */
    static final long INLINE_LIMIT_MS = 15_000;

    /**
     * {@code /v1/complete/inline}: the desktop's ghost-text completion for the phone. While the model works the answer
     * trickles spaces (valid JSON whitespace), so a phone that gave up closes the connection, the next write fails and
     * the model's stream is stopped at once.
     */
    private void inlineComplete(HttpExchange ex, Map<String, Object> body) throws IOException {
        String content = text(body, "text", COMPLETE_CHARS);
        float line = number(body, "line"), col = number(body, "col");
        if (line < 0 || col < 0) throw new HttpError(400, "line and col are 0 or more");
        CompletionPlace place = completionPlace(body);
        if (!app.aiCompletion) {
            send(ex, 200, error("AI code completion is off on the PC (Settings, AI code completion)"));
            return;
        }
        int maxLines = body.get("maxLines") instanceof Number n ? Math.max(1, Math.min(8, n.intValue())) : Math.max(1, app.aiLines);
        String model = app.aiModel == null || app.aiModel.isBlank() ? InlineCompletion.DEFAULT_MODEL : app.aiModel;
        int cursor = Completion.offsetOf(content, (int) line, (int) col);
        InlineCompletion.Request request = InlineCompletion.request(model, maxLines, place.lang(), place.relative(), content, cursor, place.world());
        if (request == null) {
            send(ex, 200, new JsonOut().begin().key("ok").value(true).key("data").begin().key("text").value("").end().end().toString());
            return;
        }
        InlineCompletion.Transport transport = inlineTransport != null ? inlineTransport : InlineCompletion.ollama(InlineCompletion.base());
        CompletableFuture<String> done = new CompletableFuture<>();
        InlineCompletion.Call call = transport.start(request, partial -> { }, done::complete, failure -> done.completeExceptionally(new IOException(failure)));
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, 0);
        long deadline = System.currentTimeMillis() + INLINE_LIMIT_MS;
        try (OutputStream out = ex.getResponseBody()) {
            String answer;
            while (true) {
                try {
                    answer = done.get(100, TimeUnit.MILLISECONDS);
                    break;
                } catch (TimeoutException waiting) {
                    if (System.currentTimeMillis() > deadline) {
                        call.cancel();
                        answer = "";
                        break;
                    }
                    try {
                        out.write(' ');
                        out.flush();
                    } catch (IOException gone) {
                        call.cancel();
                        return;
                    }
                } catch (ExecutionException failed) {
                    String why = failed.getCause() == null || failed.getCause().getMessage() == null ? "no answer" : failed.getCause().getMessage();
                    out.write(error("The PC's AI completion didn't answer (is Ollama running?): " + why).getBytes(StandardCharsets.UTF_8));
                    return;
                } catch (InterruptedException interrupted) {
                    call.cancel();
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            String text = InlineCompletion.shape(answer, maxLines, request.lineBefore(), request.lineSuffix(), request.nextLines());
            out.write(new JsonOut().begin().key("ok").value(true).key("data").begin().key("text").value(text).key("model").value(model).end().end().toString()
                    .getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String completionJson(Completion.Result result) {
        JsonOut out = new JsonOut().begin().key("ok").value(true).key("data").begin().key("prefix").value(result.prefix()).key("items").beginArray();
        for (Completion.Item it : result.items()) {
            out.begin().key("label").value(it.label()).key("insert").value(it.insert()).key("kind").value(it.kind()).key("detail").value(it.detail())
                    .key("import").value(it.importName());
            if (it.caret() >= 0) out.key("caret").value(it.caret()); else out.key("caret").raw("null");
            // A template's text is filled in with its defaults; a postfix one also replaces the expression before the dot.
            if (it.expansion() != null) out.key("replace").value(it.replaced(result.prefix()));
            out.end();
        }
        return out.endArray().end().end().toString();
    }

    private void raw(HttpExchange ex, String path) throws IOException {
        if (path == null || path.isEmpty()) throw new HttpError(400, "path is required");
        Path file = resolveInside(projectRoot(), path);
        String name = file.getFileName().toString();
        String type = IMAGE_TYPES.get(name.lastIndexOf('.') < 0 ? "" : name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        if (type == null || Files.isDirectory(file)) throw new HttpError(415, "Only images can be downloaded");
        if (Files.size(file) > RAW_MAX) throw new HttpError(413, "That image is larger than 8 MB");
        byte[] bytes = Files.readAllBytes(file);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = ex.getResponseBody()) { out.write(bytes); }
    }

    // ── Attachments ───────────────────────────────────────────────────────

    /** The store is fixed when the workspace is built, so handler threads may read it. */
    private Attachments store() {
        Attachments store = app.attachments;
        if (store == null) throw new HttpError(503, "Attachments aren't available");
        return store;
    }

    private void attachment(HttpExchange ex, String id) throws IOException {
        Attachments store = store();
        Attachments.Attachment a = store.get(id);
        if (a == null) throw new HttpError(404, "No such attachment");
        Path file = store.path(a);
        long size = Files.size(file), start = 0, end = size - 1;
        int status = 200;
        String range = ex.getRequestHeaders().getFirst("Range");
        if (range != null && size > 0) {
            long[] span = byteRange(range, size);
            if (span == null) {
                ex.getResponseHeaders().set("Content-Range", "bytes */" + size);
                throw new HttpError(416, "Range not satisfiable");
            }
            start = span[0];
            end = span[1];
            status = 206;
            ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + size);
        }
        ex.getResponseHeaders().set("Content-Type", a.type());
        ex.getResponseHeaders().set("Accept-Ranges", "bytes");
        ex.getResponseHeaders().set("Content-Disposition", "inline; filename*=UTF-8''" + percentEncode(a.name()));
        // An id always names the same bytes.
        ex.getResponseHeaders().set("Cache-Control", "private, max-age=31536000, immutable");
        long length = size == 0 ? 0 : end - start + 1;
        ex.sendResponseHeaders(status, length == 0 ? -1 : length);
        if (length == 0) return;
        try (InputStream in = Files.newInputStream(file); OutputStream out = ex.getResponseBody()) {
            in.skipNBytes(start);
            byte[] buffer = new byte[65536];
            long left = length;
            while (left > 0) {
                int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (n < 0) break;
                out.write(buffer, 0, n);
                left -= n;
            }
        }
    }

    /** {start, end} (inclusive) for a single "bytes=a-b", "bytes=a-" or "bytes=-n" range, or null when it can't be served. */
    static long[] byteRange(String header, long size) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*bytes\\s*=\\s*(\\d*)\\s*-\\s*(\\d*)\\s*$").matcher(header);
        if (!m.matches() || (m.group(1).isEmpty() && m.group(2).isEmpty())) return null;
        try {
            long start, end;
            if (m.group(1).isEmpty()) {
                long suffix = Long.parseLong(m.group(2));
                if (suffix == 0) return null;
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(m.group(1));
                end = m.group(2).isEmpty() ? size - 1 : Math.min(size - 1, Long.parseLong(m.group(2)));
            }
            return start >= size || end < start ? null : new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void thumbnail(HttpExchange ex, Map<String, String> query) throws IOException {
        Attachments store = store();
        String id = query.get("id");
        if (store.get(id) == null) throw new HttpError(404, "No such attachment");
        int size = 480;
        String raw = query.get("size");
        if (raw != null && !raw.isEmpty()) {
            try { size = Math.max(64, Math.min(1600, Integer.parseInt(raw))); } catch (NumberFormatException e) { throw new HttpError(400, "size must be a number"); }
        }
        byte[] jpeg = store.thumbnail(id, size);
        if (jpeg == null) throw new HttpError(404, "That attachment has no thumbnail");
        ex.getResponseHeaders().set("Content-Type", "image/jpeg");
        ex.getResponseHeaders().set("Cache-Control", "private, max-age=31536000, immutable");
        ex.sendResponseHeaders(200, jpeg.length);
        try (OutputStream out = ex.getResponseBody()) { out.write(jpeg); }
    }

    private String upload(HttpExchange ex) throws IOException {
        Attachments store = store();
        String length = ex.getRequestHeaders().getFirst("Content-Length");
        try {
            if (length != null && Long.parseLong(length.strip()) > store.maxBytes) throw new HttpError(413, "Attachments are limited to " + store.maxBytes / (1024 * 1024) + " MB");
        } catch (NumberFormatException ignored) {
            // chunked or odd header: the stream is capped anyway
        }
        String header = ex.getRequestHeaders().getFirst("X-Filename");
        String name = header == null || header.isBlank() ? "file" : percentDecode(header.strip());
        Attachments.Attachment a;
        try (InputStream in = ex.getRequestBody()) {
            a = store.save(in, name, ex.getRequestHeaders().getFirst("Content-Type"));
        } catch (Attachments.TooLarge e) {
            throw new HttpError(413, "Attachments are limited to " + store.maxBytes / (1024 * 1024) + " MB");
        }
        return new JsonOut().begin().key("ok").value(true).key("data").raw(Conversations.attachmentJson(a)).end().toString();
    }

    /** Percent-decoding as the phone sends names (UTF-8; a plus sign stays a plus sign). */
    static String percentDecode(String s) {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && Character.digit(s.charAt(i + 1), 16) >= 0 && Character.digit(s.charAt(i + 2), 16) >= 0) {
                bytes.write(Character.digit(s.charAt(i + 1), 16) * 16 + Character.digit(s.charAt(i + 2), 16));
                i += 2;
            } else {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bytes.write(b, 0, b.length);
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    static String percentEncode(String s) {
        StringBuilder b = new StringBuilder();
        for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
            int c = x & 255;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "-._~".indexOf(c) >= 0) b.append((char) c);
            else b.append('%').append(String.format("%02X", c));
        }
        return b.toString();
    }

    /** Attachment ids in a command body: at most 10, each an existing attachment. */
    private List<Attachments.Attachment> attachmentList(Map<String, Object> body) {
        Object value = body.get("attachments");
        if (value == null) return List.of();
        if (!(value instanceof List<?> list) || list.size() > Attachments.MAX_PER_MESSAGE) throw new HttpError(400, "attachments must list at most " + Attachments.MAX_PER_MESSAGE + " attachment ids");
        List<Attachments.Attachment> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof String id)) throw new HttpError(400, "attachments must be attachment ids");
            Attachments.Attachment a = store().get(id);
            if (a == null) throw new HttpError(400, "Unknown attachment " + id);
            if (!out.contains(a)) out.add(a);
        }
        return out;
    }

    /** /v1/feedback: the marked-up copy is drawn and stored on this thread, then sent like the composer would. */
    private String feedback(Map<String, Object> body) {
        String key = text(body, "key", 200), id = text(body, "attachment", 64), message = optionalText(body, "text", 20_000);
        Attachments.Attachment source = store().get(id);
        if (source == null) throw new HttpError(400, "Unknown attachment " + id);
        if (!source.image()) throw new HttpError(400, "Feedback needs an image attachment");
        if (!(body.get("marks") instanceof List<?> list) || list.isEmpty() || list.size() > Feedback.MAX_MARKS) throw new HttpError(400, "marks must list 1 to " + Feedback.MAX_MARKS + " regions");
        List<Feedback.Mark> marks = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> map)) throw new HttpError(400, "each mark is an object");
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) map;
            String note = optionalText(m, "note", Feedback.MAX_NOTE);
            marks.add(new Feedback.Mark(Math.round(number(m, "x")), Math.round(number(m, "y")), Math.round(number(m, "w")), Math.round(number(m, "h")), note == null ? "" : note));
        }
        String refused = onUi(() -> chatRefusal(key));
        if (refused != null) return new JsonOut().begin().key("ok").value(false).key("error").value(refused).end().toString();
        Feedback.Marked marked;
        try {
            marked = Feedback.markUp(store(), source, marks);
        } catch (IOException e) {
            throw new HttpError(400, "Couldn't mark up the image: " + e.getMessage());
        }
        String text = Feedback.text(message, source.name(), marked.marks());
        return act(() -> { sendChat(key, text, List.of(marked.image())); return null; }, Conversations.attachmentJson(marked.image()));
    }

    /** /v1/capture and /v1/capture/screen: a screenshot stored as a new attachment (not sent). */
    private String capture(String path, Map<String, Object> body) {
        byte[] png;
        String name;
        try {
            if (path.equals("/v1/capture/screen")) {
                png = Capture.screen();
                name = Capture.screenName();
            } else {
                String url = text(body, "url", 4000);
                int width = body.get("width") == null ? 1440 : Math.round(number(body, "width"));
                int height = body.get("height") == null ? 900 : Math.round(number(body, "height"));
                Object full = body.get("full");
                if (full != null && !(full instanceof Boolean)) throw new HttpError(400, "full is true or false");
                png = Capture.page(url, width, height, Boolean.TRUE.equals(full));
                name = Capture.pageName(Capture.checkUrl(url));
            }
        } catch (Capture.Failed e) {
            return new JsonOut().begin().key("ok").value(false).key("error").value(e.getMessage()).end().toString();
        }
        try {
            Attachments.Attachment a = store().save(png, name);
            return new JsonOut().begin().key("ok").value(true).key("data").raw(Conversations.attachmentJson(a)).end().toString();
        } catch (IOException e) {
            return new JsonOut().begin().key("ok").value(false).key("error").value("Couldn't store the screenshot: " + e.getMessage()).end().toString();
        }
    }

    private String diff(String path) throws IOException {
        if (path == null || path.isEmpty()) throw new HttpError(400, "path is required");
        GitChanges.Snapshot snap = onUi(() -> app.live == null ? null : app.live.changes());
        if (snap == null || !snap.ready() || snap.root() == null) throw new HttpError(404, "No changes have been scanned yet");
        GitChanges.Change change = snap.changes().stream().filter(c -> c.path().equals(path)).findFirst().orElse(null);
        if (change == null) throw new HttpError(404, "That file has no changes");
        for (String segment : path.split("/")) if (segment.equals("..")) throw new HttpError(403, "That path is outside the project");
        GitChanges.Result result;
        if (change.kind() == GitChanges.Kind.UNTRACKED || !snap.hasCommits()) {
            result = GitChanges.git(snap.root(), null, 20, "diff", "--no-index", "--", "/dev/null", path);
        } else {
            List<String> args = new ArrayList<>(List.of("diff", "-M", "HEAD", "--"));
            if (change.from() != null) args.add(change.from());
            args.add(path);
            result = GitChanges.git(snap.root(), null, 20, args.toArray(String[]::new));
        }
        String text = new String(result.out(), StandardCharsets.UTF_8);
        if (text.length() > DIFF_MAX) text = text.substring(0, DIFF_MAX);
        if (text.isEmpty() && !result.ok() && result.code() != 1) throw new HttpError(500, GitChanges.firstLine(result.err(), "git diff failed"));
        return new JsonOut().begin().key("path").value(path).key("text").value(text).end().toString();
    }

    // ── Commands ──────────────────────────────────────────────────────────

    private interface Action {
        /** Runs on the UI thread; returns the id for {@code data}, or null. Throws Refused to decline. */
        String run();
    }

    private String command(String path, Map<String, Object> body) {
        if (path.equals("/v1/changes/apply")) return applyChanges();
        if (path.equals("/v1/project/open")) {
            String requested = text(body, "path", 4096);
            return act(() -> {
                Path folder = app.projects.allowed(requested);
                if (folder == null) throw new Refused("“" + requested + "” isn't a project Pointbridge knows or a folder in your home folder.");
                String refused = app.openProject(folder);
                if (refused != null) throw new Refused(refused);
                return null;
            }, null);
        }
        if (path.startsWith("/v1/build/")) return buildCommand(path, body);
        if (path.startsWith("/v1/template/")) return templateCommand(path, body);
        if (path.equals("/v1/feedback")) return feedback(body);
        if (path.equals("/v1/chat/send")) {
            String key = text(body, "key", 200), message = optionalText(body, "text", MESSAGE_CHARS);
            List<Attachments.Attachment> files = attachmentList(body);
            if ((message == null || message.isBlank()) && files.isEmpty()) throw new HttpError(400, "text is empty");
            String text = message == null ? "" : message.strip();
            boolean[] queued = {false};
            String[] delivered = {null};
            // Never refused because something runs: a message goes into the turn working in that chat (delivered "running"),
            // or waits for the busy agent's next turn ("queued").
            return actThen(() -> {
                // Sessions shown as TERMINALS are typed into directly; a message sent here would start a
                // second conversation beside the one on screen. One setting decides it, so that is what it says.
                if (app.claudeMode() && app.sessionsAreTerminals() && app.session(Conversations.targetId(key)) != null)
                    throw new Refused("Sessions are showing as terminals — Settings → Sessions → Chat to type here.");
                queued[0] = sendChat(key, text, files);
                delivered[0] = app.execution == null ? null : app.execution.lastDelivery(key);
                if ("running".equals(delivered[0])) queued[0] = false;
                return null;
            }, () -> new JsonOut().begin().key("queued").value(queued[0]).key("delivered").value(delivered[0]).end().toString());
        }
        if (path.equals("/v1/capture") || path.equals("/v1/capture/screen")) return capture(path, body);
        if (path.equals("/v1/run/stop")) return stop(body);
        Action action = switch (path) {
            case "/v1/team/save" -> () -> { app.save(); return null; };
            case "/v1/mode" -> {
                String mode = text(body, "mode", 20);
                if (!mode.equals("team") && !mode.equals("claude")) throw new HttpError(400, "mode must be \"team\" or \"claude\"");
                yield () -> {
                    String refused = app.setClaudeMode(mode.equals("claude"));
                    if (refused != null) throw new Refused(refused);
                    return null;
                };
            }
            case "/v1/session/new" -> {
                String name = blank(optionalText(body, "name", 80)), dir = blank(optionalText(body, "dir", 4000));
                yield () -> {
                    if (!app.claudeMode()) throw new Refused("This project isn't in Claude mode.");
                    String refused = ClaudeSessions.refuse(dir);
                    if (refused != null) throw new Refused(refused);
                    return app.newSession(name.isBlank() ? "Claude" : name, dir);
                };
            }
            case "/v1/session/update" -> {
                String id = text(body, "id", 200);
                String name = body.containsKey("name") ? text(body, "name", 80) : null;
                String dir = body.containsKey("dir") ? optionalText(body, "dir", 4000) : null;
                String model = body.containsKey("model") ? optionalText(body, "model", 120) : null;
                String effort = body.containsKey("effort") ? optionalText(body, "effort", 20) : null;
                String args = body.containsKey("args") ? args(body, "") : null;
                String command = body.containsKey("command") ? optionalText(body, "command", 4000) : null;
                yield () -> {
                    ClaudeSessions.Session session = app.session(id);
                    if (session == null) throw new Refused("There's no such session.");
                    // The folder is checked before anything is applied, so a refusal leaves the session exactly as it was.
                    if (dir != null) refuseWith(ClaudeSessions.refuse(dir));
                    if (name != null) refuseWith(app.renameSession(id, name));
                    if (dir != null) refuseWith(app.setSessionDir(id, dir));
                    if (model != null || effort != null || args != null) {
                        ClaudeSessions.Session now = app.session(id);
                        refuseWith(app.setSessionOptions(id, model != null ? model : now.model(),
                                effort != null ? effort : now.effort(), args != null ? args : now.args()));
                    }
                    if (command != null) refuseWith(app.setSessionCommand(id, command));
                    return null;
                };
            }
            case "/v1/session/close" -> {
                String id = text(body, "id", 200);
                yield () -> { refuseWith(app.closeSession(id)); return null; };
            }
            case "/v1/session/reopen" -> {
                String id = text(body, "id", 200);
                yield () -> { refuseWith(app.reopenSession(id)); return null; };
            }
            case "/v1/session/delete" -> {
                String id = text(body, "id", 200);
                yield () -> { refuseWith(app.deleteSession(id)); return null; };
            }
            case "/v1/session/permission" -> {
                String id = text(body, "id", 200), mode = optionalText(body, "mode", 40);
                String wanted = mode == null ? "" : mode.strip();
                if (!wanted.isEmpty() && !wanted.equals(ClaudeSessions.ACCEPT_EDITS) && !wanted.equals(ClaudeSessions.PLAN)
                        && !wanted.equals(ClaudeSessions.BYPASS))
                    throw new HttpError(400, "mode is \"\", \"acceptEdits\", \"plan\" or \"bypassPermissions\"");
                yield () -> { refuseWith(app.setSessionPermission(id, wanted)); return null; };
            }
            case "/v1/session/terminal" -> {
                String id = text(body, "id", 200);
                yield () -> {
                    if (app.session(id) == null) throw new Refused("There's no such session.");
                    Terminals.Session shell = app.sessionTerminal(id, true);
                    if (shell == null) throw new Refused("Couldn't start that session.");
                    return shell.id;
                };
            }
            case "/v1/session/restart" -> {
                String id = text(body, "id", 200), cli = optionalText(body, "cli", 200);
                yield () -> {
                    // Follows what the project is showing: a chat points itself at that conversation (or
                    // forgets the one it had), a terminal is started again with --resume (or without).
                    refuseWith(cli == null || cli.isBlank() ? app.startFreshConversation(id) : app.continueConversation(id, cli));
                    ClaudeSessions.Session session = app.session(id);
                    Terminals.Session shell = session == null || !app.sessionsAreTerminals() ? null : app.sessionTerminal(id, false);
                    return shell == null ? null : shell.id;
                };
            }
            case "/v1/session/attach" -> {
                String id = text(body, "id", 200), cli = text(body, "cli", 200);
                yield () -> { refuseWith(app.attachSession(id, cli)); return null; };
            }
            case "/v1/agent/add" -> {
                String bubble = optionalText(body, "bubble", 200), name = text(body, "name", 80), provider = provider(body);
                String model = blank(optionalText(body, "model", 120)), role = blank(optionalText(body, "role", 4000));
                String effort = effort(body, provider, ""), args = args(body, "");
                boolean routes = flag(body, "routes", false);
                Boolean nativeMode = body.containsKey("native") ? flag(body, "native", false) : null;
                if (name.isBlank()) throw new HttpError(400, "name is empty");
                yield () -> {
                    String id = app.addAgent(bubble, name.strip(), provider, model, role, effort, args, routes);
                    if (id != null && nativeMode != null) app.updateAgent(id, name.strip(), provider, model, role, effort, args, routes, nativeMode);
                    return id;
                };
            }
            case "/v1/agent/update" -> {
                String id = text(body, "id", 200), name = text(body, "name", 80), provider = provider(body);
                String model = blank(optionalText(body, "model", 120)), role = blank(optionalText(body, "role", 4000));
                String effort = effort(body, provider, null), args = args(body, null);
                Boolean routes = body.containsKey("routes") ? flag(body, "routes", false) : null;
                Boolean nativeMode = body.containsKey("native") ? flag(body, "native", false) : null;
                if (name.isBlank()) throw new HttpError(400, "name is empty");
                yield () -> {
                    Team.Agent old = agentOrRefuse(id);
                    if (!app.editable(List.of(id))) return null;
                    // Effort, args and routes left out keep their values (older phones don't send them); an effort the new provider lacks is cleared.
                    String keptEffort = effort != null ? effort : Providers.byId(provider).hasEffort(old.effort()) ? old.effort() : "";
                    app.updateAgent(id, name.strip(), provider, model, role, keptEffort, args != null ? args : old.args(), routes, nativeMode);
                    app.overlays.toast("Saved " + name.strip(), Overlays.OK);
                    return null;
                };
            }
            case "/v1/agent/remove" -> {
                String id = text(body, "id", 200);
                yield () -> { agentOrRefuse(id); app.removeAgent(id); return null; };
            }
            case "/v1/agent/lead" -> {
                String id = text(body, "id", 200);
                Object value = body.get("lead");
                if (value != null && !(value instanceof Boolean)) throw new HttpError(400, "lead is true or false");
                boolean lead = value == null || (Boolean) value;
                yield () -> {
                    agentOrRefuse(id);
                    app.setTeamLead(id, lead);
                    return null;
                };
            }
            case "/v1/agent/drop" -> {
                List<String> ids = ids(body);
                String bubble = optionalText(body, "bubble", 200);
                float x = number(body, "x"), y = number(body, "y");
                yield () -> { drop(ids, bubble, x, y); return null; };
            }
            case "/v1/bubble/move" -> {
                String id = text(body, "id", 200);
                float x = number(body, "x"), y = number(body, "y");
                yield () -> {
                    BubbleLayout.Bubble b = bubbleOrRefuse(id);
                    b.x = x;
                    b.y = y;
                    app.unsaved = true;
                    return null;
                };
            }
            case "/v1/bubble/rename" -> {
                String id = text(body, "id", 200), name = text(body, "name", 80).strip();
                if (name.isEmpty()) throw new HttpError(400, "name is empty");
                yield () -> {
                    BubbleLayout.Bubble b = bubbleOrRefuse(id);
                    app.change(() -> b.name = name, "Renamed to “" + name + "”");
                    return null;
                };
            }
            case "/v1/bubble/parent" -> {
                String id = text(body, "id", 200), parent = optionalText(body, "parent", 200);
                yield () -> {
                    BubbleLayout.Bubble b = bubbleOrRefuse(id);
                    List<BubbleLayout.Bubble> parents = parent == null ? List.of() : List.of(bubbleOrRefuse(parent));
                    app.change(() -> app.layout.setParents(b, parents), app.layout.controllersMessage(b, parents, List.copyOf(b.talk)));
                    return null;
                };
            }
            case "/v1/bubble/link" -> {
                String a = text(body, "a", 200), b = text(body, "b", 200);
                if (!body.containsKey("mode")) throw new HttpError(400, "mode is hierarchy, both, talk or null");
                BubbleLayout.Link mode = linkMode(body.get("mode"), true);
                yield () -> {
                    BubbleLayout.Bubble x = namedBubble(a), y = namedBubble(b);
                    if (x == y) throw new Refused("A bubble can't connect to itself.");
                    BubbleLayout.Connection before = app.layout.connection(x, y);
                    app.change(() -> app.layout.setConnection(x, y, mode), null);
                    String message = BubbleLayout.connectionMessage(before, app.layout.connection(x, y));
                    if (message != null && !Objects.equals(before, app.layout.connection(x, y))) app.overlays.toast(message, Overlays.OK);
                    return null;
                };
            }
            case "/v1/bubble/connections" -> {
                String id = text(body, "id", 200);
                if (!(body.get("connections") instanceof List<?> list) || list.size() > 60) throw new HttpError(400, "connections must list at most 60 bubbles");
                List<BubbleLayout.Edge> edges = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> entry) || !(entry.get("id") instanceof String other) || other.isBlank()) throw new HttpError(400, "each connection needs a bubble id");
                    if (!seen.add(other)) throw new HttpError(400, "“" + other + "” is listed twice");
                    BubbleLayout.Link mode = linkMode(entry.get("mode"), false);
                    Object controls = entry.get("controls");
                    boolean themControl = false;
                    if (mode != BubbleLayout.Link.TALK) {
                        if (!"them".equals(controls) && !"this".equals(controls)) throw new HttpError(400, "controls is them or this for hierarchy and both");
                        themControl = "them".equals(controls);
                    }
                    edges.add(new BubbleLayout.Edge(other, mode, themControl));
                }
                yield () -> {
                    BubbleLayout.Bubble b = namedBubble(id);
                    for (BubbleLayout.Edge e : edges) {
                        if (namedBubble(e.other()) == b) throw new Refused("A bubble can't connect to itself.");
                    }
                    List<BubbleLayout.Connection> before = app.layout.connections(b);
                    if (app.change(() -> app.layout.applyConnections(b, edges), null)) {
                        String message = BubbleLayout.connectionsMessage(b, before, app.layout.connections(b));
                        if (message != null) app.overlays.toast(message, Overlays.OK);
                    }
                    return null;
                };
            }
            case "/v1/ask/answer" -> {
                if (!(body.get("id") instanceof Number number)) throw new HttpError(400, "id is a question number");
                int question = number.intValue();
                List<String> chosen = new ArrayList<>();
                if (body.get("option") instanceof String one) chosen.add(one);
                if (body.get("options") instanceof List<?> many) for (Object o : many) if (o instanceof String s) chosen.add(s);
                String free = optionalText(body, "text", HelpDesk.ANSWER_MAX);
                if (chosen.isEmpty() && (free == null || free.isBlank())) throw new HttpError(400, "option, options or text is required");
                yield () -> {
                    String refused = app.execution == null ? "There's no open question #" + question + "." : app.execution.answerQuestion(question, chosen, free);
                    if (refused != null) throw new Refused(refused);
                    if (app.overlays != null) app.overlays.toast("Answered #" + question + ".", Overlays.OK);
                    return null;
                };
            }
            case "/v1/ask/stop" -> {
                if (!(body.get("id") instanceof Number number)) throw new HttpError(400, "id is a question number");
                int question = number.intValue();
                yield () -> {
                    if (app.execution == null || !app.execution.stopQuestion(question)) throw new Refused("There's no open question #" + question + ".");
                    return null;
                };
            }
            case "/v1/bubble/parents" -> {
                String id = text(body, "id", 200);
                if (!(body.get("parents") instanceof List<?> list) || list.size() > 60) throw new HttpError(400, "parents must list bubble ids");
                List<String> ids = new ArrayList<>();
                for (Object o : list) {
                    if (!(o instanceof String s) || s.isBlank()) throw new HttpError(400, "parents must be bubble ids");
                    if (!ids.contains(s)) ids.add(s);
                }
                yield () -> {
                    BubbleLayout.Bubble b = bubbleOrRefuse(id);
                    List<BubbleLayout.Bubble> parents = new ArrayList<>();
                    for (String p : ids) {
                        BubbleLayout.Bubble found = app.layout.byId(p);
                        if (found == null) throw new Refused("There's no bubble “" + p + "”.");
                        parents.add(found);
                    }
                    app.change(() -> app.layout.setParents(b, parents), app.layout.controllersMessage(b, parents, List.copyOf(b.talk)));
                    return null;
                };
            }
            case "/v1/bubble/main" -> {
                String id = text(body, "id", 200);
                yield () -> {
                    BubbleLayout.Bubble b = bubbleOrRefuse(id);
                    app.change(() -> app.layout.setRoot(b), app.layout.rootMessage(b));
                    return null;
                };
            }
            case "/v1/bubble/group" -> {
                List<String> ids = ids(body);
                String name = text(body, "name", 80).strip();
                if (name.isEmpty()) throw new HttpError(400, "name is empty");
                yield () -> {
                    for (String id : ids) agentOrRefuse(id);
                    BubbleLayout.Bubble[] created = new BubbleLayout.Bubble[1];
                    if (app.change(() -> {
                        created[0] = app.layout.group(name, new LinkedHashSet<>(ids));
                        if (app.canvas != null && app.ui != null) app.canvas.bubbleBorn(created[0]);
                    }, null)) {
                        Sounds.attach();
                        app.overlays.toast("Bubble “" + name + "” created", Overlays.OK);
                    }
                    return created[0] == null ? null : created[0].id;
                };
            }
            case "/v1/settings" -> settings(body);
            default -> throw new HttpError(404, "Not found");
        };
        return act(action, null);
    }

    /**
     * Runs an action on the UI thread and answers with the toast it caused. {@code data} is raw JSON for the answer's
     * data; when null, an id the action returns becomes {"id"}.
     */
    private String act(Action action, String data) { return actThen(action, () -> data); }

    /**
     * {@code /v1/run/stop}: Stop, everywhere, means the turns end and the conversations are kept — for one job, one agent's
     * turn, what works in one chat, or everything. Only {@code mode:"kill"} ends the CLIs outright, whatever the shape: an
     * empty body used to force stop every job, which is exactly the surprise this removes. Answers with what it did.
     */
    private String stop(Map<String, Object> body) {
        String job = optionalText(body, "job", 40), agent = optionalText(body, "agent", 200), key = optionalText(body, "key", 200);
        String mode = optionalText(body, "mode", 20);
        if (mode != null && !mode.equals("interrupt") && !mode.equals("kill")) throw new HttpError(400, "mode is interrupt or kill");
        boolean kill = "kill".equals(mode);
        return onUi(() -> {
            int acted = 0;
            String message;
            try {
                if (app.execution == null) {
                    message = "Nothing is running.";
                } else if (job != null) {
                    if (!(kill ? app.execution.stopJob(job) : app.execution.interruptJob(job))) throw new Refused("That job isn't running.");
                    acted = 1;
                    message = kill ? "Force stopped the job." : "Interrupted the job — send a message to continue.";
                } else if (agent != null) {
                    Team.Agent a = agentOrRefuse(agent);
                    if (!app.execution.agentTurnRunning(agent)) throw new Refused(a.name() + " isn't running a turn.");
                    if (kill) app.execution.stopAgent(agent); else app.execution.interruptAgent(agent);
                    acted = 1;
                    message = (kill ? "Force stopped " : "Interrupted ") + a.name() + "'s turn.";
                } else if (key != null) {
                    String solo = app.execution.agentRunningIn(key);
                    if (solo != null) {
                        if (kill) app.execution.stopAgent(solo); else app.execution.interruptAgent(solo);
                        acted = 1;
                        Team.Agent a = app.agent(solo);
                        message = (kill ? "Force stopped " : "Interrupted ") + (a == null ? "the" : a.name() + "'s") + " turn.";
                    } else if (app.execution.chatBusy(key)) {
                        if (kill) app.execution.stopChat(key); else app.execution.interruptChat(key);
                        acted = 1;
                        message = kill ? "Force stopped the job." : "Interrupted the job — send a message to continue.";
                    } else {
                        message = "Nothing is running here.";
                    }
                } else {
                    acted = app.execution.jobs().size();
                    if (acted == 0) {
                        message = "Nothing is running.";
                    } else if (kill) {
                        app.execution.stop();
                        message = "Force stopped everything.";
                    } else {
                        for (Execution.JobInfo j : app.execution.jobs()) app.execution.interruptJob(j.id());
                        message = acted == 1 ? "Interrupted the job — send a message to continue."
                                : "Interrupted " + acted + " jobs — send a message to continue.";
                    }
                }
            } catch (Refused r) {
                return new JsonOut().begin().key("ok").value(false).key("error").value(r.getMessage()).end().toString();
            }
            return new JsonOut().begin().key("ok").value(true).key("message").value(message).key("acted").value(acted).end().toString();
        });
    }

    /** Like {@link #act(Action, String)}, with the data read on the UI thread after the action ran. */
    private String actThen(Action action, java.util.function.Supplier<String> after) {
        return onUi(() -> {
            capturing = true;
            captured = null;
            String id;
            try {
                id = action.run();
            } catch (Refused r) {
                return new JsonOut().begin().key("ok").value(false).key("error").value(r.getMessage()).end().toString();
            } finally {
                capturing = false;
            }
            Toast toast = captured;
            captured = null;
            if (toast != null && toast.kind() >= Overlays.WARN)
                return new JsonOut().begin().key("ok").value(false).key("error").value(toast.text()).end().toString();
            JsonOut out = new JsonOut().begin().key("ok").value(true).key("message").value(toast == null ? null : toast.text());
            String data = after.get();
            if (data != null) out.key("data").raw(data);
            else if (id != null) out.key("data").begin().key("id").value(id).end();
            return out.end().toString();
        });
    }

    // ── Learn ─────────────────────────────────────────────────────────────

    /** Phones with a run, playground or review going: at most one each. */
    private final Set<String> learnBusy = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** REMOTE.md, Learn: the course's reads answer the object itself, commands answer {ok, data} or {ok:false, error}. */
    private String learn(String method, String path, Map<String, String> query, String address, HttpExchange ex) throws IOException {
        Learn learn = app.learn;
        try {
            switch (path) {
                case "/v1/learn/course", "/v1/learn/lesson", "/v1/learn/exercise", "/v1/learn/solution", "/v1/learn/placement", "/v1/learn/progress" -> {
                    if (path.equals("/v1/learn/progress") && method.equals("POST")) {
                        return learnData(learn.updateProgress(body(ex), java.time.LocalDate.now()));
                    }
                    requireMethod(method, "GET");
                    Map<String, Object> out = switch (path) {
                        case "/v1/learn/course" -> learn.courseJson();
                        case "/v1/learn/lesson" -> learn.lessonJson(query.getOrDefault("id", ""));
                        case "/v1/learn/exercise" -> learn.exerciseJson(query.getOrDefault("id", ""));
                        case "/v1/learn/solution" -> learn.solutionJson(query.getOrDefault("id", ""));
                        case "/v1/learn/placement" -> learn.placementJson();
                        default -> learn.progress();
                    };
                    if (out == null) throw new HttpError(404, "Not found");
                    return Json.write(out);
                }
                case "/v1/learn/run", "/v1/learn/playground", "/v1/learn/verify" -> {
                    requireMethod(method, "POST");
                    Map<String, Object> body = body(ex, 4 * Learn.MAX_SOURCE_CHARS + 64_000);
                    List<Learn.Source> files = Learn.files(body.get("files"));
                    if (!learnBusy.add(address)) return error("Your last run is still going; wait for it to finish.");
                    try {
                        if (path.equals("/v1/learn/playground")) {
                            Object stdin = body.get("stdin");
                            return learnData(Learn.playgroundJson(Learn.playground(files, stdin instanceof String s ? s : "")));
                        }
                        String exercise = text(body, "exercise", 120);
                        if (path.equals("/v1/learn/run")) {
                            Learn.RunResult run = learn.run(exercise, files);
                            learn.recordRun(exercise, files, run, java.time.LocalDate.now());
                            return learnData(Learn.runJson(run));
                        }
                        Learn.Review review = learn.verify(exercise, files, flag(body, "thorough", false));
                        Map<String, Object> out = Learn.ordered("verdict", review.verdict().verdict(), "summary", review.verdict().summary(),
                                "feedback", review.verdict().feedback(), "accepted", review.accepted(), "via", review.via(), "overridable", review.overridable(), "run", Learn.runJson(review.run()));
                        return learnData(out);
                    } finally {
                        learnBusy.remove(address);
                    }
                }
                case "/v1/learn/hint" -> {
                    requireMethod(method, "POST");
                    Map<String, Object> body = body(ex, 4 * Learn.MAX_SOURCE_CHARS + 64_000);
                    String hint = learn.hint(text(body, "exercise", 120), Learn.files(body.get("files")), body.get("result"));
                    return learnData(Learn.ordered("hint", hint));
                }
                default -> throw new HttpError(404, "Not found");
            }
        } catch (Learn.Refused | Learn.ContentException e) {
            return error(e.getMessage());
        }
    }

    private static String learnData(Map<String, Object> data) {
        return new JsonOut().begin().key("ok").value(true).key("data").raw(Json.write(data)).end().toString();
    }

    // ── Templates ─────────────────────────────────────────────────────────

    /** The snapshot's {@code templates}: saved team layouts, newest first, with their sizes. UI thread. */
    private String templatesJson() {
        JsonOut out = new JsonOut().beginArray();
        for (TeamTemplates.Template t : app.templates.list()) templateJson(out, t);
        return out.endArray().toString();
    }

    private static JsonOut templateJson(JsonOut out, TeamTemplates.Template t) {
        return out.begin().key("id").value(t.id()).key("name").value(t.name()).key("agents").value(t.agents().size())
                .key("bubbles").value(t.bubbles().size()).key("created").value(t.created()).end();
    }

    /** REMOTE.md, Templates: save, apply, rename and delete saved team layouts. */
    private String templateCommand(String path, Map<String, Object> body) {
        switch (path) {
            case "/v1/template/save" -> {
                String name = text(body, "name", 200).strip();
                String problem = TeamTemplates.nameProblem(name);
                if (problem != null) throw new HttpError(400, problem);
                boolean overwrite = flag(body, "overwrite", false), placeholders = flag(body, "placeholders", true);
                TeamTemplates.Template existing = onUi(() -> app.templates.byName(name));
                if (existing != null && !overwrite) {
                    return new JsonOut().begin().key("ok").value(false).key("error").value("A template named “" + existing.name() + "” already exists.")
                            .key("data").begin().key("exists").value(true).key("id").value(existing.id()).end().end().toString();
                }
                return actWithData(() -> {
                    TeamTemplates.Template t = app.saveTemplate(name, placeholders, true);
                    return t == null ? null : templateJson(new JsonOut(), t).toString();
                });
            }
            case "/v1/template/apply" -> {
                String id = text(body, "id", 80), mode = text(body, "mode", 20);
                if (!mode.equals("replace") && !mode.equals("add")) throw new HttpError(400, "mode is replace or add");
                TeamTemplates.Mode m = mode.equals("replace") ? TeamTemplates.Mode.REPLACE : TeamTemplates.Mode.ADD;
                return actWithData(() -> {
                    TeamTemplates.Applied applied = app.applyTemplate(id, m);
                    if (applied == null) return null;
                    JsonOut out = new JsonOut().begin().key("agents").beginArray();
                    applied.agentIds().forEach(out::value);
                    out.endArray().key("bubbles").beginArray();
                    applied.bubbleIds().forEach(out::value);
                    return out.endArray().key("main").value(applied.mainBubble()).end().toString();
                });
            }
            case "/v1/template/rename" -> {
                String id = text(body, "id", 80), name = text(body, "name", 200).strip();
                String problem = TeamTemplates.nameProblem(name);
                if (problem != null) throw new HttpError(400, problem);
                return act(() -> {
                    try {
                        TeamTemplates.Template t = app.templates.byId(id);
                        if (t == null) throw new Refused("That template no longer exists.");
                        if (t.name().equals(name)) return null;
                        app.templates.rename(id, name);
                        app.overlays.toast("Renamed to “" + name + "”", Overlays.OK);
                        return null;
                    } catch (IOException e) {
                        throw new Refused(e.getMessage());
                    }
                }, null);
            }
            case "/v1/template/delete" -> {
                String id = text(body, "id", 80);
                return act(() -> {
                    TeamTemplates.Template t = app.templates.byId(id);
                    if (t == null) throw new Refused("That template no longer exists.");
                    try {
                        app.templates.delete(id);
                    } catch (IOException e) {
                        throw new Refused("Couldn't delete the template: " + e.getMessage());
                    }
                    app.overlays.toast("Deleted template “" + t.name() + "”", Overlays.OK);
                    return null;
                }, null);
            }
            default -> throw new HttpError(404, "Not found");
        }
    }

    /** Like {@link #act}, but the action returns the answer's {@code data} as raw JSON (null for none), added when it succeeded. */
    private String actWithData(java.util.function.Supplier<String> action) {
        String[] data = new String[1];
        String answer = act(() -> { data[0] = action.get(); return null; }, null);
        if (data[0] == null || !Boolean.TRUE.equals(Json.object(answer).get("ok"))) return answer;
        return answer.substring(0, answer.lastIndexOf('}')) + ",\"data\":" + data[0] + "}";
    }

    /** An optional true/false field. */
    private static boolean flag(Map<String, Object> body, String key, boolean fallback) {
        Object v = body.get(key);
        if (v == null) return fallback;
        if (!(v instanceof Boolean b)) throw new HttpError(400, key + " is true or false");
        return b;
    }

    /** Why a message can't be sent to {@code key}, or null. UI thread. */
    private String chatRefusal(String key) {
        String id = Conversations.targetId(key);
        boolean valid = Conversations.isBubble(key) ? app.layout.byId(id) != null : key.startsWith("agent:") && app.agent(id) != null;
        if (!valid) return "That chat no longer exists.";
        if (app.execution == null) return "Agents can't run here.";
        return null;
    }

    /** Sends like the composer; returns whether the message waits for a busy agent. */
    private boolean sendChat(String key, String text, List<Attachments.Attachment> files) {
        String refused = chatRefusal(key);
        if (refused != null) throw new Refused(refused);
        String answers = app.answeringAgent(key);
        boolean queued = answers != null && app.execution.agentBusy(answers);
        app.sendChat(key, text, files);
        return queued;
    }

    /** A canvas drop, as CanvasView.releaseAgents does it, with the agents placed where the phone dropped them. */
    private void drop(List<String> carried, String bubbleId, float x, float y) {
        for (String id : carried) agentOrRefuse(id);
        BubbleLayout layout = app.layout;
        BubbleLayout.Bubble target = bubbleId == null ? null : bubbleOrRefuse(bubbleId);
        BubbleLayout.Bubble home = layout.groupOf(carried.getFirst());
        app.unsaved = true;
        for (int i = 0; i < carried.size(); i++) {
            double angle = i * 2.4;
            float r = i == 0 ? 0 : 10;
            layout.positions.put(carried.get(i), new Point2D.Float(x + (float) Math.cos(angle) * r, y + (float) Math.sin(angle) * r));
            if (app.canvas != null) app.canvas.placed(carried.get(i));
        }
        if (target != null) {
            if (target.members.containsAll(carried)) return;
            String what = carried.size() == 1 ? app.agent(carried.getFirst()).name() : carried.size() + " agents";
            if (app.change(() -> carried.forEach(id -> layout.moveAgent(id, target)), "Moved " + what + " to " + target.name)) Sounds.attach();
        } else if (home != null && carried.containsAll(home.members)) {
            // Carrying a whole bubble just moves it.
            home.x = x;
            home.y = y;
        } else {
            BubbleLayout.Bubble main = layout.root();
            String parent = home == null ? (main == null ? "" : main.id) : home == main ? home.id : home.parent();
            BubbleLayout.Bubble[] created = new BubbleLayout.Bubble[1];
            if (app.change(() -> created[0] = layout.newBubble("New team", carried, x, y, parent), "Started a new bubble")) {
                Sounds.attach();
                if (app.canvas != null && app.ui != null) app.canvas.bubbleBorn(created[0]);
            }
        }
    }

    private String applyChanges() {
        CompletableFuture<GitChanges.Applied> done = new CompletableFuture<>();
        String refused = onUi(() -> {
            if (app.busy) return "Available when the run finishes.";
            if (!app.runIsolated || app.runDir == null) return "The last run didn't work in an isolated worktree, so there's nothing to apply.";
            if (app.live == null || !app.live.applyNow(done::complete)) return "Changes are already being applied.";
            return null;
        });
        if (refused != null) return new JsonOut().begin().key("ok").value(false).key("error").value(refused).end().toString();
        try {
            GitChanges.Applied result = done.get(180, TimeUnit.SECONDS);
            JsonOut out = new JsonOut().begin().key("ok").value(result.ok());
            return (result.ok() ? out.key("message") : out.key("error")).value(result.message()).end().toString();
        } catch (TimeoutException e) {
            return new JsonOut().begin().key("ok").value(true).key("message").value("Still applying; check the desktop.").end().toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HttpError(503, "Interrupted");
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    private Action settings(Map<String, Object> body) {
        if (body.isEmpty()) throw new HttpError(400, "No settings given");
        List<Runnable> changes = new ArrayList<>();
        for (var entry : body.entrySet()) {
            Object v = entry.getValue();
            switch (entry.getKey()) {
                case "theme" -> {
                    if (!(v instanceof String id) || Palette.THEMES.stream().noneMatch(t -> t.id().equals(id))) throw new HttpError(400, "Unknown theme");
                    changes.add(() -> app.setTheme(Palette.byId(id)));
                }
                case "backdrop" -> {
                    int value = v instanceof String s ? backdropValue(s) : -1;
                    if (value < 0) throw new HttpError(400, "backdrop is gravity, smoke, grain, contours or plain");
                    changes.add(() -> app.setBackdrop(value));
                }
                case "sounds" -> {
                    int value = v instanceof String s ? soundsValue(s) : -1;
                    if (value < 0) throw new HttpError(400, "sounds is off, quiet or normal");
                    changes.add(() -> app.setSounds(value));
                }
                case "reducedMotion" -> {
                    if (!(v instanceof Boolean b)) throw new HttpError(400, "reducedMotion is true or false");
                    changes.add(() -> app.setReducedMotion(b));
                }
                case "processView" -> {
                    int value = v instanceof String name ? GpuWorkspace.processViewValue(name) : -1;
                    if (value < 0) throw new HttpError(400, "processView is collapsed, expanded or hidden");
                    changes.add(() -> app.setProcessView(value));
                }
                case "sessionView" -> {
                    String value = v instanceof String name ? name : "";
                    if (!value.equals(ClaudeSessions.CHAT) && !value.equals(ClaudeSessions.TERMINAL))
                        throw new HttpError(400, "sessionView is \"chat\" or \"terminal\"");
                    changes.add(() -> app.setSessionView(value));
                }
                case "sessionChrome" -> {
                    if (!(v instanceof Boolean b)) throw new HttpError(400, "sessionChrome is true or false");
                    changes.add(() -> app.setSessionChrome(b));
                }
                case "budget" -> {
                    if (!(v instanceof Boolean b)) throw new HttpError(400, "budget is true or false");
                    changes.add(() -> app.setBudget(b));
                }
                case "nativeDefault" -> {
                    if (!(v instanceof Boolean b)) throw new HttpError(400, "nativeDefault is true or false");
                    changes.add(() -> app.setNativeDefault(b));
                }
                case "effortFromDifficulty" -> {
                    if (!(v instanceof Boolean b)) throw new HttpError(400, "effortFromDifficulty is true or false");
                    changes.add(() -> app.setEffortFromDifficulty(b));
                }
                case "isolateRuns" -> {
                    if (!(v instanceof Boolean b)) throw new HttpError(400, "isolateRuns is true or false");
                    changes.add(() -> app.setIsolateRuns(b));
                }
                case "discussionRounds" -> {
                    if (!(v instanceof Long n) || n < 0 || n > 3) throw new HttpError(400, "discussionRounds is 0 to 3");
                    changes.add(() -> app.setDiscussionRounds(n.intValue()));
                }
                default -> throw new HttpError(400, "Unknown setting: " + entry.getKey());
            }
        }
        return () -> { changes.forEach(Runnable::run); return null; };
    }

    private Team.Agent agentOrRefuse(String id) {
        Team.Agent a = app.agent(id);
        if (a == null) throw new Refused("That agent no longer exists.");
        return a;
    }

    /** A bubble a connection names: refused with “There's no bubble …” when it doesn't exist. */
    private BubbleLayout.Bubble namedBubble(String id) {
        BubbleLayout.Bubble b = app.layout.byId(id);
        if (b == null) throw new Refused("There's no bubble “" + id + "”.");
        return b;
    }

    /** A connection mode from JSON: "hierarchy", "both", "talk" (or null when {@code nullable}); anything else is 400. */
    private static BubbleLayout.Link linkMode(Object value, boolean nullable) {
        if (value == null && nullable) return null;
        return switch (value instanceof String s ? s : "") {
            case "hierarchy" -> BubbleLayout.Link.HIERARCHY;
            case "both" -> BubbleLayout.Link.BOTH;
            case "talk" -> BubbleLayout.Link.TALK;
            default -> throw new HttpError(400, "mode is hierarchy, both or talk" + (nullable ? " (or null)" : ""));
        };
    }

    private BubbleLayout.Bubble bubbleOrRefuse(String id) {
        BubbleLayout.Bubble b = app.layout.byId(id);
        if (b == null) throw new Refused("That bubble no longer exists.");
        return b;
    }

    private static String text(Map<String, Object> body, String key, int max) {
        String v = optionalText(body, key, max);
        if (v == null) throw new HttpError(400, key + " is required");
        return v;
    }

    private static String optionalText(Map<String, Object> body, String key, int max) {
        Object v = body.get(key);
        if (v == null) return null;
        if (!(v instanceof String s)) throw new HttpError(400, key + " must be text");
        if (s.length() > max) throw new HttpError(400, key + " is too long");
        return s;
    }

    private static String provider(Map<String, Object> body) {
        String p = text(body, "provider", 20);
        if (!Providers.known(p)) {
            StringJoiner ids = new StringJoiner(", ");
            Providers.ALL.forEach(x -> ids.add(x.id()));
            throw new HttpError(400, "provider is one of " + ids);
        }
        return p;
    }

    private static String blank(String s) { return s == null ? "" : s.strip(); }

    /** The effort, checked against what the provider offers; {@code missing} when the body has none. */
    private static String effort(Map<String, Object> body, String provider, String missing) {
        String e = optionalText(body, "effort", 20);
        if (e == null) return missing;
        e = e.strip();
        if (!Providers.byId(provider).hasEffort(e)) throw new HttpError(400, "effort " + e + " isn't offered by " + Providers.label(provider));
        return e;
    }

    /** Extra arguments, which must split shell-style; {@code missing} when the body has none. */
    private static String args(Map<String, Object> body, String missing) {
        String a = optionalText(body, "args", 2000);
        if (a == null) return missing;
        String problem = Overlays.argsProblem(a);
        if (problem != null) throw new HttpError(400, "args: " + problem);
        return a.strip();
    }

    private static float number(Map<String, Object> body, String key) {
        if (!(body.get(key) instanceof Number n) || !Double.isFinite(n.doubleValue())) throw new HttpError(400, key + " must be a number");
        return n.floatValue();
    }

    private static List<String> ids(Map<String, Object> body) {
        if (!(body.get("ids") instanceof List<?> list) || list.isEmpty() || list.size() > 30) throw new HttpError(400, "ids must list 1 to 30 agents");
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof String s)) throw new HttpError(400, "ids must be text");
            if (!out.contains(s)) out.add(s);
        }
        return out;
    }

    // ── JSON writing ──────────────────────────────────────────────────────

    /** A small streaming JSON writer: commas are placed automatically between values and after keys. */
    // ── Builds ────────────────────────────────────────────────────────────

    /** The snapshot's build object (UI thread). */
    private String buildJson() {
        BuildRunner builds = app.builds;
        Builds.Detection d = builds.detection();
        Builds.JdkChoice jdk = "gradle".equals(d.tool()) ? builds.jdk() : null;
        JsonOut out = new JsonOut().begin().key("tool").value(d.tool()).key("jdk").value(jdk == null || jdk.jdk() == null ? null : jdk.jdk().home().toString())
                .key("prefix").value(builds.gradlePrefix());
        out.key("configs").beginArray();
        for (Builds.Config c : builds.configs())
            out.begin().key("id").value(c.id()).key("name").value(c.name()).key("command").value(c.command()).key("custom").value(c.source().equals("custom")).end();
        out.endArray().key("running");
        BuildRunner.Run run = builds.running();
        if (run == null) out.value((String) null);
        else out.begin().key("config").value(run.config().id()).key("name").value(run.config().name()).key("startedAt").value(run.startedAt()).end();
        out.key("last");
        BuildRunner.Result last = builds.last();
        if (last == null) out.value((String) null);
        else out.begin().key("config").value(last.config()).key("name").value(last.name()).key("ok").value(last.ok()).key("exit").value(last.exit())
                .key("startedAt").value(last.startedAt()).key("endedAt").value(last.endedAt()).key("problems").value(last.problems()).key("stopped").value(last.stopped()).end();
        return out.end().toString();
    }

    private String buildOutput(Map<String, String> query) {
        int limit = intParam(query, "limit", 500, BuildRunner.MAX_LINES);
        return onUi(() -> {
            List<BuildRunner.Line> lines = app.builds.lines();
            JsonOut out = new JsonOut().begin().key("lines").beginArray();
            for (int i = Math.max(0, lines.size() - limit); i < lines.size(); i++) buildLine(out, lines.get(i));
            return out.endArray().end().toString();
        });
    }

    private static void buildLine(JsonOut out, BuildRunner.Line line) {
        String text = line.text().length() > OUTPUT_LINE ? line.text().substring(0, OUTPUT_LINE) : line.text();
        out.begin().key("seq").value(line.seq()).key("text").value(text).key("err").value(line.err()).end();
    }

    /** New build output lines and a finished build become build events (UI thread). */
    private void observeBuild(boolean emit) {
        BuildRunner builds = app.builds;
        List<BuildRunner.Line> lines = builds.lines();
        if (!lines.isEmpty() && lines.getLast().seq() > buildSeqSeen) {
            int start = lines.size();
            while (start > 0 && lines.get(start - 1).seq() > buildSeqSeen) start--;
            for (int from = start; emit && from < lines.size(); from += OUTPUT_LIMIT) {
                JsonOut out = new JsonOut().begin().key("lines").beginArray();
                for (int i = from; i < Math.min(lines.size(), from + OUTPUT_LIMIT); i++) buildLine(out, lines.get(i));
                broadcast("build", out.endArray().end().toString());
            }
            buildSeqSeen = lines.getLast().seq();
        }
        if (builds.finishedCount() != buildsSeen) {
            buildsSeen = builds.finishedCount();
            BuildRunner.Result last = builds.last();
            if (emit && last != null) broadcast("build", new JsonOut().begin().key("done").begin().key("config").value(last.config()).key("name").value(last.name())
                    .key("ok").value(last.ok()).key("exit").value(last.exit()).key("endedAt").value(last.endedAt()).key("problems").value(last.problems()).key("stopped").value(last.stopped()).end().end().toString());
        }
    }

    private String buildCommand(String path, Map<String, Object> body) {
        Action action = switch (path) {
            case "/v1/build/run" -> {
                String config = optionalText(body, "config", 200), command = optionalText(body, "command", Builds.MAX_COMMAND);
                if ((config == null || config.isBlank()) == (command == null || command.isBlank())) throw new HttpError(400, "send either config or command");
                yield () -> {
                    String refused;
                    if (config != null && !config.isBlank()) {
                        Builds.Config c = app.builds.config(config);
                        if (c == null) throw new Refused("There's no build configuration “" + config + "”.");
                        refused = app.startBuild(c, null, "phone");
                    } else {
                        refused = app.runBuildCommand(command, "phone");
                    }
                    if (refused != null) throw new Refused(refused);
                    return null;
                };
            }
            case "/v1/build/stop" -> () -> {
                app.builds.stop();
                return null;
            };
            case "/v1/build/config/add" -> {
                String name = text(body, "name", 80), command = text(body, "command", Builds.MAX_COMMAND);
                if (name.isBlank() || command.isBlank()) throw new HttpError(400, "name and command are required");
                yield () -> {
                    try {
                        Builds.Config c = app.builds.addCustom(name, command);
                        app.overlays.toast("Saved the shortcut “" + c.name() + "”", Overlays.OK);
                        return c.id();
                    } catch (IllegalArgumentException e) {
                        throw new Refused(e.getMessage());
                    }
                };
            }
            case "/v1/build/config/remove" -> {
                String id = text(body, "id", 200);
                yield () -> {
                    Builds.Config c = app.builds.config(id);
                    if (c == null) throw new Refused("There's no build configuration “" + id + "”.");
                    if (!app.builds.removeCustom(id)) throw new Refused("“" + c.name() + "” was found in the project, so it can't be removed.");
                    app.overlays.toast("Removed the shortcut “" + c.name() + "”", Overlays.OK);
                    return null;
                };
            }
            default -> throw new HttpError(404, "Not found");
        };
        return act(action, null);
    }

    static final class JsonOut {
        private final StringBuilder b = new StringBuilder(1024);
        private final BitSet needComma = new BitSet();
        private int depth;

        private void comma() { if (needComma.get(depth)) b.append(','); }

        JsonOut begin() { comma(); b.append('{'); needComma.clear(++depth); return this; }
        JsonOut end() { b.append('}'); needComma.set(--depth); return this; }
        JsonOut beginArray() { comma(); b.append('['); needComma.clear(++depth); return this; }
        JsonOut endArray() { b.append(']'); needComma.set(--depth); return this; }

        JsonOut key(String key) {
            comma();
            b.append(Conversations.quote(key)).append(':');
            needComma.clear(depth);
            return this;
        }

        JsonOut value(String s) { comma(); b.append(s == null ? "null" : Conversations.quote(s)); needComma.set(depth); return this; }
        /** Appends an already-serialized JSON value. */
        JsonOut raw(String json) { comma(); b.append(json); needComma.set(depth); return this; }
        JsonOut value(boolean v) { comma(); b.append(v); needComma.set(depth); return this; }
        JsonOut value(long v) { comma(); b.append(v); needComma.set(depth); return this; }

        JsonOut value(float v) {
            comma();
            if (!Float.isFinite(v)) b.append("null");
            else if (v == Math.rint(v) && Math.abs(v) < 1e9) b.append((long) v).append(".0");
            else b.append(v);
            needComma.set(depth);
            return this;
        }

        @Override public String toString() { return b.toString(); }
    }
}
