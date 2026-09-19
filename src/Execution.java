import java.util.List;

/**
 * Runs agents on behalf of the workspace. Implementations call back into {@link GpuWorkspace}
 * only through {@code app.post(...)} so every state change happens on the UI thread.
 */
interface Execution {
    /** One request being worked on: a team job or a direct chat's turn. {@code working} and {@code queued} are agent ids. */
    record JobInfo(String id, String key, String title, boolean team, long startedAt, List<String> working, List<String> queued) {}

    /** True while anything runs or waits to run. */
    boolean busy();

    /** Posts a request into a bubble's group chat; its members discuss and delegate down the tree. */
    void sendToBubble(String bubbleId, String text);

    /** Direct conversation with one agent, working in the project folder. */
    void sendToAgent(String agentId, String text);

    /** A request with files attached (text may then be blank). Runners that don't handle files send the text alone. */
    default void sendToBubble(String bubbleId, String text, List<Attachments.Attachment> attachments) { sendToBubble(bubbleId, text); }

    /** A direct message with files attached (text may then be blank). */
    default void sendToAgent(String agentId, String text, List<Attachments.Attachment> attachments) { sendToAgent(agentId, text); }

    /** Stops everything. */
    void stop();

    /** Jobs running or waiting, oldest first. */
    default List<JobInfo> jobs() { return List.of(); }

    /** Whether an agent has a turn running or waiting for it. */
    default boolean agentBusy(String agentId) { return false; }

    /**
     * Whether an agent has a turn running <em>now</em> — one a Stop can actually reach. Narrower than {@link #agentBusy},
     * which also counts work merely queued: interrupting a queued agent does nothing, so nothing may offer to.
     */
    default boolean agentTurnRunning(String agentId) { return agentBusy(agentId); }

    /** Whether a job works in this chat (its own request, or a turn posting there right now). */
    default boolean chatBusy(String key) { return busy(); }

    /** The agent running a turn in this chat when the chat is that agent's own and no job of its own works there; else null. */
    default String agentRunningIn(String key) { return null; }

    /** Stops the jobs working in a chat. */
    default void stopChat(String key) { stop(); }

    /** Stops the turn an agent is running; the job it belongs to carries on without it, and turns waiting for the agent go ahead. */
    default void stopAgent(String agentId) { stop(); }

    /** Stops one job; false when there is no such job. */
    default boolean stopJob(String id) { stop(); return true; }

    /**
     * Interrupts what works in a chat, as Esc does in a CLI: running turns end at once but keep their sessions, so the next
     * message there continues the same conversation; the job doesn't go on to further steps.
     */
    default void interruptChat(String key) { stopChat(key); }

    /** Interrupts the turn an agent is running (its session is kept); the job it belongs to carries on without that turn. */
    default void interruptAgent(String agentId) { stopAgent(agentId); }

    /** Interrupts one job; false when there is no such job. */
    default boolean interruptJob(String id) { return stopJob(id); }

    /**
     * How the last message sent to a chat went: {@code "running"} when it went into a turn working there, {@code "queued"}
     * when it waits for a busy agent's next turn, null when it started a turn of its own.
     */
    default String lastDelivery(String key) { return null; }

    /** Questions agents are asking each other right now (see HelpDesk), oldest first. */
    default List<RunnerHost.Ask> asks() { return List.of(); }

    /** Stops an open question (its consult ends, the asker is told); false when it isn't open. */
    default boolean stopQuestion(int id) { return false; }

    /** Answers a question an agent put to the user: the chosen labels, or free text. Returns null when taken, else why not. */
    default String answerQuestion(int id, java.util.List<String> options, String text) { return "There's no open question #" + id + "."; }

    /** What a native Claude agent's session loaded (commands, skills, memory), or null when it hasn't run yet. */
    default AgentBackend.Harness harness(String agentId) { return null; }

    /** Ends agent processes kept alive between turns (Pointbridge is quitting). */
    default void close() { }
}
