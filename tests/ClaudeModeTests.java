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
            remote(project);
        } finally {
            Attachments.deleteTree(project);
        }
        System.out.println("PASS: Claude mode — sessions as native agents, the plain claude command line, the mode and sessions "
                + "across a restart, no coordination turn, per-session folders, permission and plan cards, switching modes "
                + "without touching the team, both modes' chats kept, and the phone's mode, session and folder endpoints");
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
        check(agent.model().isEmpty() && agent.effort().isEmpty() && agent.args().isEmpty(), "and nothing Pointbridge chose for it: " + agent);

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
            check(Json.list(rig.json(rig.get("/v1/state")), "sessions").size() == 1, "and is gone from the snapshot");
            check(first != null && Json.bool(rig.json(rig.post("/v1/mode", "{\"mode\":\"team\"}")), "ok"), "and the phone can switch back");
            check("team".equals(Json.str(rig.json(rig.get("/v1/state")), "mode")), "to the team it had");
        }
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
