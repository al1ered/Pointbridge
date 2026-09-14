import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Whether this process's window can be seen, from niri's event stream: its workspace is the active one on its output
 * (or the overview is open). niri's per-window "in view" position isn't filled in reliably, so a window scrolled out of
 * sight on the active workspace still counts as visible. GLFW can't tell on Wayland, and a window nobody can
 * see needn't draw. Anywhere but niri, or when the stream isn't available, the window counts as visible.
 */
final class WindowVisibility implements AutoCloseable {
    private record Win(long pid, long workspace) {}

    private final long pid;
    private final Runnable changed;
    private final Map<Long, Boolean> workspaceActive = new HashMap<>();
    private final Map<Long, String> workspaceOutput = new HashMap<>();
    private final Map<Long, Win> windows = new HashMap<>();
    private volatile boolean visible = true;
    private boolean overview;
    private Process process;

    WindowVisibility(Runnable changed) { this(ProcessHandle.current().pid(), changed); }

    /** Follows the windows of process {@code pid} (tests use a made-up one). */
    WindowVisibility(long pid, Runnable changed) {
        this.pid = pid;
        this.changed = changed;
    }

    boolean visible() { return visible; }

    /** Starts following niri when it's the compositor. */
    void start() {
        if (System.getenv("NIRI_SOCKET") == null) return;
        try {
            process = new ProcessBuilder("niri", "msg", "--json", "event-stream").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (Exception e) {
            return;
        }
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) accept(line);
            } catch (Exception ignored) {
                // The stream ended (niri restarted or quit): keep drawing as if visible.
            }
            setVisible(true);
        }, "niri-visibility");
        reader.setDaemon(true);
        reader.start();
    }

    /** Applies one event line; package-private for tests. */
    synchronized void accept(String line) {
        Map<String, Object> event = Json.object(line);
        if (event == null) return;
        if (event.get("WorkspacesChanged") != null) {
            workspaceActive.clear();
            workspaceOutput.clear();
            for (Object w : Json.list(event, "WorkspacesChanged", "workspaces")) {
                workspaceActive.put(id(w, "id"), Json.bool(w, "is_active"));
                workspaceOutput.put(id(w, "id"), Json.strOr(w, "", "output"));
            }
        } else if (event.get("WorkspaceActivated") != null) {
            // The activated workspace becomes the active one on its output; the others there stop being active.
            long id = id(event, "WorkspaceActivated", "id");
            String output = workspaceOutput.getOrDefault(id, "");
            workspaceActive.replaceAll((k, v) -> k == id || (!output.equals(workspaceOutput.getOrDefault(k, "")) && v));
            workspaceActive.put(id, true);
        } else if (event.get("WindowsChanged") != null) {
            windows.clear();
            for (Object w : Json.list(event, "WindowsChanged", "windows")) put(w);
        } else if (event.get("WindowOpenedOrChanged") != null) {
            put(Json.map(event, "WindowOpenedOrChanged", "window"));
        } else if (event.get("WindowClosed") != null) {
            windows.remove(id(event, "WindowClosed", "id"));
        } else if (event.get("OverviewOpenedOrClosed") != null) {
            overview = Json.bool(event, "OverviewOpenedOrClosed", "is_open");
        } else {
            return;
        }
        recompute();
    }

    private void put(Object w) {
        if (w == null) return;
        Double workspace = Json.num(w, "workspace_id");
        windows.put(id(w, "id"), new Win(id(w, "pid"), workspace == null ? -1 : workspace.longValue()));
    }

    private static long id(Object root, Object... path) {
        Double n = Json.num(root, path);
        return n == null ? -1 : n.longValue();
    }

    private void recompute() {
        boolean mine = false, seen = false;
        for (Win w : windows.values()) {
            if (w.pid != pid) continue;
            mine = true;
            // A window without a workspace (being opened, or on a disconnected output) is treated as seen.
            if (w.workspace < 0 || Boolean.TRUE.equals(workspaceActive.get(w.workspace))) seen = true;
        }
        setVisible(!mine || overview || seen);
    }

    private void setVisible(boolean now) {
        if (visible == now) return;
        visible = now;
        changed.run();
    }

    @Override
    public void close() {
        if (process != null) process.destroy();
    }
}
