import java.awt.geom.Point2D;
import java.util.*;

/**
 * Soft physics for the team canvas. Agents are small bodies that spring toward their bubble's
 * anchor, push apart when they get too close (so teammates cluster and neighbours bump instead of
 * overlapping) and drift with a gentle deterministic wander. Bubble anchors push apart when their
 * estimated extents overlap. A dragged agent chases the cursor through a stiff spring, so releasing
 * it flings; a dragged bubble anchor is pinned and its members follow with a soft lag.
 *
 * State lives in the {@link BubbleLayout} itself (agent positions and bubble anchors) plus the
 * velocities kept here, so edits made elsewhere (adding agents, moving them between bubbles) are
 * picked up on the next step. Pure logic: no GL, no UI, fixed timestep, fully deterministic.
 */
final class TeamPhysics {
    /** Fixed simulation step in seconds. */
    static final float STEP = 1 / 120f;
    /** Collision radius of an agent, in world units. */
    static final float AGENT_RADIUS = 15;
    /** Radius of the glass disc drawn around each agent; neighbouring bubbles keep their glass apart. */
    static final float GLASS_RADIUS = 23;
    /** Centre distance teammates settle at. */
    static final float SPACING = 37;
    /** Free space kept between bubble extents (room for labels and hierarchy links). */
    static final float BUBBLE_GAP = 58;
    /** Speed (world units per second) above which the canvas is considered to be settling. */
    static final float SETTLING_SPEED = 18;
    /**
     * Below this speed a paused canvas counts as at rest and stops: slower than a pixel every two seconds, which nobody
     * can see, while the last slow settling between bubbles could otherwise keep it drawing for a minute.
     */
    static final float PAUSED_REST_SPEED = .5f;

    private static final float SPRING = 24, DAMPING = 6.2f;
    private static final float SEPARATION = 900, CONTACT_DAMPING = 26, CROSS_BUBBLE_GAP = 16;
    private static final float ANCHOR_PUSH = 55, ANCHOR_DAMPING = 6.5f, ANCHOR_MAX_PUSH = 1400;
    private static final float DRAG_SPRING = 1600, DRAG_DAMPING = 56;
    private static final float MAX_SPEED = 1600, MAX_GLIDE = 650;
    private static final float WANDER = 3.2f;
    private static final double MAX_FRAME = 1 / 15.0;

    private final BubbleLayout layout;
    private final Map<String, float[]> velocity = new HashMap<>();
    private final Map<String, float[]> anchorVelocity = new HashMap<>();
    private final Map<String, Point2D.Float> dragTargets = new LinkedHashMap<>();
    private String pinned;
    private float pinX, pinY;

    /** Ambient drift; switch off for reduced motion and in tests that need a true rest state. */
    boolean wander = true;
    /**
     * Holds the drift where it is (the wander clock stops) so the canvas comes to rest without anything moving back:
     * the window is idle or out of sight. Clearing it resumes the drift from the same point.
     */
    boolean wanderPaused;
    /** Simulated seconds (drives the wander noise, independent of wall time). */
    double time;
    private double accumulator;
    private float peakSpeed;

    TeamPhysics(BubbleLayout layout) { this.layout = layout; }

    // ── Driving ───────────────────────────────────────────────────────────

    /** Feeds a frame's elapsed time into the fixed-step accumulator; returns the number of steps taken. */
    int advance(double dt) {
        accumulator = Math.min(accumulator + Math.max(0, Math.min(dt, MAX_FRAME)), MAX_FRAME + STEP);
        int steps = 0;
        while (accumulator >= STEP - 1e-7) {
            step();
            accumulator = Math.max(0, accumulator - STEP);
            steps++;
        }
        return steps;
    }

    /** Runs {@code seconds} of simulation in fixed steps, independent of frame timing. */
    void simulate(double seconds) {
        long steps = Math.round(seconds / STEP);
        for (long i = 0; i < steps; i++) step();
    }

