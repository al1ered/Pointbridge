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
        phoneNotices();
        share();
        streamParams();
        pointerRegion();
        endpoints();
        captureHelper();
        System.out.println("PASS: NAL parsing, relay late join and config, backlog skipping, input events, keys with and without down, typing, stick speed curve and pointer speeds, integration and dead-man, phone notifications (sessions, grace, rate limit, trust), share start/stop, stream quality and frame rate, screen endpoints and the switch, capture helper sources and stream at 15, 30 and 60 fps");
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
        double top = ScreenInput.PointerSpeed.NORMAL.topSpeed;
        double[] full = ScreenInput.velocity(1, 0, top), half = ScreenInput.velocity(0, -.5, top), diag = ScreenInput.velocity(1, 1, top);
        check(top == 900 && Math.abs(full[0] - 900) < 1e-9 && full[1] == 0, "full deflection is 900 px/s at Normal");
        check(Math.abs(half[1] + 900 * Math.pow(.5, 2.5)) < 1e-9 && half[1] > -160, "half deflection is under a fifth of the speed (about 159 px/s), upward: " + half[1]);
        check(Math.abs(ScreenInput.velocity(.1, 0, top)[0] - 900 * Math.pow(.1, 2.5)) < 1e-9 && ScreenInput.velocity(.1, 0, top)[0] < 3, "a light touch creeps (under 3 px/s)");
        check(Math.abs(Math.hypot(diag[0], diag[1]) - 900) < 1e-6 && Math.abs(diag[0] - diag[1]) < 1e-9, "a corner is clamped to full speed along the diagonal");
        check(ScreenInput.velocity(0, 0, top)[0] == 0, "centred stick is still");
        check(ScreenInput.PointerSpeed.parse("FAST") == ScreenInput.PointerSpeed.FAST && ScreenInput.PointerSpeed.parse("nonsense") == ScreenInput.PointerSpeed.NORMAL
                && ScreenInput.PointerSpeed.SLOW.topSpeed < top && ScreenInput.PointerSpeed.FAST.topSpeed > top, "pointer speeds parse, Normal by default");

        Recorder r = new Recorder();
        ScreenInput in = new ScreenInput(r, false);
        in.apply(event("{\"t\":\"stick\",\"x\":0.4,\"y\":0}"));
        double t0 = ScreenInput.now(), expected = ScreenInput.velocity(.4, 0, top)[0] * 24 / 120.0;
        int total = 0;
        for (int i = 1; i <= 24; i++) total += in.step(t0 + i / 120.0 * 0.01, 1 / 120.0)[0];
        check(Math.abs(total - Math.floor(expected)) <= 1, "sub-pixel carry adds up (" + expected + " px over 24 steps): " + total);

        in.apply(event("{\"t\":\"stick\",\"x\":1,\"y\":0,\"speed\":0.5}"));
        int halfSpeed = 0;
        for (int i = 1; i <= 12; i++) halfSpeed += in.step(ScreenInput.now(), 1 / 120.0)[0];
        check(Math.abs(halfSpeed - 45) <= 1, "speed 0.5 halves the stick (450 px/s for 0.1 s): " + halfSpeed);
        in.apply(event("{\"t\":\"stick\",\"x\":1,\"y\":0,\"speed\":100}"));
        int clamped = 0;
        for (int i = 1; i <= 12; i++) clamped += in.step(ScreenInput.now(), 1 / 120.0)[0];
        check(Math.abs(clamped - 360) <= 1, "speed is clamped to 4 times: " + clamped);
        in.setTopSpeed(ScreenInput.PointerSpeed.SLOW.topSpeed);
        in.apply(event("{\"t\":\"stick\",\"x\":1,\"y\":0}"));
        int slow = 0;
        for (int i = 1; i <= 12; i++) slow += in.step(ScreenInput.now(), 1 / 120.0)[0];
        check(Math.abs(slow - 45) <= 1, "Slow is 450 px/s and a stick without speed is back to 1: " + slow);
        in.apply(event("{\"t\":\"stick\",\"x\":0.1,\"y\":0}"));
        t0 = ScreenInput.now();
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
        check(moved > 200 && moved < 700, "the glide moves about 900 px/s for a quarter second plus the dead-man: " + moved);
        int count = r.events.size();
        Thread.sleep(200);
        check(r.events.size() == count, "then it stops by itself");
        check(r.events.stream().allMatch(e -> e.startsWith("move ") && e.endsWith(" 0")), "horizontal only");
        in.close();
    }

    // ── Notifications ─────────────────────────────────────────────────────

    static void phoneNotices() {
        long[] now = {1_000_000};
        List<String> shown = new ArrayList<>();
        List<Runnable> trusts = new ArrayList<>();
        PhoneNotices n = new PhoneNotices(() -> now[0], (address, control, trust) -> { shown.add(address + (control ? " control" : " watch")); trusts.add(trust); });
        int[] saved = {0};
        n.changed = () -> saved[0]++;
        String phone = "100.126.117.50", other = "100.64.0.9";

        n.begin(phone, false);
        check(shown.equals(List.of(phone + " watch")), "the first stream notifies: " + shown);
        n.begin(phone, true);
        now[0] += 10 * 60_000;
        n.end(phone);
        n.end(phone);
        check(shown.size() == 1, "input during the stream is the same session");
        for (int i = 0; i < 12; i++) { // the phone app retrying a failing stream every 5 s for a minute
            now[0] += 5_000;
            n.begin(phone, false);
            n.end(phone);
        }
        check(shown.size() == 1, "retries within the grace period are the same session: " + shown);
        check(phone.equals(n.untrustedInSession()), "the indicator can offer Trust for it");

        now[0] += PhoneNotices.GRACE_MS + 1;
        check(n.untrustedInSession() == null, "no session after the grace period");
        n.begin(phone, false);
        n.end(phone);
        check(shown.size() == 1, "a new session within 30 minutes of the last notification stays quiet: " + shown);
        n.begin(other, true);
        n.end(other);
        check(shown.size() == 2 && shown.get(1).equals(other + " control"), "another phone notifies on its own: " + shown);

        now[0] += PhoneNotices.MIN_GAP_MS + PhoneNotices.GRACE_MS;
        n.begin(phone, false);
        n.end(phone);
        check(shown.size() == 3, "after 30 minutes a new session notifies again: " + shown);

        trusts.get(2).run(); // Trust this phone on that notification
        check(n.trusted(phone) && n.trustedPhones().get(phone).equals(phone) && saved[0] == 1, "trusting from the notification saves it: " + n.trustedPhones());
        n.trust(phone, "nx809j");
        check(n.trustedPhones().get(phone).equals("nx809j") && saved[0] == 2, "a later trust with a name renames it");
        n.trust(phone, null);
        check(n.trustedPhones().get(phone).equals("nx809j") && saved[0] == 2, "trusting again without a name keeps it and saves nothing");
        now[0] += PhoneNotices.MIN_GAP_MS + PhoneNotices.GRACE_MS;
        n.begin(phone, true);
        check(shown.size() == 3 && n.untrustedInSession() == null, "a trusted phone never notifies, and the indicator offers no Trust");
        n.end(phone);

        n.forget(phone);
        check(!n.trusted(phone) && saved[0] == 3, "Forget removes it");
        n.load(Map.of(phone, "nx809j"));
        check(n.trusted(phone) && saved[0] == 3, "loading from the settings file doesn't save");
        n.forgetAll();
        check(n.trustedPhones().isEmpty() && saved[0] == 4, "Reset pairing forgets every phone");
    }

    // ── Share ─────────────────────────────────────────────────────────────

    /** A capture that writes whatever the test pushes, framed like the helper does. */
    static final class FakeBackend implements ScreenShare.Backend {
        volatile boolean permitted = true;
        volatile String probe;
        final Recorder device = new Recorder();
        final List<FakeCapture> captures = new CopyOnWriteArrayList<>();
        volatile int lastMax;
        volatile ScreenShare.StreamParams lastParams;

        public ScreenShare.Capture capture(ScreenShare.StreamParams params, Consumer<Map<String, Object>> events) throws IOException {
            lastMax = params.max();
            lastParams = params;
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

    /** Quality presets, overrides and clamps; new settings restart the capture only when nobody else watches. */
    static void streamParams() throws Exception {
        check(ScreenShare.StreamParams.of(null, null, null, null).equals(ScreenShare.StreamParams.DEFAULT), "no parameters: the old default stream");
        check(ScreenShare.StreamParams.of("low", null, 15, null).equals(new ScreenShare.StreamParams(1280, 15, 2000)), "low: 720p class at 2 Mb/s");
        check(ScreenShare.StreamParams.of("medium", null, null, null).equals(new ScreenShare.StreamParams(1920, 30, 5000)), "medium: 1080p class at 5 Mb/s");
        check(ScreenShare.StreamParams.of("high", null, 60, null).equals(new ScreenShare.StreamParams(2560, 60, 10_000)), "high: up to 1440p class at 10 Mb/s");
        check(ScreenShare.StreamParams.of("high", 1600, null, 8000).equals(new ScreenShare.StreamParams(1600, 30, 8000)), "explicit max and bitrate win over the preset");
        check(ScreenShare.StreamParams.of("weird", 99_999, 500, 1).equals(new ScreenShare.StreamParams(2560, 60, 500)), "unknown preset ignored, values clamped");
        check(new ScreenShare.StreamParams(10, 1, 999_999).equals(new ScreenShare.StreamParams(320, 5, 20_000)), "lower clamps");

        FakeBackend backend = new FakeBackend();
        ScreenShare share = new ScreenShare(backend, null);
        waitFor(share::ready, "probe");
        ScreenShare.StreamParams low = ScreenShare.StreamParams.of("low", null, 15, null);
        CompletableFuture<ScreenRelay.Viewer> first = CompletableFuture.supplyAsync(() -> {
            try { return share.watch(low); } catch (ScreenShare.Unavailable e) { throw new CompletionException(e); }
        });
        waitFor(() -> !backend.captures.isEmpty(), "capture started");
        backend.captures.getFirst().unit(idr(1));
        ScreenRelay.Viewer a = first.get(5, TimeUnit.SECONDS);
        check(low.equals(backend.lastParams) && low.equals(share.params()), "the capture gets the phone's quality and frame rate: " + backend.lastParams);

        ScreenRelay.Viewer b = share.watch(ScreenShare.StreamParams.of("high", null, 60, null));
        check(backend.captures.size() == 1 && low.equals(share.params()), "a second phone asking for more doesn't restart what the first is watching");
        share.leave(b);
        share.leave(a);

        ScreenShare.StreamParams high = ScreenShare.StreamParams.of("high", null, 60, null);
        CompletableFuture<ScreenRelay.Viewer> again = CompletableFuture.supplyAsync(() -> {
            try { return share.watch(high); } catch (ScreenShare.Unavailable e) { throw new CompletionException(e); }
        });
        waitFor(() -> backend.captures.size() == 2, "a lone phone with new settings restarts the capture");
        check(!backend.captures.getFirst().alive, "the old capture stopped");
        backend.captures.get(1).unit(idr(2));
        share.leave(again.get(5, TimeUnit.SECONDS));
        check(high.equals(backend.lastParams) && high.equals(share.params()), "the new capture has the new settings: " + backend.lastParams);
        ScreenRelay.Viewer same = share.watch(high);
        check(backend.captures.size() == 2, "the same settings reuse the running capture");
        share.leave(same);
        share.close();
    }

    /** Tap positions land on the captured output when niri spreads the absolute pointer over several. */
    static void pointerRegion() {
        String laptop = "{\"eDP-2\":{\"logical\":{\"x\":0,\"y\":0,\"width\":2258,\"height\":1411,\"transform\":\"Normal\"},\"current_mode\":0,\"modes\":[{\"width\":3840,\"height\":2400}]}}";
        check(Arrays.equals(ScreenInput.niriRegion(Json.parse(laptop), 3840, 2400), new double[]{0, 0, 1, 1}), "one output: the whole range");
        check(Arrays.equals(ScreenInput.niriRegion(Json.parse(laptop), 1, 1), new double[]{0, 0, 1, 1}), "the only output even when the size doesn't match");
        String two = "{\"eDP-2\":{\"logical\":{\"x\":0,\"y\":600,\"width\":2000,\"height\":1200,\"transform\":\"Normal\"},\"current_mode\":0,\"modes\":[{\"width\":3840,\"height\":2400}]},"
                + "\"DP-1\":{\"logical\":{\"x\":2000,\"y\":0,\"width\":1080,\"height\":1920,\"transform\":\"90\"},\"current_mode\":1,\"modes\":[{\"width\":800,\"height\":600},{\"width\":1920,\"height\":1080}]}}";
        double[] laptopRegion = ScreenInput.niriRegion(Json.parse(two), 3840, 2400);
        check(Math.abs(laptopRegion[0]) < 1e-9 && Math.abs(laptopRegion[1] - 600 / 1920.0) < 1e-9 && Math.abs(laptopRegion[2] - 2000 / 3080.0) < 1e-9 && Math.abs(laptopRegion[3] - 1200 / 1920.0) < 1e-9,
                "the laptop's place in the bounding box: " + Arrays.toString(laptopRegion));
        double[] turned = ScreenInput.niriRegion(Json.parse(two), 1080, 1920);
        check(Math.abs(turned[0] - 2000 / 3080.0) < 1e-9 && Math.abs(turned[3] - 1) < 1e-9, "a turned output matches with its sides swapped: " + Arrays.toString(turned));
        check(Arrays.equals(ScreenInput.niriRegion(Json.parse(two), 640, 480), new double[]{0, 0, 1, 1}), "no match among several: the whole range");
        check(Arrays.equals(ScreenInput.niriRegion("nope", 1, 1), new double[]{0, 0, 1, 1}), "not niri's JSON: the whole range");

        Recorder device = new Recorder();
        ScreenInput input = new ScreenInput(device, false);
        input.setRegion(laptopRegion);
        input.apply(event("{\"t\":\"to\",\"x\":0.5,\"y\":1}"));
        check(device.events.getLast().equals("to " + Math.round((1000 / 3080.0) * 65535) + " " + Math.round((1800 / 1920.0) * 65535)), "a tap maps into the region: " + device.events);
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
            CompletableFuture<HttpResponse<InputStream>> response = http.sendAsync(HttpRequest.newBuilder(URI.create(rig.base + "/v1/screen/stream?quality=low&fps=15&max=1280"))
                    .header("Authorization", "Bearer " + RemoteTests.TOKEN).build(), HttpResponse.BodyHandlers.ofInputStream());
            waitFor(() -> !backend.captures.isEmpty(), "stream starts a capture");
            FakeCapture capture = backend.captures.getFirst();
            capture.unit(idr(1));
            HttpResponse<InputStream> stream = response.get(5, TimeUnit.SECONDS);
            check(stream.statusCode() == 200 && stream.headers().firstValue("Content-Type").orElse("").equals("video/h264"), "200 video/h264");
            check(stream.headers().firstValue("X-Screen-Width").orElse("").equals("2560"), "X-Screen-Width");
            check(new ScreenShare.StreamParams(1280, 15, 2000).equals(backend.lastParams), "quality, fps and max reach the capture: " + backend.lastParams);
            check(stream.headers().firstValue("X-Stream-Fps").orElse("").equals("15") && stream.headers().firstValue("X-Stream-Bitrate").orElse("").equals("2000")
                    && stream.headers().firstValue("X-Stream-Max").orElse("").equals("1280"), "the stream says what it is: " + stream.headers().map());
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

            // The phone is known by its address; trusting it takes it off the indicator's Trust; pointer speed is in the snapshot.
            check("127.0.0.1".equals(rig.server.untrustedPhone()), "the watching phone is in a session: " + rig.server.untrustedPhone());
            rig.server.trustPhone("127.0.0.1");
            check(rig.server.untrustedPhone() == null && "An emulator on this laptop".equals(rig.server.trustedPhones().get("127.0.0.1")), "trusted by name: " + rig.server.trustedPhones());
            check("normal".equals(((Map<String, Object>) rig.json(rig.get("/v1/state")).get("screen")).get("pointerSpeed")), "Normal pointer speed in the snapshot");
            rig.ui(() -> { rig.server.setPointerSpeed(ScreenInput.PointerSpeed.FAST); return null; });
            waitFor(() -> {
                try { return "fast".equals(((Map<String, Object>) rig.json(rig.get("/v1/state")).get("screen")).get("pointerSpeed")); } catch (Exception e) { return false; }
            }, "Fast pointer speed in the snapshot");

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
            rig.ui(() -> { rig.server.resetPairing(); return null; });
            check(rig.server.trustedPhones().isEmpty(), "Reset pairing forgets trusted phones");
        }
    }

    // ── Capture helper ────────────────────────────────────────────────────

    /**
     * assets/screen/capture.py without a screen: its source choice for what a compositor offers (niri offers only
     * DMA-BUF, others shared memory), the order after a crash or a success, dropping PRIME offload variables, and a
     * test-pattern stream that must keep the phone's H.264 contract. Skipped without Python's GStreamer bindings.
     */
    static void captureHelper() throws Exception {
        java.nio.file.Path script = Assets.root().resolve("screen").resolve("capture.py");
        String py = """
                import importlib.util, json, sys
                sys.dont_write_bytecode = True
                spec = importlib.util.spec_from_file_location("capture", sys.argv[1])
                c = importlib.util.module_from_spec(spec); spec.loader.exec_module(c)
                def check(ok, what):
                    if not ok: raise SystemExit("FAIL: " + what)
                niri = [{"id": 7, "info": {"params": {"EnumFormat": [{"mediaType": "video", "mediaSubtype": "raw", "format": "BGRx",
                    "modifier": {"default": 0, "alt1": 0, "alt2": 72057594037927937, "alt3": 72057594037927945, "alt4": 72057594037927949,
                                 "alt5": 72057594037927951, "alt6": 72057594037927935}, "size": {"width": 3840, "height": 2400}}]}}},
                    {"id": 8, "info": {"params": {"EnumFormat": []}}}]
                offers = c.parse_offers(niri, 7)
                check(offers == [{"format": "BGRx", "modifiers": [0, 72057594037927937, 72057594037927945, 72057594037927949, 72057594037927951, 72057594037927935]}], "niri's offer parses: %r" % offers)
                keys = [k for k, _, _ in c.source_candidates(offers)]
                check(keys == ["dmabuf:XR24:0x0100000000000009", "dmabuf:XR24:0x0100000000000001", "dmabuf:XR24"], "4-tiled first, X-tiled, linear last; no CCS, no invalid, no shared memory: %r" % keys)
                gnome = [{"id": 3, "info": {"params": {"EnumFormat": [{"mediaType": "video", "mediaSubtype": "raw", "format": "BGRx"},
                    {"mediaType": "video", "mediaSubtype": "raw", "format": {"default": "BGRx", "alt1": "RGBx"}, "modifier": [0]}]}}}]
                keys = [k for k, _, _ in c.source_candidates(c.parse_offers(gnome, 3))]
                check(keys == ["shm", "dmabuf:XR24", "dmabuf:XB24"], "shared memory first when offered: %r" % keys)
                check([k for k, _, _ in c.source_candidates(None)][0] == "shm", "a guess without pw-dump starts with shared memory")
                cands = c.source_candidates(offers)
                check([k for k, _, _ in c.ordered(cands, {"good": "dmabuf:XR24"})][0] == "dmabuf:XR24", "the source that worked last goes first")
                check([k for k, _, _ in c.ordered(cands, {"trying": "dmabuf:XR24:0x0100000000000009"})][-1] == "dmabuf:XR24:0x0100000000000009", "one that crashed goes last")
                env = c.without_offload({"__NV_PRIME_RENDER_OFFLOAD": "1", "__GLX_VENDOR_LIBRARY_NAME": "nvidia", "__VK_LAYER_NV_optimus": "NVIDIA_only",
                                         "__EGL_VENDOR_LIBRARY_FILENAMES": "/usr/share/glvnd/egl_vendor.d/10_nvidia.json", "HOME": "/h"})
                check(env == {"HOME": "/h"}, "PRIME offload variables are dropped: %r" % env)
                check(c.without_offload({"__EGL_VENDOR_LIBRARY_FILENAMES": "/x/50_mesa.json"}) == {"__EGL_VENDOR_LIBRARY_FILENAMES": "/x/50_mesa.json"}, "a Mesa EGL choice is kept")
                d = c.capture_description("dmabuf", "XR24:0x0100000000000009", 5, 7, 1920, 1200)
                check("drm-format=XR24:0x0100000000000009" in d and "glupload" in d and "format=NV12,width=1920,height=1200" in d and "always-copy" not in d, "the DMA-BUF pipeline imports with OpenGL")
                check("always-copy=true ! videoconvert" in c.capture_description("shm", None, 5, 7, 1280, 800), "the shared memory pipeline copies")
                print("ok")
                """;
        Process check;
        try {
            check = new ProcessBuilder("python3", "-c", py, script.toString()).redirectErrorStream(true).start();
        } catch (IOException e) {
            System.out.println("skip: no python3 for the capture helper checks");
            return;
        }
        String out = new String(check.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        check.waitFor(30, TimeUnit.SECONDS);
        if (out.contains("No module named 'gi'") || out.contains("Namespace Gst not available")) {
            System.out.println("skip: capture helper checks need PyGObject with GStreamer");
            return;
        }
        check(out.endsWith("ok"), "capture helper source choice: " + out);

        for (int fps : new int[]{30, 15, 60}) if (!testPattern(script, fps)) return;
    }

    /**
     * The test pattern through the real pacer and encoder at {@code fps}: an AUD opening every unit, SPS and PPS with
     * IDRs every second, at about that rate. False when there's no encoder (skipped).
     */
    static boolean testPattern(java.nio.file.Path script, int fps) throws Exception {
        int wanted = fps * 5 / 2;
        java.nio.file.Path state = java.nio.file.Files.createTempDirectory("pointbridge-capture-");
        Process stream = new ProcessBuilder("python3", script.toString(), "stream", "--state", state.toString(), "--test", "--max", "640",
                "--fps", Integer.toString(fps), "--bitrate", fps == 15 ? "2000" : "6000").start();
        List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        Thread errors = Thread.ofVirtual().start(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(stream.getErrorStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) if (line.startsWith("{")) events.add(Json.object(line));
            } catch (IOException ignored) { }
        });
        List<Integer> idrAt = new ArrayList<>();
        int units = 0;
        boolean audFirst = true;
        long started = System.nanoTime();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(stream.getInputStream()))) {
            while (units < wanted && System.nanoTime() - started < 15_000_000_000L) {
                byte[] unit = new byte[in.readInt()];
                in.readFully(unit);
                List<Integer> types = types(unit);
                audFirst &= !types.isEmpty() && types.getFirst() == 9;
                if (types.contains(5)) {
                    check(types.contains(7) && types.contains(8), "SPS and PPS come with every IDR: " + types);
                    idrAt.add(units);
                }
                units++;
            }
        } catch (EOFException e) {
            // the helper exited: reported below
        } finally {
            stream.getOutputStream().close();
            if (!stream.waitFor(5, TimeUnit.SECONDS)) stream.destroyForcibly();
            errors.join(2000);
            Attachments.deleteTree(state);
        }
        if (units == 0 && events.stream().anyMatch(e -> String.valueOf(e.get("message")).contains("No H.264 encoder"))) {
            System.out.println("skip: no H.264 encoder for the capture helper stream");
            return false;
        }
        double seconds = (System.nanoTime() - started) / 1e9;
        check(units == wanted, "the test stream runs at " + fps + " fps: " + units + " units, events " + events);
        check(audFirst, "every access unit opens with an AUD");
        check(idrAt.size() >= 2 && idrAt.get(1) - idrAt.get(0) == fps, "an IDR every " + fps + " frames: " + idrAt);
        // The first IDR takes the encoder's start-up; after it, frames come at the rate asked for.
        check(seconds < 2.5 + 3.5, "about " + fps + " frames a second: " + wanted + " in " + seconds + " s");
        check(events.stream().anyMatch(e -> "ready".equals(e.get("event")) && "test".equals(e.get("source")) && e.get("encoder") != null), "ready names the source and encoder: " + events);
        return true;
    }
}
