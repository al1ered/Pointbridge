import java.nio.file.Path;
import java.util.*;

/**
 * What {@link TeamRunner} needs from the workspace. Reads ({@link #snapshot}, {@link #recent})
 * happen on the UI thread when a job is submitted; every other method may be called from a
 * worker thread and must hand the change to the UI thread itself.
 */
interface RunnerHost {
    /** Immutable copy of one bubble: members lead first; parents are its controllers, primary first (none for the main bubble). */
    record Bubble(String id, String name, List<String> members, List<String> parents) {
        public Bubble {
            members = List.copyOf(members);
            parents = List.copyOf(parents);
        }

        /** A bubble with one controller ("" for none). */
        public Bubble(String id, String name, List<String> members, String parent) { this(id, name, members, parent == null || parent.isEmpty() ? List.of() : List.of(parent)); }

        String lead() { return members.isEmpty() ? null : members.getFirst(); }

        /** The primary controller's id, or "". */
        String parent() { return parents.isEmpty() ? "" : parents.getFirst(); }

        /** True when more than one bubble can hand this one jobs. */
        boolean shared() { return parents.size() > 1; }
    }

    /** Immutable copy of the team and settings taken when a job starts. */
    record Snapshot(List<Team.Agent> agents, List<Bubble> bubbles, String rootId, Path project, Path storage, boolean isolate, int rounds) {
        Team.Agent agent(String id) {
            for (Team.Agent a : agents) if (a.id().equals(id)) return a;
            return null;
        }

        Bubble bubble(String id) {
            for (Bubble b : bubbles) if (b.id().equals(id)) return b;
            return null;
        }

        Bubble root() {
            Bubble root = bubble(rootId);
            return root != null ? root : bubbles.stream().filter(b -> b.parents().isEmpty()).findFirst().orElse(bubbles.isEmpty() ? null : bubbles.getFirst());
        }

        /** Bubbles {@code parent} can hand jobs to, shared ones included. */
        List<Bubble> children(Bubble parent) {
            return bubbles.stream().filter(b -> b != parent && b.parents().contains(parent.id())).toList();
        }

        /** The primary controller, or null. */
        Bubble parentOf(Bubble b) {
            for (Bubble p : parentsOf(b)) return p;
            return null;
        }

        /** Every controller that exists, in order. */
        List<Bubble> parentsOf(Bubble b) {
            List<Bubble> out = new ArrayList<>();
            if (b != null) for (String id : b.parents()) {
                Bubble p = bubble(id);
                if (p != null) out.add(p);
            }
            return out;
        }

        Bubble groupOf(String agentId) {
            for (Bubble b : bubbles) if (b.members().contains(agentId)) return b;
            return null;
        }

        List<Team.Agent> members(Bubble b) {
            List<Team.Agent> out = new ArrayList<>();
            for (String id : b.members()) {
                Team.Agent a = agent(id);
                if (a != null) out.add(a);
            }
            return out;
        }
    }

    Snapshot snapshot();

    /** The last {@code count} messages of a thread (any thread: hosts that keep them on the UI thread hand the read to it). */
    List<Conversations.Message> recent(String threadKey, int count);

    /** The chat a key's messages live in (a one-agent team's chat is its agent's). */
    default String chatKey(String key) { return key; }

    void message(String threadKey, String author, String text, Conversations.Kind kind);

    /** A message with files from the attachment store. Hosts that keep no files post the text alone. */
    default void message(String threadKey, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) {
        message(threadKey, author, text, kind);
    }

    /** The attachment store agents share files into, or null when there is none (ATTACH lines then stay plain text). */
    default Attachments attachments() { return null; }

    void typing(String threadKey, String agentId, boolean on);

    void state(String agentId, String status, String doing);

    void clearStates();

    void activity(String agentId, String kind, String detail, String path);

    // ── Agent processes (see AgentProcess) ─────────────────────────────────

    /** A turn started: {@code id} is new, {@code threadKey} the chat it works for, {@code label} what it's doing ("Deciding who does what"). */
    default void processStart(String id, String threadKey, String agentId, String purpose, String label) { }

    /** A step of turn {@code id}: the Live row it also got, with the full text behind it (see {@link AgentBackend.Listener#step}). */
    default void processStep(String id, String kind, String detail, String path, String text, String call) { }

    default void processResult(String id, String call, String output, Integer exit, boolean failed) { }

    default void processEnd(String id, AgentProcess.Status status) { }

    /** A message holding the turns it came out of ({@code processes}: ids from {@link #processStart}). */
    default void message(String threadKey, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files, List<String> processes) {
        message(threadKey, author, text, kind, files);
    }

    void output(String agentId, String chunk);

    void running(boolean running, String status);

    void runFolder(Path dir, boolean isolated);
}