    /** Steps until nothing moves faster than the settling speed (bounded), for reduced motion. */
    void settle(double maxSeconds) {
        long steps = Math.round(maxSeconds / STEP);
        for (long i = 0; i < steps; i++) {
            step();
            if (i > 12 && peakSpeed < SETTLING_SPEED * .25f) break;
        }
    }

    /** True while bodies still move noticeably (or anything is held), so frames should run continuously. */
    boolean settling() { return peakSpeed > SETTLING_SPEED || !dragTargets.isEmpty() || pinned != null; }

    float peakSpeed() { return peakSpeed; }

    /** The speed below which motion snaps to a true rest (only without drift, or while it's paused). */
    float restSpeed() { return wanderPaused ? PAUSED_REST_SPEED : .02f; }

    /** Sum of ½v² over agents and anchors (unit mass). */
    double kineticEnergy() {
        double e = 0;
        for (float[] v : velocity.values()) e += .5 * (v[0] * v[0] + v[1] * v[1]);
        for (float[] v : anchorVelocity.values()) e += .5 * (v[0] * v[0] + v[1] * v[1]);
        return e;
    }

    // ── Dragging ──────────────────────────────────────────────────────────

    /** Makes an agent chase a world point (call every time the cursor moves). */
    void dragAgent(String agentId, float x, float y) {
        Point2D.Float target = dragTargets.get(agentId);
        if (target == null) dragTargets.put(agentId, new Point2D.Float(x, y));
        else target.setLocation(x, y);
    }

    /** Lets go of every dragged agent; they keep their velocity (a fling) and spring home. */
    void releaseAgents() { dragTargets.clear(); }

    boolean dragging(String agentId) { return dragTargets.containsKey(agentId); }

    /** Pins a bubble anchor at a world point while it is dragged. */
    void dragBubble(String bubbleId, float x, float y) {
        pinned = bubbleId;
        pinX = x;
        pinY = y;
    }

    /** Releases the pinned anchor, which glides a little with the drag's velocity. */
    void releaseBubble() {
        if (pinned == null) return;
        float[] v = anchorVelocity.get(pinned);
        if (v != null) {
            float speed = (float) Math.hypot(v[0], v[1]);
            if (speed > MAX_GLIDE) { v[0] *= MAX_GLIDE / speed; v[1] *= MAX_GLIDE / speed; }
        }
        pinned = null;
    }

    float[] velocity(String agentId) {
        float[] v = velocity.get(agentId);
        return v == null ? new float[2] : v.clone();
    }

    /** Stops an agent dead (e.g. when it is placed programmatically). */
    void stop(String agentId) { velocity.remove(agentId); }

    /** Drops all motion and drags (another project's team took the canvas). */
    void reset() {
        velocity.clear();
        anchorVelocity.clear();
        dragTargets.clear();
        pinned = null;
        peakSpeed = 0;
    }

    // ── Geometry shared with the renderer ────────────────────────────────

    /** Rough radius of a settled bubble with {@code members} agents, including its glass. */
    static float estimatedExtent(int members) {
        float pack = members <= 1 ? 0 : 13.2f * (float) Math.sqrt(members) - 1;
        return pack + GLASS_RADIUS;
    }

    /** Smooth wander offset for an agent at simulated time {@code t}; hashed from its id so neighbours drift apart. */
    static float[] wanderOffset(String id, double t) {
        int h = id.hashCode();
        double p1 = (h & 255) / 40.0, p2 = ((h >>> 8) & 255) / 40.0, p3 = ((h >>> 16) & 255) / 40.0, p4 = ((h >>> 24) & 255) / 40.0;
        float x = (float) (.65 * Math.sin(t * .53 + p1) + .35 * Math.sin(t * 1.21 + p2));
        float y = (float) (.65 * Math.cos(t * .47 + p3) + .35 * Math.sin(t * 1.07 + p4));
        return new float[]{x * WANDER, y * WANDER};
    }

