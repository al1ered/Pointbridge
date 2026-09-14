import java.util.*;
import java.util.function.LongSupplier;

/**
 * Desktop notifications about phones watching or controlling this laptop (REMOTE.md, Screen). Phones are told apart by
 * their address. A phone's session lasts while it has a stream or input open and for {@link #GRACE_MS} after, so the
 * phone app's retries and reconnects stay one session; each session notifies once, a phone at most once every
 * {@link #MIN_GAP_MS}, and a phone the user trusted never.
 */
final class PhoneNotices {
    static final long GRACE_MS = 60_000, MIN_GAP_MS = 30 * 60_000;

    /** Shows a notification about {@code address}; {@code trust} runs if the user picks Trust this phone on it. */
    interface Sink {
        void show(String address, boolean control, Runnable trust);
    }

    private final LongSupplier clock;
    private final Sink sink;
    private final Map<String, Integer> open = new HashMap<>();
    private final Map<String, Long> lastActive = new HashMap<>(), lastShown = new HashMap<>();
    /** Trusted phones: address to the name they had when trusted. */
    private final Map<String, String> trusted = new LinkedHashMap<>();
    private String newest;
    /** Called after the trusted phones change (to save them). */
    Runnable changed = () -> { };

    PhoneNotices(LongSupplier clock, Sink sink) {
        this.clock = clock;
        this.sink = sink;
    }

    /** A stream or input from {@code address} starts. */
    void begin(String address, boolean control) {
        Runnable trust = () -> trust(address, null);
        synchronized (this) {
            long now = clock.getAsLong();
            int already = open.getOrDefault(address, 0);
            open.put(address, already + 1);
            Long active = lastActive.get(address);
            boolean continuing = already > 0 || (active != null && now - active <= GRACE_MS);
            lastActive.put(address, now);
            newest = address;
            if (continuing || trusted.containsKey(address)) return;
            Long shown = lastShown.get(address);
            if (shown != null && now - shown < MIN_GAP_MS) return;
            lastShown.put(address, now);
        }
        sink.show(address, control, trust);
    }

    /** That stream or input ended; the grace period starts now. */
    synchronized void end(String address) {
        int left = open.getOrDefault(address, 0) - 1;
        if (left > 0) open.put(address, left);
        else open.remove(address);
        lastActive.put(address, clock.getAsLong());
    }

    /** Trusts {@code address} under {@code name} (or the name it was trusted under before, else the address). */
    void trust(String address, String name) {
        synchronized (this) {
            String previous = trusted.get(address);
            String next = name != null && !name.isBlank() ? name.strip() : previous != null ? previous : address;
            if (next.equals(previous)) return;
            trusted.put(address, next);
        }
        changed.run();
    }

    void forget(String address) {
        boolean removed;
        synchronized (this) { removed = trusted.remove(address) != null; }
        if (removed) changed.run();
    }

    void forgetAll() {
        boolean had;
        synchronized (this) { had = !trusted.isEmpty(); trusted.clear(); }
        if (had) changed.run();
    }

    synchronized boolean trusted(String address) { return trusted.containsKey(address); }

    /** Trusted phones, address to name, in the order they were trusted. */
    synchronized Map<String, String> trustedPhones() { return new LinkedHashMap<>(trusted); }

    /** Loads trusted phones (from the settings file) without calling {@link #changed}. */
    synchronized void load(Map<String, String> phones) {
        trusted.clear();
        trusted.putAll(phones);
    }

    /** The phone in the newest session that is still open or in its grace period and isn't trusted, or null. */
    synchronized String untrustedInSession() {
        if (newest == null || trusted.containsKey(newest)) return null;
        Long active = lastActive.get(newest);
        boolean live = open.getOrDefault(newest, 0) > 0 || (active != null && clock.getAsLong() - active <= GRACE_MS);
        return live ? newest : null;
    }
}
