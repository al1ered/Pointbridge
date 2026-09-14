import java.util.List;

/** Demo chats for the offscreen smoke render (never saved): the chat list, every message kind, typing and empty states. */
final class ChatDemo {
    private ChatDemo() {}

    private static final String MAIN = "bubble:b1", UI = "bubble:b2", CORE = "bubble:b3";

    /** Replaces the smoke conversations with a representative set. */
    static void seed(GpuWorkspace app) {
        Conversations c = app.conversations;
        c.threads.clear();
        c.open.clear();
        c.active = null;
        long now = System.currentTimeMillis() - 14 * 60_000;
        post(c, MAIN, "user", "Build the settings page and wire the provider picker into the agent editor.", Conversations.Kind.TEXT, now);
        post(c, MAIN, "system", "Working in an isolated worktree on branch pointbridge/20260914-011204-a3f9.", Conversations.Kind.SYSTEM, now + 2_000);
        post(c, MAIN, "lead", "Proposal: UI team owns the settings page and motion, Core team exposes the provider list first so UI can build on it. Planner, anything missing?", Conversations.Kind.TEXT, now + 40_000);
        post(c, MAIN, "planner", "Agreed. Add a check that the editor falls back gracefully when a CLI isn't installed — otherwise the picker offers something that can't run.", Conversations.Kind.TEXT, now + 70_000);
        post(c, MAIN, "system", "Management assigned 2 jobs: Core team, UI team", Conversations.Kind.SYSTEM, now + 95_000);
        post(c, MAIN, "bubble:b3", """
                Exposed the provider list and added an install check (src/Icons.java):
                ```java
                static boolean installed(String cli) {
                    return which(cli).isPresent();
                }
                ```
                Verified with RunnerTests; no UI changes.""", Conversations.Kind.REPORT, now + 5 * 60_000);
        post(c, MAIN, "system", "Codex (UI engineer) hit its usage limit — handing the turn to Claude (Motion)", Conversations.Kind.SYSTEM, now + 8 * 60_000);
        post(c, MAIN, "bubble:b2", """
                - Settings section with a provider picker in the agent editor (src/Overlays.java)
                - Missing CLIs show a note instead of a broken option
                - Checked with ./run.sh --gpu-smoke at 2×""", Conversations.Kind.REPORT, now + 12 * 60_000);
        c.thread(MAIN).typing.add("lead");

        post(c, UI, "bubble:b1", """
                Build the settings page: add a provider picker to the agent editor using the list Core exposed in Icons.
                Acceptance:
                1. Picker lists Claude Code and Codex with their logos
                2. Missing CLIs are shown disabled with a short note
                3. ./run.sh --gpu-smoke renders the editor without overlap""", Conversations.Kind.TASK, now + 4 * 60_000);
        post(c, UI, "ui", "UI engineer, can you take the picker widget? Motion handles the open/close easing. I'll review layout.", Conversations.Kind.TEXT, now + 4 * 60_000 + 30_000);
        post(c, UI, "ui-dev", "On it — I'll reuse Ui.segmented so it matches the rest of the editor.", Conversations.Kind.TEXT, now + 4 * 60_000 + 50_000);
        post(c, UI, "ui-motion", "I'll keep the easing under 180 ms and skip it when reduced motion is on.", Conversations.Kind.TEXT, now + 5 * 60_000);
        post(c, UI, "system", "UI team assigned 2 jobs: UI engineer, Motion", Conversations.Kind.SYSTEM, now + 5 * 60_000 + 20_000);

        post(c, "agent:ui", "user", "Can you make the tab chips in the chat panel a bit tighter?", Conversations.Kind.TEXT, now + 2 * 60_000);
        post(c, "agent:ui", "ui", """
                Done. I tightened them in src/ChatPanel.java:
                - Padding 10 → 8 and gap 6 → 4
                - Titles ellipsize at 104 units so four tabs fit at 1440 wide

                Checked the smoke render; nothing else moved.""", Conversations.Kind.TEXT, now + 3 * 60_000);
        post(c, "agent:ui", "user", "Nice. Now the close button feels too small.", Conversations.Kind.TEXT, now + 4 * 60_000);

        c.open.clear();
        c.open.addAll(List.of(MAIN, UI, "agent:ui", CORE, "agent:core"));
        c.thread(UI).unread = 3;
        c.thread(CORE);
        c.activate(MAIN);
        c.thread(UI).unread = 3;
    }

    private static void post(Conversations c, String key, String author, String text, Conversations.Kind kind, long at) {
        c.thread(key).messages.add(new Conversations.Message(author, text, kind, at, -10));
    }

    /** Sets up capture {@code n} and returns its name, or null when there are no more. */
    static String stage(GpuWorkspace app, int n) {
        Conversations c = app.conversations;
        app.ui.focus(null);
        switch (n) {
            case 0 -> {
                app.chat.open(MAIN);
                app.execution = busy(app.execution, true);
                app.setRunning(true, "Running");
                return "busy";
            }
            case 1 -> {
                app.execution = busy(app.execution, false);
                app.setRunning(false, "Complete");
                app.chat.open("agent:ui");
                c.thread("agent:ui").draft.set("Make the close button 16 units and keep the hit area generous");
                app.ui.focus("composer");
                return "direct";
            }
            case 2 -> {
                app.chat.open(UI);
                return "ui-team";
            }
            case 3 -> {
                app.chat.open(CORE);
                return "empty-group";
            }
            case 4 -> {
                app.chat.open("agent:core");
                return "empty-direct";
            }
            case 5 -> {
                app.chat.open(MAIN);
                app.ui.mx = app.ui.w - 200;
                app.ui.my = app.ui.h - 400;
                app.ui.hot = "chat";
                app.chat.scroll(9);
                return "scrolled";
            }
            case 6 -> {
                app.ui.mx = -100;
                app.ui.my = -100;
                app.chat.back();
                c.thread(UI).unread = 3;
                return "list";
            }
            case 7 -> {
                point(app, "chat.row.agent:ui-dev");
                return "list-hover";
            }
            default -> {
                if (app.execution instanceof Fake) app.setRunning(false, "Complete");
                app.execution = busy(app.execution, false);
                app.ui.mx = -100;
                app.ui.my = -100;
                return null;
            }
        }
    }

    private static void point(GpuWorkspace app, String hitId) {
        Ui.Hit hit = app.ui.hit(hitId);
        if (hit == null) return;
        app.ui.mx = hit.x() + hit.w() / 2;
        app.ui.my = hit.y() + hit.h() / 2;
    }

    private static Execution busy(Execution real, boolean busy) {
        Execution base = real instanceof Fake f ? f.real : real;
        return busy ? new Fake(base) : base;
    }

    private record Fake(Execution real) implements Execution {
        public boolean busy() { return true; }
        public void sendToBubble(String bubbleId, String text) { }
        public void sendToAgent(String agentId, String text) { }
        public void stop() { }
    }
}
