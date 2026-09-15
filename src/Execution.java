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

    /** Whether a job works in this chat (its own request, or a turn posting there right now). */
    default boolean chatBusy(String key) { return busy(); }

    /** Stops the jobs working in a chat. */
    default void stopChat(String key) { stop(); }

    /** Stops the turn an agent is running; the job it belongs to carries on without it, and turns waiting for the agent go ahead. */
    default void stopAgent(String agentId) { stop(); }

    /** Stops one job; false when there is no such job. */
    default boolean stopJob(String id) { stop(); return true; }
}
