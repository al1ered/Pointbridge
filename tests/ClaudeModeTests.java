import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Claude mode: a project that is a list of Claude Code sessions instead of a team. Each session is {@code claude} running
 * in a folder the user picked, so what the user typed reaches the CLI as written, no wrapper flag is added, the session
 * runs where it was bound, the mode and the sessions survive a restart, permission and plan cards still work — and
 * nothing that would cost a token for coordination (planning, routing, reports, consults) can start.
 *
 * <p>The cost of the mode is the cost of the CLI, so the checks that matter most here are the negative ones.
 */
public class ClaudeModeTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("pointbridge-claude-");
        try {
            model();
            commandLine(project);
            persistence(project);
            noCoordination(project);
            directories(project);
            permissions(project);
            modeSwitch(project);
            chatKeys(project);
            closedSessions(project);
            reopenResumes(project);
            lostResume(project);
            attaching(project);
            terminals(project);
            statusLine();
            continuingFollowsTheView(project);
            historyLoads(project);
            commandReachesTheChat();
            remote(project);
        } finally {
            Attachments.deleteTree(project);
        }
        System.out.println("PASS: Claude mode — a session is a terminal running its command, what it is doing read off that terminal, sessions as native agents, the plain claude command line, the mode and sessions "
                + "across a restart, no coordination turn, per-session folders, permission and plan cards, switching modes "
                + "without touching the team, both modes' chats kept, closing that keeps the session and its chat, reopening "
                + "that resumes the CLI conversation, a lost one starting fresh with a note, deleting for good, continuing a "
                + "conversation the CLI already has, and the phone's mode, session and folder endpoints");
    }

    // ── Sessions are native Claude agents ─────────────────────────────────

    static void model() {
        ClaudeSessions sessions = new ClaudeSessions();
        check(!sessions.on() && sessions.isEmpty(), "a project starts in Team mode with no sessions");
        ClaudeSessions.Session first = sessions.first();
        check(sessions.sessions().size() == 1 && first.name().equals("Claude"), "Claude mode always has one session to type into");
        Team.Agent agent = first.agent();
        check(agent.nativeClaude(), "a session is a native Claude agent");
        check(agent.role().isEmpty() && agent.parent().isEmpty() && !agent.routes(), "with no role, no manager and no routing: " + agent);
        check(agent.model().isEmpty() && agent.effort().isEmpty(), "and no model or effort Pointbridge chose: " + agent);
        // What it DOES carry is the session's own command line, which by default is the one the user asked
        // for in a terminal: claude --dangerously-skip-permissions. The chat runs what the command says.
        check(agent.args().equals("--dangerously-skip-permissions"), "the command's own flags, and only those: " + agent.args());

        ClaudeSessions.Session second = sessions.add("Claude", "");
        check(second.name().equals("Claude 2"), "a repeated name gets a number: " + second.name());
        check(sessions.rename(second.id(), "Docs").name().equals("Docs"), "sessions can be renamed");
        check(sessions.byId(second.id()).name().equals("Docs"), "and the list holds the new name");
        check(sessions.close(second.id()) && sessions.sessions().size() == 1, "and closed");
        check(!sessions.close("nobody"), "closing what isn't there does nothing");

        check(ClaudeSessions.refuse("") == null, "a blank folder follows the project");
        check(ClaudeSessions.refuse("/definitely/not/here") != null, "a folder that isn't there is refused");
        check(ClaudeSessions.refuse(System.getProperty("user.home")) == null, "any readable folder is allowed");
    }

    // ── The command line is the CLI's own ─────────────────────────────────

    static void commandLine(Path project) {
        ClaudeSessions sessions = new ClaudeSessions();
        Team.Agent agent = sessions.first().agent();
        List<String> cmd = CliAgent.claudeCommand(new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, null, "/context", project, true));
        check(!cmd.contains("--append-system-prompt"), "no system prompt: " + cmd);
        check(!cmd.contains("--permission-mode") && !cmd.contains("--allowedTools") && !cmd.contains("--disallowedTools"), "no permission mode or tool lists: " + cmd);
        check(!cmd.contains("--model") && !cmd.contains("--effort"), "no model or effort of Pointbridge's choosing: " + cmd);
        check(!cmd.contains("--settings") && !cmd.contains("--strict-mcp-config"), "none of Pointbridge's settings: " + cmd);
        check(CliAgent.input(new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, null, "/context", project, true)).equals("/context"),
                "what the user typed is what the CLI gets");

        // A model the user picked for this session does apply.
        ClaudeSessions.Session chosen = sessions.first().with("haiku", "high", "--dangerously-skip-permissions");
        List<String> own = CliAgent.claudeCommand(new AgentBackend.Turn(chosen.agent(), AgentBackend.Purpose.CHAT, null, "hi", project, true));
        check(own.contains("--model") && own.contains("haiku") && own.contains("--effort") && own.contains("high"), "the user's own choices apply: " + own);
        check(own.contains("--dangerously-skip-permissions"), "and the arguments they wrote: " + own);

        // Budget mode rewrites wrapped Claude turns; a session is the CLI as set up, so it is left alone.
        Team.Agent opus = new ClaudeSessions.Session("s", "S", "", "opus", "ultracode", "", 0).agent();
        AgentBackend.Turn turn = new AgentBackend.Turn(opus, AgentBackend.Purpose.CHAT, null, "hi", project, true);
        check(TeamRunner.budgeted(turn, true) == turn, "Budget mode doesn't swap a session's model or thinking");
    }

    // ── The mode and its sessions survive a restart ───────────────────────

    static void persistence(Path project) throws Exception {
        Path file = project.resolve("workspace").resolve("claude.properties");
        ClaudeSessions sessions = new ClaudeSessions();
        sessions.setOn(true);
        ClaudeSessions.Session a = sessions.add("Main", "");
        ClaudeSessions.Session b = sessions.add("Docs", project.toString());
        sessions.replace(b.with("haiku", "", "--verbose"));
        sessions.save(file);

        ClaudeSessions back = new ClaudeSessions();
        back.load(file);
        check(back.on(), "the project reopens in Claude mode");
        check(back.sessions().size() == 2, "both sessions are back: " + back.sessions());
        check(back.byId(a.id()).name().equals("Main") && back.byId(a.id()).dir().isEmpty(), "the first follows the project");
        check(back.byId(b.id()).dir().equals(project.toString()), "the second keeps its own folder");
        check(back.byId(b.id()).model().equals("haiku") && back.byId(b.id()).args().equals("--verbose"), "with the model and arguments it was given");
        check(back.byId(a.id()).id().equals(a.id()), "ids are kept, so each session finds its chat again");

        ClaudeSessions missing = new ClaudeSessions();
        missing.load(project.resolve("no-such-file.properties"));
        check(!missing.on() && missing.isEmpty(), "a project that was never in Claude mode loads as a team");
    }

    // ── No coordination turn, ever ────────────────────────────────────────

    /** Three sessions side by side: a message starts one chat turn for one session and nothing else. */
    static void noCoordination(Path project) throws Exception {
        ClaudeSessions sessions = new ClaudeSessions();
        sessions.setOn(true);
        sessions.add("One", "");
        sessions.add("Two", "");
        sessions.add("Three", "");
        List<Team.Agent> agents = sessions.agents();
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<RunnerHost.Bubble> bubbles = new ArrayList<>();
        for (Team.Agent a : agents) bubbles.add(new RunnerHost.Bubble("b-" + a.id(), a.name(), List.of(a.id()), List.of(), List.of()));
        host.snapshot = new RunnerHost.Snapshot(agents, bubbles, bubbles.getFirst().id(), project, project.resolve(".pointbridge"), false, 0, List.of());
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> "done");
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        try {
            team.sendToAgent(agents.getFirst().id(), "Round the corners");
            check(team.awaitIdle(30_000), "the session answered");
            check(backend.turns.size() == 1, "one message is one turn: " + backend.turns.size());
            AgentBackend.Turn only = backend.turns.getFirst();
            check(only.purpose() == AgentBackend.Purpose.CHAT, "a chat turn, not a plan: " + only.purpose());
            check(only.agent().id().equals(agents.getFirst().id()), "run by the session the user wrote to");
            check(only.system() == null, "with no system prompt: " + only.system());
            check(only.prompt().equals("Round the corners"), "and the message as typed: " + only.prompt());

            // Even the main bubble — the one a request to the team would plan — holds a single native session.
            backend.turns.clear();
            team.sendToBubble(bubbles.getFirst().id(), "And again");
            check(team.awaitIdle(60_000), "the bubble request ran");
            for (AgentBackend.Turn t : backend.turns) {
                check(t.purpose() != AgentBackend.Purpose.DECIDE && t.purpose() != AgentBackend.Purpose.ROUTE, "no planning or routing turn: " + t.purpose());
                check(t.system() == null, "and nothing of Pointbridge's in any turn: " + t.system());
            }
            check(TeamRunner.router(host.snapshot, host.snapshot.bubble(bubbles.getFirst().id())) == null, "a session never routes");
        } finally {
            team.close();
        }
    }

    // ── A session runs in its own folder ──────────────────────────────────

    static void directories(Path project) throws Exception {
        Path other = Files.createDirectories(project.resolve("elsewhere"));
        ClaudeSessions sessions = new ClaudeSessions();
        ClaudeSessions.Session bound = sessions.add("Elsewhere", other.toString());
        ClaudeSessions.Session following = sessions.add("Here", "");
        check(bound.folder(project).equals(other), "the session's folder is the one it was given");
        check(following.folder(project).equals(project), "a session without one follows the project");
        check(bound.agent().workDir(project).equals(other), "and the agent works there");

        List<Team.Agent> agents = sessions.agents();
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<RunnerHost.Bubble> bubbles = new ArrayList<>();
        for (Team.Agent a : agents) bubbles.add(new RunnerHost.Bubble("b-" + a.id(), a.name(), List.of(a.id()), List.of(), List.of()));
        host.snapshot = new RunnerHost.Snapshot(agents, bubbles, bubbles.getFirst().id(), project, project.resolve(".pointbridge"), false, 0, List.of());
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> "done");
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        try {
            team.sendToAgent(bound.id(), "Where are you?");
            check(team.awaitIdle(30_000), "the bound session answered");
            check(backend.turns.getFirst().dir().equals(other), "the CLI ran in the session's folder: " + backend.turns.getFirst().dir());

            backend.turns.clear();
            team.sendToAgent(following.id(), "And you?");
            check(team.awaitIdle(30_000), "the following session answered");
            check(backend.turns.getFirst().dir().equals(project), "a session without a folder of its own runs in the project: " + backend.turns.getFirst().dir());
        } finally {
            team.close();
        }
    }

    // ── Permission and plan cards reach the chat ──────────────────────────

    static void permissions(Path project) throws Exception {
        Path rootBefore = HelpDesk.root();
        long waitBefore = HelpDesk.userAskMillis;
        HelpDesk.root(project.resolve("channel-claude"));
        HelpDesk.userAskMillis = 60_000;
        ClaudeSessions sessions = new ClaudeSessions();
        ClaudeSessions.Session session = sessions.first();
        List<Team.Agent> agents = sessions.agents();
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<RunnerHost.Bubble> bubbles = List.of(new RunnerHost.Bubble("b1", session.name(), List.of(session.id()), List.of(), List.of()));
        host.snapshot = new RunnerHost.Snapshot(agents, bubbles, "b1", project, project.resolve(".pointbridge"), false, 0, List.of());
        BlockingQueue<String> answers = new LinkedBlockingQueue<>();
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> {
            NativeModeTests.ask(l, answers, new AgentBackend.Permission("Write", "Write src/Ui.java", "src/Ui.java"));
            NativeModeTests.ask(l, answers, new AgentBackend.Permission("ExitPlanMode", "Start building the plan it wrote", "1. Round the corners"));
            return "done";
        });
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        try {
            Thread answerer = Thread.ofVirtual().start(() -> {
                try {
                    RunnerHost.Ask write = QuestionTests.waitForQuestion(host, 20_000);
                    check(write != null && "Write".equals(write.header()), "the tool is put to the user: " + write);
                    check(team.answerQuestion(write.id(), List.of(HelpDesk.ALLOW), null) == null, "and allowed from the chat");
                    RunnerHost.Ask plan = QuestionTests.waitForQuestion(host, 20_000);
                    check(plan != null && HelpDesk.PLAN_HEADER.equals(plan.header()), "a plan asks its own way: " + plan);
                    check(team.answerQuestion(plan.id(), List.of(HelpDesk.PLAN_GO), null) == null, "and is accepted");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            team.sendToAgent(session.id(), "Round the panel corners");
            check(team.awaitIdle(60_000), "the turn finished");
            answerer.join(20_000);
            check("allow".equals(answers.poll(5, TimeUnit.SECONDS)), "the CLI was told the tool is allowed");
            check("allow".equals(answers.poll(5, TimeUnit.SECONDS)), "and that the plan may start");
        } finally {
            team.close();
            HelpDesk.root(rootBefore);
            HelpDesk.userAskMillis = waitBefore;
        }
    }

    // ── Switching modes leaves the other mode alone ───────────────────────

    static void modeSwitch(Path parent) throws Exception {
        ProjectStore store = new ProjectStore(Files.createTempDirectory("pointbridge-claude-data-"));
        Path project = Files.createDirectories(parent.resolve("switching"));
        GpuWorkspace app = ProjectsTests.workspace(store, project);
        String tester = app.addAgent(null, "Tester", "claude", "", "Checks things.", "", "");
        check(tester != null, "the team has an agent of its own");
        int teamSize = app.agents.size();
        app.save();

        check(app.setClaudeMode(true) == null, "the project can switch to Claude mode");
        check(app.claudeMode() && app.sessions().size() == 1, "Claude mode opens with one session");
        check(app.agents.size() == 1 && app.agents.getFirst().nativeClaude(), "and the only agent is that session: " + app.agents);
        String extra = app.newSession("Docs", project.toString());
        check(extra != null && app.sessions().size() == 2, "sessions can be added");
        check(app.agents.stream().allMatch(a -> a.parent().isEmpty()), "no session reports to another: " + app.agents);
        check(app.layout.bubbles.stream().allMatch(b -> b.parents.isEmpty()) && app.layout.peers.isEmpty(),
                "and no bubble controls or talks to another: " + app.layout.bubbles);
        app.save();

        // The team's own files are exactly as they were left.
        List<Team.Agent> saved = Team.load(store.workspace(project).resolve("team.properties"));
        check(saved.size() == teamSize && saved.stream().anyMatch(a -> a.id().equals(tester)), "the team is untouched while away: " + saved);

        check(app.setClaudeMode(false) == null, "and back to Team mode");
        check(!app.claudeMode() && app.agent(tester) != null && app.agents.size() == teamSize, "the team is back as it was: " + app.agents);
        app.save();
        check(app.setClaudeMode(true) == null, "returning to Claude mode");
        check(app.sessions().size() == 2 && app.session(extra) != null, "finds the sessions where they were left");

        // A restart reads the mode back.
        app.save();
        GpuWorkspace again = ProjectsTests.workspace(store, project);
        check(again.claudeMode() && again.sessions().size() == 2, "a new start opens in Claude mode with its sessions");
        check(again.agents.size() == 2 && again.agents.stream().allMatch(Team.Agent::nativeClaude), "which are the agents it runs: " + again.agents);

        check(again.closeSession(again.sessions().getFirst().id()) == null, "a session can be closed");
        check(again.sessions().size() == 1, "and is gone");

        // Sessions edited from the phone while the team is showing (the endpoints work in both modes) must not reach it.
        check(again.setClaudeMode(false) == null, "back to the team once more");
        List<Team.Agent> showing = List.copyOf(again.agents);
        check(again.renameSession(again.sessions().getFirst().id(), "From the phone") == null, "a session can be renamed from Team mode");
        check(again.agents.equals(showing) && !again.claudeMode(), "and the team on the canvas is untouched: " + again.agents);
        check(again.closeSession(again.sessions().getFirst().id()) == null, "and closed");
        check(again.agents.equals(showing), "still untouched: " + again.agents);
        again.save();
        List<Team.Agent> onDisk = Team.load(store.workspace(project).resolve("team.properties"));
        check(onDisk.stream().anyMatch(a -> a.id().equals(tester)), "and the saved team is still the team: " + onDisk);
    }

    // ── A session is a terminal running its command ──────────────────────

    /**
     * What Claude mode actually does now: start the session's command in a terminal, in its folder, and nothing else.
     * The command is the user's to edit, the shell stays after it ends, and the terminal is remembered across a restart.
     */
    static void terminals(Path parent) throws Exception {
        ProjectStore store = new ProjectStore(Files.createTempDirectory("pointbridge-claude-term-"));
        Path project = Files.createDirectories(parent.resolve("terminals"));
        GpuWorkspace app = ProjectsTests.workspace(store, project);
        check(app.setClaudeMode(true) == null, "the project switches to Claude mode");
        ClaudeSessions.Session session = app.sessions().getFirst();
        check(session.command().equals(ClaudeSessions.DEFAULT_COMMAND), "a session runs claude itself: " + session.command());
        check(ClaudeSessions.DEFAULT_COMMAND.equals("claude --dangerously-skip-permissions"), "which is the command a terminal would run");

        // The command of a project written before terminals: what the old fields put on the command line.
        check(ClaudeSessions.commandOf("opus", "ultracode", "--add-dir /tmp").equals("claude --model opus --effort ultracode --add-dir /tmp"),
                "an older session keeps the command line it had: " + ClaudeSessions.commandOf("opus", "ultracode", "--add-dir /tmp"));
        check(ClaudeSessions.commandOf("", "", "").equals(ClaudeSessions.DEFAULT_COMMAND), "and one with nothing set runs plain claude");

        app.terminals.shellOverride = List.of("/bin/sh");
        try {
            check(app.setSessionCommand(session.id(), "printf pointbridge-ready") == null, "the command is the user's to change");
            check(app.sessionTerminal(session.id(), false) == null, "nothing starts until the session is opened");
            Terminals.Session shell = app.sessionTerminal(session.id(), true);
            check(shell != null, "opening the session starts its terminal");
            check(shell.startDir.equals(project), "in the session's folder: " + shell.startDir);
            check(app.session(session.id()).terminal().equals(shell.id), "and the session remembers which terminal it is");
            check(app.sessionTerminal(session.id(), true) == shell, "opening it again finds the one it has");

            String screen = awaitText(shell, "pointbridge-ready");
            check(screen != null, "the command runs in it: " + screen);
            check(shell.running(), "and the shell stays after it ends, so the conversation is still there");

            String was = shell.id;
            check(app.restartSessionTerminal(session.id()) == null, "the command can be run again");
            Terminals.Session next = app.sessionTerminal(session.id(), false);
            check(next != null && !next.id.equals(was), "in a new terminal: " + (next == null ? "none" : next.id));
            check(app.terminals.get(was) == null, "and the old one is gone");

            // A restart finds the terminal again, because the binding is saved with the session.
            app.save();
            GpuWorkspace again = ProjectsTests.workspace(store, project);
            check(again.claudeMode(), "the project opens in Claude mode");
            check(again.session(session.id()).command().equals("printf pointbridge-ready"), "with the command it was given");
            check(again.session(session.id()).terminal().equals(next.id), "and the terminal it was bound to: " + again.session(session.id()).terminal());
        } finally {
            app.terminals.closeAll();
            app.terminals.shellOverride = null;
        }
    }

    /**
     * Carrying a conversation on, and starting a fresh one, do what the VIEW needs — and in chats that
     * means no terminal is started at all. Opening a chat and landing in a terminal nobody asked for is
     * the whole reason this is a test.
     */
    static void continuingFollowsTheView(Path parent) throws Exception {
        ProjectStore store = new ProjectStore(Files.createTempDirectory("pointbridge-claude-view-"));
        Path project = Files.createDirectories(parent.resolve("views"));
        GpuWorkspace app = ProjectsTests.workspace(store, project);
        app.execution = new TeamRunner(app);
        check(app.setClaudeMode(true) == null, "the project switches to Claude mode");
        check(!app.sessionsAreTerminals(), "and sessions are chats by default");
        String id = app.sessions().getFirst().id();
        app.terminals.shellOverride = List.of("/bin/sh");
        try {
            check(app.continueConversation(id, "cli-conversation-1") == null, "a chat carries a conversation on");
            check("cli-conversation-1".equals(app.cliSessionOf(id)), "by pointing itself at it: " + app.cliSessionOf(id));
            check(app.terminalOfSession(id) == null, "and NOT by opening a terminal");

            check(app.startFreshConversation(id) == null, "a chat can start a new conversation");
            check(app.cliSessionOf(id) == null, "which is the one it forgets: " + app.cliSessionOf(id));
            check(app.terminalOfSession(id) == null, "still with no terminal anywhere");

            // Terminals: the same two actions, now as the terminal things they are.
            app.setSessionView(ClaudeSessions.TERMINAL);
            check(app.sessionsAreTerminals(), "the project can show terminals instead");
            check(app.continueConversation(id, "cli-conversation-2") == null, "a terminal carries one on by resuming");
            Terminals.Session shell = app.terminalOfSession(id);
            check(shell != null, "which does open a terminal");
            check(app.startFreshConversation(id) == null, "and a fresh one runs the command again");
            check(app.terminalOfSession(id) != shell, "in a new terminal: " + app.terminalOfSession(id));
        } finally {
            app.terminals.closeAll();
            app.terminals.shellOverride = null;
        }
    }

    /**
     * Continuing a conversation puts THAT CONVERSATION in the chat. An empty box and a note saying the
     * history lives in the CLI is not continuing anything you can read.
     */
    static void historyLoads(Path parent) throws Exception {
        Path project = Files.createDirectories(parent.resolve("history"));
        Path root = Files.createDirectories(parent.resolve("store"));
        Path dir = Files.createDirectories(root.resolve(ClaudeStore.slug(project)));
        // A transcript as the CLI writes one: turns, tool results with no text, and its own bookkeeping.
        String id = "11111111-2222-3333-4444-555555555555";
        Files.writeString(dir.resolve(id + ".jsonl"), String.join("\n",
                "{\"type\":\"user\",\"timestamp\":\"2026-09-28T10:00:00.000Z\",\"message\":{\"content\":\"round the panel corners\"}}",
                "{\"type\":\"assistant\",\"timestamp\":\"2026-09-28T10:00:20.000Z\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"hmm\"},{\"type\":\"text\",\"text\":\"Rounded them in Render2D.\"}]}}",
                "{\"type\":\"user\",\"isMeta\":true,\"message\":{\"content\":\"bookkeeping\"}}",
                "{\"type\":\"user\",\"timestamp\":\"2026-09-28T10:01:00.000Z\",\"message\":{\"content\":\"<local-command-caveat>ignore me</local-command-caveat>\"}}",
                "{\"type\":\"user\",\"timestamp\":\"2026-09-28T10:02:00.000Z\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"content\":\"no text here\"}]}}",
                "{\"type\":\"user\",\"timestamp\":\"2026-09-28T10:03:00.000Z\",\"message\":{\"content\":\"and the labels\"}}") + "\n");

        List<ClaudeStore.Past> past = ClaudeStore.history(root, project, id, 60);
        check(past.size() == 3, "only what was actually said comes back: " + past.size());
        check(past.get(0).user() && past.get(0).text().equals("round the panel corners"), "the user's words: " + past.get(0));
        check(!past.get(1).user() && past.get(1).text().equals("Rounded them in Render2D."), "the reply's text, without its thinking: " + past.get(1));
        check(past.get(2).user() && past.get(2).text().equals("and the labels"), "oldest first, newest last: " + past.get(2));
        check(past.get(0).at() < past.get(2).at(), "with their own times");

        // The window keeps the END of a long conversation, which is the part you are continuing.
        List<ClaudeStore.Past> tail = ClaudeStore.history(root, project, id, 2);
        check(tail.size() == 2 && tail.getLast().text().equals("and the labels"), "a limit keeps the last turns: " + tail);
        check(ClaudeStore.history(root, project, "nope", 10).isEmpty(), "a conversation that isn't there reads as nothing");
    }

    /**
     * The command line a session's CHAT runs with. Its command is what runs in a terminal; the chat
     * builds its own line, and for a while it built it without the user's flags — so a session plainly
     * set to {@code claude --dangerously-skip-permissions} sat there asking permission for every tool.
     */
    static void commandReachesTheChat() {
        ClaudeSessions sessions = new ClaudeSessions();
        ClaudeSessions.Session s = sessions.first();
        ClaudeSessions.Session skipping = s;      // the default command is the one the user asked for
        check(skipping.chatArgs().equals("--dangerously-skip-permissions"), "the command's flags are the chat's: " + skipping.chatArgs());
        check(s.running("claude").chatArgs().isEmpty(), "and a bare claude adds nothing of its own: " + s.running("claude").chatArgs());
        Team.Agent agent = skipping.agent();
        check(CliAgent.bypassesPermissions(agent.args()), "so the chat turn skips permissions too");
        AgentBackend.Turn turn = new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, null, "hi", Path.of("."), true);
        List<String> live = CliAgent.liveFlags(turn);
        check(!live.contains("--permission-prompt-tool"), "and is given nowhere to ask, since it never will: " + live);
        check(CliAgent.claudeCommand(turn).contains("--dangerously-skip-permissions"), "the flag is on the command line: " + CliAgent.claudeCommand(turn));

        // A command running something else entirely can't be a chat's command line; its flags are left alone.
        check(s.running("fish -lc 'claude --foo'").chatArgs().isEmpty(), "a command that isn't claude adds nothing");
        check(s.running("/usr/local/bin/claude --model opus").chatArgs().equals("--model opus"), "a full path is still claude");

        // The permission mode is a flag either way, and never doubled when the command already says one.
        ClaudeSessions.Session planning = s.running("claude").asking(ClaudeSessions.PLAN);
        check(planning.chatArgs().equals("--permission-mode plan"), "the mode reaches the chat: " + planning.chatArgs());
        check(planning.running("claude --dangerously-skip-permissions").chatArgs().equals("--dangerously-skip-permissions"),
                "a command that already says it wins: " + planning.running("claude --dangerously-skip-permissions").chatArgs());
        check(ClaudeSessions.nextPermission(ClaudeSessions.ASK).equals(ClaudeSessions.ACCEPT_EDITS)
                && ClaudeSessions.nextPermission(ClaudeSessions.BYPASS).equals(ClaudeSessions.ASK), "the cycle goes round");
    }

    /** The session's screen, once {@code wanted} shows on it (or null after a moment). */
    private static String awaitText(Terminals.Session shell, String wanted) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            String text = TerminalSessionTests.screen(shell);
            if (text.contains(wanted)) return text;
            shell.awaitChange(-1, 100);
        }
        return null;
    }

    // ── What a session is doing, read off its own screen ─────────────────

    /**
     * The bubbles show what each session is doing, and what they show is the CLI's own status line —
     * the text already on the terminal. Nothing is sent to it and nothing is parsed out of the
     * conversation, so this is a string test and that is the whole of it.
     */
    static void statusLine() {
        check(ClaudeSessions.working("\u273b Cerebrating\u2026 (7s \u00b7 \u2191 1.4k tokens \u00b7 esc to interrupt)")
                .equals("Cerebrating\u2026 7s"), "the verb and how long it has been at it: " + ClaudeSessions.working("\u273b Cerebrating\u2026 (7s \u00b7 esc to interrupt)"));
        check(ClaudeSessions.working("\u2733 Herding\u2026 (1m 12s \u00b7 \u2193 2.1k tokens \u00b7 esc to interrupt)")
                .equals("Herding\u2026 1m 12s"), "minutes read as well as seconds");
        // No bracket, or nothing in it but the hint: the verb alone, never the hint.
        check(ClaudeSessions.working("\u273b Simmering\u2026 esc to interrupt").equals("Simmering\u2026"), "no bracket, no duration");
        check(ClaudeSessions.working("\u00b7 Waiting for API response\u2026 (esc to interrupt)")
                .equals("Waiting for API response\u2026"), "a bracket holding only the hint");
        check(ClaudeSessions.working("(3s)").equals("Working"), "and something unrecognisable still says something");

        // A whole screen: the working line is found wherever it sits, and an idle one says nothing.
        TerminalEmulator emu = new TerminalEmulator(60, 6, 50, bytes -> { });
        emu.feed("hello\r\n\u273b Pondering\u2026 (4s \u00b7 esc to interrupt)\r\n");
        check("Pondering\u2026 4s".equals(ClaudeSessions.activity(emu)), "the status line is found on the screen: " + ClaudeSessions.activity(emu));
        TerminalEmulator idle = new TerminalEmulator(60, 6, 50, bytes -> { });
        idle.feed("\u23f5\u23f5 bypass permissions on (shift+tab to cycle)\r\n");
        check(ClaudeSessions.activity(idle) == null, "an idle session is not \"doing\" anything: " + ClaudeSessions.activity(idle));
        TerminalEmulator asking = new TerminalEmulator(60, 6, 50, bytes -> { });
        asking.feed("Do you want to run this command?\r\n");
        check("Waiting for you".equals(ClaudeSessions.activity(asking)), "a question it cannot answer alone says so");
    }

    // ── What the phone talks to (REMOTE.md, Claude mode) ─────────────────

    static void remote(Path project) throws Exception {
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            Map<String, Object> state = rig.json(rig.get("/v1/state"));
            check("team".equals(Json.str(state, "mode")), "a project starts as a team: " + Json.str(state, "mode"));
            check(RemoteServer.CAPS.contains("claudeMode"), "the phone is told this desktop has the mode: " + RemoteServer.CAPS);

            check(Json.bool(rig.json(rig.post("/v1/mode", "{\"mode\":\"claude\"}")), "ok"), "the phone can switch the mode");
            state = rig.json(rig.get("/v1/state"));
            check("claude".equals(Json.str(state, "mode")), "and the snapshot says so");
            List<Object> sessions = Json.list(state, "sessions");
            check(sessions.size() == 1, "with the project's sessions: " + sessions);
            check(project.getFileName() != null, "the project has a name");
            String first = Json.strOr(sessions.getFirst(), null, "id");
            check(Json.strOr(sessions.getFirst(), null, "folder") != null, "each says the folder it runs in");
            check(Json.list(state, "team", "agents").size() == 1, "an older phone sees the session as a native agent");
            // The phone draws the same workspace the PC does, off these two lists: a bubble per session,
            // each with a position to sit at. Without them its canvas would come up empty in Claude mode.
            List<Object> bubbles = Json.list(state, "team", "bubbles");
            check(bubbles.size() == 1, "and a bubble per session for the phone's canvas: " + bubbles);
            check(Json.strOr(bubbles.getFirst(), null, "name") != null, "each bubble is named");
            Object agent0 = Json.list(state, "team", "agents").getFirst();
            check(Json.strOr(agent0, null, "id").equals(first), "the agent on the canvas IS the session");
            check(!Double.isNaN(Json.num(agent0, "x")) && !Double.isNaN(Json.num(agent0, "y")),
                    "with somewhere to sit: " + agent0);

            Map<String, Object> made = rig.json(rig.post("/v1/session/new", "{\"name\":\"Docs\",\"dir\":\"" + project + "\"}"));
            check(Json.bool(made, "ok") && Json.str(made, "data", "id") != null, "a session can be made with a folder: " + made);
            String id = Json.str(made, "data", "id");
            check(Json.bool(rig.json(rig.post("/v1/session/update", "{\"id\":\"" + id + "\",\"name\":\"Notes\",\"model\":\"haiku\"}")), "ok"), "and renamed and given a model");
            state = rig.json(rig.get("/v1/state"));
            Object renamed = Json.list(state, "sessions").get(1);
            check("Notes".equals(Json.strOr(renamed, null, "name")) && "haiku".equals(Json.strOr(renamed, null, "model")), "which the phone sees: " + renamed);
            check(project.toString().equals(Json.strOr(renamed, null, "dir")), "with the folder it was given: " + renamed);

            Map<String, Object> bad = rig.json(rig.post("/v1/session/update", "{\"id\":\"" + id + "\",\"dir\":\"/definitely/not/here\"}"));
            check(!Json.bool(bad, "ok") && Json.str(bad, "error") != null, "a folder that isn't there is refused: " + bad);

            Map<String, Object> folders = rig.json(rig.get("/v1/folders?path=" + project.getParent()));
            check(Json.list(folders, "entries").stream().anyMatch(e -> project.getFileName().toString().equals(Json.strOr(e, null, "name"))),
                    "the folder picker lists folders outside the project: " + folders);
            check(Json.str(folders, "parent") != null && Json.str(folders, "home") != null, "and says where up and home are");

            check(Json.bool(rig.json(rig.post("/v1/session/close", "{\"id\":\"" + id + "\"}")), "ok"), "a session can be closed");
            state = rig.json(rig.get("/v1/state"));
            check(Json.list(state, "sessions").size() == 1, "and leaves the open list");
            List<Object> closed = Json.list(state, "closedSessions");
            check(closed.size() == 1 && id.equals(Json.strOr(closed.getFirst(), null, "id")), "but the phone still sees it in Closed: " + closed);
            check("Notes".equals(Json.strOr(closed.getFirst(), null, "name")) && Json.num(closed.getFirst(), "closedAt") > 0,
                    "with its name and when it was closed: " + closed.getFirst());

            // The conversations Claude Code already has for that folder (read-only), so the phone can offer to continue one.
            Map<String, Object> offers = rig.json(rig.get("/v1/session/conversations?id=" + id));
            check(Json.str(offers, "folder") != null && Json.at(offers, "conversations") != null, "the phone can list them: " + offers);
            check(rig.get("/v1/session/conversations?id=nobody").statusCode() == 404, "an unknown session has none");

            check(Json.bool(rig.json(rig.post("/v1/session/reopen", "{\"id\":\"" + id + "\"}")), "ok"), "a closed session can be reopened");
            state = rig.json(rig.get("/v1/state"));
            check(Json.list(state, "sessions").size() == 2 && Json.list(state, "closedSessions").isEmpty(), "and is open again: " + state.get("sessions"));
            check(!Json.bool(rig.json(rig.post("/v1/session/delete", "{\"id\":\"" + id + "\"}")), "ok"), "an open session can't be deleted");
            check(Json.bool(rig.json(rig.post("/v1/session/close", "{\"id\":\"" + id + "\"}")), "ok"), "closing it again");
            check(Json.bool(rig.json(rig.post("/v1/session/delete", "{\"id\":\"" + id + "\"}")), "ok"), "then deleting it for good");
            state = rig.json(rig.get("/v1/state"));
            check(Json.list(state, "sessions").size() == 1 && Json.list(state, "closedSessions").isEmpty(), "leaves nothing: " + state.get("closedSessions"));
            check(first != null && Json.bool(rig.json(rig.post("/v1/mode", "{\"mode\":\"team\"}")), "ok"), "and the phone can switch back");
            check("team".equals(Json.str(rig.json(rig.get("/v1/state")), "mode")), "to the team it had");
        }
    }

    // ── Closing keeps the session; only Delete for good removes it ───────

    static void closedSessions(Path parent) throws Exception {
        ClaudeSessions sessions = new ClaudeSessions();
        sessions.setOn(true);
        ClaudeSessions.Session keep = sessions.add("Main", "");
        ClaudeSessions.Session going = sessions.add("Docs", "");
        check(sessions.close(going.id()), "a session closes");
        check(sessions.sessions().size() == 1 && sessions.byId(going.id()) == null, "and leaves the open list");
        check(sessions.closed().size() == 1, "but is kept: " + sessions.closed());
        ClaudeSessions.Closed was = sessions.closed().getFirst();
        check(was.session().name().equals("Docs") && was.closedAt() > 0, "with its name and when it was closed: " + was);
        check(sessions.add("Docs", "").name().equals("Docs 2"), "a closed name isn't handed out again");

        Path file = parent.resolve("workspace").resolve("closed.properties");
        sessions.save(file);
        ClaudeSessions back = new ClaudeSessions();
        back.load(file);
        check(back.closed().size() == 1 && back.closedById(going.id()) != null, "the closed list survives a restart: " + back.closed());
        check(back.closedById(going.id()).closedAt() == was.closedAt(), "with when it was closed");
        check(back.sessions().size() == 2 && back.byId(keep.id()) != null, "beside the open ones");

        ClaudeSessions.Session reopened = back.reopen(going.id());
        check(reopened != null && reopened.id().equals(going.id()), "reopening keeps the id, so the chat and the CLI session come back");
        check(back.closed().isEmpty() && back.byId(going.id()) != null, "and it is open again");
        check(back.reopen("nobody") == null && !back.forget("nobody"), "neither works on a session that isn't there");
        check(back.close(going.id()) && back.forget(going.id()), "and a closed session can be deleted for good");
        check(back.closed().isEmpty() && back.byId(going.id()) == null, "after which nothing is left of it");

        // Through the workspace: the chat is kept on close, comes back on reopen, and goes only on delete.
        ProjectStore store = new ProjectStore(Files.createTempDirectory("pointbridge-claude-closed-"));
        Path project = Files.createDirectories(parent.resolve("closing"));
        GpuWorkspace app = ProjectsTests.workspace(store, project);
        check(app.setClaudeMode(true) == null, "into Claude mode");
        String id = app.sessions().getFirst().id();
        String key = Conversations.agentKey(id);
        app.postMessage(key, "user", "the thing we were doing", Conversations.Kind.TEXT);
        check(app.closeSession(id) == null, "the session closes");
        check(app.sessions().stream().noneMatch(x -> x.id().equals(id)), "it leaves the list");
        check(app.closedSessions().stream().anyMatch(c -> c.session().id().equals(id)), "and joins Closed: " + app.closedSessions());
        check(app.conversations.thread(key).messages.size() == 1, "its chat is still here");
        app.save();
        app.saveChats();
        GpuWorkspace again = ProjectsTests.workspace(store, project);
        check(again.closedSessions().size() == 1, "a restart finds the closed session: " + again.closedSessions());
        check(again.conversations.thread(key).messages.size() == 1, "with its conversation, not deleted: " + again.conversations.thread(key).messages);
        check(again.reopenSession(id) == null, "it reopens");
        check(again.sessions().stream().anyMatch(x -> x.id().equals(id)) && again.closedSessions().isEmpty(), "back in the list");
        check(again.conversations.thread(key).messages.getFirst().text().equals("the thing we were doing"), "with the chat it had");

        check(again.deleteSession(id) != null, "an open session can't be deleted for good");
        check(again.closeSession(id) == null && again.deleteSession(id) == null, "a closed one can");
        check(again.closedSessions().isEmpty() && again.conversations.thread(key).messages.isEmpty(), "and then nothing is left");
        again.save();
        again.saveChats();
        GpuWorkspace third = ProjectsTests.workspace(store, project);
        check(third.closedSessions().isEmpty() && third.conversations.thread(key).messages.isEmpty(), "not after a restart either");
    }

    // ── Reopening continues the CLI conversation ─────────────────────────

    /** The runner records the CLI session per chat; closing and reopening keeps the id, so the next message resumes. */
    static void reopenResumes(Path parent) throws Exception {
        Path project = Files.createDirectories(parent.resolve("resume"));
        Path storage = Files.createDirectories(project.resolve(".pointbridge"));
        ClaudeSessions sessions = new ClaudeSessions();
        sessions.setOn(true);
        ClaudeSessions.Session session = sessions.first();
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        List<RunnerHost.Bubble> bubbles = List.of(new RunnerHost.Bubble("b1", session.name(), List.of(session.id()), List.of(), List.of()));
        host.snapshot = new RunnerHost.Snapshot(sessions.agents(), bubbles, "b1", project, storage, false, 0, List.of());
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> {
            l.session("cli-conversation-1");
            return "done";
        });
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        try {
            team.sendToAgent(session.id(), "first message");
            check(team.awaitIdle(30_000), "the session answered");
            String chatKey = Conversations.agentKey(session.id());
            check("cli-conversation-1".equals(team.chatSession(storage, chatKey, session.id())), "the CLI conversation is remembered");

            check(sessions.close(session.id()) && sessions.reopen(session.id()) != null, "closed and reopened");
            host.snapshot = new RunnerHost.Snapshot(sessions.agents(), bubbles, "b1", project, storage, false, 0, List.of());
            backend.turns.clear();
            team.sendToAgent(session.id(), "carry on");
            check(team.awaitIdle(30_000), "the reopened session answered");
            check("cli-conversation-1".equals(backend.turns.getFirst().resume()),
                    "and the CLI was told to continue the same conversation: " + backend.turns.getFirst().resume());

            // Deleting for good is what forgets it.
            team.setChatSession(storage, chatKey, session.id(), null);
            check(team.chatSession(storage, chatKey, session.id()) == null, "a deleted session's conversation is forgotten");
        } finally {
            team.close();
        }
    }

    // ── A conversation the CLI has lost: fresh, and said out loud ────────

    static void lostResume(Path parent) throws Exception {
        Path dir = Files.createDirectories(parent.resolve("lost-session"));
        Path log = dir.resolve("log.txt");
        Files.writeString(log, "");
        Path sh = StopTests.launcher(dir, "claude", StopTests.FAKE_LOST, Map.of("FAKE_LOG", log.toString()));
        CliAgent agent = new CliAgent(Map.of("claude", sh.toString()));
        Team.Agent session = new ClaudeSessions().first().agent();
        int before = CliAgent.resumeRetries.get();
        StopTests.Heard heard = new StopTests.Heard();
        AgentBackend.Turn turn = new AgentBackend.Turn(session, AgentBackend.Purpose.CHAT, null, "carry on", dir, true, null, List.of(),
                "cli-gone", "carry on");
        String reply = agent.run(turn, heard, new AgentBackend.Cancel());
        check(reply.startsWith("fresh answer"), "a reopened session whose CLI conversation is gone still answers: " + reply);
        check(CliAgent.resumeRetries.get() == before + 1, "it started one fresh conversation instead of failing");
        check(heard.notes.size() == 1 && heard.notes.getFirst().contains("couldn't be continued"), "and the chat says so: " + heard.notes);
        agent.close();
    }

    // ── Continuing a conversation the CLI already has ────────────────────

    /** The CLI's store is read, never written: a stand-in root with two conversations, one of them a plain terminal's. */
    static void attaching(Path parent) throws Exception {
        Path root = Files.createDirectories(parent.resolve("claude-store"));
        Path project = Files.createDirectories(parent.resolve("attaching"));
        Path folder = Files.createDirectories(ClaudeStore.folderFor(root, project));
        long now = System.currentTimeMillis();
        String older = "11111111-2222-3333-4444-555555555555", newer = "66666666-7777-8888-9999-000000000000";
        Files.writeString(folder.resolve(older + ".jsonl"), String.join("\n",
                "{\"type\":\"mode\",\"sessionId\":\"" + older + "\"}",
                "{\"type\":\"user\",\"cwd\":\"" + project + "\",\"timestamp\":\"2026-09-20T10:00:00.000Z\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"fix the snow shader\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}}") + "\n");
        Files.writeString(folder.resolve(newer + ".jsonl"), String.join("\n",
                "{\"type\":\"user\",\"cwd\":\"" + project + "\",\"isMeta\":true,\"message\":{\"content\":\"caveat: this is a meta line\"}}",
                "{\"type\":\"user\",\"cwd\":\"" + project + "\",\"timestamp\":\"2026-09-24T09:00:00.000Z\",\"message\":{\"content\":\"started in a plain terminal\"}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"content\":\"no text here\"}]}}") + "\n");
        Files.setLastModifiedTime(folder.resolve(older + ".jsonl"), java.nio.file.attribute.FileTime.fromMillis(now - 200_000));
        Files.setLastModifiedTime(folder.resolve(newer + ".jsonl"), java.nio.file.attribute.FileTime.fromMillis(now - 1_000));

        List<ClaudeStore.Conversation> found = ClaudeStore.list(root, project, 50);
        check(found.size() == 2, "both conversations are offered: " + found);
        check(found.getFirst().id().equals(newer), "the most recent first: " + found);
        check(found.getFirst().first().equals("started in a plain terminal"), "with the user's opening message, not the CLI's own lines: " + found.getFirst());
        check(found.getFirst().messages() == 4 && !found.getFirst().more(), "and how much was said: " + found.getFirst());
        check(found.get(1).first().equals("fix the snow shader") && found.get(1).started() > 0, "the older one too: " + found.get(1));
        check(ClaudeStore.list(root, parent.resolve("nothing-here"), 50).isEmpty(), "a folder the CLI never ran in offers nothing");
        check(ClaudeStore.slug(Path.of("/home/u/Projects/nil.mod")).equals("-home-u-Projects-nil-mod"), "the CLI's name for a folder: " + ClaudeStore.slug(Path.of("/home/u/Projects/nil.mod")));

        // Through the workspace: the picker lists them and attaching makes the next message continue that conversation.
        ProjectStore store = new ProjectStore(Files.createTempDirectory("pointbridge-claude-attach-"));
        GpuWorkspace app = ProjectsTests.workspace(store, project);
        app.claudeStoreRoot = root;
        app.execution = new TeamRunner(app); // the runner holds which CLI conversation each chat continues
        check(app.setClaudeMode(true) == null, "into Claude mode");
        String id = app.sessions().getFirst().id();
        check(app.attachable(id).size() == 2, "the session can pick from what the CLI has: " + app.attachable(id));
        check(app.attachSession(id, newer) == null, "it takes one");
        check(newer.equals(app.cliSessionOf(id)), "and continues it from the next message: " + app.cliSessionOf(id));
        check(app.conversations.thread(Conversations.agentKey(id)).messages.stream()
                .anyMatch(m -> m.text().contains("Continuing Claude Code conversation " + newer)), "the chat says what it is continuing");
        check(app.attachSession(id, "  ") != null && app.attachSession("nobody", newer) != null, "a blank id or an unknown session is refused");
        app.save();
        GpuWorkspace again = ProjectsTests.workspace(store, project);
        again.claudeStoreRoot = root;
        again.execution = new TeamRunner(again);
        check(newer.equals(again.cliSessionOf(id)), "and a restart still continues it: " + again.cliSessionOf(id));
        ((TeamRunner) app.execution).close();
        ((TeamRunner) again.execution).close();

        Set<String> afterwards = new java.util.TreeSet<>();
        try (var files = Files.list(folder)) { files.forEach(f -> afterwards.add(f.getFileName().toString())); }
        check(afterwards.equals(new java.util.TreeSet<>(Set.of(older + ".jsonl", newer + ".jsonl"))), "nothing was written into the CLI's store: " + afterwards);
    }

    // ── Both modes keep their chats ───────────────────────────────────────

    static void chatKeys(Path parent) throws Exception {
        ProjectStore store = new ProjectStore(Files.createTempDirectory("pointbridge-claude-chats-"));
        Path project = Files.createDirectories(parent.resolve("chats"));
        GpuWorkspace app = ProjectsTests.workspace(store, project);
        app.postMessage(Conversations.agentKey("lead"), "user", "team talk", Conversations.Kind.TEXT);
        app.save();

        check(app.setClaudeMode(true) == null, "into Claude mode");
        String session = app.sessions().getFirst().id();
        app.postMessage(Conversations.agentKey(session), "user", "session talk", Conversations.Kind.TEXT);
        app.save();
        check(app.conversations.thread(Conversations.agentKey("lead")).messages.size() == 1, "a save in Claude mode keeps the team's chats");

        check(app.setClaudeMode(false) == null, "back to Team mode");
        app.save();
        GpuWorkspace again = ProjectsTests.workspace(store, project);
        check(again.conversations.thread(Conversations.agentKey(session)).messages.size() == 1, "and a save in Team mode keeps the session's chat");
        check(again.conversations.thread(Conversations.agentKey("lead")).messages.getFirst().text().equals("team talk"), "the team's chat is there too");
    }
}
