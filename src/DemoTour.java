import java.awt.geom.Point2D;
import java.util.*;
import java.util.function.Supplier;

import static org.lwjgl.glfw.GLFW.*;

/**
 * A scripted walkthrough for screen recordings (POINTBRIDGE_DEMO=tour): a stand-in pointer moves, clicks,
 * drags, scrolls and types through every panel via the workspace's real input handlers, with a caption in
 * the top strip naming each part. Runs on the demo team; nothing is saved and no agent CLI is started
 * (sending a message plays a simulated run instead).
 */
final class DemoTour {
    /** The workspace's input handlers, as the GLFW callbacks call them. */
    interface Input {
        void move(float x, float y);
        void mouse(int button, int action, int mods);
        void scroll(double dy);
        void key(int key, int mods);
        void type(int codepoint);
    }

    private abstract static class Step {
        double duration() { return 0; }
        void start(DemoTour tour) { }
        void update(DemoTour tour, float t) { }
    }

    private final GpuWorkspace app;
    private final Input input;
    private final List<Step> steps = new ArrayList<>();
    private int index = -1;
    private double stepStart, clickAt = -10;
    private float cursorX = 600, cursorY = 400;
    private boolean pressed;
    private String caption = "";
    private double captionAt = -10;
    final SimulatedRun run;

    DemoTour(GpuWorkspace app, Input input) {
        this.app = app;
        this.input = input;
        this.run = new SimulatedRun(app);
        script();
    }

    boolean finished() { return index >= steps.size(); }

    /** Advances the script to {@code now}; call once per frame before rendering. */
    void tick(double now) {
        run.tick(now);
        if (finished()) return;
        if (index < 0) { index = 0; stepStart = now; steps.getFirst().start(this); }
        while (index < steps.size()) {
            Step step = steps.get(index);
            double d = step.duration();
            float t = d <= 0 ? 1 : (float) Math.min(1, (now - stepStart) / d);
            try {
                step.update(this, t);
            } catch (RuntimeException e) {
                System.err.println("Pointbridge tour: step failed during \"" + caption + "\": " + e);
                t = 1;
            }
            if (t < 1) break;
            stepStart += d;
            index++;
            if (index < steps.size()) {
                try {
                    steps.get(index).start(this);
                } catch (RuntimeException e) {
                    System.err.println("Pointbridge tour: step failed during \"" + caption + "\": " + e);
                }
            }
        }
        app.ui.animating = true; // the pointer moves every frame
    }

    // ── Drawing: caption and pointer ──────────────────────────────────────

    void draw(GpuContext gpu, Ui ui) {
        if (!caption.isEmpty()) {
            float a = Ui.easeOut(Ui.clamp((float) ((ui.time - captionAt) / .3), 0, 1));
            gpu.pushOpacity(a);
            float tw = gpu.textWidth(caption, 11.5f, GpuContext.MEDIUM);
            gpu.textMid(caption, ui.w / 2 - tw / 2, 13, 11.5f, Ui.TEXT_2, GpuContext.MEDIUM);
            gpu.popOpacity();
        }
        Palette.raw(true);
        float x = cursorX, y = cursorY;
        double since = ui.time - clickAt;
        if (since < .4) {
            float p = (float) (since / .4);
            Render2D.strokeCircle(gpu, x, y, 5 + 13 * Ui.easeOut(p), 1.4f, Ui.alpha(0xffffffff, .55f * (1 - p)));
        }
        float s = pressed ? .9f : 1;
        float[][] arrow = {{0, 0}, {0, 17}, {4.2f, 13.2f}, {7.2f, 19.6f}, {10.1f, 18.3f}, {7.2f, 12}, {12.6f, 12}};
        float[][] pts = new float[arrow.length][];
        for (int i = 0; i < arrow.length; i++) pts[i] = new float[]{x + arrow[i][0] * s, y + arrow[i][1] * s};
        for (int i = 0; i < pts.length; i++) {
            float[] a0 = pts[i], a1 = pts[(i + 1) % pts.length];
            gpu.line(a0[0], a0[1], a1[0], a1[1], 2.2f, 0xff000000);
        }
        var fan = gpu.begin(GpuContext.TRIANGLE_FAN);
        fan.vertex(gpu.matrix, x + 3.6f * s, y + 11 * s, 0).color(0xffffffff);
        for (int i = 0; i <= pts.length; i++) fan.vertex(gpu.matrix, pts[i % pts.length][0], pts[i % pts.length][1], 0).color(0xffffffff);
        gpu.submit(fan);
        Palette.raw(false);
    }

