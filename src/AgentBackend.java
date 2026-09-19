import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs one agent turn: a prompt in, streamed events out, a final reply back. {@link CliAgent}
 * drives the real Claude Code / Codex CLIs; tests substitute a scripted fake.
 */
interface AgentBackend {
    /**
     * ROUTE is the router's short turn that picks who takes a request (see TeamRunner). CONSULT is a read-only turn in
     * which an agent answers a question another agent asked it (see HelpDesk).
     */
    enum Purpose { CHAT, DISCUSS, DECIDE, WORK, REPORT, ROUTE, CONSULT;

        /** Turns that coordinate rather than change code: meetings, plans, reports and routing. */
        boolean coordination() { return this == DISCUSS || this == DECIDE || this == REPORT || this == ROUTE; }

        /** Turns the user talks into: a direct chat, or the work a job asked for. */
        boolean conversational() { return this == CHAT || this == WORK; }
    }

    /**
     * @param system  role and rules (Claude: appended system prompt; Codex: prepended to the prompt)
     * @param canEdit false for read-only turns (discussion, planning, reports)
     * @param readDir a folder outside {@code dir} the CLI must be allowed to read (the attachment store), or null
     * @param images  image files attached to what this turn is about, for CLIs that take images on the command line
     * @param resume  the CLI session to continue warm: this agent's previous turn in the same job, or in the same chat (null: a fresh one)
     * @param freshPrompt the prompt to use instead when {@code resume} can't be continued and a fresh session starts (null: {@code prompt});
     *                    a prompt that continues a session leaves out what the session already knows
     */
    record Turn(Team.Agent agent, Purpose purpose, String system, String prompt, Path dir, boolean canEdit, Path readDir, List<Path> images, String resume, String freshPrompt,
                String modelOverride, String effortOverride, String permissionMode) {
        public Turn {
            images = images == null ? List.of() : List.copyOf(images);
        }

        public Turn(Team.Agent agent, Purpose purpose, String system, String prompt, Path dir, boolean canEdit, Path readDir, List<Path> images, String resume, String freshPrompt) {
            this(agent, purpose, system, prompt, dir, canEdit, readDir, images, resume, freshPrompt, null, null, null);
        }

        /** The same turn run as another model, effort or permission mode (Budget mode, the router's difficulty, Plan first). */
        Turn as(String modelOverride, String effortOverride, String permissionMode) {
            return new Turn(agent, purpose, system, prompt, dir, canEdit, readDir, images, resume, freshPrompt, modelOverride, effortOverride, permissionMode);
        }

        public Turn(Team.Agent agent, Purpose purpose, String system, String prompt, Path dir, boolean canEdit, Path readDir, List<Path> images, String resume) {
            this(agent, purpose, system, prompt, dir, canEdit, readDir, images, resume, null);
        }

        public Turn(Team.Agent agent, Purpose purpose, String system, String prompt, Path dir, boolean canEdit, Path readDir, List<Path> images) {
            this(agent, purpose, system, prompt, dir, canEdit, readDir, images, null, null);
        }

        public Turn(Team.Agent agent, Purpose purpose, String system, String prompt, Path dir, boolean canEdit) {
            this(agent, purpose, system, prompt, dir, canEdit, null, List.of(), null, null);
        }

        Turn fresh() { return fresh(null); }

        /** The same turn started over without a session, told (when {@code preamble} is given) why it lost the earlier one. */
        Turn fresh(String preamble) {
            String text = freshPrompt != null ? freshPrompt : prompt;
            if (preamble != null) text = preamble + "\n\n" + text;
            return new Turn(agent, purpose, system, text, dir, canEdit, readDir, images, null, null, modelOverride, effortOverride, permissionMode);
        }

        /** Turns a user can talk into and interrupt like a CLI session: direct chats and work. */
        boolean conversational() { return purpose == Purpose.CHAT || purpose == Purpose.WORK; }
    }

    /** One of the CLI's own slash commands, as it reports them (description and hint are blank when it says nothing). */
    record Command(String name, String description, String hint) {}

    /**
     * What a native Claude Code session brought with it, as the CLI reports at the start of a turn: the model it resolved,
     * the permission mode, where its own memory lives, and the commands, skills, MCP servers, plugins and subagents it
     * loaded. Shown in the chat so the user can see the session is the one their terminal would give them.
     */
    record Harness(String sessionId, String model, String permissionMode, String outputStyle, String memoryDir,
                   List<Command> commands, List<String> skills, List<String> mcpServers, List<String> plugins, List<String> agents) {
        public Harness {
            commands = commands == null ? List.of() : List.copyOf(commands);
            skills = skills == null ? List.of() : List.copyOf(skills);
            mcpServers = mcpServers == null ? List.of() : List.copyOf(mcpServers);
            plugins = plugins == null ? List.of() : List.copyOf(plugins);
            agents = agents == null ? List.of() : List.copyOf(agents);
        }
    }

