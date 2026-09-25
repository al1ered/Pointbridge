import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * The phone remote end to end on loopback: auth and rate limiting, path confinement, the state snapshot, chat sequence
 * numbers across the message cap, commands, the event stream, token storage, and the QR encoder. A plain thread plays
 * the UI thread (it drains GpuWorkspace.pending and calls tick), so no window or GL context is needed.
 */
public class RemoteTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static double num(Object o) { return o instanceof Number n ? n.doubleValue() : Double.NaN; }

    static final String TOKEN = "test-token-123";
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /** A workspace with the demo team, a fake runner and a running server on an ephemeral loopback port. */
    static final class Rig implements AutoCloseable {
        final GpuWorkspace app = new GpuWorkspace(true);
        final RemoteServer server;
        final AtomicBoolean running = new AtomicBoolean(true);
        final List<String> sent = new CopyOnWriteArrayList<>();
        final Thread uiThread;
        final String base;
        final Set<String> busyAgents = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** The chat whose next message the fake execution reports as delivered into a running turn. */
        volatile String deliveredTo = "";

        Rig() throws Exception {
            app.overlays = new Overlays(app);
            app.execution = new Execution() {
                boolean busy;
                public boolean busy() { return busy || !busyAgents.isEmpty(); }
                public void sendToBubble(String bubbleId, String text) { sent.add("bubble:" + bubbleId + "=" + text); app.conversations.post(Conversations.bubbleKey(bubbleId), "user", text, Conversations.Kind.TEXT, 0); }
                public void sendToAgent(String agentId, String text) { sent.add("agent:" + agentId + "=" + text); app.conversations.post(Conversations.agentKey(agentId), "user", text, Conversations.Kind.TEXT, 0); }
                public void stop() { busy = false; sent.add("stop"); }
                public boolean agentBusy(String agentId) { return busyAgents.contains(agentId); }
                public List<JobInfo> jobs() { return busyAgents.isEmpty() ? List.of() : List.of(new JobInfo("j7", "agent:" + busyAgents.iterator().next(), "Tidy up", false, 5, List.copyOf(busyAgents), List.of())); }
                public void stopAgent(String agentId) { sent.add("stop agent " + agentId); }
                public boolean stopJob(String id) { sent.add("stop job " + id); return id.equals("j7"); }
                public void stopChat(String key) { sent.add("stop chat " + key); }
                public void interruptAgent(String agentId) { sent.add("interrupt agent " + agentId); }
                public boolean interruptJob(String id) { sent.add("interrupt job " + id); return id.equals("j7"); }
                public void interruptChat(String key) { sent.add("interrupt chat " + key); }
                public String lastDelivery(String key) { return deliveredTo.equals(key) ? "running" : null; }
            };
            server = new RemoteServer(app, null, new RemoteServer.Options(false, true, false, TOKEN, 0, null, null));
            app.remote = server;
            uiThread = Thread.ofPlatform().daemon().name("test-ui").start(() -> {
                while (running.get()) {
                    Runnable task;
                    while ((task = app.pending.poll()) != null) task.run();
                    server.tick();
                    try { Thread.sleep(3); } catch (InterruptedException e) { return; }
                }
            });
            server.setEnabled(true);
            server.start();
            long until = System.currentTimeMillis() + 5000;
            while (server.boundPort() <= 0 && System.currentTimeMillis() < until) Thread.sleep(10);
            check(server.boundPort() > 0, "server bound a loopback port");
            base = "http://127.0.0.1:" + server.boundPort();
        }

        /** Runs on the fake UI thread and waits. */
        <T> T ui(Callable<T> task) throws Exception {
            CompletableFuture<T> f = new CompletableFuture<>();
            app.post(() -> { try { f.complete(task.call()); } catch (Throwable t) { f.completeExceptionally(t); } });
            return f.get(5, TimeUnit.SECONDS);
        }

        HttpResponse<String> get(String path, String token) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
            if (token != null) b.header("Authorization", "Bearer " + token);
            return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> get(String path) throws Exception { return get(path, TOKEN); }

        HttpResponse<String> post(String path, String json) throws Exception {
            return HTTP.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        }

        Map<String, Object> json(HttpResponse<String> response) {
            check(response.statusCode() == 200, "HTTP 200 expected, got " + response.statusCode() + ": " + response.body());
            return Json.object(response.body());
        }

        @Override public void close() {
            running.set(false);
            server.close();
        }
    }

    public static void main(String[] args) throws Exception {
        pureHelpers();
        qrCodes();
        tokenStorage();
        try (Rig rig = new Rig()) {
            auth(rig);
            snapshot(rig);
            chatSequences(rig);
            commands(rig);
            events(rig);
            files(rig);
        }
        try (Rig rig = new Rig()) {
            sharedBubbles(rig);
        }
        try (Rig rig = new Rig()) {
            connections(rig);
        }
        try (Rig rig = new Rig()) {
            soloTeamChats(rig);
        }
        try (Rig rig = new Rig()) {
            rateLimit(rig);
        }
        System.out.println("PASS: auth, rate limit, path confinement and symlinks, snapshot, shared bubbles, one-agent team chats, chat seq across the cap, commands and refusals, SSE state/messages/run, token file, QR codes");
    }

    // ── Pure pieces ───────────────────────────────────────────────────────

    static void pureHelpers() throws Exception {
        check(RemoteServer.isTailscale(InetAddress.getByName("100.64.0.1")), "100.64.0.1 is Tailscale");
        check(RemoteServer.isTailscale(InetAddress.getByName("100.127.255.254")), "100.127.x is Tailscale");
        check(!RemoteServer.isTailscale(InetAddress.getByName("100.128.0.1")), "100.128.0.1 is not");
        check(!RemoteServer.isTailscale(InetAddress.getByName("192.168.1.10")), "LAN is not");
        check(RemoteServer.isTailscale(InetAddress.getByName("fd7a:115c:a1e0::53")), "Tailscale IPv6");
        check(!RemoteServer.isTailscale(InetAddress.getByName("fd7a:115c:a1e1::53")), "other ULA is not");

        var cursor = new RemoteServer.Cursor();
        List<String> list = new ArrayList<>(List.of("a", "b"));
        Object owner = new Object();
        cursor.baseline(owner, list);
        check(cursor.advance(owner, list) == 2 && cursor.seq(list, 1) == 1, "baseline: nothing new");
        String c = new String("c"), d = new String("d");
        list.add(c);
        list.add(d);
        list.removeFirst();
        check(cursor.advance(owner, list) == 1 && cursor.seq(list, 1) == 2 && cursor.seq(list, 2) == 3, "two appended while one dropped: seq keeps counting");
        check(cursor.advance(new Object(), list) == 0, "a replaced list is all new");

        RemoteServer.JsonOut out = new RemoteServer.JsonOut().begin().key("a").value(1).key("b").beginArray().value("x").value(true).value((String) null).endArray()
                .key("c").begin().key("d").value(2.5f).key("e").value(Float.NaN).end().end();
        check(out.toString().equals("{\"a\":1,\"b\":[\"x\",true,null],\"c\":{\"d\":2.5,\"e\":null}}"), "json writer: " + out);
        check(Json.parse(out.toString()) instanceof Map, "json writer output parses");
        check(RemoteServer.backdropValue(RemoteServer.backdropName(LiquidGlass.BACKDROP_CONTOURS)) == LiquidGlass.BACKDROP_CONTOURS, "backdrop names round trip");
        check(RemoteServer.newToken().length() == 32 && !RemoteServer.newToken().equals(RemoteServer.newToken()), "tokens are 24 random bytes");
    }

    static void qrCodes() throws Exception {
        String link = "pointbridge://pair?host=100.101.102.103,pc.tail1234.ts.net&port=47821&token=Zx8mQ2pL9vR4tY7uI0oP3aS6dF1gH5jK&name=pc";
        for (String text : List.of("a", "x".repeat(40), link, "y".repeat(213))) {
            QrCode qr = QrCode.encode(text);
            check(qr.size == qr.version * 4 + 17 && qr.version >= 1 && qr.version <= 10, "size matches version");
            for (int[] corner : new int[][]{{0, 0}, {qr.size - 7, 0}, {0, qr.size - 7}}) {
                for (int i = 0; i < 7; i++) {
                    check(qr.dark(corner[0] + i, corner[1]) && qr.dark(corner[0] + i, corner[1] + 6) && qr.dark(corner[0], corner[1] + i) && qr.dark(corner[0] + 6, corner[1] + i), "finder ring");
                }
                check(qr.dark(corner[0] + 3, corner[1] + 3) && !qr.dark(corner[0] + 1, corner[1] + 1), "finder centre and gap");
            }
            for (int i = 8; i < qr.size - 8; i++) check(qr.dark(i, 6) == (i % 2 == 0) && qr.dark(6, i) == (i % 2 == 0), "timing patterns");
            check(qr.dark(8, qr.size - 8), "dark module");
            // Both copies of the format information agree and name level M with the chosen mask.
            int a = 0, b = 0;
            for (int i = 0; i <= 5; i++) a |= (qr.dark(8, i) ? 1 : 0) << i;
            a |= (qr.dark(8, 7) ? 1 : 0) << 6 | (qr.dark(8, 8) ? 1 : 0) << 7 | (qr.dark(7, 8) ? 1 : 0) << 8;
            for (int i = 9; i < 15; i++) a |= (qr.dark(14 - i, 8) ? 1 : 0) << i;
            for (int i = 0; i < 8; i++) b |= (qr.dark(qr.size - 1 - i, 8) ? 1 : 0) << i;
            for (int i = 8; i < 15; i++) b |= (qr.dark(8, qr.size - 15 + i) ? 1 : 0) << i;
            check(a == b, "format copies agree");
            int data = (a ^ 0x5412) >>> 10;
            check(data >>> 3 == 0 && (data & 7) == qr.mask, "format says level M, mask " + qr.mask + ": " + Integer.toBinaryString(data));
        }
        check(QrCode.encode("x".repeat(40)).version == 3 && QrCode.encode(link).version == 7, "smallest version: " + QrCode.encode(link).version);
        try {
            QrCode.encode("z".repeat(214));
            check(false, "214 bytes are refused");
        } catch (IllegalArgumentException expected) { }
        check(QrCode.gfMultiply(2, 0x80) == 0x1D && QrCode.gfMultiply(7, 1) == 7, "GF(256) reduces by 0x11D");

        Path zbar = Path.of("/usr/bin/zbarimg");
        if (!Files.isExecutable(zbar)) { System.out.println("skip: zbarimg not installed, QR decode not checked"); return; }
        Path dir = Files.createTempDirectory("pointbridge-qr-");
        try {
            for (String text : List.of("hi", link, "é日本語 ✓", "z".repeat(213))) {
                for (int mask = 0; mask < 8; mask++) {
                    QrCode qr = QrCode.encode(text.getBytes(StandardCharsets.UTF_8), mask);
                    int scale = 5, n = (qr.size + 8) * scale;
                    BufferedImage image = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
                    for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) image.setRGB(x, y, qr.dark(x / scale - 4, y / scale - 4) ? 0 : 0xffffff);
                    Path png = dir.resolve("qr.png");
                    javax.imageio.ImageIO.write(image, "png", png.toFile());
                    Process p = new ProcessBuilder(zbar.toString(), "-q", "--raw", png.toString()).redirectErrorStream(true).start();
                    String decoded = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                    p.waitFor(10, TimeUnit.SECONDS);
                    check(decoded.equals(text), "zbarimg decodes mask " + mask + " of " + text.length() + " chars: " + decoded);
                }
            }
        } finally {
            try (Stream<Path> files = Files.walk(dir)) { files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
        }
    }

    static void tokenStorage() throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-remote-");
        Path file = dir.resolve(".pointbridge").resolve("remote.properties");
        try {
            GpuWorkspace app = new GpuWorkspace(true);
            RemoteServer first = new RemoteServer(app, file, new RemoteServer.Options(true, false, false, null, RemoteServer.DEFAULT_PORT, null, null));
            String initial = first.token();
            first.setEnabled(true);
            check(Files.exists(file), "enabling writes remote.properties");
            check(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)).equals("rw-------"), "owner-only permissions: " + Files.getPosixFilePermissions(file));
            first.resetPairing();
            check(!first.token().equals(initial), "reset issues a new token");
            RemoteServer second = new RemoteServer(app, file, new RemoteServer.Options(true, false, false, null, RemoteServer.DEFAULT_PORT, null, null));
            check(second.enabled() && second.token().equals(first.token()), "enabled and token persist");
            check(second.pairingUrl() == null, "no pairing link without a Tailscale address");
            RemoteServer preview = new RemoteServer(app, null, new RemoteServer.Options(false, false, false, "t0k", 47821, List.of("100.100.1.2"), null));
            check(Objects.equals(preview.pairingUrl(), "pointbridge://pair?host=100.100.1.2&port=47821&token=t0k&name=" + URLEncoder.encode(readHostname(), StandardCharsets.UTF_8)), "pairing link: " + preview.pairingUrl());
            first.close();
            second.close();
            preview.close();
        } finally {
            try (Stream<Path> files = Files.walk(dir)) { files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
        }
    }

    static String readHostname() {
        try { return Files.readString(Path.of("/etc/hostname")).strip(); } catch (IOException e) { return System.getenv().getOrDefault("HOSTNAME", "Pointbridge"); }
    }

    // ── Over HTTP ─────────────────────────────────────────────────────────

    static void auth(Rig rig) throws Exception {
        check(rig.get("/v1/hello", null).statusCode() == 401, "no token: 401");
        check(rig.get("/v1/hello", "wrong").statusCode() == 401, "wrong token: 401");
        check(rig.get("/v1/hello", TOKEN + "x").statusCode() == 401, "longer token: 401");
        var hello = rig.json(rig.get("/v1/hello"));
        check(Long.valueOf(1).equals(hello.get("protocol")) && rig.server.instance.equals(hello.get("instance")), "hello: " + hello);
        check(rig.get("/v1/nope").statusCode() == 404, "unknown path: 404");
        check(rig.post("/v1/hello", "{}").statusCode() == 405, "wrong method: 405");
        check(rig.post("/v1/settings", "{not json").statusCode() == 400, "malformed body: 400");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> bubble(Rig rig, String id) throws Exception {
        var team = (Map<String, Object>) rig.json(rig.get("/v1/state")).get("team");
        return ((List<Object>) team.get("bubbles")).stream().map(o -> (Map<String, Object>) o).filter(b -> id.equals(b.get("id"))).findFirst().orElseThrow();
    }

    /** Controller lists: the snapshot's parents, /v1/bubble/parents and the single-parent command. */
    static void sharedBubbles(Rig rig) throws Exception {
        var qa = bubble(rig, "b4");
        check(List.of("b3").equals(qa.get("parents")) && "b3".equals(qa.get("parent")), "snapshot lists controllers and keeps the primary: " + qa);
        check(List.of().equals(bubble(rig, "b1").get("parents")) && "".equals(bubble(rig, "b1").get("parent")), "the main bubble has none");

        var shared = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[\"b3\",\"b2\",\"b3\"]}"));
        check(Boolean.TRUE.equals(shared.get("ok")) && "“QA” now takes jobs from “Core team” and “UI team”".equals(shared.get("message")), "replace the list: " + shared);
        qa = bubble(rig, "b4");
        check(List.of("b3", "b2").equals(qa.get("parents")) && "b3".equals(qa.get("parent")), "order kept, duplicates dropped: " + qa);
        check(rig.ui(() -> rig.app.layout.children(rig.app.layout.byId("b2")).contains(rig.app.layout.byId("b4"))), "UI team now controls QA on the desktop");
        @SuppressWarnings("unchecked") List<Object> chats = (List<Object>) rig.json(rig.get("/v1/state")).get("chats");
        check(chats.stream().filter(c -> "bubble:b4".equals(((Map<String, Object>) c).get("key"))).count() == 1, "a shared bubble is listed once in chats");

        var loop = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b2\",\"parents\":[\"b1\",\"b4\"]}"));
        check(Boolean.FALSE.equals(loop.get("ok")) && String.valueOf(loop.get("error")).equals("That would create a loop: “QA” already reports to “UI team”."), "a loop is refused with the desktop's reason: " + loop);
        var main = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b1\",\"parents\":[\"b2\"]}"));
        check(Boolean.FALSE.equals(main.get("ok")) && String.valueOf(main.get("error")).startsWith("The main bubble takes requests from you"), "the main bubble can't get controllers: " + main);
        var self = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[\"b4\"]}"));
        check(Boolean.FALSE.equals(self.get("ok")) && String.valueOf(self.get("error")).contains("itself"), "a bubble can't control itself");
        var unknown = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[\"b2\",\"nope\"]}"));
        check(Boolean.FALSE.equals(unknown.get("ok")) && String.valueOf(unknown.get("error")).contains("nope"), "unknown ids are refused: " + unknown);
        check(List.of("b3", "b2").equals(bubble(rig, "b4").get("parents")), "refused changes leave the list alone");
        check(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":\"b2\"}").statusCode() == 400, "parents must be a list");

        var only = rig.json(rig.post("/v1/bubble/parent", "{\"id\":\"b4\",\"parent\":\"b2\"}"));
        check(Boolean.TRUE.equals(only.get("ok")) && List.of("b2").equals(bubble(rig, "b4").get("parents")) && "“UI team” now has power over “QA”".equals(only.get("message")), "parent:x makes x the only controller: " + only);
        rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[\"b2\",\"b3\"]}"));
        var detach = rig.json(rig.post("/v1/bubble/parent", "{\"id\":\"b4\",\"parent\":null}"));
        check(Boolean.TRUE.equals(detach.get("ok")) && List.of().equals(bubble(rig, "b4").get("parents")) && "“QA” no longer reports to a bubble".equals(detach.get("message")), "parent:null detaches from all: " + detach);
        var none = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[]}"));
        check(Boolean.TRUE.equals(none.get("ok")), "an empty list is allowed");
    }

    @SuppressWarnings("unchecked")
    static List<List<String>> peers(Rig rig) throws Exception {
        var team = (Map<String, Object>) rig.json(rig.get("/v1/state")).get("team");
        return ((List<Object>) team.get("peers")).stream().map(p -> ((List<Object>) p).stream().map(String::valueOf).toList()).toList();
    }

    /** Connection modes over the API: the snapshot's talk and peers, /v1/bubble/link, /v1/bubble/connections, the parents toast, asks and /v1/ask/stop. */
    @SuppressWarnings("unchecked")
    static void connections(Rig rig) throws Exception {
        var state = rig.json(rig.get("/v1/state"));
        check(List.of().equals(bubble(rig, "b2").get("talk")) && peers(rig).isEmpty() && List.of().equals(state.get("asks")), "empty communication by default: " + bubble(rig, "b2"));
        var agents = (List<Object>) ((Map<String, Object>) state.get("team")).get("agents");
        check(agents.stream().allMatch(a -> ((Map<String, Object>) a).containsKey("warning") && ((Map<String, Object>) a).get("warning") == null), "every agent has a warning field, null by default");
        String deny = "--dangerously-skip-permissions --settings '{\"permissions\":{\"deny\":[\"Workflow\"]}}'";
        rig.json(rig.post("/v1/agent/update", Json.write(Map.of("id", "ui", "name", "UI lead", "provider", "claude", "model", "opus", "role", "Owns the interface.", "effort", "ultracode", "args", deny))));
        var ui = ((List<Object>) ((Map<String, Object>) rig.json(rig.get("/v1/state")).get("team")).get("agents")).stream().map(a -> (Map<String, Object>) a).filter(a -> "ui".equals(a.get("id"))).findFirst().orElseThrow();
        check(String.valueOf(ui.get("warning")).startsWith("Ultracode needs Claude Code's Workflow tool"), "the deny-Workflow args warn: " + ui.get("warning"));

        // /v1/bubble/link
        var link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b2\",\"b\":\"b4\",\"mode\":\"hierarchy\"}"));
        check(Boolean.TRUE.equals(link.get("ok")) && "“UI team” now has power over “QA”".equals(link.get("message")) && List.of("b3", "b2").equals(bubble(rig, "b4").get("parents")), "hierarchy: " + link);
        link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b1\",\"b\":\"b2\",\"mode\":\"both\"}"));
        check("“Management” and “UI team” can now also ask each other for help".equals(link.get("message")) && List.of("b1").equals(bubble(rig, "b2").get("talk")), "both: " + link);
        link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b2\",\"b\":\"b3\",\"mode\":\"talk\"}"));
        check("“UI team” and “Core team” can now ask each other for help".equals(link.get("message")) && peers(rig).equals(List.of(List.of("b2", "b3"))), "talk: " + link + " " + peers(rig));
        link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b2\",\"b\":\"b3\",\"mode\":\"talk\"}"));
        check(Boolean.TRUE.equals(link.get("ok")) && link.get("message") == null, "no message when nothing changed: " + link);
        link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b1\",\"b\":\"b2\",\"mode\":\"talk\"}"));
        check("“Management” no longer has power over “UI team”; they can ask each other for help".equals(link.get("message")) && List.of().equals(bubble(rig, "b2").get("parents")) && List.of().equals(bubble(rig, "b2").get("talk")), "both → talk removes the parent entry: " + link);
        link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b2\",\"b\":\"b3\",\"mode\":null}"));
        check("“UI team” and “Core team” can no longer ask each other for help".equals(link.get("message")) && !peers(rig).contains(List.of("b2", "b3")), "null removes: " + link);
        link = rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b4\",\"b\":\"b1\",\"mode\":\"talk\"}"));
        check(Boolean.TRUE.equals(link.get("ok")) && peers(rig).contains(List.of("b1", "b4")), "talk between a bubble and its controller's controller is allowed: " + link);
        rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b3\",\"b\":\"b2\",\"mode\":\"hierarchy\"}"));
        String[][] refusals = {
                {"{\"a\":\"b3\",\"b\":\"b1\",\"mode\":\"hierarchy\"}", "The main bubble takes requests from you. Make another bubble main first."},
                {"{\"a\":\"b4\",\"b\":\"b3\",\"mode\":\"hierarchy\"}", "That would create a loop: “QA” already reports to “Core team”."},
                {"{\"a\":\"b2\",\"b\":\"b2\",\"mode\":\"talk\"}", "A bubble can't connect to itself."},
                {"{\"a\":\"b2\",\"b\":\"nope\",\"mode\":\"both\"}", "There's no bubble “nope”."}};
        for (String[] r : refusals) {
            var refused = rig.json(rig.post("/v1/bubble/link", r[0]));
            check(Boolean.FALSE.equals(refused.get("ok")) && r[1].equals(refused.get("error")), "refused " + r[0] + ": " + refused);
        }
        check(List.of("b3", "b2").equals(bubble(rig, "b4").get("parents")) && List.of("b1").equals(bubble(rig, "b3").get("parents")), "refusals leave the layout: " + bubble(rig, "b4"));
        check(rig.post("/v1/bubble/link", "{\"a\":\"b2\",\"b\":\"b3\",\"mode\":\"x\"}").statusCode() == 400 && rig.post("/v1/bubble/link", "{\"a\":\"b2\",\"b\":\"b3\"}").statusCode() == 400, "a bad or missing mode is 400");

        // /v1/bubble/connections
        var saved = rig.json(rig.post("/v1/bubble/connections", "{\"id\":\"b4\",\"connections\":[{\"id\":\"b2\",\"mode\":\"hierarchy\",\"controls\":\"them\"},{\"id\":\"b3\",\"mode\":\"both\",\"controls\":\"them\"}]}"));
        check(Boolean.TRUE.equals(saved.get("ok")) && List.of("b2", "b3").equals(bubble(rig, "b4").get("parents")) && List.of("b3").equals(bubble(rig, "b4").get("talk")) && !peers(rig).contains(List.of("b1", "b4")),
                "the order sets the main controller; a left-out peer is disconnected: " + saved + " " + bubble(rig, "b4"));
        check(String.valueOf(saved.get("message")).startsWith("Updated “QA”'s connections: "), "several changes: " + saved.get("message"));
        saved = rig.json(rig.post("/v1/bubble/connections", "{\"id\":\"b3\",\"connections\":[{\"id\":\"b1\",\"mode\":\"hierarchy\",\"controls\":\"them\"}]}"));
        check(List.of("b2").equals(bubble(rig, "b4").get("parents")) && List.of().equals(bubble(rig, "b2").get("parents")), "bubbles left out are disconnected: " + bubble(rig, "b4") + " " + saved);
        var looped = rig.json(rig.post("/v1/bubble/connections", "{\"id\":\"b3\",\"connections\":[{\"id\":\"b4\",\"mode\":\"hierarchy\",\"controls\":\"them\"},{\"id\":\"b2\",\"mode\":\"hierarchy\",\"controls\":\"this\"}]}"));
        check(Boolean.FALSE.equals(looped.get("ok")) && "That would create a loop: “Core team” already reports to “UI team”.".equals(looped.get("error")) && List.of("b1").equals(bubble(rig, "b3").get("parents")),
                "two entries that loop together are refused as a whole: " + looped);
        check(rig.post("/v1/bubble/connections", "{\"id\":\"b3\",\"connections\":[{\"id\":\"b1\",\"mode\":\"talk\"},{\"id\":\"b1\",\"mode\":\"talk\"}]}").statusCode() == 400, "a repeated id is 400");
        check(rig.post("/v1/bubble/connections", "{\"id\":\"b3\",\"connections\":[{\"id\":\"b1\",\"mode\":\"hierarchy\",\"controls\":\"up\"}]}").statusCode() == 400
                && rig.post("/v1/bubble/connections", "{\"id\":\"b3\",\"connections\":[{\"id\":\"b1\",\"mode\":\"both\"}]}").statusCode() == 400
                && rig.post("/v1/bubble/connections", "{\"id\":\"b3\",\"connections\":[{\"id\":\"b1\",\"mode\":\"sideways\",\"controls\":\"them\"}]}").statusCode() == 400, "bad controls or mode are 400");

        // /v1/bubble/parents: kept controllers keep their communication; a removed one's goes, and the toast says so.
        rig.json(rig.post("/v1/bubble/connections", "{\"id\":\"b4\",\"connections\":[{\"id\":\"b3\",\"mode\":\"both\",\"controls\":\"them\"},{\"id\":\"b2\",\"mode\":\"both\",\"controls\":\"them\"}]}"));
        var kept = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[\"b2\",\"b3\"]}"));
        check(List.of("b2", "b3").equals(bubble(rig, "b4").get("talk")) && "“QA” now takes jobs from “UI team” and “Core team”".equals(kept.get("message")), "kept controllers keep talk: " + bubble(rig, "b4"));
        var dropped = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[\"b2\"]}"));
        check("“UI team” now has power over “QA”, and they can no longer ask each other for help".equals(dropped.get("message")) && List.of("b2").equals(bubble(rig, "b4").get("talk")), "the suffix: " + dropped);
        // Detaching from every controller says that Communication connections aren't part of what goes (as the desktop does).
        rig.json(rig.post("/v1/bubble/link", "{\"a\":\"b4\",\"b\":\"b3\",\"mode\":\"talk\"}"));
        var detached = rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"b4\",\"parents\":[]}"));
        check("“QA” no longer reports to a bubble, and they can no longer ask each other for help; its Communication connections stay".equals(detached.get("message")),
                "detaching keeps the peers, and says so: " + detached);

        // Questions: the snapshot lists open ones; /v1/ask/stop stops one and an ask event says so.
        var unknown = rig.json(rig.post("/v1/ask/stop", "{\"id\":12}"));
        check(Boolean.FALSE.equals(unknown.get("ok")) && "There's no open question #12.".equals(unknown.get("error")), "unknown question: " + unknown);
        check(rig.post("/v1/ask/stop", "{\"id\":\"twelve\"}").statusCode() == 400, "the id is a number");
        Execution real = rig.app.execution;
        rig.ui(() -> {
            rig.app.askChanged(new RunnerHost.Ask(12, "ui-dev", "b2", "qa", "b4", "qa", "Which endpoint returns the chunk list?", "answering", 1000, 0, "9f2c1d0a7b3e4f55"));
            rig.app.execution = new Execution() {
                public boolean busy() { return false; }
                public void sendToBubble(String bubbleId, String text) { }
                public void sendToAgent(String agentId, String text) { }
                public void stop() { }
                public boolean stopQuestion(int id) {
                    RunnerHost.Ask open = rig.app.asks.get(id);
                    if (open == null) return false;
                    rig.app.askChanged(new RunnerHost.Ask(id, open.from(), open.fromBubble(), open.to(), open.toBubble(), open.by(), open.question(), "stopped", open.startedAt(), 2000, null));
                    return true;
                }
            };
            return null;
        });
        var asks = (List<Object>) rig.json(rig.get("/v1/state")).get("asks");
        check(asks.size() == 1 && "answering".equals(((Map<String, Object>) asks.getFirst()).get("state")) && "9f2c1d0a7b3e4f55".equals(((Map<String, Object>) asks.getFirst()).get("process"))
                && Long.valueOf(12).equals(((Map<String, Object>) asks.getFirst()).get("id")), "an open question in the snapshot: " + asks);
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        HttpResponse<Stream<String>> response = HTTP.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/events")).header("Authorization", "Bearer " + TOKEN).build(), HttpResponse.BodyHandlers.ofLines());
        Thread reader = Thread.ofVirtual().start(() -> { try { response.body().forEach(lines::add); } catch (RuntimeException ignored) { } });
        check(waitFor(lines, "event: state") != null, "stream open");
        var stopped = rig.json(rig.post("/v1/ask/stop", "{\"id\":12}"));
        check(Boolean.TRUE.equals(stopped.get("ok")), "stopping an open question: " + stopped);
        check(waitFor(lines, "event: ask") != null, "an ask event follows");
        String data = lines.poll(5, TimeUnit.SECONDS);
        check(data != null && data.contains("\"id\":12") && data.contains("\"state\":\"stopped\"") && data.contains("\"toBubble\":\"b4\"") && data.contains("\"endedAt\":2000"), "ask event data: " + data);
        check(((List<Object>) rig.json(rig.get("/v1/state")).get("asks")).isEmpty(), "the stopped question left the snapshot");
        reader.interrupt();
        rig.ui(() -> { rig.app.execution = real; return null; });
    }

    @SuppressWarnings("unchecked")
    static List<String> chatKeys(Rig rig) throws Exception {
        return ((List<Object>) rig.json(rig.get("/v1/state")).get("chats")).stream().map(c -> (String) ((Map<String, Object>) c).get("key")).toList();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> chatRow(Rig rig, String key) throws Exception {
        return ((List<Object>) rig.json(rig.get("/v1/state")).get("chats")).stream().map(c -> (Map<String, Object>) c).filter(c -> key.equals(c.get("key"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    static List<String> texts(Rig rig, String key) throws Exception {
        return ((List<Object>) rig.json(rig.get("/v1/chat?key=" + key)).get("messages")).stream().map(m -> (String) ((Map<String, Object>) m).get("text")).toList();
    }

    /** A bubble with one member has no group chat: its agent's chat carries the team's traffic, and old group history folds into it. */
    static void soloTeamChats(Rig rig) throws Exception {
        // QA (qa, qa-dev) has a group chat with some history.
        rig.ui(() -> { rig.app.postMessage("bubble:b4", "user", "Run the regression suite", Conversations.Kind.TEXT); return null; });
        rig.ui(() -> { rig.app.conversations.post("agent:qa", "user", "Earlier direct note", Conversations.Kind.TEXT, 0); return null; });
        check(chatKeys(rig).contains("bubble:b4"), "a two-agent team has a group chat");

        // qa-dev leaves: QA is a team of one.
        var drop = rig.json(rig.post("/v1/agent/drop", "{\"ids\":[\"qa-dev\"],\"x\":600,\"y\":500}"));
        check(Boolean.TRUE.equals(drop.get("ok")), "moved out: " + drop);
        List<String> keys = chatKeys(rig);
        check(!keys.contains("bubble:b4") && keys.contains("agent:qa"), "no group chat for a team of one, only its agent: " + keys);
        String soloId = rig.ui(() -> rig.app.layout.groupOf("qa-dev").id);
        check(!keys.contains("bubble:" + soloId) && keys.contains("agent:qa-dev"), "the new one-agent bubble has no group chat either");
        check(texts(rig, "agent:qa").containsAll(List.of("Run the regression suite", "Earlier direct note")), "the old group history folded into the agent's chat: " + texts(rig, "agent:qa"));
        check(texts(rig, "bubble:b4").equals(texts(rig, "agent:qa")) && "agent:qa".equals(rig.json(rig.get("/v1/chat?key=bubble:b4")).get("key")), "the group key reads the agent's chat");
        check(((Number) chatRow(rig, "agent:qa").get("epoch")).intValue() == 1, "the folded thread's epoch tells phones to reload it: " + chatRow(rig, "agent:qa"));
        check(rig.ui(() -> !rig.app.conversations.threads.containsKey("bubble:b4")), "the group thread is gone, not duplicated");

        // Runner traffic for the team lands in the agent's chat.
        rig.ui(() -> { rig.app.postMessage("bubble:b4", "bubble:b3", "Add a test for the picker", Conversations.Kind.TASK); return null; });
        check(texts(rig, "agent:qa").getLast().equals("Add a test for the picker"), "a job for the team appears in its agent's chat");

        // A lone agent whose team controls nothing gets a direct chat; one whose team controls a bubble speaks for the team.
        rig.sent.clear();
        rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:qa\",\"text\":\"Quick question\"}"));
        check(rig.sent.equals(List.of("agent:qa=Quick question")) && chatRow(rig, "agent:qa").get("team") == null, "no teams under QA: a direct chat: " + rig.sent);
        rig.json(rig.post("/v1/bubble/parents", "{\"id\":\"" + soloId + "\",\"parents\":[\"b4\"]}"));
        rig.sent.clear();
        rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:qa\",\"text\":\"Split this with your team\"}"));
        check(rig.sent.equals(List.of("bubble:b4=Split this with your team")) && "b4".equals(chatRow(rig, "agent:qa").get("team")), "QA now controls a bubble: its agent's chat is a team request: " + rig.sent);
        rig.sent.clear();
        rig.json(rig.post("/v1/chat/send", "{\"key\":\"bubble:b4\",\"text\":\"Same via the group key\"}"));
        check(rig.sent.equals(List.of("bubble:b4=Same via the group key")), "the group key behaves the same: " + rig.sent);

        var alone = rig.json(rig.post("/v1/agent/lead", "{\"id\":\"qa\",\"lead\":false}"));
        check(Boolean.FALSE.equals(alone.get("ok")) && "QA lead is the only agent in “QA”, so it leads it.".equals(alone.get("error")), "an agent alone in its team can't stop leading: " + alone);

        // A second agent joins: the group chat is back.
        rig.json(rig.post("/v1/agent/drop", "{\"ids\":[\"ui-dev\"],\"bubble\":\"b4\",\"x\":1,\"y\":1}"));
        keys = chatKeys(rig);
        check(keys.contains("bubble:b4") && keys.indexOf("bubble:b4") < keys.indexOf("agent:qa"), "the group chat appears again when a second agent joins: " + keys);

        // Saving drops the folded thread's file, so it doesn't come back on the next start.
        Path dir = Files.createTempDirectory("pointbridge-chats-");
        try {
            rig.ui(() -> {
                Conversations c = new Conversations();
                c.post("bubble:x", "user", "old", Conversations.Kind.TEXT, 0);
                c.post("agent:y", "user", "kept", Conversations.Kind.TEXT, 0);
                c.save(dir);
                c.threads.remove("bubble:x");
                c.save(dir);
                return null;
            });
            check(!Files.exists(dir.resolve("bubble_x.jsonl")) && Files.exists(dir.resolve("agent_y.jsonl")), "threads that no longer exist lose their files");
        } finally {
            try (Stream<Path> files = Files.walk(dir)) { files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
        }
    }

    static void rateLimit(Rig rig) throws Exception {
        for (int i = 0; i < 10; i++) check(rig.get("/v1/hello", "bad-" + i).statusCode() == 401, "failure " + i + " is 401");
        check(rig.get("/v1/hello", "bad").statusCode() == 429, "eleventh attempt: 429");
        check(rig.get("/v1/hello").statusCode() == 429, "blocked even with the right token");
    }

    @SuppressWarnings("unchecked")
    static void snapshot(Rig rig) throws Exception {
        rig.ui(() -> { rig.app.statuses.put("ui", "Working"); rig.app.doing.put("ui", "Editing src/Overlays.java"); return null; });
        var state = rig.json(rig.get("/v1/state"));
        var team = (Map<String, Object>) state.get("team");
        List<Object> agents = (List<Object>) team.get("agents"), bubbles = (List<Object>) team.get("bubbles"), chats = (List<Object>) state.get("chats");
        check(agents.size() == 9 && bubbles.size() == 4 && "b1".equals(team.get("rootId")), "team: " + agents.size() + " agents, " + bubbles.size() + " bubbles");
        var ui = agents.stream().map(o -> (Map<String, Object>) o).filter(a -> a.get("id").equals("ui")).findFirst().orElseThrow();
        check("Working".equals(ui.get("status")) && "Editing src/Overlays.java".equals(ui.get("doing")) && "claude".equals(ui.get("icon")) && ui.get("x") instanceof Number, "agent row: " + ui);
        var planner = agents.stream().map(o -> (Map<String, Object>) o).filter(a -> a.get("id").equals("planner")).findFirst().orElseThrow();
        check("openai".equals(planner.get("icon")) && planner.get("status") == null, "codex agent icon and idle status: " + planner);
        var first = (Map<String, Object>) chats.get(0);
        check("bubble:b1".equals(first.get("key")) && Boolean.TRUE.equals(first.get("group")), "chats start with the main bubble");
        check("agent:lead".equals(((Map<String, Object>) chats.get(1)).get("key")), "followed by its lead");
        check(chats.size() == 4 + 9, "a row per bubble and per agent: " + chats.size());
        check("".equals(ui.get("effort")) && "".equals(ui.get("args")), "effort and args on every agent: " + ui);
        List<Object> providers = (List<Object>) state.get("providers");
        check(providers.size() == Providers.ALL.size(), "a providers row per CLI");
        var claudeRow = (Map<String, Object>) providers.getFirst();
        List<Object> efforts = (List<Object>) claudeRow.get("efforts"), models = (List<Object>) claudeRow.get("models");
        check("claude".equals(claudeRow.get("id")) && "Claude Code".equals(claudeRow.get("label")) && "claude".equals(claudeRow.get("icon"))
                && "".equals(((Map<String, Object>) efforts.getFirst()).get("value")) && efforts.stream().anyMatch(e -> "xhigh".equals(((Map<String, Object>) e).get("value")))
                && models.stream().anyMatch(m -> "opus".equals(((Map<String, Object>) m).get("value"))), "claude row: " + claudeRow);
        check(providers.stream().map(o -> ((Map<String, Object>) o).get("id")).toList().equals(List.of("claude", "codex", "opencode", "qwen")), "provider order");
        // opencode's own models arrive after launch; the next snapshot carries them.
        Providers.setOpencodeModels(List.of("opencode/big-pickle", "opencode/nemotron-3.5-lightning-free"));
        try {
            var later = rig.json(rig.get("/v1/state"));
            var opencodeRow = ((List<Object>) later.get("providers")).stream().map(o -> (Map<String, Object>) o).filter(r -> "opencode".equals(r.get("id"))).findFirst().orElseThrow();
            check(((List<Object>) opencodeRow.get("models")).stream().anyMatch(m -> "opencode/nemotron-3.5-lightning-free".equals(((Map<String, Object>) m).get("value"))),
                    "discovered opencode models reach the snapshot: " + opencodeRow);
        } finally {
            Providers.setOpencodeModels(List.of());
        }
        var settings = (Map<String, Object>) state.get("settings");
        check("pointbridge-dark".equals(settings.get("theme")) && "gravity".equals(settings.get("backdrop")) && settings.containsKey("discussionRounds"), "settings: " + settings);
        check(((Map<String, Object>) state.get("run")).get("busy") == Boolean.FALSE && state.containsKey("changes"), "run and changes present");
    }

    @SuppressWarnings("unchecked")
    static void chatSequences(Rig rig) throws Exception {
        String key = "agent:qa-dev";
        rig.get("/v1/state"); // baseline before posting
        rig.ui(() -> { for (int i = 0; i < 1990; i++) rig.app.conversations.post(key, "user", "m" + i, Conversations.Kind.TEXT, 0); return null; });
        var page = rig.json(rig.get("/v1/chat?key=" + key));
        List<Object> messages = (List<Object>) page.get("messages");
        check(messages.size() == 200 && Boolean.TRUE.equals(page.get("hasMore")), "default page of 200: " + messages.size());
        var last = (Map<String, Object>) messages.getLast();
        check(Long.valueOf(1989).equals(last.get("seq")) && "m1989".equals(last.get("text")), "last seq 1989: " + last);
        rig.ui(() -> { for (int i = 1990; i < 2040; i++) rig.app.conversations.post(key, "user", "m" + i, Conversations.Kind.TEXT, 0); return null; });
        page = rig.json(rig.get("/v1/chat?key=" + key + "&limit=500"));
        messages = (List<Object>) page.get("messages");
        var m1989 = messages.stream().map(o -> (Map<String, Object>) o).filter(m -> m.get("text").equals("m1989")).findFirst().orElseThrow();
        check(Long.valueOf(1989).equals(m1989.get("seq")), "a message keeps its seq after 40 older ones drop off: " + m1989.get("seq"));
        check(Long.valueOf(2039).equals(((Map<String, Object>) messages.getLast()).get("seq")), "newest seq 2039");
        page = rig.json(rig.get("/v1/chat?key=" + key + "&before=100&limit=10"));
        messages = (List<Object>) page.get("messages");
        check(messages.size() == 10 && Long.valueOf(90).equals(((Map<String, Object>) messages.getFirst()).get("seq"))
                && "m90".equals(((Map<String, Object>) messages.getFirst()).get("text")) && Boolean.TRUE.equals(page.get("hasMore")), "paging before seq 100");
        page = rig.json(rig.get("/v1/chat?key=" + key + "&before=45&limit=10"));
        messages = (List<Object>) page.get("messages");
        check(messages.size() == 5 && Long.valueOf(40).equals(((Map<String, Object>) messages.getFirst()).get("seq")) && Boolean.FALSE.equals(page.get("hasMore")), "oldest kept message is seq 40");
        check(rig.get("/v1/chat").statusCode() == 400, "key required");
    }

    @SuppressWarnings("unchecked")
    static void commands(Rig rig) throws Exception {
        var ok = rig.json(rig.post("/v1/bubble/rename", "{\"id\":\"b3\",\"name\":\"Core runtime\"}"));
        check(Boolean.TRUE.equals(ok.get("ok")) && "Renamed to “Core runtime”".equals(ok.get("message")), "rename: " + ok);
        check(rig.ui(() -> rig.app.layout.byId("b3").name).equals("Core runtime"), "rename applied on the UI thread");

        var added = rig.json(rig.post("/v1/agent/add", "{\"bubble\":\"b2\",\"name\":\"Reviewer\",\"provider\":\"codex\",\"model\":\"\",\"role\":\"Reviews.\"}"));
        String id = (String) ((Map<String, Object>) added.get("data")).get("id");
        check(Boolean.TRUE.equals(added.get("ok")) && rig.ui(() -> rig.app.layout.byId("b2").members.contains(id) && rig.app.agents.size() == 10), "agent added into UI team: " + added);
        check(rig.ui(() -> rig.app.overlays.blocking()) == Boolean.FALSE, "adding from the phone opens no editor on the desktop");

        var update = rig.json(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"claude\",\"model\":\"opus\",\"role\":\"Reviews code.\",\"effort\":\"xhigh\",\"args\":\"--add-dir '/tmp/x y'\"}"));
        check(Boolean.TRUE.equals(update.get("ok")) && rig.ui(() -> rig.app.agent(id).name().equals("Critic") && rig.app.agent(id).model().equals("opus")
                && rig.app.agent(id).effort().equals("xhigh") && rig.app.agent(id).args().equals("--add-dir '/tmp/x y'")), "update with effort and args: " + update);
        var keep = rig.json(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"claude\",\"model\":\"opus\",\"role\":\"Reviews code.\"}"));
        check(Boolean.TRUE.equals(keep.get("ok")) && rig.ui(() -> rig.app.agent(id).effort().equals("xhigh") && rig.app.agent(id).args().equals("--add-dir '/tmp/x y'")), "an update without effort/args keeps them");
        check(Boolean.TRUE.equals(rig.json(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"claude\",\"model\":\"opus\",\"role\":\"Reviews code.\",\"routes\":true}")).get("ok"))
                && rig.ui(() -> rig.app.agent(id).routes()), "routes can be switched on");
        rig.json(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"claude\",\"model\":\"opus\",\"role\":\"Reviews code.\"}"));
        check(rig.ui(() -> rig.app.agent(id).routes()), "an update without routes keeps it");
        check(Json.list(rig.json(rig.get("/v1/state")), "team", "agents").stream().anyMatch(a -> id.equals(Json.str(a, "id")) && Json.bool(a, "routes")), "the snapshot shows routes");
        check(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"claude\",\"routes\":\"yes\"}").statusCode() == 400, "routes must be a boolean");
        rig.json(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"claude\",\"model\":\"opus\",\"role\":\"Reviews code.\",\"routes\":false}"));
        check(rig.ui(() -> !rig.app.agent(id).routes()), "and off again");
        rig.json(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"qwen\",\"model\":\"\",\"role\":\"Reviews code.\"}"));
        check(rig.ui(() -> rig.app.agent(id).effort().isEmpty() && rig.app.agent(id).provider().equals("qwen")), "switching to a CLI without that effort clears it");
        check(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"codex\",\"effort\":\"ludicrous\"}").statusCode() == 400, "an effort the CLI lacks: 400");
        check(rig.post("/v1/agent/update", "{\"id\":\"" + id + "\",\"name\":\"Critic\",\"provider\":\"codex\",\"args\":\"'open\"}").statusCode() == 400, "unreadable args: 400");
        var withEffort = rig.json(rig.post("/v1/agent/add", "{\"name\":\"Coder\",\"provider\":\"opencode\",\"model\":\"opencode/big-pickle\",\"effort\":\"high\",\"args\":\"--auto\"}"));
        String coder = (String) ((Map<String, Object>) withEffort.get("data")).get("id");
        check(rig.ui(() -> rig.app.agent(coder).effort().equals("high") && rig.app.agent(coder).args().equals("--auto")), "add with effort and args");
        rig.json(rig.post("/v1/agent/remove", "{\"id\":\"" + coder + "\"}"));

        var drop = rig.json(rig.post("/v1/agent/drop", "{\"ids\":[\"" + id + "\"],\"bubble\":\"b1\",\"x\":10,\"y\":5}"));
        check(Boolean.TRUE.equals(drop.get("ok")) && rig.ui(() -> rig.app.layout.groupOf(id).id.equals("b1")), "drop into Management: " + drop);
        int bubbles = rig.ui(() -> rig.app.layout.bubbles.size());
        drop = rig.json(rig.post("/v1/agent/drop", "{\"ids\":[\"" + id + "\"],\"x\":400,\"y\":300}"));
        check(Boolean.TRUE.equals(drop.get("ok")) && rig.ui(() -> rig.app.layout.bubbles.size() == bubbles + 1 && rig.app.layout.groupOf(id).members.size() == 1), "drop in empty space starts a bubble: " + drop);
        String solo = rig.ui(() -> rig.app.layout.groupOf(id).id);
        rig.json(rig.post("/v1/agent/drop", "{\"ids\":[\"" + id + "\"],\"x\":-500,\"y\":-200}"));
        check(rig.ui(() -> rig.app.layout.groupOf(id).id.equals(solo) && rig.app.layout.byId(solo).x == -500), "carrying a whole bubble moves it");

        var lead = rig.json(rig.post("/v1/agent/lead", "{\"id\":\"ui-motion\"}"));
        check(Boolean.TRUE.equals(lead.get("ok")) && rig.ui(() -> rig.app.layout.lead(rig.app.layout.byId("b2")).equals("ui-motion")), "make lead: " + lead);
        var handOver = rig.json(rig.post("/v1/agent/lead", "{\"id\":\"ui-motion\",\"lead\":false}"));
        check(Boolean.TRUE.equals(handOver.get("ok")) && "UI lead now leads UI team".equals(handOver.get("message"))
                && rig.ui(() -> rig.app.layout.lead(rig.app.layout.byId("b2")).equals("ui") && new ArrayList<>(rig.app.layout.byId("b2").members).get(1).equals("ui-motion")), "lead:false hands the lead to the next member: " + handOver);
        var notLead = rig.json(rig.post("/v1/agent/lead", "{\"id\":\"ui-motion\",\"lead\":false}"));
        check(Boolean.TRUE.equals(notLead.get("ok")) && notLead.get("message") == null, "turning off a non-lead changes nothing");
        var backOn = rig.json(rig.post("/v1/agent/lead", "{\"id\":\"ui-motion\",\"lead\":true}"));
        check(Boolean.TRUE.equals(backOn.get("ok")) && rig.ui(() -> rig.app.layout.lead(rig.app.layout.byId("b2")).equals("ui-motion")), "lead:true makes it lead again");
        check(rig.post("/v1/agent/lead", "{\"id\":\"ui\",\"lead\":\"yes\"}").statusCode() == 400, "lead must be a boolean");
        var main = rig.json(rig.post("/v1/bubble/main", "{\"id\":\"b2\"}"));
        check(Boolean.TRUE.equals(main.get("ok")) && rig.ui(() -> rig.app.layout.root().id.equals("b2")), "make main: " + main);
        var loop = rig.json(rig.post("/v1/bubble/parent", "{\"id\":\"b2\",\"parent\":\"b1\"}"));
        check(Boolean.FALSE.equals(loop.get("ok")) && loop.get("error") instanceof String e && !e.isBlank(), "a parent loop is refused with the desktop's reason: " + loop);
        var grouped = rig.json(rig.post("/v1/bubble/group", "{\"ids\":[\"qa\",\"qa-dev\"],\"name\":\"Quality\"}"));
        check(Boolean.TRUE.equals(grouped.get("ok")) && rig.ui(() -> rig.app.layout.groupOf("qa").name.equals("Quality")), "group: " + grouped);
        var move = rig.json(rig.post("/v1/bubble/move", "{\"id\":\"b1\",\"x\":12.5,\"y\":-3}"));
        check(Boolean.TRUE.equals(move.get("ok")) && rig.ui(() -> rig.app.layout.byId("b1").x == 12.5f), "bubble move");
        check(Boolean.FALSE.equals(rig.json(rig.post("/v1/agent/remove", "{\"id\":\"ghost\"}")).get("ok")), "removing a missing agent is refused");
        check(rig.post("/v1/agent/drop", "{\"ids\":[],\"x\":1,\"y\":1}").statusCode() == 400, "drop needs ids");
        check(rig.post("/v1/agent/add", "{\"name\":\"X\",\"provider\":\"gpt\"}").statusCode() == 400, "unknown provider: 400");
        check(rig.post("/v1/agent/add", "{\"name\":\"X\",\"provider\":\"qwen\",\"effort\":\"high\"}").statusCode() == 400, "qwen has no effort: 400");

        var settings = rig.json(rig.post("/v1/settings", "{\"backdrop\":\"plain\",\"sounds\":\"quiet\",\"discussionRounds\":2,\"isolateRuns\":false,\"theme\":\"dracula\"}"));
        check(Boolean.TRUE.equals(settings.get("ok")) && rig.ui(() -> rig.app.backdrop == LiquidGlass.BACKDROP_PLAIN && rig.app.sounds == Sounds.QUIET
                && rig.app.discussionRounds == 2 && !rig.app.isolateRuns && Palette.current().id().equals("dracula")), "settings applied");
        rig.ui(() -> { Palette.apply(Palette.THEMES.getFirst()); return null; });
        check(rig.post("/v1/settings", "{\"backdrop\":\"lava\"}").statusCode() == 400, "unknown backdrop: 400");
        check(rig.post("/v1/settings", "{\"zoom\":2}").statusCode() == 400, "unknown setting: 400");

        var send = rig.json(rig.post("/v1/chat/send", "{\"key\":\"bubble:b1\",\"text\":\"  Ship it  \"}"));
        check(Boolean.TRUE.equals(send.get("ok")) && rig.sent.contains("bubble:b1=Ship it"), "chat send reaches the runner: " + rig.sent);
        check(Boolean.FALSE.equals(rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:ghost\",\"text\":\"hi\"}")).get("ok")), "missing chat refused");

        // A pasted chunk of reference code: it used to be refused over 20,000 characters, and must arrive whole.
        StringBuilder pasted = new StringBuilder("Have a look at this:\n");
        for (int i = 0; pasted.length() < 500_000; i++) pasted.append("\tfloat row").append(i).append(" = y + ").append(i).append(" * LINE;\n");
        String huge = pasted.toString();
        var big = rig.json(rig.post("/v1/chat/send", Json.write(Map.of("key", "bubble:b1", "text", huge))));
        check(Boolean.TRUE.equals(big.get("ok")) && rig.sent.contains("bubble:b1=" + huge.strip()),
                "a " + huge.length() + "-character paste reaches the runner byte for byte: " + big);
        // Past the ceiling it is refused, never cut.
        int over = RemoteServer.MESSAGE_CHARS + 1;
        var refused = rig.post("/v1/chat/send", Json.write(Map.of("key", "bubble:b1", "text", "x".repeat(over))));
        check(refused.statusCode() == 400, "over the ceiling: 400, not a quiet truncation (" + refused.statusCode() + ")");
        check(rig.sent.stream().noneMatch(m -> m.length() > over), "and nothing half of it was sent");

        // While agents work: team edits and sending go on; only a working agent can't be changed, and a message to it waits.
        rig.ui(() -> { rig.app.busy = true; rig.busyAgents.add("ui"); return null; });
        var renamed = rig.json(rig.post("/v1/bubble/rename", "{\"id\":\"b1\",\"name\":\"Still Management\"}"));
        check(Boolean.TRUE.equals(renamed.get("ok")), "renaming during a run: " + renamed);
        rig.json(rig.post("/v1/bubble/rename", "{\"id\":\"b1\",\"name\":\"Management\"}"));
        var busyEdit = rig.json(rig.post("/v1/agent/update", "{\"id\":\"ui\",\"name\":\"UI lead\",\"provider\":\"claude\"}"));
        check(Boolean.FALSE.equals(busyEdit.get("ok")) && String.valueOf(busyEdit.get("error")).contains("is working"), "a working agent can't be edited: " + busyEdit);
        var waits = rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:ui\",\"text\":\"and this\"}"));
        check(Boolean.TRUE.equals(waits.get("ok")) && Boolean.TRUE.equals(Json.at(waits, "data", "queued")) && rig.sent.contains("agent:ui=and this"), "a follow-up to a working agent is sent and waits: " + waits);
        var free = rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:core\",\"text\":\"meanwhile\"}"));
        check(Boolean.FALSE.equals(Json.at(free, "data", "queued")) && Json.at(free, "data", "delivered") == null, "a free agent starts at once: " + free);
        rig.deliveredTo = "agent:ui";
        var into = rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:ui\",\"text\":\"also the footer\"}"));
        check("running".equals(Json.str(into, "data", "delivered")) && Boolean.FALSE.equals(Json.at(into, "data", "queued")), "a message into the running turn says so: " + into);
        rig.deliveredTo = "";
        Map<String, Object> during = rig.json(rig.get("/v1/state"));
        check("j7".equals(Json.str(during, "run", "jobs", 0, "id")) && "ui".equals(Json.str(during, "run", "jobs", 0, "working", 0)) && "Tidy up".equals(Json.str(during, "run", "jobs", 0, "title")), "the snapshot lists jobs: " + Json.at(during, "run"));
        // Stop means interrupt in every shape, and says what it did; only mode "kill" ends the CLIs outright.
        var stopAgent = rig.json(rig.post("/v1/run/stop", "{\"agent\":\"ui\"}"));
        check(Boolean.TRUE.equals(stopAgent.get("ok")) && rig.sent.contains("interrupt agent ui")
                && String.valueOf(stopAgent.get("message")).startsWith("Interrupted ") && String.valueOf(stopAgent.get("message")).endsWith("'s turn.")
                && num(stopAgent.get("acted")) == 1, "an agent is interrupted by default: " + stopAgent);
        var killAgent = rig.json(rig.post("/v1/run/stop", "{\"agent\":\"ui\",\"mode\":\"kill\"}"));
        check(Boolean.TRUE.equals(killAgent.get("ok")) && rig.sent.contains("stop agent ui")
                && String.valueOf(killAgent.get("message")).startsWith("Force stopped ") && String.valueOf(killAgent.get("message")).endsWith("'s turn."), "or stopped outright: " + killAgent);
        check(Boolean.FALSE.equals(rig.json(rig.post("/v1/run/stop", "{\"agent\":\"core\"}")).get("ok")), "an idle agent is refused");
        var stopJob = rig.json(rig.post("/v1/run/stop", "{\"job\":\"j7\"}"));
        check(Boolean.TRUE.equals(stopJob.get("ok")) && rig.sent.contains("interrupt job j7")
                && "Interrupted the job — send a message to continue.".equals(stopJob.get("message"))
                && Boolean.FALSE.equals(rig.json(rig.post("/v1/run/stop", "{\"job\":\"j9\"}")).get("ok")), "interrupt one job: " + stopJob);
        check(Boolean.TRUE.equals(rig.json(rig.post("/v1/run/stop", "{\"job\":\"j7\",\"mode\":\"kill\"}")).get("ok")) && rig.sent.contains("stop job j7"), "kill one job");
        var stopChat = rig.json(rig.post("/v1/run/stop", "{\"key\":\"bubble:b1\"}"));
        check(Boolean.TRUE.equals(stopChat.get("ok")) && rig.sent.contains("interrupt chat bubble:b1") && num(stopChat.get("acted")) == 1, "interrupt what works in a chat: " + stopChat);
        check(rig.post("/v1/run/stop", "{\"key\":\"bubble:b1\",\"mode\":\"gently\"}").statusCode() == 400, "an unknown mode is a bad request");
        check(Boolean.TRUE.equals(rig.json(rig.post("/v1/run/stop", "{\"mode\":\"interrupt\"}")).get("ok")) && rig.sent.contains("interrupt job j7"), "everything can be interrupted too");
        rig.sent.clear();
        var stopAll = rig.json(rig.post("/v1/run/stop", "{}"));
        check(Boolean.TRUE.equals(stopAll.get("ok")) && !rig.sent.contains("stop") && rig.sent.contains("interrupt job j7")
                && "Interrupted the job — send a message to continue.".equals(stopAll.get("message")), "an empty body interrupts, it never kills: " + stopAll + " " + rig.sent);
        var killAll = rig.json(rig.post("/v1/run/stop", "{\"mode\":\"kill\"}"));
        check(Boolean.TRUE.equals(killAll.get("ok")) && rig.sent.contains("stop") && "Force stopped everything.".equals(killAll.get("message")), "killing everything asks for it: " + killAll);
        rig.ui(() -> { rig.app.busy = false; rig.busyAgents.clear(); return null; });
    }

    static void events(Rig rig) throws Exception {
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        HttpResponse<Stream<String>> response = HTTP.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/events")).header("Authorization", "Bearer " + TOKEN).build(),
                HttpResponse.BodyHandlers.ofLines());
        check(response.statusCode() == 200 && response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"), "event stream opens");
        Thread reader = Thread.ofVirtual().start(() -> {
            try { response.body().forEach(lines::add); } catch (RuntimeException ignored) { /* closed at the end of the test */ }
        });
        check(waitFor(lines, "event: state") != null, "first event is the state");
        String data = lines.poll(5, TimeUnit.SECONDS);
        check(data != null && data.startsWith("data: {") && data.contains("\"team\""), "state data: " + data);
        check(rig.server.phones() == 1, "one phone connected");

        rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:ui\",\"text\":\"Tighten the tabs\"}"));
        check(waitFor(lines, "event: messages") != null, "a messages event follows a send");
        data = lines.poll(5, TimeUnit.SECONDS);
        check(data != null && data.contains("\"key\":\"agent:ui\"") && data.contains("Tighten the tabs"), "messages data: " + data);

        rig.ui(() -> { rig.app.activity.add(new GpuWorkspace.Activity("ui", "edit", "Edited src/Ui.java", "src/Ui.java", System.currentTimeMillis(), 0)); return null; });
        check(waitFor(lines, "event: activity") != null, "activity event");
        rig.ui(() -> { rig.app.log.add(new GpuWorkspace.LogLine("ui", "hello output", 0)); rig.app.busy = true; rig.app.status = "Running"; return null; });
        String next = waitForAny(lines, "event: output", "event: run");
        check(next != null, "output or run event");
        check(waitFor(lines, next.equals("event: output") ? "event: run" : "event: output") != null, "both output and run events arrive");
        rig.ui(() -> { rig.app.busy = false; return null; });
        check(waitFor(lines, "event: run") != null, "run end event");
        Thread.sleep(700);
        lines.clear();
        rig.ui(() -> { rig.app.layout.positions.get("lead").x += 40; return null; });
        check("event: positions".equals(waitForAny(lines, "event: state", "event: positions")), "movement alone sends a positions event, not the state");
        data = lines.poll(5, TimeUnit.SECONDS);
        check(data != null && data.startsWith("data: {\"agents\":{") && data.contains("\"lead\":["), "positions data: " + data);
        check("null".equals(rig.get("/v1/changes").body()), "no scan yet: changes is null");

        rig.server.resetPairing(); // disconnects every phone
        long until = System.currentTimeMillis() + 5000;
        while (rig.server.phones() > 0 && System.currentTimeMillis() < until) Thread.sleep(20);
        check(rig.server.phones() == 0, "reset pairing drops the stream");
        check(rig.get("/v1/hello").statusCode() == 401, "the old token stops working");
        reader.interrupt();
        // Put the test token back for the remaining checks.
        var field = RemoteServer.class.getDeclaredField("token");
        field.setAccessible(true);
        field.set(rig.server, TOKEN);
    }

    static String waitFor(BlockingQueue<String> lines, String wanted) throws InterruptedException {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            String line = lines.poll(200, TimeUnit.MILLISECONDS);
            if (wanted.equals(line)) return line;
        }
        return null;
    }

    static String waitForAny(BlockingQueue<String> lines, String... wanted) throws InterruptedException {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            String line = lines.poll(200, TimeUnit.MILLISECONDS);
            if (line != null && Arrays.asList(wanted).contains(line)) return line;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static void files(Rig rig) throws Exception {
        Path root = Files.createTempDirectory("pointbridge-remote-files-");
        Path outside = Files.createTempDirectory("pointbridge-remote-outside-");
        try {
            Files.createDirectories(root.resolve("src"));
            Files.writeString(root.resolve("src/Hello.java"), "class Hello {\n    // hi\n    String s = \"x\";\n}\n");
            Files.writeString(root.resolve("notes.md"), "# Notes\n");
            Files.createDirectories(root.resolve(".pointbridge"));
            Files.writeString(root.resolve(".pointbridge/remote.properties"), "token=secret\n");
            Files.writeString(root.resolve("backup~"), "old");
            Files.write(root.resolve("logo.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 1, 2});
            Files.write(root.resolve("blob.bin"), new byte[]{1, 0, 2});
            Files.writeString(outside.resolve("secret.txt"), "secret");
            Files.createSymbolicLink(root.resolve("escape"), outside);
            Files.createSymbolicLink(root.resolve("escape.txt"), outside.resolve("secret.txt"));
            Files.createSymbolicLink(root.resolve("inside.txt"), root.resolve("notes.md"));
            rig.ui(() -> { rig.app.repo = root.toString(); return null; });

            var listing = rig.json(rig.get("/v1/files"));
            List<Object> entries = (List<Object>) listing.get("entries");
            List<Object> names = entries.stream().map(e -> ((Map<String, Object>) e).get("name")).toList();
            check(names.getFirst().equals("src") && !names.contains(".pointbridge") && !names.contains("backup~") && names.contains("notes.md") && names.contains("inside.txt"),
                    "listing: folders first, hidden and backups skipped: " + names);
            check(!names.contains("escape") && !names.contains("escape.txt"), "symlinks out of the project aren't listed: " + names);

            var file = rig.json(rig.get("/v1/file?path=src/Hello.java"));
            List<Object> fileLines = (List<Object>) file.get("lines"), spans = (List<Object>) file.get("spans"), markers = (List<Object>) file.get("markers");
            check("JAVA".equals(file.get("lang")) && fileLines.size() == 5 && spans.size() == 5 && markers.size() == 5, "file lines, spans and markers: " + file.get("lang") + " " + fileLines.size());
            List<Object> first = (List<Object>) spans.getFirst();
            check(first.size() >= 3 && Long.valueOf(0).equals(first.get(0)) && Long.valueOf(5).equals(first.get(1)) && Long.valueOf(1).equals(first.get(2)), "“class” is a keyword span: " + first);
            check(((List<Object>) spans.get(1)).contains(6L), "the comment line has a comment span: " + spans.get(1));
            var png = rig.json(rig.get("/v1/file?path=logo.png"));
            check(Boolean.TRUE.equals(png.get("image")) && Boolean.TRUE.equals(png.get("binary")) && ((List<Object>) png.get("lines")).isEmpty(), "images are binary with no lines");
            check(Boolean.TRUE.equals(rig.json(rig.get("/v1/file?path=blob.bin")).get("binary")), "NUL byte means binary");
            HttpResponse<String> raw = rig.get("/v1/raw?path=logo.png");
            check(raw.statusCode() == 200 && raw.headers().firstValue("Content-Type").orElse("").equals("image/png"), "raw image");
            check(rig.get("/v1/raw?path=notes.md").statusCode() == 415, "raw is for images only");
            check(rig.json(rig.get("/v1/file?path=inside.txt")).get("lines") instanceof List, "a symlink inside the project is readable");

            for (String bad : List.of("../etc/passwd", "/etc/passwd", "src/../../x", ".pointbridge/remote.properties", "escape/secret.txt", "escape.txt", "src%5C..%5C..%5Cx"))
                check(rig.get("/v1/file?path=" + bad.replace("/", "%2F")).statusCode() == 403, "refused: " + bad);
            check(rig.get("/v1/files?path=escape").statusCode() == 403, "listing through a symlink out of the project is refused");
            check(rig.get("/v1/file?path=missing.txt").statusCode() == 404, "missing file: 404");
            check(rig.get("/v1/file?path=src").statusCode() == 400, "a folder is not a file");
            check(rig.get("/v1/diff?path=src/Hello.java").statusCode() == 404, "no scanned changes: 404");
        } finally {
            for (Path dir : List.of(root, outside)) {
                try (Stream<Path> walk = Files.walk(dir)) { walk.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
            }
        }
    }
}
