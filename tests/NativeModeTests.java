import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Native Claude mode: an agent's chat is the Claude Code session a terminal would give it. The command carries no
 * Pointbridge prompt, tool list or permission mode; what the user typed arrives as written, slash commands included; a
 * job a lead hands over reads like a message; what the session loaded is reported; and the tools it asks about are put
 * to the user as cards whose answer reaches the CLI.
 */
public class NativeModeTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static final String PB_SETTINGS = "--dangerously-skip-permissions --strict-mcp-config --settings "
            + "'{\"advisorModel\":\"\",\"workflowKeywordTriggerEnabled\":false,\"workflowSizeGuideline\":\"small\",\"permissions\":{\"deny\":[\"Workflow\"]}}'";

    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("pointbridge-native-");
        try {
            commandLine(project);
            arguments();
            persistence(project);
            harness();
            prompts(project);
            restart(project);
            permissions(project);
        } finally {
            Attachments.deleteTree(project);
        }
        System.out.println("PASS: native Claude mode — the unwrapped command line, arguments Pointbridge stops forcing, the saved "
                + "flag, what a session reports, prompts sent as typed (slash commands and handed-over jobs), the session that "
                + "outlives a restart, and permission and plan cards answered from the chat");
    }

    static Team.Agent nativeAgent(String args) {
        return new Team.Agent("n", "Native", "claude", "opus", "Ignored in native mode.", "", "high", args, false, true);
    }

    // ── The command line ──────────────────────────────────────────────────

    static void commandLine(Path dir) {
        Team.Agent agent = nativeAgent("");
        List<String> chat = CliAgent.claudeCommand(new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, null, "hi", dir, true));
        check(!chat.contains("--append-system-prompt"), "no system prompt is appended: " + chat);
        check(!chat.contains("--permission-mode"), "no permission mode of ours: the CLI asks as it would in a terminal: " + chat);
        check(!chat.contains("--disallowedTools") && !chat.contains("--allowedTools"), "no tool lists: " + chat);
        check(chat.contains("--model") && chat.contains("opus") && chat.contains("--effort") && chat.contains("high"), "model and effort still apply: " + chat);
        check(chat.contains("stream-json") && chat.contains("--verbose"), "Pointbridge still reads the stream: " + chat);

        // The permission surface: without it the CLI refuses on the spot anything that would ask, so a native agent
        // couldn't edit a file. It is added only for the live session, which is what answers the request.
        List<String> live = CliAgent.liveFlags(new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, null, "hi", dir, true));
        check(live.contains("--permission-prompt-tool") && live.contains("stdio"), "a native session can be asked: " + live);
        check(live.contains("--input-format") && live.contains("--replay-user-messages"), "messages still arrive on stdin: " + live);
        List<String> wrappedLive = CliAgent.liveFlags(new AgentBackend.Turn(
                new Team.Agent("w", "Wrapped", "claude", "", "R", "", "", "", false, false), AgentBackend.Purpose.CHAT, "SYS", "hi", dir, true));
        check(!wrappedLive.contains("--permission-prompt-tool"), "a wrapped agent is unchanged: " + wrappedLive);
        List<String> ownFlag = CliAgent.liveFlags(new AgentBackend.Turn(nativeAgent("--permission-prompt-tool mcp__approve"),
                AgentBackend.Purpose.CHAT, null, "hi", dir, true));
        check(!ownFlag.contains("stdio"), "an agent that named the flag itself keeps it: " + ownFlag);

        List<String> resumed = CliAgent.claudeCommand(new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, null, "hi", dir, true, null, List.of(), "sess-7"));
        check(resumed.contains("--resume") && resumed.contains("sess-7"), "a chat continues its own session: " + resumed);

        // Work is native too: a job is a message to that session.
        List<String> work = CliAgent.claudeCommand(new AgentBackend.Turn(agent, AgentBackend.Purpose.WORK, null, "do it", dir, true));
        check(!work.contains("--permission-mode"), "a work turn is native as well: " + work);
        check(CliAgent.input(new AgentBackend.Turn(agent, AgentBackend.Purpose.WORK, null, "do it", dir, true)).equals("do it"), "a native job arrives as written");

        // Coordination still speaks Pointbridge's protocol, so it keeps the wrapper.
        AgentBackend.Turn planTurn = new AgentBackend.Turn(agent, AgentBackend.Purpose.DECIDE, "SYS", "plan it", dir, false);
        check(CliAgent.claudeCommand(planTurn).contains("--disallowedTools") && CliAgent.input(planTurn).matches("(?s)SYS.*plan it"),
                "planning keeps Pointbridge's prompt, in the message: " + CliAgent.input(planTurn));

        // An agent that isn't native is untouched.
        Team.Agent wrapped = new Team.Agent("w", "Wrapped", "claude", "", "R", "", "", "", false, false);
        AgentBackend.Turn wrappedChat = new AgentBackend.Turn(wrapped, AgentBackend.Purpose.CHAT, "SYS", "hi", dir, true);
        check(CliAgent.claudeCommand(wrappedChat).contains("--permission-mode") && CliAgent.input(wrappedChat).matches("(?s)SYS.*hi"),
                "a wrapped chat still gets the role and the edit permission: " + CliAgent.input(wrappedChat));

        // Native mode only means anything for Claude Code.
        Team.Agent codex = new Team.Agent("c", "Codex", "codex", "", "R", "", "", "", false, true);
        check(!codex.nativeClaude(), "another CLI ignores the flag");
        List<String> codexCmd = CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.CHAT, "SYS", "hi", dir, true), dir.resolve("last.txt"));
        check(codexCmd.contains("exec"), "and is run as Codex always was: " + codexCmd);
    }

    // ── Arguments Pointbridge stops forcing ───────────────────────────────

    static void arguments() {
        List<String> args = CliAgent.nativeArgs(PB_SETTINGS);
        check(args.contains("--dangerously-skip-permissions"), "what the user wrote stays: " + args);
        check(!args.contains("--strict-mcp-config"), "their MCP servers are no longer hidden: " + args);
        check(!args.contains("--settings"), "a settings blob that was only ours goes: " + args);

        String mixed = "--settings '{\"advisorModel\":\"\",\"model\":\"opus\",\"permissions\":{\"deny\":[\"Workflow\",\"WebFetch\"]}}'";
        List<String> kept = CliAgent.nativeArgs(mixed);
        int at = kept.indexOf("--settings");
        check(at >= 0, "their own settings survive: " + kept);
        Map<String, Object> json = Json.object(kept.get(at + 1));
        check("opus".equals(Json.str(json, "model")), "their keys are kept: " + kept.get(at + 1));
        check(Json.str(json, "advisorModel") == null, "ours are dropped: " + kept.get(at + 1));
        check(Json.list(json, "permissions", "deny").equals(List.of("WebFetch")), "the Workflow deny goes, their other denies stay: " + kept.get(at + 1));

        check(CliAgent.withoutPointbridgeSettings("{\"advisorModel\":\"\"}") == null, "nothing left means no --settings at all");
        check("/home/me/settings.json".equals(CliAgent.withoutPointbridgeSettings("/home/me/settings.json")), "a settings file path is passed through");
    }

    // ── The flag is saved with the team ───────────────────────────────────

    static void persistence(Path dir) throws Exception {
        Path file = dir.resolve("team.properties");
        List<Team.Agent> agents = List.of(nativeAgent(""), new Team.Agent("w", "Wrapped", "claude", "", "R", "n"));
        Team.save(file, agents);
        List<Team.Agent> back = Team.load(file);
        check(back.getFirst().nativeMode() && !back.get(1).nativeMode(), "the flag survives a save: " + back);
        // A team file written before native mode existed simply has no such agents.
        Properties p = new Properties();
        try (var r = Files.newBufferedReader(file)) { p.load(r); }
        p.remove("0.9");
        try (var w = Files.newBufferedWriter(file)) { p.store(w, "older"); }
        check(!Team.load(file).getFirst().nativeMode(), "an older file loads as wrapped");
    }

    // ── What the session reports ──────────────────────────────────────────

    static void harness() {
        List<AgentBackend.Harness> seen = Collections.synchronizedList(new ArrayList<>());
        AgentBackend.Listener listener = new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { }
            @Override public void doing(String text) { }
            @Override public void output(String chunk) { }
            @Override public void harness(AgentBackend.Harness h) { seen.add(h); }
        };
        CliAgent.ClaudeStream stream = new CliAgent.ClaudeStream(Path.of("."));
        stream.line("{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"model\":\"claude-opus-5\",\"permissionMode\":\"default\","
                + "\"output_style\":\"default\",\"memory_paths\":{\"auto\":\"/home/me/.claude/projects/x/memory/\"},"
                + "\"slash_commands\":[\"context\",\"compact\"],\"skills\":[\"dataviz\"],\"mcp_servers\":[{\"name\":\"gmail\",\"status\":\"connected\"}],"
                + "\"plugins\":[],\"agents\":[\"Explore\"]}", listener);
        check(seen.size() == 1, "the init event reports the harness once: " + seen);
        AgentBackend.Harness h = seen.getFirst();
        check("s1".equals(h.sessionId()) && "claude-opus-5".equals(h.model()) && "default".equals(h.permissionMode()), "session, model and mode: " + h);
        check(h.memoryDir() != null && h.memoryDir().endsWith("/memory/"), "its own memory folder: " + h.memoryDir());
        check(h.commands().size() == 2 && h.commands().getFirst().name().equals("context"), "the slash commands: " + h.commands());
        check(h.skills().equals(List.of("dataviz")) && h.mcpServers().equals(List.of("gmail (connected)")), "skills and MCP servers: " + h);
    }

    // ── What the agent is actually sent ───────────────────────────────────

    static void prompts(Path project) throws Exception {
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<Team.Agent> agents = List.of(
                new Team.Agent("lead", "Lead", "claude", "", "Plans.", "", "", "", false, false),
                new Team.Agent("nat", "Native", "claude", "", "Role that native mode ignores.", "lead", "", "", false, true));
        List<RunnerHost.Bubble> bubbles = List.of(
                new RunnerHost.Bubble("b1", "Lead", List.of("lead"), List.of(), List.of()),
                new RunnerHost.Bubble("b2", "Native", List.of("nat"), List.of("b1"), List.of()));
        host.snapshot = new RunnerHost.Snapshot(agents, bubbles, "b1", project, project.resolve(".pointbridge"), false, 0, List.of());
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> {
            if (t.agent().id().equals("lead") && t.purpose() == AgentBackend.Purpose.DECIDE) return "TASK bubble:b2\nMake the wheel round\nEND TASK";
            return "done";
        });
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        try {
            team.sendToAgent("nat", "/context");
            check(team.awaitIdle(30_000), "the native chat ran");
            AgentBackend.Turn chat = backend.turns.stream().filter(t -> t.agent().id().equals("nat")).findFirst().orElseThrow();
            check("/context".equals(chat.prompt()), "a slash command reaches the CLI as typed: " + chat.prompt());
            check(chat.system() == null, "and nothing is appended to its system prompt: " + chat.system());

            backend.turns.clear();
            team.sendToBubble("b1", "Fix the wheel");
            check(team.awaitIdle(60_000), "the job ran");
            AgentBackend.Turn work = backend.turns.stream().filter(t -> t.agent().id().equals("nat") && t.purpose() == AgentBackend.Purpose.WORK).findFirst().orElseThrow();
            check(work.system() == null, "a handed-over job carries no rules either: " + work.system());
            check(work.prompt().contains("Make the wheel round") && work.prompt().startsWith("From "), "it reads like a message: " + work.prompt());
            check(!work.prompt().contains("TASK") && !work.prompt().contains("Report"), "with none of Pointbridge's briefing: " + work.prompt());
            AgentBackend.Turn plan = backend.turns.stream().filter(t -> t.purpose() == AgentBackend.Purpose.DECIDE).findFirst().orElseThrow();
            check(plan.system() != null, "the lead still plans with Pointbridge's prompt");
        } finally {
            team.close();
        }
    }

    // ── The session outlives the app ──────────────────────────────────────

    /** A native chat is one long session, so quitting Pointbridge and starting it again continues the same conversation. */
    static void restart(Path project) throws Exception {
        Path workspace = project.resolve("restart");
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<Team.Agent> agents = List.of(new Team.Agent("nat", "Native", "claude", "", "R", "", "", "", false, true));
        List<RunnerHost.Bubble> bubbles = List.of(new RunnerHost.Bubble("b1", "Native", List.of("nat"), List.of(), List.of()));
        host.snapshot = new RunnerHost.Snapshot(agents, bubbles, "b1", project, workspace, false, 0, List.of());
        RunnerTests.AskBackend first = new RunnerTests.AskBackend((t, l, c) -> "hello");
        TeamRunner before = new TeamRunner(host, first, 4, 3);
        try {
            before.sendToAgent("nat", "Hi");
            check(before.awaitIdle(30_000), "the first turn ran");
            check(first.turns.getFirst().resume() == null, "the first turn starts the session");
        } finally {
            before.close();
        }
        Properties saved = new Properties();
        try (var r = Files.newBufferedReader(workspace.resolve("chats").resolve("sessions.properties"))) { saved.load(r); }
        check(saved.values().stream().anyMatch(v -> v.toString().contains("s-nat-1")), "the session was written down: " + saved);

        // A new app, the same workspace.
        RunnerTests.AskBackend later = new RunnerTests.AskBackend((t, l, c) -> "hello again");
        TeamRunner after = new TeamRunner(host, later, 4, 3);
        try {
            after.sendToAgent("nat", "Still there?");
            check(after.awaitIdle(30_000), "the turn after the restart ran");
            check("s-nat-1".equals(later.turns.getFirst().resume()), "and continued the session it had: " + later.turns.getFirst().resume());
        } finally {
            after.close();
        }
    }

    // ── Permission and plan cards ─────────────────────────────────────────

    static void permissions(Path project) throws Exception {
        Path rootBefore = HelpDesk.root();
        long waitBefore = HelpDesk.userAskMillis;
        HelpDesk.root(project.resolve("channel-native"));
        HelpDesk.userAskMillis = 60_000;
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<Team.Agent> agents = List.of(new Team.Agent("nat", "Native", "claude", "", "R", "", "", "", false, true));
        List<RunnerHost.Bubble> bubbles = List.of(new RunnerHost.Bubble("b1", "Native", List.of("nat"), List.of(), List.of()));
        host.snapshot = new RunnerHost.Snapshot(agents, bubbles, "b1", project, project.resolve(".pointbridge"), false, 0, List.of());
        BlockingQueue<String> answers = new LinkedBlockingQueue<>();
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> {
            // The CLI asks about a command, a plan and then the same command again.
            ask(l, answers, new AgentBackend.Permission("Bash", "Run rm -rf build", "rm -rf build"));
            ask(l, answers, new AgentBackend.Permission("ExitPlanMode", "Start building the plan it wrote", "1. Do the thing"));
            ask(l, answers, new AgentBackend.Permission("Bash", "Run ls", "ls"));
            return "done";
        });
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        try {
            Thread answerer = Thread.ofVirtual().start(() -> {
                try {
                    RunnerHost.Ask first = QuestionTests.waitForQuestion(host, 20_000);
                    check(first != null && "Bash".equals(first.header()), "a tool the CLI wants is put to you: " + first);
                    check(first.options().size() == 3 && first.options().getFirst().label().equals(HelpDesk.ALLOW), "allow, always or deny: " + first.options());
                    check(first.question().contains("rm -rf build"), "the card shows what would run: " + first.question());
                    check(team.answerQuestion(first.id(), List.of(HelpDesk.DENY), null) == null, "the answer is taken");

                    RunnerHost.Ask plan = QuestionTests.waitForQuestion(host, 20_000);
                    check(plan != null && HelpDesk.PLAN_HEADER.equals(plan.header()), "a plan asks its own way: " + plan);
                    check(plan.options().size() == 2 && plan.options().getFirst().label().equals(HelpDesk.PLAN_GO), "start building or keep planning: " + plan.options());
                    check(plan.question().contains("1. Do the thing"), "the plan itself is shown: " + plan.question());
                    check(team.answerQuestion(plan.id(), List.of(HelpDesk.PLAN_GO), null) == null, "the plan is accepted");

                    RunnerHost.Ask again = QuestionTests.waitForQuestion(host, 20_000);
                    check(again != null, "the second command asks again: " + again);
                    check(team.answerQuestion(again.id(), List.of(HelpDesk.ALWAYS), null) == null, "allowed for the rest of the chat");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            team.sendToAgent("nat", "Tidy up");
            check(team.awaitIdle(60_000), "the turn finished");
            answerer.join(5_000);
            check("deny".equals(answers.poll(5, TimeUnit.SECONDS)), "Deny refuses the tool call");
            check("allow".equals(answers.poll(5, TimeUnit.SECONDS)), "Start building allows the plan to end");
            check("allow-always".equals(answers.poll(5, TimeUnit.SECONDS)), "Always allows it and remembers");

            // Asked again in the same chat, the remembered tool doesn't bother the user.
            backend.script = (t, l, c) -> {
                ask(l, answers, new AgentBackend.Permission("Bash", "Run ls -la", "ls -la"));
                return "done";
            };
            team.sendToAgent("nat", "Again");
            check(team.awaitIdle(30_000), "the second turn finished");
            check("allow".equals(answers.poll(5, TimeUnit.SECONDS)), "the remembered allow answers by itself");
            check(host.asks.values().stream().noneMatch(RunnerHost.Ask::open), "and asked nothing: " + host.asks.values());
        } finally {
            team.close();
            HelpDesk.userAskMillis = waitBefore;
            HelpDesk.root(rootBefore);
        }
    }

    /** Asks through the listener the way LiveSession does, and records the decision. */
    static void ask(AgentBackend.Listener l, BlockingQueue<String> answers, AgentBackend.Permission p) {
        CountDownLatch done = new CountDownLatch(1);
        boolean asked = l.permission(p, (allow, always, reason) -> {
            answers.add(allow ? (always ? "allow-always" : "allow") : "deny");
            done.countDown();
        });
        check(asked, "a native turn can ask: " + p);
        try {
            check(done.await(30, TimeUnit.SECONDS), "the answer came back: " + p);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
