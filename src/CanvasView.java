import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.*;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The team canvas. Agents are provider logos floating in liquid glass bubbles; each bubble is a
 * team, and thin links run from a bubble to the bubbles it has power over, so the canvas reads as
 * management layers under the main bubble. {@link TeamPhysics} moves agents and bubbles,
 * {@link LiquidGlass} draws the glass (flat pills if the shader is unavailable).
 *
 * <p>GpuWorkspace routes press, drag, release and wheel only for the single "canvas" hit region,
 * so agents and bubbles are hit-tested by hand here. Widgets on top (bubble orbs, zoom toolbar)
 * register their own regions; the link orb re-routes its drag to the canvas by taking
 * {@code ui.pressed}. World units are independent of zoom; pan and zoom ease toward targets.
 */
final class CanvasView {
    /** Logo size and agent hit radius in world units; melt is the glass smooth-union width. */
    static final float LOGO = 18, HIT = 17, MELT = 14;
    private static final double DOUBLE_CLICK = .35, CARD_DELAY = .35;
    private static final float DRAG_THRESHOLD = 4, NEW_BUBBLE_DISTANCE = 52, ORB_SIZE = 22;
    /** Links start and end this far inside the glass (world units), so the glass refracts them at the rim. */
    private static final float LINK_INSET = TeamPhysics.GLASS_RADIUS * .6f;
    /** A solo agent has no glass: its links stop a little outside the logo instead (as an inset into its would-be glass). */
    private static final float SOLO_INSET = TeamPhysics.GLASS_RADIUS - (LOGO / 2 + 6);
    /** nilmod HudSettings Blend: how much of the panel colour tints the frosted glass. */
    private static final float GLASS_BLEND = .10f;
    /** Half the height of a typical context menu, for matching a bubble's glass lip to a menu's; the gap a menu keeps from its bubble. */
    private static final float MENU_HALF = 84;
    /** The bubble card a context menu opens into: side padding, the strip its agents are pushed into, and its roundness. */
    private static final float CARD_PAD = 6, CARD_STRIP = 46, CARD_RADIUS = 26;

    /**
     * The bubble whose glass has become a card holding the open context menu: the menu's size, the card
     * and item positions this frame, and how open it is (0..1).
     */
    private BubbleLayout.Bubble menuBubble;
    private float menuW, menuH, menuBoxX, menuBoxY, cardX, cardY, cardW, cardH, menuOpenT, menuItemsT;
    /** Menu card animation: which way it is heading, when that started and from how open. */
    private boolean menuHeadingOpen;
    private double menuAnimStart;
    private float menuAnimFrom;
    private final Map<String, Point2D.Float> menuSlots = new HashMap<>();
    private static final String ORB = "canvas.orb.";
    private static final int LINE = 0xffd8d8d8, FLAT_BUBBLE = 0xff2a2a2a;

    /** One bubble's geometry this frame, in world units. */
    private static final class Blob {
        final BubbleLayout.Bubble bubble;
        final List<String> ids = new ArrayList<>();
        float[] circles = new float[30];
        int count;
        /** 0..1: how much glass shows (eased; glass appears once two or more members are really there). */
        float glass;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;

        Blob(BubbleLayout.Bubble bubble) { this.bubble = bubble; }

        void add(String id, float cx, float cy, float r) {
            if ((count + 1) * 3 > circles.length) circles = Arrays.copyOf(circles, circles.length * 2);
            circles[count * 3] = cx;
            circles[count * 3 + 1] = cy;
            circles[count * 3 + 2] = r;
            ids.add(id);
            count++;
        }

        void include(float cx, float cy, float r) {
            minX = Math.min(minX, cx - r); maxX = Math.max(maxX, cx + r);
            minY = Math.min(minY, cy - r); maxY = Math.max(maxY, cy + r);
        }

        float cx() { return (minX + maxX) / 2; }
        float cy() { return (minY + maxY) / 2; }

        /** Members whose glass is really present (not still popping in, nor pinched off by a drag or merging in). */
        int solid() {
            int n = 0;
            for (int i = 0; i < count; i++) if (circles[i * 3 + 2] > TeamPhysics.GLASS_RADIUS * .3f) n++;
            return n;
        }

        /** How far inside the would-be glass links stop: under the glass for groups, just outside the logo for a solo agent. */
        float inset() { return Ui.lerp(SOLO_INSET, LINK_INSET, glass); }

        /** The same melted field the glass shader draws (polynomial smin of member circles). */
        float sdf(float px, float py, Set<String> skip) {
            float d = 1e9f;
            for (int i = 0; i < count; i++) {
                if (circles[i * 3 + 2] < .5f || skip.contains(ids.get(i))) continue;
                float di = (float) Math.hypot(px - circles[i * 3], py - circles[i * 3 + 1]) - circles[i * 3 + 2];
                d = smin(d, di, MELT);
            }
            return d;
        }
    }

    private enum Mode { NONE, PRESS_AGENT, DRAG_AGENTS, PRESS_BUBBLE, DRAG_BUBBLE, LINK, MARQUEE, PAN }

    private final GpuWorkspace app;
    private final TeamPhysics physics;
    private LiquidGlass glass;
    private final LiquidGlass.Style style = new LiquidGlass.Style();
    private float x, y, w, h;
    private float zoom = 1, panX, panY, targetZoom = 1, targetPanX, targetPanY;
    private boolean fitted, cursorOwned;
    /** True once the user pans or zooms; until then the view refits when the panel is resized. */
    private boolean viewTouched;
    private float lastW, lastH;
    private List<Blob> blobs = List.of();
    /** Droplet previewing a new bubble while agents are carried into empty space (not part of the layout). */
    private Blob ghost;
    private static final BubbleLayout.Bubble GHOST = new BubbleLayout.Bubble("canvas-droplet", "", List.of());

    private Mode mode = Mode.NONE;
    private float pressX, pressY;
    private String pressAgent, lastClick;
    private double lastClickTime;
    private BubbleLayout.Bubble pressBubble, focusBubble, linkSource, dropTarget;
    private final Map<String, Point2D.Float> dragOffsets = new LinkedHashMap<>();
    private float grabX, grabY;
    private boolean dropValid, dropNew;
    private String dropText;
    private Rectangle2D.Float marquee;
    private Set<String> marqueeBase = Set.of();

    private String hoverAgent, hoverKey;
    private BubbleLayout.Bubble hoverBubble, orbBubble;
    private double hoverSince;

    /** Which handle the link being dragged came from: hierarchy (hand jobs) or communication (ask for help). */
    private BubbleLayout.Link linkKind = BubbleLayout.Link.HIERARCHY;
    /** A connection as drawn last frame: its key ("controller>child", or "a~b" for communication) and screen polyline. */
    private record LinkHit(String key, BubbleLayout.Connection connection, float[] points) {}
    private final List<LinkHit> linkHits = new ArrayList<>();
    /** The link under the pointer (nearest within {@link #LINK_HIT} px), and since when. */
    private LinkHit hoverLink;
    private double linkHoverSince;
    private static final float LINK_HIT = 6, DASH = 6, GAP = 5, PULSE = 16;
    /** Answered questions whose return pulse runs, with when it started; and how many ended questions were seen. */
    private record Returning(RunnerHost.Ask ask, double start) {}
    private final List<Returning> returning = new ArrayList<>();
    private long askEndedSeen = -1;

    private final Map<String, Double> born = new HashMap<>();
    private final Map<BubbleLayout.Bubble, Double> bubbleBorn = new IdentityHashMap<>();

    CanvasView(GpuWorkspace app) {
        this.app = app;
        this.physics = new TeamPhysics(app.layout);
    }

    float centerX() { return x + w / 2; }
    float top() { return y; }
    float bottom() { return y + h; }

    void born(String agentId) {
        born.put(agentId, app.ui.time);
        physics.stop(agentId);
    }

    void bubbleBorn(BubbleLayout.Bubble bubble) { if (bubble != null) bubbleBorn.put(bubble, app.ui.time); }

    /** Another project's team is on the canvas: no leftover motion, drags or menus, and the camera frames it. */
    void projectChanged() {
        physics.reset();
        physics.releaseAgents();
        mode = Mode.NONE;
        pressAgent = lastClick = hoverAgent = hoverKey = null;
        pressBubble = focusBubble = linkSource = dropTarget = hoverBubble = orbBubble = null;
        menuBubble = null;
        dragOffsets.clear();
        menuSlots.clear();
        born.clear();
        bubbleBorn.clear();
        if (app.overlays != null) app.overlays.closeMenu();
        fit(false);
    }

    /** An agent was put down somewhere by a remote drop: it starts from rest there instead of flinging. */
    void placed(String agentId) { physics.stop(agentId); }

    /** Releases the glass programs and textures (call before the GL context is destroyed). */
    void close() {
        if (glass != null) glass.close();
        glass = null;
    }

    /** Advances the physics by {@code seconds} with fixed steps (used by the smoke render). */
    void simulate(double seconds) {
        physics.wander = !app.reducedMotion;
        physics.simulate(seconds);
    }

    // ── Coordinates and hit tests ─────────────────────────────────────────

    /** Screen (UI unit) position of a world point. */
    Point2D.Float toScreen(float wx, float wy) { return new Point2D.Float(sx(wx), sy(wy)); }

    private float sx(float wx) { return x + panX + wx * zoom; }
    private float sy(float wy) { return y + panY + wy * zoom; }

    private Point2D.Float world() {
        return new Point2D.Float((app.ui.mx - x - panX) / zoom, (app.ui.my - y - panY) / zoom);
    }

    static float smin(float a, float b, float k) {
        if (k < .001f) return Math.min(a, b);
        float h = Ui.clamp(.5f + .5f * (b - a) / k, 0, 1);
        return Ui.lerp(b, a, h) - k * h * (1 - h);
    }

    private String hitAgent(Point2D.Float p) {
        String best = null;
        double bestDistance = Math.max(HIT, 9 / zoom);
        for (var a : app.agents) {
            var q = app.layout.positions.get(a.id());
            if (q == null || (menuOpenT > .01f && menuSlots.containsKey(a.id()))) continue; // drawn in a menu card, not here
            double d = p.distance(q);
            if (d < bestDistance) { bestDistance = d; best = a.id(); }
        }
        return best;
    }

    /** The bubble whose glass contains the point (the deepest one if several). */
    private Blob blobAt(Point2D.Float p, Set<String> skip) {
        Blob best = null;
        float bestD = 0;
        for (Blob b : blobs) {
            float d = b.sdf(p.x, p.y, skip);
            if (d < bestD) { bestD = d; best = b; }
        }
        return best;
    }

    /** Like {@link #blobAt} but only bubbles with glass: a solo agent has no bubble to hover, press or right-click. */
    private Blob bubbleAt(Point2D.Float p) {
        Blob best = null;
        float bestD = 0;
        for (Blob b : blobs) {
            if (b.glass < .5f) continue;
            float d = b.sdf(p.x, p.y, Set.of());
            if (d < bestD) { bestD = d; best = b; }
        }
        return best;
    }

    private Blob blobOf(BubbleLayout.Bubble bubble) {
        for (Blob b : blobs) if (b.bubble == bubble) return b;
        return null;
    }

    /** Bubble whose orbs should show: the cursor is on or just around it (including the orb column). */
    private Blob nearBlob(Point2D.Float p) {
        Blob best = null;
        float bestD = Float.MAX_VALUE;
        for (Blob b : blobs) {
            float orbs = 26 + ORB_SIZE / 2 + 4; // the orb column: add, hierarchy link and talk link
            float left = sx(b.minX) - 14, top = Math.min(sy(b.minY) - 14, sy(b.cy()) - orbs), right = sx(b.maxX) + ORB_SIZE + 22, bottom = Math.max(sy(b.maxY) + 14, sy(b.cy()) + orbs);
            if (app.ui.mx < left || app.ui.mx > right || app.ui.my < top || app.ui.my > bottom) continue;
            float d = b.sdf(p.x, p.y, Set.of());
            if (d < bestD) { bestD = d; best = b; }
        }
        return best;
    }

    // ── Frame ─────────────────────────────────────────────────────────────

    void draw(float px, float py, float pw, float ph) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        x = px; y = py; w = pw; h = ph;
        if (glass == null) glass = new LiquidGlass(gpu);

        stepPhysics();
        blobs = buildBlobs();
        easeGlass();
        if (!fitted) { fit(false); fitted = true; }
        else if (Math.abs(w - lastW) > .5f || Math.abs(h - lastH) > .5f) {
            if (!viewTouched) fit(false);
            else {
                // Keep whatever was centred in view centred after a resize.
                float dx = (w - lastW) / 2, dy = (h - lastH) / 2;
                panX += dx; targetPanX += dx; panY += dy; targetPanY += dy;
            }
        }
        lastW = w;
        lastH = h;
        easeCamera();

