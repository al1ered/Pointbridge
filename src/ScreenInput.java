import java.util.*;
import java.util.concurrent.locks.LockSupport;

/**
 * The phone's mouse and keyboard (REMOTE.md, POST /v1/screen/input): validates each event, keeps track of what is held
 * so it can all be released, types text as a US keyboard would, and glides the pointer for the joystick. The stick is
 * integrated here, about 120 times a second with sub-pixel carry, so the pointer moves smoothly whatever the network
 * does, and stops by itself when the phone stops sending. Events go to a {@link Device}: the uinput helper in real use,
 * a recorder in tests.
 */
final class ScreenInput {
    /** Where events end up. Moves are whole units; wheel values are high-resolution units (120 per notch, v > 0 up). */
    interface Device {
        void move(int dx, int dy);
        void moveTo(int x, int y);
        void wheel(int v, int h);
        void button(int code, boolean down);
        void key(int code, boolean down);
    }

    static final int BTN_LEFT = 0x110, BTN_RIGHT = 0x111, BTN_MIDDLE = 0x112;

    /**
     * Where the captured screen sits in the absolute device's range, as fractions {x, y, width, height}. The compositor
     * spreads an absolute pointer (one that isn't a tablet or touch screen mapped to an output) over the bounding box of
     * every output, so with several outputs a fraction of the captured one has to be moved into that box.
     */
    private volatile double[] region = {0, 0, 1, 1};

    void setRegion(double[] r) {
        if (r != null && r.length == 4 && r[2] > 0 && r[3] > 0) region = r.clone();
    }

    double[] region() { return region.clone(); }

    /**
     * The captured output's place in the bounding box of niri's outputs ({@code niri msg --json outputs}): the one whose
     * current mode is {@code captureW}×{@code captureH} (turned outputs swap them), or the only output. The whole range
     * when that can't be told.
     */
    @SuppressWarnings("unchecked")
    static double[] niriRegion(Object outputs, int captureW, int captureH) {
        double[] whole = {0, 0, 1, 1};
        if (!(outputs instanceof Map<?, ?> map) || map.isEmpty()) return whole;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        List<double[]> rects = new ArrayList<>();
        List<Boolean> matches = new ArrayList<>();
        for (Object o : map.values()) {
            if (!(o instanceof Map<?, ?> out) || !(out.get("logical") instanceof Map<?, ?> logical)) continue;
            Map<String, Object> l = (Map<String, Object>) logical;
            Double x = Json.num(l, "x"), y = Json.num(l, "y"), w = Json.num(l, "width"), h = Json.num(l, "height");
            if (x == null || y == null || w == null || h == null || w <= 0 || h <= 0) continue;
            rects.add(new double[]{x, y, w, h});
            minX = Math.min(minX, x); minY = Math.min(minY, y); maxX = Math.max(maxX, x + w); maxY = Math.max(maxY, y + h);
            boolean match = false;
            if (out.get("current_mode") instanceof Number index && out.get("modes") instanceof List<?> modes && index.intValue() >= 0 && index.intValue() < modes.size()
                    && modes.get(index.intValue()) instanceof Map<?, ?> mode) {
                Double mw = Json.num((Map<String, Object>) mode, "width"), mh = Json.num((Map<String, Object>) mode, "height");
                String transform = String.valueOf(l.get("transform"));
                boolean turned = transform.contains("90") || transform.contains("270");
                if (mw != null && mh != null) match = turned ? mw == captureH && mh == captureW : mw == captureW && mh == captureH;
            }
            matches.add(match);
        }
        if (rects.isEmpty() || maxX <= minX || maxY <= minY) return whole;
        int pick = rects.size() == 1 ? 0 : matches.indexOf(true);
        if (pick < 0 || matches.stream().filter(m -> m).count() > 1 && rects.size() > 1) return whole;
        double[] r = rects.get(pick);
        double bw = maxX - minX, bh = maxY - minY;
        return new double[]{(r[0] - minX) / bw, (r[1] - minY) / bh, r[2] / bw, r[3] / bh};
    }
    static final double STICK_TIMEOUT = .3, STICK_HZ = 120;
    /** Speed grows with this power of the deflection: slow and precise near the centre, fast only at the rim. */
    static final double STICK_EXPONENT = 2.5, STICK_FACTOR_MIN = .25, STICK_FACTOR_MAX = 4;

