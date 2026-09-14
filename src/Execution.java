import java.util.List;

/**
 * Runs agents on behalf of the workspace. Implementations call back into {@link GpuWorkspace}
 * only through {@code app.post(...)} so every state change happens on the UI thread.
 */
interface Execution {
    boolean busy();

    /** Posts a request into a bubble's group chat; its members discuss and delegate down the tree. */
    void sendToBubble(String bubbleId, String text);

    /** Direct conversation with one agent, working in the project folder. */
    void sendToAgent(String agentId, String text);

    /** A request with files attached (text may then be blank). Runners that don't handle files send the text alone. */
    default void sendToBubble(String bubbleId, String text, List<Attachments.Attachment> attachments) { sendToBubble(bubbleId, text); }

    /** A direct message with files attached (text may then be blank). */
    default void sendToAgent(String agentId, String text, List<Attachments.Attachment> attachments) { sendToAgent(agentId, text); }

    void stop();
}