        ui.panel(x, y, w, h, Ui.CANVAS);
        ui.region("canvas", x, y, w, h, Ui.CURSOR_ARROW, null);
        updateHover();
        if (mode == Mode.DRAG_AGENTS) updateAgentDrop(world());
        if (mode == Mode.LINK) updateLinkDrop(world());

        gpu.clip(x, y, w, h);
        if (glass.ready()) {
            int masses = gatherMasses();
            glass.backdrop(gpu, app.backdrop, x, y, w, h, 12, sx(0), sy(0), zoom, app.reducedMotion ? 0 : ui.instant ? ui.time : ambientTime, Ui.CANVAS, massBuffer, masses);
        }
        drawLinks();
        layoutMenuBox();
        drawBubbles();
        drawLabels();
        drawAgents();
        drawOrbs();
        drawLinkPreview();
        if (marquee != null) {
            Render2D.fillRound(gpu, marquee.x, marquee.y, marquee.width, marquee.height, 4, 0x1fffffff);
        }
        drawChrome();
        gpu.unclip();
        updateCursor();
    }

    private final float[] massBuffer = new float[LiquidGlass.MAX_MASSES * 3];

    /** Every agent is a mass for the gravity grid; agents in bigger bubbles weigh a little more. Returns the count. */
    private int gatherMasses() {
        int n = 0;
        for (var a : app.agents) {
            if (n >= LiquidGlass.MAX_MASSES) break;
            var p = app.layout.positions.get(a.id());
            if (p == null) continue;
            BubbleLayout.Bubble home = app.layout.groupOf(a.id());
            int members = home == null ? 1 : home.members.size();
            massBuffer[n * 3] = p.x;
            massBuffer[n * 3 + 1] = p.y;
            // A Claude session is a bubble in its own right, so it pulls on the grid like one rather than
            // like a stray agent — otherwise a workspace of sessions leaves the backdrop almost flat and
            // the gravity look of the canvas disappears the moment you switch modes.
            massBuffer[n * 3 + 2] = members > 1 ? 1 + .12f * Math.min(members - 1, 6) : app.claudeMode() ? 1.1f : .75f;
            n++;
        }
        return n;
    }

    /** Seconds the ambient motion has run: the backdrop's clouds drift on this clock, so they hold still while it's paused. */
    private double ambientTime;

    private void stepPhysics() {
        Ui ui = app.ui;
        physics.wander = !app.reducedMotion;
        // Nobody is looking or using it: hold the drift where it is (it resumes from the same spot) instead of drawing it.
        boolean ambient = ui.instant || app.ambientMotion();
        physics.wanderPaused = !ambient;
        if (ambient) ambientTime += ui.dt;
        if (app.reducedMotion) {
            physics.advance(ui.dt);
            boolean moving = physics.peakSpeed() > TeamPhysics.SETTLING_SPEED * .25f;
            if (moving && mode != Mode.DRAG_AGENTS && mode != Mode.DRAG_BUBBLE) physics.settle(3);
        } else if (!ui.instant) {
            physics.advance(ui.dt);
        }
        if (ui.instant && !app.reducedMotion) return; // smoke render: simulate() drives time
        if (physics.settling()) ui.animating = true;
        // Ambient drift, or the last of it slowing to rest after a pause, at the ambient rate (the pacer holds it there).
        else if (physics.wander && (!physics.wanderPaused || physics.peakSpeed() > physics.restSpeed())) ui.wake(ui.time + 1 / 30.0);
    }

    private void easeCamera() {
        Ui ui = app.ui;
        float k = ui.instant ? 1 : 1 - (float) Math.exp(-16 * ui.dt);
        zoom += (targetZoom - zoom) * k;
        panX += (targetPanX - panX) * k;
        panY += (targetPanY - panY) * k;
        if (Math.abs(targetZoom - zoom) > .00002f || Math.abs(targetPanX - panX) > .01f || Math.abs(targetPanY - panY) > .01f) ui.animating = true;
        else { zoom = targetZoom; panX = targetPanX; panY = targetPanY; }
    }

    private List<Blob> buildBlobs() {
        Ui ui = app.ui;
        List<Blob> out = new ArrayList<>();
        for (var bubble : app.layout.bubbles) {
            Blob blob = new Blob(bubble);
            boolean anyStill = false;
            for (String id : bubble.members) {
                var p = app.layout.positions.get(id);
                if (p == null) continue;
                double bornAt = born.getOrDefault(id, -1.0);
                float pop = bornAt < 0 ? 1 : Ui.easeOutBack(ui.progress(bornAt, .45));
                float r = TeamPhysics.GLASS_RADIUS * Ui.lerp(.35f, 1, pop) + 1.5f * ui.ease("glass.hover." + id, id.equals(hoverAgent));
                if (physics.dragging(id)) {
                    // A dragged agent pulls a neck of glass with it, then pinches off once it is well clear.
                    float extent = TeamPhysics.estimatedExtent(bubble.members.size());
                    float away = (float) Math.hypot(p.x - bubble.x, p.y - bubble.y);
                    r *= 1 - Ui.clamp((away - extent - 6) / 60, 0, 1);
                } else {
                    anyStill = true;
                }
                blob.add(id, p.x, p.y, r);
            }
            if (blob.count == 0) continue;
            for (int i = 0; i < blob.count; i++) {
                // Labels, links and orbs follow the members that stay put, not the one being carried off.
                if (anyStill && physics.dragging(blob.ids.get(i))) continue;
                blob.include(blob.circles[i * 3], blob.circles[i * 3 + 1], Math.max(blob.circles[i * 3 + 2], TeamPhysics.GLASS_RADIUS * .6f));
            }
            out.add(blob);
        }
        liquidDropPreview(out);
        return out;
    }

    /**
     * While agents are carried, the glass previews the drop: they melt into the target bubble's
     * field, or gather in a droplet of their own where a new bubble would start.
     */
    private void liquidDropPreview(List<Blob> out) {
        Ui ui = app.ui;
        ghost = null;
        boolean carrying = mode == Mode.DRAG_AGENTS && !dragOffsets.isEmpty();
        for (Blob b : out) {
            float mergeT = ui.ease("merge." + b.bubble.id, carrying && b.bubble == dropTarget ? 1 : 0, 14);
            if (mergeT < .01f || !carrying) continue;
            float cx = b.cx(), cy = b.cy();
            for (String id : dragOffsets.keySet()) {
                var p = app.layout.positions.get(id);
                if (p == null || b.ids.contains(id)) continue;
                b.add(id, p.x, p.y, TeamPhysics.GLASS_RADIUS * mergeT);
                // Grow the bounds with the merge so the label and links move out of the way smoothly.
                b.include(Ui.lerp(cx, p.x, mergeT), Ui.lerp(cy, p.y, mergeT), TeamPhysics.GLASS_RADIUS * mergeT);
            }
        }
        float newT = ui.ease("canvas.droplet", carrying && dropNew ? 1 : 0, 14);
        if (!carrying || newT < .01f) return;
        ghost = new Blob(GHOST);
        for (String id : dragOffsets.keySet()) {
            var p = app.layout.positions.get(id);
            if (p == null) continue;
            ghost.add(id, p.x, p.y, TeamPhysics.GLASS_RADIUS * newT);
            ghost.include(p.x, p.y, TeamPhysics.GLASS_RADIUS);
        }
        if (ghost.count == 0) ghost = null;
    }

    /**
     * Glass shows for groups: it fades in at two members (including a merge preview) and out at one — a
     * lone agent in Team mode is one logo on the backdrop, not a bubble.
     *
     * <p>CLAUDE MODE IS THE EXCEPTION, and it is not a special case so much as the same rule read
     * properly: there every session is a bubble of its own and always will be, so "alone" is the only
     * state it has. Left on the Team rule the workspace came out as bare logos on a flat grid — none of
     * the glass, none of the refraction — which is not what the canvas looks like anywhere else.
     */
    private boolean glassAlways() { return app.claudeMode(); }

    private void easeGlass() {
        boolean lone = glassAlways();
        for (Blob b : blobs) b.glass = app.ui.ease("bubble.glass." + b.bubble.id, b.solid() >= (lone ? 1 : 2) ? 1 : 0, 14);
        if (ghost != null) ghost.glass = app.ui.ease("bubble.glass." + GHOST.id, ghost.solid() >= 2 ? 1 : 0, 14);
    }

    private void updateHover() {
        Ui ui = app.ui;
        boolean over = ui.hover("canvas") && ui.pressed == null && mode == Mode.NONE;
        Point2D.Float m = world();
        String agent = over ? hitAgent(m) : null;
        Blob inside = over && agent == null ? bubbleAt(m) : null;
        hoverAgent = agent;
        hoverBubble = inside == null ? null : inside.bubble;
        String key = agent != null ? "a:" + agent : inside != null ? "b:" + inside.bubble.id : null;
        if (!Objects.equals(key, hoverKey)) { hoverKey = key; hoverSince = ui.time; }
        LinkHit link = over && agent == null && inside == null && !ui.hoverPrefix(ORB) ? linkAt(ui.mx, ui.my) : null;
        if (link == null ? hoverLink != null : hoverLink == null || !hoverLink.key().equals(link.key())) linkHoverSince = ui.time;
        hoverLink = link;

        if (ui.hoverPrefix(ORB) && mode == Mode.NONE) return; // keep the orbs of the bubble they belong to
        if (over) {
            BubbleLayout.Bubble home = agent == null ? null : app.layout.groupOf(agent);
            Blob near = home != null ? blobOf(home) : nearBlob(m);
            orbBubble = near == null ? null : near.bubble;
        } else if (mode != Mode.LINK) {
            orbBubble = null;
        }
    }

    // ── Hierarchy links ───────────────────────────────────────────────────

    private static float bezier(float a, float b, float c, float d, float t) {
        float u = 1 - t;
        return u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d;
    }

    /**
     * Screen-space polyline for a parent→child link: a cubic from centre to centre with tangents
     * along the dominant axis, trimmed inside either bubble's glass so the ends run under the glass
     * (and bend through it) before they fade out; a solo agent's end stops just outside its logo.
     */
    private float[] linkCurve(Blob from, Blob to) { return linkCurve(from, to.cx(), to.cy(), to); }

    /** As above, ending at a free world point when {@code to} is null (the live link while dragging). */
    private float[] linkCurve(Blob from, float bx, float by, Blob to) {
        float ax = from.cx(), ay = from.cy();
        float dx = bx - ax, dy = by - ay;
        float c1x = ax, c1y = ay, c2x = bx, c2y = by;
        if (Math.abs(dy) >= Math.abs(dx) * .45f) {
            float k = Math.signum(dy) * Math.max(30, Math.abs(dy) * .55f);
            c1y += k; c2y -= k;
        } else {
            float k = Math.signum(dx) * Math.max(30, Math.abs(dx) * .55f);
            c1x += k; c2x -= k;
        }
        float[] c = {ax, ay, c1x, c1y, c2x, c2y, bx, by};
        float t0 = trim(c, from, 0, 1), t1 = to == null ? 1 : trim(c, to, 1, 0);
        if (Float.isNaN(t0) || Float.isNaN(t1) || t1 - t0 < .02f) return null;
        int n = 40;
        float[] out = new float[(n + 1) * 2];
        for (int i = 0; i <= n; i++) {
            float t = Ui.lerp(t0, t1, i / (float) n);
            out[i * 2] = sx(bezier(c[0], c[2], c[4], c[6], t));
            out[i * 2 + 1] = sy(bezier(c[1], c[3], c[5], c[7], t));
        }
        return out;
    }

    /** Parameter where the curve, walking from {@code start} toward {@code end}, first comes within {@link Blob#inset} of the blob's edge. */
    private static float trim(float[] c, Blob blob, float start, float end) {
        int steps = 64;
        float prev = start, inset = blob.inset();
        for (int i = 0; i <= steps; i++) {
            float t = Ui.lerp(start, end, i / (float) steps);
            float d = blob.sdf(bezier(c[0], c[2], c[4], c[6], t), bezier(c[1], c[3], c[5], c[7], t), Set.of());
            if (d > -inset) {
                if (i == 0) return t;
                float lo = prev, hi = t;
                for (int k = 0; k < 12; k++) {
                    float mid = (lo + hi) / 2;
                    float md = blob.sdf(bezier(c[0], c[2], c[4], c[6], mid), bezier(c[1], c[3], c[5], c[7], mid), Set.of());
                    if (md > -inset) hi = mid; else lo = mid;
                }
                return hi;
            }
            prev = t;
        }
        return Float.NaN;
    }

    /** A connection's key: "controller>child" for hierarchy links, "a~b" (ids in pair order) for communication-only ones. */
    static String linkKey(BubbleLayout.Connection c) {
        return c.mode() == BubbleLayout.Link.TALK ? BubbleLayout.pair(c.a().id, c.b().id).replace('|', '~') : c.controller().id + ">" + c.child().id;
    }

    /** The link whose screen polyline passes within {@link #LINK_HIT} of a point (the nearest), from the last frame's links. */
    private LinkHit linkAt(float px, float py) {
        LinkHit best = null;
        float bestD = LINK_HIT;
        for (LinkHit hit : linkHits) {
            float[] p = hit.points();
            for (int k = 0; k + 3 < p.length; k += 2) {
                float d = segmentDistance(px, py, p[k], p[k + 1], p[k + 2], p[k + 3]);
                if (d < bestD) { bestD = d; best = hit; }
            }
        }
        return best;
    }

    private static float segmentDistance(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
        float t = len < 1e-6f ? 0 : Ui.clamp(((px - ax) * dx + (py - ay) * dy) / len, 0, 1);
        return (float) Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    /** Open questions travelling on a connection (asked from one of its bubbles to the other). */
    private List<RunnerHost.Ask> asksOn(BubbleLayout.Connection c) {
        List<RunnerHost.Ask> out = new ArrayList<>();
        for (RunnerHost.Ask ask : app.asks.values()) if (onLink(ask, c)) out.add(ask);
        return out;
    }

    private static boolean onLink(RunnerHost.Ask ask, BubbleLayout.Connection c) {
        // A question put to the user travels on no connection: it has no bubble at the other end.
        if (ask.forUser() || ask.fromBubble() == null || ask.toBubble() == null) return false;
        return (ask.fromBubble().equals(c.a().id) && ask.toBubble().equals(c.b().id)) || (ask.fromBubble().equals(c.b().id) && ask.toBubble().equals(c.a().id));
    }

    private void drawLinks() {
        Ui ui = app.ui;
        Map<String, Blob> byId = new HashMap<>();
        for (Blob b : blobs) byId.put(b.bubble.id, b);
        linkHits.clear();
        // Questions that just ended: an answered one sends a pulse back along its link.
        if (askEndedSeen < 0) askEndedSeen = app.askEndedTotal;
        if (app.askEndedTotal != askEndedSeen) {
            long fresh = Math.min(app.askEndedTotal - askEndedSeen, app.askEnded.size());
            askEndedSeen = app.askEndedTotal;
            for (int i = (int) (app.askEnded.size() - fresh); i < app.askEnded.size(); i++)
                if (app.askEnded.get(i).state().equals("answered") && !app.reducedMotion) returning.add(new Returning(app.askEnded.get(i), ui.time));
        }
        returning.removeIf(r -> ui.time - r.start() > .7);
        boolean pulsing = !returning.isEmpty();
        // One link per connection: a shared bubble has one coming in from each controller.
        for (BubbleLayout.Connection c : app.layout.all()) {
            Blob a = byId.get(c.a().id), b = byId.get(c.b().id);
            if (a == null || b == null || a == b) continue;
            float[] pts = linkCurve(a, b);
            if (pts == null) continue;
            String key = linkKey(c);
            linkHits.add(new LinkHit(key, c, pts));
            List<RunnerHost.Ask> asks = asksOn(c);
            boolean hot = a.bubble == hoverBubble || b.bubble == hoverBubble || (hoverBubble == null && (a.bubble == orbBubble || b.bubble == orbBubble))
                    || (hoverLink != null && hoverLink.key().equals(key)) || !asks.isEmpty();
            float hotT = ui.ease("link.hot." + key, hot);
            switch (c.mode()) {
                case TALK -> ribbonPieces(dashes(pts, DASH, GAP), 1.1f, Ui.alpha(LINE, .26f + .29f * hotT));
                case HIERARCHY, BOTH -> {
                    float alpha = .3f + .3f * hotT;
                    ribbon(pts, 1.1f, Ui.alpha(LINE, alpha), true, true);
                    float[] along = lengths(pts);
                    float length = along[along.length - 1];
                    if (hotT > .01f) {
                        // Which way jobs go: a chevron pointing from the controller to the child.
                        float[] at = pointAt(pts, along, length * .55f);
                        List<float[]> strokes = new ArrayList<>();
                        for (float sign : new float[]{1, -1}) {
                            double angle = Math.atan2(at[3], at[2]) + Math.PI + sign * Math.toRadians(35);
                            strokes.add(new float[]{at[0], at[1], at[0] + 7 * (float) Math.cos(angle), at[1] + 7 * (float) Math.sin(angle)});
                        }
                        ribbonPieces(strokes, 1.1f, Ui.alpha(LINE, .8f * hotT));
                    }
                    if (c.mode() == BubbleLayout.Link.BOTH) {
                        // Communication too: two small dots at the middle of the link.
                        int dot = Ui.alpha(LINE, Math.min(1, alpha * 1.5f));
                        for (float offset : new float[]{-6, 6}) {
                            float[] at = pointAt(pts, along, length / 2 + offset);
                            Render2D.fillRound(app.gpu, at[0] - 1.6f, at[1] - 1.6f, 3.2f, 3.2f, 1.6f, dot);
                        }
                    }
                }
            }
            pulsing |= drawPulses(c, pts, asks);
        }
        if (pulsing && !app.reducedMotion) ui.wake(ui.time + 1 / 60.0);
    }

    /** Questions on a link: a bright segment travels from the asker's bubble to the helper's; an answer sends one back. */
    private boolean drawPulses(BubbleLayout.Connection c, float[] pts, List<RunnerHost.Ask> asks) {
        Ui ui = app.ui;
        float[] along = lengths(pts);
        float length = along[along.length - 1];
        boolean any = false;
        int n = Math.min(3, asks.size());
        if (!app.reducedMotion) for (int i = 0; i < n; i++) {
            RunnerHost.Ask ask = asks.get(i);
            double phase = ((ui.time / 1.4) + (double) i / Math.max(1, asks.size())) % 1.0;
            float t = easeInOut((float) phase);
            // The curve runs from a to b: a question from b travels the other way.
            float at = ask.fromBubble().equals(c.a().id) ? t * length : (1 - t) * length;
            ribbonPieces(List.of(slice(pts, along, Math.max(0, at - PULSE / 2), Math.min(length, at + PULSE / 2))), 1.6f, Ui.alpha(Ui.TEXT, .9f));
            any = true;
        }
        for (Returning r : returning) {
            if (!onLink(r.ask(), c)) continue;
            float t = easeInOut(Ui.clamp((float) ((ui.time - r.start()) / .7), 0, 1));
            float at = r.ask().fromBubble().equals(c.a().id) ? (1 - t) * length : t * length;
            ribbonPieces(List.of(slice(pts, along, Math.max(0, at - PULSE / 2), Math.min(length, at + PULSE / 2))), 1.6f, Ui.alpha(Ui.TEXT, .9f));
            any = true;
        }
        return any;
    }

    private static float easeInOut(float t) { return t < .5f ? 2 * t * t : 1 - (float) Math.pow(-2 * t + 2, 2) / 2; }

    /** Cumulative arc length at each point of a polyline. */
    static float[] lengths(float[] p) {
        int n = p.length / 2;
        float[] along = new float[Math.max(1, n)];
        for (int k = 1; k < n; k++) along[k] = along[k - 1] + (float) Math.hypot(p[k * 2] - p[k * 2 - 2], p[k * 2 + 1] - p[k * 2 - 1]);
        return along;
    }

    /** The point at arc length {@code s} and the unit tangent there: {x, y, tx, ty}. */
    static float[] pointAt(float[] p, float[] along, float s) {
        int n = p.length / 2;
        if (n < 2) return new float[]{p.length > 1 ? p[0] : 0, p.length > 1 ? p[1] : 0, 1, 0};
        s = Ui.clamp(s, 0, along[n - 1]);
        int k = 1;
        while (k < n - 1 && along[k] < s) k++;
        float seg = Math.max(1e-4f, along[k] - along[k - 1]), t = Ui.clamp((s - along[k - 1]) / seg, 0, 1);
        float dx = p[k * 2] - p[k * 2 - 2], dy = p[k * 2 + 1] - p[k * 2 - 1], len = Math.max(1e-4f, (float) Math.hypot(dx, dy));
        return new float[]{p[k * 2 - 2] + dx * t, p[k * 2 - 1] + dy * t, dx / len, dy / len};
    }

    /** The part of a polyline between arc lengths {@code s0} and {@code s1}. */
    static float[] slice(float[] p, float[] along, float s0, float s1) {
        List<Float> out = new ArrayList<>();
        float[] start = pointAt(p, along, s0), end = pointAt(p, along, s1);
        out.add(start[0]); out.add(start[1]);
        for (int k = 0; k < p.length / 2; k++) if (along[k] > s0 && along[k] < s1) { out.add(p[k * 2]); out.add(p[k * 2 + 1]); }
        out.add(end[0]); out.add(end[1]);
        float[] r = new float[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    /** A polyline cut into dashes {@code on} long with {@code off} gaps, by arc length from its start. */
    static List<float[]> dashes(float[] p, float on, float off) {
        float[] along = lengths(p);
        float length = along[along.length - 1];
        List<float[]> out = new ArrayList<>();
        for (float s = 0; s < length; s += on + off) out.add(slice(p, along, s, Math.min(length, s + on)));
        return out;
    }

    /**
     * Several polylines (dashes, a chevron's strokes, a pulse) as one feathered ribbon without faded ends: they share the
     * strips, joined by invisible bridges (repeated vertices with no alpha), so a dashed link is one set of submits.
     */
    private void ribbonPieces(List<float[]> pieces, float width, int colour) {
        GpuContext gpu = app.gpu;
        float full = Math.max(width, 1 / gpu.pixelScale()) / 2, inset = Math.min(Render2D.coverageInset(gpu.matrix), full);
        float half = full - inset, feather = Render2D.coverageRamp(gpu.matrix);
        var core = gpu.begin(GpuContext.TRIANGLE_STRIP);
        var left = gpu.begin(GpuContext.TRIANGLE_STRIP);
        var right = gpu.begin(GpuContext.TRIANGLE_STRIP);
        int clear = colour & 0xffffff;
        boolean first = true;
        for (float[] p : pieces) {
            int n = p.length / 2;
            if (n < 2) continue;
            for (int k = 0; k < n; k++) {
                int a = Math.max(0, k - 1), b = Math.min(n - 1, k + 1);
                float tx = p[b * 2] - p[a * 2], ty = p[b * 2 + 1] - p[a * 2 + 1], len = (float) Math.hypot(tx, ty);
                if (len < 1e-4f) { tx = 1; ty = 0; len = 1; }
                float nx = -ty / len, ny = tx / len, px = p[k * 2], py = p[k * 2 + 1];
                int reps = (k == 0 && !first ? 1 : 0) + 1 + (k == n - 1 ? 1 : 0);
                for (int r = 0; r < reps; r++) {
                    boolean bridge = (k == 0 && !first && r == 0) || (k == n - 1 && r == reps - 1);
                    int c = bridge ? clear : colour;
                    core.vertex(gpu.matrix, px + nx * half, py + ny * half, 0).color(c);
                    core.vertex(gpu.matrix, px - nx * half, py - ny * half, 0).color(c);
                    left.vertex(gpu.matrix, px + nx * half, py + ny * half, 0).color(c);
                    left.vertex(gpu.matrix, px + nx * (half + feather), py + ny * (half + feather), 0).color(clear);
                    right.vertex(gpu.matrix, px - nx * half, py - ny * half, 0).color(c);
                    right.vertex(gpu.matrix, px - nx * (half + feather), py - ny * (half + feather), 0).color(clear);
                }
            }
            first = false;
        }
        gpu.submit(core);
        gpu.submit(left);
        gpu.submit(right);
    }

    private static float smoothstep(float edge, float value) {
        float t = Ui.clamp(value / Math.max(1e-4f, edge), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /**
     * Draws a polyline as one feathered ribbon. Faded ends ramp alpha from nothing to full over the
     * first and last stretch of the whole curve: the part under the glass plus about 50 units
     * outside it (at most 35% of the length).
     */
    private void ribbon(float[] p, float width, int colour, boolean fadeStart, boolean fadeEnd) {
        int n = p.length / 2;
        if (n < 2) return;
        GpuContext gpu = app.gpu;
        float full = Math.max(width, 1 / gpu.pixelScale()) / 2, inset = Math.min(Render2D.coverageInset(gpu.matrix), full);
        float half = full - inset, feather = Render2D.coverageRamp(gpu.matrix);
        float[] nx = new float[n], ny = new float[n], along = new float[n];
        for (int k = 0; k < n; k++) {
            int a = Math.max(0, k - 1), b = Math.min(n - 1, k + 1);
            float tx = p[b * 2] - p[a * 2], ty = p[b * 2 + 1] - p[a * 2 + 1], len = (float) Math.hypot(tx, ty);
            if (len < 1e-4f) { tx = 1; ty = 0; len = 1; }
            nx[k] = -ty / len;
            ny[k] = tx / len;
            if (k > 0) along[k] = along[k - 1] + (float) Math.hypot(p[k * 2] - p[k * 2 - 2], p[k * 2 + 1] - p[k * 2 - 1]);
        }
        float length = along[n - 1], fade = Math.min(.35f * length, LINK_INSET * zoom + 50);
        var core = gpu.begin(GpuContext.TRIANGLE_STRIP);
        var left = gpu.begin(GpuContext.TRIANGLE_STRIP);
        var right = gpu.begin(GpuContext.TRIANGLE_STRIP);
        for (int k = 0; k < n; k++) {
            float px = p[k * 2], py = p[k * 2 + 1];
            float a = (fadeStart ? smoothstep(fade, along[k]) : 1) * (fadeEnd ? smoothstep(fade, length - along[k]) : 1);
            int c = Ui.alpha(colour, a), clear = c & 0xffffff;
            core.vertex(gpu.matrix, px + nx[k] * half, py + ny[k] * half, 0).color(c);
            core.vertex(gpu.matrix, px - nx[k] * half, py - ny[k] * half, 0).color(c);
            left.vertex(gpu.matrix, px + nx[k] * half, py + ny[k] * half, 0).color(c);
            left.vertex(gpu.matrix, px + nx[k] * (half + feather), py + ny[k] * (half + feather), 0).color(clear);
            right.vertex(gpu.matrix, px - nx[k] * half, py - ny[k] * half, 0).color(c);
            right.vertex(gpu.matrix, px - nx[k] * (half + feather), py - ny[k] * (half + feather), 0).color(clear);
        }
        gpu.submit(core);
        gpu.submit(left);
        gpu.submit(right);
    }

    // ── Bubbles and agents ────────────────────────────────────────────────

    private boolean bubbleSelected(Blob b) {
        var members = b.bubble.members;
        if (app.selection.isEmpty() || !app.selection.containsAll(members)) return false;
        return members.size() > 1 || focusBubble == b.bubble;
    }

    private void drawBubbles() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        boolean liquid = glass.ready();
        List<Blob> all = new ArrayList<>();
        for (Blob b : blobs) if (b.glass > .01f) all.add(b);
        if (ghost != null && ghost.glass > .01f) all.add(ghost);
        if (liquid && !all.isEmpty()) glass.capture(gpu, x, y, w, h);
        for (Blob b : all) {
            String id = b.bubble.id;
            boolean hovered = b.bubble == hoverBubble || (hoverAgent != null && b.ids.contains(hoverAgent)) || (b.bubble == orbBubble && ui.hoverPrefix(ORB));
            float hoverT = ui.ease("bubble.hover." + id, hovered);
            float selT = ui.ease("bubble.sel." + id, bubbleSelected(b));
            float dropT = ui.ease("bubble.drop." + id, dropTarget == b.bubble);
            boolean bad = dropTarget == b.bubble && !dropValid;
            double bornAt = bubbleBorn.getOrDefault(b.bubble, -1.0);
            float appear = bornAt < 0 ? 1 : Ui.easeOutBack(ui.progress(bornAt, .42));
            float fade = (bornAt < 0 ? 1 : ui.progress(bornAt, .18)) * b.glass;

            float cx = b.cx(), cy = b.cy(), grow = Ui.lerp(.6f, 1, appear);
            float[] screen = new float[b.count * 3];
            for (int i = 0; i < b.count; i++) {
                screen[i * 3] = sx(cx + (b.circles[i * 3] - cx) * grow);
                screen[i * 3 + 1] = sy(cy + (b.circles[i * 3 + 1] - cy) * grow);
                screen[i * 3 + 2] = b.circles[i * 3 + 2] * grow * zoom;
            }
            int ring = bad ? Ui.RED : 0xffffffff;
            float ringA = Math.max(.42f * selT, (bad ? .85f : .7f) * dropT);
            if (liquid) {
                glassStyle(style, hoverT + dropT);
                // Exactly the context menu's glass. Only the lip band is scaled so it is as many pixels deep as
                // a menu's (glass_rect's 11% of the short half-size), since a bubble is far smaller than a menu.
                style.band = .11f * MENU_HALF / TeamPhysics.GLASS_RADIUS;
                style.halfSize = TeamPhysics.GLASS_RADIUS * zoom;
                style.melt = MELT * zoom;
                float[] box = null;
                if (b.bubble == menuBubble && menuOpenT > .01f) {
                    // The whole bubble becomes the card: its outline eases from the bubble's bounds to the card, and
                    // the members' glass follows them into the top strip, so there is one rounded surface.
                    float e = menuOpenT;
                    // It starts (and ends, when closing) as a small round core hidden inside the bubble's own glass, so
                    // nothing pops when the menu finishes collapsing.
                    float core = TeamPhysics.GLASS_RADIUS * zoom, bw0 = core, bh0 = core;
                    float bx0 = sx(b.cx()) - core / 2, by0 = sy(b.cy()) - core / 2;
                    float bw = Ui.lerp(bw0, cardW, e), bh = Ui.lerp(bh0, cardH, e);
                    float r = Ui.lerp(core / 2, CARD_RADIUS, e);
                    box = new float[]{Ui.lerp(bx0, cardX, e), Ui.lerp(by0, cardY, e), bw, bh, r};
                    for (int i = 0; i < b.count; i++) {
                        Point2D.Float slot = menuSlots.get(b.ids.get(i));
                        if (slot == null) continue;
                        screen[i * 3] = Ui.lerp(screen[i * 3], slot.x, e);
                        screen[i * 3 + 1] = Ui.lerp(screen[i * 3 + 1], slot.y, e);
                        screen[i * 3 + 2] = Ui.lerp(screen[i * 3 + 2], 12, e);
                    }
                }
                style.ring = Ui.alpha(GpuContext.themed(ring), ringA);
                style.ringOffset = 4 * Math.max(.7f, zoom);
                style.ringWidth = 1;
                style.alpha = fade;
                glass.bubble(gpu, screen, b.count, style, box);
            } else {
                gpu.pushOpacity(fade);
                float bx = sx(b.minX), by = sy(b.minY), bw = (b.maxX - b.minX) * zoom, bh = (b.maxY - b.minY) * zoom, r = Math.min(bw, bh) / 2;
                Render2D.fillRound(gpu, bx, by, bw, bh, r, FLAT_BUBBLE);
                Render2D.strokeRound(gpu, bx, by, bw, bh, r, 1, Ui.alpha(0xffffffff, .16f + .14f * hoverT));
                if (ringA > .01f) Render2D.strokeRound(gpu, bx - 4, by - 4, bw + 8, bh + 8, r + 4, 1, Ui.alpha(ring, ringA));
                gpu.popOpacity();
            }
        }
    }

    /**
     * nilmod's Liquid Glass look, themed: a white tint over the frosted backdrop at a light Blend (a pale
     * grey on light themes, where white would vanish),
     * glass_rect's refraction and frost defaults, and the Arraylist Liquid rim (white with a light-facing
     * highlight on dark themes, a darker grey on light ones). {@code lift} brightens the rim for hover or drop.
     */
    /**
     * The bubble swells in place into a rounded card (kept inside the canvas): its agents are pushed into a row
     * along the top, and the menu fills the rest. Eases open or shut.
     */
    private void layoutMenuBox() {
        boolean open = menuBubble != null && app.overlays.bubbleMenuOpen();
        // Fixed-length curves both ways (an exponential ease closed in a few frames and read as a cut): opening
        // decelerates into the card; closing fades the items first, then eases the card back into the bubble.
        if (open != menuHeadingOpen) {
            menuHeadingOpen = open;
            menuAnimStart = app.ui.time;
            menuAnimFrom = menuOpenT;
        }
        float p = app.ui.progress(menuAnimStart, open ? .38 : .44);
        if (open) {
            float k = 1 - (1 - p) * (1 - p) * (1 - p);
            menuOpenT = Ui.lerp(menuAnimFrom, 1, k);
            menuItemsT = smooth(.5f, 1, menuOpenT);
        } else {
            float delay = Ui.clamp((p - .18f) / .82f, 0, 1);
            float k = delay < .5f ? 4 * delay * delay * delay : 1 - (float) Math.pow(-2 * delay + 2, 3) / 2;
            menuOpenT = Ui.lerp(menuAnimFrom, 0, k);
            menuItemsT = Math.min(menuItemsT, 1 - smooth(0, .36f, p));
        }
        Blob b = menuBubble == null ? null : blobOf(menuBubble);
        if (b == null || (!open && menuOpenT < .01f)) {
            menuBubble = null;
            menuOpenT = 0;
            menuSlots.clear();
            return;
        }
        cardW = menuW + CARD_PAD * 2;
        cardH = CARD_STRIP + menuH + CARD_PAD;
        cardX = Ui.clamp(sx(b.cx()) - cardW / 2, x + 10, Math.max(x + 10, x + w - 10 - cardW));
        cardY = Ui.clamp(sy(b.cy()) - cardH / 2, y + 10, Math.max(y + 10, y + h - 10 - cardH));
        menuBoxX = cardX + CARD_PAD;
        menuBoxY = cardY + CARD_STRIP;
        int n = b.ids.size();
        float step = Math.min(32, (cardW - 28) / Math.max(1, n));
        menuSlots.clear();
        for (int i = 0; i < n; i++) {
            menuSlots.put(b.ids.get(i), new Point2D.Float(cardX + cardW / 2 + (i - (n - 1) / 2f) * step, cardY + CARD_STRIP / 2 + 2));
        }
    }

    private static float smooth(float edge0, float edge1, float v) {
        float u = Ui.clamp((v - edge0) / (edge1 - edge0), 0, 1);
        return u * u * (3 - 2 * u);
    }

    /** An agent's screen position: its physics position, or on its way to a slot in an opening menu card. */
    private float[] agentScreen(String id, Point2D.Float p) {
        float ax = sx(p.x), ay = sy(p.y);
        Point2D.Float slot = menuOpenT > 0 ? menuSlots.get(id) : null;
        if (slot == null) return new float[]{ax, ay};
        float e = menuOpenT;
        return new float[]{Ui.lerp(ax, slot.x, e), Ui.lerp(ay, slot.y, e)};
    }

    /** The zoom an agent's logo is drawn at: the canvas zoom, easing to 1 while it sits in an opening menu card. */
    private float agentZoom(String id) {
        return menuOpenT > 0 && menuSlots.containsKey(id) ? Ui.lerp(zoom, 1, menuOpenT) : zoom;
    }

    /** Where the in-bubble menu's items go this frame ({x, y, item opacity}), or null when none is open. */
    float[] menuBox() {
        if (menuBubble == null) return null;
        return new float[]{menuBoxX, menuBoxY, menuItemsT};
    }

    private static void glassStyle(LiquidGlass.Style style, float lift) {
        boolean light = GpuContext.lightTheme();
        style.tint = light ? GpuContext.themed(0xff262626) : GpuContext.themed(0xffffffff);
        style.blend = GLASS_BLEND;
        style.refraction = .6f;
        style.clarity = .15f;
        style.frost = .15f;
        style.saturate = GpuContext.lightTheme() ? 1.8f : 2.6f;
        style.vivid = GpuContext.lightTheme() ? 1.25f : 1.6f;
        style.band = .11f;
        style.rimPower = 3;
        style.reach = 0;
        style.lipLight = .08f;
        style.rim = light ? Ui.alpha(GpuContext.themed(0xff6f6f6f), Math.min(1, .35f + .2f * lift))
                : Ui.alpha(GpuContext.themed(0xffffffff), Math.min(1, .16f + .16f * lift));
        style.rimWidth = 1;
        style.specular = light ? 0 : .35f;
        style.lightX = .4f;
        style.lightY = .9f;
        style.alpha = 1;
    }

    private final LiquidGlass.Style panelStyle = new LiquidGlass.Style();

    /**
     * Draws a liquid glass panel (UI units, Render2D corner radius) over whatever is under it, for
     * menus that belong to a grouped agent or bubble. Returns false when the glass is unavailable.
     */
    boolean glassPanel(float px, float py, float pw, float ph, float radius) {
        if (glass == null || !glass.ready()) return false;
        glassStyle(panelStyle, 0);
        boolean light = GpuContext.lightTheme();
        panelStyle.rim = light ? Ui.alpha(GpuContext.themed(0xff6f6f6f), .35f) : Ui.alpha(GpuContext.themed(0xffffffff), .16f);
        panelStyle.halfSize = Math.min(pw, ph) / 2;
        panelStyle.ring = 0;
        glass.panel(app.gpu, px, py, pw, ph, radius, panelStyle);
        return true;
    }

    /**
     * Under each bubble: its name while it is in play (hovered, selected, a drop or link target), and — whenever its
     * agents are working — who is working and what they are doing, a workflow's phase and progress included. An idle
     * bubble stays as it was: a name on hover and nothing else.
     */
    private void drawLabels() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        for (Blob b : blobs) {
            // In Claude mode the name is not a hover detail: the bubbles ARE the list of sessions you have
            // open, and a list you have to wave at to read is not a list.
            boolean show = b.bubble != menuBubble && (app.claudeMode() || b.bubble == hoverBubble
                    || (hoverAgent != null && b.ids.contains(hoverAgent))
                    || (b.bubble == orbBubble && ui.hoverPrefix(ORB)) || bubbleSelected(b) || b.bubble == dropTarget
                    || (mode == Mode.LINK && b.bubble == linkSource));
            List<String[]> working = b.bubble == menuBubble ? List.of() : workingIn(b);
            float t = ui.ease("label." + b.bubble.id, show);
            float workT = ui.ease("label.work." + b.bubble.id, !working.isEmpty());
            if (t < .01f && workT < .01f) continue;
            float width = Math.max(160, (b.maxX - b.minX) * zoom + 110);
            float cx = sx(b.cx()), ty = sy(b.maxY) + 14;
            if (t > .01f) {
                String text = gpu.ellipsize(b.bubble.name, width, 11, GpuContext.MEDIUM);
                gpu.pushOpacity(t);
                gpu.textMid(text, cx - gpu.textWidth(text, 11, GpuContext.MEDIUM) / 2, ty - (1 - t) * 3, 11, Ui.TEXT, GpuContext.MEDIUM);
                gpu.popOpacity();
            }
            if (workT < .01f || working.isEmpty()) continue;
            gpu.pushOpacity(workT);
            float ly = ty + (t > .01f ? 15 : 0);
            for (String[] line : working) {
                String who = gpu.ellipsize(line[0], width * .5f, 10.5f, GpuContext.MEDIUM);
                String what = gpu.ellipsize(line[1], width - gpu.textWidth(who, 10.5f, GpuContext.MEDIUM) - 8, 10.5f, GpuContext.REGULAR);
                float whoW = gpu.textWidth(who, 10.5f, GpuContext.MEDIUM), whatW = what.isEmpty() ? 0 : gpu.textWidth(what, 10.5f, GpuContext.REGULAR);
                float lx = cx - (whoW + (whatW > 0 ? 8 + whatW : 0)) / 2;
                gpu.textMid(who, lx, ly, 10.5f, Ui.TEXT_2, GpuContext.MEDIUM);
                if (whatW > 0) gpu.textMid(what, lx + whoW + 8, ly, 10.5f, Ui.TEXT_3, GpuContext.REGULAR);
                ly += 14;
            }
            gpu.popOpacity();
        }
    }

    /** How many working agents a bubble shows under it before the rest become a count. */
    private static final int WORKING_LINES = 3;

    /** The bubble's agents that are working: their name and what they are doing (a workflow says its phase). */
    private List<String[]> workingIn(Blob b) {
        List<String[]> out = new ArrayList<>();
        int more = 0;
        for (String id : b.ids) {
            String status = app.statuses.get(id);
            // A Claude session's status comes off its terminal, so "Waiting" (for a permission question)
            // is as much news as "Working" and shows the same way.
            if (!activeStatus(status) && !(app.claudeMode() && status != null)) continue;
            if (out.size() == WORKING_LINES) { more++; continue; }
            Team.Agent a = app.agent(id);
            String doing = app.doing(id);
            out.add(new String[]{a == null ? "Agent" : a.name(), doing == null || doing.isBlank() ? status.toLowerCase(Locale.ROOT) : doing});
        }
        if (more > 0) out.add(new String[]{"and " + more + " more", ""});
        return out;
    }

    private static boolean activeStatus(String status) {
        return "Working".equals(status) || "Thinking".equals(status) || "Discussing".equals(status);
    }

    private void drawAgents() {
        // During a run, agents with nothing to do fade back so the busy ones stand out.
        boolean dimIdle = false;
        if (app.busy) for (var a : app.agents) if (activeStatus(app.statuses.get(a.id()))) { dimIdle = true; break; }
        for (var a : app.agents) if (!physics.dragging(a.id()) && !a.id().equals(hoverAgent)) drawAgent(a, dimIdle);
        for (var a : app.agents) if (physics.dragging(a.id()) || a.id().equals(hoverAgent)) drawAgent(a, dimIdle);
    }

    private void drawAgent(Team.Agent a, boolean dimIdle) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = a.id();
        var p = app.layout.positions.get(id);
        if (p == null) return;
        float[] at = agentScreen(id, p);
        // In an opening menu card the logo eases from its zoomed size to its size at zoom 1, which the card's strip is
        // laid out for, and back as the card closes; the outline's gap and width follow.
        float cx = at[0], cy = at[1], z = agentZoom(id);
        BubbleLayout.Bubble home = app.layout.groupOf(id);
        Blob blob = home == null ? null : blobOf(home);
        boolean bubbleSelected = blob != null && blob.glass > .5f && bubbleSelected(blob);

        float hoverT = ui.ease("agent.hover." + id, id.equals(hoverAgent));
        float liftT = ui.ease("agent.lift." + id, physics.dragging(id));
        float selT = ui.ease("agent.sel." + id, app.selection.contains(id) && !bubbleSelected);
        float focusT = ui.ease("agent.focus." + id, id.equals(app.selected));
        double bornAt = born.getOrDefault(id, -1.0);
        float pop = bornAt < 0 ? 1 : Ui.easeOutBack(ui.progress(bornAt + .06, .4));

        float size = LOGO * z * (1 + .08f * hoverT + .12f * liftT) * Ui.lerp(.4f, 1, pop);
        if (selT > .01f) {
            // Selection outlines the logo's own shape, a small gap away from it.
            float gap = (.3f + .5f * Ui.easeOut(selT)) * Math.max(.8f, z);
            app.icons.providerOutline(a.provider(), a.model(), cx - size / 2, cy - size / 2, size, gap, .95f * Math.max(.8f, z),
                    Ui.alpha(0xffededed, (.6f + .3f * focusT) * selT));
        }
        boolean dim = dimIdle && !activeStatus(app.statuses.get(id)) && !id.equals(hoverAgent) && !physics.dragging(id);
        float alpha = Ui.lerp(1, .45f, ui.ease("agent.dim." + id, dim));
        app.icons.provider(a.provider(), a.model(), cx - size / 2, cy - size / 2, size, Math.round(255 * alpha));
    }

    // ── Orbs: add agent and link handle ───────────────────────────────────

    private void drawOrbs() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        for (Blob b : blobs) {
            String id = b.bubble.id;
            boolean show = mode == Mode.NONE && b.bubble == orbBubble && !app.overlays.menuOpen() && menuBubble == null;
            float t = ui.ease("orb." + id, show ? 1 : 0, 20);
            if (t < .01f) continue;
            float ox = sx(b.maxX) + 8 + ORB_SIZE / 2, cy = sy(b.cy());
            float addY = cy - 26, linkY = cy, talkY = cy + 26;
            float pop = Ui.easeOutBack(t);
            orb(ORB + "add." + id, "plus", ox, addY, pop, t, "Add an agent to " + b.bubble.name, () -> addInto(b));
            BubbleLayout.Bubble source = b.bubble;
            orb(ORB + "link." + id, "network", ox, linkY, pop, t, "Drag onto a bubble to hand it jobs", null);
            orb(ORB + "talk." + id, "messages-square", ox, talkY, pop, t, "Drag onto a bubble so their agents can ask each other for help", null);
            if (t > .5f && mode == Mode.NONE) {
                // Pressing a link orb takes over the canvas drag so drag() and release() come here.
                ui.region(ORB + "link." + id, ox - ORB_SIZE / 2, linkY - ORB_SIZE / 2, ORB_SIZE, ORB_SIZE, Ui.CURSOR_HAND, null, () -> startLink(source, BubbleLayout.Link.HIERARCHY));
                ui.region(ORB + "talk." + id, ox - ORB_SIZE / 2, talkY - ORB_SIZE / 2, ORB_SIZE, ORB_SIZE, Ui.CURSOR_HAND, null, () -> startLink(source, BubbleLayout.Link.TALK));
            }
        }
    }

    private void orb(String id, String icon, float cx, float cy, float pop, float alpha, String tip, Runnable click) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float s = ORB_SIZE * Ui.lerp(.6f, 1, pop);
        if (alpha > .5f && click != null) ui.region(id, cx - ORB_SIZE / 2, cy - ORB_SIZE / 2, ORB_SIZE, ORB_SIZE, Ui.CURSOR_HAND, click);
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        float pressT = ui.ease("press." + id, ui.held(id) ? 1 : 0, 30);
        s *= 1 - .08f * pressT;
        gpu.pushOpacity(alpha);
        float r = 6 * s / ORB_SIZE;
        Render2D.fillRound(gpu, cx - s / 2, cy - s / 2, s, s, r, Ui.mix(0xff2e2e2e, 0xff3a3a3a, hoverT));
        float is = 12 * Ui.lerp(.6f, 1, pop);
        app.icons.draw("ui/" + icon, cx - is / 2, cy - is / 2, is, Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT));
        gpu.popOpacity();
        ui.tooltip(id, tip);
    }

    private void addInto(Blob b) {
        Point2D.Float at = new Point2D.Float(b.maxX + 6, b.cy());
        app.addAgent(at, b.bubble);
    }

    private void startLink(BubbleLayout.Bubble source, BubbleLayout.Link kind) {
        if (!app.editable()) return;
        app.ui.pressed = "canvas";
        mode = Mode.LINK;
        linkKind = kind;
        linkSource = source;
        dropTarget = null;
        pressX = app.ui.mx;
        pressY = app.ui.my;
    }

    /** The link being dragged out of a bubble's handle: the same curve a real link would take. */
    private void drawLinkPreview() {
        if (mode != Mode.LINK || linkSource == null) return;
        Blob source = blobOf(linkSource);
        if (source == null) return;
        Blob target = dropTarget == null ? null : blobOf(dropTarget);
        Point2D.Float m = world();
        float[] pts = target != null && target != source ? linkCurve(source, target) : linkCurve(source, m.x, m.y, null);
        if (pts == null) return;
        int colour = target == null ? Ui.alpha(LINE, .6f) : dropValid ? 0xffffffff : Ui.RED;
        if (linkKind == BubbleLayout.Link.TALK) ribbonPieces(dashes(pts, DASH, GAP), 1.3f, colour);
        else ribbon(pts, 1.3f, colour, true, false);
    }

    // ── Chrome ────────────────────────────────────────────────────────────

    private void drawChrome() {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float bh = 30, bw = 4 + 26 + 46 + 26 + 9 + 26 + 4, bx = x + w - bw - 10, by = y + h - bh - 10;
        ui.region("canvastools", bx, by, bw, bh, Ui.CURSOR_ARROW, null);
        Render2D.fillRound(gpu, bx, by, bw, bh, 8, 0xff1b1b1b);
        float cx = bx + 4;
        ui.iconButton("zoom.out", "zoom-out", cx, by + 2, 26, 14, "Zoom out", () -> zoomBy(1 / 1.25f));
        cx += 26;
        String pct = Math.round(targetZoom * 100) + "%";
        ui.region("zoom.reset", cx, by + 2, 46, 26, Ui.CURSOR_HAND, () -> zoomTo(1));
        float resetT = ui.ease("hover.zoom.reset", ui.hover("zoom.reset"));
        gpu.textMid(pct, cx + (46 - gpu.textWidth(pct, 11.5f, GpuContext.MEDIUM)) / 2, by + bh / 2, 11.5f, Ui.mix(Ui.TEXT_2, Ui.TEXT, resetT), GpuContext.MEDIUM);
        ui.tooltip("zoom.reset", "Reset zoom");
        cx += 46;
        ui.iconButton("zoom.in", "zoom-in", cx, by + 2, 26, 14, "Zoom in", () -> zoomBy(1.25f));
        cx += 26 + 4;
        gpu.fill(cx, by + 8, cx + 1 / gpu.pixelScale(), by + bh - 8, 0xff333333);
        cx += 5;
        ui.iconButton("zoom.fit", "maximize", cx, by + 2, 26, 14, "Fit team\tF", () -> fit(true));
        drawTemplateHint(by, bh);
    }

    /** A project still on the starter team, with templates saved: offer to start from one, across from the zoom controls. */
    private void drawTemplateHint(float by, float bh) {
        if (app.busy || !TeamTemplates.isStarterTeam(app.agents) || app.templates.list().isEmpty()) return;
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String label = "Start from a template";
        float pw = 12 + 14 + 8 + gpu.textWidth(label, 12, GpuContext.MEDIUM) + 14, px = x + 10;
        if (px + pw > x + w - 180) return; // no room beside the zoom controls
        String id = "canvas.templates";
        ui.region(id, px, by, pw, bh, Ui.CURSOR_HAND, app::openTeamTemplates);
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, px, by, pw, bh, 8, Ui.mix(0xff1b1b1b, 0xff262626, hoverT));
        int colour = Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT);
        app.icons.draw("ui/layout-template", px + 12, by + bh / 2 - 7, 14, colour);
        gpu.textMid(label, px + 12 + 14 + 8, by + bh / 2, 12, colour, GpuContext.MEDIUM);
        ui.tooltip(id, "Replace the starter team with a saved layout");
    }

    private void updateCursor() {
        Ui ui = app.ui;
        int want = -1;
        if (mode == Mode.PAN || mode == Mode.DRAG_AGENTS || mode == Mode.DRAG_BUBBLE) want = Ui.CURSOR_MOVE;
        else if (mode == Mode.LINK) want = Ui.CURSOR_HAND;
        else if (ui.hover("canvas") && ui.pressed == null && (hoverAgent != null || hoverBubble != null)) want = Ui.CURSOR_HAND;
        if (want >= 0) { ui.cursorOverride = want; cursorOwned = true; }
        else if (cursorOwned) { ui.cursorOverride = -1; cursorOwned = false; }
    }

    // ── Camera ────────────────────────────────────────────────────────────

    /** Frames every bubble (and its label) in the view. */
    void fit(boolean animate) {
        viewTouched = false;
        if (w <= 0) return;
        blobs = buildBlobs();
        if (blobs.isEmpty()) return;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Blob b : blobs) {
            minX = Math.min(minX, b.minX); minY = Math.min(minY, b.minY);
            maxX = Math.max(maxX, b.maxX + 30); maxY = Math.max(maxY, b.maxY + 26);
        }
        float bw = Math.max(1, maxX - minX), bh = Math.max(1, maxY - minY);
        targetZoom = Ui.clamp(Math.min((w - 140) / bw, (h - 150) / bh), .4f, 1.3f);
        targetPanX = w / 2 - (minX + bw / 2) * targetZoom;
        targetPanY = h / 2 + 4 - (minY + bh / 2) * targetZoom;
        if (!animate) { zoom = targetZoom; panX = targetPanX; panY = targetPanY; }
    }

    private void zoomBy(float factor) { zoomTo(targetZoom * factor); }

    private void zoomTo(float value) {
        viewTouched = true;
        float next = Ui.clamp(value, .35f, 2.5f);
        float wx = (w / 2 - targetPanX) / targetZoom, wy = (h / 2 - targetPanY) / targetZoom;
        targetPanX = w / 2 - wx * next;
        targetPanY = h / 2 - wy * next;
        targetZoom = next;
    }

    void scroll(double dy) {
        viewTouched = true;
        Ui ui = app.ui;
        float next = Ui.clamp(targetZoom * (float) Math.pow(1.12, dy), .35f, 2.5f);
        float wx = (ui.mx - x - targetPanX) / targetZoom, wy = (ui.my - y - targetPanY) / targetZoom;
        targetPanX = ui.mx - x - wx * next;
        targetPanY = ui.my - y - wy * next;
        targetZoom = next;
    }

    // ── Hover cards and drag hints ────────────────────────────────────────

    /** Floating agent hover card and the drag hint, drawn above the other panels. */
    void drawOverlay() {
        Ui ui = app.ui;
        if (mode == Mode.DRAG_AGENTS || mode == Mode.LINK) { drawDragHint(); return; }
        if (hoverAgent == null && hoverLink != null && mode == Mode.NONE && ui.hover("canvas")) {
            if (!ui.instant && ui.time - linkHoverSince < CARD_DELAY) { ui.wake(linkHoverSince + CARD_DELAY); return; }
            linkCard(hoverLink.connection(), Ui.easeOut(ui.progress(linkHoverSince + CARD_DELAY, .16)));
            return;
        }
        if (hoverAgent == null || mode != Mode.NONE || !ui.hover("canvas")) return;
        if (!ui.instant && ui.time - hoverSince < CARD_DELAY) { ui.wake(hoverSince + CARD_DELAY); return; }
        float t = Ui.easeOut(ui.progress(hoverSince + CARD_DELAY, .16));
        if (hoverAgent != null) agentCard(hoverAgent, t);
    }

    private float[] placeCard(float anchorLeft, float anchorRight, float anchorY, float cw, float ch) {
        Ui ui = app.ui;
        float cx = anchorRight + 12;
        if (cx + cw > ui.w - 8) cx = anchorLeft - 12 - cw;
        cx = Ui.clamp(cx, 8, ui.w - cw - 8);
        float cy = Ui.clamp(anchorY - ch / 2, 8, ui.h - ch - 8);
        return new float[]{cx, cy};
    }

    private void cardFrame(float cx, float cy, float cw, float ch, float t, boolean fromLeft) {
        GpuContext gpu = app.gpu;
        gpu.pushOpacity(t);
        gpu.pushTransform();
        gpu.translate((1 - t) * (fromLeft ? -5 : 5), 0);
        app.ui.shadow(cx, cy, cw, ch, 10, 16, .4f);
        Render2D.fillRound(gpu, cx, cy, cw, ch, 10, 0xff1c1c1c);
    }

    private void cardEnd() {
        app.gpu.popTransform();
        app.gpu.popOpacity();
    }

    private void agentCard(String agentId, float t) {
        GpuContext gpu = app.gpu;
        Team.Agent a = app.agent(agentId);
        var p = app.layout.positions.get(agentId);
        if (a == null || p == null) return;
        BubbleLayout.Bubble home = app.layout.groupOf(agentId);
        String status = app.statuses.get(agentId), doing = app.doing(agentId);
        float cw = 264, pad = 13, inner = cw - pad * 2;
        List<String> doingLines = doing == null ? List.of() : gpu.wrap(doing, inner, 12.5f, GpuContext.MEDIUM);
        if (doingLines.size() > 2) doingLines = List.of(doingLines.get(0), gpu.ellipsize(doingLines.get(1) + "…", inner, 12.5f, GpuContext.MEDIUM));
        List<String> role = a.role().isBlank() ? List.of() : gpu.wrap(a.role(), inner, 11.5f, GpuContext.REGULAR);
        if (role.size() > 2) role = List.of(role.get(0), gpu.ellipsize(role.get(1) + "…", inner, 11.5f, GpuContext.REGULAR));
        float ch = pad + 22 + 18 + 10 + Math.max(1, doingLines.size()) * 18 + (role.isEmpty() ? 0 : 6 + role.size() * 16) + 12 + 1 + 10 + 14 + pad;

        // Beside the agent's bubble rather than on top of its teammates.
        Blob blob = home == null ? null : blobOf(home);
        float[] screen = agentScreen(agentId, p);
        float ax = screen[0], ay = screen[1], reach = 16 * agentZoom(agentId);
        float left = blob == null ? ax - reach : sx(blob.minX), right = blob == null ? ax + reach : sx(blob.maxX) + (home == orbBubble ? ORB_SIZE + 10 : 0);
        float[] at = placeCard(left, right, ay, cw, ch);
        float cx = at[0], cy = at[1];
        cardFrame(cx, cy, cw, ch, t, cx > ax);

        float ty = cy + pad;
        app.icons.provider(a.provider(), a.model(), cx + pad, ty + 1, 20, 255);
        float statusW = status == null ? 0 : gpu.textWidth(status, 11, GpuContext.MEDIUM);
        float nameMax = inner - 30 - (status == null ? 0 : statusW + 10);
        gpu.textMid(gpu.ellipsize(a.name(), nameMax, 13.5f, GpuContext.SEMIBOLD), cx + pad + 30, ty + 11, 13.5f, Ui.TEXT, GpuContext.SEMIBOLD);
        if (status != null) gpu.textMid(status, cx + cw - pad - statusW, ty + 11, 11, Ui.TEXT_3, GpuContext.MEDIUM);
        ty += 22;
        String provider = gpu.ellipsize(Icons.providerLabel(a.provider()), inner, 11, GpuContext.REGULAR);
        float providerW = gpu.textWidth(provider, 11, GpuContext.REGULAR);
        gpu.textMid(provider, cx + pad, ty + 8, 11, Ui.TEXT_3, GpuContext.REGULAR);
        String model = a.model().isBlank() ? "default model" : a.model();
        if (inner - providerW - 8 > 20)
            gpu.textMid(gpu.ellipsize(model, inner - providerW - 8, 11, GpuContext.REGULAR), cx + pad + providerW + 8, ty + 8, 11, Ui.TEXT_4, GpuContext.REGULAR);
        ty += 18 + 10;
        if (doingLines.isEmpty()) {
            gpu.textMid(status == null ? "Idle" : status, cx + pad, ty + 9, 12.5f, Ui.TEXT_3, GpuContext.MEDIUM);
            ty += 18;
        } else {
            for (String line : doingLines) {
                gpu.textMid(line, cx + pad, ty + 9, 12.5f, Ui.TEXT, GpuContext.MEDIUM);
                ty += 18;
            }
        }
        if (!role.isEmpty()) {
            ty += 6;
            for (String line : role) {
                gpu.textMid(line, cx + pad, ty + 8, 11.5f, Ui.TEXT_2, GpuContext.REGULAR);
                ty += 16;
            }
        }
        ty += 12;
        app.ui.hairline(cx + pad, ty, cx + cw - pad, 0xff2a2a2a);
        ty += 11;
        String where = home == null ? "No bubble" : (agentId.equals(app.layout.lead(home)) ? "Lead of " : "Member of ") + home.name;
        gpu.textMid(gpu.ellipsize(where, inner, 11, GpuContext.REGULAR), cx + pad, ty + 6.5f, 11, Ui.TEXT_3, GpuContext.REGULAR);
        cardEnd();
    }

    /** What a connection is, for its hover card and menu: its first line, then how to change it. */
    static String[] linkText(BubbleLayout.Connection c) {
        return switch (c.mode()) {
            case HIERARCHY -> new String[]{"“" + c.controller().name + "” controls “" + c.child().name + "”", "Right-click to change"};
            case BOTH -> new String[]{"“" + c.controller().name + "” controls “" + c.child().name + "”", "Their agents can ask each other for help · right-click to change"};
            case TALK -> new String[]{"“" + c.a().name + "” and “" + c.b().name + "” can ask each other for help", "Right-click to change"};
        };
    }

    /** "UiDesigner1 is asking BackendDev1 · 41s" */
    private String askLine(RunnerHost.Ask ask) {
        return nameOf(ask.from()) + " is asking " + nameOf(ask.by()) + " · " + AgentProcess.duration(Math.max(0, (System.currentTimeMillis() - ask.startedAt()) / 1000));
    }

    /** The hovered link's card by the pointer: what it is, how to change it, and the questions travelling on it. */
    private void linkCard(BubbleLayout.Connection c, float t) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String[] text = linkText(c);
        List<String> lines = new ArrayList<>(List.of(text));
        for (RunnerHost.Ask ask : asksOn(c)) lines.add(askLine(ask));
        if (lines.size() > 2) ui.wake(ui.time + 1);
        float cw = 16;
        for (int i = 0; i < lines.size(); i++) cw = Math.max(cw, gpu.textWidth(gpu.ellipsize(lines.get(i), 360, i == 0 ? 12 : 11, i == 0 ? GpuContext.MEDIUM : GpuContext.REGULAR), i == 0 ? 12 : 11, i == 0 ? GpuContext.MEDIUM : GpuContext.REGULAR) + 24);
        float ch = 14 + 18 + (lines.size() - 1) * 16 + 10;
        float cx = Ui.clamp(ui.mx + 16, 6, ui.w - cw - 6), cy = Ui.clamp(ui.my + 20, 6, ui.h - ch - 6);
        cardFrame(cx, cy, cw, ch, t, false);
        float ty = cy + 14 + 6;
        for (int i = 0; i < lines.size(); i++) {
            boolean head = i == 0;
            gpu.textMid(gpu.ellipsize(lines.get(i), 360, head ? 12 : 11, head ? GpuContext.MEDIUM : GpuContext.REGULAR), cx + 12, ty, head ? 12 : 11, head ? Ui.TEXT : i == 1 ? Ui.TEXT_3 : Ui.TEXT_2, head ? GpuContext.MEDIUM : GpuContext.REGULAR);
            ty += head ? 18 : 16;
        }
        cardEnd();
    }

    private void drawDragHint() {
        if (dropText == null) return;
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        int colour = dropValid ? Ui.TEXT : Ui.RED;
        String text = gpu.ellipsize(dropText, 320, 11.5f, GpuContext.MEDIUM);
        float tw = gpu.textWidth(text, 11.5f, GpuContext.MEDIUM), bw = tw + 20, bh = 26;
        float bx = Ui.clamp(ui.mx + 16, 6, ui.w - bw - 6), by = Ui.clamp(ui.my + 20, 6, ui.h - bh - 6);
        float t = ui.ease("canvas.drophint", 1, 20);
        gpu.pushOpacity(t);
        ui.shadow(bx, by, bw, bh, 8, 12, .35f);
        Render2D.fillRound(gpu, bx, by, bw, bh, 8, 0xff202020);
        gpu.textMid(text, bx + 10, by + bh / 2, 11.5f, colour, GpuContext.MEDIUM);
        gpu.popOpacity();
    }

    // ── Interaction ───────────────────────────────────────────────────────

    void press(int button, int mods) {
        Ui ui = app.ui;
        mode = Mode.NONE;
        dropTarget = null;
        dropText = null;
        pressX = ui.mx;
        pressY = ui.my;
        if (button == GLFW_MOUSE_BUTTON_MIDDLE) {
            mode = Mode.PAN;
            grabX = ui.mx - panX;
            grabY = ui.my - panY;
            return;
        }
        boolean shift = (mods & GLFW_MOD_SHIFT) != 0;
        double now = ui.time;
        Point2D.Float m = world();
        String agent = hitAgent(m);
        if (agent != null) {
            boolean twice = agent.equals(lastClick) && now - lastClickTime < DOUBLE_CLICK;
            lastClick = twice ? null : agent;
            lastClickTime = now;
            focusBubble = null;
            if (twice) { app.overlays.agentEditor(agent); return; }
            if (shift) {
                if (!app.selection.remove(agent)) app.selection.add(agent);
                return;
            }
            if (!app.selection.contains(agent)) { app.selection.clear(); app.selection.add(agent); }
            app.select(agent);
            pressAgent = agent;
            mode = Mode.PRESS_AGENT;
            return;
        }
        Blob blob = bubbleAt(m);
        if (blob != null) {
            String key = "b:" + blob.bubble.id;
            boolean twice = key.equals(lastClick) && now - lastClickTime < DOUBLE_CLICK;
            lastClick = twice ? null : key;
            lastClickTime = now;
            if (twice) { renameBubble(blob.bubble); return; }
            if (shift) { app.selection.addAll(blob.bubble.members); return; }
            pressBubble = blob.bubble;
            grabX = blob.bubble.x - m.x;
            grabY = blob.bubble.y - m.y;
            mode = Mode.PRESS_BUBBLE;
            return;
        }
        boolean twice = "empty".equals(lastClick) && now - lastClickTime < DOUBLE_CLICK;
        lastClick = twice ? null : "empty";
        lastClickTime = now;
        if (twice) { app.addAgent(m, null); return; }
        focusBubble = null;
        marqueeBase = shift ? Set.copyOf(app.selection) : Set.of();
        if (!shift) app.selection.clear();
        marquee = new Rectangle2D.Float(ui.mx, ui.my, 0, 0);
        mode = Mode.MARQUEE;
    }

    void drag() {
        Ui ui = app.ui;
        Point2D.Float m = world();
        boolean moved = Math.hypot(ui.mx - pressX, ui.my - pressY) >= DRAG_THRESHOLD;
        switch (mode) {
            case PAN -> {
                viewTouched = true;
                panX = targetPanX = ui.mx - grabX;
                panY = targetPanY = ui.my - grabY;
            }
            case MARQUEE -> {
                marquee = new Rectangle2D.Float(Math.min(ui.mx, pressX), Math.min(ui.my, pressY), Math.abs(ui.mx - pressX), Math.abs(ui.my - pressY));
                app.selection.clear();
                app.selection.addAll(marqueeBase);
                for (var a : app.agents) {
                    var p = app.layout.positions.get(a.id());
                    if (p != null && marquee.contains(sx(p.x), sy(p.y))) app.selection.add(a.id());
                }
            }
            case PRESS_AGENT -> {
                if (!moved) return;
                dragOffsets.clear();
                var anchor = app.layout.positions.get(pressAgent);
                List<String> carried = app.selection.contains(pressAgent) && app.selection.size() > 1 ? List.copyOf(app.selection) : List.of(pressAgent);
                for (String id : carried) {
                    var p = app.layout.positions.get(id);
                    if (p == null || anchor == null) continue;
                    float ox = p.x - anchor.x, oy = p.y - anchor.y, len = (float) Math.hypot(ox, oy);
                    // Carried agents bunch up behind the one under the cursor.
                    if (len > 40) { ox *= 40 / len; oy *= 40 / len; }
                    dragOffsets.put(id, new Point2D.Float(ox, oy));
                }
                mode = Mode.DRAG_AGENTS;
                dragAgents(m);
            }
            case DRAG_AGENTS -> dragAgents(m);
            case PRESS_BUBBLE -> {
                if (!moved) return;
                mode = Mode.DRAG_BUBBLE;
                physics.dragBubble(pressBubble.id, m.x + grabX, m.y + grabY);
            }
            case DRAG_BUBBLE -> {
                physics.dragBubble(pressBubble.id, m.x + grabX, m.y + grabY);
                app.unsaved = true;
            }
            case LINK -> updateLinkDrop(m);
            default -> { }
        }
    }

    private void dragAgents(Point2D.Float m) {
        for (var e : dragOffsets.entrySet()) physics.dragAgent(e.getKey(), m.x + e.getValue().x, m.y + e.getValue().y);
        updateAgentDrop(m);
    }

    /** Works out what releasing the carried agents here would do. */
    private void updateAgentDrop(Point2D.Float m) {
        Set<String> carried = dragOffsets.keySet();
        BubbleLayout.Bubble home = app.layout.groupOf(pressAgent);
        // Landing on the glass or just at its rim both count as dropping into that bubble.
        Blob over = null;
        float best = 10;
        for (Blob b : blobs) {
            float d = b.sdf(m.x, m.y, carried);
            if (d < best) { best = d; over = b; }
        }
        dropTarget = null;
        dropNew = false;
        dropValid = true;
        dropText = null;
        String who = carried.size() == 1 ? nameOf(pressAgent) : carried.size() + " agents";
        if (over != null && over.bubble != home) {
            dropTarget = over.bubble;
            dropText = "Move " + who + " to " + over.bubble.name;
            return;
        }
        if (over != null) return;
        float nearest = Float.MAX_VALUE;
        for (Blob b : blobs) if (b.bubble != home || !carried.containsAll(home.members)) nearest = Math.min(nearest, b.sdf(m.x, m.y, carried));
        if (nearest > NEW_BUBBLE_DISTANCE) {
            dropNew = true;
            dropText = home != null && carried.containsAll(home.members) ? "Release to move " + home.name + " here" : "Release to start a new bubble";
        }
    }

    private void updateLinkDrop(Point2D.Float m) {
        Blob over = blobAt(m, Set.of());
        dropTarget = over == null ? null : over.bubble;
        dropValid = true;
        dropText = null;
        if (over == null || linkSource == null) return;
        BubbleLayout layout = app.layout;
        BubbleLayout.Bubble target = over.bubble;
        BubbleLayout.Connection existing = layout.connection(linkSource, target);
        if (linkKind == BubbleLayout.Link.TALK) {
            if (target == linkSource) { dropValid = false; dropText = "A bubble can't talk to itself"; }
            else if (existing != null && existing.mode() != BubbleLayout.Link.HIERARCHY) dropText = linkSource.name + " and " + target.name + " can already ask each other";
            else if (existing != null) dropText = "Let " + linkSource.name + " and " + target.name + " also ask each other";
            else dropText = "Let " + linkSource.name + " and " + target.name + " ask each other for help";
            return;
        }
        if (target == linkSource) { dropValid = false; dropText = "A bubble cannot hand jobs to itself"; }
        else if (target == layout.root()) { dropValid = false; dropText = "The main bubble only takes requests from you"; }
        else if (layout.isAncestor(target, linkSource)) { dropValid = false; dropText = "That would loop: " + linkSource.name + " reports to " + target.name; }
        else if (target.parents.contains(linkSource.id)) { dropText = linkSource.name + " already has power over " + target.name; }
        else if (existing != null && existing.mode() == BubbleLayout.Link.TALK) dropText = "Give " + linkSource.name + " power over " + target.name + " (they keep talking)";
        else if (!target.parents.isEmpty()) dropText = "Share " + target.name + " with " + linkSource.name + " too";
        else dropText = "Give " + linkSource.name + " power over " + target.name;
    }

    private String nameOf(String agentId) {
        Team.Agent a = app.agent(agentId);
        return a == null ? "agent" : a.name();
    }

    void release() {
        Ui ui = app.ui;
        Mode was = mode;
        mode = Mode.NONE;
        marquee = null;
        switch (was) {
            case PRESS_AGENT -> {
                if (app.selection.size() > 1) { app.selection.clear(); app.selection.add(pressAgent); }
                app.select(pressAgent);
                app.openChat(Conversations.agentKey(pressAgent));
                Sounds.click();
            }
            case DRAG_AGENTS -> releaseAgents();
            case PRESS_BUBBLE -> {
                focusBubble = pressBubble;
                app.selection.clear();
                app.selection.addAll(pressBubble.members);
                String lead = app.layout.lead(pressBubble);
                if (lead != null) app.select(lead);
                app.openChat(Conversations.bubbleKey(pressBubble.id));
                Sounds.click();
            }
            case DRAG_BUBBLE -> {
                physics.releaseBubble();
                app.unsaved = true;
            }
            case LINK -> releaseLink();
            default -> { }
        }
        dropTarget = null;
        dropText = null;
        pressBubble = null;
        if (was != Mode.LINK) linkSource = null;
        if (cursorOwned) { ui.cursorOverride = -1; cursorOwned = false; }
    }

    private void releaseAgents() {
        Point2D.Float m = world();
        List<String> carried = List.copyOf(dragOffsets.keySet());
        dragOffsets.clear();
        physics.releaseAgents();
        app.unsaved = true;
        BubbleLayout layout = app.layout;
        BubbleLayout.Bubble home = layout.groupOf(pressAgent);
        if (dropTarget != null) {
            BubbleLayout.Bubble target = dropTarget;
            String what = carried.size() == 1 ? nameOf(carried.getFirst()) : carried.size() + " agents";
            // The sound plays inside the change so it comes before (and quiets) the toast.
            if (app.change(() -> carried.forEach(id -> layout.moveAgent(id, target)), "Moved " + what + " to " + target.name)) Sounds.attach();
        } else if (dropNew) {
            if (home != null && carried.containsAll(home.members)) {
                // Carrying a whole bubble just moves it.
                home.x = m.x;
                home.y = m.y;
            } else {
                BubbleLayout.Bubble main = layout.root();
                String parent = home == null ? (main == null ? "" : main.id) : home == main ? home.id : home.parent();
                BubbleLayout.Bubble[] created = new BubbleLayout.Bubble[1];
                if (app.change(() -> { created[0] = layout.newBubble("New team", carried, m.x, m.y, parent); }, "Started a new bubble")) {
                    Sounds.attach();
                    bubbleBorn(created[0]);
                    focusBubble = created[0];
                }
            }
        }
    }

    private void releaseLink() {
        BubbleLayout.Bubble source = linkSource, target = dropTarget;
        linkSource = null;
        if (source == null || target == null) return;
        if (!dropValid) { app.overlays.toast(dropText, Overlays.WARN); return; }
        BubbleLayout layout = app.layout;
        BubbleLayout.Connection existing = layout.connection(source, target);
        if (linkKind == BubbleLayout.Link.TALK) {
            if (existing != null && existing.mode() != BubbleLayout.Link.HIERARCHY) return; // they can already ask each other
            // Communication on a hierarchy link keeps its direction; otherwise the two just talk.
            if (existing == null) setLink(null, source, target, BubbleLayout.Link.TALK);
            else setLink(existing, existing.controller(), existing.child(), BubbleLayout.Link.BOTH);
            return;
        }
        if (target.parents.contains(source.id)) return; // dropped on a link that already exists
        if (existing != null && existing.mode() == BubbleLayout.Link.TALK) {
            setLink(existing, source, target, BubbleLayout.Link.BOTH);
            return;
        }
        // A link adds a controller; the bubble keeps the ones it had (a shared team).
        List<BubbleLayout.Bubble> after = new ArrayList<>(layout.parentsOf(target));
        after.add(source);
        app.change(() -> layout.addParent(target, source), BubbleLayout.controllersMessage(target, after));
    }

    /** A connection's menu: its mode, turning it around, removing it. */
    private List<Overlays.Item> linkMenu(BubbleLayout.Connection c) {
        BubbleLayout layout = app.layout;
        List<Overlays.Item> items = new ArrayList<>();
        String[] text = linkText(c);
        items.add(Overlays.Item.of(null, text[0], () -> { }).disabledWhen(text[1]));
        for (RunnerHost.Ask ask : asksOn(c)) items.add(Overlays.Item.of("messages-square", askLine(ask), () -> { }).disabledWhen("A question travelling on this link"));
        items.add(Overlays.Item.divider());
        if (c.mode() == BubbleLayout.Link.TALK) {
            BubbleLayout.Bubble a = c.a(), b = c.b();
            items.add(Overlays.Item.toggle("message-square", "Communication only", () -> true, () -> { }, null));
            items.add(Overlays.Item.of("network", "“" + a.name + "” controls “" + b.name + "” (keeps communication)",
                    () -> setLink(c, a, b, BubbleLayout.Link.BOTH)).disabledWhen(layout.whyNotParent(b, a)));
            items.add(Overlays.Item.of("network", "“" + b.name + "” controls “" + a.name + "” (keeps communication)",
                    () -> setLink(c, b, a, BubbleLayout.Link.BOTH)).disabledWhen(layout.whyNotParent(a, b)));
        } else {
            BubbleLayout.Bubble x = c.controller(), y = c.child();
            items.add(Overlays.Item.toggle("network", "Hierarchy", () -> modeOf(x, y) == BubbleLayout.Link.HIERARCHY, () -> setLink(layout.connection(x, y), x, y, BubbleLayout.Link.HIERARCHY), null));
            items.add(Overlays.Item.toggle("messages-square", "Hierarchy + communication", () -> modeOf(x, y) == BubbleLayout.Link.BOTH, () -> setLink(layout.connection(x, y), x, y, BubbleLayout.Link.BOTH), null));
            items.add(Overlays.Item.toggle("message-square", "Communication only", () -> modeOf(x, y) == BubbleLayout.Link.TALK, () -> setLink(layout.connection(x, y), x, y, BubbleLayout.Link.TALK), null));
            items.add(Overlays.Item.divider());
            // Turning it around: whether the reverse would loop is checked without this link.
            BubbleLayout scratch = new BubbleLayout();
            TeamTemplates.copy(layout, scratch);
            scratch.setConnection(scratch.byId(x.id), scratch.byId(y.id), null);
            items.add(Overlays.Item.of("arrow-up-down", "Reverse: “" + y.name + "” controls “" + x.name + "”", () -> setLink(c, y, x, c.mode()))
                    .disabledWhen(scratch.whyNotParent(scratch.byId(x.id), scratch.byId(y.id))));
        }
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.danger("trash-2", "Remove connection", () -> setLink(c, c.a(), c.b(), null)));
        return items;
    }

    private BubbleLayout.Link modeOf(BubbleLayout.Bubble x, BubbleLayout.Bubble y) {
        BubbleLayout.Connection now = app.layout.connection(x, y);
        return now == null ? null : now.mode();
    }

    /** Sets a link ({@code x} controls {@code y} for hierarchy modes), with the connection's toast; a refusal is the toast instead. */
    private boolean setLink(BubbleLayout.Connection before, BubbleLayout.Bubble x, BubbleLayout.Bubble y, BubbleLayout.Link mode) {
        BubbleLayout layout = app.layout;
        if (before == null ? mode == null : mode != null && before.mode() == mode && (mode == BubbleLayout.Link.TALK || before.controller() == x)) return true;
        if (!app.change(() -> layout.setConnection(x, y, mode), null)) return false;
        String message = BubbleLayout.connectionMessage(before, layout.connection(x, y));
        if (message != null) app.overlays.toast(message, Overlays.OK);
        return true;
    }

    /** Offscreen smoke render only: sets the zoom and centres the view on a world point, without animating. */
    void zoomAt(float value, float wx, float wy) {
        zoom = targetZoom = value;
        panX = targetPanX = w / 2 - wx * value;
        panY = targetPanY = h / 2 - wy * value;
    }

    /** Where Ctrl V drops agents: under the pointer when it's over the canvas, else the middle of the view. */
    Point2D.Float pastePoint() {
        if (app.ui.mx >= x && app.ui.mx <= x + w && app.ui.my >= y && app.ui.my <= y + h) return world();
        return new Point2D.Float(w > 0 ? (w / 2 - panX) / zoom : 0, h > 0 ? (h / 2 - panY) / zoom : 0);
    }

    /** The glass bubble under the paste point, which pasted agents join; null for empty canvas. */
    BubbleLayout.Bubble pasteBubble() {
        Blob blob = bubbleAt(pastePoint());
        return blob == null ? null : blob.bubble;
    }

    void addAgentAtCenter() {
        Point2D.Float c = viewCenter();
        app.addAgent(new Point2D.Float(c.x, c.y + 40), null);
    }

    /** The world point in the middle of the view (0, 0 before the first layout). */
    Point2D.Float viewCenter() {
        return new Point2D.Float(w > 0 ? (w / 2 - panX) / zoom : 0, h > 0 ? (h / 2 - panY) / zoom : 0);
    }

    /** Opens the context menu as if right-clicking the given world point (used by the smoke render). */
    void openMenuAtWorld(float wx, float wy) {
        app.ui.mx = sx(wx);
        app.ui.my = sy(wy);
        contextMenu();
    }

    private boolean clipboardHasAgents() {
        String text = app.clipboardAgents();
        return text != null && text.startsWith(AgentClipboard.HEADER);
    }

    private void renameBubble(BubbleLayout.Bubble bubble) {
        app.overlays.prompt("Rename bubble", "The name shows under the bubble and in plans.", bubble.name, "Rename",
                name -> app.change(() -> bubble.name = name, "Renamed to “" + name + "”"));
    }

    void contextMenu() {
        BubbleLayout layout = app.layout;
        Point2D.Float m = world();
        String agent = hitAgent(m);
        List<Overlays.Item> items = new ArrayList<>();
        // Menus for a grouped agent or a bubble are liquid glass, like the bubble they came from; the rest are flat.
        boolean glassMenu;
        if (agent != null && app.claudeMode()) {
            // In Claude mode a bubble is a SESSION, not an agent: its menu is what you can do to a
            // session — rename it, move it, change what it runs, carry on a conversation, close it.
            // Everything else on this canvas belongs to a team, and there is no team here.
            app.select(agent);
            app.selection.clear();
            app.selection.add(agent);
            app.sessionMenu(agent, app.ui.mx, app.ui.my);
            return;
        }
        if (agent != null) {
            Team.Agent a = app.agent(agent);
            BubbleLayout.Bubble home = layout.groupOf(agent);
            glassMenu = home != null && home.members.size() > 1;
            app.select(agent);
            if (!app.selection.contains(agent)) { app.selection.clear(); app.selection.add(agent); }
            items.add(Overlays.Item.of("message-square", "Chat with " + a.name(), () -> app.openChat(Conversations.agentKey(agent))));
            items.add(Overlays.Item.of("pencil", "Edit agent…\tE", () -> app.overlays.agentEditor(agent)));
            if (app.execution != null && app.execution.agentTurnRunning(agent)) {
                items.add(Overlays.Item.of("square", "Interrupt " + a.name(), () -> app.execution.interruptAgent(agent)));
                items.add(Overlays.Item.of("x", "Force Stop " + a.name() + "'s Turn", () -> app.execution.stopAgent(agent)));
            }
            if (app.execution != null) for (RunnerHost.Ask ask : app.execution.asks()) {
                if (!ask.by().equals(agent)) continue;
                items.add(Overlays.Item.of("square", "Stop answering " + nameOf(ask.from()), () -> app.execution.stopQuestion(ask.id())));
            }
            if (home != null) {
                String alone = home.members.size() == 1 ? a.name() + " is the only agent in “" + home.name + "”, so it leads it" : null;
                items.add(Overlays.Item.toggle("crown", "Team lead", () -> agent.equals(layout.lead(home)), () -> app.setTeamLead(agent, !agent.equals(layout.lead(home))), alone));
                items.add(Overlays.Item.of("network", "Connections…", () -> app.overlays.connections(home)));
            }
            if (home != null && home.members.size() > 1) {
                items.add(Overlays.Item.of("ungroup", "Move to new bubble", () -> {
                    BubbleLayout.Bubble main = layout.root();
                    String parent = home == main ? home.id : home.parent();
                    float nx = home.x + TeamPhysics.estimatedExtent(home.members.size()) + 110, ny = home.y + 40;
                    BubbleLayout.Bubble[] created = new BubbleLayout.Bubble[1];
                    if (app.change(() -> created[0] = layout.newBubble("New team", List.of(agent), nx, ny, parent), a.name() + " started a new bubble")) bubbleBorn(created[0]);
                }));
            }
            if (app.selection.size() > 1) items.add(Overlays.Item.of("layers", "Group selection into bubble…\tG", app::groupSelection));
            String what = app.selection.size() > 1 ? app.selection.size() + " agents" : "agent";
            items.add(Overlays.Item.of("copy", "Copy " + what + "\tCtrl C", () -> app.copyAgents(false)));
            items.add(Overlays.Item.of("copy-plus", "Duplicate " + what + "\tCtrl D", app::duplicateAgents));
            items.add(Overlays.Item.divider());
            items.add(Overlays.Item.danger("trash-2", "Remove agent\tDel", () -> app.removeAgent(agent)));
        } else if (linkAt(app.ui.mx, app.ui.my) != null && bubbleAt(m) == null) {
            // A link: its mode, turning it around, removing it.
            glassMenu = false;
            items.addAll(linkMenu(linkAt(app.ui.mx, app.ui.my).connection()));
        } else {
            Blob blob = bubbleAt(m);
            glassMenu = blob != null;
            if (blob != null) {
                BubbleLayout.Bubble b = blob.bubble;
                BubbleLayout.Bubble main = layout.root();
                if (b.members.size() > 1) items.add(Overlays.Item.of("message-square", "Open group chat", () -> app.openChat(Conversations.bubbleKey(b.id))));
                items.add(Overlays.Item.of("user-plus", "Add agent to bubble", () -> addInto(blob)));
                if (clipboardHasAgents()) items.add(Overlays.Item.of("clipboard-paste", "Paste agents into bubble\tCtrl V", () -> app.pasteAgents(m, b)));
                items.add(Overlays.Item.of("pencil", "Rename…", () -> renameBubble(b)));
                items.add(Overlays.Item.divider());
                items.add(Overlays.Item.of("network", "Connections…", () -> app.overlays.connections(b)));
                if (b != main) {
                    items.add(Overlays.Item.of("crown", "Make main bubble", () -> app.change(() -> layout.setRoot(b), layout.rootMessage(b))));
                    if (!b.parents.isEmpty()) {
                        String toast = layout.controllersMessage(b, List.of(), List.copyOf(b.talk));
                        items.add(Overlays.Item.of("ungroup", "Detach from all controllers", () -> app.change(() -> layout.setParents(b, List.of()), toast)));
                    }
                }
            } else if (app.claudeMode()) {
                items.add(Overlays.Item.of("plus", "New session…", app::newSessionHere));
                items.add(Overlays.Item.of("box", "Closed sessions…", () -> app.closedSessionsMenu(app.ui.mx, app.ui.my)));
                items.add(Overlays.Item.divider());
                items.add(Overlays.Item.of("maximize", "Fit sessions\tF", () -> fit(true)));
            } else {
                items.add(Overlays.Item.of("user-plus", "Add agent here", () -> app.addAgent(m, null)));
                if (clipboardHasAgents()) items.add(Overlays.Item.of("clipboard-paste", "Paste agents here\tCtrl V", () -> app.pasteAgents(m, null)));
                if (!app.selection.isEmpty()) items.add(Overlays.Item.of("layers", "Group selection into bubble…\tG", app::groupSelection));
                items.add(Overlays.Item.of("maximize", "Fit team\tF", () -> fit(true)));
                items.add(Overlays.Item.divider());
                items.add(Overlays.Item.of("bookmark-plus", "Save layout as template…", app::saveTeamTemplate));
                items.add(Overlays.Item.of("layout-template", "Templates…", app::openTeamTemplates));
            }
        }
        BubbleLayout.Bubble expand = agent != null ? layout.groupOf(agent) : bubbleAt(m) == null ? null : bubbleAt(m).bubble;
        if (glassMenu && expand != null && glass != null && glass.ready()) {
            // The menu opens inside its bubble: the bubble's glass expands beside it to make room.
            menuBubble = expand;
            menuW = Overlays.MENU_WIDTH;
            menuH = Overlays.menuHeight(items);
            app.overlays.bubbleMenu(items);
        } else {
            app.overlays.menu(app.ui.mx, app.ui.my, items, false);
        }
    }
}