    /**
     * The Pointer speed setting: the stick's top speed in px/s. The device is a relative pointer, so the desktop's own
     * pointer acceleration comes on top (with libinput's default about 1.2 to 1.5 times at these speeds).
     */
    enum PointerSpeed {
        SLOW("slow", "Slow", 450), NORMAL("normal", "Normal", 900), FAST("fast", "Fast", 1800);

        final String id, label;
        final double topSpeed;

        PointerSpeed(String id, String label, double topSpeed) {
            this.id = id;
            this.label = label;
            this.topSpeed = topSpeed;
        }

        static PointerSpeed parse(String id) {
            for (PointerSpeed s : values()) if (s.id.equalsIgnoreCase(String.valueOf(id).strip())) return s;
            return NORMAL;
        }
    }
    static final int TEXT_MAX = 1000, ABS_MAX = 65535;
    /** Pause between key events while typing text, so applications see every press. */
    static final long TYPE_GAP_NANOS = 4_000_000L;

    /** Linux key names the phone may send (linux/input-event-codes.h). */
    static final Map<String, Integer> KEYS;
    /** Modifier names to their left-hand keys. */
    static final Map<String, Integer> MODIFIERS = Map.of("ctrl", 29, "shift", 42, "alt", 56, "super", 125);
    /** What each printable character is on a US keyboard: {key code, 1 when shifted}. */
    static final Map<Character, int[]> US;

