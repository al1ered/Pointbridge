import java.util.List;

/**
 * Demo chats for the offscreen smoke render (never saved): the chat list, every message kind, typing and empty states,
 * and agent turns under messages (collapsed, opened, live).
 */
final class ChatDemo {
    private ChatDemo() {}

    private static final String MAIN = "bubble:b1", UI = "bubble:b2", CORE = "bubble:b3";

    /** Replaces the smoke conversations with a representative set. */
    static void seed(GpuWorkspace app) {
        Conversations c = app.conversations;
        c.threads.clear();
        c.open.clear();
        c.active = null;
        app.processes.clear();
        long now = System.currentTimeMillis() - 14 * 60_000;
        post(c, MAIN, "user", "Build the settings page and wire the provider picker into the agent editor.", Conversations.Kind.TEXT, now);
        post(c, MAIN, "system", "Working in an isolated worktree on branch pointbridge/20260914-011204-a3f9.", Conversations.Kind.SYSTEM, now + 2_000);
        AgentProcess.Run proposal = run("demo-proposal", MAIN, "lead", "discuss", now + 3_000, now + 40_000, AgentProcess.Status.DONE);
        proposal.add("think", "The request touches the agent editor and the provider list.", null,
                "The request touches the agent editor and the provider list. Core owns Icons, so the list should come from there before UI builds the picker.", null, now + 6_000);
        proposal.add("read", "Read src/Overlays.java", "src/Overlays.java", null, null, now + 12_000);
        proposal.add("search", "Searched for “providerLabel” in src", "src", null, null, now + 18_000);
        post(c, MAIN, "lead", "Proposal: UI team owns the settings page and motion, Core team exposes the provider list first so UI can build on it. Planner, anything missing?", Conversations.Kind.TEXT, now + 40_000, proposal);
        post(c, MAIN, "planner", "Agreed. Add a check that the editor falls back gracefully when a CLI isn't installed — otherwise the picker offers something that can't run.", Conversations.Kind.TEXT, now + 70_000);
        AgentProcess.Run plan = run("demo-plan", MAIN, "lead", "decide", now + 72_000, now + 95_000, AgentProcess.Status.DONE);
        plan.add("think", "Core first, then UI.", null, "Core first, then UI: the picker needs the list, and Motion only needs the editor to exist.", null, now + 80_000);
        plan.add("task", "Assigned “Expose the provider list” to Core team", null, null, null, now + 94_000);
        plan.add("task", "Assigned “Build the settings page” to UI team", null, null, null, now + 94_500);
        post(c, MAIN, "system", "Management assigned 2 jobs: Core team, UI team", Conversations.Kind.SYSTEM, now + 95_000, plan);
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
        // Planner is still at it: a live row at the bottom of the main chat.
        long started = System.currentTimeMillis() - 42_000;
        app.processes.start(LIVE, MAIN, "planner", "discuss", "In the Management meeting", started);
        app.processes.step(LIVE, "think", "Checking which CLIs the picker can offer.", null, "Checking which CLIs the picker can offer.", null, started + 4_000);
        app.processes.step(LIVE, "read", "Read src/Providers.java", "src/Providers.java", null, null, started + 9_000);
        app.processes.step(LIVE, "command", "which claude codex opencode qwen", null, null, null, started + 20_000);
        app.doing.put("planner", "Reading src/CliAgent.java");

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
        AgentProcess.Run chips = run(CHIPS, "agent:ui", "ui", "chat", now + 2 * 60_000 + 2_000, now + 3 * 60_000, AgentProcess.Status.DONE);
        chips.add("think", "The chips are laid out in ChatPanel; padding and gap come from constants near the top.", null, """
                **Finding the chip layout**
                The chips are laid out in ChatPanel; padding and gap come from constants near the top, so the change is local.

                Four tabs need to fit at 1440 wide, which means the titles have to ellipsize a little earlier too.""", null, now + 2 * 60_000 + 5_000);
        chips.add("read", "Read src/ChatPanel.java", "src/ChatPanel.java", null, null, now + 2 * 60_000 + 9_000);
        chips.add("search", "Searched for “TAB_PAD” in src", "src", null, null, now + 2 * 60_000 + 12_000);
        chips.add("edit", "Edited src/ChatPanel.java", "src/ChatPanel.java", null, null, now + 2 * 60_000 + 30_000);
        chips.add("command", "./run.sh --gpu-smoke", null, null, "demo-smoke", now + 2 * 60_000 + 34_000);
        chips.result("demo-smoke", "GPU smoke PASS: Mesa Intel(R) Graphics\n30 agents: 1.41 ms per frame", 0, false);
        chips.add("command", "grep -n TAB_PAD src/*.java", null, null, "demo-grep", now + 2 * 60_000 + 50_000);
        chips.result("demo-grep", "src/ChatPanel.java:19:    private static final float TAB_PAD = 8;", 0, false);
        chips.add("message", "Done. I tightened them in src/ChatPanel.java.", null, null, null, now + 2 * 60_000 + 58_000);
        post(c, "agent:ui", "ui", """
                Done. I tightened them in src/ChatPanel.java:
                - Padding 10 → 8 and gap 6 → 4
                - Titles ellipsize at 104 units so four tabs fit at 1440 wide

                Checked the smoke render; nothing else moved.""", Conversations.Kind.TEXT, now + 3 * 60_000, chips);
        post(c, "agent:ui", "user", "Nice. Now the close button feels too small.", Conversations.Kind.TEXT, now + 4 * 60_000);

        // A routed request: the lead routes, and the chosen agent's reply and its live follow-up turn show where the user asked.
        long routedAt = now + 9 * 60_000;
        post(c, ROUTER, "user", "Round the corners of the agent cards on the canvas.", Conversations.Kind.TEXT, routedAt);
        AgentProcess.Run pick = run("demo-route", ROUTER, "lead", "route", routedAt + 1_000, routedAt + 4_000, AgentProcess.Status.DONE);
        pick.add("think", "A small canvas tweak: the UI engineer owns the cards.", null, "A small canvas tweak: the UI engineer owns the cards, no team needed.", null, routedAt + 3_000);
        post(c, ROUTER, "system", "Sent to UI engineer (small: a canvas card tweak).", Conversations.Kind.SYSTEM, routedAt + 4_000, pick);
        AgentProcess.Run cards = run("demo-routed-work", ROUTER, "ui-dev", "chat", routedAt + 5_000, routedAt + 70_000, AgentProcess.Status.DONE);
        cards.add("think", "The card shape comes from one radius constant in CanvasView.", null, "The card shape comes from one radius constant in CanvasView; the hover ring reads the same value.", null, routedAt + 9_000);
        cards.add("read", "Read src/CanvasView.java", "src/CanvasView.java", null, null, routedAt + 14_000);
        cards.add("edit", "Edited src/CanvasView.java", "src/CanvasView.java", null, null, routedAt + 40_000);
        cards.add("command", "./run.sh --gpu-smoke", null, null, "demo-cards-smoke", routedAt + 50_000);
        cards.result("demo-cards-smoke", "GPU smoke PASS", 0, false);
        post(c, ROUTER, "ui-dev", "Rounded the cards to 14 units in src/CanvasView.java; the hover ring follows the new radius.", Conversations.Kind.TEXT, routedAt + 70_000, cards);
        post(c, ROUTER, "user", "Also make the hover a little softer.", Conversations.Kind.TEXT, routedAt + 3 * 60_000);
        AgentProcess.Run pickAgain = run("demo-route-2", ROUTER, "lead", "route", routedAt + 3 * 60_000 + 1_000, routedAt + 3 * 60_000 + 3_000, AgentProcess.Status.DONE);
        pickAgain.add("think", "A follow-up on the same cards: back to the UI engineer.", null, null, null, routedAt + 3 * 60_000 + 2_000);
        post(c, ROUTER, "system", "Sent to UI engineer (small: follow-up on the card hover).", Conversations.Kind.SYSTEM, routedAt + 3 * 60_000 + 3_000, pickAgain);
        long followUp = System.currentTimeMillis() - 25_000;
        app.processes.start(ROUTED_LIVE, ROUTER, "ui-dev", "chat", "Reading your message", followUp);
        app.processes.step(ROUTED_LIVE, "think", "The hover alpha and its easing live next to the radius.", null, "The hover alpha and its easing live next to the radius.", null, followUp + 3_000);
        app.processes.step(ROUTED_LIVE, "read", "Read src/CanvasView.java", "src/CanvasView.java", null, null, followUp + 8_000);
        app.processes.step(ROUTED_LIVE, "search", "Searched for “hoverAlpha” in src", "src", null, null, followUp + 12_000);

        c.open.clear();
        c.open.addAll(List.of(MAIN, UI, "agent:ui", CORE, "agent:core"));
        c.thread(UI).unread = 3;
        c.thread(CORE);
        c.activate(MAIN);
        c.thread(UI).unread = 3;
    }