    // ── Integration ───────────────────────────────────────────────────────

    /** One fixed step: anchors first, then agents, with semi-implicit Euler and implicit damping. */
    void step() {
        if (!wanderPaused) time += STEP;
        float dt = STEP;
        List<BubbleLayout.Bubble> bubbles = layout.bubbles;
        int nb = bubbles.size();

        // Bubble anchors push apart when their estimated extents overlap.
        float[] bx = new float[nb], by = new float[nb], extent = new float[nb], fx = new float[nb], fy = new float[nb];
        Map<String, Integer> bubbleIndex = new HashMap<>();
        for (int i = 0; i < nb; i++) {
            BubbleLayout.Bubble b = bubbles.get(i);
            layout.anchor(b);
            bx[i] = b.x;
            by[i] = b.y;
            int count = 0;
            for (String m : b.members) if (layout.positions.containsKey(m)) count++;
            extent[i] = estimatedExtent(count);
            bubbleIndex.put(b.id, i);
        }
        for (int i = 0; i < nb; i++) {
            for (int j = i + 1; j < nb; j++) {
                float dx = bx[j] - bx[i], dy = by[j] - by[i];
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                float min = extent[i] + extent[j] + BUBBLE_GAP;
                if (d >= min) continue;
                float nx, ny;
                if (d < 1e-3f) { double a = (i * 7 + j * 13) * 2.39996; nx = (float) Math.cos(a); ny = (float) Math.sin(a); }
                else { nx = dx / d; ny = dy / d; }
                float push = Math.min(ANCHOR_MAX_PUSH, ANCHOR_PUSH * (min - d));
                boolean pi = bubbles.get(i).id.equals(pinned), pj = bubbles.get(j).id.equals(pinned);
                float si = pj ? 1 : pi ? 0 : .5f, sj = pi ? 1 : pj ? 0 : .5f;
                fx[i] -= nx * push * si * 2; fy[i] -= ny * push * si * 2;
                fx[j] += nx * push * sj * 2; fy[j] += ny * push * sj * 2;
            }
        }
        Set<String> liveBubbles = new HashSet<>();
        for (int i = 0; i < nb; i++) {
            BubbleLayout.Bubble b = bubbles.get(i);
            liveBubbles.add(b.id);
            float[] v = anchorVelocity.computeIfAbsent(b.id, k -> new float[2]);
            if (b.id.equals(pinned)) {
                // Track the drag's velocity (smoothed) so letting go glides naturally.
                float k = 1 - (float) Math.exp(-dt * 14);
                v[0] += ((pinX - b.x) / dt - v[0]) * k;
                v[1] += ((pinY - b.y) / dt - v[1]) * k;
                b.x = pinX;
                b.y = pinY;
                continue;
            }
            v[0] = (v[0] + fx[i] * dt) / (1 + ANCHOR_DAMPING * dt);
            v[1] = (v[1] + fy[i] * dt) / (1 + ANCHOR_DAMPING * dt);
            b.x += v[0] * dt;
            b.y += v[1] * dt;
        }
        anchorVelocity.keySet().retainAll(liveBubbles);

        // Agents: spring to anchor (+ wander), separation from everyone, drag springs.
        int n = layout.positions.size();
        String[] ids = new String[n];
        Point2D.Float[] p = new Point2D.Float[n];
        int[] group = new int[n];
        float[] ax = new float[n], ay = new float[n];
        Map<String, Integer> memberOf = new HashMap<>();
        for (BubbleLayout.Bubble b : bubbles) for (String m : b.members) memberOf.putIfAbsent(m, bubbleIndex.get(b.id));
        int idx = 0;
        for (var e : layout.positions.entrySet()) {
            ids[idx] = e.getKey();
            p[idx] = e.getValue();
            group[idx] = memberOf.getOrDefault(e.getKey(), -1);
            idx++;
        }
        boolean[] held = new boolean[n];
        for (int i = 0; i < n; i++) {
            float[] v = velocity.computeIfAbsent(ids[i], k -> new float[2]);
            Point2D.Float drag = dragTargets.get(ids[i]);
            if (drag != null) {
                held[i] = true;
                ax[i] = DRAG_SPRING * (drag.x - p[i].x) - DRAG_DAMPING * v[0];
                ay[i] = DRAG_SPRING * (drag.y - p[i].y) - DRAG_DAMPING * v[1];
                continue;
            }
            if (group[i] < 0) continue;
            float tx = bubbles.get(group[i]).x, ty = bubbles.get(group[i]).y;
            if (wander) {
                float[] o = wanderOffset(ids[i], time);
                tx += o[0];
                ty += o[1];
            }
            ax[i] = SPRING * (tx - p[i].x);
            ay[i] = SPRING * (ty - p[i].y);
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                boolean same = group[i] >= 0 && group[i] == group[j], carried = held[i] || held[j];
                // A carried agent only nudges agents it actually touches, so a bubble it is dragged
                // over makes a little room instead of fleeing from the cursor.
                float min = carried ? AGENT_RADIUS * 2 : same ? SPACING : GLASS_RADIUS * 2 + CROSS_BUBBLE_GAP;
                float dx = p[j].x - p[i].x, dy = p[j].y - p[i].y;
                if (Math.abs(dx) >= min || Math.abs(dy) >= min) continue;
                float d2 = dx * dx + dy * dy;
                if (d2 >= min * min) continue;
                float d = (float) Math.sqrt(d2), nx, ny;
                if (d < 1e-3f) { double a = (i * 7 + j * 13) * 2.39996; nx = (float) Math.cos(a); ny = (float) Math.sin(a); }
                else { nx = dx / d; ny = dy / d; }
                float push = SEPARATION * (min - d) * (carried ? .5f : same ? 1 : .7f);
                // Contact dashpot: damp the approach speed along the normal so contacts don't ring.
                float[] vi = velocity.get(ids[i]), vj = velocity.get(ids[j]);
                float closing = (vj[0] - vi[0]) * nx + (vj[1] - vi[1]) * ny;
                push -= CONTACT_DAMPING * closing;
                // A held agent shoves others aside but is not pushed off the cursor.
                if (!held[i]) { ax[i] -= nx * push; ay[i] -= ny * push; }
                if (!held[j]) { ax[j] += nx * push; ay[j] += ny * push; }
            }
        }
        float peak = 0;
        for (int i = 0; i < n; i++) {
            float[] v = velocity.get(ids[i]);
            float damping = held[i] ? 0 : DAMPING;
            v[0] = (v[0] + ax[i] * dt) / (1 + damping * dt);
            v[1] = (v[1] + ay[i] * dt) / (1 + damping * dt);
            float speed = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1]);
            if (speed > MAX_SPEED) { v[0] *= MAX_SPEED / speed; v[1] *= MAX_SPEED / speed; speed = MAX_SPEED; }
            p[i].x += v[0] * dt;
            p[i].y += v[1] * dt;
            peak = Math.max(peak, speed);
        }
        for (var e : anchorVelocity.entrySet()) {
            if (e.getKey().equals(pinned)) continue;
            float[] v = e.getValue();
            peak = Math.max(peak, (float) Math.sqrt(v[0] * v[0] + v[1] * v[1]));
        }
        velocity.keySet().retainAll(layout.positions.keySet());
        peakSpeed = peak;

        // Without wander, snap tiny residual motion to a true rest so nothing shimmers.
        if ((!wander || wanderPaused) && dragTargets.isEmpty() && pinned == null && peak < restSpeed()) {
            for (float[] v : velocity.values()) { v[0] = 0; v[1] = 0; }
            for (float[] v : anchorVelocity.values()) { v[0] = 0; v[1] = 0; }
            peakSpeed = 0;
        }
    }
}