    static {
        Map<String, Integer> k = new LinkedHashMap<>();
        String letters = "QWERTYUIOP";
        for (int i = 0; i < letters.length(); i++) k.put("KEY_" + letters.charAt(i), 16 + i);
        letters = "ASDFGHJKL";
        for (int i = 0; i < letters.length(); i++) k.put("KEY_" + letters.charAt(i), 30 + i);
        letters = "ZXCVBNM";
        for (int i = 0; i < letters.length(); i++) k.put("KEY_" + letters.charAt(i), 44 + i);
        for (int i = 1; i <= 9; i++) k.put("KEY_" + i, 1 + i);
        k.put("KEY_0", 11);
        Object[][] named = {
                {"KEY_ESC", 1}, {"KEY_MINUS", 12}, {"KEY_EQUAL", 13}, {"KEY_BACKSPACE", 14}, {"KEY_TAB", 15},
                {"KEY_LEFTBRACE", 26}, {"KEY_RIGHTBRACE", 27}, {"KEY_ENTER", 28}, {"KEY_LEFTCTRL", 29},
                {"KEY_SEMICOLON", 39}, {"KEY_APOSTROPHE", 40}, {"KEY_GRAVE", 41}, {"KEY_LEFTSHIFT", 42},
                {"KEY_BACKSLASH", 43}, {"KEY_COMMA", 51}, {"KEY_DOT", 52}, {"KEY_SLASH", 53}, {"KEY_RIGHTSHIFT", 54},
                {"KEY_KPASTERISK", 55}, {"KEY_LEFTALT", 56}, {"KEY_SPACE", 57}, {"KEY_CAPSLOCK", 58},
                {"KEY_NUMLOCK", 69}, {"KEY_SCROLLLOCK", 70}, {"KEY_KP7", 71}, {"KEY_KP8", 72}, {"KEY_KP9", 73},
                {"KEY_KPMINUS", 74}, {"KEY_KP4", 75}, {"KEY_KP5", 76}, {"KEY_KP6", 77}, {"KEY_KPPLUS", 78},
                {"KEY_KP1", 79}, {"KEY_KP2", 80}, {"KEY_KP3", 81}, {"KEY_KP0", 82}, {"KEY_KPDOT", 83},
                {"KEY_102ND", 86}, {"KEY_KPENTER", 96}, {"KEY_RIGHTCTRL", 97}, {"KEY_KPSLASH", 98}, {"KEY_SYSRQ", 99},
                {"KEY_RIGHTALT", 100}, {"KEY_HOME", 102}, {"KEY_UP", 103}, {"KEY_PAGEUP", 104}, {"KEY_LEFT", 105},
                {"KEY_RIGHT", 106}, {"KEY_END", 107}, {"KEY_DOWN", 108}, {"KEY_PAGEDOWN", 109}, {"KEY_INSERT", 110},
                {"KEY_DELETE", 111}, {"KEY_MUTE", 113}, {"KEY_VOLUMEDOWN", 114}, {"KEY_VOLUMEUP", 115},
                {"KEY_POWER", 116}, {"KEY_PAUSE", 119}, {"KEY_LEFTMETA", 125}, {"KEY_RIGHTMETA", 126},
                {"KEY_COMPOSE", 127}, {"KEY_MENU", 139}, {"KEY_NEXTSONG", 163}, {"KEY_PLAYPAUSE", 164},
                {"KEY_PREVIOUSSONG", 165}, {"KEY_STOPCD", 166}, {"KEY_PRINT", 210},
                {"KEY_BRIGHTNESSDOWN", 224}, {"KEY_BRIGHTNESSUP", 225},
        };
        for (Object[] n : named) k.put((String) n[0], (Integer) n[1]);
        for (int i = 1; i <= 10; i++) k.put("KEY_F" + i, 58 + i);
        k.put("KEY_F11", 87);
        k.put("KEY_F12", 88);
        for (int i = 13; i <= 24; i++) k.put("KEY_F" + i, 183 + i - 13);
        KEYS = Collections.unmodifiableMap(k);

        Map<Character, int[]> us = new HashMap<>();
        for (char c = 'a'; c <= 'z'; c++) {
            int code = k.get("KEY_" + Character.toUpperCase(c));
            us.put(c, new int[]{code, 0});
            us.put(Character.toUpperCase(c), new int[]{code, 1});
        }
        String digits = "1234567890", shifted = "!@#$%^&*()";
        for (int i = 0; i < 10; i++) {
            int code = k.get("KEY_" + digits.charAt(i));
            us.put(digits.charAt(i), new int[]{code, 0});
            us.put(shifted.charAt(i), new int[]{code, 1});
        }
        String[] pairs = {"-_KEY_MINUS", "=+KEY_EQUAL", "[{KEY_LEFTBRACE", "]}KEY_RIGHTBRACE", "\\|KEY_BACKSLASH",
                ";:KEY_SEMICOLON", "'\"KEY_APOSTROPHE", "`~KEY_GRAVE", ",<KEY_COMMA", ".>KEY_DOT", "/?KEY_SLASH"};
        for (String p : pairs) {
            int code = k.get(p.substring(2));
            us.put(p.charAt(0), new int[]{code, 0});
            us.put(p.charAt(1), new int[]{code, 1});
        }
        us.put(' ', new int[]{57, 0});
        us.put('\n', new int[]{28, 0});
        us.put('\t', new int[]{15, 0});
        US = Collections.unmodifiableMap(us);
    }

    private final Device device;
    /** Keys and buttons this input holds down, in press order. */
    private final LinkedHashSet<Integer> keysHeld = new LinkedHashSet<>(), buttonsHeld = new LinkedHashSet<>();
    private double stickX, stickY, stickAt = Double.NEGATIVE_INFINITY, carryX, carryY, moveCarryX, moveCarryY, wheelCarryV, wheelCarryH;
    private double stickFactor = 1;
    private volatile double topSpeed = PointerSpeed.NORMAL.topSpeed;
    private volatile boolean gliding;
    private Thread glider;
    private final Object glideLock = new Object();
    private volatile long lastInputMillis;

    private final boolean glide;

    ScreenInput(Device device) { this(device, true); }

    /** {@code glide} false leaves the stick to {@link #step} calls (tests). */
    ScreenInput(Device device, boolean glide) {
        this.device = device;
        this.glide = glide;
    }

    /** The stick's top speed in px/s (the Pointer speed setting). */
    void setTopSpeed(double pxPerSecond) { topSpeed = Math.max(50, Math.min(10_000, pxPerSecond)); }

    double topSpeed() { return topSpeed; }

    /** When an event last arrived (epoch ms), for the snapshot's {@code control}. */
    long lastInputMillis() { return lastInputMillis; }