    static final String CHIPS = "demo-chips", LIVE = "demo-live", ROUTED_LIVE = "demo-routed-live";
    /** The lead's own chat stands in for a router's chat. */
    private static final String ROUTER = "agent:lead";

    private static void post(Conversations c, String key, String author, String text, Conversations.Kind kind, long at) {
        c.thread(key).messages.add(new Conversations.Message(author, text, kind, at, -10));
    }

    private static void post(Conversations c, String key, String author, String text, Conversations.Kind kind, long at, AgentProcess.Run run) {
        c.thread(key).messages.add(new Conversations.Message(author, text, kind, at, -10, List.of(), List.of(run)));
    }

    /** A finished turn to hang under a message. */
    private static AgentProcess.Run run(String id, String key, String agent, String purpose, long started, long ended, AgentProcess.Status status) {
        AgentProcess.Run r = new AgentProcess.Run(id, key, agent, purpose, "", started);
        r.end(status, ended);
        return r;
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
            case 8 -> {
                app.ui.mx = -100;
                app.ui.my = -100;
                app.chat.open("agent:ui");
                c.thread("agent:ui").draft.set("");
                return "process-collapsed";
            }
            case 9 -> {
                app.chat.openProcess(CHIPS, true);
                app.chat.openStep(CHIPS, 4);
                return "process-open";
            }
            case 10 -> {
                app.chat.open(MAIN);
                app.chat.openProcess("demo-plan", true);
                app.execution = busy(app.execution, true);
                return "process-live";
            }
            case 11 -> {
                Palette.apply(Palette.byId("light-plus"));
                app.chat.open("agent:ui");
                return "process-light";
            }
            case 12 -> {
                Palette.apply(Palette.THEMES.getFirst());
                app.chat.open(ROUTER);
                app.chat.openProcess("demo-routed-work", true);
                app.execution = busy(app.execution, true);
                return "process-routed";
            }
            default -> {
                Palette.apply(Palette.THEMES.getFirst());
                app.chat.openProcess(CHIPS, false);
                app.chat.openProcess("demo-plan", false);
                app.processes.end(LIVE, AgentProcess.Status.DONE, System.currentTimeMillis());
                app.processes.end(ROUTED_LIVE, AgentProcess.Status.DONE, System.currentTimeMillis());
                app.chat.openProcess("demo-routed-work", false);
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
