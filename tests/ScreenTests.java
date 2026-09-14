import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Screen watching and control for the phone (REMOTE.md, Screen): the H.264 relay (late joins start at SPS, PPS and an
 * IDR; slow viewers skip ahead to the next IDR), input validation, typing and the joystick's integration, the share's
 * start and stop, and the endpoints, which refuse everything while the switch is off. A fake capture and a recording
 * input device stand in for the helpers, so nothing here touches the screen, the portal or /dev/uinput.
 */
public class ScreenTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        nalParsing();
        relayLateJoin();
        relayConfigInsertion();
        relayBacklog();
        inputEvents();
        typing();
        stickMath();
        stickGlide();
        share();
        endpoints();
        System.out.println("PASS: NAL parsing, relay late join and config, backlog skipping, input events, keys with and without down, typing, stick speed curve, integration and dead-man, share start/stop, screen endpoints and the switch");
    }

    // ── Synthetic H.264 ───────────────────────────────────────────────────

    static byte[] nal(int type, int... payload) {
        byte[] out = new byte[5 + payload.length];
        out[3] = 1;
        out[4] = (byte) (0x60 | type);
        for (int i = 0; i < payload.length; i++) out[5 + i] = (byte) payload[i];
        return out;
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.writeBytes(p);
        return out.toByteArray();
    }

    static final byte[] AUD = {0, 0, 0, 1, 9, (byte) 0xF0};
    static final byte[] SPS = nal(7, 0x42, 0xc0, 0x1f), PPS = nal(8, 0xce, 0x3c, 0x80);

    static byte[] idr(int n) { return concat(AUD, SPS, PPS, nal(5, 0x88, n)); }
    static byte[] p(int n) { return concat(AUD, nal(1, 0x9a, n)); }

    static List<Integer> types(byte[] b) {
        List<Integer> out = new ArrayList<>();
        for (int[] r : ScreenRelay.nals(b)) out.add(b[r[0]] & 0x1f);
        return out;
    }

    /** The marker byte synthetic slices carry, to follow frames through the relay. */
    static int frameNo(byte[] b) {
        List<int[]> nals = ScreenRelay.nals(b);
        int[] last = nals.getLast();
        return b[last[1] - 1] & 0xff;
    }

    static void nalParsing() {
        byte[] mixed = concat(new byte[]{0, 0, 1, 9, (byte) 0xF0}, nal(7, 1, 2), new byte[]{0, 0, 1, 0x65, 7, 7});
        check(types(mixed).equals(List.of(9, 7, 5)), "3- and 4-byte start codes: " + types(mixed));
        List<int[]> ranges = ScreenRelay.nals(mixed);
        check(ranges.get(1)[1] - ranges.get(1)[0] == 3, "a NAL excludes the next start code's zeros");
        check(ScreenRelay.nals(new byte[]{1, 2, 3}).isEmpty(), "no start code, no NALs");
    }

    static void relayLateJoin() throws Exception {
        ScreenRelay relay = new ScreenRelay();
        ScreenRelay.Viewer early = relay.join();
        relay.accept(p(1)); // before any IDR: nothing to decode yet
        check(early.queued() == 0 && !early.started(), "a viewer waits for the first IDR");
        relay.accept(idr(2));
        relay.accept(p(3));
        relay.accept(p(4));
        byte[] first = early.take(100);
        check(types(first).equals(List.of(9, 7, 8, 5)) && frameNo(first) == 2, "first unit is AUD, SPS, PPS, IDR: " + types(first));
        check(frameNo(early.take(100)) == 3 && frameNo(early.take(100)) == 4, "then frames in order");

        ScreenRelay.Viewer late = relay.join();
        check(late.queued() == 3, "a late viewer gets the whole GOP so far");
        byte[] lateFirst = late.take(100);
        check(types(lateFirst).subList(0, 4).equals(List.of(9, 7, 8, 5)) && frameNo(lateFirst) == 2, "late join starts at SPS, PPS and the IDR");
        check(frameNo(late.take(100)) == 3 && frameNo(late.take(100)) == 4, "late join replays the frames since the IDR");
        relay.accept(p(5));
        check(frameNo(late.take(100)) == 5 && frameNo(early.take(100)) == 5, "both get live frames");

        relay.accept(idr(6));
        ScreenRelay.Viewer third = relay.join();
        check(third.queued() == 1 && frameNo(third.take(100)) == 6, "a new IDR resets the cached GOP");

        byte[] noAud = concat(nal(1, 0x9a, 7));
        relay.accept(noAud);
        byte[] fixed = third.take(100);
        check(types(fixed).equals(List.of(9, 1)), "a unit without a delimiter gets one: " + types(fixed));

        relay.leave(early);
        check(early.closed() || early.queued() > 0, "leaving closes the viewer");
        relay.closeAll();
        check(!relay.hasPicture() && relay.viewers() == 0, "closeAll forgets the stream");
        while (late.take(10) != null) { }
        check(late.closed(), "a closed viewer drains then reports closed");
    }

    static void relayConfigInsertion() throws Exception {
        ScreenRelay relay = new ScreenRelay();
        relay.accept(concat(AUD, SPS, PPS)); // parameter sets alone, then a bare IDR
        ScreenRelay.Viewer v = relay.join();
        relay.accept(concat(AUD, nal(5, 0x88, 9)));
        byte[] first = v.take(100);
        check(types(first).equals(List.of(9, 7, 8, 5)), "SPS and PPS are put in front of a bare IDR: " + types(first));
    }

    static void relayBacklog() throws Exception {
        ScreenRelay relay = new ScreenRelay();
        ScreenRelay.Viewer slow = relay.join(), fast = relay.join();
        relay.accept(idr(1));
        fast.take(100);
        int frame = 2;
        for (int i = 0; i < ScreenRelay.BACKLOG_UNITS + 5; i++) {
            relay.accept(p(frame++ & 0x7f));
            fast.take(100);
        }
        check(slow.skipped > 0 && !slow.started() && slow.queued() == 0, "a viewer past the backlog drops it and waits: skipped " + slow.skipped + ", queued " + slow.queued());
        relay.accept(p(3));
        check(slow.queued() == 0, "no P frames until the next IDR");
        relay.accept(idr(99));
        byte[] resumed = slow.take(100);
        check(types(resumed).subList(0, 4).equals(List.of(9, 7, 8, 5)) && frameNo(resumed) == 99, "it resumes at the next IDR with SPS and PPS");
        check(fast.skipped == 0, "a viewer that keeps up never skips");
    }

    // ── Input ─────────────────────────────────────────────────────────────

    static final class Recorder implements ScreenInput.Device {
        final List<String> events = new CopyOnWriteArrayList<>();
        public void move(int dx, int dy) { events.add("move " + dx + " " + dy); }
        public void moveTo(int x, int y) { events.add("to " + x + " " + y); }
        public void wheel(int v, int h) { events.add("wheel " + v + " " + h); }
        public void button(int code, boolean down) { events.add("button " + code + " " + (down ? 1 : 0)); }
        public void key(int code, boolean down) { events.add("key " + code + " " + (down ? 1 : 0)); }
    }

    static Map<String, Object> event(String json) { return Json.object(json); }

    static void inputEvents() {
        Recorder r = new Recorder();
        ScreenInput in = new ScreenInput(r);
        for (int i = 0; i < 3; i++) check(in.apply(event("{\"t\":\"move\",\"dx\":0.4,\"dy\":-0.4}")), "move applies");
        check(r.events.equals(List.of("move 1 -1")), "fractions carry into whole moves: " + r.events);
        r.events.clear();

        in.apply(event("{\"t\":\"wheel\",\"dy\":1.5}"));
        in.apply(event("{\"t\":\"wheel\",\"dx\":-0.25}"));
        check(r.events.equals(List.of("wheel -180 0", "wheel 0 -30")), "dy > 0 scrolls down (negative wheel), 120 units a notch: " + r.events);
        r.events.clear();

        in.apply(event("{\"t\":\"to\",\"x\":0.5,\"y\":2}"));
        check(r.events.equals(List.of("to 32768 65535")), "absolute positions scale to 0..65535 and clamp: " + r.events);
        r.events.clear();

        check(in.apply(event("{\"t\":\"button\",\"b\":\"left\",\"down\":true}")), "button applies");
        check(in.holding(), "a pressed button is held");
        check(in.apply(event("{\"t\":\"key\",\"key\":\"KEY_LEFTMETA\",\"down\":true}")), "key down applies");
        in.release();
        check(r.events.equals(List.of("button 272 1", "key 125 1", "button 272 0", "key 125 0")) && !in.holding(), "release lets go of everything: " + r.events);
        r.events.clear();

        in.apply(event("{\"t\":\"key\",\"key\":\"KEY_A\",\"mods\":[\"ctrl\",\"shift\"]}"));
        check(r.events.equals(List.of("key 29 1", "key 42 1", "key 30 1", "key 30 0", "key 42 0", "key 29 0")), "a chord holds, taps and releases in reverse: " + r.events);
        r.events.clear();

        in.apply(event("{\"t\":\"key\",\"key\":\"KEY_LEFTCTRL\",\"down\":true}"));
        in.apply(event("{\"t\":\"key\",\"key\":\"KEY_C\",\"mods\":[\"ctrl\"]}"));
        in.apply(event("{\"t\":\"key\",\"key\":\"KEY_LEFTCTRL\",\"down\":false}"));
        check(r.events.equals(List.of("key 29 1", "key 46 1", "key 46 0", "key 29 0")), "a modifier already held isn't pressed again: " + r.events);
        r.events.clear();

        String[] bad = {"{\"t\":\"nope\"}", "{\"t\":\"key\",\"key\":\"KEY_NOPE\"}", "{\"t\":\"key\",\"key\":\"KEY_A\",\"mods\":[\"hyper\"]}",
                "{\"t\":\"button\",\"b\":\"left\"}", "{\"t\":\"button\",\"b\":\"side\",\"down\":true}", "{\"t\":\"move\",\"dx\":1}",
                "{\"t\":\"stick\",\"x\":\"1\",\"y\":0}", "{\"t\":\"text\",\"text\":\"\"}", "{}"};
        for (String b : bad) check(!in.apply(event(b)), "skipped: " + b);
        check(r.events.isEmpty(), "skipped events do nothing: " + r.events);
        check(ScreenInput.KEYS.get("KEY_F12") == 88 && ScreenInput.KEYS.get("KEY_ENTER") == 28 && ScreenInput.KEYS.get("KEY_F13") == 183, "key table");
    }

    static void typing() {
        Recorder r = new Recorder();
        ScreenInput in = new ScreenInput(r);
        check(in.apply(event("{\"t\":\"text\",\"text\":\"Hi!\\né\"}")), "text applies");
        check(r.events.equals(List.of("key 42 1", "key 35 1", "key 35 0", "key 42 0", "key 23 1", "key 23 0",
                "key 42 1", "key 2 1", "key 2 0", "key 42 0", "key 28 1", "key 28 0")), "US typing with shift, Enter for newline, é skipped: " + r.events);
        r.events.clear();
        in.apply(event("{\"t\":\"text\",\"text\":\"" + "a".repeat(1200) + "\"}"));
        long presses = r.events.stream().filter(e -> e.endsWith(" 1")).count();
        check(presses == ScreenInput.TEXT_MAX, "text is capped at 1000 characters: " + presses);
    }

    static void stickMath() {
        double[] full = ScreenInput.velocity(1, 0), half = ScreenInput.velocity(0, -.5), diag = ScreenInput.velocity(1, 1);
        check(Math.abs(full[0] - 2400) < 1e-9 && full[1] == 0, "full deflection is 2400 px/s");
        check(Math.abs(half[1] + 600) < 1e-9, "half deflection is a quarter of the speed, upward");
        check(Math.abs(Math.hypot(diag[0], diag[1]) - 2400) < 1e-6 && Math.abs(diag[0] - diag[1]) < 1e-9, "a corner is clamped to full speed along the diagonal");
        check(ScreenInput.velocity(0, 0)[0] == 0, "centred stick is still");

        Recorder r = new Recorder();
        ScreenInput in = new ScreenInput(r, false);
        in.apply(event("{\"t\":\"stick\",\"x\":0.1,\"y\":0}")); // 24 px/s
        double t0 = ScreenInput.now();
        int total = 0;
        for (int i = 1; i <= 24; i++) total += in.step(t0 + i / 120.0 * 0.01, 1 / 120.0)[0];
        check(total == 4, "sub-pixel carry adds up (0.2 px a step over 24 steps is 4 px): " + total);
        int[] late = in.step(t0 + ScreenInput.STICK_TIMEOUT + .05, 1 / 120.0);
        check(late[0] == 0 && late[1] == 0, "the stick stops 300 ms after its last event");
        in.close();
    }

    static void stickGlide() throws Exception {
        Recorder r = new Recorder();
        ScreenInput in = new ScreenInput(r);
        long end = System.nanoTime() + 250_000_000L;
        while (System.nanoTime() < end) {
            in.apply(event("{\"t\":\"stick\",\"x\":1,\"y\":0}"));
            Thread.sleep(50);
        }
        Thread.sleep(450);
        int moved = r.events.stream().mapToInt(e -> Integer.parseInt(e.split(" ")[1])).sum();
        check(moved > 400 && moved < 1500, "the glide moves about 2400 px/s for a quarter second plus the dead-man: " + moved);
        int count = r.events.size();
        Thread.sleep(200);
        check(r.events.size() == count, "then it stops by itself");
        check(r.events.stream().allMatch(e -> e.startsWith("move ") && e.endsWith(" 0")), "horizontal only");
        in.close();
    }

    // ── Share ─────────────────────────────────────────────────────────────

    /** A capture that writes whatever the test pushes, framed like the helper does. */
    static final class FakeBackend implements ScreenShare.Backend {
        volatile boolean permitted = true;
        volatile String probe;
        final Recorder device = new Recorder();
        final List<FakeCapture> captures = new CopyOnWriteArrayList<>();
        volatile int lastMax;

        public ScreenShare.Capture capture(int max, Consumer<Map<String, Object>> events) throws IOException {
            lastMax = max;
            FakeCapture c = new FakeCapture();
            captures.add(c);
            events.accept(Json.object("{\"event\":\"ready\",\"width\":2560,\"height\":1600}"));
            return c;
        }

        public String probe() { return probe; }
        public boolean permitted() { return permitted; }
        public ScreenInput.Device inputDevice() { return device; }
        public int[] setup() { return new int[]{2560, 1600}; }
    }

    static final class FakeCapture implements ScreenShare.Capture {
        final PipedInputStream in = new PipedInputStream(1 << 20);
        final DataOutputStream out;
        volatile boolean alive = true;

        FakeCapture() throws IOException { out = new DataOutputStream(new PipedOutputStream(in)); }

        void unit(byte[] au) throws IOException {
            synchronized (out) {
                out.writeInt(au.length);
                out.write(au);
                out.flush();
            }
        }

        public InputStream frames() { return in; }
        public boolean alive() { return alive; }
        public void stop() {
            alive = false;
            try { out.close(); } catch (IOException ignored) { }
        }
    }

    static void waitFor(java.util.function.BooleanSupplier condition, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > until) throw new AssertionError("timed out: " + what);
            Thread.sleep(10);
        }
    }

    static void share() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.permitted = false;
        ScreenShare share = new ScreenShare(backend, null);
        List<String> notices = new CopyOnWriteArrayList<>();
        share.notifier = notices::add;
        waitFor(() -> share.reason() == null || share.reason().contains("Set up"), "probe");
        check(!share.ready() && share.reason().contains("Set up screen sharing"), "without the permission it isn't ready: " + share.reason());
        try {
            share.watch(1920);
            throw new AssertionError("watching without permission must fail");
        } catch (ScreenShare.Unavailable expected) {
            check(expected.getMessage().contains("Set up"), "the reason reaches the phone");
        }
        check(backend.captures.isEmpty(), "no capture starts without the permission");

        backend.permitted = true;
        check(share.ready(), "ready once permitted");
        CompletableFuture<ScreenRelay.Viewer> watching = CompletableFuture.supplyAsync(() -> {
            try { return share.watch(1280); } catch (ScreenShare.Unavailable e) { throw new CompletionException(e); }
        });
        waitFor(() -> !backend.captures.isEmpty(), "capture started");
        check(backend.lastMax == 1280, "max reaches the capture");
        FakeCapture capture = backend.captures.getFirst();
        capture.unit(idr(1));
        capture.unit(p(2));
        ScreenRelay.Viewer viewer = watching.get(5, TimeUnit.SECONDS);
        check(types(viewer.take(1000)).subList(0, 4).equals(List.of(9, 7, 8, 5)), "the viewer starts at the IDR");
        check(share.live() && share.viewers() == 1 && share.session() && share.width() == 2560, "live, one viewer, a session, the captured size");
        check(notices.size() == 1, "one desktop notification per session: " + notices);

        ScreenInput input = share.input();
        input.apply(event("{\"t\":\"key\",\"key\":\"KEY_LEFTSHIFT\",\"down\":true}"));
        check(share.control(), "input marks control");
        share.leave(viewer);
        check(backend.device.events.getLast().equals("key 42 0"), "the last viewer leaving releases held keys: " + backend.device.events);
        check(share.live(), "the capture keeps running for a while after the last viewer");

        ScreenRelay.Viewer again = share.watch(1280);
        check(backend.captures.size() == 1 && again.queued() >= 1, "a quick return reuses the running capture and its GOP");
        share.stop();
        check(!share.live() && again.take(100) != null, "stop ends the capture; queued frames drain");
        while (again.take(20) != null) { }
        check(again.closed(), "then the viewer is closed");

        capture = null;
        CompletableFuture<ScreenRelay.Viewer> failing = CompletableFuture.supplyAsync(() -> {
            try { return share.watch(1920); } catch (ScreenShare.Unavailable e) { throw new CompletionException(e); }
        });
        waitFor(() -> backend.captures.size() == 2, "second capture");
        backend.captures.get(1).stop(); // the helper dies before any picture
        try {
            failing.get(5, TimeUnit.SECONDS);
            throw new AssertionError("a capture that dies must fail the watch");
        } catch (ExecutionException expected) {
            check(expected.getCause() instanceof ScreenShare.Unavailable, "the failure is reported as unavailable");
        }
        share.close();
    }

    // ── Endpoints ─────────────────────────────────────────────────────────

    static void endpoints() throws Exception {
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            for (String path : List.of("/v1/screen/stream", "/v1/screen/stop", "/v1/screen/input")) {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(rig.base + path)).header("Authorization", "Bearer " + RemoteTests.TOKEN).timeout(Duration.ofSeconds(5));
                if (!path.endsWith("stream")) b.POST(HttpRequest.BodyPublishers.ofString("{\"t\":\"release\"}\n"));
                int status = http.send(b.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
                check(status == 403, path + " is 403 while the switch is off: " + status);
            }
            Map<String, Object> screen = (Map<String, Object>) rig.json(rig.get("/v1/state")).get("screen");
            check(Boolean.FALSE.equals(screen.get("enabled")) && Boolean.FALSE.equals(screen.get("ready")) && screen.get("reason") != null, "snapshot: off, not ready, with a reason: " + screen);
            check(rig.get("/v1/screen/stream", "wrong").statusCode() == 401, "the token still comes first");

            FakeBackend backend = new FakeBackend();
            rig.server.screenBackend = backend;
            rig.ui(() -> { rig.server.setScreenEnabled(true); return null; });
            waitFor(() -> {
                try {
                    Map<String, Object> s = (Map<String, Object>) rig.json(rig.get("/v1/state")).get("screen");
                    return Boolean.TRUE.equals(s.get("ready"));
                } catch (Exception e) {
                    return false;
                }
            }, "screen ready in the snapshot");

            // The stream: the capture pushes an IDR and frames; the phone reads AUD, SPS, PPS, IDR first.
            CompletableFuture<HttpResponse<InputStream>> response = http.sendAsync(HttpRequest.newBuilder(URI.create(rig.base + "/v1/screen/stream?max=1280"))
                    .header("Authorization", "Bearer " + RemoteTests.TOKEN).build(), HttpResponse.BodyHandlers.ofInputStream());
            waitFor(() -> !backend.captures.isEmpty(), "stream starts a capture");
            FakeCapture capture = backend.captures.getFirst();
            capture.unit(idr(1));
            HttpResponse<InputStream> stream = response.get(5, TimeUnit.SECONDS);
            check(stream.statusCode() == 200 && stream.headers().firstValue("Content-Type").orElse("").equals("video/h264"), "200 video/h264");
            check(stream.headers().firstValue("X-Screen-Width").orElse("").equals("2560"), "X-Screen-Width");
            capture.unit(p(2));
            InputStream body = stream.body();
            byte[] expected = concat(idr(1), p(2));
            byte[] got = body.readNBytes(expected.length);
            check(Arrays.equals(got, expected), "the stream carries the access units as they are");
            Map<String, Object> live = (Map<String, Object>) rig.json(rig.get("/v1/state")).get("screen");
            check(Boolean.TRUE.equals(live.get("live")) && ((Number) live.get("viewers")).intValue() == 1, "snapshot: live with one viewer: " + live);

            // Input: a streamed body of events, applied as they come; held keys are released at the end.
            String lines = "{\"t\":\"key\",\"key\":\"KEY_LEFTMETA\",\"down\":true}\n{\"t\":\"text\",\"text\":\"ab\"}\nnot json\n{\"t\":\"wheel\",\"dy\":-1}\n";
            HttpResponse<String> input = http.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/screen/input")).header("Authorization", "Bearer " + RemoteTests.TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString(lines)).build(), HttpResponse.BodyHandlers.ofString());
            Map<String, Object> result = rig.json(input);
            check(((Number) result.get("applied")).intValue() == 3 && ((Number) result.get("skipped")).intValue() == 1, "applied and skipped counts: " + result);
            List<String> ev = backend.device.events;
            check(ev.getFirst().equals("key 125 1") && ev.contains("key 30 1") && ev.contains("wheel 120 0") && ev.getLast().equals("key 125 0"), "input reached the device and the held key was released: " + ev);

            // Turning the switch off ends the stream and refuses again.
            rig.ui(() -> { rig.server.setScreenEnabled(false); return null; });
            long until = System.currentTimeMillis() + 5000;
            int read;
            byte[] buffer = new byte[4096];
            try {
                while ((read = body.read(buffer)) >= 0 && System.currentTimeMillis() < until) { }
            } catch (IOException ignored) {
                // closed by the server
            }
            check(System.currentTimeMillis() < until, "the stream ends when the switch goes off");
            check(http.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/screen/stop")).header("Authorization", "Bearer " + RemoteTests.TOKEN)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 403, "stop is refused while off");

            rig.ui(() -> { rig.server.setScreenEnabled(true); return null; });
            check(http.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/screen/stop")).header("Authorization", "Bearer " + RemoteTests.TOKEN)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 200, "stop answers ok while on");
        }
    }
}