    /** A tool call the CLI wants approved: what it is, one line for the card, and the detail (a command, a path, a plan). */
    record Permission(String tool, String summary, String detail) {}

    /** How an asked-for permission was decided: allowed (perhaps for the rest of the chat), or refused with a reason. */
    interface Decision {
        void made(boolean allow, boolean always, String reason);
    }

    /** Receives what the agent does while it works. Called on the backend's worker thread. */
    interface Listener {
        /** kind ∈ message, think, read, search, edit, command, task, workflow, ask, report, handoff, error. */
        void activity(String kind, String detail, String path);

        /**
         * A Live row ({@code kind}, {@code detail}, {@code path}) with what the chats' process view shows on top of it:
         * {@code text}, the whole thinking, message, command or error when the one-line detail is shortened (else null),
         * and {@code call}, which ties a tool call to its {@link #result} (else null).
         */
        default void step(String kind, String detail, String path, String text, String call) { activity(kind, detail, path); }

        /** The result of the tool call {@code call}: its output, the command's exit code when known, and whether it failed. */
        default void result(String call, String output, Integer exit, boolean failed) { }

        /** Short present-tense description, e.g. "Editing src/Ui.java". */
        void doing(String text);

        /** Raw CLI output (complete lines, newline-terminated). */
        void output(String chunk);

        /** The CLI session the turn ran in, when the CLI can continue it ({@link Turn#resume}). */
        default void session(String id) { }

    /** Something the chat should say in its own right, outside the turn's process (a session that couldn't be continued). */
    default void note(String text) { }

    /**
     * How much of the plan's windows the account has used, as the CLI reports it on every turn: percentages 0-100 and when
     * the five-hour window resets (epoch millis, 0 when unknown). Shown as a meter, so a run isn't started into a wall.
     */
    default void limits(int fiveHourPct, int sevenDayPct, long resetsAt) { }

        /**
         * A reply the agent gave while its turn keeps running (a workflow it started is still going, or it answered a
         * message delivered meanwhile). The turn's final reply comes from {@link AgentBackend#run} as usual.
         */
        default void interim(String text) { }

        /** What the CLI loaded for this turn (native Claude mode): its commands, skills, memory and the rest. */
        default void harness(Harness harness) { }

        /**
         * The CLI asks whether the agent may make this tool call, as it would in a terminal. The answer comes back through
         * {@code decide} from any thread, so nothing blocks the stream. False when nobody can be asked: the caller refuses.
         */
        default boolean permission(Permission permission, Decision decide) { return false; }
    }

    /** Returns the agent's final reply. Throws {@link Interrupted} when {@link #interrupt} cut the turn short. */
    String run(Turn turn, Listener listener, Cancel cancel) throws LimitReached, Stopped, Interrupted, Exception;

    /**
     * Hands a message from the user to the turn the agent is running, as typing into a CLI while it works does: the
     * agent reads it at its next chance within the same turn. False when the agent isn't running a turn that can take
     * input (the message then waits for its next turn).
     */
    default boolean deliver(String agentId, String text) { return false; }

    /**
     * Interrupts the turn the agent is running, as Esc does in the CLI: the turn ends at once with {@link Interrupted},
     * and the agent's session (what it read and did so far) is kept for its next turn. False when nothing runs for it.
     */
    default boolean interrupt(String agentId) { return false; }

    /** Ends the CLI processes kept alive between turns (Pointbridge is quitting). */
    default void close() { }

    /** The provider refused the turn because a usage, rate or session limit was reached. */
    final class LimitReached extends Exception {
        LimitReached(String message) { super(message); }
    }

    /** The turn was cancelled by the user. */
    final class Stopped extends Exception {
        Stopped() { super("Run stopped."); }
    }

    /** The user interrupted the turn ({@link #interrupt}); its session is kept, so the next turn can continue it. */
    final class Interrupted extends Exception {
        Interrupted() { super("Interrupted by the user."); }
    }

    /** Cancellation shared by every turn of one job; cancelling runs the registered kill hooks. */
    final class Cancel {
        private volatile boolean cancelled;
        private final List<Runnable> hooks = new CopyOnWriteArrayList<>();

        boolean cancelled() { return cancelled; }

        void check() throws Stopped { if (cancelled) throw new Stopped(); }

        /** Registers a hook (run immediately when already cancelled); the returned handle unregisters it. */
        Runnable onCancel(Runnable hook) {
            hooks.add(hook);
            if (cancelled) hook.run();
            return () -> hooks.remove(hook);
        }

        void cancel() {
            cancelled = true;
            for (Runnable hook : hooks) {
                try { hook.run(); } catch (RuntimeException ignored) { /* keep cancelling the rest */ }
            }
        }
    }
}
