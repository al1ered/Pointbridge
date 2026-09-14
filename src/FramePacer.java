/**
 * Decides when the desktop draws its next frame, so an open Pointbridge costs little when nobody is using it.
 *
 * <ul>
 *   <li>Interaction (input within {@link #INTERACTIVE_LINGER} s), transitions and redraws draw at the chosen rate
 *       ({@link #cap}: 30, 60, 120, or 0 for the display's rate).</li>
 *   <li>Ambient motion (the canvas drift, the drifting clouds, timers) draws at {@link #AMBIENT_FPS} and only runs
 *       while the window is focused and was used in the last {@link #AMBIENT_LINGER} s, or something is working
 *       (a team run or a build). Otherwise it holds still and nothing is drawn.</li>
 *   <li>An unfocused window draws at most {@link #UNFOCUSED_FPS}; a minimised or hidden one (another workspace,
 *       scrolled out of view) not at all.</li>
 * </ul>
 * Intervals snap to whole display refreshes so frames stay evenly spaced. Motion is time-based everywhere, so a
 * lower rate only means fewer frames, never slower movement.
 */
final class FramePacer {
    /** The Settings choices, in order; 0 is the display's own rate. */
    static final int[] CAPS = {30, 60, 120, 0};
    static final int DEFAULT_CAP = 60;
    static final double INTERACTIVE_LINGER = 1.0, AMBIENT_LINGER = 20;
    static final int AMBIENT_FPS = 30, UNFOCUSED_FPS = 20;

    /** Why a frame is wanted, strongest first. */
    enum Reason { DIRTY, TRANSITION, AMBIENT, NONE }

    /** Frames per second for interaction; 0 = the display's rate. */
    int cap = DEFAULT_CAP;
    double displayHz = 60;
    boolean focused = true, visible = true;
    private double lastInput = Double.NEGATIVE_INFINITY;
    /** When the last frame was due (not when it happened), so frames keep a steady cadence on the display's refreshes. */
    private double lastSlot = Double.NEGATIVE_INFINITY, lastInterval;

    void input(double now) { lastInput = now; }

    /**
     * A frame was drawn at {@code now} for {@code reason}. It takes the slot it was due in; after a pause, or when drawing
     * fell more than a frame behind, the cadence restarts from now rather than rushing to catch up.
     */
    void rendered(double now, Reason reason) {
        double fps = fps(reason, now);
        double interval = fps > 0 ? interval(fps) : 0;
        double slot = lastSlot + interval;
        lastSlot = interval > 0 && interval == lastInterval && now - slot < interval && now >= slot - interval / 2 ? slot : now;
        lastInterval = interval;
    }

    boolean interacting(double now) { return now - lastInput < INTERACTIVE_LINGER; }

    /** Whether the ambient drift may move: in sight, focused, and used recently or busy with something. */
    boolean ambientAllowed(double now, boolean working) {
        return visible && focused && (working || now - lastInput < AMBIENT_LINGER);
    }

    /** The highest rate a frame for {@code reason} may be drawn at right now; 0 when it must wait. */
    double fps(Reason reason, double now) {
        if (reason == Reason.NONE || !visible) return 0;
        double display = displayHz > 1 ? displayHz : 60;
        double chosen = cap <= 0 ? display : Math.min(cap, display);
        if (!focused) return Math.min(chosen, UNFOCUSED_FPS);
        if (reason == Reason.AMBIENT && !interacting(now)) return Math.min(chosen, AMBIENT_FPS);
        return chosen;
    }

    /** Seconds between frames at {@code fps}, rounded to whole display refreshes. */
    double interval(double fps) {
        double period = 1 / (displayHz > 1 ? displayHz : 60);
        long refreshes = Math.max(1, Math.round(1 / fps / period));
        return refreshes * period;
    }

    /**
     * When the next frame for {@code reason} may be drawn (a quarter refresh early, so a timer that fires a hair
     * late doesn't skip a whole refresh), or +∞ when it shouldn't be drawn at all right now.
     */
    double due(Reason reason, double now) {
        double fps = fps(reason, now);
        if (fps <= 0) return Double.POSITIVE_INFINITY;
        double period = 1 / (displayHz > 1 ? displayHz : 60);
        return lastSlot + interval(fps) - period / 4;
    }

    static Reason reason(boolean dirty, boolean animating, boolean woken) {
        return dirty ? Reason.DIRTY : animating ? Reason.TRANSITION : woken ? Reason.AMBIENT : Reason.NONE;
    }

    /** The Settings label for a cap. */
    static String label(int cap) { return cap <= 0 ? "Display" : String.valueOf(cap); }
}
