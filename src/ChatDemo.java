import java.util.ArrayList;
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

        // A Claude agent on ultracode running a workflow: its live turn shows the workflow's phases and agents.
        long flowAt = System.currentTimeMillis() - 72_000;
        post(c, "agent:core-dev", "user", "Review the auth module and fix what you find.", Conversations.Kind.TEXT, flowAt - 2_000);
        post(c, "agent:core-dev", "core-dev", "Launched a workflow to review the auth module; I'll summarise when it finishes.", Conversations.Kind.TEXT, flowAt + 20_000);
        app.processes.start(WORKFLOW, "agent:core-dev", "core-dev", "chat", "Reading your message", flowAt);
        app.processes.step(WORKFLOW, "think", "Big enough to split: explore, then fix in parallel.", null, null, null, flowAt + 4_000);
        app.processes.step(WORKFLOW, "workflow", "Workflow review-auth", null, "/tmp/review-auth.js", "demo-flow", flowAt + 9_000);
        app.processes.result(WORKFLOW, "demo-flow", """
                Phase 1 · Explore — 2 of 2 done
                  done     auth-reader · haiku · 12.1k tokens · 9 tools · 41s
                  done     route-map · haiku · 8.0k tokens · 5 tools · 30s
                Phase 2 · Fix — 1 of 3 done
                  done     fixer-1 · sonnet · 6.4k tokens · 4 tools · 22s
                  running  fixer-2 · sonnet · 3.0k tokens · 2 tools
                  queued   fixer-3
                Workflow review-auth: Review the auth module — running · 29.5k tokens · 20 tool calls · 1m 3s""", null, false);
        app.doing.put("core-dev", "Workflow review-auth · Fix · 3/5 agents · 29.5k tokens");

        // A question between connected bubbles: the asker's step with the answer, and the consult under its note in the helper's chat.
        long askAt = now + 6 * 60_000;
        post(c, "agent:ui-dev", "user", "Wire the picker to the provider list.", Conversations.Kind.TEXT, askAt);
        AgentProcess.Run asking = run(ASKING, "agent:ui-dev", "ui-dev", "chat", askAt + 1_000, askAt + 80_000, AgentProcess.Status.DONE);
        asking.add("read", "Read src/Overlays.java", "src/Overlays.java", null, null, askAt + 5_000);
        asking.add("ask", "Asked Core lead: Where does the installed-CLI check live, and is it cached?", null,
                "/tmp/pointbridge-ask-demo/ui-dev/ask 'Core lead' \"Where does the installed-CLI check live, and is it cached?\"", "demo-ask", askAt + 8_000);
        asking.result("demo-ask", "Answer from Core lead (Core team) to #3, after 41s:\nIcons.installed(cli) in src/Icons.java; it runs `which` once per launch and caches the result in INSTALLED.", 0, false);
        asking.add("edit", "Edited src/Overlays.java", "src/Overlays.java", null, null, askAt + 60_000);
        post(c, "agent:ui-dev", "ui-dev", "Wired the picker to Icons.installed (asked Core lead where the check lives); missing CLIs show disabled.", Conversations.Kind.TEXT, askAt + 80_000, asking);
        AgentProcess.Run consult = run(CONSULT, "agent:core", "core", "consult", askAt + 9_000, askAt + 50_000, AgentProcess.Status.DONE);
        consult.add("ask", "Answering UI engineer: Where does the installed-CLI check live, and is it cached?", null, null, null, askAt + 9_000);
        consult.add("search", "Searched for “installed” in src", "src", null, null, askAt + 20_000);
        consult.add("message", "Icons.installed(cli) in src/Icons.java; it runs which once per launch and caches it.", null, null, null, askAt + 48_000);
        post(c, "agent:core", "system", "Answered UI engineer's question #3 (41s): “Where does the installed-CLI check live, and is it cached?”", Conversations.Kind.SYSTEM, askAt + 50_000, consult);

        c.open.clear();
        c.open.addAll(List.of(MAIN, UI, "agent:ui", CORE, "agent:core"));
        c.thread(UI).unread = 3;
        c.thread(CORE);
        c.activate(MAIN);
        c.thread(UI).unread = 3;
    }

    static final String CHIPS = "demo-chips", LIVE = "demo-live", ROUTED_LIVE = "demo-routed-live", WORKFLOW = "demo-workflow", ASKING = "demo-asking", CONSULT = "demo-consult";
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
            case 13 -> {
                app.execution = busy(app.execution, false);
                app.chat.openProcess("demo-routed-work", false);
                app.chat.open("agent:core-dev");
                app.chat.openProcess(WORKFLOW, true);
                app.chat.openStep(WORKFLOW, 1);
                app.execution = busy(app.execution, true);
                return "process-workflow";
            }
            case 14 -> {
                app.execution = busy(app.execution, false);
                app.chat.open("agent:ui-dev");
                app.chat.openProcess(ASKING, true);
                app.chat.openStep(ASKING, 1);
                return "process-ask";
            }
            case 15 -> {
                app.chat.open("agent:core");
                app.chat.openProcess(CONSULT, true);
                return "process-consult";
            }
            // An agent asking the user, with answers to pick from; then one that wants it in the user's own words.
            case 16 -> {
                app.chat.openProcess(CONSULT, false);
                app.chat.open("agent:ui-dev");
                app.chat.openProcess(ASKING, true);
                app.askChanged(userAsk(21, "The old icons folder still has the 2× PNGs. Keep both sets, or replace them with the new SVGs?",
                        "Overwrite?", List.of("Keep both", "Replace the old ones", "Ask me later")));
                return "question";
            }
            case 17 -> {
                app.askChanged(answered(userAsk(21, "The old icons folder still has the 2× PNGs. Keep both sets, or replace them with the new SVGs?",
                        "Overwrite?", List.of("Keep both", "Replace the old ones", "Ask me later")), "Keep both"));
                app.askChanged(userAsk(22, "What should the settings row height be now that the labels wrap?", null, List.of()));
                return "question-text";
            }
            // Stop: the turn ended, the conversation is kept, and the next message continues it.
            case 18 -> {
                app.askChanged(answered(userAsk(22, "What should the settings row height be now that the labels wrap?", null, List.of()), "48 units"));
                app.chat.openProcess(ASKING, false);
                app.chat.open("agent:ui");
                c.post(Conversations.agentKey("ui"), "system", "Interrupted by you. Send a message to continue.", Conversations.Kind.SYSTEM, 0);
                return "interrupted";
            }
            // Native Claude mode: the agent's own session, its / commands, and the CLI asking before it acts.
            case 19 -> {
                app.chat.open("agent:core-dev");
                app.updateAgent("core-dev", app.agent("core-dev").name(), "claude", "opus", app.agent("core-dev").role(),
                        app.agent("core-dev").effort(), app.agent("core-dev").args(), null, true);
                app.execution = new Native(busy(app.execution, false));
                c.post(Conversations.agentKey("core-dev"), "system", app.agent("core-dev").name()
                        + " is a Claude Code session of its own: claude-opus-5 · 4 skills · 8 commands · MCP: gmail (connected) · memory on.",
                        Conversations.Kind.SYSTEM, 0);
                c.post(Conversations.agentKey("core-dev"), "user", "/context", Conversations.Kind.TEXT, 0);
                c.post(Conversations.agentKey("core-dev"), "core-dev",
                        "Context: 38,412 / 200,000 tokens (19%)\n  System prompt  2.1k\n  CLAUDE.md      4.8k\n  Tools         11.3k\n  Messages      20.2k",
                        Conversations.Kind.TEXT, 0);
                return "native-session";
            }
            case 20 -> {
                c.thread(Conversations.agentKey("core-dev")).draft.set("/c");
                app.ui.focus("composer");
                return "native-slash";
            }
            case 21 -> {
                c.thread(Conversations.agentKey("core-dev")).draft.set("");
                app.ui.focus(null);
                app.askChanged(permissionAsk(23, "Bash", "Run ./gradlew test?\n\n./gradlew test --tests \"*RunnerTests\"",
                        List.of(HelpDesk.ALLOW, HelpDesk.ALWAYS, HelpDesk.DENY)));
                return "native-permission";
            }
            case 22 -> {
                app.askChanged(answered(permissionAsk(23, "Bash", "Run ./gradlew test?", List.of(HelpDesk.ALLOW, HelpDesk.ALWAYS, HelpDesk.DENY)), HelpDesk.ALLOW));
                app.askChanged(permissionAsk(24, HelpDesk.PLAN_HEADER, "The plan is ready.\n\n1. Move the icon set to assets/icons/svg and keep the 2\u00d7 PNGs as a fallback.\n"
                        + "2. Teach Icons.load to prefer the SVG and fall back by name.\n3. Update the three call sites in Overlays and ChatPanel.\n"
                        + "4. Run the UI tests and the GPU smoke, and check the editor screenshots.",
                        List.of(HelpDesk.PLAN_GO, HelpDesk.PLAN_MORE)));
                return "native-plan";
            }
            // Selecting the chat's text: a drag across two messages, a word inside a step's command output, and Light+.
            case 23 -> {
                app.askChanged(answered(permissionAsk(24, HelpDesk.PLAN_HEADER, "The plan is ready.", List.of(HelpDesk.PLAN_GO, HelpDesk.PLAN_MORE)), HelpDesk.PLAN_GO));
                app.updateAgent("core-dev", app.agent("core-dev").name(), app.agent("core-dev").provider(), app.agent("core-dev").model(),
                        app.agent("core-dev").role(), app.agent("core-dev").effort(), app.agent("core-dev").args(), null, false);
                if (app.execution instanceof Native nativeExec) app.execution = nativeExec.real;
                app.chat.open("agent:ui");
                app.chat.openProcess(CHIPS, false);
                app.chat.smokeSelect("chips", "Padding");
                return "selection";
            }
            case 24 -> {
                app.chat.open("agent:ui");
                app.chat.openProcess(CHIPS, true);
                app.chat.openStep(CHIPS, 4);
                app.chat.smokeSelectWord("Intel");
                return "selection-step";
            }
            case 25 -> {
                Palette.apply(Palette.byId("light-plus"));
                app.chat.open("agent:ui");
                app.chat.openProcess(CHIPS, false);
                app.chat.smokeSelect("tightened", "Titles");
                return "selection-light";
            }
            case 26 -> {
                Palette.apply(Palette.THEMES.getFirst());
                app.chat.open("agent:ui");
                app.chat.openProcess(CHIPS, true);
                app.chat.openStep(CHIPS, 4);
                app.chat.smokeSelect("GPU smoke PASS", "tightened");
                return "selection-output";
            }
            default -> {
                app.chat.clearSelection();
                app.askChanged(answered(permissionAsk(24, HelpDesk.PLAN_HEADER, "The plan is ready.", List.of(HelpDesk.PLAN_GO, HelpDesk.PLAN_MORE)), HelpDesk.PLAN_GO));
                app.updateAgent("core-dev", app.agent("core-dev").name(), app.agent("core-dev").provider(), app.agent("core-dev").model(),
                        app.agent("core-dev").role(), app.agent("core-dev").effort(), app.agent("core-dev").args(), null, false);
                if (app.execution instanceof Native nativeExec) app.execution = nativeExec.real;
                Palette.apply(Palette.THEMES.getFirst());
                app.chat.openProcess(WORKFLOW, false);
                app.chat.openProcess(ASKING, false);
                app.chat.openProcess(CONSULT, false);
                app.processes.end(WORKFLOW, AgentProcess.Status.DONE, System.currentTimeMillis());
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

    /** A question an agent is putting to the user, as HelpDesk reports it. */
    private static RunnerHost.Ask userAsk(int id, String question, String header, List<String> options) {
        List<RunnerHost.Ask.Option> offered = new ArrayList<>();
        for (String label : options) offered.add(new RunnerHost.Ask.Option(label, null));
        long now = System.currentTimeMillis();
        return new RunnerHost.Ask(id, "ui-dev", "b2", "you", null, null, question, "waiting", now, 0, null,
                "question", header, offered, false, null, now + 18 * 60_000, null);
    }

    /** A tool the CLI wants to run in native Claude mode, as HelpDesk puts it to the user. */
    private static RunnerHost.Ask permissionAsk(int id, String header, String question, List<String> options) {
        List<RunnerHost.Ask.Option> offered = new ArrayList<>();
        for (String label : options) offered.add(new RunnerHost.Ask.Option(label, null));
        long now = System.currentTimeMillis();
        return new RunnerHost.Ask(id, "core-dev", "b3", "you", null, null, question, "waiting", now, 0, null,
                "question", header, offered, false, null, now + 27 * 60_000, null);
    }

    /** What a native session reports it loaded, so the chat's / menu and its card have something to show. */
    private record Native(Execution real) implements Execution {
        public boolean busy() { return real.busy(); }
        public void sendToBubble(String bubbleId, String text) { }
        public void sendToAgent(String agentId, String text) { }
        public void stop() { }
        public AgentBackend.Harness harness(String agentId) {
            if (!"core-dev".equals(agentId)) return real.harness(agentId);
            return new AgentBackend.Harness("9f3c81d2", "claude-opus-5", "default", "default", "~/.claude/projects/pointbridge/memory/",
                    List.of(new AgentBackend.Command("compact", "Clear the conversation history but keep a summary", ""),
                            new AgentBackend.Command("config", "Open config panel", ""),
                            new AgentBackend.Command("context", "Visualize current context usage as a colored grid", ""),
                            new AgentBackend.Command("cost", "Show the total cost and duration of the current session", ""),
                            new AgentBackend.Command("clear", "Clear conversation history and free up context", ""),
                            new AgentBackend.Command("agents", "Manage agent configurations", ""),
                            new AgentBackend.Command("memory", "Edit Claude memory files", ""),
                            new AgentBackend.Command("usage", "Show plan usage limits", "")),
                    List.of("pointbridge-screenshot", "pointbridge-screen-record", "pointbridge-web-check", "pointbridge-share"),
                    List.of("gmail (connected)"), List.of(), List.of("Explore", "Plan"));
        }
    }

    private static RunnerHost.Ask answered(RunnerHost.Ask ask, String answer) {
        return new RunnerHost.Ask(ask.id(), ask.from(), ask.fromBubble(), ask.to(), ask.toBubble(), ask.by(), ask.question(), "answered",
                ask.startedAt(), System.currentTimeMillis(), null, ask.kind(), ask.header(), ask.options(), ask.multi(), ask.detail(), ask.deadlineAt(), answer);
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