    /**
     * Applies one event. Returns false for an event it skipped (unknown type, bad key name, missing fields); never
     * throws for bad input.
     */
    boolean apply(Map<String, Object> e) {
        String t = Json.strOr(e, "", "t");
        lastInputMillis = System.currentTimeMillis();
        switch (t) {
            case "stick" -> {
                Double x = Json.num(e, "x"), y = Json.num(e, "y"), speed = Json.num(e, "speed");
                if (x == null || y == null || !Double.isFinite(x) || !Double.isFinite(y)) return false;
                double factor = speed == null || !Double.isFinite(speed) ? 1 : clamp(speed, STICK_FACTOR_MIN, STICK_FACTOR_MAX);
                synchronized (this) { stickFactor = factor; }
                stick(clamp(x, -1, 1), clamp(y, -1, 1));
                return true;
            }
            case "move" -> {
                Double dx = Json.num(e, "dx"), dy = Json.num(e, "dy");
                if (dx == null || dy == null || !Double.isFinite(dx) || !Double.isFinite(dy)) return false;
                synchronized (this) {
                    moveCarryX += clamp(dx, -10000, 10000);
                    moveCarryY += clamp(dy, -10000, 10000);
                    int ix = (int) moveCarryX, iy = (int) moveCarryY;
                    moveCarryX -= ix;
                    moveCarryY -= iy;
                    if (ix != 0 || iy != 0) device.move(ix, iy);
                }
                return true;
            }
            case "to" -> {
                Double x = Json.num(e, "x"), y = Json.num(e, "y");
                if (x == null || y == null || !Double.isFinite(x) || !Double.isFinite(y)) return false;
                double[] r = region;
                device.moveTo((int) Math.round((r[0] + clamp(x, 0, 1) * r[2]) * ABS_MAX), (int) Math.round((r[1] + clamp(y, 0, 1) * r[3]) * ABS_MAX));
                return true;
            }
            case "wheel" -> {
                Double dx = Json.num(e, "dx"), dy = Json.num(e, "dy");
                double h = dx == null || !Double.isFinite(dx) ? 0 : clamp(dx, -100, 100);
                double v = dy == null || !Double.isFinite(dy) ? 0 : clamp(dy, -100, 100);
                synchronized (this) {
                    // dy > 0 scrolls the content down, which is a wheel turned toward you: negative on the wheel axis.
                    wheelCarryV += -v * 120;
                    wheelCarryH += h * 120;
                    int iv = (int) wheelCarryV, ih = (int) wheelCarryH;
                    wheelCarryV -= iv;
                    wheelCarryH -= ih;
                    if (iv != 0 || ih != 0) device.wheel(iv, ih);
                }
                return true;
            }
            case "button" -> {
                Integer code = switch (Json.strOr(e, "", "b")) {
                    case "left" -> BTN_LEFT;
                    case "right" -> BTN_RIGHT;
                    case "middle" -> BTN_MIDDLE;
                    default -> null;
                };
                Object down = e.get("down");
                if (code == null || !(down instanceof Boolean pressed)) return false;
                synchronized (this) {
                    if (pressed) buttonsHeld.add(code); else buttonsHeld.remove(code);
                    device.button(code, pressed);
                }
                return true;
            }
            case "key" -> {
                Integer code = KEYS.get(Json.strOr(e, "", "key"));
                if (code == null) return false;
                if (e.get("down") instanceof Boolean pressed) {
                    synchronized (this) {
                        if (pressed) keysHeld.add(code); else keysHeld.remove(code);
                        device.key(code, pressed);
                    }
                    return true;
                }
                List<Integer> mods = new ArrayList<>();
                if (e.get("mods") instanceof List<?> list) {
                    for (Object m : list) {
                        Integer mod = m instanceof String s ? MODIFIERS.get(s) : null;
                        if (mod == null) return false;
                        if (!mods.contains(mod)) mods.add(mod);
                    }
                }
                chord(code, mods);
                return true;
            }
            case "text" -> {
                String text = Json.strOr(e, "", "text");
                if (text.isEmpty()) return false;
                type(text.length() > TEXT_MAX ? text.substring(0, TEXT_MAX) : text);
                return true;
            }
            case "release" -> {
                release();
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** Holds the modifiers not already held, taps the key, lets go of those modifiers again. */
    private synchronized void chord(int code, List<Integer> mods) {
        List<Integer> pressed = new ArrayList<>();
        for (int m : mods) if (!keysHeld.contains(m)) { device.key(m, true); pressed.add(m); }
        device.key(code, true);
        device.key(code, false);
        for (int i = pressed.size() - 1; i >= 0; i--) device.key(pressed.get(i), false);
    }

    /** Types {@code text} key by key; characters a US keyboard can't type are skipped. */
    private void type(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') continue;
            int[] key = US.get(c);
            if (key == null) continue;
            synchronized (this) {
                boolean shift = key[1] == 1 && !keysHeld.contains(42) && !keysHeld.contains(54);
                if (shift) device.key(42, true);
                device.key(key[0], true);
                pause();
                device.key(key[0], false);
                if (shift) device.key(42, false);
            }
            pause();
        }
    }

    private static void pause() { LockSupport.parkNanos(TYPE_GAP_NANOS); }

    /** Releases every key and button this input holds and stops the stick. */
    synchronized void release() {
        stickX = stickY = 0;
        stickAt = Double.NEGATIVE_INFINITY;
        List<Integer> buttons = new ArrayList<>(buttonsHeld), keys = new ArrayList<>(keysHeld);
        buttonsHeld.clear();
        keysHeld.clear();
        for (int b : buttons) device.button(b, false);
        for (int i = keys.size() - 1; i >= 0; i--) device.key(keys.get(i), false);
    }

    synchronized boolean holding() { return !keysHeld.isEmpty() || !buttonsHeld.isEmpty(); }

    // ── Stick ─────────────────────────────────────────────────────────────

    private void stick(double x, double y) {
        synchronized (this) {
            stickX = x;
            stickY = y;
            stickAt = now();
            if (x == 0 && y == 0) { carryX = carryY = 0; return; }
        }
        if (!glide) return;
        synchronized (glideLock) {
            if (glider == null || !glider.isAlive()) {
                gliding = true;
                glider = Thread.ofPlatform().daemon().name("pointbridge-stick").start(this::glide);
            }
        }
    }

    /**
     * Pointer velocity in px/s for a deflection: its length (at most 1) to the power {@link #STICK_EXPONENT} times
     * {@code top}, along its direction.
     */
    static double[] velocity(double x, double y, double top) {
        double length = Math.hypot(x, y);
        if (length < 1e-6) return new double[]{0, 0};
        double m = Math.min(1, length), speed = top * Math.pow(m, STICK_EXPONENT);
        return new double[]{x / length * speed, y / length * speed};
    }

    /**
     * Advances the stick by {@code dt} seconds at time {@code now}: returns the whole units to move and keeps the
     * fraction for the next step. Zero once the stick timed out.
     */
    synchronized int[] step(double now, double dt) {
        if (now - stickAt > STICK_TIMEOUT || (stickX == 0 && stickY == 0)) {
            carryX = carryY = 0;
            return new int[]{0, 0};
        }
        double[] v = velocity(stickX, stickY, topSpeed * stickFactor);
        carryX += v[0] * dt;
        carryY += v[1] * dt;
        int ix = (int) carryX, iy = (int) carryY;
        carryX -= ix;
        carryY -= iy;
        return new int[]{ix, iy};
    }

    synchronized boolean stickActive(double now) { return now - stickAt <= STICK_TIMEOUT && (stickX != 0 || stickY != 0); }

    private void glide() {
        long period = (long) (1_000_000_000L / STICK_HZ);
        double last = now();
        long next = System.nanoTime();
        while (gliding) {
            next += period;
            LockSupport.parkNanos(Math.max(0, next - System.nanoTime()));
            double t = now();
            if (!stickActive(t)) {
                synchronized (glideLock) {
                    if (!stickActive(now())) { glider = null; return; }
                }
            }
            int[] d = step(t, Math.min(.05, t - last));
            last = t;
            if (d[0] != 0 || d[1] != 0) device.move(d[0], d[1]);
        }
    }

    /** Stops the glide thread and releases everything. */
    void close() {
        gliding = false;
        release();
    }

    static double now() { return System.nanoTime() / 1e9; }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
}
