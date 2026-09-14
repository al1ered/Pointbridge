import java.awt.geom.Point2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * When the desktop draws: the frame pacer's rates and cadence, the canvas drift holding still while paused, the niri
 * visibility watcher and the frame-rate and GPU settings. No display needed.
 */
public class PacingTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static boolean near(double a, double b) { return Math.abs(a - b) < 1e-9; }

    public static void main(String[] args) throws Exception {
        rates();
        cadence();
        ambient();
        pausedDrift();
        visibility();
        settings();
        System.out.println("PASS: frame rates by what's happening (interaction, drift, unfocused, hidden), a steady cadence on the display's refreshes, drift that comes to rest while paused and resumes, niri visibility, frame-rate and GPU settings");
    }

    static void rates() {
        FramePacer pacer = new FramePacer();
        pacer.displayHz = 240;
        double now = 100;
        pacer.input(now);
        check(pacer.fps(FramePacer.Reason.DIRTY, now) == 60, "interaction draws at the 60 fps default");
        check(pacer.fps(FramePacer.Reason.AMBIENT, now) == 60, "ambient frames keep the full rate right after input");
        check(pacer.fps(FramePacer.Reason.AMBIENT, now + 1.5) == FramePacer.AMBIENT_FPS, "ambient drift drops to 30 fps a second after input");
        check(pacer.fps(FramePacer.Reason.TRANSITION, now + 5) == 60, "transitions keep the full rate");
        check(pacer.fps(FramePacer.Reason.NONE, now) == 0, "nothing to draw draws nothing");
        pacer.cap = 0;
        check(pacer.fps(FramePacer.Reason.DIRTY, now) == 240, "the display's rate when chosen");
        pacer.displayHz = 60;
        pacer.cap = 120;
        check(pacer.fps(FramePacer.Reason.DIRTY, now) == 60, "a cap above the display's rate is the display's rate");
        pacer.displayHz = 240;
        pacer.focused = false;
        check(pacer.fps(FramePacer.Reason.DIRTY, now) == FramePacer.UNFOCUSED_FPS, "an unfocused window draws at most 20 fps");
        pacer.focused = true;
        pacer.visible = false;
        check(pacer.fps(FramePacer.Reason.DIRTY, now) == 0 && pacer.due(FramePacer.Reason.DIRTY, now) == Double.POSITIVE_INFINITY, "a hidden window draws nothing");
        pacer.visible = true;
        check(near(pacer.interval(60), 4 / 240.0), "60 fps on 240 Hz is every fourth refresh");
        check(near(pacer.interval(30), 8 / 240.0), "30 fps is every eighth");
        check(near(pacer.interval(20), 12 / 240.0), "20 fps is every twelfth");
        pacer.displayHz = 144;
        check(near(pacer.interval(60), 2 / 144.0), "60 fps on 144 Hz rounds to every other refresh (72 fps)");
    }

    /** Frames drawn a little late still land on the planned slots, so spacing stays even; a pause restarts the cadence. */
    static void cadence() {
        FramePacer pacer = new FramePacer();
        pacer.displayHz = 240;
        double t = 10;
        pacer.input(t);
        pacer.rendered(t, FramePacer.Reason.DIRTY);
        double period = 1 / 240.0, slot = t;
        for (int i = 0; i < 20; i++) {
            double due = pacer.due(FramePacer.Reason.DIRTY, t);
            slot += 4 * period;
            check(near(due, slot - period / 4), "frame " + i + " is due a quarter refresh before its slot: " + due + " vs " + slot);
            // Draw 0-2 ms late, as timers do.
            double drawn = due + (i % 3) * .001;
            pacer.input(drawn);
            pacer.rendered(drawn, FramePacer.Reason.DIRTY);
        }
        double later = slot + 3;
        pacer.input(later);
        pacer.rendered(later, FramePacer.Reason.DIRTY);
        check(near(pacer.due(FramePacer.Reason.DIRTY, later), later + 4 * period - period / 4), "after a pause the cadence starts again from the frame drawn");
    }

    static void ambient() {
        FramePacer pacer = new FramePacer();
        double now = 50;
        check(!pacer.ambientAllowed(now, false), "no drift before anyone used the window");
        pacer.input(now);
        check(pacer.ambientAllowed(now + 10, false), "drift while in use");
        check(!pacer.ambientAllowed(now + FramePacer.AMBIENT_LINGER + .1, false), "drift holds still 20 s after the last input");
        check(pacer.ambientAllowed(now + 100, true), "drift continues while a run or build works");
        pacer.focused = false;
        check(!pacer.ambientAllowed(now + 1, true), "an unfocused window holds still");
        pacer.focused = true;
        pacer.visible = false;
        check(!pacer.ambientAllowed(now + 1, true), "a hidden window holds still");
    }

    /** Pausing the drift lets the team glide to a true rest, and resuming continues the drift from where the clock stopped. */
    static void pausedDrift() {
        BubbleLayout layout = PhysicsTests.demo();
        TeamPhysics physics = new TeamPhysics(layout);
        for (int i = 0; i < 60 * 40; i++) physics.advance(1 / 60.0); // long settled, drifting as a running app does
        check(physics.peakSpeed() > physics.restSpeed(), "the drift moves the team: " + physics.peakSpeed());
        physics.wanderPaused = true;
        double time = physics.time;
        Map<String, Point2D.Float> before = new HashMap<>();
        layout.positions.forEach((id, p) -> before.put(id, new Point2D.Float(p.x, p.y)));
        int frames = 0;
        while (physics.peakSpeed() > 0 && frames < 60 * 30) { physics.advance(1 / 60.0); frames++; }
        check(physics.peakSpeed() == 0, "a paused team comes to a true rest (" + frames + " frames)");
        // The last of it is a bubble slowly turning to its frozen drift: seconds at the ambient 30 fps, then nothing.
        check(frames < 60 * 12, "and does so within seconds: " + frames + " frames");
        check(physics.time == time, "the drift clock stands still while paused");
        // It glides to rest near where it was (a three-member bubble finishes turning toward its frozen drift), never back to its anchor.
        for (var e : layout.positions.entrySet()) {
            float moved = (float) before.get(e.getKey()).distance(e.getValue());
            check(moved < 40, e.getKey() + " comes to rest near where it was (moved " + moved + ")");
        }
        physics.advance(1 / 60.0);
        check(physics.peakSpeed() == 0, "at rest it stays at rest");
        physics.wanderPaused = false;
        for (int i = 0; i < 120; i++) physics.advance(1 / 60.0);
        check(physics.time > time && physics.peakSpeed() > 0, "resuming continues the drift");
    }

    static void visibility() {
        int[] changes = {0};
        WindowVisibility v = new WindowVisibility(4242, () -> changes[0]++);
        check(v.visible(), "visible until niri says otherwise");
        v.accept("{\"WorkspacesChanged\":{\"workspaces\":[{\"id\":1,\"output\":\"eDP-2\",\"is_active\":true},{\"id\":2,\"output\":\"eDP-2\",\"is_active\":false},{\"id\":3,\"output\":\"HDMI-A-1\",\"is_active\":true}]}}");
        v.accept("{\"WindowsChanged\":{\"windows\":[{\"id\":7,\"pid\":4242,\"workspace_id\":2,\"is_floating\":false},{\"id\":8,\"pid\":1,\"workspace_id\":1}]}}");
        check(!v.visible() && changes[0] == 1, "a window on an inactive workspace is hidden");
        v.accept("{\"WorkspaceActivated\":{\"id\":2,\"focused\":true}}");
        check(v.visible(), "switching to its workspace shows it");
        v.accept("{\"WorkspaceActivated\":{\"id\":1,\"focused\":true}}");
        check(!v.visible(), "switching away on the same output hides it");
        v.accept("{\"WorkspaceActivated\":{\"id\":3,\"focused\":true}}");
        check(!v.visible(), "activating a workspace on another output leaves it hidden");
        v.accept("{\"OverviewOpenedOrClosed\":{\"is_open\":true}}");
        check(v.visible(), "the overview shows every workspace");
        v.accept("{\"OverviewOpenedOrClosed\":{\"is_open\":false}}");
        v.accept("{\"WindowOpenedOrChanged\":{\"window\":{\"id\":7,\"pid\":4242,\"workspace_id\":3}}}");
        check(v.visible(), "moved to an active workspace on the other output");
        v.accept("{\"WindowClosed\":{\"id\":7}}");
        check(v.visible(), "with no window of ours known, it counts as visible");
        v.accept("not json");
        v.accept("{\"KeyboardLayoutsChanged\":{}}");
        check(v.visible(), "other events change nothing");
    }

    static void settings() throws Exception {
        check(GpuWorkspace.frameCap("display") == 0 && GpuWorkspace.frameCap("30") == 30 && GpuWorkspace.frameCap("120") == 120, "saved frame-rate choices");
        check(GpuWorkspace.frameCap("144") == FramePacer.DEFAULT_CAP && GpuWorkspace.frameCap("fast") == FramePacer.DEFAULT_CAP, "an unknown choice falls back to 60");
        Path data = Files.createTempDirectory("pointbridge-pacing");
        try {
            Map<String, String> env = Map.of("POINTBRIDGE_DATA", data.toString(), "HOME", data.toString());
            check(GpuChoice.INTEGRATED.equals(GpuChoice.saved(env)), "integrated by default");
            Files.writeString(data.resolve("ui.properties"), "gpu=nvidia\nframeRate=30\n");
            check(GpuChoice.NVIDIA.equals(GpuChoice.saved(env)), "the saved NVIDIA choice");
            Map<String, String> offload = GpuChoice.offloadEnvironment(Path.of("/usr/share/glvnd/egl_vendor.d/10_nvidia.json"));
            check("1".equals(offload.get("__NV_PRIME_RENDER_OFFLOAD")) && offload.get("__EGL_VENDOR_LIBRARY_FILENAMES").endsWith("10_nvidia.json")
                    && "nvidia".equals(offload.get("__GLX_VENDOR_LIBRARY_NAME")) && offload.containsKey("POINTBRIDGE_GPU_CHILD"), "PRIME offload for EGL and GLX, marked so it relaunches once");
        } finally {
            try (var files = Files.walk(data)) { files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
    }
}