    // ── Step builders ─────────────────────────────────────────────────────

    private void add(Step step) { steps.add(step); }

    private void caption(String text) {
        add(new Step() { void start(DemoTour t) { t.caption = text; t.captionAt = t.app.ui.time; } });
    }

    private void wait(double seconds) {
        add(new Step() { double duration() { return seconds; } });
    }

    private void run(Runnable action) {
        add(new Step() { void start(DemoTour t) { action.run(); } });
    }

    private void glide(Supplier<float[]> target, double seconds) {
        add(new Step() {
            float fx, fy, tx, ty;
            double duration() { return seconds; }
            void start(DemoTour t) {
                fx = t.cursorX;
                fy = t.cursorY;
                float[] p = target.get();
                if (p == null) System.err.println("Pointbridge tour: no target while \"" + t.caption + "\"");
                tx = p == null ? fx : p[0];
                ty = p == null ? fy : p[1];
            }
            void update(DemoTour t, float k) {
                float e = k < .5f ? 4 * k * k * k : 1 - (float) Math.pow(-2 * k + 2, 3) / 2;
                t.moveTo(Ui.lerp(fx, tx, e), Ui.lerp(fy, ty, e));
            }
        });
    }

    private void button(int button, int action) {
        add(new Step() {
            void start(DemoTour t) {
                if (action == GLFW_PRESS) { t.pressed = true; t.clickAt = t.app.ui.time; }
                else t.pressed = false;
                t.input.mouse(button, action, 0);
            }
        });
    }

    private void click(Supplier<float[]> target) { click(target, GLFW_MOUSE_BUTTON_LEFT); }

    private void click(Supplier<float[]> target, int button) {
        glide(target, .55);
        wait(.12);
        button(button, GLFW_PRESS);
        wait(.08);
        button(button, GLFW_RELEASE);
        wait(.2);
    }

    private void doubleClick(Supplier<float[]> target) {
        glide(target, .55);
        wait(.12);
        for (int i = 0; i < 2; i++) {
            button(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS);
            wait(.06);
            button(GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE);
            wait(.08);
        }
        wait(.2);
    }

    private void drag(Supplier<float[]> from, Supplier<float[]> to, double seconds) {
        glide(from, .6);
        wait(.15);
        button(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS);
        wait(.15);
        glide(to, seconds);
        wait(.35);
        button(GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE);
    }

    private void scroll(double dy, int ticks) {
        for (int i = 0; i < ticks; i++) {
            run(() -> input.scroll(dy));
            wait(.09);
        }
    }

    private void key(int key, int mods) { run(() -> input.key(key, mods)); wait(.12); }

