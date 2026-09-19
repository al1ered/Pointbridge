import java.nio.file.Path;
import java.util.*;

/**
 * What {@link TeamRunner} needs from the workspace. Reads ({@link #snapshot}, {@link #recent})
 * happen on the UI thread when a job is submitted; every other method may be called from a
 * worker thread and must hand the change to the UI thread itself.
 */
interface RunnerHost {
    /**
     * Immutable copy of one bubble: members lead first; parents are its controllers, primary first (none for the main
     * bubble); talk the controllers whose connection also communicates (a subset of parents).
     */
    record Bubble(String id, String name, List<String> members, List<String> parents, List<String> talk) {
        public Bubble {
            members = List.copyOf(members);
            parents = List.copyOf(parents);
            talk = talk == null ? List.of() : List.copyOf(talk);
        }

        public Bubble(String id, String name, List<String> members, List<String> parents) { this(id, name, members, parents, List.of()); }

        /** A bubble with one controller ("" for none). */
        public Bubble(String id, String name, List<String> members, String parent) { this(id, name, members, parent == null || parent.isEmpty() ? List.of() : List.of(parent)); }

        String lead() { return members.isEmpty() ? null : members.getFirst(); }

        /** The primary controller's id, or "". */
        String parent() { return parents.isEmpty() ? "" : parents.getFirst(); }

        /** True when more than one bubble can hand this one jobs. */
        boolean shared() { return parents.size() > 1; }
    }

    /** Immutable copy of the team and settings taken when a job starts; {@code peers} are the communication-only pairs of bubble ids. */
    record Snapshot(List<Team.Agent> agents, List<Bubble> bubbles, String rootId, Path project, Path storage, boolean isolate, int rounds, List<List<String>> peers) {
        public Snapshot {
            peers = peers == null ? List.of() : peers.stream().map(List::copyOf).toList();
        }

        Snapshot(List<Team.Agent> agents, List<Bubble> bubbles, String rootId, Path project, Path storage, boolean isolate, int rounds) {
            this(agents, bubbles, rootId, project, storage, isolate, rounds, List.of());
        }

        /** How two bubbles are connected: "hierarchy", "both", "talk", or null when they aren't. */
        String mode(Bubble x, Bubble y) {
            if (x == null || y == null || x.id().equals(y.id())) return null;
            if (y.parents().contains(x.id())) return y.talk().contains(x.id()) ? "both" : "hierarchy";
            if (x.parents().contains(y.id())) return x.talk().contains(y.id()) ? "both" : "hierarchy";
            for (List<String> p : peers) if (p.size() == 2 && ((p.get(0).equals(x.id()) && p.get(1).equals(y.id())) || (p.get(0).equals(y.id()) && p.get(1).equals(x.id())))) return "talk";
            return null;
        }

        /** Bubbles whose agents may ask {@code b}'s for help: its controllers with communication, bubbles it controls with it, then its peers. */
        List<Bubble> talkPartners(Bubble b) {
            List<Bubble> out = new ArrayList<>();
            if (b == null) return out;
            for (Bubble p : parentsOf(b)) if (b.talk().contains(p.id()) && !out.contains(p)) out.add(p);
            for (Bubble c : children(b)) if (c.talk().contains(b.id()) && !out.contains(c)) out.add(c);
            for (Bubble o : bubbles) if (!o.id().equals(b.id()) && "talk".equals(mode(b, o)) && !out.contains(o)) out.add(o);
            return out;
        }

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

    /** The team as it is right now (a job's {@link #snapshot} is frozen when it starts): who may ask whom follows the live canvas. */
    default Snapshot live() { return snapshot(); }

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

    /** The account's plan usage, as a CLI last reported it (see {@link AgentBackend.Listener#limits}). */
    default void limits(int fiveHourPct, int sevenDayPct, long resetsAt) { }

    /** A native Claude agent reported what its session loaded (commands, skills, memory): the snapshot changed. */
    default void harnessChanged(String agentId) { }

    /**
     * Budget mode is on: every Claude turn runs as sonnet instead of opus and at most at xhigh instead of ultracode, for this
     * run only — nothing is written to the team, so turning it off restores the full layout at once.
     */
    default boolean budget() { return false; }

    /**
     * Effort from the router's difficulty is on: a request the router called trivial or small caps a Claude turn's thinking
     * at high, and a medium one at xhigh. Off by default — the router is guessing about someone else's work, and an agent
     * the user chose ultracode for should not be quietly talked down.
     */
    default boolean effortFromDifficulty() { return false; }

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

    /**
     * A question one agent asked another (see HelpDesk): {@code from} asked {@code to}; {@code by} answers it (another member
     * of {@code to}'s bubble after a usage-limit hand-off). {@code state} is waiting, answering, answered, failed or stopped;
     * {@code process} is the consult turn's id while it answers (else null); {@code endedAt} is 0 while it's open.
     */
    record Ask(int id, String from, String fromBubble, String to, String toBubble, String by, String question, String state, long startedAt, long endedAt, String process,
               String kind, String header, List<Option> options, boolean multi, String detail, long deadlineAt, String answer) {
        /** One answer offered for a question put to the user. */
        record Option(String label, String description) {}

        public Ask {
            options = options == null ? List.of() : List.copyOf(options);
            kind = kind == null ? "agent" : kind;
        }

        /** A question one agent asked another, as 0.9.9 had them. */
        public Ask(int id, String from, String fromBubble, String to, String toBubble, String by, String question, String state, long startedAt, long endedAt, String process) {
            this(id, from, fromBubble, to, toBubble, by, question, state, startedAt, endedAt, process, "agent", null, List.of(), false, null, 0, null);
        }

        boolean open() { return state.equals("waiting") || state.equals("answering"); }

        /** Put to the user rather than to a teammate: {@code to} is the reserved id "you". */
        boolean forUser() { return !"agent".equals(kind); }
    }

    /** A question started, changed state or ended. */
    default void askChanged(Ask ask) { }

    void running(boolean running, String status);

    void runFolder(Path dir, boolean isolated);
}
