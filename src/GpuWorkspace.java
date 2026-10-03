import org.lwjgl.glfw.*;
import org.lwjgl.opengl.GL;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Native GLFW shell matching the heavywip2 layout: icon rail, project tree, centre view (team
 * bubbles or code), live activity and chats. Owns the team state, the render loop and the
 * callbacks the execution engine uses. Rendering is event-driven and switches to vsynced
 * continuous frames only while something animates.
 */
final class GpuWorkspace {
    enum Center { TEAM, CODE }

    record LogLine(String agentId, String text, double born) {}

    /** One thing an agent did: kind is message, think, read, search, edit, command, task, report, handoff or error. */
    record Activity(String agentId, String kind, String detail, String path, long at, double born) {}

    /**
     * This project's workspace in the data folder (team, bubbles, chats, attachments, run folders; see {@link ProjectStore}).
     * Changes when another project opens. A throwaway folder for the smoke render and demos.
     */
    volatile Path storage;
    /** The data folder (see {@link ProjectStore}); null for the smoke render and demos, which keep nothing. */
    ProjectStore store;
    /** Projects Pointbridge has opened or found (REMOTE.md, Projects). */
    Projects projects;
    /** Code that follows the open project (the symbol index, for one); called after every switch with the new root. */
    final List<java.util.function.Consumer<Path>> projectListeners = new ArrayList<>();
    /** Live activity and output of projects switched away from this session, by project id, restored on return. */
    private final Map<String, List<Object>[]> histories = new HashMap<>();
    /** What the start-up migration from the old .pointbridge did, toasted once the window exists. */
    private String migrationNote;
    List<Team.Agent> agents;
    /** Claude mode: this project's Claude Code sessions, and whether it opens in that mode (see {@link ClaudeSessions}). */
    final ClaudeSessions claude = new ClaudeSessions();
    /** Where Claude Code keeps its own conversations, read-only (tests point this at a stand-in). */
    Path claudeStoreRoot = ClaudeStore.defaultRoot();
    final BubbleLayout layout = new BubbleLayout();
    final LinkedHashSet<String> selection = new LinkedHashSet<>();
    /** Per-agent run state: Thinking, Discussing, Working, Delegated, Waiting, Done, Failed, Stopped. */
    final Map<String, String> statuses = new HashMap<>();
    final Map<String, String> doing = new HashMap<>();
    final Map<String, Double> statusChanged = new HashMap<>();
    final ConcurrentLinkedQueue<Runnable> pending = new ConcurrentLinkedQueue<>();
    /** Shell sessions for the Terminal panel and the phone (instance-wide, not per project). */
    final Terminals terminals = new Terminals(Assets.path("terminal", "pty_host.py"), this::post);
    final List<LogLine> log = new ArrayList<>();
    final List<Activity> activity = new ArrayList<>();
    final Conversations conversations = new Conversations();
    /** This session's agent turns; the chats show them (see AgentProcess). */
    final AgentProcess.Book processes = new AgentProcess.Book();
    /** Questions agents are asking each other right now, by number (see HelpDesk); ended ones leave. */
    final Map<Integer, RunnerHost.Ask> asks = new LinkedHashMap<>();
    /** The latest questions that ended (at most 50), for the canvas's return pulse and the phone's ask events; {@link #askEndedTotal} counts every one. */
    final List<RunnerHost.Ask> askEnded = new ArrayList<>();
    long askEndedTotal;

    /** A question changed (UI thread): open ones are listed, ended ones move to {@link #askEnded}. */
    void askChanged(RunnerHost.Ask ask) {
        if (ask.open()) {
            asks.put(ask.id(), ask);
        } else {
            asks.remove(ask.id());
            askEnded.add(ask);
            askEndedTotal++;
            while (askEnded.size() > 50) askEnded.removeFirst();
        }
        dirty = true;
    }
    String selected, repo = Path.of("").toAbsolutePath().toString(), status = "Ready";
    boolean busy, unsaved;
    /** The plan's five-hour and seven-day usage as the CLIs last reported it (-1: not reported yet), and when the short window resets. */
    int limitFivePct = -1, limitSevenPct = -1;
    /** Budget mode (see {@link #setBudget}); saved with the project's settings. */
    boolean budgetMode;
    /** New Claude agents start in native mode (their chat is a plain Claude Code session). */
    boolean nativeDefault;
    /** Cap a turn's effort by the router's difficulty (see {@link #setEffortFromDifficulty}); saved with the settings. */
    boolean effortFromDifficulty;
    long limitResetsAt;

    /** A CLI reported the account's plan usage (UI thread). */
    void setLimits(int five, int seven, long resetsAt) {
        limitFivePct = five;
        limitSevenPct = seven;
        limitResetsAt = resetsAt;
        dirty = true;
    }
    double runStarted;
    /** Folder the current or last team run worked in (a worktree when runs are isolated). */
    Path runDir;
    boolean runIsolated;
    Execution execution;
    Center center = Center.TEAM;

    long window;
    GpuContext gpu;
    Icons icons;
    Ui ui;
    int logo;
    CanvasView canvas;
    /** Claude mode's centre view: the project's sessions, where the canvas is in Team mode. */
    CodeView code;
    ProjectPanel project;
    LivePanel live;
    ChatPanel chat;
    Overlays overlays;
    /** File, Edit, View… along the top, and the breadcrumbs and caret line along the bottom. */
    MenuBar menuBar;
    StatusBar statusBar;
    /** The phone remote (REMOTE.md); null until the window exists. */
    RemoteServer remote;
    /** Files in chats (see {@link Attachments}): the workspace's attachments folder, or a throwaway folder for the smoke render and demos. */
    Attachments attachments;
    /** Builds of the open project (see {@link BuildRunner}); follows {@code repo}. */
    BuildRunner builds;
    BuildPanel buildPanel;
    TerminalPanel terminalPanel;
    /** Claude mode: the panel that shows the selected session's own terminal, pinned to it (no tabs, no + of its own). */
    TerminalPanel claudeTerminal;
    AttachmentImages images;
    AttachmentViewer viewer;
    private double attachmentsCleanedAt;

    float zoom = 1;
    boolean reducedMotion;
    /** How chats show what agents did: {@link #PROCESS_COLLAPSED}, {@link #PROCESS_EXPANDED} or {@link #PROCESS_HIDDEN}. */
    int processView;
    /**
     * Whether a session's terminal is drawn with Pointbridge's own chrome around it — the toolbar, the
     * resume picker, the CLI's menus as menus — or as a bare screen. Off is the terminal and nothing
     * else, which is the honest fallback when a wrapper ever gets in the way.
     */
    boolean sessionChrome = true;
    /**
     * What a NEW session opens as: Pointbridge's chat, or Claude Code's own terminal. Per session after
     * that — the switch is in the pane's header and in the session's menu, and it is a window, not a
     * mode: the conversation carries over either way.
     */
    String sessionView = ClaudeSessions.CHAT;
    static final int PROCESS_COLLAPSED = 0, PROCESS_EXPANDED = 1, PROCESS_HIDDEN = 2;
    /** Inline AI completion in the code editor (a local Ollama model), the model, and how many lines a suggestion may have. */
    boolean aiCompletion = true;
    String aiModel = InlineCompletion.DEFAULT_MODEL;
    int aiLines = 4;
    /** Team runs work in a fresh git worktree (true) or directly in the project folder. */
    boolean isolateRuns = true;
    /** Discussion rounds per bubble meeting before the lead decides. */
    int discussionRounds = 1;
    /** Team canvas backdrop: LiquidGlass.BACKDROP_GRAVITY (default), BACKDROP_SMOKE, BACKDROP_GRAIN, BACKDROP_CONTOURS or BACKDROP_PLAIN. */
    int backdrop = LiquidGlass.BACKDROP_GRAVITY;
    /** When frames are drawn (see FramePacer); its cap is the Settings frame-rate choice. */
    final FramePacer pacer = new FramePacer();
    /** The saved GPU choice (GpuChoice), applied at the next start. */
    String gpuChoice = GpuChoice.INTEGRATED;
    /** The OpenGL renderer actually drawing, for Settings. */
    String renderer = "";
    private WindowVisibility visibility;

    /** Interface sound level: Sounds.OFF, QUIET or NORMAL. */
    int sounds = Sounds.NORMAL;

    private float windowScale = 1, forcedScale;
    private boolean dirty = true, chatsDirty;
    private double chatsSavedAt;
    private final boolean smoke;
    /** Whether this instance owns the user's terminal registry: it reattaches at start and leaves shells running at quit. */
    private final boolean ownShells;
    /** Team, chats and settings are read from and written to {@link #store}: not for the smoke render or demos. */
    private final boolean persist;
    /**
     * POINTBRIDGE_DEMO=menu: a visible window with the demo team (nothing is saved) that opens and closes bubble
     * context menus on a timer, for screen recordings.
     */
    private final boolean demo = List.of("menu", "tour", "remote").contains(String.valueOf(System.getenv("POINTBRIDGE_DEMO")));
    /**
     * POINTBRIDGE_DEMO=remote: the demo team, chats and activity with the phone remote on loopback (token from
     * POINTBRIDGE_REMOTE_TOKEN, default demo-token) and a simulated run instead of agent CLIs; nothing is saved.
     */
    private final boolean remoteDemo = "remote".equals(System.getenv("POINTBRIDGE_DEMO"));
    private DemoTour.SimulatedRun simulated;
    /** POINTBRIDGE_DEMO=tour: the scripted walkthrough of every panel and transition (see DemoTour). */
    private DemoTour tour;
    private double demoStart = -1;
    private final Map<String, String> outputPartial = new HashMap<>();
    private final boolean debugScale = System.getenv("POINTBRIDGE_DEBUG_SCALE") != null;
    /** A shortcut key that opened a dialog must not also type its character into the new field. */
    private boolean swallowChar;
    private float appliedLimitScale;
    private String lastSizeKey = "";

    GpuWorkspace(boolean smoke) { this(smoke, null, null); }

    /** The hidden smoke render: nothing that reaches outside (AI completion requests) runs. */
    boolean smoke() { return smoke; }

    /**
     * A workspace on {@code dataFolder} opened at {@code project}. Tests pass both to get saving and switching with the
     * smoke render's rules; the app passes neither: the data folder comes from {@link ProjectStore#resolveRoot}, the old
     * .pointbridge in the launch folder is migrated once, and the last opened project opens again.
     */
    GpuWorkspace(boolean smoke, ProjectStore dataFolder, Path project) {
        this.smoke = smoke;
        Map<String, String> env = System.getenv();
        store = dataFolder != null ? dataFolder : !smoke && !demo ? new ProjectStore(ProjectStore.resolveRoot(env)) : null;
        persist = store != null && !demo;
        projects = new Projects(persist ? store.indexFile() : null, ProjectStore.home(env));
        Path start = project;
        if (dataFolder == null && persist) {
            migrateLegacy();
            String chosen = env.get("POINTBRIDGE_PROJECT");
            if (chosen != null && !chosen.isBlank() && Files.isDirectory(Path.of(chosen))) start = Path.of(chosen);
            else start = projects.lastOpened();
        }
        if (start == null) start = Path.of("");
        repo = start.toAbsolutePath().normalize().toString();
        // Only the real app keeps the user's registry of running shells; smoke renders, demos and tests get their own.
        ownShells = persist && dataFolder == null;
        if (!ownShells) terminals.stateDir(temporaryStore().resolve("terminals"));
        storage = persist ? workspaceOrTemporary(projectPath()) : temporaryStore();
        attachments = new Attachments(persist ? storage.resolve("attachments") : temporaryStore());
        builds = new BuildRunner(projectPath(), smoke || demo ? null : Builds.stateDir(System.getenv()), new BuildRunner.Host() {
            public void post(Runnable task) { GpuWorkspace.this.post(task); }
            public void finished(BuildRunner.Result result, BuildRunner.Run run) { buildFinished(result, run); }
        });
        // The smoke render and the phone demo have no real build: shell commands print Gradle-like output instead.
        if (smoke || remoteDemo) builds.useFixed(BuildRunner.demoConfigs());
        if (!persist) {
            demoState();
        } else {
            loadWorkspace();
            projects.opened(projectPath(), System.currentTimeMillis());
        }
        selected = head().id();
        selection.add(selected);
        if (persist && dataFolder == null) discoverProjects();
        if (ownShells) terminals.adopt(); // the shells an earlier Pointbridge left running come back with their screens
    }

    /** The project's workspace, created if needed; a throwaway folder when the data folder can't be written. */
    private Path workspaceOrTemporary(Path project) {
        try {
            return store.ensureWorkspace(project);
        } catch (IOException e) {
            migrationNote = "Couldn't use the data folder " + store.root + " (" + e.getMessage() + "): nothing will be saved this session.";
            return temporaryStore();
        }
    }

    /** Copies the old layout (.pointbridge in the launch folder) into the data folder, once; see {@link ProjectStore#migrate}. */
    private void migrateLegacy() {
        Path launch = Path.of("").toAbsolutePath().normalize();
        try {
            ProjectStore.Migration m = store.migrate(launch.resolve(".pointbridge"), launch);
            if (m.note() != null) {
                System.err.println("Pointbridge: " + m.note());
                if (m.changed()) migrationNote = "Moved this project's team and chats to " + store.root;
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Pointbridge: could not migrate " + launch.resolve(".pointbridge") + ": " + e);
            migrationNote = "Couldn't move the old .pointbridge folder: " + e.getMessage();
        }
    }

    /** Finds project folders under the usual roots off the UI thread, then adds them to the index. */
    private void discoverProjects() {
        Projects index = projects;
        Thread.ofVirtual().name("pointbridge-projects").start(() -> {
            List<Path> found = Projects.discover(index.home());
            post(() -> { if (projects == index) index.setDiscovered(found); });
        });
    }

    /** Reads this workspace's team, bubbles and chats (a missing team is the default one, as on a fresh install). */
    private void loadWorkspace() {
        claude.load(storage.resolve("claude.properties"));
        loadForMode();
        conversations.clear();
        processes.clear();
        terminalRefused.clear();
        conversations.load(storage.resolve("chats"));
    }

    /** The agents and bubbles the open mode works with: the saved team, or this project's Claude sessions. */
    private void loadForMode() {
        layout.clear();
        if (claude.on()) { showSessions(); return; }
        try {
            agents = Team.load(storage.resolve("team.properties"));
            layout.load(storage.resolve("bubbles.properties"), agents);
        } catch (Exception e) {
            agents = Team.defaults();
            layout.clear();
            layout.seed(agents);
            status = e.getMessage();
        }
        agents = layout.syncAgents(agents);
    }

    /** Whether this project is in Claude mode: Claude Code sessions instead of a team (see {@link ClaudeSessions}). */
    boolean claudeMode() { return claude.on(); }

    /**
     * Switches the project between Team and Claude mode. The mode being left is saved first and then re-read from disk on
     * the way back, so neither mode's files can be written with the other's agents.
     */
    String setClaudeMode(boolean on) {
        if (claude.on() == on) return null;
        if (busy || (execution != null && execution.busy())) return "Something is running. Stop it or wait for it to finish before switching modes.";
        try {
            saveWorkspace();
        } catch (IOException e) {
            return "Could not save this project first: " + e.getMessage();
        }
        claude.setOn(on);
        loadForMode();
        center = Center.TEAM;
        if (chat != null) chat.reset();
        if (canvas != null) canvas.projectChanged();
        openChatOfSelection();
        if (remote != null) remote.projectChanged();
        try {
            saveWorkspace();
        } catch (IOException e) {
            if (overlays != null) overlays.toast("Could not save: " + e.getMessage(), Overlays.ERROR);
        }
        return null;
    }

    /** Opens the selected agent's chat (after a mode switch, so the user lands in a conversation they can type into). */
    private void openChatOfSelection() {
        if (selected == null || chat == null) return;
        openChat(Conversations.agentKey(selected));
    }

    // ── Claude mode: sessions ─────────────────────────────────────────────

    /** This project's Claude sessions, oldest first (empty until the project has been in Claude mode). */
    List<ClaudeSessions.Session> sessions() { return claude.sessions(); }

    ClaudeSessions.Session session(String id) { return claude.byId(id); }

    /**
     * Rebuilds the agents and bubbles from the session list, keeping the selection when it still exists. In Team mode the
     * team is what is showing, so nothing is rebuilt: editing sessions from the phone must never put them on the canvas.
     */
    private void sessionsChanged() {
        if (claude.on()) {
            String keep = selected;
            showSessions();
            if (keep != null && claude.byId(keep) != null) { selected = keep; selection.clear(); selection.add(keep); }
        }
        unsaved = true;
        dirty = true;
        if (remote != null) remote.projectChanged();
    }

    /** A new Claude session in {@code folder} ("" follows the project). Returns its id, or null with a toast when refused. */
    String newSession(String name, String folder) {
        String refused = ClaudeSessions.refuse(folder);
        if (refused != null) { if (overlays != null) overlays.toast(refused, Overlays.WARN); return null; }
        ClaudeSessions.Session session = claude.add(name, folder == null ? "" : folder.strip());
        sessionsChanged();
        select(session.id());
        if (claude.on() && sessionsAreTerminals()) focusSessionTerminal(); else openChatOfSelection();
        if (overlays != null) overlays.toast("New session " + session.name(), Overlays.OK);
        return session.id();
    }

    /** Renames a session. Returns why not, or null. */
    String renameSession(String id, String name) {
        if (claude.byId(id) == null) return "There's no such session.";
        if (name == null || name.isBlank()) return "The name is empty.";
        claude.rename(id, name);
        sessionsChanged();
        return null;
    }

    /** Binds a session to another folder ("" follows the project). Refused while it is working. Returns why not, or null. */
    String setSessionDir(String id, String folder) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        String refused = ClaudeSessions.refuse(folder);
        if (refused != null) return refused;
        if (execution != null && execution.agentBusy(id)) return session.name() + " is working. Stop it first.";
        claude.replace(session.in(folder == null ? "" : folder.strip()));
        sessionsChanged();
        return null;
    }