    private void type(String text, double perChar) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            run(() -> input.type(cp));
            wait(perChar);
            i += Character.charCount(cp);
        }
    }

    private void moveTo(float x, float y) {
        cursorX = x;
        cursorY = y;
        input.move(x, y);
    }

    // ── Targets (resolved when a glide starts) ────────────────────────────

    private Supplier<float[]> hit(String id) {
        return () -> {
            Ui.Hit h = app.ui.hit(id);
            return h == null ? null : new float[]{h.x() + h.w() / 2, h.y() + h.h() / 2};
        };
    }

    /** The left part of a hit region (for wide rows and fields). */
    private Supplier<float[]> hitLeft(String id, float inset) {
        return () -> {
            Ui.Hit h = app.ui.hit(id);
            return h == null ? null : new float[]{h.x() + Math.min(inset, h.w() / 2), h.y() + h.h() / 2};
        };
    }

    private Supplier<float[]> hitEnding(String suffix) {
        return () -> {
            Ui.Hit h = app.ui.hitMatching(id -> id.endsWith(suffix));
            return h == null ? null : new float[]{h.x() + 40, h.y() + h.h() / 2};
        };
    }

    private Supplier<float[]> agent(String id) {
        return () -> {
            Point2D.Float p = app.layout.positions.get(id);
            if (p == null) return null;
            Point2D.Float s = app.canvas.toScreen(p.x, p.y);
            return new float[]{s.x, s.y};
        };
    }

    private Supplier<float[]> agentNamed(String name) {
        return () -> {
            for (Team.Agent a : app.agents) if (a.name().equals(name)) return agent(a.id()).get();
            return null;
        };
    }

    /** A point inside a bubble's glass, between its members and away from their logos. */
    private Supplier<float[]> bubble(String id, float dx, float dy) {
        return () -> {
            BubbleLayout.Bubble b = app.layout.byId(id);
            if (b == null || b.members.isEmpty()) return null;
            float cx = 0, cy = 0;
            int n = 0;
            for (String m : b.members) {
                Point2D.Float p = app.layout.positions.get(m);
                if (p != null) { cx += p.x; cy += p.y; n++; }
            }
            if (n == 0) return null;
            Point2D.Float s = app.canvas.toScreen(cx / n + dx, cy / n + dy);
            return new float[]{s.x, s.y};
        };
    }

    private Supplier<float[]> world(float wx, float wy) {
        return () -> {
            Point2D.Float s = app.canvas.toScreen(wx, wy);
            return new float[]{s.x, s.y};
        };
    }

    // ── The tour ──────────────────────────────────────────────────────────

    private void script() {
        int left = GLFW_MOUSE_BUTTON_LEFT, right = GLFW_MOUSE_BUTTON_RIGHT;
        run(() -> {
            app.setAgentState("ui", "Working", "Editing src/Overlays.java");
            app.setAgentState("core", "Thinking", "Planning the provider list");
        });
        caption("Team canvas: agents in liquid glass bubbles over the clouds and the gravity grid");
        glide(world(-40, 260), 1.2);
        wait(2.2);

        caption("Hover a bubble for its name, or an agent for what it is doing");
        glide(bubble("b2", 0, 12), .9);
        wait(1.4);
        glide(agent("ui"), .7);
        wait(2.0);
        glide(agent("core"), .9);
        wait(1.8);
        glide(world(-40, 260), .8);
        wait(.6);

        caption("Click an agent: an outline follows its logo and its chat opens");
        click(agent("ui-dev"));
        wait(2.2);
        click(hit("chat.back"));
        wait(1.4);

        caption("Right-click a bubble: it swells into a card and moves its agents up");
        click(bubble("b2", 0, 12), right);
        wait(1.0);
        glide(hitLeft("menu.0", 60), .5);
        wait(.3);
        glide(hitLeft("menu.1", 60), .35);
        wait(.3);
        glide(hitLeft("menu.4", 60), .5);
        wait(.7);
        click(world(-40, 330));
        wait(1.4);

        caption("Double-click empty space to add an agent");
        doubleClick(world(-30, 330));
        wait(1.0);
        run(() -> { TextInput name = app.ui.input("editor.name"); if (name != null) name.selectAll(); });
        type("Reviewer", .07);
        wait(.4);
        click(hit("editor.provider.1"));
        wait(.9);
        click(hit("editor.provider.0"));
        wait(.6);
        click(hit("editor.preset.3"));
        wait(.9);
        click(hit("modal.submit"));
        wait(1.4);

        caption("A lone agent has no bubble, and gets the flat menu");
        click(agentNamed("Reviewer"), right);
        wait(1.6);
        key(GLFW_KEY_ESCAPE, 0);
        wait(.7);

        caption("Drag an agent onto another to form a group: the glass melts in");
        drag(agent("qa-dev"), agentNamed("Reviewer"), 1.5);
        wait(2.0);

        caption("Drag an agent into empty space to start its own bubble");
        drag(agent("ui-motion"), world(-330, 40), 1.3);
        wait(1.8);

        caption("Drag a bubble's link handle onto another bubble to put it in charge");
        glide(bubble("b3", 0, 14), .8);
        wait(.9);
        glide(hit("canvas.orb.link.b3"), .45);
        wait(.2);
        button(left, GLFW_PRESS);
        wait(.15);
        glide(bubble("b2", 0, 12), 1.4);
        wait(.6);
        button(left, GLFW_RELEASE);
        wait(1.8);

        caption("Scroll to zoom, then fit the team");
        glide(world(20, 180), .6);
        scroll(1, 5);
        wait(.8);
        scroll(-1, 7);
        wait(.8);
        click(hit("zoom.fit"));
        wait(1.4);

        caption("Drag on empty space to select several agents");
        drag(world(-300, -80), world(40, 230), 1.1);
        wait(1.0);
        key(GLFW_KEY_ESCAPE, 0);
        wait(.5);

        caption("The project tree and the Code view");
        click(hitLeft("tree.row." + app.projectPath().resolve("src"), 50));
        wait(1.0);
        click(hitEnding("CanvasView.java"));
        wait(1.4);
        glide(() -> { Ui.Hit h = app.ui.hit("code"); return h == null ? null : new float[]{h.x() + h.w() * .45f, h.y() + h.h() * .5f}; }, .7);
        scroll(-3, 6);
        wait(.6);
        button(left, GLFW_PRESS);
        wait(.08);
        button(left, GLFW_RELEASE);
        wait(.4);
        key(GLFW_KEY_F, GLFW_MOD_CONTROL);
        wait(.5);
        type("glass", .09);
        wait(.8);
        key(GLFW_KEY_ENTER, 0);
        wait(.6);
        key(GLFW_KEY_ENTER, 0);
        wait(.8);
        key(GLFW_KEY_ESCAPE, 0);
        wait(.4);
        click(() -> { Ui.Hit h = app.ui.hit("code"); return h == null ? null : new float[]{h.x() + h.w() * .4f, h.y() + h.h() * .4f}; }, right);
        wait(1.2);
        key(GLFW_KEY_ESCAPE, 0);
        wait(.5);
        click(hit("center.switch.0"));
        wait(1.2);

        caption("The Live panel: activity, changes and raw output");
        click(hit("live.tab.1"));
        wait(1.6);
        click(hit("live.tab.2"));
        wait(1.4);
        click(hit("live.tab.0"));
        wait(1.0);

        caption("Chats: the list, and a group chat with jobs, reports and notes");
        click(hitLeft("chat.row.bubble:b1", 80));
        wait(2.4);

        caption("Send a request: a simulated run shows typing, replies and live activity");
        click(hitLeft("composer", 60));
        wait(.3);
        type("Tighten the spacing on the settings page", .045);
        wait(.5);
        key(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        wait(7.5);
        click(hit("chat.back"));
        wait(1.2);

        caption("Settings: themes apply live");
        click(hit("rail.settings"));
        wait(1.0);
        click(hit("settings.theme"));
        wait(.9);
        glide(hitLeft("menu.3", 60), .6);
        wait(.3);
        click(hitLeft("menu.5", 60));
        wait(1.8);
        click(hit("settings.theme"));
        wait(.7);
        click(hitLeft("menu.2", 60));
        wait(1.8);
        click(hit("settings.theme"));
        wait(.7);
        click(hitLeft("menu.0", 60));
        wait(1.0);

        caption("Settings: canvas backdrops");
        click(hit("settings.backdrop.3"));
        wait(1.6);
        click(hit("settings.backdrop.1"));
        wait(1.4);
        click(hit("settings.backdrop.0"));
        wait(.9);
        click(hit("modal.submit"));
        wait(1.0);

        caption("Tooltips and the shortcuts dialog");
        glide(hit("rail.add"), .7);
        wait(1.3);
        glide(hit("rail.group"), .4);
        wait(1.2);
        click(hit("rail.help"));
        wait(2.0);
        key(GLFW_KEY_ESCAPE, 0);
        wait(.8);

        caption("Double-click a bubble to rename it");
        doubleClick(bubble("b3", 0, 14));
        wait(.8);
        run(() -> { TextInput value = app.ui.input("prompt.value"); if (value != null) value.selectAll(); });
        type("Core runtime", .07);
        wait(.4);
        key(GLFW_KEY_ENTER, 0);
        wait(2.4);

        caption("End of the tour");
        click(hit("zoom.fit"));
        glide(world(-40, 300), 1.0);
        wait(2.5);
        run(() -> caption = "");
        wait(.5);
    }

    // ── Simulated run ─────────────────────────────────────────────────────

    /**
     * Stands in for the team runner during the tour: posts the request, then plays statuses, typing, replies,
     * live activity and output on a fixed timeline instead of starting any CLI.
     */
    static final class SimulatedRun implements Execution {
        private final GpuWorkspace app;
        private final List<double[]> times = new ArrayList<>();
        private final List<Runnable> events = new ArrayList<>();
        private double startedAt = -1;
        private boolean busy;
        private String key;

        SimulatedRun(GpuWorkspace app) { this.app = app; }

        public boolean busy() { return busy; }
        public void stop() { busy = false; events.clear(); times.clear(); app.setRunning(false, "Stopped"); app.clearAgentStates(); }
        public void sendToAgent(String agentId, String text) { begin(Conversations.agentKey(agentId), text, List.of()); }
        public void sendToBubble(String bubbleId, String text) { begin(Conversations.bubbleKey(bubbleId), text, List.of()); }
        public void sendToAgent(String agentId, String text, List<Attachments.Attachment> files) { begin(Conversations.agentKey(agentId), text, files); }
        public void sendToBubble(String bubbleId, String text, List<Attachments.Attachment> files) { begin(Conversations.bubbleKey(bubbleId), text, files); }

        private void at(double seconds, Runnable event) {
            times.add(new double[]{seconds});
            events.add(event);
        }

        private void begin(String threadKey, String text, List<Attachments.Attachment> files) {
            key = threadKey;
            busy = true;
            startedAt = -1;
            app.postMessage(key, "user", text, Conversations.Kind.TEXT, files);
            app.setRunning(true, "Running: " + (text.isBlank() ? ChatPanel.filesLabel(files) : text));
            at(.3, () -> { app.setAgentState("lead", "Discussing", "Reading the request"); app.setAgentState("planner", "Discussing", "Reviewing the plan"); typing("lead", true); });
            at(.9, () -> app.addActivity("lead", "read", "Read src/Overlays.java", "src/Overlays.java"));
            at(1.6, () -> { typing("lead", false); app.postMessage(key, "lead", "UI team can take this: the settings rows use 54-unit steps, I'd drop that to 48 and align the labels.", Conversations.Kind.TEXT); typing("planner", true); });
            at(2.6, () -> { typing("planner", false); app.postMessage(key, "planner", "Agreed. Keep the segmented controls at 36 so they stay easy to hit.", Conversations.Kind.TEXT); });
            at(3.1, () -> { app.postMessage(key, "system", "Management assigned 1 job: UI team", Conversations.Kind.SYSTEM); app.setAgentState("lead", "Delegated", "Waiting for UI team"); app.setAgentState("planner", null, null); app.setAgentState("ui", "Working", "Editing src/Overlays.java"); });
            at(3.5, () -> { app.addActivity("ui", "edit", "Edited src/Overlays.java", "src/Overlays.java"); app.appendOutput("ui", "── UI lead · claude ──\nEditing Overlays.settings: row step 54 -> 48\n"); });
            at(4.3, () -> { app.addActivity("ui-dev", "command", "./run.sh --gpu-smoke", null); app.setAgentState("ui-dev", "Working", "Running ./run.sh --gpu-smoke"); app.appendOutput("ui-dev", "GPU smoke PASS\n"); });
            at(5.4, () -> { app.addActivity("ui", "report", "Settings rows now step 48 units", null); app.setAgentState("ui", "Done", null); app.setAgentState("ui-dev", "Done", null); });
            at(5.9, () -> {
                // The report shares a screenshot through an ATTACH line, read the way a real agent's reply is.
                Attachments.Shared report = AttachmentDemo.report(app, "- Settings rows step 48 units instead of 54\n- Labels align with the controls\n- Checked with ./run.sh --gpu-smoke");
                app.postMessage(key, "bubble:b2", report.text(), Conversations.Kind.REPORT, report.files());
            });
            at(6.5, () -> { app.clearAgentStates(); app.setRunning(false, "Complete"); busy = false; });
        }

        private void typing(String agentId, boolean on) {
            var thread = app.conversations.thread(key);
            if (on) thread.typing.add(agentId); else thread.typing.remove(agentId);
        }

        void tick(double now) {
            if (events.isEmpty()) return;
            if (startedAt < 0) startedAt = now;
            while (!events.isEmpty() && now - startedAt >= times.getFirst()[0]) {
                times.removeFirst();
                events.removeFirst().run();
            }
        }
    }
}
