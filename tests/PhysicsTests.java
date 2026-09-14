import java.awt.geom.Point2D;
import java.util.*;

public class PhysicsTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    /** Seven agents in three bubbles, scattered far from their anchors. */
    static BubbleLayout demo() {
        List<Team.Agent> agents = new ArrayList<>();
        String[] ids = {"lead", "planner", "ui", "ui-dev", "ui-motion", "core", "core-dev"};
        for (String id : ids) agents.add(new Team.Agent(id, id, "claude", "", "role", id.equals("lead") ? "" : "lead"));
        BubbleLayout layout = new BubbleLayout();
        float[][] at = {{-300, -200}, {260, 240}, {-20, 10}, {-21, 10}, {400, -380}, {170, 160}, {170, 160}};
        for (int i = 0; i < ids.length; i++) layout.positions.put(ids[i], new Point2D.Float(at[i][0], at[i][1]));
        var main = new BubbleLayout.Bubble("b1", "Management", List.of("lead", "planner"));
        var ui = new BubbleLayout.Bubble("b2", "UI team", List.of("ui", "ui-dev", "ui-motion"));
        var core = new BubbleLayout.Bubble("b3", "Core team", List.of("core", "core-dev"));
        main.x = 0; main.y = 0;
        ui.x = -170; ui.y = 160; ui.parents.add("b1");
        core.x = 185; core.y = 160; core.parents.add("b1");
        layout.bubbles.addAll(List.of(main, ui, core));
        layout.rootId = "b1";
        layout.reconcile(agents);
        return layout;
    }

    static float distance(Point2D.Float a, float x, float y) { return (float) Math.hypot(a.x - x, a.y - y); }

    public static void main(String[] args) {
        // Members converge inside their bubble.
        BubbleLayout layout = demo();
        TeamPhysics physics = new TeamPhysics(layout);
        physics.wander = false;
        physics.simulate(8);
        for (var b : layout.bubbles) {
            float extent = TeamPhysics.estimatedExtent(b.members.size());
            for (String id : b.members) {
                float d = distance(layout.positions.get(id), b.x, b.y);
                check(d + TeamPhysics.AGENT_RADIUS <= extent + 4, id + " is outside " + b.name + ": " + d);
            }
        }

        // No two agents overlap after settling; teammates keep their spacing.
        List<String> ids = new ArrayList<>(layout.positions.keySet());
        for (int i = 0; i < ids.size(); i++)
            for (int j = i + 1; j < ids.size(); j++) {
                var a = layout.positions.get(ids.get(i));
                float d = distance(a, layout.positions.get(ids.get(j)).x, layout.positions.get(ids.get(j)).y);
                boolean same = layout.groupOf(ids.get(i)) == layout.groupOf(ids.get(j));
                check(d >= TeamPhysics.AGENT_RADIUS * 2, ids.get(i) + " overlaps " + ids.get(j) + ": " + d);
                if (same) check(d >= TeamPhysics.SPACING * .9f, "teammates too close: " + d);
                else check(d >= TeamPhysics.GLASS_RADIUS * 2, "neighbouring glass touches: " + d);
            }

        // With wander off, energy decays to a true rest (no jitter).
        check(physics.kineticEnergy() < 1e-6, "energy did not decay: " + physics.kineticEnergy());
        check(!physics.settling(), "still settling at rest");
        Map<String, Point2D.Float> before = new HashMap<>();
        layout.positions.forEach((id, p) -> before.put(id, new Point2D.Float(p.x, p.y)));
        physics.simulate(2);
        layout.positions.forEach((id, p) -> check(distance(p, before.get(id).x, before.get(id).y) < .01f, id + " drifts at rest"));

        // Overlapping bubbles separate smoothly (never teleport).
        BubbleLayout crowded = demo();
        for (var b : crowded.bubbles) { b.x = b.id.equals("b3") ? 6 : 0; b.y = 0; }
        TeamPhysics push = new TeamPhysics(crowded);
        push.wander = false;
        float maxJump = 0;
        for (int s = 0; s < 120 * 8; s++) {
            float[] was = new float[crowded.bubbles.size() * 2];
            for (int i = 0; i < crowded.bubbles.size(); i++) { was[i * 2] = crowded.bubbles.get(i).x; was[i * 2 + 1] = crowded.bubbles.get(i).y; }
            push.step();
            for (int i = 0; i < crowded.bubbles.size(); i++)
                maxJump = Math.max(maxJump, (float) Math.hypot(crowded.bubbles.get(i).x - was[i * 2], crowded.bubbles.get(i).y - was[i * 2 + 1]));
        }
        check(maxJump < 8, "anchors jumped " + maxJump + " units in one step");
        for (int i = 0; i < crowded.bubbles.size(); i++)
            for (int j = i + 1; j < crowded.bubbles.size(); j++) {
                var a = crowded.bubbles.get(i);
                var b = crowded.bubbles.get(j);
                float min = TeamPhysics.estimatedExtent(a.members.size()) + TeamPhysics.estimatedExtent(b.members.size()) + TeamPhysics.BUBBLE_GAP;
                check(Math.hypot(a.x - b.x, a.y - b.y) >= min * .97f, a.name + " and " + b.name + " still overlap");
            }

        // Deterministic for the same inputs (wander on).
        BubbleLayout one = demo(), two = demo();
        TeamPhysics p1 = new TeamPhysics(one), p2 = new TeamPhysics(two);
        p1.simulate(3.5);
        for (int i = 0; i < 42; i++) p2.step();
        p2.simulate(3.5 - 42 * TeamPhysics.STEP);
        for (String id : one.positions.keySet()) {
            check(one.positions.get(id).equals(two.positions.get(id)), "non-deterministic position for " + id);
        }

        // The frame accumulator takes whole fixed steps and clamps long stalls.
        TeamPhysics frames = new TeamPhysics(demo());
        int steps = frames.advance(1 / 60.0) + frames.advance(1 / 60.0);
        check(steps == 4, "expected 4 steps at 60 fps, got " + steps);
        check(frames.advance(5) <= 10, "a stall must not run seconds of simulation at once");

        // A dragged agent follows the cursor, flings on release and springs back home.
        BubbleLayout drag = demo();
        TeamPhysics hand = new TeamPhysics(drag);
        hand.wander = false;
        hand.simulate(4);
        for (int s = 0; s < 60; s++) { hand.dragAgent("ui", -170 + s * 6, 400); hand.step(); }
        check(distance(drag.positions.get("ui"), -170 + 59 * 6, 400) < 30, "dragged agent lags too far behind");
        check(hand.settling(), "dragging keeps frames running");
        hand.releaseAgents();
        float[] v = hand.velocity("ui");
        check(Math.hypot(v[0], v[1]) > 100, "release should fling");
        hand.simulate(6);
        var home = drag.byId("b2");
        check(distance(drag.positions.get("ui"), home.x, home.y) < TeamPhysics.estimatedExtent(3), "agent did not spring back");

        // Carrying an agent over another bubble does not scatter that bubble.
        BubbleLayout over = demo();
        TeamPhysics carry = new TeamPhysics(over);
        carry.wander = false;
        carry.simulate(4);
        var coreBubble = over.byId("b3");
        for (int s = 0; s < 240; s++) { carry.dragAgent("ui", coreBubble.x, coreBubble.y); carry.step(); }
        for (String id : coreBubble.members) {
            float d = distance(over.positions.get(id), coreBubble.x, coreBubble.y);
            check(d < TeamPhysics.estimatedExtent(2) + TeamPhysics.AGENT_RADIUS, id + " fled from a carried agent: " + d);
        }

        // A dragged bubble is pinned exactly; its members follow.
        hand.dragBubble("b3", 420, -60);
        hand.simulate(3);
        var core = drag.byId("b3");
        check(core.x == 420 && core.y == -60, "pinned anchor moved");
        check(distance(drag.positions.get("core"), 420, -60) < TeamPhysics.estimatedExtent(2), "members did not follow the dragged bubble");
        hand.releaseBubble();
        hand.simulate(6);
        check(hand.kineticEnergy() < 1e-6, "energy after bubble drag did not decay");

        // Thirty agents in one bubble stay bounded and settle.
        BubbleLayout big = new BubbleLayout();
        List<Team.Agent> many = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            many.add(new Team.Agent("a" + i, "A" + i, "codex", "", "r", i == 0 ? "" : "a0"));
            big.positions.put("a" + i, new Point2D.Float(i % 3, i % 5));
        }
        var all = new BubbleLayout.Bubble("all", "Everyone", many.stream().map(Team.Agent::id).toList());
        all.x = 0; all.y = 0;
        big.bubbles.add(all);
        big.reconcile(many);
        TeamPhysics crowd = new TeamPhysics(big);
        crowd.wander = false;
        crowd.simulate(10);
        check(crowd.kineticEnergy() < 1e-6, "30-agent bubble did not settle: " + crowd.kineticEnergy());
        for (var p : big.positions.values()) check(Float.isFinite(p.x) && Math.hypot(p.x, p.y) < 160, "30-agent bubble exploded");

        System.out.println("PASS: members converge, no overlap, bubbles separate smoothly, determinism, fixed-step accumulator, drag/fling/pin and rest without jitter");
    }
}