    /** The session's model, effort and extra arguments ("" each for the CLI's own). Returns why not, or null. */
    String setSessionOptions(String id, String model, String effort, String args) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        try {
            CliAgent.splitArgs(args == null ? "" : args);
        } catch (IllegalArgumentException e) {
            return "Extra arguments: " + e.getMessage();
        }
        claude.replace(session.with(model == null ? "" : model.strip(), effort == null ? "" : effort.strip(), args == null ? "" : args.strip()));
        sessionsChanged();
        return null;
    }

    /** New session…: asks for a name and a folder (the project's, unless the user picks another). */
    void newSessionHere() {
        overlays.prompt("New session", "A Claude Code session in a folder you choose.", "Claude", "Create",
                name -> newSession(name, ""));
    }

    /**
     * Picks a folder with the desktop's own chooser (zenity, else Swing) and hands it back on the UI thread. Used for a
     * session's working folder; the project picker has its own path because it also opens the project.
     */
    void pickFolder(String title, String start, java.util.function.Consumer<String> chosen) {
        Thread.ofVirtual().start(() -> {
            String path = null;
            try {
                Process p = new ProcessBuilder("zenity", "--file-selection", "--directory", "--title=" + title, "--filename=" + start + "/")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (p.waitFor() == 0 && !out.isEmpty()) path = out;
            } catch (IOException e) {
                path = swingChooser();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String picked = path;
            post(() -> { if (picked != null) chosen.accept(picked); });
        });
    }

    /**
     * Closes a session: it moves to the Closed list with its name, folder, model, when it was closed and the CLI
     * conversation it was having, and its chat is kept. Nothing is deleted — {@link #deleteSession} does that. Returns
     * why not, or null.
     */
    String closeSession(String id) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        if (execution != null && execution.agentBusy(id)) return session.name() + " is working. Stop it first.";
        claude.close(id);
        conversations.close(Conversations.agentKey(id)); // the tab, not the conversation
        if (claude.on()) {
            selection.remove(id);
            if (id.equals(selected)) selected = null;
        }
        sessionsChanged();
        if (claude.on()) {
            if (selected == null && !agents.isEmpty()) select(agents.getFirst().id());
            openChatOfSelection();
        }
        if (overlays != null) overlays.toast("Closed " + session.name() + " — it's in Closed, reopen it any time", Overlays.OK);
        return null;
    }

    // ── Claude mode: the terminal a session runs in ───────────────────────

    /** Sessions whose terminal failed to start this run, so a frame doesn't try again and again. */
    private final Set<String> terminalRefused = new HashSet<>();

    /**
     * The terminal a session runs in — a real shell running its command ({@code claude --dangerously-skip-permissions}
     * by default) in its folder, with nothing of Pointbridge's added. With {@code start} it is opened when the session
     * has none; otherwise null means "not running". The shell stays after the command ends, so the scrollback and the
     * folder are still there.
     */
    Terminals.Session sessionTerminal(String id, boolean start) { return sessionTerminal(id, start, null); }

    /**
     * The terminal a session runs in whether it is open or closed, or null when it has none. Closing a session leaves its
     * shell running on purpose (the conversation is still there when it is reopened), so the closed list has to be able to
     * show it and end it — in Claude mode there is no other terminal panel to find it in.
     */
    Terminals.Session terminalOfSession(String id) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) {
            ClaudeSessions.Closed was = claude.closedById(id);
            session = was == null ? null : was.session();
        }
        if (session == null || terminals == null || session.terminal().isBlank()) return null;
        return terminals.get(session.terminal());
    }

    /** Ends a session's terminal (open or closed): the shell is hung up and the session forgets it. Returns why not, or null. */
    String endSessionTerminal(String id) {
        Terminals.Session shell = terminalOfSession(id);
        if (shell == null) return "That session has no terminal running.";
        terminals.close(shell.id);
        ClaudeSessions.Session open = claude.byId(id);
        if (open != null) claude.replace(open.inTerminal(""));
        terminalRefused.remove(id);
        saveSessionsQuietly();
        dirty = true;
        return null;
    }

    /** As above, with {@code extra} added to the command this once (a {@code --resume} the user picked). */
    Terminals.Session sessionTerminal(String id, boolean start, String extra) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null || terminals == null) return null;
        Terminals.Session live = session.terminal().isBlank() ? null : terminals.get(session.terminal());
        if (live != null || !start || terminalRefused.contains(id)) return live;
        String refused = terminals.refusal();
        if (refused != null) {
            terminalRefused.add(id);
            if (overlays != null) overlays.toast(refused, Overlays.WARN);
            return null;
        }
        Path folder = session.folder(projectPath());
        if (!Files.isDirectory(folder)) {
            terminalRefused.add(id);
            if (overlays != null) overlays.toast("“" + folder + "” isn't a folder any more — pick another for " + session.name(), Overlays.WARN);
            return null;
        }
        try {
            // The shell outlives the command, so /exit leaves the conversation on screen instead of closing the terminal.
            // The permission mode is the session's, whichever window it runs in — unless the command
            // already says one, in which case the command wins because the user typed it.
            String flag = ClaudeSessions.mentionsPermission(session.command()) ? "" : session.permissionFlag();
            String command = session.command() + (flag.isEmpty() ? "" : " " + flag)
                    + (extra == null || extra.isBlank() ? "" : " " + extra.strip())
                    + "; exec " + terminals.interactiveShell() + " -l";
            Terminals.Session opened = terminals.open(TerminalPanel.CLAUDE_OWNER, 100, 30, folder, command);
            claude.replace(session.inTerminal(opened.id));
            saveSessionsQuietly();
            return opened;
        } catch (IOException e) {
            terminalRefused.add(id);
            if (overlays != null) overlays.toast("Couldn't start " + session.name() + ": " + e.getMessage(), Overlays.ERROR);
            return null;
        }
    }

    /**
     * Starts the session again on a conversation Claude Code already has: the same command with {@code --resume <id>},
     * which is what a terminal would type. Returns why not, or null.
     */
    String continueConversation(String id, String cliId) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        if (cliId == null || cliId.isBlank()) return "That conversation has no id.";
        // How a conversation is carried on depends on what you are looking at. A CHAT points itself at
        // that conversation and carries on typing into it; only a TERMINAL has to be started again with
        // --resume. Doing the terminal's thing while the project is in chats is what dragged people into
        // a terminal they had not asked for.
        if (!sessionsAreTerminals()) {
            String refused = attachSession(id, cliId);
            if (refused == null) openChat(Conversations.agentKey(id));
            return refused;
        }
        return restartSessionTerminal(id, "--resume " + cliId.strip());
    }

    /**
     * Starts this session's next message on a fresh Claude Code conversation: the chat forgets which one
     * it was continuing, or the terminal runs its command again with nothing resumed.
     */
    String startFreshConversation(String id) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        if (sessionsAreTerminals()) return restartSessionTerminal(id);
        if (execution != null && execution.agentBusy(id)) return session.name() + " is working. Stop it first.";
        if (execution instanceof TeamRunner runner) runner.setChatSession(storage, Conversations.agentKey(id), id, null);
        chatsDirty = true;
        dirty = true;
        if (remote != null) remote.projectChanged();
        openChat(Conversations.agentKey(id));
        if (overlays != null) overlays.toast(session.name() + " starts a new conversation with your next message", Overlays.OK);
        return null;
    }

    /** Runs a session's command again: its terminal is closed and a new one takes its place. Returns why not, or null. */
    String restartSessionTerminal(String id) { return restartSessionTerminal(id, null); }

    /** As {@link #restartSessionTerminal(String)}, with {@code extra} added to the command for this run only. */
    String restartSessionTerminal(String id, String extra) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        Terminals.Session live = session.terminal().isBlank() || terminals == null ? null : terminals.get(session.terminal());
        if (live != null) terminals.close(live.id);
        claude.replace(session.inTerminal(""));
        terminalRefused.remove(id);
        Terminals.Session next = sessionTerminal(id, true, extra);
        dirty = true;
        return next == null ? "Couldn't start " + session.name() + "." : null;
    }

    /** The command a session runs ("" puts Claude Code's own back). Returns why not, or null. */
    String setSessionCommand(String id, String command) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        String wanted = command == null ? "" : command.strip();
        if (wanted.equals(session.command())) return null;
        claude.replace(session.running(wanted));
        sessionsChanged();
        ClaudeSessions.Session now = claude.byId(id);
        if (overlays != null && now != null) overlays.toast("Runs " + now.command() + " next time it starts", Overlays.OK);
        return null;
    }

    /** Writes the session list without a toast: the terminal a session was bound to is worth keeping on its own. */
    private void saveSessionsQuietly() {
        if (!persist) return;
        try {
            claude.save(storage.resolve("claude.properties"));
        } catch (IOException ignored) {
            // the binding is remembered for this run either way
        }
    }

    /** Puts the keyboard in the selected session's terminal (a click on a session row means "type here"). */
    void focusSessionTerminal() {
        if (ui != null && claude.on() && center == Center.TEAM) ui.focus(TerminalPanel.CLAUDE_FOCUS);
    }

    /** Whether sessions are shown as terminals rather than as chats. One answer for the whole project. */
    boolean sessionsAreTerminals() { return ClaudeSessions.TERMINAL.equals(sessionView); }

    /**
     * Shows sessions as chats or as terminals — every one of them, because it is one setting.
     *
     * <p>They are the same conversations either way: both views end up in Claude Code's own store, so
     * turning terminals on starts each session on the conversation its chat was having ({@code --resume}),
     * and turning them off hands the chat the newest conversation that folder has, which is the one the
     * terminal was just in. Nothing about the model, the prompt or the tools changes with the view.
     */
    void setSessionView(String view) {
        String next = ClaudeSessions.TERMINAL.equals(view) ? ClaudeSessions.TERMINAL : ClaudeSessions.CHAT;
        if (next.equals(sessionView)) return;
        sessionView = next;
        saveSettings();
        if (claude.on()) {
            for (ClaudeSessions.Session session : claude.sessions()) handOver(session.id(), sessionsAreTerminals());
            shownSession = null;      // whichever session is selected opens again, in the other window
        }
        dirty = true;
    }

    /** Carries one session across to the view now in force; nothing already running is restarted. */
    private void handOver(String id, boolean terminal) {
        if (terminal) {
            Terminals.Session live = terminalOfSession(id);
            if (live != null && live.running()) return;
            String cli = cliSessionOf(id);
            terminalRefused.remove(id);
            sessionTerminal(id, true, cli == null || cli.isBlank() ? null : "--resume " + cli);
        } else if (cliSessionOf(id) == null) {
            attachNewest(id);
        }
    }

    /** Points a session's chat at the newest conversation Claude Code has for its folder, on a thread. */
    private void attachNewest(String id) {
        Thread.ofVirtual().name("pointbridge-claude-handover").start(() -> {
            List<ClaudeStore.Conversation> found = attachable(id);
            if (found.isEmpty()) return;
            String newest = found.getFirst().id();
            post(() -> {
                if (claude.byId(id) != null && cliSessionOf(id) == null) attachSession(id, newest);
            });
        });
    }

    /**
     * The permission mode a session runs at — Claude Code's own Shift+Tab cycle, as a setting that
     * sticks: ask first, accept edits, plan, or bypass. It reaches a chat turn as the flag the CLI
     * takes, and a terminal as the same flag on its command line, so the two cannot disagree.
     */
    String setSessionPermission(String id, String mode) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        if (session.permission().equals(mode == null ? "" : mode)) return null;
        claude.replace(session.asking(mode));
        sessionsChanged();
        ClaudeSessions.Session now = claude.byId(id);
        if (now != null && overlays != null) {
            String label = ClaudeSessions.permissionLabel(now.permission());
            boolean running = sessionsAreTerminals() && terminalOfSession(id) != null;
            overlays.toast(now.name() + ": " + label + (running ? " — run it again to apply it to the terminal" : ""), Overlays.OK);
        }
        return null;
    }

    /** Cycles that session through the four modes, the way Shift+Tab does in the CLI. */
    void cycleSessionPermission(String id) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session != null) setSessionPermission(id, ClaudeSessions.nextPermission(session.permission()));
    }

    /** Everything you can do to a session, from a bubble, its terminal's header or the Sessions menu. */
    void sessionMenu(String id, float x, float y) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session != null) SessionMenus.session(this, session, x, y);
    }

    /** The closed sessions, as a menu — they have no list of their own now the bubbles are the list. */
    void closedSessionsMenu(float x, float y) { SessionMenus.closedList(this, x, y); }

    /** The conversations Claude Code already has for a session's folder, to carry one on. */
    void resumeMenu(String id, float x, float y) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session != null) SessionMenus.conversations(this, session, x, y);
    }

    /** This project's closed sessions, most recently closed first. */
    List<ClaudeSessions.Closed> closedSessions() { return claude.closed(); }

    /** The CLI conversation a session's chat continues, or null when its next message starts a fresh one. */
    String cliSessionOf(String id) {
        return execution instanceof TeamRunner runner ? runner.chatSession(storage, Conversations.agentKey(id), id) : null;
    }

    /**
     * Reopens a closed session with the id it had, so its chat comes back and the next message continues the CLI
     * conversation it was having ({@code claude --resume}). Returns why not, or null.
     */
    String reopenSession(String id) {
        if (claude.closedById(id) == null) return "There's no such closed session.";
        ClaudeSessions.Session session = claude.reopen(id);
        String cli = cliSessionOf(id);
        sessionsChanged();
        if (claude.on()) {
            select(session.id());
            if (sessionsAreTerminals()) focusSessionTerminal(); else openChatOfSelection();
        }
        if (overlays != null) overlays.toast(cli != null ? "Reopened " + session.name() + " — the next message continues where it left off"
                : "Reopened " + session.name(), Overlays.OK);
        return null;
    }

    /**
     * Deletes a closed session for good: its record, its chat and the CLI conversation Pointbridge would have continued.
     * Claude Code's own record of that conversation is left alone. Returns why not, or null.
     */
    String deleteSession(String id) {
        ClaudeSessions.Closed was = claude.closedById(id);
        if (was == null) return "There's no such closed session.";
        Terminals.Session shell = terminalOfSession(id);
        if (shell != null) terminals.close(shell.id);
        claude.forget(id);
        conversations.forget(Conversations.agentKey(id));
        if (execution instanceof TeamRunner runner) runner.setChatSession(storage, Conversations.agentKey(id), id, null);
        chatsDirty = true;
        sessionsChanged();
        if (overlays != null) overlays.toast("Deleted " + was.session().name(), Overlays.OK);
        return null;
    }

    /**
     * Makes a session continue a conversation the CLI already has (one started here, or in a plain terminal): its next
     * message resumes that conversation instead of the one it had. Returns why not, or null.
     */
    String attachSession(String id, String cli) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) return "There's no such session.";
        if (cli == null || cli.isBlank()) return "That isn't a conversation id.";
        if (execution != null && execution.agentBusy(id)) return session.name() + " is working. Stop it first.";
        if (!(execution instanceof TeamRunner runner)) return "Sessions can't be attached right now.";
        String wanted = cli.strip();
        if (wanted.equals(cliSessionOf(id))) return null;
        runner.setChatSession(storage, Conversations.agentKey(id), id, wanted);
        // The chat becomes that conversation, so what was in it belonged to another one.
        conversations.forget(Conversations.agentKey(id));
        postMessage(Conversations.agentKey(id), "system", "Continuing Claude Code conversation " + wanted + ".", Conversations.Kind.SYSTEM);
        loadHistory(id, wanted);
        chatsDirty = true;
        dirty = true;
        if (remote != null) remote.projectChanged();
        if (overlays != null) overlays.toast(session.name() + " continues that conversation", Overlays.OK);
        return null;
    }

    /**
     * Puts the conversation ITSELF into the chat: what was said, oldest first, read from Claude Code's
     * own store on a thread.
     *
     * <p>Carrying a conversation on used to leave an empty chat and a note saying the history lived in
     * the CLI. That is true and it is no use: you cannot read what you are continuing. The transcript is
     * right there in the store the resume picker already reads, so the chat shows it — the last
     * {@link ClaudeStore#HISTORY} turns, marked as what they are, with the newest at the bottom where
     * the next message will go. What Pointbridge doesn't do is claim them as its own: the CLI still owns
     * the conversation, and a message typed here continues it with {@code --resume} exactly as before.
     */
    private void loadHistory(String id, String cli) { loadHistory(id, cli, false); }

    /** {@code reopened} means nothing was said about it yet: the marker line comes from here instead. */
    private void loadHistory(String id, String cli, boolean reopened) {
        Path folder = sessionFolder(id);
        if (folder == null) return;
        String key = Conversations.agentKey(id);
        Path root = claudeStoreRoot;
        Thread.ofVirtual().name("pointbridge-claude-history").start(() -> {
            List<ClaudeStore.Past> past = ClaudeStore.history(root, folder, cli, ClaudeStore.HISTORY);
            post(() -> {
                // Still the same conversation, and still nothing in the chat? A second Continue while
                // this one was reading wins, and a message typed meanwhile is not something to bury.
                if (!cli.equals(cliSessionOf(id)) || !conversations.thread(key).messages.isEmpty() && reopened) return;
                if (past.isEmpty()) {
                    if (!reopened) postMessage(key, "system", "Nothing of it could be read back, so this chat carries on from what you type next.",
                            Conversations.Kind.SYSTEM);
                } else {
                    postMessage(key, "system", (reopened ? "Carrying on Claude Code conversation " + cli + " — its last "
                            : "The last ") + past.size() + (past.size() == 1 ? " message" : " messages")
                            + (reopened ? " are below." : " of it are below; the rest stays in Claude Code."), Conversations.Kind.SYSTEM);
                    for (ClaudeStore.Past p : past) postMessage(key, p.user() ? "user" : id, p.text(), Conversations.Kind.TEXT);
                }
                chatsDirty = true;
                dirty = true;
                openChat(key);
                if (remote != null) remote.projectChanged();
            });
        });
    }

    /** The folder a session runs in, open or closed; null when there is no such session. */
    Path sessionFolder(String id) {
        ClaudeSessions.Session session = claude.byId(id);
        if (session == null) session = claude.closedById(id) == null ? null : claude.closedById(id).session();
        return session == null ? null : session.folder(projectPath());
    }

    /** The conversations Claude Code already has for a session's folder, newest first (read-only; never written to). */
    List<ClaudeStore.Conversation> attachable(String id) {
        Path folder = sessionFolder(id);
        return folder == null ? List.of() : ClaudeStore.list(claudeStoreRoot, folder, 50);
    }

    /**
     * Claude mode's agents and bubbles: one native Claude session per bubble, with no controllers, so the chat path drives
     * them and every coordination path (which needs a bubble with members or children) can't fire.
     */
    private void showSessions() {
        claude.first();
        agents = claude.agents();
        layout.clear();
        layout.markHierarchyLoaded();
        float x = 290;
        for (Team.Agent a : agents) {
            layout.positions.put(a.id(), new java.awt.geom.Point2D.Float(x, 220));
            BubbleLayout.Bubble bubble = layout.newBubble(a.name(), List.of(a.id()), x, 220, null);
            if (layout.rootId.isEmpty()) layout.rootId = bubble.id;
            x += 250;
        }
        selected = agents.isEmpty() ? null : agents.getFirst().id();
        selection.clear();
        if (selected != null) selection.add(selected);
    }

    /** Writes the team, bubbles and chats of the open project. Throws when something couldn't be saved. */
    private void saveWorkspace() throws IOException {
        if (!persist) return;
        claude.save(storage.resolve("claude.properties"));
        // Claude mode leaves the team's files exactly as they were: sessions are their own list, they have no reporting
        // lines to derive, and switching back must find the team where it was left.
        if (!claude.on()) {
            agents = layout.syncAgents(agents);
            Team.save(storage.resolve("team.properties"), agents);
            layout.save(storage.resolve("bubbles.properties"));
        }
        unsaved = false;
        conversations.retain(chatKeys());
        conversations.save(storage.resolve("chats"));
        chatsDirty = false;
    }

    /**
     * Every chat worth keeping: what's showing now, plus the other mode's — a session's chat must survive a save in Team
     * mode, and the team's chats a save in Claude mode.
     */
    private Set<String> chatKeys() {
        Set<String> valid = new HashSet<>();
        agents.forEach(a -> valid.add(Conversations.agentKey(a.id())));
        layout.bubbles.forEach(b -> valid.add(Conversations.bubbleKey(b.id)));
        claude.sessions().forEach(session -> valid.add(Conversations.agentKey(session.id())));
        // A closed session keeps its conversation: it is what reopening brings back.
        claude.closed().forEach(closed -> valid.add(Conversations.agentKey(closed.session().id())));
        if (claude.on()) savedTeamKeys(valid);
        return valid;
    }

    /** The saved team's agent and bubble chat keys, read from its files (Claude mode doesn't hold them in memory). */
    private void savedTeamKeys(Set<String> into) {
        try {
            for (Team.Agent a : Team.load(storage.resolve("team.properties"))) into.add(Conversations.agentKey(a.id()));
        } catch (Exception e) {
            return; // no readable team: nothing of its own to keep
        }
        Path file = storage.resolve("bubbles.properties");
        if (!Files.isReadable(file)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        } catch (IOException | IllegalArgumentException e) {
            return;
        }
        for (String name : p.stringPropertyNames()) {
            if (name.matches("\\d+\\.id")) into.add(Conversations.bubbleKey(p.getProperty(name)));
        }
    }

    /** Why the open project can't change right now, or null. */
    String projectSwitchRefusal() {
        if (busy || (execution != null && execution.busy())) return "A team run is in progress. Stop it or wait for it to finish before switching projects.";
        if (builds != null && builds.busy()) return "A build is running. Stop it or wait for it to finish before switching projects.";
        if (code != null && code.hasUnsaved()) return "Save or close your edited files before switching projects.";
        return null;
    }

    /**
     * Opens {@code folder} as the project: saves this project's workspace, loads (or creates) the other's, and points the
     * tree, code view, Live panel, builds, attachments and phones at it. The one path for the Project menu, Open folder…
     * and the phone. Returns null when it opened (or was already open), else why not (also shown as a toast).
     */
    String openProject(Path folder) {
        Path target = folder.toAbsolutePath().normalize();
        String refused = !Files.isDirectory(target) ? "“" + target + "” isn't a folder." : null;
        if (refused == null && target.equals(projectPath())) {
            if (overlays != null) overlays.toast(target.getFileName() + " is already open", Overlays.INFO);
            return null;
        }
        if (refused == null) refused = projectSwitchRefusal();
        if (refused == null && persist) {
            try {
                saveWorkspace();
            } catch (IOException | RuntimeException e) {
                refused = "Couldn't save this project, so it stays open: " + e.getMessage();
            }
        }
        Path next = null;
        if (refused == null && persist) {
            try {
                next = store.ensureWorkspace(target);
            } catch (IOException e) {
                refused = "Couldn't create a workspace for " + target.getFileName() + " in " + store.root + ": " + e.getMessage();
            }
        }
        if (refused != null) {
            if (overlays != null) overlays.toast(refused, Overlays.WARN);
            return refused;
        }

        String leaving = ProjectStore.id(projectPath());
        @SuppressWarnings("unchecked") List<Object>[] history = new List[]{new ArrayList<Object>(activity), new ArrayList<Object>(log)};
        histories.put(leaving, history);
        repo = target.toString();
        if (persist) {
            storage = next;
            attachments = new Attachments(storage.resolve("attachments"));
            loadWorkspace();
        }
        unsaved = false;
        statuses.clear();
        doing.clear();
        statusChanged.clear();
        runDir = null;
        runIsolated = false;
        status = "Ready";
        activity.clear();
        log.clear();
        outputPartial.clear();
        List<Object>[] back = histories.remove(ProjectStore.id(target));
        if (back != null) {
            for (Object o : back[0]) activity.add((Activity) o);
            for (Object o : back[1]) log.add((LogLine) o);
        }
        selection.clear();
        selected = head().id();
        selection.add(selected);
        projects.opened(target, System.currentTimeMillis());
        if (overlays != null && ui != null) {
            // A dialog or menu of the old project (an agent editor, say) must not apply to the new one.
            overlays.closeMenu();
            overlays.closeNow();
        }
        if (viewer != null) viewer.close();
        if (code != null) code.closeAll();
        if (chat != null) chat.reset();
        if (canvas != null) canvas.projectChanged();
        if (project != null) project.projectChanged();
        if (builds != null) builds.projectChanged(target);
        SymbolIndex.projectChanged(target);
        for (var listener : List.copyOf(projectListeners)) listener.accept(target);
        if (remote != null) remote.projectChanged();
        center = Center.TEAM;
        if (overlays != null) overlays.toast("Opened " + target.getFileName(), Overlays.OK);
        dirty = true;
        return null;
    }

    /** A folder that nothing keeps (attachments, or the workspace of the smoke render and demos): deleted when the JVM exits. */
    private static Path temporaryStore() {
        try {
            Path dir = Files.createTempDirectory("pointbridge-attachments-");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> Attachments.deleteTree(dir)));
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ── Window and loop ───────────────────────────────────────────────────

    void run() throws Exception {
        GLFWErrorCallback error = GLFWErrorCallback.createPrint(System.err);
        error.set();
        if (!glfwInit()) throw new IllegalStateException("GLFW could not initialize the desktop display.");
        try {
            loadSettings();
            if (persist) CodeTemplates.useUserFile(store.settingsFile().resolveSibling("templates-code.json"));
            if (!smoke && aiCompletion) InlineCompletion.refresh(0, 0, InlineCompletion.base(), () -> post(() -> dirty = true));
            glfwDefaultWindowHints();
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
            glfwWindowHint(GLFW_VISIBLE, smoke ? GLFW_FALSE : GLFW_TRUE);
            glfwWindowHint(GLFW_SCALE_TO_MONITOR, GLFW_TRUE);
            glfwWindowHint(GLFW_SCALE_FRAMEBUFFER, GLFW_TRUE);
            glfwWindowHintString(GLFW_WAYLAND_APP_ID, "pointbridge");
            glfwWindowHintString(GLFW_X11_CLASS_NAME, "pointbridge");
            glfwWindowHintString(GLFW_X11_INSTANCE_NAME, "pointbridge");
            int width = 1440, height = 900;
            if (smoke) {
                forcedScale = 2;
                try { forcedScale = Ui.clamp(Float.parseFloat(System.getenv().getOrDefault("POINTBRIDGE_SMOKE_SCALE", "2")), 1, 3); } catch (NumberFormatException ignored) { }
                width = Math.round(1440 * forcedScale);
                height = Math.round(900 * forcedScale);
            } else {
                long monitor = glfwGetPrimaryMonitor();
                if (monitor != 0) {
                    int[] ax = new int[1], ay = new int[1], aw = new int[1], ah = new int[1];
                    glfwGetMonitorWorkarea(monitor, ax, ay, aw, ah);
                    if (aw[0] > 0) width = Math.min(width, aw[0] - 60);
                    if (ah[0] > 0) height = Math.min(height, ah[0] - 60);
                }
            }
            window = glfwCreateWindow(width, height, "Pointbridge", 0, 0);
            if (window == 0) throw new IllegalStateException("OpenGL 3.3 window creation failed.");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            renderer = String.valueOf(glGetString(GL_RENDERER));
            glfwSwapInterval(1);

            gpu = new GpuContext();
            icons = new Icons(gpu);
            ui = new Ui(gpu, icons);
            ui.window = window;
            ui.instant = smoke || reducedMotion;
            canvas = new CanvasView(this);
            code = new CodeView(this);
            project = new ProjectPanel(this);
            live = new LivePanel(this);
            buildPanel = new BuildPanel(this);
            terminalPanel = new TerminalPanel(this);
            claudeTerminal = new TerminalPanel(this, TerminalPanel.CLAUDE_FOCUS, TerminalPanel.CLAUDE_OWNER);
            chat = new ChatPanel(this);
            images = new AttachmentImages(this);
            images.synchronous = smoke;
            viewer = new AttachmentViewer(this);
            overlays = new Overlays(this);
            menuBar = new MenuBar(this);
            statusBar = new StatusBar(this);
            statusBar.synchronous = smoke;
            execution = new TeamRunner(this);
            if (!smoke) Providers.discover(() -> post(() -> dirty = true));
            if (smoke) remote = new RemoteServer(this, null, new RemoteServer.Options(false, false, false, "smoke-preview-token-4Vq9", RemoteServer.DEFAULT_PORT,
                    List.of("100.101.102.103", "pointbridge-pc.tail4f2a.ts.net"), null));
            else if (remoteDemo) { remote = RemoteServer.demo(this); startRemoteDemo(); }
            // Recording demos keep nothing and never read the real pairing: their server stays off.
            else remote = persist ? new RemoteServer(this, store.remoteFile(), RemoteServer.Options.normal())
                    : new RemoteServer(this, null, new RemoteServer.Options(false, true, true, null, RemoteServer.DEFAULT_PORT, null, null));
            remote.start();
            if (migrationNote != null) overlays.toast(migrationNote, migrationNote.startsWith("Couldn't") ? Overlays.ERROR : Overlays.INFO);
            if (!smoke) {
                Sounds.setLevel(sounds);
                Sounds.init();
            }
            if (!smoke && "tour".equals(System.getenv("POINTBRIDGE_DEMO"))) startTour();
            loadLogo();
            installCallbacks();
            project.refresh();

            if (smoke) {
                String record = System.getenv("POINTBRIDGE_RECORD");
                if (record != null && !record.isBlank()) recordMenuDemo(Path.of(record));
                else runSmoke();
                return;
            }
            attachmentsCleanedAt = glfwGetTime() - 3600 + 60; // first sweep a minute after start, then hourly
            pacer.displayHz = displayRefresh();
            visibility = new WindowVisibility(() -> { dirty = true; glfwPostEmptyEvent(); });
            visibility.start();
            while (!glfwWindowShouldClose(window)) {
                Runnable task;
                while ((task = pending.poll()) != null) { task.run(); dirty = true; }
                foldSoloThreads();
                double now = glfwGetTime();
                if (tour != null) { tour.tick(now); if (!tour.finished()) dirty = true; }
                else if (simulated != null) { if (simulated.busy()) { simulated.tick(now); dirty = true; } }
                else if (demo) demoStep(now);
                pacer.focused = glfwGetWindowAttrib(window, GLFW_FOCUSED) == GLFW_TRUE;
                pacer.visible = glfwGetWindowAttrib(window, GLFW_ICONIFIED) != GLFW_TRUE && visibility.visible();
                FramePacer.Reason reason = FramePacer.reason(dirty, ui.animating || (tour != null && !tour.finished()), now >= ui.wakeAt);
                double due = pacer.due(reason, now);
                if (reason != FramePacer.Reason.NONE && now >= due) {
                    dirty = false;
                    render(now);
                    glfwSwapBuffers(window);
                    pacer.rendered(now, reason);
                    reason = FramePacer.reason(false, ui.animating || (tour != null && !tour.finished()), glfwGetTime() >= ui.wakeAt);
                    due = pacer.due(reason, now);
                }
                builds.projectChanged(projectPath());
                boolean teamBusy = execution.busy();
                if (teamRunWasBusy && !teamBusy) buildAfterRun();
                teamRunWasBusy = teamBusy;
                remote.tick();
                if (chatsDirty && now - chatsSavedAt > 2) saveChats();
                if (!demo && now - attachmentsCleanedAt > 3600) cleanAttachments(now);
                double t = glfwGetTime();
                // Idle: until an event, a timer (a wake-up, a save, the remote's tick) or the next paced frame, whichever
                // is first. A window nobody can see ignores wake-ups and waits for events or its visibility to change.
                double wait = Math.min(chatsDirty ? .5 : 1, remote.idleWait());
                if (!pending.isEmpty()) wait = 0;
                else if (reason == FramePacer.Reason.AMBIENT) wait = Math.min(wait, Math.max(ui.wakeAt, due) - t);
                else if (reason != FramePacer.Reason.NONE && Double.isFinite(due)) wait = Math.min(wait, due - t);
                else if (pacer.visible && reason == FramePacer.Reason.NONE) wait = Math.min(wait, ui.wakeAt - t);
                if (wait <= 0) glfwPollEvents();
                else glfwWaitEventsTimeout(Math.max(.0005, wait));
            }
        } finally {
            if (visibility != null) visibility.close();
            if (execution != null && execution.busy()) execution.stop();
            if (execution != null) execution.close();
            if (chatsDirty) saveChats();
            if (remote != null) remote.close();
            // Quitting never ends a shell: the helpers keep them running and the next start reattaches. Demos and
            // smoke renders own nothing to come back to, so theirs are hung up instead of left behind.
            if (ownShells) terminals.detachAll(); else terminals.closeAll();
            if (ui != null) ui.destroyCursors();
            if (icons != null) icons.close();
            if (images != null) images.close();
            if (canvas != null) canvas.close();
            Sounds.close();
            if (gpu != null) {
                if (logo != 0) glDeleteTextures(logo);
                gpu.close();
            }
            if (window != 0) {
                Callbacks.glfwFreeCallbacks(window);
                glfwDestroyWindow(window);
            }
            glfwTerminate();
            error.free();
        }
    }

    private void installCallbacks() {
        glfwSetFramebufferSizeCallback(window, (win, x, y) -> dirty = true);
        glfwSetWindowRefreshCallback(window, win -> dirty = true);
        glfwSetWindowContentScaleCallback(window, (win, x, y) -> { dirty = true; pacer.displayHz = displayRefresh(); });
        glfwSetWindowFocusCallback(window, (win, focused) -> { dirty = true; if (focused) { pacer.input(glfwGetTime()); project.refresh(); } });
        glfwSetCursorPosCallback(window, (win, x, y) -> {
            pacer.input(glfwGetTime());
            ui.mx = (float) x / windowScale;
            ui.my = (float) y / windowScale;
            if (ui.pressed != null) {
                if (ui.pressed.equals("canvas")) canvas.drag();
                else if (ui.pressed.equals("code")) code.drag();
                else if (terminalOf(ui.pressed) != null && ui.pressed.equals(terminalOf(ui.pressed).focus)) terminalOf(ui.pressed).drag();
                else if (ui.pressed.startsWith("chat")) chat.drag();
                else if (ui.pressed.equals("viewer.image")) viewer.drag();
                else if (ui.input(ui.pressed) != null) ui.placeCaret(ui.pressed, true);
            }
            dirty = true;
        });
        glfwSetDropCallback(window, (win, count, names) -> {
            List<Path> paths = new ArrayList<>();
            for (int i = 0; i < count; i++) paths.add(Path.of(GLFWDropCallback.getName(names, i)));
            post(() -> { if (!viewer.isOpen()) chat.dropFiles(paths); });
        });
        glfwSetMouseButtonCallback(window, (win, button, action, mods) -> { pacer.input(glfwGetTime()); mouse(button, action, mods); });
        glfwSetScrollCallback(window, (win, x, y) -> { pacer.input(glfwGetTime()); scroll(y); });
        glfwSetCharCallback(window, (win, codepoint) -> {
            pacer.input(glfwGetTime());
            character(codepoint);
        });
        glfwSetKeyCallback(window, (win, key, scan, action, mods) -> { pacer.input(glfwGetTime()); key(key, action, mods); });
        glfwSetWindowCloseCallback(window, win -> { if (execution.busy()) execution.stop(); });
    }

    /** The refresh rate of the monitor the window is on (Wayland reports it per output), 60 when unknown. */
    private double displayRefresh() {
        long monitor = glfwGetWindowMonitor(window);
        if (monitor == 0) monitor = glfwGetPrimaryMonitor();
        if (monitor != 0) {
            GLFWVidMode mode = glfwGetVideoMode(monitor);
            if (mode != null && mode.refreshRate() > 1) return mode.refreshRate();
        }
        return 60;
    }

    /** Whether the canvas's ambient drift may move now: the window is in sight, focused and in use, or something works. */
    boolean ambientMotion() {
        return pacer.ambientAllowed(ui.time, busy || builds.busy() || (tour != null && !tour.finished()) || (simulated != null && simulated.busy()));
    }

    private void loadLogo() {
        Path file = Assets.root().getParent().resolve("logo.png");
        if (!Files.exists(file)) file = Path.of("logo.png");
        try {
            if (Files.exists(file)) logo = gpu.texture(ImageIO.read(file.toFile()), true, 1);
            if (logo != 0 && glfwGetPlatform() == GLFW_PLATFORM_X11) {
                BufferedImage image = ImageIO.read(file.toFile());
                try (GLFWImage.Buffer icons = GLFWImage.malloc(1)) {
                    ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(image.getWidth() * image.getHeight() * 4);
                    for (int y = 0; y < image.getHeight(); y++)
                        for (int x = 0; x < image.getWidth(); x++) {
                            int c = image.getRGB(x, y);
                            pixels.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c).put((byte) (c >>> 24));
                        }
                    pixels.flip();
                    icons.position(0).width(image.getWidth()).height(image.getHeight()).pixels(pixels);
                    glfwSetWindowIcon(window, icons);
                }
            }
        } catch (Exception e) {
            System.err.println("Pointbridge: could not load logo: " + e.getMessage());
        }
    }

    private void render(double now) {
        int[] fw = new int[1], fh = new int[1], ww = new int[1], wh = new int[1];
        float[] cs = new float[1], ignored = new float[1];
        glfwGetFramebufferSize(window, fw, fh);
        glfwGetWindowSize(window, ww, wh);
        glfwGetWindowContentScale(window, cs, ignored);
        if (ww[0] <= 0 || wh[0] <= 0 || fw[0] <= 0) return;
        int platform = glfwGetPlatform();
        boolean logical = platform == GLFW_PLATFORM_WAYLAND || platform == GLFW_PLATFORM_COCOA;
        windowScale = forcedScale > 0 ? forcedScale : Ui.windowScale(logical, cs[0], zoom);
        float pixelRatio = (float) fw[0] / ww[0];
        String sizeKey = ww[0] + "x" + wh[0] + "/" + fw[0] + "x" + fh[0] + "/" + cs[0];
        if (debugScale && !sizeKey.equals(lastSizeKey)) {
            lastSizeKey = sizeKey;
            System.err.printf("Pointbridge scale: platform=%s window=%dx%d framebuffer=%dx%d contentScale=%.2f windowScale=%.2f units=%.0fx%.0f px/unit=%.2f%n",
                    logical ? "logical" : "pixel", ww[0], wh[0], fw[0], fh[0], cs[0], windowScale, ww[0] / windowScale, wh[0] / windowScale, pixelRatio * windowScale);
        }
        gpu.frame(fw[0], fh[0], pixelRatio * windowScale);
        icons.beginFrame();
        ui.begin(ww[0] / windowScale, wh[0] / windowScale, now);
        if (windowScale != appliedLimitScale && !smoke) {
            appliedLimitScale = windowScale;
            glfwSetWindowSizeLimits(window, (int) (900 * windowScale), (int) (560 * windowScale), GLFW_DONT_CARE, GLFW_DONT_CARE);
        }
        busy = execution.busy();
        updateSessionActivity(System.nanoTime());
        draw();
        ui.end();
        gpu.flush();
        int glError = glGetError();
        if (glError != GL_NO_ERROR) throw new IllegalStateException("OpenGL error " + glError);
    }

    // ── Layout ────────────────────────────────────────────────────────────

    private void draw() {
        float w = ui.w, h = ui.h;
        float rail = 44, top = MenuBar.HEIGHT, gap = 6, bottom = h - StatusBar.HEIGHT, right = w - 6;
        float chatW = Ui.clamp(w * .28f, 300, 460), chatX = right - chatW;
        float leftX = rail, leftW = Ui.clamp(w * .1f, 150, 230);
        float centerX = leftX + leftW + gap, centerW = chatX - gap - centerX;
        float centerH = Math.round((bottom - top) * .72f);
        float liveY = top + centerH + gap;

        drawRail(rail, top, bottom);
        if (claude.on()) {
            // Claude mode: the SAME workspace. The bubbles are the sessions — what is open and what each
            // one is doing right now — and beside them the session you picked, as whichever of its two
            // views it is set to.
            //
            // The layout follows that view, because the two want different room. A CHAT is a column, so
            // the workspace is laid out exactly as a team's: canvas in the middle, chat down the right.
            // A TERMINAL is a grid of characters and wants the width, so it takes the Live panel's place
            // across the bottom. Either way there is one list of sessions (the canvas) and one of them
            // open beside it.
            followSelection();
            boolean asTerminal = sessionsAreTerminals();
            float cX = leftX + leftW + gap;
            if (asTerminal) {
                float topH = Math.round((bottom - top) * .46f);
                float termY = top + topH + gap;
                float cW = right - cX;
                project.draw(leftX, top, leftW, topH);
                if (center != Center.TEAM) code.draw(cX, top, cW, topH);
                else canvas.draw(cX, top, cW, topH);
                drawCenterSwitch(cX, top);
                drawSessionTerminal(leftX, termY, right - leftX, bottom - termY);
            } else {
                float cW = chatX - gap - cX;
                project.draw(leftX, top, leftW, centerH);
                if (center != Center.TEAM) code.draw(cX, top, cW, centerH);
                else canvas.draw(cX, top, cW, centerH);
                drawCenterSwitch(cX, top);
                if (terminalOpen) terminalPanel.draw(leftX, liveY, chatX - gap - leftX, bottom - liveY);
                else live.draw(leftX, liveY, chatX - gap - leftX, bottom - liveY);
                chat.draw(chatX, top, chatW, bottom - top);
                claudeTerminal.pin(null, null, "", null);   // nothing pinned while a chat is showing
            }
            menuBar.draw(rail + 4);
            statusBar.draw(leftX + 13, bottom, right - 13 - (leftX + 13));
            if (center == Center.TEAM) canvas.drawOverlay();
            viewer.draw();
            overlays.draw();
            if (tour != null) tour.draw(gpu, ui);
            return;
        }
        project.draw(leftX, top, leftW, centerH);
        if (center != Center.TEAM) code.draw(centerX, top, centerW, centerH);
        else canvas.draw(centerX, top, centerW, centerH);
        drawCenterSwitch(centerX, top);
        if (terminalOpen) terminalPanel.draw(leftX, liveY, chatX - gap - leftX, bottom - liveY);
        else live.draw(leftX, liveY, chatX - gap - leftX, bottom - liveY);
        chat.draw(chatX, top, chatW, bottom - top);
        menuBar.draw(rail + 4);
        statusBar.draw(leftX + 13, bottom, right - 13 - (leftX + 13));
        if (center == Center.TEAM) canvas.drawOverlay();
        viewer.draw();
        overlays.draw();
        if (tour != null) tour.draw(gpu, ui);
    }

    /** Which session was showing last frame, so picking another one opens it rather than just selecting it. */
    private String shownSession;

    /**
     * Picking a session on the canvas opens it: its chat, or its terminal with the keyboard in it. The
     * bubble is the list, so a click on one has to mean "work here" — the same as clicking a chat row.
     */
    private void followSelection() {
        if (!claude.on() || selected == null || chat == null) return;
        ClaudeSessions.Session session = claude.byId(selected);
        if (session == null || session.id().equals(shownSession)) return;
        shownSession = session.id();
        if (sessionsAreTerminals()) {
            if (ui != null && center == Center.TEAM && (overlays == null || !overlays.blocking())) focusSessionTerminal();
        } else {
            openChat(Conversations.agentKey(session.id()));
        }
    }

    /** The selected session's terminal, started the first time it is looked at. */
    private void drawSessionTerminal(float x, float y, float w, float h) {
        ClaudeSessions.Session session = selected == null ? null : claude.byId(selected);
        if (session == null) {
            claudeTerminal.pin(null, null, "", null);
            claudeTerminal.draw(x, y, w, h);
            return;
        }
        Terminals.Session t = sessionTerminal(session.id(), true);
        claudeTerminal.pin(t == null ? null : t.id, session.id(), session.name(), () -> {
            String refused = restartSessionTerminal(session.id());
            if (refused != null && overlays != null) overlays.toast(refused, Overlays.WARN);
        });
        claudeTerminal.draw(x, y, w, h);
    }

    // ── What each session is doing ────────────────────────────────────────

    private long activityNs;

    /**
     * Reads every open session's terminal and writes what it says into the same {@code statuses} and
     * {@code doing} maps a team's agents use, so a session bubble shows "Cerebrating… 7s" exactly where
     * an agent shows what it is working on — and the phone, which reads those two fields, gets it too.
     *
     * <p>Four times a second, and only for a terminal whose screen actually changed since the last look.
     * Nothing is sent to the CLI: this is the text already on its screen (see {@link ClaudeSessions#activity}).
     */
    private void updateSessionActivity(long now) {
        if (!claude.on() || terminals == null) return;
        if (now - activityNs < 250_000_000L) return;
        activityNs = now;
        for (ClaudeSessions.Session session : claude.sessions()) {
            Terminals.Session shell = terminalOfSession(session.id());
            String was = statuses.get(session.id());
            if (shell == null || !shell.running()) {
                if (was != null) { statuses.remove(session.id()); doing.remove(session.id()); dirty = true; }
                continue;
            }
            String act = ClaudeSessions.activity(shell.emu);
            String status = act == null ? null : act.startsWith("Waiting for you") ? "Waiting" : "Working";
            if (!java.util.Objects.equals(was, status) || !java.util.Objects.equals(doing.get(session.id()), act)) dirty = true;
            if (status == null) { statuses.remove(session.id()); doing.remove(session.id()); }
            else { statuses.put(session.id(), status); doing.put(session.id(), act); }
        }
    }

    private void drawCenterSwitch(float x, float y) {
        String[][] options = claude.on() ? new String[][]{{"Sessions", "ui/message-square"}, {"Code", "ui/braces"}}
                : new String[][]{{"Team", "ui/network"}, {"Code", "ui/braces"}};
        ui.segmented("center.switch", options, center.ordinal(), x + 10, y + 8, 176, 28, i -> center = Center.values()[i]);
        // The mode this project works in, beside the view switch: a team, or plain Claude Code sessions.
        float mx = x + 194;
        ui.iconButton("center.mode", claude.on() ? "message-square" : "network", mx, y + 8, 28, 15,
                claude.on() ? "Claude mode\tsessions only" : "Team mode\tagents and bubbles", () -> modeMenu(mx, y + 40));
    }

    /** The project's mode, as a menu: Team as it always was, or Claude Code sessions with nothing added. */
    void modeMenu(float x, float y) {
        List<Overlays.Item> items = List.of(
                Overlays.Item.toggle("network", "Team\tagents, bubbles, plans", () -> !claude.on(), () -> switchMode(false), null),
                Overlays.Item.toggle("message-square", "Claude\tsessions in a folder", claude::on, () -> switchMode(true), null));
        overlays.menu(x, y, items);
    }

    private void switchMode(boolean on) {
        String refused = setClaudeMode(on);
        if (refused != null) overlays.toast(refused, Overlays.WARN);
        else overlays.toast(on ? "Claude mode: sessions only, nothing wrapped" : "Team mode", Overlays.OK);
    }

    private void drawRail(float rail, float top, float bottom) {
        float size = 20;
        if (logo != 0) gpu.image(logo, (rail - size) / 2, (top - size) / 2, size, size, 0xfffefefe); // the logo is white: tint it with the theme's text
        float bx = (rail - 30) / 2;
        // Claude mode has no team to add to, group or fit: the rail offers a new session instead.
        if (claude.on()) {
            ui.iconButton("rail.session", "plus", bx, top + 2, 30, 16, "New session", () -> { center = Center.TEAM; newSessionHere(); });
            ui.iconButton("rail.save", "save", bx, top + 36, 30, 16, unsaved ? "Save sessions (unsaved)\tCtrl S" : "Save sessions\tCtrl S", this::save, false, unsaved ? Ui.AMBER : Ui.TEXT_2);
        } else {
            ui.iconButton("rail.add", "user-plus", bx, top + 2, 30, 16, "Add agent", () -> { center = Center.TEAM; canvas.addAgentAtCenter(); });
            ui.iconButton("rail.group", "layers", bx, top + 36, 30, 16, "New bubble from selection\tG", this::groupSelection);
            ui.iconButton("rail.fit", "scan", bx, top + 70, 30, 16, "Fit team to view\tF", () -> { center = Center.TEAM; canvas.fit(true); });
            ui.iconButton("rail.save", "save", bx, top + 104, 30, 16, unsaved ? "Save team (unsaved)\tCtrl S" : "Save team\tCtrl S", this::save, false, unsaved ? Ui.AMBER : Ui.TEXT_2);
        }
        BuildRunner.Result lastBuild = builds.last();
        Builds.Config nextBuild = builds.selected();
        String buildTip = builds.busy() ? "Building “" + builds.running().config().name() + "”" : nextBuild == null ? "Build" : "Build “" + nextBuild.name() + "”\tCtrl B";
        int buildColour = builds.busy() ? Ui.TEXT : lastBuild != null && !lastBuild.ok() && !lastBuild.stopped() ? Ui.mix(Ui.RED, Ui.TEXT_2, .3f) : Ui.TEXT_2;
        ui.iconButton("rail.build", "hammer", bx, top + 138, 30, 16, buildTip, this::buildShortcut, builds.busy(), buildColour);
        ui.iconButton("rail.phone", "smartphone", bx, bottom - 98, 30, 16, "Connect phone", overlays::phone);
        ui.iconButton("rail.settings", "settings", bx, bottom - 64, 30, 16, "Settings", overlays::settings);
        ui.iconButton("rail.help", "circle-help", bx, bottom - 30, 30, 16, "Shortcuts\t?", overlays::help);
    }

    // ── Input ─────────────────────────────────────────────────────────────

    private void mouse(int button, int action, int mods) {
        dirty = true;
        ui.mouseMods = mods;
        if (action == GLFW_PRESS) {
            if (button == GLFW_MOUSE_BUTTON_LEFT) {
                String focusBefore = ui.focus;
                Ui.Hit hit = ui.press();
                String id = hit == null ? null : hit.id();
                // Text selection in the chat: a press on it starts one, a press anywhere else drops it.
                if (chat != null) { if (id != null && id.startsWith("chat")) chat.press(mods); else chat.clearSelection(); }
                if ("code".equals(id)) {
                    ui.focus("code");
                    code.press(button, mods);
                } else {
                    // The menu bar and the status bar leave the keyboard where it was, so Edit rows act on it.
                    boolean keepsFocus = id != null && (id.startsWith("menubar.") || id.startsWith("status.") || (id.startsWith("menu.") && overlays.barMenuOpen() >= 0));
                    if (Objects.equals(focusBefore, ui.focus) && !keepsFocus && (id == null || ui.input(id) == null)) ui.focus(null);
                    if ("canvas".equals(id)) canvas.press(button, mods);
                    TerminalPanel pressed = TerminalPanel.FOCUS.equals(id) || TerminalPanel.CLAUDE_FOCUS.equals(id) ? terminalOf(id) : null;
                    if (pressed != null) pressed.press(mods);
                }
            } else if (button == GLFW_MOUSE_BUTTON_RIGHT) {
                Ui.Hit hit = ui.hitAt(ui.mx, ui.my);
                if (overlays.menuOpen()) overlays.closeMenu();
                else if (hit != null && hit.id().equals("canvas")) canvas.contextMenu();
                else if (hit != null && hit.id().equals("code")) code.press(button, mods);
                else if (hit != null && terminalOf(hit.id()) != null && hit.id().equals(terminalOf(hit.id()).focus)) terminalOf(hit.id()).contextMenu();
                else if (hit != null && hit.id().startsWith("chat") && chat != null) chat.contextMenu();
            } else if (button == GLFW_MOUSE_BUTTON_MIDDLE) {
                Ui.Hit hit = ui.hitAt(ui.mx, ui.my);
                if (hit != null && hit.id().equals("canvas")) { ui.pressed = "canvas"; canvas.press(button, mods); }
                else if (hit != null && hit.id().startsWith("code")) code.press(button, mods);
                else if (hit != null && terminalOf(hit.id()) != null && hit.id().equals(terminalOf(hit.id()).focus)) terminalOf(hit.id()).paste();
            }
        } else if (action == GLFW_RELEASE) {
            if ("canvas".equals(ui.pressed)) canvas.release();
            if ("code".equals(ui.pressed)) code.release();
            if (terminalOf(ui.pressed) != null && ui.pressed.equals(terminalOf(ui.pressed).focus)) terminalOf(ui.pressed).release();
            if ("viewer.image".equals(ui.pressed)) viewer.release();
            if (chat != null && ui.pressed != null && ui.pressed.startsWith("chat") && chat.release()) ui.pressed = null;
            if (button == GLFW_MOUSE_BUTTON_LEFT) ui.release();
            else if (button == GLFW_MOUSE_BUTTON_MIDDLE) ui.pressed = null;
        }
    }

    /** The terminal panel the keyboard is in, or null: the docked one, or Claude mode's pinned one. */
    private TerminalPanel focusedTerminal() {
        if (ui == null) return null;
        if (terminalOpen && TerminalPanel.FOCUS.equals(ui.focus)) return terminalPanel;
        if (claudeTerminal != null && TerminalPanel.CLAUDE_FOCUS.equals(ui.focus)) return claudeTerminal;
        return null;
    }

    /** The terminal panel a region id belongs to, or null. */
    private TerminalPanel terminalOf(String id) {
        if (id == null) return null;
        if (id.startsWith(TerminalPanel.CLAUDE_FOCUS)) return claudeTerminal;
        if (id.startsWith(TerminalPanel.FOCUS)) return terminalPanel;
        return null;
    }

    private void scroll(double dy) {
        dirty = true;
        Ui.Hit hit = ui.hitAt(ui.mx, ui.my);
        if (hit == null) return;
        String id = hit.id();
        if (id.equals("canvas")) canvas.scroll(dy);
        else if (id.startsWith("code")) code.scroll(dy);
        else if (id.startsWith("tree")) project.scroll(dy);
        else if (id.startsWith("live")) live.scroll(dy);
        else if (terminalOf(id) != null) terminalOf(id).scroll(dy);
        else if (id.startsWith("chat")) chat.scroll(dy);
        else if (id.startsWith("conn.")) overlays.scrollConnections(dy);
        else if (id.startsWith("projects.")) overlays.scrollProjects(dy);
        else if (id.startsWith("templates.")) overlays.scrollTemplates(dy);
        else if (id.startsWith("viewer.")) viewer.scroll(dy);
    }

    /** A key pressed on behalf of a menu row, exactly as if it came from the keyboard. */
    void pressKey(int key, int mods) { key(key, GLFW_PRESS, mods); }

    /** A typed character (GLFW's character callback), after the key that produced it went through {@link #key}. */
    private void character(int codepoint) {
        if (swallowChar) { swallowChar = false; return; }
        TerminalPanel typing = overlays != null && !overlays.blocking() ? focusedTerminal() : null;
        if (typing != null) { typing.character(codepoint); dirty = true; return; }
        if ("code".equals(ui.focus) && overlays != null && !overlays.blocking()) { if (code.character(codepoint)) dirty = true; return; }
        if (ui.character(codepoint)) dirty = true;
    }

    private void key(int key, int action, int mods) {
        // Letting go of Alt hides the menu bar's underlined letters.
        if (action == GLFW_RELEASE && (key == GLFW_KEY_LEFT_ALT || key == GLFW_KEY_RIGHT_ALT)) dirty = true;
        if (action != GLFW_PRESS && action != GLFW_REPEAT) return;
        dirty = true;
        swallowChar = false;
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0, shift = (mods & GLFW_MOD_SHIFT) != 0;
        if (ctrl && (key == GLFW_KEY_EQUAL || key == GLFW_KEY_KP_ADD)) { setZoom(zoom + .1f); return; }
        if (ctrl && (key == GLFW_KEY_MINUS || key == GLFW_KEY_KP_SUBTRACT)) { setZoom(zoom - .1f); return; }
        if (ctrl && (key == GLFW_KEY_0 || key == GLFW_KEY_KP_0)) { setZoom(1); return; }
        boolean menuWasOpen = overlays.menuOpen();
        if (overlays.key(key, mods)) {
            if (menuWasOpen) swallowChar = true; // a letter that picked a row isn't typed anywhere
            return;
        }
        // A focused terminal takes every key but its own copy and paste, Alt+F12 and zoom (above).
        TerminalPanel keys = viewer.isOpen() ? null : focusedTerminal();
        if (keys != null && keys.key(key, mods)) return;
        // Text selected in the chat takes Copy and Escape, before the menu bar's Ctrl C reaches the code editor.
        if (chat != null && !viewer.isOpen() && chat.key(key, mods)) { swallowChar = true; return; }
        if (menuBar != null && !viewer.isOpen() && menuBar.key(key, mods)) { swallowChar = true; return; }
        // 1-6 answer a question an agent is putting to you in the open chat, when you aren't typing into anything.
        if (!ctrl && !shift && key >= GLFW_KEY_1 && key <= GLFW_KEY_6 && ui.focus == null && chat != null && chat.answerByNumber(key - GLFW_KEY_1)) {
            swallowChar = true;
            return;
        }
        if (ctrl && !shift && key == GLFW_KEY_B && !viewer.isOpen()) { buildShortcut(); return; }
        if (viewer.isOpen()) { viewer.key(key, mods); return; }
        if ("code".equals(ui.focus)) {
            if (code.key(key, mods)) return;
            if (key == GLFW_KEY_ESCAPE) { ui.focus(null); return; }
        }
        if (ctrl && key == GLFW_KEY_S && center == Center.CODE && code.saveActive()) return;
        if (ctrl && key == GLFW_KEY_S) { save(); return; }
        if (ctrl && key == GLFW_KEY_TAB) { center = center == Center.TEAM ? Center.CODE : Center.TEAM; return; }
        if (ui.focus != null && !"code".equals(ui.focus)) {
            if (ui.focus.startsWith("composer") && ctrl && (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER)) { chat.send(); return; }
            // A picture on the clipboard (no text) is attached instead of pasted.
            if (ui.focus.startsWith("composer") && ctrl && key == GLFW_KEY_V && !smoke && glfwGetClipboardString(window) == null) { chat.pasteImage(); return; }
            if (key == GLFW_KEY_ESCAPE) { ui.focus(null); return; }
            if (BuildPanel.FIELD.equals(ui.focus) && (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER)) { buildPanel.runTyped(); return; }
            ui.key(key, mods);
            return;
        }
        if (center != Center.TEAM) return;
        // Claude mode has no canvas: the keys that edit a team (add, group, copy, remove) would act on sessions.
        if (claude.on()) {
            swallowChar = true;
            switch (key) {
                case GLFW_KEY_N -> { if (ctrl) newSessionHere(); else swallowChar = false; }
                case GLFW_KEY_SLASH -> { if (shift) overlays.help(); }
                case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> chat.focusComposer();
                default -> swallowChar = false;
            }
            return;
        }
        swallowChar = true;
        switch (key) {
            case GLFW_KEY_ESCAPE -> selection.clear();
            case GLFW_KEY_E -> { if (selected != null) overlays.agentEditor(selected); }
            case GLFW_KEY_F -> canvas.fit(true);
            case GLFW_KEY_G -> groupSelection();
            case GLFW_KEY_A -> { if (ctrl) { selection.clear(); agents.forEach(a -> selection.add(a.id())); } }
            case GLFW_KEY_C -> { if (ctrl) copyAgents(false); else swallowChar = false; }
            case GLFW_KEY_X -> { if (ctrl) copyAgents(true); else swallowChar = false; }
            case GLFW_KEY_V -> { if (ctrl) pasteAgents(canvas.pastePoint(), canvas.pasteBubble()); else swallowChar = false; }
            case GLFW_KEY_D -> { if (ctrl) duplicateAgents(); else swallowChar = false; }
            case GLFW_KEY_DELETE, GLFW_KEY_BACKSPACE -> { if (selected != null && selection.size() == 1) removeAgent(selected); }
            case GLFW_KEY_SLASH -> { if (shift) overlays.help(); }
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> chat.focusComposer();
            default -> swallowChar = false;
        }
    }

    // ── Team queries ──────────────────────────────────────────────────────

    Team.Agent agent(String id) {
        if (id == null) return null;
        return agents.stream().filter(a -> a.id().equals(id)).findFirst().orElse(null);
    }

    /** Lead of the main bubble — the agent that receives requests first. */
    Team.Agent head() {
        BubbleLayout.Bubble root = layout.root();
        Team.Agent lead = root == null ? null : agent(layout.lead(root));
        if (lead != null) return lead;
        return agents.stream().filter(a -> a.parent().isEmpty()).findFirst().orElse(agents.getFirst());
    }

    void select(String id) { selected = id; }

    /** What an agent is doing right now, for hover cards and chat headers (null when idle). */
    String doing(String agentId) { return doing.get(agentId); }

    // ── Team edits ────────────────────────────────────────────────────────

    /**
     * Team and bubble edits are fine while jobs run: each job works from a copy of the team taken when it started. Only
     * agents with a turn running or waiting can't be changed or removed ({@link #editable(Collection)}).
     */
    boolean editable() { return true; }

    /** False (with a toast) when one of these agents is working or has work waiting. */
    boolean editable(Collection<String> agentIds) {
        if (execution == null) return true;
        for (String id : agentIds) {
            if (!execution.agentBusy(id)) continue;
            Team.Agent a = agent(id);
            overlays.toast((a == null ? "That agent" : a.name()) + " is working. Stop it or wait for its turn to end before changing it.", Overlays.WARN);
            return false;
        }
        return true;
    }

    /** Applies a team or bubble change, re-derives reporting lines and validates, reporting failures as a toast. */
    boolean change(Runnable action, String success) {
        if (!editable()) return false;
        try {
            action.run();
            layout.reconcile(agents);
            agents = layout.syncAgents(agents);
            Team.validate(agents);
            unsaved = true;
            if (success != null) overlays.toast(success, Overlays.OK);
            return true;
        } catch (Exception e) {
            overlays.toast(e.getMessage(), Overlays.ERROR);
            return false;
        }
    }

    /** Adds an agent to a bubble (or to a new bubble under the main one at {@code point}) and opens its editor. */
    void addAgent(Point2D.Float point, BubbleLayout.Bubble into) {
        if (!editable()) return;
        String id = insertAgent(new Team.Agent(UUID.randomUUID().toString(), "New agent", "claude", "", "Describe this agent's role.", head().id(), "", "", false, nativeDefault), point, into);
        if (id == null) return;
        selected = id;
        selection.clear();
        selection.add(id);
        overlays.agentEditor(id);
    }

    /**
     * Adds a described agent from the phone, like addAgent but without the editor: into {@code bubbleId} beside its
     * members, or into a new bubble beside the main one. Returns the new id, or null when refused (with a toast).
     */
    String addAgent(String bubbleId, String name, String provider, String model, String role, String effort, String args) {
        return addAgent(bubbleId, name, provider, model, role, effort, args, false);
    }

    String addAgent(String bubbleId, String name, String provider, String model, String role, String effort, String args, boolean routes) {
        if (!editable()) return null;
        BubbleLayout.Bubble into = bubbleId == null ? null : layout.byId(bubbleId);
        if (bubbleId != null && into == null) { overlays.toast("That bubble no longer exists.", Overlays.WARN); return null; }
        BubbleLayout.Bubble near = into != null ? into : layout.root();
        Point2D.Float at = new Point2D.Float(0, 0);
        if (near != null) {
            Point2D.Float anchor = layout.anchor(near);
            float extent = TeamPhysics.estimatedExtent(near.members.size());
            at = into != null ? new Point2D.Float(anchor.x + extent + 6, anchor.y) : new Point2D.Float(anchor.x + extent + 110, anchor.y + 40);
        }
        String id = insertAgent(new Team.Agent(UUID.randomUUID().toString(), name, provider, model, role, head().id(), effort, args, routes, nativeDefault && "claude".equals(provider)), at, into);
        if (id != null) overlays.toast("Added " + name, Overlays.OK);
        return id;
    }

    private String insertAgent(Team.Agent agent, Point2D.Float point, BubbleLayout.Bubble into) {
        if (agents.size() >= 30) { overlays.toast("Teams are limited to 30 agents.", Overlays.WARN); return null; }
        String id = agent.id();
        agents.add(agent);
        layout.positions.put(id, new Point2D.Float(point.x, point.y));
        if (into != null) {
            into.members.add(id);
        } else {
            BubbleLayout.Bubble root = layout.root();
            layout.newBubble("New team", List.of(id), point.x, point.y, root == null ? "" : root.id);
        }
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
        if (canvas != null && ui != null) canvas.born(id);
        unsaved = true;
        return id;
    }

    void addAgent(Point2D.Float point) { addAgent(point, null); }

    // ── Copy and paste agents ─────────────────────────────────────────────

    /** The last copy, used when the system clipboard can't be read (and always in the offscreen smoke render). */
    private String lastCopiedAgents;

    private void putClipboard(String text) {
        lastCopiedAgents = text;
        if (!smoke && window != 0) glfwSetClipboardString(window, text);
    }

    /** Clipboard text for pasting agents: the system clipboard, or the last copy when that can't be read. */
    String clipboardAgents() {
        String text = smoke || window == 0 ? null : glfwGetClipboardString(window);
        return text != null ? text : lastCopiedAgents;
    }

    /** The selected agents in team order (or the one selected agent). */
    private List<Team.Agent> selectedAgents() {
        List<Team.Agent> out = new ArrayList<>();
        for (Team.Agent a : agents) if (selection.contains(a.id())) out.add(a);
        if (out.isEmpty() && agent(selected) != null) out.add(agent(selected));
        return out;
    }

    /** Ctrl C / Ctrl X: the selected agents' settings and arrangement onto the clipboard; cutting also removes them. */
    void copyAgents(boolean cut) {
        List<Team.Agent> picked = selectedAgents();
        if (picked.isEmpty()) { overlays.toast("Select agents to copy.", Overlays.INFO); return; }
        if (cut && !editable(picked.stream().map(Team.Agent::id).toList())) return;
        putClipboard(AgentClipboard.encode(picked, layout.positions));
        String what = picked.size() == 1 ? picked.getFirst().name() : picked.size() + " agents";
        if (!cut) { overlays.toast("Copied " + what, Overlays.OK); return; }
        if (picked.size() >= agents.size()) { overlays.toast("Copied " + what + ". A team needs at least one agent, so nothing was cut.", Overlays.WARN); return; }
        Set<String> ids = new HashSet<>();
        picked.forEach(a -> ids.add(a.id()));
        agents.removeIf(a -> ids.contains(a.id()));
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
        selection.removeAll(ids);
        if (selected == null || ids.contains(selected)) selected = head().id();
        ids.forEach(id -> conversations.close(Conversations.agentKey(id)));
        unsaved = true;
        overlays.toast("Cut " + what, Overlays.OK);
    }

    /**
     * Ctrl V: agents from the clipboard at {@code point}, keeping their arrangement: into {@code into}, or together
     * in a new bubble. Returns how many were pasted.
     */
    int pasteAgents(Point2D.Float point, BubbleLayout.Bubble into) {
        List<AgentClipboard.Copied> copied = AgentClipboard.decode(clipboardAgents());
        if (copied == null) { overlays.toast("Copy agents first: select them and press Ctrl C.", Overlays.INFO); return 0; }
        return insertCopies(copied, point, into);
    }

    /** Ctrl D: copies of the selected agents beside them, in the same bubble. The clipboard is left alone. */
    void duplicateAgents() {
        List<Team.Agent> picked = selectedAgents();
        if (picked.isEmpty()) { overlays.toast("Select agents to duplicate.", Overlays.INFO); return; }
        List<AgentClipboard.Copied> copies = AgentClipboard.decode(AgentClipboard.encode(picked, layout.positions));
        float cx = 0, cy = 0;
        int n = 0;
        for (Team.Agent a : picked) {
            Point2D.Float p = layout.positions.get(a.id());
            if (p != null) { cx += p.x; cy += p.y; n++; }
        }
        if (n > 0) { cx /= n; cy /= n; }
        insertCopies(copies, new Point2D.Float(cx + 36, cy + 28), layout.groupOf(picked.getFirst().id()));
    }

    private int insertCopies(List<AgentClipboard.Copied> copies, Point2D.Float point, BubbleLayout.Bubble into) {
        if (copies == null || copies.isEmpty() || !editable()) return 0;
        if (agents.size() + copies.size() > 30) {
            overlays.toast("Teams are limited to 30 agents; there's room for " + Math.max(0, 30 - agents.size()) + " more.", Overlays.WARN);
            return 0;
        }
        Set<String> taken = new HashSet<>();
        agents.forEach(a -> taken.add(a.name().toLowerCase(Locale.ROOT)));
        List<String> ids = new ArrayList<>();
        BubbleLayout.Bubble target = into;
        for (AgentClipboard.Copied c : copies) {
            Team.Agent a = c.agent();
            Team.Agent fresh = new Team.Agent(UUID.randomUUID().toString(), AgentClipboard.uniqueName(a.name(), taken), a.provider(), a.model(), a.role(), head().id(), a.effort(), a.args(), a.routes(), a.nativeMode());
            // The first copy starts a new bubble when there's no target; the rest join it.
            String id = insertAgent(fresh, new Point2D.Float(point.x + c.dx(), point.y + c.dy()), target);
            if (id == null) break;
            ids.add(id);
            if (target == null) target = layout.groupOf(id);
        }
        if (ids.isEmpty()) return 0;
        selection.clear();
        selection.addAll(ids);
        selected = ids.getFirst();
        if (into == null && target != null && canvas != null) canvas.bubbleBorn(target);
        Sounds.attach();
        String what = ids.size() == 1 ? agent(ids.getFirst()).name() : ids.size() + " agents";
        overlays.toast(into != null ? "Pasted " + what + " into “" + into.name + "”" : "Pasted " + what, Overlays.OK);
        return ids.size();
    }

    void removeAgent(String id) {
        if (!editable(List.of(id))) return;
        if (agents.size() <= 1) { overlays.toast("A team needs at least one agent.", Overlays.WARN); return; }
        Team.Agent removed = agent(id);
        agents.removeIf(a -> a.id().equals(id));
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
        selection.remove(id);
        if (id.equals(selected)) selected = head().id();
        conversations.close(Conversations.agentKey(id));
        unsaved = true;
        overlays.toast("Removed " + (removed == null ? "agent" : removed.name()), Overlays.OK);
    }

    void groupSelection() {
        if (selection.isEmpty()) { overlays.toast("Select agents first — shift-click or drag on the canvas.", Overlays.INFO); return; }
        if (!editable()) return;
        Set<String> ids = new LinkedHashSet<>(selection);
        overlays.prompt("New bubble", "Group " + ids.size() + (ids.size() == 1 ? " agent" : " agents") + " into a named team.", "New team", "Create", name -> {
            if (change(() -> canvas.bubbleBorn(layout.group(name, ids)), null)) {
                Sounds.attach();
                overlays.toast("Bubble “" + name + "” created", Overlays.OK);
            }
        });
    }

    /**
     * Makes an agent its team's lead ({@code lead} true) or hands the lead to the next member in the team (false). Nothing
     * changes when it already is (or isn't) the lead. Refused with a warning toast for an agent alone in its team, who
     * always leads it. Returns false when refused.
     */
    boolean setTeamLead(String agentId, boolean lead) {
        Team.Agent a = agent(agentId);
        BubbleLayout.Bubble home = layout.groupOf(agentId);
        if (a == null || home == null) { overlays.toast("That agent isn't in a team.", Overlays.WARN); return false; }
        if (home.members.size() == 1) { overlays.toast(a.name() + " is the only agent in “" + home.name + "”, so it leads it.", Overlays.WARN); return false; }
        boolean isLead = agentId.equals(layout.lead(home));
        if (lead == isLead) return true;
        if (lead) return change(() -> layout.setLead(home, agentId), a.name() + " now leads " + home.name);
        List<String> order = new ArrayList<>(home.members);
        String next = order.get((order.indexOf(agentId) + 1) % order.size());
        Team.Agent nextAgent = agent(next);
        return change(() -> layout.setLead(home, next), (nextAgent == null ? "The next member" : nextAgent.name()) + " now leads " + home.name);
    }

    void updateAgent(String id, String name, String provider, String model, String role, String effort, String args) { updateAgent(id, name, provider, model, role, effort, args, null); }

    void updateAgent(String id, String name, String provider, String model, String role, String effort, String args, Boolean routes) { updateAgent(id, name, provider, model, role, effort, args, routes, null); }

    /** {@code routes} and {@code nativeMode} null keep the agent's current choice. */
    void updateAgent(String id, String name, String provider, String model, String role, String effort, String args, Boolean routes, Boolean nativeMode) {
        for (int i = 0; i < agents.size(); i++) {
            Team.Agent old = agents.get(i);
            if (old.id().equals(id)) agents.set(i, new Team.Agent(id, name, provider, model, role, old.parent(), effort, args,
                    routes == null ? old.routes() : routes, nativeMode == null ? old.nativeMode() : nativeMode));
        }
        unsaved = true;
    }

    void save() {
        if (!persist) return;
        try {
            // In Claude mode the sessions are what there is to save; the team's files stay as the user left them.
            if (claude.on()) {
                claude.save(storage.resolve("claude.properties"));
            } else {
                agents = layout.syncAgents(agents);
                Team.save(storage.resolve("team.properties"), agents);
                layout.save(storage.resolve("bubbles.properties"));
            }
            unsaved = false;
            if (overlays != null) overlays.toast(claude.on() ? "Sessions saved" : "Team and bubbles saved", Overlays.OK);
        } catch (Exception e) {
            if (overlays != null) overlays.toast(e.getMessage(), Overlays.ERROR);
        }
    }

    // ── Team templates ────────────────────────────────────────────────────

    private Path demoTemplates;

    /** Saved team layouts, shared by every project: templates/ in the data folder, a throwaway folder in demos and tests. */
    final TeamTemplates templates = new TeamTemplates(() -> {
        if (GpuWorkspace.this.persist) return GpuWorkspace.this.store.root.resolve("templates");
        if (demoTemplates == null) demoTemplates = temporaryStore().resolve("templates");
        return demoTemplates;
    });

    private Path demoLearn;

    /** The phone's Java course (REMOTE.md, Learn): content from assets, progress in learn/ at the data folder root (a throwaway folder in demos and tests). */
    final Learn learn = new Learn(Assets.root().resolve("learn/java"), () -> {
        if (GpuWorkspace.this.persist) return GpuWorkspace.this.store.root.resolve("learn");
        if (demoLearn == null) demoLearn = temporaryStore().resolve("learn");
        return demoLearn;
    });

    /** The open project's folder name, which templates turn into {project}. */
    String projectName() {
        Path name = projectPath().getFileName();
        return name == null ? repo : name.toString();
    }

    /** Team menu, canvas menu: save the current layout as a template (asks for a name). */
    void saveTeamTemplate() { overlays.saveTemplate(); }

    /** Team menu, canvas menu, the starter team's hint: the templates manager. */
    void openTeamTemplates() { templates.reload(); overlays.templates(); }

    /**
     * Saves the team as template {@code name}. A name another template has is replaced only with {@code overwrite}
     * (keeping its id); otherwise returns that template without saving. Returns the saved template, or null after an
     * error toast.
     */
    TeamTemplates.Template saveTemplate(String name, boolean placeholders, boolean overwrite) {
        String problem = TeamTemplates.nameProblem(name);
        if (problem != null) { overlays.toast(problem, Overlays.WARN); return null; }
        TeamTemplates.Template existing = templates.byName(name);
        if (existing != null && !overwrite) return existing;
        try {
            agents = layout.syncAgents(agents);
            TeamTemplates.Template t = TeamTemplates.capture(existing != null ? existing.id() : TeamTemplates.newId(), name,
                    existing != null ? existing.created() : System.currentTimeMillis(), agents, layout, projectName(), placeholders);
            TeamTemplates.Template saved = templates.write(t);
            overlays.toast((existing != null ? "Replaced template “" : "Saved template “") + saved.name() + "”", Overlays.OK);
            return saved;
        } catch (IOException | RuntimeException e) {
            overlays.toast("Couldn't save the template: " + e.getMessage(), Overlays.ERROR);
            return null;
        }
    }

    /**
     * Applies a template: REPLACE swaps the whole team for it, ADD puts it beside the team under the main bubble. Refused
     * during a run, like other team edits. Returns what was added, or null when refused (with a toast).
     */
    TeamTemplates.Applied applyTemplate(String id, TeamTemplates.Mode mode) {
        TeamTemplates.Template t = templates.byId(id);
        if (t == null) { overlays.toast("That template no longer exists.", Overlays.WARN); return null; }
        if (mode == TeamTemplates.Mode.REPLACE && busy) { overlays.toast("Replacing the team waits until nothing is running.", Overlays.WARN); return null; }
        BubbleLayout result = new BubbleLayout();
        TeamTemplates.Applied applied;
        try {
            Point2D.Float at = canvas != null && ui != null ? canvas.viewCenter() : new Point2D.Float(0, 0);
            applied = TeamTemplates.apply(t, mode, agents, layout, result, projectName(), at);
        } catch (IllegalArgumentException e) {
            overlays.toast(e.getMessage(), Overlays.WARN);
            return null;
        }
        Set<String> kept = new HashSet<>();
        applied.agents().forEach(a -> kept.add(a.id()));
        List<String> gone = new ArrayList<>();
        agents.forEach(a -> { if (!kept.contains(a.id())) gone.add(Conversations.agentKey(a.id())); });
        layout.bubbles.forEach(b -> { if (result.byId(b.id) == null) gone.add(Conversations.bubbleKey(b.id)); });
        String message = mode == TeamTemplates.Mode.REPLACE
                ? "The team is now “" + t.name() + "”"
                : "Added “" + t.name() + "”: " + TeamTemplates.summary(applied.agentIds().size(), applied.bubbleIds().size());
        boolean changed = change(() -> {
            TeamTemplates.copy(result, layout);
            agents = new ArrayList<>(applied.agents());
        }, null);
        if (!changed) return null;
        gone.forEach(conversations::close);
        selection.clear();
        if (mode == TeamTemplates.Mode.REPLACE) {
            selected = head().id();
            selection.add(selected);
        } else {
            selection.addAll(applied.agentIds());
            selected = applied.agentIds().getFirst();
        }
        if (canvas != null && ui != null) {
            if (mode == TeamTemplates.Mode.REPLACE) canvas.projectChanged();
            applied.agentIds().forEach(canvas::born);
            for (String b : applied.bubbleIds()) canvas.bubbleBorn(layout.byId(b));
            canvas.fit(true);
        }
        center = Center.TEAM;
        Sounds.attach();
        overlays.toast(message, Overlays.OK);
        return applied;
    }

    // ── Navigation hooks used by panels ───────────────────────────────────

    /** Opens (and focuses) a chat: "agent:&lt;id&gt;" or "bubble:&lt;id&gt;". Does nothing without a window. */
    void openChat(String key) {
        if (chat != null) chat.open(key);
        reloadHistoryIfEmpty(key);
    }

    /**
     * A session's chat that is pointed at a Claude Code conversation but has nothing in it reads that
     * conversation back in. That is what makes "continue" stick: the chat remembers which conversation
     * it is on (in {@code chats/sessions.properties}, so it survives a restart), and opening it shows
     * that conversation again rather than an empty box you have to carry on from blind.
     */
    private void reloadHistoryIfEmpty(String key) {
        if (!claude.on() || !Conversations.agentKey(Conversations.targetId(key)).equals(key)) return;
        String id = Conversations.targetId(key);
        if (claude.byId(id) == null || !conversations.thread(key).messages.isEmpty()) return;
        String cli = cliSessionOf(id);
        if (cli != null && !cli.isBlank()) loadHistory(id, cli, true);
    }

    /** Opens a chat with text placed in its composer, e.g. a code reference from the editor. */
    void prefillChat(String key, String text) { chat.prefill(key, text); }

    /** Shows a file in the code view. {@code line} is 1-based, or 0 to keep the scroll position. */
    void openFile(Path file, int line) {
        center = Center.CODE;
        code.open(file, line);
    }

    Path projectPath() { return Path.of(repo); }

    // ── Terminal (hook shared by the menu bar and the terminal panel) ─────

    /** Whether the Terminal panel is showing in place of the Live panel. */
    boolean terminalOpen;

    /** View → Terminal, Alt F12 and the terminal icon: swaps the Live panel for the Terminal panel and back. */
    void toggleTerminal() {
        terminalOpen = !terminalOpen;
        // Output only wakes the frame loop while the panel shows it.
        terminals.desktopWatching = terminalOpen;
        if (ui != null) ui.focus(terminalOpen ? TerminalPanel.FOCUS : null);
    }

    // ── Builds ────────────────────────────────────────────────────────────

    private boolean teamRunWasBusy;

    /** When the option is on, builds the chosen configuration where the team run just worked (its worktree, or the project). */
    void buildAfterRun() {
        Builds.Config c = builds.afterRun();
        if (c == null) return;
        if (builds.busy()) { overlays.toast("Didn't build after the run: “" + builds.running().config().name() + "” is still building.", Overlays.WARN); return; }
        startBuild(c, runIsolated && runDir != null ? runDir : null, "after-run");
    }

    /** Ctrl B and the rail's hammer: build the chosen configuration, or show the build already running. */
    void buildShortcut() {
        live.showTab(LivePanel.BUILD);
        if (builds.busy()) return;
        Builds.Config c = builds.selected();
        if (c == null) { overlays.toast("No build tool found here. Add a command from the build menu in Live.", Overlays.INFO); return; }
        startBuild(c, null, "user");
    }

    /**
     * Starts a build of the open project ({@code folder} null) or of a team run's worktree. Returns null when it started,
     * else why not (also shown as a toast).
     */
    String startBuild(Builds.Config c, Path folder, String why) {
        String refused = buildRefusal(folder);
        if (refused == null) refused = builds.start(c, folder, why);
        return buildStarted(refused);
    }

    /** A one-off command in the open project (the phone's, or Run a command in the build menu). */
    String runBuildCommand(String command, String why) {
        String refused = buildRefusal(null);
        if (refused == null) refused = builds.runCommand(command, null, why);
        return buildStarted(refused);
    }

    private String buildRefusal(Path folder) {
        if (busy && !runIsolated && (folder == null || folder.equals(projectPath()))) return "A team run is editing the project folder. Build when it finishes.";
        return null;
    }

    private String buildStarted(String refused) {
        if (refused != null) { overlays.toast(refused, Overlays.WARN); return refused; }
        if (live != null) live.showTab(LivePanel.BUILD);
        Sounds.click();
        return null;
    }

    private void buildFinished(BuildRunner.Result result, BuildRunner.Run run) {
        String name = "“" + result.name() + "”";
        if (result.stopped()) overlays.toast("Stopped " + name, Overlays.INFO);
        else if (result.ok()) overlays.toast(name + " succeeded in " + LivePanel.clock(result.seconds()), Overlays.OK);
        else overlays.toast(name + " failed" + (result.problems() > 0 ? ": " + result.problems() + (result.problems() == 1 ? " problem" : " problems") : " with exit code " + result.exit()), Overlays.ERROR);
        if (!"after-run".equals(run.why()) || result.stopped()) return;
        // A build after a team run reports into the main bubble's chat, where the team's work was reported.
        BubbleLayout.Bubble root = layout.root();
        if (root == null) return;
        StringBuilder text = new StringBuilder(result.ok() ? "Build " + name + " passed after the run (" + LivePanel.clock(result.seconds()) + ")."
                : "Build " + name + " failed after the run" + (result.problems() > 0 ? " with " + result.problems() + (result.problems() == 1 ? " problem:" : " problems:") : " (exit code " + result.exit() + ")."));
        if (!result.ok()) appendProblems(text, builds.problems(), 8);
        postMessage(Conversations.bubbleKey(root.id), "system", text.toString(), Conversations.Kind.REPORT);
    }

    private static void appendProblems(StringBuilder text, List<Builds.Problem> problems, int max) {
        for (int i = 0; i < Math.min(max, problems.size()); i++) {
            Builds.Problem p = problems.get(i);
            text.append("\n").append(i + 1).append(". ").append(p.path() == null ? "" : p.path() + (p.line() > 0 ? ":" + p.line() : "") + " ")
                    .append(p.severity().equals("warning") ? "warning: " : "").append(p.message());
        }
        if (problems.size() > max) text.append("\n…and ").append(problems.size() - max).append(" more.");
    }


    /** The data folder, or null when nothing is saved (smoke render, demos). */
    Path dataFolder() { return persist ? store.root : null; }

    /** Settings, Project data, Change…: picks a folder, then asks before moving everything there. */
    void chooseDataFolder() {
        if (!persist) return;
        String refused = projectSwitchRefusal();
        if (refused != null) { overlays.toast(refused.replace("switching projects", "moving project data"), Overlays.WARN); return; }
        Path current = store.root;
        Thread.ofVirtual().start(() -> {
            String path = null;
            try {
                Path start = current.getParent() == null ? current : current.getParent();
                Process p = new ProcessBuilder("zenity", "--file-selection", "--directory", "--title=Where Pointbridge keeps project data", "--filename=" + start + "/")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (p.waitFor() == 0 && !out.isEmpty()) path = out;
            } catch (IOException e) {
                post(() -> overlays.toast("Choosing a folder needs zenity.", Overlays.WARN));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (path == null) return;
            Path chosen = Path.of(path).toAbsolutePath().normalize();
            post(() -> {
                if (chosen.equals(store.root)) return;
                boolean existing = Files.exists(chosen.resolve("projects.json"));
                String size = String.format(Locale.ROOT, "%.1f MB", ProjectStore.size(store.root) / 1048576.0);
                if (existing) overlays.confirm("Use this data folder?", chosen + " already holds Pointbridge data. Projects will open with the teams and chats saved there; the current folder stays as it is.", "Use it", () -> changeDataFolder(chosen));
                else overlays.confirm("Move project data?", "Every project's team, chats and attachments (" + size + ") move to " + chosen + ". They're copied and checked before the old folder is removed.", "Move", () -> changeDataFolder(chosen));
            });
        });
    }

    /**
     * Makes {@code folder} the data folder: moves the current one there (copied, verified, then removed), or, when it
     * already holds Pointbridge data, switches to it as it is. Remembered for the next start. Returns null when done.
     */
    String changeDataFolder(Path folder) { return changeDataFolder(folder, System.getenv()); }

    /** {@link #changeDataFolder(Path)} with the environment that says where the choice is remembered (tests use a temporary one). */
    String changeDataFolder(Path folder, Map<String, String> env) {
        Path target = folder.toAbsolutePath().normalize();
        if (!persist || target.equals(store.root)) return null;
        String refused = projectSwitchRefusal();
        boolean existing = Files.exists(target.resolve("projects.json"));
        if (refused == null) {
            try {
                saveWorkspace();
                saveSettings();
                if (!existing) ProjectStore.move(store.root, target);
                if (env.get("POINTBRIDGE_DATA") == null) ProjectStore.rememberRoot(env, target);
            } catch (IOException | RuntimeException e) {
                refused = "Couldn't " + (existing ? "switch to " : "move project data to ") + target + ": " + e.getMessage();
            }
        }
        if (refused != null) {
            if (overlays != null) overlays.toast(refused.replace("switching projects", "moving project data"), Overlays.ERROR);
            return refused;
        }
        store = new ProjectStore(target);
        projects = new Projects(store.indexFile(), ProjectStore.home(env));
        storage = workspaceOrTemporary(projectPath());
        attachments = new Attachments(storage.resolve("attachments"));
        if (existing) {
            loadWorkspace();
            selection.clear();
            selected = head().id();
            selection.add(selected);
            if (chat != null) chat.reset();
            if (canvas != null) canvas.projectChanged();
        }
        projects.opened(projectPath(), System.currentTimeMillis());
        if (remote != null) {
            remote.relocate(store.remoteFile());
            remote.projectChanged();
        }
        if (window != 0) discoverProjects();
        if (overlays != null) overlays.toast("Project data now lives in " + target, Overlays.OK);
        return null;
    }

    /** The Project menu under the tree's header: projects (the open one ticked), then Open folder… and Manage projects…. */
    void projectMenu(float x, float y) {
        if (persist) discoverProjects(); // folders made since start show up next time the menu opens
        List<Projects.Entry> entries = projects.entries(projectPath());
        List<Overlays.Item> items = new ArrayList<>();
        int shown = 0;
        for (Projects.Entry e : entries) {
            if (shown++ == PROJECT_MENU_ROWS) break;
            boolean current = e.path().equals(projectPath());
            String label = e.name() + (e.tool() == null ? "" : "\t" + e.tool());
            items.add(current ? Overlays.Item.of("check", label, () -> { })
                    : Overlays.Item.of(e.id() == null ? "folder" : "folder-git-2", label, () -> openProject(e.path())));
        }
        if (!items.isEmpty()) items.add(Overlays.Item.divider());
        items.add(Overlays.Item.of("folder-open", "Open folder…", this::chooseProject));
        items.add(Overlays.Item.of("layers", entries.size() > PROJECT_MENU_ROWS ? "All projects (" + entries.size() + ")…" : "Manage projects…", overlays::projects));
        overlays.menu(x, y, items);
    }

    static final int PROJECT_MENU_ROWS = 10;

    /** Open folder…: picks a folder and opens it as a project. */
    void chooseProject() {
        String refused = projectSwitchRefusal();
        if (refused != null) { overlays.toast(refused, Overlays.WARN); return; }
        Thread.ofVirtual().start(() -> {
            String path = null;
            try {
                Process p = new ProcessBuilder("zenity", "--file-selection", "--directory", "--title=Open project", "--filename=" + repo + "/")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (p.waitFor() == 0 && !out.isEmpty()) path = out;
            } catch (IOException e) {
                path = swingChooser();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String chosen = path;
            post(() -> { if (chosen != null) openProject(Path.of(chosen)); });
        });
    }

    private String swingChooser() {
        String[] result = new String[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                Theme.install();
                JFileChooser chooser = new JFileChooser(repo);
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) result[0] = chooser.getSelectedFile().getAbsolutePath();
            });
        } catch (Exception e) {
            post(() -> overlays.toast("Folder picker unavailable: " + e.getMessage(), Overlays.ERROR));
        }
        return result[0];
    }

    // ── Callbacks for the execution engine (call through post from other threads) ──

    /** Runs a task on the UI thread and wakes the loop. Safe from any thread. */
    void post(Runnable task) {
        pending.add(task);
        if (window != 0) glfwPostEmptyEvent();
    }

    void setRunning(boolean running, String runStatus) {
        if (running && !busy) runStarted = ui.time;
        busy = running;
        status = runStatus;
        if (!running) {
            outputPartial.forEach((agentId, rest) -> { if (!rest.isEmpty()) log.add(new LogLine(agentId, rest, ui.time)); });
            outputPartial.clear();
        }
    }

    /** Sets an agent's status (null clears it) and a short description of what it is doing. */
    void setAgentState(String agentId, String agentStatus, String what) {
        if (agentStatus == null) statuses.remove(agentId); else statuses.put(agentId, agentStatus);
        if (what == null) doing.remove(agentId); else doing.put(agentId, what);
        statusChanged.put(agentId, ui.time);
    }

    void clearAgentStates() {
        statuses.clear();
        doing.clear();
    }

    void addActivity(String agentId, String kind, String detail, String path) {
        activity.add(new Activity(agentId, kind, detail, path, System.currentTimeMillis(), ui.time));
        while (activity.size() > 3000) activity.removeFirst();
    }

    /** Raw CLI output per agent; only complete lines become rows. */
    void appendOutput(String agentId, String chunk) {
        String text = outputPartial.getOrDefault(agentId, "") + chunk;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                String line = text.substring(start, i);
                if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
                log.add(new LogLine(agentId, line, ui.time));
                start = i + 1;
            }
        }
        outputPartial.put(agentId, text.substring(start));
        while (log.size() > 5000) log.removeFirst();
    }

    /** Posts a chat message on the UI thread's clock and schedules the chats to be saved. A one-agent team's group messages go to its agent's chat. */
    Conversations.Message postMessage(String key, String author, String text, Conversations.Kind kind) {
        return postMessage(key, author, text, kind, List.of());
    }

    Conversations.Message postMessage(String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) {
        return postMessage(key, author, text, kind, files, List.of());
    }

    /** The same holding the agent turns it came out of. */
    Conversations.Message postMessage(String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files, List<AgentProcess.Run> runs) {
        chatsDirty = true;
        return conversations.post(chatKey(key), author, text, kind, ui == null ? 0 : ui.time, files, runs);
    }

    /** A step or result reached a turn a message already holds (a report or hand-off row after the reply): save it too. */
    void processChanged(String id) {
        AgentProcess.Run run = processes.get(id);
        if (run != null && processes.attached(run)) chatsDirty = true;
    }

    /** Reads a saved turn's steps when someone opens it; false when they aren't kept (or nothing is saved in a demo). */
    boolean loadProcessSteps(String key, AgentProcess.Run run) {
        if (run.loaded()) return true;
        return persist && AgentProcess.loadSteps(storage.resolve("chats"), key, run);
    }

    /** Deletes attachments that no message or composer uses once they are a day old; the sweep runs off the UI thread. */
    private void cleanAttachments(double now) {
        attachmentsCleanedAt = now;
        // Saved chats that exist but didn't load (an unreadable folder) must not make every file look unused.
        if (conversations.threads.values().stream().allMatch(t -> t.messages.isEmpty()) && Files.isDirectory(storage.resolve("chats"))) return;
        Set<String> used = new HashSet<>();
        for (Conversations.Thread thread : conversations.threads.values()) {
            for (Conversations.Message m : thread.messages) for (Attachments.Attachment a : m.attachments()) used.add(a.id());
            for (Attachments.Attachment a : thread.pending) used.add(a.id());
        }
        Attachments store = attachments;
        Thread.ofVirtual().name("pointbridge-attachment-cleanup").start(() -> store.cleanup(used));
    }

    /** Opens a file in the desktop's default app (a video in the system player, a PDF in the viewer). */
    void openExternally(Path file) {
        if (smoke) return;
        Thread.ofVirtual().name("pointbridge-open").start(() -> {
            try {
                Process p = new ProcessBuilder("xdg-open", file.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() != 0)
                    post(() -> overlays.toast("No app could open " + file.getFileName() + ".", Overlays.WARN));
            } catch (IOException e) {
                post(() -> overlays.toast("Opening files needs xdg-open.", Overlays.WARN));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ── Chats of one-agent teams ──────────────────────────────────────────

    /** The thread a chat key's messages live in: a bubble with one member has no group chat, so its traffic is its agent's chat. */
    String chatKey(String key) {
        if (!Conversations.isBubble(key)) return key;
        BubbleLayout.Bubble b = layout.byId(Conversations.targetId(key));
        return b != null && b.members.size() == 1 ? Conversations.agentKey(b.members.iterator().next()) : key;
    }

    /**
     * The team an agent's chat speaks for: the agent's bubble when the agent is alone in it and it controls other bubbles
     * (so a message there is a request to the team and can be delegated), else null (a direct chat).
     */
    BubbleLayout.Bubble teamOfChat(String key) {
        if (key == null || !key.startsWith("agent:")) return null;
        BubbleLayout.Bubble b = layout.groupOf(Conversations.targetId(key));
        return b != null && b.members.size() == 1 && !layout.children(b).isEmpty() ? b : null;
    }

    /** The agent who takes a message sent to {@code key} first: the chat's agent, or the lead of the team it asks. */
    String answeringAgent(String key) {
        String target = chatKey(key);
        BubbleLayout.Bubble team = teamOfChat(target);
        if (team == null && !Conversations.isBubble(target)) return Conversations.targetId(target);
        BubbleLayout.Bubble b = team != null ? team : layout.byId(Conversations.targetId(target));
        return b == null ? null : layout.lead(b);
    }

    /** Sends a chat message the way the desktop composer does: to a bubble, to the team a lone agent's chat speaks for, or to the agent. */
    void sendChat(String key, String text) { sendChat(key, text, List.of()); }

    /** The same with files from the attachment store (the text may then be blank). */
    void sendChat(String key, String text, List<Attachments.Attachment> files) {
        String target = chatKey(key);
        // Claude mode has no teams: a message is always the session's own, so no coordination path can start.
        BubbleLayout.Bubble team = claude.on() ? null : teamOfChat(target);
        if (files.isEmpty()) {
            if (team != null) execution.sendToBubble(team.id, text);
            else if (Conversations.isBubble(target)) execution.sendToBubble(Conversations.targetId(target), text);
            else execution.sendToAgent(Conversations.targetId(target), text);
        } else {
            if (team != null) execution.sendToBubble(team.id, text, files);
            else if (Conversations.isBubble(target)) execution.sendToBubble(Conversations.targetId(target), text, files);
            else execution.sendToAgent(Conversations.targetId(target), text, files);
        }
    }

    /**
     * Moves the group-chat history of bubbles that are down to one member into that agent's chat, in time order, so nothing
     * saved becomes invisible. The agent's thread is rebuilt (a new object), which tells the phone remote to reload it.
     * Cheap when nothing needs moving; the main loop calls it every iteration.
     */
    void foldSoloThreads() {
        for (BubbleLayout.Bubble b : layout.bubbles) {
            if (b.members.size() != 1) continue;
            String groupKey = Conversations.bubbleKey(b.id);
            Conversations.Thread group = conversations.threads.get(groupKey);
            if (group == null) continue;
            String agentKey = Conversations.agentKey(b.members.iterator().next());
            Conversations.Thread old = conversations.threads.get(agentKey);
            Conversations.Thread merged = new Conversations.Thread(agentKey);
            List<Conversations.Message> all = new ArrayList<>();
            if (old != null) all.addAll(old.messages);
            all.addAll(group.messages);
            all.sort(Comparator.comparingLong(Conversations.Message::at));
            merged.messages.addAll(all.subList(Math.max(0, all.size() - 2000), all.size()));
            if (old != null) {
                merged.draft.set(old.draft.value());
                merged.pastes.adopt(old.pastes);
                merged.typing.addAll(old.typing);
                merged.unread = old.unread;
                merged.pending.addAll(old.pending);
            }
            if (merged.draft.isBlank()) {
                merged.draft.set(group.draft.value());
                merged.pastes.adopt(group.pastes);
            }
            for (Attachments.Attachment a : group.pending) if (!merged.pending.contains(a)) merged.pending.add(a);
            merged.typing.addAll(group.typing);
            merged.unread += group.unread;
            conversations.threads.remove(groupKey);
            conversations.threads.put(agentKey, merged);
            int tab = conversations.open.indexOf(groupKey);
            if (tab >= 0) {
                conversations.open.remove(tab);
                if (!conversations.open.contains(agentKey)) conversations.open.add(tab, agentKey);
            }
            if (groupKey.equals(conversations.active)) conversations.active = agentKey;
            chatsDirty = true;
        }
    }

    /** Writes the chats worth keeping (the frame loop and quitting call it; tests flush with it). */
    void saveChats() {
        chatsDirty = false;
        chatsSavedAt = window == 0 ? 0 : glfwGetTime();
        if (!persist) return;
        conversations.retain(chatKeys());
        try {
            conversations.save(storage.resolve("chats"));
        } catch (IOException e) {
            overlays.toast("Could not save chats: " + e.getMessage(), Overlays.ERROR);
        }
    }

    // ── Settings ──────────────────────────────────────────────────────────

    void setZoom(float value) {
        zoom = Math.round(Ui.clamp(value, .7f, 1.6f) * 20) / 20f;
        saveSettings();
        overlays.toast("Interface scale " + Math.round(zoom * 100) + "%", Overlays.INFO);
    }

    void setReducedMotion(boolean value) {
        reducedMotion = value;
        if (ui != null) ui.instant = value;
        saveSettings();
    }

    void setAiCompletion(boolean on) {
        aiCompletion = on;
        if (!on) code.dismissSuggestion();
        InlineCompletion.refresh(ui.time, 0, InlineCompletion.base(), () -> post(() -> dirty = true));
        saveSettings();
    }

    void setAiModel(String model) {
        if (model == null || model.isBlank()) return;
        aiModel = model;
        code.dismissSuggestion();
        saveSettings();
    }

    void setAiLines(int lines) {
        aiLines = aiLinesChoice(lines);
        saveSettings();
    }

    /** The nearest offered suggestion length. */
    static int aiLinesChoice(int lines) {
        int best = InlineCompletion.LINE_CHOICES[0];
        for (int c : InlineCompletion.LINE_CHOICES) if (Math.abs(c - lines) < Math.abs(best - lines)) best = c;
        return best;
    }

    /** Chrome around a session's terminal, or the bare screen. Saved with the other interface settings. */
    void setSessionChrome(boolean on) {
        sessionChrome = on;
        saveSettings();
        dirty = true;
    }

    void setProcessView(int value) {
        processView = Math.max(PROCESS_COLLAPSED, Math.min(PROCESS_HIDDEN, value));
        saveSettings();
    }

    static String processViewName(int value) {
        return switch (value) { case PROCESS_EXPANDED -> "expanded"; case PROCESS_HIDDEN -> "hidden"; default -> "collapsed"; };
    }

    /** A saved or sent choice; -1 when it isn't one. */
    static int processViewValue(String name) {
        return switch (name == null ? "" : name) { case "collapsed" -> PROCESS_COLLAPSED; case "expanded" -> PROCESS_EXPANDED; case "hidden" -> PROCESS_HIDDEN; default -> -1; };
    }

    /** Budget mode: Claude turns run as sonnet at xhigh instead of opus at ultracode, until it is switched off again. */
    void setBudget(boolean value) {
        budgetMode = value;
        saveSettings();
        if (overlays != null) overlays.toast(value ? "Budget mode on: Claude agents run as sonnet, thinking at most xhigh."
                : "Budget mode off: agents run as the team says.", Overlays.INFO);
    }

    /** Whether a new Claude agent starts in native mode; the per-agent switch in its editor still decides afterwards. */
    void setNativeDefault(boolean value) {
        nativeDefault = value;
        saveSettings();
        if (overlays != null) overlays.toast(value ? "New Claude agents start as native Claude Code sessions."
                : "New Claude agents use Pointbridge's prompts.", Overlays.INFO);
    }

    /** Effort from difficulty: the router's verdict caps a Claude turn's thinking, until it is switched off again. */
    void setEffortFromDifficulty(boolean value) {
        effortFromDifficulty = value;
        saveSettings();
        if (overlays != null) overlays.toast(value ? "Effort from difficulty on: small requests think at high, medium at xhigh."
                : "Effort from difficulty off: agents think at the effort the team says.", Overlays.INFO);
    }

    void setIsolateRuns(boolean value) {
        isolateRuns = value;
        saveSettings();
    }

    void setDiscussionRounds(int value) {
        discussionRounds = Math.max(0, Math.min(3, value));
        saveSettings();
    }

    void setTheme(Palette.Theme value) {
        Palette.apply(value);
        dirty = true;
        saveSettings();
    }

    void setSounds(int value) {
        sounds = Math.max(Sounds.OFF, Math.min(Sounds.NORMAL, value));
        Sounds.setLevel(sounds);
        saveSettings();
    }

    /** A saved frame-rate choice: one of FramePacer.CAPS, "display" for the display's rate. */
    static int frameCap(String value) {
        if ("display".equals(value)) return 0;
        try {
            int v = Integer.parseInt(value.trim());
            for (int cap : FramePacer.CAPS) if (cap == v) return v;
        } catch (NumberFormatException ignored) { }
        return FramePacer.DEFAULT_CAP;
    }

    void setGpuChoice(String choice) {
        if (choice.equals(gpuChoice)) return;
        gpuChoice = choice;
        saveSettings();
        overlays.toast(GpuChoice.NVIDIA.equals(choice) ? "Pointbridge will draw on the NVIDIA GPU after a restart" : "Pointbridge will draw on the integrated GPU after a restart", Overlays.INFO);
    }

    void setFrameCap(int cap) {
        pacer.cap = cap;
        dirty = true;
        saveSettings();
    }

    void setBackdrop(int value) {
        backdrop = Math.max(LiquidGlass.BACKDROP_GRAVITY, Math.min(LiquidGlass.BACKDROP_PLAIN, value));
        saveSettings();
    }

    private void loadSettings() {
        String env = System.getenv("POINTBRIDGE_SCALE");
        Path file = persist ? store.settingsFile() : null;
        Properties p = new Properties();
        try {
            if (file != null && Files.exists(file)) try (Reader r = Files.newBufferedReader(file)) { p.load(r); }
            zoom = Ui.clamp(Float.parseFloat(p.getProperty("zoom", "1")), .7f, 1.6f);
            reducedMotion = Boolean.parseBoolean(p.getProperty("reducedMotion", "false"));
            processView = Math.max(0, processViewValue(p.getProperty("processView", "collapsed")));
            sessionChrome = Boolean.parseBoolean(p.getProperty("sessionChrome", "true"));
            sessionView = ClaudeSessions.TERMINAL.equals(p.getProperty("sessionView", ClaudeSessions.CHAT))
                    ? ClaudeSessions.TERMINAL : ClaudeSessions.CHAT;
            aiCompletion = Boolean.parseBoolean(p.getProperty("aiCompletion", "true"));
            aiModel = p.getProperty("aiModel", InlineCompletion.DEFAULT_MODEL).strip();
            try { aiLines = aiLinesChoice(Integer.parseInt(p.getProperty("aiLines", "4"))); } catch (NumberFormatException e) { aiLines = 4; }
            pacer.cap = frameCap(p.getProperty("frameRate", String.valueOf(FramePacer.DEFAULT_CAP)));
            gpuChoice = GpuChoice.NVIDIA.equals(p.getProperty("gpu")) ? GpuChoice.NVIDIA : GpuChoice.INTEGRATED;
            isolateRuns = Boolean.parseBoolean(p.getProperty("isolateRuns", "true"));
            budgetMode = Boolean.parseBoolean(p.getProperty("budget", "false"));
            nativeDefault = Boolean.parseBoolean(p.getProperty("nativeDefault", "false"));
            effortFromDifficulty = Boolean.parseBoolean(p.getProperty("effortFromDifficulty", "false"));
            discussionRounds = Math.max(0, Math.min(3, Integer.parseInt(p.getProperty("discussionRounds", "1"))));
            Palette.apply(Palette.byId(p.getProperty("theme", "pointbridge-dark")));
            sounds = switch (p.getProperty("sounds", "normal")) {
                case "off" -> Sounds.OFF;
                case "quiet" -> Sounds.QUIET;
                default -> Sounds.NORMAL;
            };
            backdrop = switch (p.getProperty("backdrop", "gravity")) {
                case "smoke" -> LiquidGlass.BACKDROP_SMOKE;
                case "grain" -> LiquidGlass.BACKDROP_GRAIN;
                case "contours" -> LiquidGlass.BACKDROP_CONTOURS;
                case "plain" -> LiquidGlass.BACKDROP_PLAIN;
                default -> LiquidGlass.BACKDROP_GRAVITY; // includes "clouds", the previous default
            };
        } catch (Exception ignored) {
            zoom = 1;
        }
        if (env != null && !env.isBlank()) {
            try {
                float v = Float.parseFloat(env);
                if (Float.isFinite(v) && v >= .5f && v <= 4) zoom = v;
            } catch (NumberFormatException ignored) {
                System.err.println("POINTBRIDGE_SCALE must be a number between 0.5 and 4.");
            }
        }
    }

    private void saveSettings() {
        if (!persist) return;
        try {
            Properties p = new Properties();
            p.setProperty("zoom", Float.toString(zoom));
            p.setProperty("reducedMotion", Boolean.toString(reducedMotion));
            p.setProperty("processView", processViewName(processView));
            p.setProperty("sessionChrome", Boolean.toString(sessionChrome));
            p.setProperty("sessionView", sessionView);
            p.setProperty("aiCompletion", Boolean.toString(aiCompletion));
            p.setProperty("aiModel", aiModel);
            p.setProperty("aiLines", Integer.toString(aiLines));
            p.setProperty("frameRate", pacer.cap <= 0 ? "display" : Integer.toString(pacer.cap));
            p.setProperty("gpu", gpuChoice);
            p.setProperty("isolateRuns", Boolean.toString(isolateRuns));
            p.setProperty("budget", Boolean.toString(budgetMode));
            p.setProperty("nativeDefault", Boolean.toString(nativeDefault));
            p.setProperty("effortFromDifficulty", Boolean.toString(effortFromDifficulty));
            p.setProperty("discussionRounds", Integer.toString(discussionRounds));
            p.setProperty("theme", Palette.current().id());
            p.setProperty("sounds", sounds == Sounds.OFF ? "off" : sounds == Sounds.QUIET ? "quiet" : "normal");
            p.setProperty("backdrop", switch (backdrop) {
                case LiquidGlass.BACKDROP_GRAIN -> "grain";
                case LiquidGlass.BACKDROP_CONTOURS -> "contours";
                case LiquidGlass.BACKDROP_PLAIN -> "plain";
                case LiquidGlass.BACKDROP_SMOKE -> "smoke";
                default -> "gravity";
            });
            ProjectStore.storeProperties(store.settingsFile(), p, "Pointbridge interface");
        } catch (IOException e) {
            overlays.toast("Could not save settings: " + e.getMessage(), Overlays.ERROR);
        }
    }

    // ── Smoke render ──────────────────────────────────────────────────────

    /** Demo team shaped like the mockup; never written to disk. */
    private void demoState() {
        agents = new ArrayList<>(List.of(
                new Team.Agent("lead", "Project lead", "claude", "claude-fable-5-1", "Turns requests into a plan and splits it across teams.", ""),
                new Team.Agent("planner", "Planner", "codex", "", "Challenges the plan and balances workloads.", "lead"),
                new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface: layout, motion and polish.", "lead"),
                new Team.Agent("ui-dev", "UI engineer", "codex", "", "Implements panels and widgets.", "ui"),
                new Team.Agent("ui-motion", "Motion", "claude", "", "Animations and micro-interactions.", "ui"),
                new Team.Agent("core", "Core lead", "codex", "", "Owns runners, worktrees and persistence.", "lead"),
                new Team.Agent("core-dev", "Runner engineer", "claude", "", "Headless CLI adapters.", "core"),
                new Team.Agent("qa", "QA lead", "claude", "", "Owns the test plan and signs off on releases.", "core"),
                new Team.Agent("qa-dev", "Test engineer", "codex", "", "Writes regression tests for the runners.", "qa")));
        float[][] at = {{-14, 0}, {14, 0}, {-190, 150}, {-150, 150}, {-170, 180}, {170, 160}, {200, 160}, {170, 320}, {200, 320}};
        for (int i = 0; i < agents.size(); i++) layout.positions.put(agents.get(i).id(), new Point2D.Float(at[i][0], at[i][1]));
        var management = new BubbleLayout.Bubble("b1", "Management", List.of("lead", "planner"));
        var uiTeam = new BubbleLayout.Bubble("b2", "UI team", List.of("ui", "ui-dev", "ui-motion"));
        var coreTeam = new BubbleLayout.Bubble("b3", "Core team", List.of("core", "core-dev"));
        management.x = 0; management.y = 0;
        uiTeam.x = -170; uiTeam.y = 160; uiTeam.parents.add("b1");
        coreTeam.x = 185; coreTeam.y = 160; coreTeam.parents.add("b1");
        var qaTeam = new BubbleLayout.Bubble("b4", "QA", List.of("qa", "qa-dev"));
        qaTeam.x = 185; qaTeam.y = 320; qaTeam.parents.add("b3");
        layout.bubbles.addAll(List.of(management, uiTeam, coreTeam, qaTeam));
        layout.rootId = "b1";
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
    }

    /** Starts the scripted tour: demo chats and activity, a simulated runner, and a drawn pointer in place of the real one. */
    private void startTour() {
        ChatDemo.seed(this);
        for (String[] a : new String[][]{{"lead", "task", "Assigned \u201csettings page\u201d to UI team", ""}, {"ui", "read", "Read src/Overlays.java", "src/Overlays.java"},
                {"ui", "edit", "Edited src/Overlays.java", "src/Overlays.java"}, {"ui-dev", "command", "./run.sh --gpu-smoke", ""}, {"core", "report", "Exposed provider list in Icons.providerLabel", ""}})
            addActivity(a[0], a[1], a[2], a[3].isEmpty() ? null : a[3]);
        tour = new DemoTour(this, new DemoTour.Input() {
            public void move(float x, float y) {
                ui.mx = x;
                ui.my = y;
                if (ui.pressed != null) {
                    if (ui.pressed.equals("canvas")) canvas.drag();
                    else if (ui.pressed.equals("code")) code.drag();
                    else if (terminalOf(ui.pressed) != null && ui.pressed.equals(terminalOf(ui.pressed).focus)) terminalOf(ui.pressed).drag();
                    else if (ui.pressed.startsWith("chat")) chat.drag();
                    else if (ui.input(ui.pressed) != null) ui.placeCaret(ui.pressed, true);
                }
                dirty = true;
            }
            public void mouse(int button, int action, int mods) { GpuWorkspace.this.mouse(button, action, mods); }
            public void scroll(double dy) { GpuWorkspace.this.scroll(dy); }
            public void key(int key, int mods) { GpuWorkspace.this.key(key, GLFW_PRESS, mods); }
            public void type(int codepoint) {
                if ("code".equals(ui.focus) && !overlays.blocking()) { if (code.character(codepoint)) dirty = true; return; }
                if (ui.character(codepoint)) dirty = true;
            }
        });
        execution = tour.run;
        glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_HIDDEN);
    }

    /** The remote demo: demo chats, activity and output, and a simulated run the phone can start by sending a message. */
    private void startRemoteDemo() {
        ChatDemo.seed(this);
        try {
            AttachmentDemo.seed(this, true);
        } catch (IOException e) {
            System.err.println("Pointbridge: skipped the demo attachments: " + e.getMessage());
        }
        for (String[] a : new String[][]{{"lead", "task", "Assigned \u201csettings page\u201d to UI team", ""}, {"ui", "read", "Read src/Overlays.java", "src/Overlays.java"},
                {"ui", "edit", "Edited src/Overlays.java", "src/Overlays.java"}, {"ui-dev", "command", "./run.sh --gpu-smoke", ""}, {"core", "report", "Exposed provider list in Icons.providerLabel", ""}})
            activity.add(new Activity(a[0], a[1], a[2], a[3].isEmpty() ? null : a[3], System.currentTimeMillis(), -10));
        for (String line : List.of("── UI lead · claude ──", "Reading src/Overlays.java and src/Ui.java", "exec: ./run.sh --gpu-smoke", "GPU smoke PASS"))
            log.add(new LogLine("ui", line, -10));
        // A real shell for the phone's terminal to attach to (the demo's server has the Terminal switch on).
        try {
            terminals.open(Terminals.DESKTOP, 100, 30, projectPath(), null);
        } catch (IOException e) {
            System.err.println("Pointbridge: skipped the demo terminal: " + e.getMessage());
        }
        simulated = new DemoTour.SimulatedRun(this);
        execution = simulated;
    }

    /** The recording demo: every seven seconds a bubble's context menu opens, stays two and a half seconds, and closes. */
    private void demoStep(double now) {
        if (demoStart < 0) {
            demoStart = now;
            ChatDemo.seed(this);
        }
        String[] bubbles = {"b2", "b3", "b1", "b4"};
        double t = now - demoStart - 4; // time to go fullscreen first
        if (t < 0) { ui.wake(demoStart + 4); return; }
        int cycle = (int) (t / 7);
        double phase = t - cycle * 7;
        BubbleLayout.Bubble b = layout.byId(bubbles[cycle % bubbles.length]);
        if (b != null && phase < 2.5 && !overlays.menuOpen()) {
            canvas.openMenuAtWorld(b.x, b.y);
            dirty = true;
        } else if (phase >= 2.5 && overlays.menuOpen()) {
            overlays.closeMenu();
            dirty = true;
        }
        ui.wake(demoStart + 4 + cycle * 7 + (phase < 2.5 ? 2.5 : 7));
    }

    private void runSmoke() throws Exception {
        setAgentState("lead", "Delegated", "Waiting for UI team and Core team");
        setAgentState("ui", "Working", "Editing src/Overlays.java");
        setAgentState("ui-dev", "Working", "Running ./run.sh --gpu-smoke");
        setAgentState("core", "Done", "Finished: exposed provider list");
        setAgentState("planner", "Discussing", "Reviewing the plan with Project lead");
        setAgentState("qa", "Thinking", "Planning regression tests for the provider picker");
        statusChanged.replaceAll((k, v) -> -10.0);
        String mgmt = Conversations.bubbleKey("b1");
        conversations.post(mgmt, "user", "Build the settings page and wire the provider picker into the agent editor.", Conversations.Kind.TEXT, -10);
        conversations.post(mgmt, "lead", "Proposal: UI team owns the settings page and motion, Core team exposes the provider list. Planner, anything missing?", Conversations.Kind.TEXT, -10);
        conversations.post(mgmt, "planner", "Add a check that the editor falls back when a CLI isn't installed. Otherwise agreed.", Conversations.Kind.TEXT, -10);
        conversations.post(mgmt, "system", "Management assigned 2 jobs: UI team, Core team", Conversations.Kind.SYSTEM, -10);
        conversations.activate(mgmt);
        conversations.open.add(Conversations.agentKey("ui"));
        ChatDemo.seed(this);
        for (String[] a : new String[][]{{"lead", "task", "Assigned “settings page” to UI team", ""}, {"ui", "read", "Read src/Overlays.java", "src/Overlays.java"},
                {"ui", "edit", "Edited src/Overlays.java", "src/Overlays.java"}, {"ui-dev", "command", "./run.sh --gpu-smoke", ""}, {"core", "report", "Exposed provider list in Icons.providerLabel", ""}})
            activity.add(new Activity(a[0], a[1], a[2], a[3].isEmpty() ? null : a[3], System.currentTimeMillis(), -10));
        for (String line : List.of("Assigned 2 jobs: UI team, Core team", "Reading src/Overlays.java and src/Ui.java", "exec: ./run.sh --gpu-smoke", "PASS: hierarchy validation, plan routing, team persistence"))
            log.add(new LogLine("ui", line, -10));
        selected = "ui";
        selection.clear();
        selection.add("ui");
        List<String> written = new ArrayList<>();

        ui.mx = -100; ui.my = -100;
        canvas.simulate(4);
        smokeFrame(1.0);
        smokeFrame(2.0);
        written.add(capture("out/gpu-smoke.png"));
        int savedBackdrop = backdrop;
        backdrop = LiquidGlass.BACKDROP_SMOKE;
        smokeFrame(2.5);
        written.add(capture("out/gpu-smoke-backdrop-smoke.png"));
        backdrop = savedBackdrop;
        for (String id : List.of("catppuccin-mocha", "dracula", "light-plus", "catppuccin-latte")) {
            Palette.apply(Palette.byId(id));
            smokeFrame(2.6);
            written.add(capture("out/gpu-smoke-theme-" + id + ".png"));
        }
        Palette.apply(Palette.THEMES.getFirst());
        // The smoke render never reaches Ollama: pretend the two models are pulled so Settings shows them.
        InlineCompletion.assumeModels(List.of(InlineCompletion.DEFAULT_MODEL, InlineCompletion.QUALITY_MODEL));
        overlays.settings();
        smokeFrame(2.7);
        smokeFrame(2.8);
        written.add(capture("out/gpu-smoke-settings.png"));
        Ui.Hit themePicker = ui.hit("settings.theme");
        if (themePicker != null) themePicker.click().run();
        smokeFrame(2.9);
        written.add(capture("out/gpu-smoke-settings-themes.png"));
        overlays.closeMenu();
        overlays.closeNow();
        remote.setEnabled(true); // a preview server: fixed Tailscale hosts, no sockets
        overlays.phone();
        smokeFrame(2.95);
        smokeFrame(2.96);
        written.add(capture("out/gpu-smoke-phone.png"));
        overlays.closeNow();
        smokeScreen(written);
        remote.setEnabled(false);
        smokeProjects(written);

        canvas.openMenuAtWorld(-150, 150);
        smokeFrame(3.0);
        Ui.Hit second = ui.hit("menu.1");
        if (second != null) { ui.mx = second.x() + 30; ui.my = second.y() + second.h() / 2; }
        smokeFrame(3.5);
        smokeFrame(4.0);
        written.add(capture("out/gpu-smoke-menu.png"));
        written.add(capture("out/gpu-smoke-glass-menu.png")); // UI engineer is in a three-agent bubble: the menu is liquid glass
        overlays.closeMenu();
        // The glass menu growing out of the bubble, a few frames into its opening animation.
        ui.instant = false;
        smokeFrame(4.3);
        smokeFrame(4.6); // let the previous menu's bubble shrink back first
        canvas.openMenuAtWorld(-150, 150);
        for (double at : new double[]{.06, .14, .24}) {
            smokeFrame(4.6 + at);
            written.add(capture("out/gpu-smoke-menu-grow-" + Math.round(at * 100) + ".png"));
        }
        ui.instant = true;
        overlays.closeMenu();

        // A solo agent has no glass bubble and gets the normal flat menu.
        agents.add(new Team.Agent("smoke-solo", "Reviewer", "claude", "", "Reviews pull requests.", ""));
        layout.positions.put("smoke-solo", new Point2D.Float(-20, 320));
        BubbleLayout.Bubble solo = layout.newBubble("Reviewer", List.of("smoke-solo"), -20, 320, "b1");
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
        canvas.simulate(.5);
        smokeFrame(4.1);
        var soloAt = layout.positions.get("smoke-solo");
        canvas.openMenuAtWorld(soloAt.x, soloAt.y);
        smokeFrame(4.2);
        smokeFrame(4.3);
        written.add(capture("out/gpu-smoke-flat-menu.png"));
        overlays.closeMenu();
        layout.bubbles.remove(solo);
        layout.positions.remove("smoke-solo");
        agents.removeIf(agent -> agent.id().equals("smoke-solo"));
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
        smokeFrame(4.4);

        Team.Agent tuned = agent("ui");
        updateAgent("ui", tuned.name(), "claude", "opus", tuned.role(), "high", "--add-dir ../shared --verbose");
        overlays.agentEditor("ui");
        ui.mx = -100; ui.my = -100;
        smokeFrame(5.0);
        smokeFrame(6.0);
        written.add(capture("out/gpu-smoke-editor.png"));
        Ui.Hit codexOption = ui.hit("editor.provider.1"); // switching provider: Codex's presets wrap, the opus preset clears, High stays
        if (codexOption != null) codexOption.click().run();
        smokeFrame(6.1);
        smokeFrame(6.15);
        written.add(capture("out/gpu-smoke-editor-codex.png"));
        overlays.closeNow();
        // Ultracode with extra arguments that deny the Workflow tool: the effort field warns (Providers.effortWarning).
        String denies = "--dangerously-skip-permissions --settings '{\"permissions\":{\"deny\":[\"Workflow\"]}}'";
        updateAgent("ui", tuned.name(), "claude", "opus", tuned.role(), "ultracode", denies);
        overlays.agentEditor("ui");
        ui.mx = -100; ui.my = -100;
        smokeFrame(6.151);
        smokeFrame(6.155);
        written.add(capture("out/gpu-smoke-editor-warning.png"));
        overlays.closeNow();
        updateAgent("ui", tuned.name(), "claude", "opus", tuned.role(), "high", "--add-dir ../shared --verbose");
        // The main bubble's lead gets the routing switch; turning it on and saving sets routes.
        String mainLead = layout.lead(layout.root());
        overlays.agentEditor(mainLead);
        smokeFrame(6.16);
        Ui.Hit routeSwitch = ui.hit("editor.routes");
        if (routeSwitch == null) throw new IllegalStateException("the main lead's editor has no routing switch");
        routeSwitch.click().run();
        smokeFrame(6.17);
        smokeFrame(6.5);
        written.add(capture("out/gpu-smoke-editor-routing.png"));
        overlays.submitModal();
        if (!agent(mainLead).routes()) throw new IllegalStateException("the routing switch didn't save");
        updateAgent(mainLead, agent(mainLead).name(), agent(mainLead).provider(), agent(mainLead).model(), agent(mainLead).role(), agent(mainLead).effort(), agent(mainLead).args(), false);
        overlays.agentEditor("ui");
        smokeFrame(6.51);
        if (ui.hit("editor.routes") != null) throw new IllegalStateException("a member who isn't the main lead shows the routing switch");
        // Native Claude Code: the switch turns the wrapper off for that agent, and saves with the team.
        Ui.Hit nativeSwitch = ui.hit("editor.native");
        if (nativeSwitch == null) throw new IllegalStateException("a Claude agent's editor has no native switch");
        nativeSwitch.click().run();
        smokeFrame(6.52);
        smokeFrame(6.9);
        written.add(capture("out/gpu-smoke-editor-native.png"));
        overlays.submitModal();
        if (!agent("ui").nativeClaude()) throw new IllegalStateException("the native switch didn't save");
        updateAgent("ui", tuned.name(), "claude", "opus", tuned.role(), "high", "--add-dir ../shared --verbose", false, false);
        overlays.agentEditor("ui-dev");
        smokeFrame(6.95);
        if (ui.hit("editor.native") != null) throw new IllegalStateException("a Codex agent's editor shows the native switch");
        overlays.closeNow();

        center = Center.CODE; smokeFrame(6.2); smokeFrame(6.4); written.add(capture("out/gpu-smoke-code-empty.png"));
        openFile(Path.of(repo, "src", "Ui.java"), 120);
        openFile(Path.of(repo, "src", "TextInput.java"), 40);
        code.smokeEdit(); smokeFrame(7.0); smokeFrame(8.0); written.add(capture("out/gpu-smoke-code.png"));
        code.smokeMenu(); smokeFrame(8.5);
        Ui.Hit ask = ui.hit("menu.0"); if (ask != null) { ui.mx = ask.x() + 40; ui.my = ask.y() + ask.h() / 2; }
        smokeFrame(9.0); smokeFrame(9.5); written.add(capture("out/gpu-smoke-code-menu.png"));
        if (ask != null) ask.click().run(); smokeFrame(9.6);
        Ui.Hit bubble = ui.hit("menu.0"); if (bubble != null) { ui.mx = bubble.x() + 40; ui.my = bubble.y() + bubble.h() / 2; }
        smokeFrame(9.7); smokeFrame(9.8); written.add(capture("out/gpu-smoke-code-ask.png"));
        overlays.closeMenu();
        code.smokeFind("anchor"); smokeFrame(10.0); smokeFrame(10.5); written.add(capture("out/gpu-smoke-code-find.png"));
        code.smokeCompletion("\n        float fit = Ui.c"); smokeFrame(10.6); smokeFrame(10.9); written.add(capture("out/gpu-smoke-completion.png"));
        ui.focus(null);
        smokeChrome(written);
        smokeCodeAssist(written);

        // Live panel: each tab against a throwaway repository with an agent worktree (deleted afterwards).
        center = Center.TEAM;
        try (LiveDemo demo = LiveDemo.install(this, 9.0)) {
            live.showTab(LivePanel.ACTIVITY);
            live.refreshChangesNow();
            smokeFrame(9.0);
            smokeFrame(9.5);
            written.add(capture("out/gpu-smoke-live.png"));
            demo.finish();
            live.showTab(LivePanel.CHANGES);
            smokeFrame(10.0);
            smokeFrame(10.5);
            written.add(capture("out/gpu-smoke-live-changes.png"));
            live.showTab(LivePanel.OUTPUT);
            smokeFrame(11.0);
            smokeFrame(11.5);
            written.add(capture("out/gpu-smoke-live-output.png"));
            live.showTab(LivePanel.ACTIVITY);
        } catch (Exception e) {
            System.err.println("Pointbridge: skipped the Live demo renders: " + e.getMessage());
        }

        smokeBuild(written);
        smokeTerminal(written);

        // Canvas interactions: hover cards and orbs, dragging an agent out, dragging a link handle.
        center = Center.TEAM;
        live.showTab(LivePanel.ACTIVITY);
        var coreBubble = layout.byId("b3");
        var hover = canvas.toScreen(coreBubble.x, coreBubble.y + 12);
        ui.mx = hover.x; ui.my = hover.y;
        smokeFrame(13);
        smokeFrame(13.1);
        written.add(capture("out/gpu-smoke-hover-bubble.png"));
        var agentAt = layout.positions.get("ui");
        var agentScreen = canvas.toScreen(agentAt.x, agentAt.y);
        ui.mx = agentScreen.x; ui.my = agentScreen.y;
        smokeFrame(13.2);
        smokeFrame(13.3);
        written.add(capture("out/gpu-smoke-hover-agent.png"));
        // Carry the UI engineer over Core team (the glass previews the merge), then drop it there.
        var devAt = layout.positions.get("ui-dev");
        var devScreen = canvas.toScreen(devAt.x, devAt.y);
        var c1 = layout.positions.get("core");
        var c2 = layout.positions.get("core-dev");
        var coreAt = canvas.toScreen((c1.x + c2.x) / 2 + 6, (c1.y + c2.y) / 2 + 22);
        ui.mx = devScreen.x; ui.my = devScreen.y;
        smokeFrame(13.32);
        smokeFrame(13.34);
        ui.pressed = "canvas";
        canvas.press(GLFW_MOUSE_BUTTON_LEFT, 0);
        for (int i = 1; i <= 16; i++) {
            ui.mx = Ui.lerp(devScreen.x, coreAt.x, i / 16f); ui.my = Ui.lerp(devScreen.y, coreAt.y, i / 16f);
            canvas.drag();
            canvas.simulate(.03);
        }
        canvas.simulate(.4);
        smokeFrame(13.36);
        smokeFrame(13.38);
        written.add(capture("out/gpu-smoke-drop.png"));
        canvas.release();
        ui.pressed = null;
        canvas.simulate(2);
        agentAt = layout.positions.get("ui");
        agentScreen = canvas.toScreen(agentAt.x, agentAt.y);
        ui.mx = agentScreen.x; ui.my = agentScreen.y;
        smokeFrame(13.39);
        ui.pressed = "canvas";
        canvas.press(GLFW_MOUSE_BUTTON_LEFT, 0);
        for (int i = 1; i <= 12; i++) {
            ui.mx = agentScreen.x - 9 * i; ui.my = agentScreen.y + 11 * i;
            canvas.drag();
            canvas.simulate(.03);
        }
        smokeFrame(13.4);
        smokeFrame(13.5);
        written.add(capture("out/gpu-smoke-drag.png"));
        canvas.release();
        ui.pressed = null;
        canvas.simulate(3);
        var core = layout.byId("b3");
        var near = canvas.toScreen(core.x, core.y + 12);
        ui.mx = near.x; ui.my = near.y;
        smokeFrame(13.6);
        smokeFrame(13.7);
        Ui.Hit handle = ui.hit("canvas.orb.link.b3");
        if (handle != null) {
            ui.mx = handle.x() + handle.w() / 2; ui.my = handle.y() + handle.h() / 2;
            smokeFrame(13.8);
            ui.press();
            var uiTeam = layout.byId("b2");
            var target = canvas.toScreen(uiTeam.x, uiTeam.y + 12);
            ui.mx = target.x; ui.my = target.y;
            canvas.drag();
            smokeFrame(13.9);
            smokeFrame(14);
            written.add(capture("out/gpu-smoke-link.png"));
            canvas.release();
            ui.release();
            canvas.simulate(3);
            ui.mx = -100; ui.my = -100;
            smokeFrame(14.2);
            smokeFrame(14.4);
            written.add(capture("out/gpu-smoke-after.png"));
        }

        // Interaction paths without captures: bubble drag, marquee, menus, invalid link, double-click, wheel.
        {
            var qaBubble = layout.byId("b4");
            float qx = qaBubble.x, qy = qaBubble.y;
            var qa1 = layout.positions.get("qa");
            var qa2 = layout.positions.get("qa-dev");
            float axisX = qa2.x - qa1.x, axisY = qa2.y - qa1.y, axisLen = (float) Math.hypot(axisX, axisY);
            var body = canvas.toScreen((qa1.x + qa2.x) / 2 - axisY / axisLen * 10, (qa1.y + qa2.y) / 2 + axisX / axisLen * 10);
            ui.mx = body.x; ui.my = body.y;
            smokeFrame(14.5);
            ui.pressed = "canvas";
            canvas.press(GLFW_MOUSE_BUTTON_LEFT, 0);
            for (int i = 1; i <= 8; i++) { ui.mx = body.x + 8 * i; canvas.drag(); canvas.simulate(.02); }
            canvas.release();
            ui.pressed = null;
            if (Math.abs(qaBubble.x - qx) < 20) throw new IllegalStateException("bubble drag did not move the anchor: " + qx + " → " + qaBubble.x);
            var empty = canvas.toScreen(-600, -400);
            var farCorner = canvas.toScreen(600, 600);
            ui.mx = empty.x; ui.my = empty.y;
            ui.pressed = "canvas";
            canvas.press(GLFW_MOUSE_BUTTON_LEFT, 0);
            ui.mx = farCorner.x; ui.my = farCorner.y;
            canvas.drag();
            canvas.release();
            ui.pressed = null;
            if (selection.size() != agents.size()) throw new IllegalStateException("marquee selected " + selection.size() + " of " + agents.size());
            var leadAt = layout.positions.get("lead");
            canvas.openMenuAtWorld(leadAt.x, leadAt.y);
            if (!overlays.menuOpen()) throw new IllegalStateException("agent menu did not open");
            overlays.closeMenu();
            canvas.openMenuAtWorld(-900, -900);
            if (!overlays.menuOpen()) throw new IllegalStateException("empty-space menu did not open");
            overlays.closeMenu();
            int bubblesBefore = layout.bubbles.size();
            String rootBefore = layout.root().id;
            smokeFrame(14.55);
            var qaNow = canvas.toScreen(layout.byId("b4").x, layout.byId("b4").y);
            ui.mx = qaNow.x; ui.my = qaNow.y;
            smokeFrame(14.6);
            smokeFrame(14.62);
            Ui.Hit qaHandle = ui.hit("canvas.orb.link.b4");
            if (qaHandle != null) {
                ui.mx = qaHandle.x() + 5; ui.my = qaHandle.y() + 5;
                ui.press();
                var mainAt = layout.positions.get("lead");
                var mainScreen = canvas.toScreen(mainAt.x, mainAt.y);
                ui.mx = mainScreen.x + 4; ui.my = mainScreen.y + 18;
                canvas.drag();
                canvas.release();
                ui.release();
                if (!layout.root().id.equals(rootBefore) || !layout.root().parents.isEmpty()) throw new IllegalStateException("invalid link changed the main bubble");
            } else System.out.println("smoke: QA link handle not visible");
            ui.mx = empty.x; ui.my = empty.y;
            smokeFrame(14.7);
            int agentsBefore = agents.size();
            for (int i = 0; i < 2; i++) { ui.pressed = "canvas"; canvas.press(GLFW_MOUSE_BUTTON_LEFT, 0); canvas.release(); ui.pressed = null; }
            if (agents.size() != agentsBefore + 1) throw new IllegalStateException("double-click did not add an agent");
            overlays.closeNow();
            canvas.scroll(2);
            smokeFrame(14.8);
            System.out.println("smoke: canvas interactions OK (" + bubblesBefore + " → " + layout.bubbles.size() + " bubbles)");
        }

        // Thirty agents: 21 more join QA, one bubble with 23 members.
        var qa = layout.byId("b4");
        for (int i = 0; agents.size() < 30; i++) {
            String id = "extra-" + i;
            agents.add(new Team.Agent(id, "Agent " + i, i % 2 == 0 ? "claude" : "codex", "", "Extra hands.", "qa"));
            layout.positions.put(id, new Point2D.Float(qa.x + (i % 5) * 4 - 8, qa.y + (i % 3) * 4));
            qa.members.add(id);
        }
        layout.reconcile(agents);
        agents = layout.syncAgents(agents);
        canvas.simulate(8);
        canvas.fit(false);
        smokeFrame(15);
        long started = System.nanoTime();
        for (int i = 0; i < 20; i++) { smokeFrame(15.1 + i * .01); glFinish(); }
        System.out.printf("30 agents: %.2f ms per frame%n", (System.nanoTime() - started) / 20 / 1e6);
        written.add(capture("out/gpu-smoke-30.png"));
        // Chat captures use the demo team again, without the stress-test agents and canvas edits above.
        layout.bubbles.clear();
        layout.positions.clear();
        demoState();
        canvas.simulate(4);
        canvas.fit(false);
        String chatStage;
        for (int n = 0; (chatStage = ChatDemo.stage(this, n)) != null; n++) {
            smokeFrame(20.0 + n);
            smokeFrame(20.5 + n);
            written.add(capture("out/gpu-smoke-chat-" + chatStage + ".png"));
            // The selection renders also check the copy path: the keys the draw records and the ones the layout
            // enumerates have to line up, or the clipboard would quietly come out short.
            if (chatStage.startsWith("selection")) {
                String copied = chat.selectionText();
                if (copied == null || copied.isBlank()) throw new IllegalStateException("the " + chatStage + " render selected text that copies to nothing");
                System.out.println("smoke: " + chatStage + " copies \"" + copied.replace("\n", "\\n") + "\"");
                // Scrolling draws different items and culls others: a spot in the text has to mean the same thing after it.
                chat.scroll(6);
                smokeFrame(20.7 + n);
                chat.scroll(-6);
                smokeFrame(20.8 + n);
                if (!copied.equals(chat.selectionText()))
                    throw new IllegalStateException("the " + chatStage + " selection moved when the chat scrolled:\n" + copied + "\n---\n" + chat.selectionText());
            }
        }

        smokeChatDrag(written);
        smokePaste(written);

        // A shared team: QA takes jobs from both Core team and UI team, sitting between them with a link from each.
        chat.back();
        var qaShared = layout.byId("b4");
        layout.addParent(qaShared, layout.byId("b2"));
        qaShared.x = 0;
        qaShared.y = 330;
        for (String id : qaShared.members) { var p = layout.positions.get(id); p.x = p.x - 185; }
        canvas.simulate(4);
        canvas.fit(false);
        ui.mx = -100; ui.my = -100;
        smokeFrame(40);
        smokeFrame(40.1);
        written.add(capture("out/gpu-smoke-shared.png"));
        written.addAll(smokeConnections());

        // The bubble menu card at high and low zoom: the agents in its strip end at their zoom-1 size either way.
        for (float z : new float[]{1.6f, .7f}) {
            var uiTeam = layout.byId("b2");
            canvas.zoomAt(z, uiTeam.x, uiTeam.y);
            smokeFrame(43);
            canvas.openMenuAtWorld(uiTeam.x, uiTeam.y);
            ui.mx = -100; ui.my = -100;
            ui.instant = false;
            for (double at = 43.05; at < 44; at += 1 / 60.0) smokeFrame(at);
            ui.instant = true;
            smokeFrame(44.1);
            written.add(capture("out/gpu-smoke-menu-zoom-" + Math.round(z * 10) + ".png"));
            overlays.closeMenu();
            ui.instant = false;
            for (double at = 44.2; at < 45.2; at += 1 / 60.0) smokeFrame(at);
            ui.instant = true;
        }

        // An agent's menu with the Team lead switch: on for the UI team's lead, flipped off (the lead moves on) and back.
        var uiLeadTeam = layout.byId("b2");
        String uiLead = layout.lead(uiLeadTeam);
        canvas.zoomAt(1, uiLeadTeam.x, uiLeadTeam.y);
        smokeFrame(46);
        canvas.simulate(1);
        var leadAt = layout.positions.get(uiLead);
        canvas.openMenuAtWorld(leadAt.x, leadAt.y);
        smokeFrame(46.1);
        smokeFrame(46.2);
        Ui.Hit toggle = ui.hit("menu.2"); // chat, edit, then the Team lead switch
        if (toggle != null) { ui.mx = toggle.x() + 60; ui.my = toggle.y() + toggle.h() / 2; }
        smokeFrame(46.3);
        smokeFrame(46.4);
        written.add(capture("out/gpu-smoke-lead-toggle.png"));
        if (toggle != null) toggle.click().run();
        if (toggle == null || uiLead.equals(layout.lead(uiLeadTeam))) throw new IllegalStateException("switching Team lead off did not hand the lead on");
        if (!overlays.menuOpen()) throw new IllegalStateException("a toggle row closed the menu");
        smokeFrame(46.5);
        ui.hit("menu.2").click().run();
        if (!uiLead.equals(layout.lead(uiLeadTeam))) throw new IllegalStateException("switching Team lead on did not make it lead again");
        overlays.closeMenu();
        smokeFrame(46.6);

        // Copy and paste: two UI team agents copied, pasted as a new team (names numbered), pasted into Core team,
        // duplicated beside themselves, then cut.
        int before = agents.size();
        selection.clear();
        selection.addAll(List.of("ui-dev", "ui-motion"));
        copyAgents(false);
        var coreTeam = layout.byId("b3");
        if (pasteAgents(new Point2D.Float(coreTeam.x + 260, coreTeam.y - 120), null) != 2) throw new IllegalStateException("paste as a new team failed");
        Set<String> pastedIds = new LinkedHashSet<>(selection);
        var pastedTeam = layout.groupOf(pastedIds.iterator().next());
        if (pastedTeam == null || pastedTeam.members.size() != 2 || !pastedTeam.members.containsAll(pastedIds)) throw new IllegalStateException("pasted agents aren't together in a new bubble");
        if (!Set.of("UI engineer 2", "Motion 2").equals(new HashSet<>(pastedIds.stream().map(id -> agent(id).name()).toList())))
            throw new IllegalStateException("pasted names weren't numbered: " + pastedIds.stream().map(id -> agent(id).name()).toList());
        int coreSize = coreTeam.members.size();
        if (pasteAgents(new Point2D.Float(coreTeam.x, coreTeam.y), coreTeam) != 2 || coreTeam.members.size() != coreSize + 2) throw new IllegalStateException("paste into a bubble failed");
        duplicateAgents();
        if (agents.size() != before + 6) throw new IllegalStateException("duplicate failed: " + agents.size());
        canvas.simulate(3);
        smokeFrame(47);
        smokeFrame(47.1);
        written.add(capture("out/gpu-smoke-paste.png"));
        copyAgents(true);
        if (agents.size() != before + 4) throw new IllegalStateException("cut failed: " + agents.size());
        smokeFrame(47.2);
        written.addAll(smokeAttachments());
        written.addAll(smokeTemplates());
        smokeClaude(written); // last: it puts the project in the other mode
        System.out.println("GPU smoke PASS: " + glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION) + " → " + String.join(", ", written));
    }

    /** Parents, talk flags and peers as text, to check an edit changed nothing. */
    private String linkState() {
        StringBuilder b = new StringBuilder();
        for (BubbleLayout.Bubble x : layout.bubbles) b.append(x.id).append(x.parents).append(x.talk).append(';');
        return b.append(layout.peers).toString();
    }

    /** Drags bubble {@code from}'s talk handle onto bubble {@code to} (the smoke render's pointer); false when the handle didn't show. */
    private boolean smokeTalkDrag(String from, String to, double at) {
        BubbleLayout.Bubble source = layout.byId(from), target = layout.byId(to);
        var near = canvas.toScreen(source.x, source.y + 12);
        ui.mx = near.x; ui.my = near.y;
        smokeFrame(at);
        smokeFrame(at + .02);
        Ui.Hit handle = ui.hit("canvas.orb.talk." + from);
        if (handle == null) return false;
        ui.mx = handle.x() + handle.w() / 2; ui.my = handle.y() + handle.h() / 2;
        smokeFrame(at + .04);
        ui.press();
        // Onto the target's glass: between its first two members when it has two, else on its only one.
        var members = new ArrayList<>(target.members);
        var m0 = layout.positions.get(members.getFirst());
        var m1 = layout.positions.get(members.get(Math.min(1, members.size() - 1)));
        var onto = canvas.toScreen((m0.x + m1.x) / 2, (m0.y + m1.y) / 2 + (members.size() > 1 ? 0 : 6));
        ui.mx = onto.x; ui.my = onto.y;
        canvas.drag();
        smokeFrame(at + .06);
        canvas.release();
        ui.release();
        return true;
    }

    /**
     * Connections: a talk drag of a bubble onto itself changes nothing, one of Management onto UI team gives their hierarchy
     * link communication; then UI team and Core team talk, a question travels between them, and the Connections dialog opens.
     */
    private List<String> smokeConnections() throws Exception {
        List<String> written = new ArrayList<>();
        ui.mx = -100; ui.my = -100;
        String before = linkState();
        if (!smokeTalkDrag("b2", "b2", 40.3)) throw new IllegalStateException("UI team's talk handle didn't show");
        if (!linkState().equals(before)) throw new IllegalStateException("a talk drag onto the same bubble changed the links: " + before + " → " + linkState());
        if (!smokeTalkDrag("b1", "b2", 40.5)) throw new IllegalStateException("Management's talk handle didn't show");
        BubbleLayout.Connection both = layout.connection(layout.byId("b1"), layout.byId("b2"));
        if (both == null || both.mode() != BubbleLayout.Link.BOTH || both.controller() != layout.byId("b1"))
            throw new IllegalStateException("a talk drag onto a controlled bubble didn't make Hierarchy + communication: " + linkState());
        change(() -> layout.setConnection(layout.byId("b2"), layout.byId("b3"), BubbleLayout.Link.TALK), null);
        long now = System.currentTimeMillis();
        askChanged(new RunnerHost.Ask(1, "ui-dev", "b2", "core", "b3", "core", "Which runner owns the worktree folder?", "answering", now - 41_000, 0, "smoke-consult"));
        overlays.closeNow();
        canvas.simulate(2);
        canvas.fit(false);
        ui.mx = -100; ui.my = -100;
        smokeFrame(41.0);
        smokeFrame(41.35);
        written.add(capture("out/gpu-smoke-links.png"));
        overlays.connections(layout.byId("b2"));
        smokeFrame(41.5);
        Ui.Hit talkSegment = ui.hit("conn.2.seg.2");
        if (talkSegment != null) { ui.mx = talkSegment.x() + talkSegment.w() / 2; ui.my = talkSegment.y() + talkSegment.h() / 2; }
        smokeFrame(42.0);
        smokeFrame(42.5);
        written.add(capture("out/gpu-smoke-connections.png"));
        overlays.closeNow();
        askChanged(new RunnerHost.Ask(1, "ui-dev", "b2", "core", "b3", "core", "Which runner owns the worktree folder?", "stopped", now - 41_000, now, null));
        ui.mx = -100; ui.my = -100;
        return written;
    }

    /**
     * Attachments: pictures, a video and a log in chats with files waiting in the composer, then the feedback markup on
     * a phone screenshot, sent through the viewer's real path to a runner that records what it gets.
     */
    private List<String> smokeAttachments() throws Exception {
        List<String> written = new ArrayList<>();
        AttachmentDemo.Seeded seeded = AttachmentDemo.seed(this, true);
        String key = seeded.key();
        Conversations.Thread thread = conversations.thread(key);
        Conversations.Message shared = thread.messages.stream().filter(m -> m.author().equals("ui") && m.attachments().size() == 2).findFirst().orElse(null);
        if (shared == null || shared.text().contains("ATTACH")) throw new IllegalStateException("the agent reply's ATTACH lines weren't turned into attachments");
        thread.pending.addAll(seeded.pending());
        overlays.closeNow();
        center = Center.TEAM;
        chat.open(key);
        ui.mx = -100; ui.my = -100;
        smokeFrame(50);
        smokeFrame(50.1);
        written.add(capture("out/gpu-smoke-attachments.png"));
        if (images.thumbnail(seeded.picture(), 200, 300, 9) == null) throw new IllegalStateException("the chat thumbnail didn't decode");
        chat.open(Conversations.bubbleKey("b1"));
        smokeFrame(50.15);
        smokeFrame(50.2);
        written.add(capture("out/gpu-smoke-attachments-report.png"));
        chat.open(key);

        viewer.open(seeded.picture(), key);
        viewer.startMarkup();
        viewer.addMark(24, 40, 732, 720, "Header is far too tall: keep it to one 56 px row with the logo");
        viewer.addMark(16, 1580, 748, 104, "Pay button is cut off. It has to be fully visible without scrolling");
        smokeFrame(50.3);
        // Drawing a box with the mouse maps screen positions to the picture's pixels; its trash button removes it again.
        Ui.Hit picture = ui.hit("viewer.image");
        if (picture == null) throw new IllegalStateException("the picture takes no marks");
        ui.mx = picture.x() + picture.w() * .25f; ui.my = picture.y() + picture.h() * .5f;
        ui.press();
        ui.mx = picture.x() + picture.w() * .75f; ui.my = picture.y() + picture.h() * .6f;
        viewer.drag();
        viewer.release();
        ui.release();
        float[] drawn = viewer.boxes().size() == 3 ? viewer.boxes().get(2) : null;
        if (drawn == null || Math.abs(drawn[0] - 195) > 2 || Math.abs(drawn[1] - 844) > 2 || Math.abs(drawn[2] - 390) > 2 || Math.abs(drawn[3] - 168.8f) > 2)
            throw new IllegalStateException("dragging drew the wrong box: " + (drawn == null ? viewer.boxes().size() + " boxes" : Arrays.toString(drawn)));
        smokeFrame(50.32);
        Ui.Hit trash = ui.hit("viewer.remove.2");
        if (trash == null) throw new IllegalStateException("no remove button for the drawn box");
        trash.click().run();
        if (viewer.boxes().size() != 2) throw new IllegalStateException("removing a box failed");
        ui.mx = -100; ui.my = -100;
        smokeFrame(50.34);
        smokeFrame(50.4);
        written.add(capture("out/gpu-smoke-markup.png"));

        Execution real = execution;
        List<String> sentText = new ArrayList<>();
        List<Attachments.Attachment> sentFiles = new ArrayList<>();
        execution = new Execution() {
            public boolean busy() { return false; }
            public void sendToBubble(String bubbleId, String text) { sentText.add(text); }
            public void sendToAgent(String agentId, String text) { sentText.add(text); }
            public void sendToAgent(String agentId, String text, List<Attachments.Attachment> files) { sentText.add(text); sentFiles.addAll(files); }
            public void stop() { }
        };
        viewer.sendFeedback();
        execution = real;
        if (viewer.isOpen() || sentText.size() != 1 || sentFiles.size() != 1) throw new IllegalStateException("feedback wasn't sent: " + sentText + " " + sentFiles);
        String text = sentText.getFirst();
        if (!text.contains("Feedback on checkout-phone.png") || !text.contains("\n1. 24,40 732x720: Header is far too tall") || !text.contains("\n2. 16,1580 748x104: Pay button"))
            throw new IllegalStateException("feedback text: " + text);
        BufferedImage marked = ImageIO.read(attachments.path(sentFiles.getFirst()).toFile());
        if (marked.getWidth() != 780 || marked.getHeight() != 1688 || (marked.getRGB(24 + Feedback.stroke(780, 1688) / 2, 300) & 0xffffff) != (Feedback.COLOUR & 0xffffff))
            throw new IllegalStateException("the marked-up picture doesn't show the first box");
        thread.pending.clear();
        smokeFrame(50.5);
        System.out.println("smoke: attachments OK (" + thread.messages.stream().mapToInt(m -> m.attachments().size()).sum() + " files in " + key + ")");
        return written;
    }

    /**
     * Team templates on a throwaway folder: the save dialog (with the project-name option), the manager with two
     * templates, the Team menu's Templates submenu, and the starter team's hint; the team is put back afterwards.
     */
    private List<String> smokeTemplates() throws Exception {
        List<String> written = new ArrayList<>();
        overlays.closeNow();
        overlays.closeMenu();
        center = Center.TEAM;
        ui.focus(null);
        ui.mx = -100; ui.my = -100;
        List<Team.Agent> team = new ArrayList<>(agents);
        BubbleLayout keep = new BubbleLayout();
        TeamTemplates.copy(layout, keep);

        // A role that names the project, so the dialog offers the placeholder.
        Team.Agent lead = agents.getFirst();
        agents.set(0, new Team.Agent(lead.id(), lead.name(), lead.provider(), lead.model(), "Turns requests for " + projectName() + " into a plan.", lead.parent(), lead.effort(), lead.args(), lead.routes()));
        overlays.saveTemplate();
        smokeFrame(51.0);
        smokeFrame(51.3);
        written.add(capture("out/gpu-smoke-template-save.png"));
        overlays.closeNow();
        if (saveTemplate("Pointbridge team", true, false) == null || saveTemplate("Review crew", false, false) == null || templates.list().size() != 2)
            throw new IllegalStateException("saving templates failed: " + templates.list());
        if (!templates.byName("pointbridge team").agents().getFirst().role().contains(TeamTemplates.PLACEHOLDER)) throw new IllegalStateException("the placeholder wasn't written");

        openTeamTemplates();
        smokeFrame(51.5);
        smokeFrame(51.8);
        written.add(capture("out/gpu-smoke-templates.png"));
        Ui.Hit add = ui.hit("templates.add.0");
        if (add == null) throw new IllegalStateException("no Add button in the templates manager");
        overlays.closeNow();

        // Team, then Up to its last row (Templates), Right into the list and Right again into a template's actions.
        menuBar.open(menuBar.menuFor(claude.on() ? 'S' : 'T'), true);
        smokeFrame(52.0);
        overlays.key(GLFW_KEY_UP, 0);
        overlays.key(GLFW_KEY_RIGHT, 0);
        smokeFrame(52.2);
        overlays.key(GLFW_KEY_RIGHT, 0);
        smokeFrame(52.4);
        smokeFrame(52.8);
        written.add(capture("out/gpu-smoke-templates-menu.png"));
        overlays.closeMenu();
        ui.mx = -100; ui.my = -100;

        // The starter team a new project gets: the canvas offers the templates.
        agents = Team.defaults();
        layout.clear();
        layout.seed(agents);
        agents = layout.syncAgents(agents);
        canvas.projectChanged();
        smokeFrame(53.0);
        smokeFrame(53.4);
        written.add(capture("out/gpu-smoke-templates-starter.png"));
        if (ui.hit("canvas.templates") == null) throw new IllegalStateException("the starter team shows no template hint");

        TeamTemplates.Applied applied = applyTemplate(templates.byName("Pointbridge team").id(), TeamTemplates.Mode.REPLACE);
        if (applied == null || agents.size() != team.size() || agents.stream().noneMatch(a -> a.role().contains(projectName())))
            throw new IllegalStateException("applying the template didn't rebuild the team");
        overlays.closeNow();

        agents = team;
        TeamTemplates.copy(keep, layout);
        layout.reconcile(agents);
        canvas.projectChanged();
        smokeFrame(53.6);
        System.out.println("smoke: templates OK (" + templates.list().size() + " in " + templates.folder() + ")");
        return written;
    }

    /**
     * Offscreen recording (POINTBRIDGE_RECORD=file.mp4 with --gpu-smoke): renders the demo team at 60 fps with real
     * motion while bubble context menus open and close, and pipes the frames to ffmpeg.
     */
    private void recordMenuDemo(Path file) throws Exception {
        ChatDemo.seed(this);
        ui.instant = false;
        int[] fw = new int[1], fh = new int[1];
        glfwGetFramebufferSize(window, fw, fh);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Process ffmpeg = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba",
                "-s", fw[0] + "x" + fh[0], "-r", "60", "-i", "-", "-vf", "vflip", "-c:v", "libx264", "-preset", "slow",
                "-crf", "16", "-pix_fmt", "yuv420p", "-movflags", "+faststart", file.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(fw[0] * fh[0] * 4);
        byte[] row = new byte[fw[0] * fh[0] * 4];
        // Open, hold and close a menu on each of these bubbles in turn.
        String[] bubbles = {"b2", "b3", "b1"};
        double fps = 60, lead = 1.2, open = 2.6, gap = 1.1, total = lead + bubbles.length * (open + gap);
        smokeFrame(0);
        canvas.simulate(3);
        try (var out = ffmpeg.getOutputStream()) {
            for (int frame = 0; frame < total * fps; frame++) {
                double t = frame / fps;
                double local = t - lead;
                int cycle = local < 0 ? -1 : (int) (local / (open + gap));
                double phase = cycle < 0 ? -1 : local - cycle * (open + gap);
                if (cycle >= 0 && cycle < bubbles.length) {
                    BubbleLayout.Bubble b = layout.byId(bubbles[cycle]);
                    if (phase < open && !overlays.menuOpen() && b != null) {
                        ui.mx = -100;
                        ui.my = -100;
                        canvas.openMenuAtWorld(b.x, b.y);
                        ui.mx = -100;
                        ui.my = -100;
                    } else if (phase >= open && overlays.menuOpen()) {
                        overlays.closeMenu();
                    }
                }
                smokeFrame(1 + t);
                gpu.flush();
                pixels.clear();
                glReadPixels(0, 0, fw[0], fh[0], GL_RGBA, GL_UNSIGNED_BYTE, pixels);
                pixels.get(row);
                out.write(row);
            }
        }
        int exit = ffmpeg.waitFor();
        System.out.println("Recorded " + Math.round(total * fps) + " frames to " + file + " (ffmpeg exit " + exit + ")");
    }

    /** The Build tab after a failed build of the demo configuration: problems beside the output, the result in the info row. */
    private void smokeBuild(List<String> written) throws Exception {
        center = Center.TEAM;
        Builds.Config failing = builds.config("build");
        if (failing == null) throw new IllegalStateException("smoke: no demo build configuration");
        if (startBuild(failing, null, "user") != null) throw new IllegalStateException("smoke: the demo build didn't start");
        long deadline = System.currentTimeMillis() + 20_000;
        while (builds.busy()) {
            Runnable task;
            while ((task = pending.poll()) != null) task.run();
            if (System.currentTimeMillis() > deadline) throw new IllegalStateException("smoke: the demo build didn't finish");
            Thread.sleep(20);
        }
        BuildRunner.Result result = builds.last();
        List<Builds.Problem> problems = builds.problems();
        if (result == null || result.ok() || result.exit() != 1 || problems.size() != 3 || !"src/main/java/net/nil/NilMod.java".equals(problems.getFirst().path()) || problems.getFirst().line() != 42)
            throw new IllegalStateException("smoke: unexpected build result " + result + " " + problems);
        if (!remote.state(true).contains("\"build\":{\"tool\":\"gradle\"")) throw new IllegalStateException("smoke: the snapshot has no build object");
        live.showTab(LivePanel.BUILD);
        overlays.closeNow();
        // Gradle tasks typed into the command field, with the command they resolve to.
        buildPanel.editCommand("clean build --info");
        smokeFrame(12.0);
        smokeFrame(12.5);
        written.add(capture("out/gpu-smoke-build.png"));
        ui.focus(null);
        // The build menu with a recent command and a saved shortcut.
        if (runBuildCommand("echo from the command field", "user") != null) throw new IllegalStateException("smoke: the one-off command didn't start");
        Builds.Config shortcut = builds.addCustom("Dev client", "runClient --args=\"--username Dev\"");
        if (!shortcut.command().equals("./gradlew runClient --args=\"--username Dev\"")) throw new IllegalStateException("smoke: shortcut resolved to " + shortcut.command());
        while (builds.busy()) {
            Runnable task;
            while ((task = pending.poll()) != null) task.run();
            if (System.currentTimeMillis() > deadline + 20_000) throw new IllegalStateException("smoke: the one-off command didn't finish");
            Thread.sleep(20);
        }
        smokeFrame(12.6);
        Ui.Hit pick = ui.hit("live.build.pick");
        if (pick == null) throw new IllegalStateException("smoke: no build picker");
        pick.click().run();
        ui.mx = pick.x() + 60;
        ui.my = pick.y() + pick.h() + 40;
        smokeFrame(12.8);
        smokeFrame(13.2);
        written.add(capture("out/gpu-smoke-build-menu.png"));
        overlays.closeMenu();
        builds.removeCustom(shortcut.id());
        buildPanel.editCommand("");
        ui.focus(null);
        smokeFrame(13.3);
        live.showTab(LivePanel.ACTIVITY);
        System.out.println("smoke: build OK (" + problems.size() + " problems, " + builds.lines().size() + " output lines)");
    }

    /**
     * The menu bar and the status bar: the status bar under a two-line selection in a method, File opened from the
     * keyboard with Recent Projects open, Edit in Light+, and the menu model's keyboard paths checked on the way.
     */
    private void smokeChrome(List<String> written) throws Exception {
        closeCompletionForSmoke();
        openFile(Path.of(repo, "src", "Ui.java"), 1);
        code.smokeSelection("void segmented(");
        ui.focus("code");
        smokeFrame(10.95);
        smokeFrame(10.96);
        written.add(capture("out/gpu-smoke-statusbar.png"));
        if (code.status() == null || code.status().selectedLines() != 2) throw new IllegalStateException("smoke: the selection should span two lines");

        menuBar.open(0, true);
        smokeFrame(10.97);
        overlays.key(GLFW_KEY_DOWN, 0);
        overlays.key(GLFW_KEY_DOWN, 0);
        overlays.key(GLFW_KEY_RIGHT, 0); // Recent Projects opens beside its row
        smokeFrame(10.98);
        smokeFrame(10.99);
        written.add(capture("out/gpu-smoke-menubar-file.png"));
        overlays.key(GLFW_KEY_LEFT, 0);
        overlays.key(GLFW_KEY_RIGHT, 0);
        if (overlays.barMenuOpen() != 0) throw new IllegalStateException("smoke: Right on Recent Projects should open its submenu, not the next menu");
        overlays.key(GLFW_KEY_ESCAPE, 0);
        overlays.key(GLFW_KEY_UP, 0);
        overlays.key(GLFW_KEY_RIGHT, 0); // Open Project has no submenu: Right moves on to the Edit menu
        if (overlays.barMenuOpen() != 1) throw new IllegalStateException("smoke: Right should move to the Edit menu, got " + overlays.barMenuOpen());
        Palette.apply(Palette.byId("light-plus"));
        smokeFrame(11.0);
        smokeFrame(11.01);
        written.add(capture("out/gpu-smoke-menubar-light.png"));
        Palette.apply(Palette.THEMES.getFirst());
        overlays.key(GLFW_KEY_ESCAPE, 0);
        if (overlays.menuOpen()) throw new IllegalStateException("smoke: Escape should close the menu");
        center = Center.TEAM;
        smokeFrame(11.02);
        written.add(capture("out/gpu-smoke-statusbar-team.png"));
        center = Center.CODE;
        ui.focus(null);
    }

    /**
     * Templates and AI completion in the editor: the popup offering live templates, a fori expanded with its first stop
     * typed and mirrored, postfix templates after an expression, a suggestion on one line and on several, and Light+.
     */
    private void smokeCodeAssist(List<String> written) throws Exception {
        closeCompletionForSmoke();
        center = Center.CODE;
        openFile(Path.of(repo, "src", "Ui.java"), 1);
        code.smokeCaretAtEnd("void segmented(");
        ui.focus("code");
        code.smokeCompletion("\n        int[] values = new int[4];\n        sou");
        smokeFrame(11.10);
        smokeFrame(11.30);
        written.add(capture("out/gpu-smoke-template-popup.png"));
        closeCompletionForSmoke();
        code.smokeDeleteBack(3);
        if (!code.smokeTemplate("fori", "idx")) throw new IllegalStateException("smoke: fori wasn't offered");
        String loop = code.smokeCaretLine();
        if (!loop.contains("for (int idx = 0; idx < values.length; idx++) {")) throw new IllegalStateException("smoke: the index should mirror into the loop: " + loop);
        smokeFrame(11.40);
        smokeFrame(11.50);
        written.add(capture("out/gpu-smoke-template-stops.png"));
        code.key(GLFW_KEY_TAB, 0);
        code.key(GLFW_KEY_TAB, 0); // past the last stop: the caret goes to the loop's body
        code.smokeCompletion("values.fo");
        smokeFrame(11.60);
        smokeFrame(11.80);
        written.add(capture("out/gpu-smoke-postfix-popup.png"));
        closeCompletionForSmoke();
        code.smokeDeleteBack("values.fo".length());
        code.smokeInsert("int total = 0;\n            ");
        code.smokeSuggestion("total += values[idx];");
        smokeFrame(11.90);
        written.add(capture("out/gpu-smoke-ai-ghost.png"));
        code.smokeSuggestion("total += values[idx];\n            if (total > 10) {\n                break;\n            }");
        smokeFrame(11.95);
        written.add(capture("out/gpu-smoke-ai-ghost-lines.png"));
        Palette.apply(Palette.byId("light-plus"));
        smokeFrame(11.97);
        written.add(capture("out/gpu-smoke-ai-light.png"));
        Palette.apply(Palette.THEMES.getFirst());
        code.dismissSuggestion();
        ui.focus(null);
        System.out.println("smoke: templates and AI suggestions OK");
    }

    private void closeCompletionForSmoke() {
        if (code.completionOpen()) code.key(GLFW_KEY_ESCAPE, 0);
    }

    /** The Terminal panel in place of Live: two sessions running a scripted build (real shells), a selection, Light+. */
    private void smokeTerminal(List<String> written) throws Exception {
        center = Center.TEAM;
        overlays.closeNow();
        terminals.shellOverride = List.of("bash", "--norc", "--noprofile", "-i");
        String prompt = "printf '\\033[1;32m~/Projects/nilmod\\033[0m $ '";
        // Ten rows: all of it fits the smoke window's panel.
        String script = String.join("; ",
                "printf '\\033]0;nilmod: gradle\\007'",
                prompt, "printf './gradlew build\\n> Task :compileJava\\n> Task :test \\033[2mUP-TO-DATE\\033[0m\\n'",
                "printf '\\033[1;32mBUILD SUCCESSFUL\\033[0m in 4s\\n7 actionable tasks: \\033[1m5 executed\\033[0m, 2 up-to-date\\n'",
                prompt, "printf 'git status -s\\n \\033[31mM\\033[0m src/main/java/net/nil/NilMod.java\\n\\033[32mA\\033[0m  src/main/java/net/nil/Glow.java\\n'",
                "i=16; while [ $i -le 57 ]; do printf \"\\033[48;5;${i}m \"; i=$((i+1)); done; printf '\\033[0m  \\033[1;34mbuild\\033[0m  \\033[1;32mgradlew\\033[0m  settings.gradle\\n'",
                prompt, "printf 'smoke-ready'", "exec sleep 120");
        Terminals.Session build = terminals.open(Terminals.DESKTOP, 120, 16, projectPath(), script);
        Terminals.Session second = terminals.open(Terminals.DESKTOP, 120, 16, projectPath(), "printf '\\033]0;~/Projects/pointbridge\\007second terminal\\n'; exec sleep 120");
        terminalOpen = true;
        terminalPanel.smokeActivate(build.id);
        ui.focus(TerminalPanel.FOCUS);
        smokeFrame(12.9);
        long deadline = System.currentTimeMillis() + 8000;
        int readyRow = -1;
        while (readyRow < 0 && System.currentTimeMillis() < deadline) {
            synchronized (build.emu) {
                for (int r = 0; r < build.emu.rows(); r++) if (build.emu.line(r).text(0, build.emu.cols()).contains("BUILD SUCCESSFUL")) readyRow = r;
                if (readyRow >= 0 && !build.emu.line(build.emu.cursorY()).text(0, build.emu.cols()).contains("smoke-ready")) readyRow = -1;
            }
            Thread.sleep(20);
        }
        if (readyRow < 0) {
            StringBuilder screen = new StringBuilder();
            synchronized (build.emu) { for (int r = 0; r < build.emu.rows(); r++) screen.append(build.emu.line(r).text(0, build.emu.cols()).stripTrailing()).append('\n'); }
            throw new IllegalStateException("smoke: the terminal script didn't finish (" + build.cols() + "x" + build.rows() + ", running " + build.running() + "):\n" + screen);
        }
        synchronized (build.emu) { build.emu.feed("\u001b[11D\u001b[K"); } // the marker, not part of the picture
        terminalPanel.smokeSelect(build.id, readyRow, 0, 15);
        smokeFrame(13.0);
        smokeFrame(13.05);
        written.add(capture("out/gpu-smoke-terminal.png"));
        Palette.apply(Palette.byId("light-plus"));
        smokeFrame(13.1);
        smokeFrame(13.15);
        written.add(capture("out/gpu-smoke-terminal-light.png"));
        Palette.apply(Palette.THEMES.getFirst());
        smokeTerminalKeys();
        terminals.close(build.id);
        terminals.close(second.id);
        terminals.shellOverride = null;
        terminalOpen = false;
        ui.focus(null);
        smokeFrame(13.2);
    }

    /** Keys through the workspace's own routing into a focused interactive shell: letters that are canvas shortcuts, Enter, Ctrl+C. */
    private void smokeTerminalKeys() throws Exception {
        Terminals.Session shell = terminals.open(Terminals.DESKTOP, 100, 10, projectPath(), null);
        terminalPanel.smokeActivate(shell.id);
        ui.focus(TerminalPanel.FOCUS);
        smokeFrame(13.16);
        java.util.function.Consumer<String> type = text -> text.codePoints().forEach(c -> {
            int glfw = c >= 'a' && c <= 'z' ? GLFW_KEY_A + c - 'a' : c == ' ' ? GLFW_KEY_SPACE : GLFW_KEY_UNKNOWN;
            key(glfw, GLFW_PRESS, 0);
            character(c);
        });
        // "e", "f" and "g" are canvas shortcuts (agent editor, fit, group): here they must reach the shell.
        type.accept("sleep 30");
        key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
        Thread.sleep(300);
        key(GLFW_KEY_C, GLFW_PRESS, GLFW_MOD_CONTROL);
        type.accept("echo feg routed");
        key(GLFW_KEY_ENTER, GLFW_PRESS, 0);
        long deadline = System.currentTimeMillis() + 8000;
        boolean routed = false;
        while (!routed && System.currentTimeMillis() < deadline) {
            Runnable task;
            while ((task = pending.poll()) != null) task.run();
            synchronized (shell.emu) {
                for (int r = 0; r < shell.emu.rows(); r++) {
                    String line = shell.emu.line(r).text(0, shell.emu.cols()).stripTrailing();
                    if (line.equals("feg routed")) routed = true;
                }
            }
            Thread.sleep(20);
        }
        if (!routed || overlays.blocking()) {
            StringBuilder screen = new StringBuilder();
            synchronized (shell.emu) { for (int r = 0; r < shell.emu.rows(); r++) screen.append(shell.emu.line(r).text(0, shell.emu.cols()).stripTrailing()).append('\n'); }
            throw new IllegalStateException("smoke: keys didn't reach the terminal (dialog open: " + overlays.blocking() + "):\n" + screen);
        }
        terminals.close(shell.id);
    }

    private void smokeFrame(double time) {
        render(time);
    }

    /**
     * Selecting chat text through the real input path: press on a word, drag to another, drag past the top edge (which
     * scrolls the conversation under the pointer), let go, then click elsewhere to drop it.
     */
    private void smokeChatDrag(List<String> written) throws Exception {
        // The main chat is taller than the panel, so a drag at its edge has something to scroll.
        chat.open("bubble:b1");
        chat.clearSelection();
        smokeFrame(38.0);
        smokeFrame(38.1);
        float[] at = chat.smokeSpot("Settings section"), to = chat.smokeSpot("Missing CLIs");
        if (at == null || to == null) throw new IllegalStateException("the chat drag render found no words to drag over");
        ui.mx = at[0];
        ui.my = at[1];
        mouse(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 0);
        ui.mx = to[0];
        ui.my = to[1];
        chat.drag();
        smokeFrame(38.2);
        String dragged = chat.selectionText();
        // Both ends land mid-word, and the bullet marker of the line between them comes with it.
        if (dragged == null || !dragged.contains("provider picker in the agent editor") || !dragged.contains("\n– Missin"))
            throw new IllegalStateException("a drag across the chat selected “" + (dragged == null ? null : dragged.replace("\n", "\\n")) + "”");
        written.add(capture("out/gpu-smoke-chat-selection-drag.png"));
        // Past the top edge: the conversation scrolls under the pointer and the selection follows it up.
        Ui.Hit panel = ui.hit("chat");
        float before = chat.smokeScroll();
        if (before <= 0) throw new IllegalStateException("the chat drag render needs a conversation that scrolls");
        ui.my = panel.y() - 40;
        for (double t = 38.3; t < 38.9; t += .05) smokeFrame(t);
        float scrolled = before - chat.smokeScroll();
        if (scrolled <= 0) throw new IllegalStateException("dragging past the top edge didn't scroll the chat");
        mouse(GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE, 0);
        if (!chat.hasSelection()) throw new IllegalStateException("letting go lost the selection");
        // A plain click elsewhere drops it, and still reaches what it clicked on.
        ui.mx = panel.x() + panel.w() / 2;
        ui.my = panel.y() + panel.h() / 2;
        mouse(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 0);
        mouse(GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE, 0);
        if (chat.hasSelection()) throw new IllegalStateException("a click in the chat left the selection behind");
        smokeFrame(39.0);
        System.out.println("smoke: chat drag selection OK (“" + dragged.replace("\n", "\\n") + "”, edge scroll " + Math.round(scrolled) + " units,"
                + " the click cleared it and the chat followed the latest message again)");
    }

    /**
     * A long paste in the composer: it folds into a chip, typing carries on around it, the chip's card shows what it
     * holds, and what would be sent is the pasted text again, exactly as it came in.
     */
    private void smokePaste(List<String> written) throws IOException {
        chat.open("bubble:b1");
        Conversations.Thread thread = conversations.thread("bubble:b1");
        thread.draft.set("");
        thread.pastes.clear();
        StringBuilder pasted = new StringBuilder("private void drawComposer(String key, Conversations.Thread thread, float x, float y, float w, float h) {\n");
        for (int i = 0; i < 410; i++) pasted.append("\tfloat row").append(i).append(" = y + ").append(i).append(" * LINE;\n");
        pasted.append("}\n");
        ui.focus("composer");
        thread.draft.set("this is the composer — ");
        thread.draft.paste(pasted.toString());
        ui.mx = -100;
        ui.my = -100;
        smokeFrame(39.2);
        smokeFrame(39.3);
        if (!thread.draft.value().equals("this is the composer — [#1 pasted 412 lines]"))
            throw new IllegalStateException("a long paste didn't fold: “" + thread.draft.value() + "”");
        written.add(capture("out/gpu-smoke-chat-paste.png"));

        thread.draft.insert("\nwhy does row410 overlap the send button?");
        smokeFrame(39.4);
        written.add(capture("out/gpu-smoke-chat-paste-typed.png"));

        // Pointing at the chip says what it holds.
        Ui.Hit chip = ui.hit("chat.paste.1.0");
        if (chip == null) throw new IllegalStateException("the folded paste has no chip to point at");
        ui.mx = chip.x() + chip.w() / 2;
        ui.my = chip.y() + chip.h() / 2;
        smokeFrame(39.5);
        smokeFrame(39.6);
        written.add(capture("out/gpu-smoke-chat-paste-card.png"));

        String out = thread.pastes.expand(thread.draft.value());
        if (!out.equals("this is the composer — " + pasted + "\nwhy does row410 overlap the send button?"))
            throw new IllegalStateException("the message wouldn't carry the paste back verbatim");
        System.out.println("smoke: composer paste OK (412 lines folded to a chip, " + out.length() + " characters would go out verbatim)");
        ui.mx = -100;
        ui.my = -100;
        thread.draft.set("");
        thread.pastes.clear();
        smokeFrame(39.7);
    }

    /** The Project menu (the open project ticked, recent ones, found folders) and Manage projects, on throwaway folders. */
    private void smokeProjects(List<String> written) throws Exception {
        Path root = Files.createTempDirectory("pointbridge-smoke-projects-");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> Attachments.deleteTree(root)));
        String[][] folders = {{"nilmod", "build.gradle"}, {"portfolio-site", "package.json"}, {"voxel-engine", "Cargo.toml"}, {"notes", ".git"}};
        List<Path> made = new ArrayList<>();
        for (String[] f : folders) {
            Path dir = Files.createDirectories(root.resolve(f[0]));
            if (f[1].startsWith(".")) Files.createDirectories(dir.resolve(f[1])); else Files.writeString(dir.resolve(f[1]), "");
            made.add(dir);
        }
        long now = System.currentTimeMillis();
        projects.setDiscovered(List.of(made.get(2), made.get(3)));
        projects.opened(made.get(1), now - 86_400_000);
        projects.opened(made.get(0), now - 3_600_000);
        projects.opened(projectPath(), now);
        smokeFrame(2.9965);
        Ui.Hit header = ui.hit("tree.header");
        if (header != null) header.click().run();
        smokeFrame(2.997);
        smokeFrame(2.9975);
        written.add(capture("out/gpu-smoke-projects.png"));
        overlays.closeMenu();
        overlays.projects();
        smokeFrame(2.998);
        smokeFrame(2.9985);
        written.add(capture("out/gpu-smoke-projects-manage.png"));
        overlays.closeNow();
    }

    /**
     * The Connect phone dialog with the Screen switch on and set up, then the "Phone has control" pill. A preview backend
     * stands in for the helpers: no portal, no capture, no input devices.
     */
    private void smokeScreen(List<String> written) throws Exception {
        remote.screenBackend = new ScreenShare.Backend() {
            public ScreenShare.Capture capture(ScreenShare.StreamParams params, java.util.function.Consumer<Map<String, Object>> events) throws IOException { throw new IOException("preview"); }
            public String probe() { return null; }
            public boolean permitted() { return true; }
            public ScreenInput.Device inputDevice() { return ScreenShare.logging(new ArrayList<>()); }
            public int[] setup() { return new int[]{3840, 2400}; }
        };
        remote.setScreenEnabled(true);
        ScreenShare share = remote.screen();
        share.setSize(3840, 2400);
        for (int i = 0; i < 100 && !share.ready(); i++) Thread.sleep(10);
        remote.setTerminalEnabled(true); // the terminal switch on beside it
        remote.notices.load(Map.of("100.101.102.103", "pixel-8"));
        overlays.phone();
        smokeFrame(2.97);
        smokeFrame(2.98);
        written.add(capture("out/gpu-smoke-phone-screen.png"));
        remote.setTerminalEnabled(false);
        overlays.closeNow();
        remote.notices.begin("100.126.117.50", true); // a phone in a session that isn't trusted: the pill offers Trust
        share.input().apply(Map.of("t", "move", "dx", 1.0, "dy", 0.0));
        smokeFrame(2.99);
        smokeFrame(2.995);
        written.add(capture("out/gpu-smoke-screen-pill.png"));
        if (!share.session() || !share.control()) throw new IllegalStateException("smoke: input should start a screen session with control");
        remote.notices.end("100.126.117.50");
        remote.notices.load(Map.of());
        remote.setScreenEnabled(false);
        smokeFrame(2.996);
    }

    /**
     * A CLI's own surfaces in a chat — the permission card it raises and the {@code /} menu of its commands — and then
     * Claude mode: the session list beside the terminal each session runs in, a closed session, and the settings that
     * are left when there is no team.
     */
    private void smokeClaude(List<String> written) throws Exception {
        overlays.closeMenu();
        overlays.closeNow();
        List<Team.Agent> team = agents;
        Execution realExecution = execution;

        // A native agent's chat: what its CLI loaded, and the tool it now wants to use.
        String agent = agents.getFirst().id();
        execution = new SmokeSession(realExecution, agent);
        chat.open(Conversations.agentKey(agent));
        conversations.post(Conversations.agentKey(agent), "system", "Claude Code · claude-opus-5 · 4 skills · 8 commands · MCP: gmail (connected) · memory on.", Conversations.Kind.SYSTEM, 0);
        conversations.post(Conversations.agentKey(agent), "user", "Round the panel corners and check it renders.", Conversations.Kind.TEXT, 0);
        conversations.post(Conversations.agentKey(agent), agent, "I'll change the radius in Render2D and run the smoke render.", Conversations.Kind.TEXT, 0);
        long now = System.currentTimeMillis();
        askChanged(new RunnerHost.Ask(41, agent, layout.bubbles.getFirst().id, "you", null, null,
                "Run ./run.sh --gpu-smoke?\n\n./run.sh --gpu-smoke", "waiting", now, 0, null, "question", "Bash",
                List.of(new RunnerHost.Ask.Option(HelpDesk.ALLOW, null), new RunnerHost.Ask.Option(HelpDesk.ALWAYS, null),
                        new RunnerHost.Ask.Option(HelpDesk.DENY, null)), false, null, now + 27 * 60_000, null));
        ui.mx = -100; ui.my = -100;
        smokeFrame(30.2);
        smokeFrame(30.3);
        written.add(capture("out/gpu-smoke-claude-permission.png"));

        asks.clear();
        conversations.thread(Conversations.agentKey(agent)).draft.set("/c");
        ui.focus("composer");
        smokeFrame(30.4);
        smokeFrame(30.5);
        written.add(capture("out/gpu-smoke-claude-slash.png"));
        conversations.thread(Conversations.agentKey(agent)).draft.set("");
        ui.focus(null);
        execution = realExecution;

        // Claude mode itself: the sessions are the bubbles, and the one you picked opens beside them — as a
        // chat, or as its terminal. Both views, because they are the whole of the mode.
        claude.setOn(true);
        claude.add("Pointbridge", "");
        claude.add("Renderer notes", System.getProperty("user.home", "/home/you") + "/Projects/renderer");
        showSessions();
        center = Center.TEAM;
        // A stand-in shell, so the smoke render never starts a real CLI and never touches the user's terminals.
        terminals.shellOverride = List.of("/bin/sh");
        for (ClaudeSessions.Session session : claude.sessions())
            claude.replace(session.running("printf 'claude (stand-in for the smoke render)\\n'"));
        String first = claude.sessions().getFirst().id();
        select(first);
        chat.open(Conversations.agentKey(first));
        conversations.post(Conversations.agentKey(first), "user", "round the panel corners and check it renders", Conversations.Kind.TEXT, 0);
        conversations.post(Conversations.agentKey(first), first, "Changed the radius in Render2D and ran the smoke render — the corners are rounder and nothing else moved.", Conversations.Kind.TEXT, 0);
        smokeFrame(30.0);
        smokeFrame(30.1);
        written.add(capture("out/gpu-smoke-claude-sessions.png"));

        // The same sessions as terminals instead: the canvas moves up and the terminal takes the width.
        setSessionView(ClaudeSessions.TERMINAL);
        smokeFrame(30.105);
        smokeFrame(30.108);
        written.add(capture("out/gpu-smoke-claude-terminal.png"));

        // The wrapper's own menu of the CLI's commands, over the session's terminal.
        Ui.Hit commands = ui.hit(TerminalPanel.CLAUDE_FOCUS + ".commands");
        if (commands == null) throw new IllegalStateException("smoke: the session terminal has no commands button");
        commands.click().run();
        smokeFrame(30.11);
        smokeFrame(30.115);
        written.add(capture("out/gpu-smoke-claude-commands.png"));
        overlays.closeMenu();

        // Closing keeps a session: it goes to the Closed menu, with Reopen and Delete for good.
        claude.add("Docs", System.getProperty("user.home", "/home/you") + "/Projects/renderer/docs");
        showSessions();
        String docs = claude.sessions().getLast().id();
        closeSession(docs);
        smokeFrame(30.12);
        closedSessionsMenu(360, 200);
        smokeFrame(30.14);
        smokeFrame(30.16);
        written.add(capture("out/gpu-smoke-claude-closed.png"));
        overlays.closeMenu();
        if (deleteSession(docs) != null || !claude.closed().isEmpty()) throw new IllegalStateException("smoke: the closed session wouldn't delete");
        showSessions();
        smokeFrame(30.18);

        // Settings in Claude mode: the mode switch itself, and none of the rows that only mean something to a team.
        overlays.settings();
        smokeFrame(30.55);
        smokeFrame(30.56);
        written.add(capture("out/gpu-smoke-claude-settings.png"));
        overlays.closeNow();
        for (ClaudeSessions.Session session : claude.sessions()) {
            Terminals.Session shell = sessionTerminal(session.id(), false);
            if (shell != null) terminals.close(shell.id);
        }
        terminals.shellOverride = null;
        setSessionView(ClaudeSessions.CHAT);
        claude.setOn(false);
        agents = team;
        smokeFrame(30.6);
    }

    /** What a Claude-mode session reports it loaded, so the smoke shots have a card and a {@code /} menu to show. */
    private record SmokeSession(Execution real, String session) implements Execution {
        @Override public boolean busy() { return real.busy(); }
        @Override public void sendToBubble(String bubbleId, String text) { }
        @Override public void sendToAgent(String agentId, String text) { }
        @Override public void stop() { }
        @Override public AgentBackend.Harness harness(String agentId) {
            if (!session.equals(agentId)) return real.harness(agentId);
            return new AgentBackend.Harness("9f3c81d2", "claude-opus-5", "default", "default", "~/.claude/projects/pointbridge/memory/",
                    List.of(new AgentBackend.Command("compact", "Clear the conversation history but keep a summary", ""),
                            new AgentBackend.Command("config", "Open config panel", ""),
                            new AgentBackend.Command("context", "Visualize current context usage as a colored grid", ""),
                            new AgentBackend.Command("cost", "Show the total cost and duration of the current session", ""),
                            new AgentBackend.Command("clear", "Clear conversation history and free up context", "")),
                    List.of("pointbridge-screenshot", "pointbridge-web-check"), List.of("gmail (connected)"), List.of(), List.of("Explore", "Plan"));
        }
    }

    private String capture(String file) throws IOException {
        gpu.flush();
        int[] fw = new int[1], fh = new int[1];
        glfwGetFramebufferSize(window, fw, fh);
        ByteBuffer pixels = org.lwjgl.BufferUtils.createByteBuffer(fw[0] * fh[0] * 4);
        glReadPixels(0, 0, fw[0], fh[0], GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        BufferedImage image = new BufferedImage(fw[0], fh[0], BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < fh[0]; y++)
            for (int x = 0; x < fw[0]; x++) {
                int i = ((fh[0] - 1 - y) * fw[0] + x) * 4;
                image.setRGB(x, y, ((pixels.get(i) & 255) << 16) | ((pixels.get(i + 1) & 255) << 8) | (pixels.get(i + 2) & 255));
            }
        Path path = Path.of(file);
        Files.createDirectories(path.getParent());
        ImageIO.write(image, "png", path.toFile());
        return file;
    }
}
