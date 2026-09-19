import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/**
 * Agents asking each other for help (NATIVE.md, Connections and asking for help). Two bubbles whose connection is
 * <em>Hierarchy + communication</em> or <em>Communication</em> may ask each other's agents while they work: an agent in a
 * work or chat turn runs a small shell script Pointbridge writes for it ({@link #script}), which drops a request folder
 * into a private channel in /tmp and waits for the answer file. The desk picks requests up, checks who may ask whom
 * against the canvas as it is now ({@link RunnerHost#live}), and has the asked agent answer in a separate read-only turn
 * (purpose CONSULT) that runs next to whatever that agent is doing. While the asker waits it lends its process slots,
 * and takes them back first when it goes on ({@link TeamRunner.Gate.Lease}).
 *
 * <p>Why files in /tmp: it is writable from Codex's workspace-write sandbox (whose network policy breaks loopback HTTP and
 * Unix sockets), needs no MCP, and never touches Pointbridge's data folder or API.
 */
final class HelpDesk {
    static int PER_TURN = 6, OPEN_PER_TURN = 2, PER_JOB = 20, MAX_CONSULTS = 2;
    /**
     * Questions a turn may put to the user, counted apart from the ones it puts to teammates. One: a person answers one
     * question at a time, and a single open question per chat is what both the desktop card and the composer can show
     * without ambiguity about which one an answer belongs to.
     */
    static int USER_PER_TURN = 1;
    static long pendingMillis = 85_000, consultMillis = 10 * 60_000;
    /** How long a question waits for the user. Long: they may be away from the PC, and the phone is the point. */
    static long userAskMillis = 30 * 60_000;
    static final int QUESTION_MAX = 4000, ANSWER_MAX = 4000;
    /** The reserved target that means the person at the keyboard (or on the phone), not a teammate. */
    static final String USER = "you";
    /** Bounds on what an agent may offer: enough to choose from, few enough to read on a phone. */
    static final int OPTIONS_MIN = 2, OPTIONS_MAX = 6, OPTION_MAX = 60, HEADER_MAX = 24;
    /** What an unanswered question tells the agent. Built from {@link #userAskMillis}, so it can't drift from the deadline. */
    static String noAnswer() {
        return "No answer from the user in " + Math.max(1, userAskMillis / 60_000) + " minutes — use your best judgement and say what you assumed.";
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    /** The channel folder for this launch (tests may point it elsewhere before anything runs). */
    private static volatile Path root = Path.of(System.getProperty("java.io.tmpdir", "/tmp"),
            "pointbridge-ask-" + safeUser() + "-" + String.format("%08x", RANDOM.nextInt()));
    /**
     * Each agent's folder inside the channel: its id plus a random suffix, kept for the whole launch. Every CLI runs as the
     * same user, so the 0700 folders keep other users out but not each other: an agent that could guess another's folder
     * could ask in its name, spend its budget and reach bubbles its own isn't connected to. The suffix makes the path a
     * secret only the agent Pointbridge tells (in its prompt, and its shell allow rule) can name.
     */
    private static final Map<String, String> folders = new ConcurrentHashMap<>();
    private static final String ROOT_PREFIX = "pointbridge-ask-" + safeUser() + "-";

    enum State { WAITING, ANSWERING, ANSWERED, FAILED, STOPPED }

    /** A reply for the asking script: its exit code and text. */
    record Reply(int code, String text) {}

    /** What the script asked: op is ask, list or wait; {@code pid} is the script's process (0 when unknown). */
    record Request(String op, String to, String question, Integer number, long pid, String options, String header) {
        Request(String op, String to, String question, Integer number, long pid) { this(op, to, question, number, pid, null, null); }

        /** The question is for the user, not for a teammate. */
        boolean forUser() { return to != null && to.strip().equalsIgnoreCase(USER); }
    }

    /** A shell step recognised as the ask tool, for the process view. */
    record Label(String title, String doing) {}

    /** A work or chat turn that can ask: its job, agent, process, chat, slots and cancel, and what it asked so far. */
    static final class Askable {
        final TeamRunner.Job job;
        final Team.Agent agent;
        final String process, threadKey;
        final TeamRunner.Gate.Lease lease;
        final AgentBackend.Cancel cancel;
        int asked, askedUser;
        final List<Question> questions = new ArrayList<>();
        volatile boolean closed;

        Askable(TeamRunner.Job job, Team.Agent agent, String process, String threadKey, TeamRunner.Gate.Lease lease, AgentBackend.Cancel cancel) {
            this.job = job;
            this.agent = agent;
            this.process = process;
            this.threadKey = threadKey;
            this.lease = lease;
            this.cancel = cancel;
        }

        long open() { return questions.stream().filter(q -> !q.ended()).count(); }
    }

    /** One question: who asked whom (and who answers: another member after a usage-limit hand-off), and how it went. */
    static final class Question {
        final int number;
        final Askable asker;
        final Team.Agent to;
        final RunnerHost.Bubble fromBubble, toBubble;
        final String text, normal;
        final long startedAt = System.currentTimeMillis();
        final AgentBackend.Cancel cancel = new AgentBackend.Cancel();
        final CountDownLatch done = new CountDownLatch(1);
        volatile Team.Agent by;
        volatile State state = State.WAITING;
        volatile String answer, why, process;
        volatile boolean byUser, handedOff, inLane;
        volatile long answeringSince, endedAt;
        /** "agent" (a teammate answers) or "question" (the user does); the rest are only set for the user's. */
        volatile String kind = "agent", header;
        volatile List<String> options = List.of();
        volatile boolean multi;
        volatile long deadlineAt;
        /** How many asks are parked on this question right now: an answer that arrives with none is announced instead. */
        final java.util.concurrent.atomic.AtomicInteger waiting = new java.util.concurrent.atomic.AtomicInteger();

        boolean forUser() { return !"agent".equals(kind); }

        Question(int number, Askable asker, Team.Agent to, RunnerHost.Bubble fromBubble, RunnerHost.Bubble toBubble, String text) {
            this.number = number;
            this.asker = asker;
            this.to = to;
            this.by = to;
            this.fromBubble = fromBubble;
            this.toBubble = toBubble;
            this.text = text;
            this.normal = normalise(text);
        }

        boolean ended() { return state == State.ANSWERED || state == State.FAILED || state == State.STOPPED; }
    }

    private final RunnerHost host;
    private final AgentBackend backend;
    private final TeamRunner.Gate gate;
    /** Each agent's latest work reply (context for its consults). */
    private final java.util.function.Function<String, String> lastReply;
    private final Map<String, Askable> askables = new ConcurrentHashMap<>();
    private final Map<Integer, Question> questions = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger NUMBERS = new AtomicInteger();
    private final Object poke = new Object();
    private volatile Thread poller;
    private volatile boolean closed;
    private long sweptAt;

    HelpDesk(RunnerHost host, AgentBackend backend, TeamRunner.Gate gate, java.util.function.Function<String, String> lastReply) {
        this.host = host;
        this.backend = backend;
        this.gate = gate;
        this.lastReply = lastReply;
    }

    // ── Channel and script ────────────────────────────────────────────────

    private static String safeUser() {
        String user = System.getProperty("user.name", "user").replaceAll("[^A-Za-z0-9_-]", "");
        return user.isEmpty() ? "user" : user;
    }

    static Path root() { return root; }

    /** Points the channel somewhere else (tests). */
    static void root(Path dir) { root = dir; }

    /** The channel, created (0700, with this process's pid) on first use. */
    static Path channel() throws IOException {
        Path dir = root;
        if (!Files.isDirectory(dir)) {
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            Files.writeString(dir.resolve("pid"), Long.toString(ProcessHandle.current().pid()));
        }
        return dir;
    }

    /** Deletes channels earlier launches left behind (their pid is no longer running). */
    static void cleanStale() {
        Path parent = root.getParent();
        if (parent == null || !Files.isDirectory(parent)) return;
        try (var list = Files.list(parent)) {
            for (Path dir : list.filter(p -> p.getFileName().toString().startsWith(ROOT_PREFIX) && !p.equals(root)).toList()) {
                try {
                    long pid = Long.parseLong(Files.readString(dir.resolve("pid")).strip());
                    if (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)) continue;
                    Attachments.deleteTree(dir);
                } catch (IOException | RuntimeException ignored) {
                    // not ours, or unreadable: leave it
                }
            }
        } catch (IOException ignored) {
            // no listing: nothing to clean
        }
    }

    /** An agent's folder name inside the channel: its id and a random suffix, the same one for the whole launch. */
    private static String folder(String agentId) {
        return folders.computeIfAbsent(agentId, id -> id + "-" + String.format("%08x", RANDOM.nextInt()));
    }

    /** Where an agent's ask script lives (stable for the whole launch, so its CLI's command line doesn't change). */
    static Path scriptPath(String agentId) { return root.resolve(folder(agentId)).resolve("ask"); }

    /** Writes (when missing or different) and returns the agent's ask script. */
    static Path script(Team.Agent a) throws IOException {
        if (!a.id().matches("[A-Za-z0-9-]+")) throw new IOException("agent id can't name a channel folder: " + a.id());
        Path dir = channel().resolve(folder(a.id()));
        Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path file = dir.resolve("ask");
        String text = scriptText(a.name(), dir);
        if (!Files.isRegularFile(file) || !Files.readString(file).equals(text)) {
            Path temp = dir.resolve("ask.tmp");
            Files.writeString(temp, text);
            Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rwx------"));
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        return file;
    }

    private static String quote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    static String scriptText(String name, Path channel) {
        return """
                #!/bin/sh
                # Pointbridge: ask a teammate in a connected bubble for help. Written for NAME; Pointbridge rewrites it.
                CH=CHANNEL
                usage() { echo "usage: $0 <teammate|you> \\"<question>\\" [--options \\"A|B|C\\"] [--header \\"short label\\"]   |   $0 <teammate|you> - <<'EOF' … EOF   |   $0 --list   |   $0 --wait <number>" >&2; exit 64; }
                [ -d "$CH" ] || { echo "pointbridge-ask: Pointbridge isn't running (no channel $CH)." >&2; exit 69; }
                id="$(date +%s)-$$-$(od -An -N4 -tx1 /dev/urandom 2>/dev/null | tr -d ' \\n')"
                # A teammate answers in a minute or two; the person may be away from the PC, so their questions wait longer.
                # Both numbers come from Pointbridge, so the script never gives up while the desk is still waiting.
                wait_max=TEAMWAIT
                tmp="$CH/req.$id.tmp"
                case "$1" in ""|-h|--help) usage ;; esac
                mkdir "$tmp" 2>/dev/null || { echo "pointbridge-ask: can't write to $CH (a read-only sandbox?)" >&2; exit 73; }
                printf %s "$$" > "$tmp/pid"
                case "$1" in
                  --list) printf list > "$tmp/op" ;;
                  --wait) [ -n "$2" ] || { rm -rf "$tmp"; usage; }; printf wait > "$tmp/op"; printf %s "$2" > "$tmp/number"; wait_max=USERWAIT ;;
                  -*) rm -rf "$tmp"; usage ;;
                  *) printf ask > "$tmp/op"; printf %s "$1" > "$tmp/to"
                     case "$1" in [yY][oO][uU]) wait_max=USERWAIT ;; esac
                     shift; q=""; from_stdin=0
                     while [ $# -gt 0 ]; do
                       case "$1" in
                         --options) [ $# -ge 2 ] || { rm -rf "$tmp"; usage; }; printf %s "$2" > "$tmp/options"; shift 2 ;;
                         --header) [ $# -ge 2 ] || { rm -rf "$tmp"; usage; }; printf %s "$2" > "$tmp/header"; shift 2 ;;
                         -) from_stdin=1; shift ;;
                         *) q="${q:+$q }$1"; shift ;;
                       esac
                     done
                     if [ $from_stdin -eq 1 ]; then cat > "$tmp/question"
                     elif [ -n "$q" ]; then printf %s "$q" > "$tmp/question"
                     else rm -rf "$tmp"; usage; fi ;;
                esac
                mv "$tmp" "$CH/req.$id" || exit 73
                i=0
                while [ $i -lt "$wait_max" ]; do
                  if [ -f "$CH/ans.$id" ]; then code=$(head -n 1 "$CH/ans.$id"); tail -n +2 "$CH/ans.$id"; rm -f "$CH/ans.$id"; exit "${code:-0}"; fi
                  sleep 0.5; i=$((i+1))
                done
                n=$(cat "$CH/ack.$id" 2>/dev/null)
                echo "Nobody answered${n:+ #$n} yet. ${n:+Run: $0 --wait $n to keep waiting, or }carry on and say what you assumed."
                exit 75
                """.replace("NAME", name.replaceAll("[\\r\\n]", " ")).replace("CHANNEL", quote(channel.toString()))
                .replace("TEAMWAIT", String.valueOf(Math.max(4, pendingMillis / 500 + 30)))
                .replace("USERWAIT", String.valueOf(Math.max(4, userAskMillis / 500 + 30)));
    }

    /** The permission rule pre-approving an agent's ask script for CLIs with an allow list (Claude Code, Qwen Code); null otherwise. */
    static String allowRule(String provider, String agentId) {
        if (!"claude".equals(provider) && !"qwen".equals(provider)) return null;
        String path = scriptPath(agentId).toAbsolutePath().normalize().toString();
        return path.matches("[A-Za-z0-9_@%+=:./-]+") ? "Bash(" + path + " *)" : null;
    }

    /** A shell command that runs an ask script, relabelled for the process view; null for any other command. */
    static Label stepFor(String command) {
        if (command == null) return null;
        int at = command.indexOf("/pointbridge-ask-");
        if (at < 0) return null;
        int ask = command.indexOf("/ask", at + 17);
        if (ask < 0 || (ask + 4 < command.length() && !Character.isWhitespace(command.charAt(ask + 4)) && command.charAt(ask + 4) != '\'' && command.charAt(ask + 4) != '"')) return null;
        int end = ask + 4;
        if (end < command.length() && (command.charAt(end) == '\'' || command.charAt(end) == '"')) end++; // the quoted path's closing quote
        String firstLine = command.substring(end).split("\\R", 2)[0].strip();
        List<String> args;
        try {
            args = CliAgent.splitArgs(firstLine.replaceAll("<<-?\\s*'?\"?EOF'?\"?.*$", ""));
        } catch (IllegalArgumentException e) {
            args = List.of(firstLine.split("\\s+"));
        }
        if (args.isEmpty()) return new Label("Asked for help", "Asking for help");
        if (args.getFirst().equals("--list")) return new Label("Listed who you can ask", "Listing who can help");
        if (args.getFirst().equals("--wait")) {
            String n = args.size() > 1 ? args.get(1) : "?";
            return new Label("Waited for #" + n, "Waiting for #" + n);
        }
        String to = args.getFirst();
        String question = args.size() > 1 && args.get(1).equals("-") ? "(question on stdin)" : String.join(" ", args.subList(1, args.size()));
        return new Label("Asked " + to + ": " + RunnerPrompts.headline(question, 120), "Asking " + to);
    }

    // ── Who may ask whom ──────────────────────────────────────────────────

    /** Everyone {@code agentId} may ask: the members of bubbles talking with its own, leads first, in connection order. */
    static List<Team.Agent> partners(RunnerHost.Snapshot live, String agentId) {
        List<Team.Agent> out = new ArrayList<>();
        if (live == null) return out;
        RunnerHost.Bubble home = live.groupOf(agentId);
        if (home == null) return out;
        for (RunnerHost.Bubble b : live.talkPartners(home))
            for (Team.Agent a : live.members(b)) if (!a.id().equals(agentId) && !out.contains(a)) out.add(a);
        return out;
    }

    /** The fingerprint of what an agent was told it may ask (changes when its partners do). */
    static String fingerprint(RunnerHost.Snapshot live, Team.Agent self) {
        List<String> ids = new ArrayList<>();
        for (Team.Agent a : partners(live, self.id())) ids.add(a.id());
        if (ids.isEmpty()) return "";
        Collections.sort(ids);
        return scriptPath(self.id()) + "|" + String.join(",", ids);
    }

    static String normalise(String question) { return question == null ? "" : question.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip(); }

    // ── Turns that can ask ────────────────────────────────────────────────

    /** Registers a work or chat turn that can ask; the returned close stops its open questions ("the asking turn ended"). */
    Runnable open(Askable a) {
        askables.put(a.agent.id(), a);
        synchronized (poke) { poke.notifyAll(); }
        startPoller();
        return () -> {
            a.closed = true;
            askables.remove(a.agent.id(), a);
            List<Question> open;
            synchronized (this) { open = a.questions.stream().filter(q -> !q.ended()).toList(); }
            for (Question q : open) stop(q, "the asking turn ended", false);
        };
    }

    /** Whether an agent is answering a question (or has one waiting for it): it counts as busy. */
    boolean answering(String agentId) {
        for (Question q : questions.values()) if (!q.ended() && q.by != null && q.by.id().equals(agentId)) return true;
        return false;
    }

    /** Open questions, oldest first, as the workspace shows them. */
    List<RunnerHost.Ask> open() {
        List<Question> list = new ArrayList<>(questions.values());
        list.removeIf(Question::ended);
        list.sort(Comparator.comparingInt(q -> q.number));
        List<RunnerHost.Ask> out = new ArrayList<>();
        for (Question q : list) out.add(ask(q));
        return out;
    }

    /** Stops an open question (by the user, or with {@code why}); false when it isn't open. */
    boolean stop(int number, String why) {
        Question q = questions.get(number);
        if (q == null || q.ended()) return false;
        stop(q, why, why == null);
        return true;
    }

    private void stop(Question q, String why, boolean byUser) {
        if (q.ended()) return;
        q.why = why;
        q.byUser = byUser;
        // Nobody is running a turn for a user's question: stopping it means "nobody answered", delivered now.
        if (q.forUser()) { noAnswer(q); return; }
        q.cancel.cancel();
    }

    /** Stops the consults an agent is answering (its turn was stopped or interrupted: consults are throwaway). */
    void stopConsults(String helperId) {
        for (Question q : List.copyOf(questions.values())) if (!q.ended() && q.by != null && q.by.id().equals(helperId)) stop(q, null, true);
    }

    /** Stops the questions a job's turns asked (the job was stopped or interrupted). */
    void stopJob(TeamRunner.Job job) {
        for (Question q : List.copyOf(questions.values())) if (!q.ended() && q.asker.job == job) stop(q, null, true);
    }

    /** Quitting: stops everything and deletes the channel. */
    void close() {
        closed = true;
        for (Question q : List.copyOf(questions.values())) if (!q.ended()) stop(q, "Pointbridge is quitting", false);
        synchronized (poke) { poke.notifyAll(); }
        try {
            if (Files.isDirectory(root)) Attachments.deleteTree(root);
        } catch (RuntimeException ignored) {
            // best effort
        }
    }

    // ── Requests ──────────────────────────────────────────────────────────

    Reply handle(String agentId, Request r) { return handle(agentId, r, null); }

    /**
     * Answers one request from an agent's script: blocking while a question waits for its answer (at most
     * {@link #pendingMillis}), or null when nothing should be written (the asker's turn is being stopped, or its script is
     * gone). {@code ack} gets the question's number as soon as it has one.
     */
    Reply handle(String agentId, Request r, IntConsumer ack) {
        return switch (r.op() == null ? "" : r.op()) {
            case "list" -> list(agentId);
            case "wait" -> waitFor(agentId, r, ack);
            case "ask" -> ask(agentId, r, ack);
            default -> new Reply(64, "Unknown request.");
        };
    }

    private RunnerHost.Snapshot live(Askable a) {
        RunnerHost.Snapshot live = host.live();
        return live != null ? live : a != null ? a.job.team : host.snapshot();
    }

    private static String homeName(RunnerHost.Snapshot live, String agentId) {
        RunnerHost.Bubble home = live.groupOf(agentId);
        return home == null ? "your bubble" : home.name();
    }

    private String noPartners(RunnerHost.Snapshot live, String agentId) {
        return "“" + homeName(live, agentId) + "” has no communication connections, so there's nobody to ask.";
    }

    private static String names(List<Team.Agent> agents) {
        List<String> names = new ArrayList<>();
        for (Team.Agent a : agents) names.add(a.name());
        return String.join(", ", names);
    }

    private Reply list(String agentId) {
        Askable a = askables.get(agentId);
        RunnerHost.Snapshot live = live(a);
        List<Team.Agent> partners = partners(live, agentId);
        if (partners.isEmpty()) return new Reply(2, noPartners(live, agentId));
        StringBuilder b = new StringBuilder("You can ask (connected bubbles):\n");
        for (Team.Agent p : partners) {
            RunnerHost.Bubble home = live.groupOf(p.id());
            String status = answering(p.id()) ? "answering another question" : gate.busy(p.id()) ? "busy with a job (still answers)" : "free";
            b.append("- ").append(p.name()).append(" [agent:").append(p.id()).append("] — in “").append(home == null ? "?" : home.name()).append("” · ")
                    .append(RunnerPrompts.provider(p)).append(" · ").append(RunnerPrompts.oneLine(p.role(), 120)).append(" · ").append(status).append('\n');
        }
        b.append("Ask with: ").append(scriptPath(agentId)).append(" <name> \"<question>\"");
        return new Reply(0, b.toString());
    }

    /** The agent a name means: an exact name (any case), agent:id, a bubble's name or bubble:id (its lead). */
    private static List<Team.Agent> resolve(RunnerHost.Snapshot live, String raw) {
        String s = raw == null ? "" : raw.strip().replaceAll("^[\"'“‘\\[(<]+|[\"'”’\\])>]+$", "").strip();
        List<Team.Agent> out = new ArrayList<>();
        if (s.isEmpty()) return out;
        for (Team.Agent a : live.agents()) if (a.name().equalsIgnoreCase(s)) out.add(a);
        if (!out.isEmpty()) return out;
        if (s.regionMatches(true, 0, "agent:", 0, 6)) {
            Team.Agent a = live.agent(s.substring(6).strip());
            if (a != null) out.add(a);
            return out;
        }
        String bubbleId = s.regionMatches(true, 0, "bubble:", 0, 7) ? s.substring(7).strip() : null;
        for (RunnerHost.Bubble b : live.bubbles()) {
            if (bubbleId != null ? b.id().equals(bubbleId) : b.name().equalsIgnoreCase(s)) {
                Team.Agent lead = b.lead() == null ? null : live.agent(b.lead());
                if (lead != null && !out.contains(lead)) out.add(lead);
            }
        }
        return out;
    }

    private Reply ask(String agentId, Request r, IntConsumer ack) {
        Askable a = askables.get(agentId);
        if (a == null || a.closed) return new Reply(2, "You aren't in a Pointbridge work or chat turn right now, so you can't ask anyone.");
        String text = r.question() == null ? "" : r.question().strip();
        if (text.isEmpty()) return new Reply(2, "The question is empty.");
        if (text.length() > QUESTION_MAX) return new Reply(2, "The question is too long (" + text.length() + " characters, max " + QUESTION_MAX + "). Shorten it or name the files to read.");
        // A question for the person, not a teammate: no connection to check and no bubble to be in.
        if (r.forUser()) return askUser(a, r, text, ack);
        RunnerHost.Snapshot live = live(a);
        List<Team.Agent> partners = partners(live, agentId);
        List<Team.Agent> matches = resolve(live, r.to());
        String to = r.to() == null ? "" : r.to().strip();
        if (matches.isEmpty()) return new Reply(2, partners.isEmpty() ? noPartners(live, agentId) : "Nobody called “" + to + "” can be asked. You can ask: " + names(partners) + ".");
        if (matches.size() == 1 && matches.getFirst().id().equals(agentId)) return new Reply(2, "That's you.");
        List<Team.Agent> allowed = matches.stream().filter(partners::contains).toList();
        if (allowed.isEmpty()) {
            Team.Agent other = matches.stream().filter(m -> !m.id().equals(agentId)).findFirst().orElse(matches.getFirst());
            if (other.id().equals(agentId)) return new Reply(2, "That's you.");
            if (partners.isEmpty()) return new Reply(2, noPartners(live, agentId));
            return new Reply(2, other.name() + " (in “" + homeName(live, other.id()) + "”) isn't connected to “" + homeName(live, agentId) + "” for communication. You can ask: " + names(partners) + ".");
        }
        if (allowed.size() > 1) {
            List<String> which = new ArrayList<>();
            for (Team.Agent m : allowed) which.add(m.name() + " [agent:" + m.id() + "]");
            return new Reply(2, "Several teammates are called “" + to + "”: " + String.join(", ", which) + ". Ask by id.");
        }
        Team.Agent helper = allowed.getFirst();
        Question q;
        synchronized (this) {
            if (a.asked >= PER_TURN) return new Reply(2, "You've asked " + PER_TURN + " questions in this turn, the limit. Carry on with what you have.");
            List<Question> waiting = a.questions.stream().filter(x -> !x.ended()).toList();
            if (waiting.size() >= OPEN_PER_TURN) {
                List<String> numbers = new ArrayList<>();
                for (Question x : waiting) numbers.add("#" + x.number);
                return new Reply(2, "You already have " + OPEN_PER_TURN + " questions waiting (" + String.join(", ", numbers) + "). Wait for one with: " + scriptPath(agentId) + " --wait " + waiting.getFirst().number);
            }
            if (a.job.asked.get() >= PER_JOB) return new Reply(2, "This job has used its " + PER_JOB + " questions. Carry on with what you have.");
            String normal = normalise(text);
            for (Question x : a.questions)
                if (x.state == State.ANSWERED && x.to.id().equals(helper.id()) && x.normal.equals(normal)) return new Reply(0, "(asked before) " + answered(x).text());
            RunnerHost.Bubble toBubble = live.groupOf(helper.id());
            Team.Agent by = helper;
            if (a.job.limited.contains(helper.id())) {
                by = TeamRunner.substitute(live, toBubble, helper, a.job.limited);
                if (by == null) return new Reply(2, helper.name() + " is out of quota right now, and nobody else in “" + (toBubble == null ? "its bubble" : toBubble.name()) + "” can answer.");
            }
            a.asked++;
            a.job.asked.incrementAndGet();
            q = new Question(NUMBERS.incrementAndGet(), a, helper, live.groupOf(agentId), toBubble, text);
            q.by = by;
            q.handedOff = by != helper;
            a.questions.add(q);
            questions.put(q.number, q);
        }
        if (ack != null) ack.accept(q.number);
        changed(q);
        host.activity(agentId, "ask", "Asked " + helper.name() + ": " + RunnerPrompts.headline(text, 120), null);
        Question started = q;
        Thread.ofVirtual().name("pointbridge-consult-" + q.number).start(() -> consult(started, live));
        return await(q, r.pid(), pendingMillis);
    }

    /**
     * A question put to the person: it needs no connection and no teammate, it waits far longer than a consult, and when
     * nobody answers it the turn is told to carry on rather than failed — a sleeping user must never cost a job.
     */
    /** What a permission card offers. "Always" holds for the rest of the chat, and is remembered by the runner. */
    static final String ALLOW = "Allow", ALWAYS = "Always in this chat", DENY = "Deny";
    static final String PLAN_GO = "Start building", PLAN_MORE = "Keep planning";
    /** The header a plan's card carries, which is also how the chat knows to show the whole plan rather than four lines. */
    static final String PLAN_HEADER = "Plan ready";

    /**
     * Puts a tool the CLI wants to run (native Claude mode) to the user as a question card, and answers {@code decide} when
     * they choose, or refuses after {@link #userAskMillis} with nobody answering. Nothing blocks: the CLI's reader thread
     * writes the control response from the waiter. False when the agent has no turn that can ask, so the caller refuses.
     */
    boolean permission(String agentId, AgentBackend.Permission p, AgentBackend.Decision decide) {
        Askable a = askables.get(agentId);
        if (a == null || a.closed) return false;
        boolean plan = "ExitPlanMode".equals(p.tool());
        List<String> options = plan ? List.of(PLAN_GO, PLAN_MORE) : List.of(ALLOW, ALWAYS, DENY);
        String detail = p.detail() == null || p.detail().isBlank() ? "" : "\n\n" + RunnerPrompts.clip(p.detail(), plan ? 4000 : 1200);
        String text = (plan ? "The plan is ready." : p.summary() + "?") + detail;
        Question q;
        synchronized (this) {
            q = new Question(NUMBERS.incrementAndGet(), a, null, live(a).groupOf(agentId), null, text);
            q.kind = "question";
            q.header = plan ? PLAN_HEADER : RunnerPrompts.oneLine(p.tool(), HEADER_MAX);
            q.options = options;
            q.deadlineAt = System.currentTimeMillis() + userAskMillis;
            a.questions.add(q);
            questions.put(q.number, q);
        }
        changed(q);
        host.activity(agentId, "ask", (plan ? "Asked you about its plan" : "Asked you to allow " + p.tool()), null);
        Question asked = q;
        Thread.ofVirtual().name("pointbridge-permission-" + q.number).start(() -> {
            try {
                if (!asked.done.await(Math.max(1_000, userAskMillis + 1_500), TimeUnit.MILLISECONDS)) noAnswer(asked);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String answer = asked.answer == null ? "" : asked.answer.strip();
            boolean allow = answer.equals(ALLOW) || answer.equals(ALWAYS) || answer.equals(PLAN_GO);
            boolean always = answer.equals(ALWAYS);
            String reason = allow ? null : answer.equals(PLAN_MORE)
                    ? "The user wants you to keep planning: stay in plan mode and refine it."
                    : answer.isBlank() || answer.equals(noAnswer()) ? "Nobody answered, so this wasn't allowed; carry on without it and say what you skipped."
                    : "The user said no: " + RunnerPrompts.oneLine(answer, 200);
            decide.made(allow, always, reason);
        });
        Thread.ofVirtual().name("pointbridge-permission-timeout-" + q.number).start(() -> {
            try {
                Thread.sleep(Math.max(100, userAskMillis));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            noAnswer(asked);
        });
        return true;
    }

    private Reply askUser(Askable a, Request r, String text, IntConsumer ack) {
        List<String> options = new ArrayList<>();
        String raw = r.options() == null ? "" : r.options().strip();
        if (!raw.isEmpty()) {
            for (String part : raw.split("\\|")) {
                String label = part.strip();
                if (label.isEmpty()) continue;
                if (label.length() > OPTION_MAX) return new Reply(2, "An option is too long (max " + OPTION_MAX + " characters): " + RunnerPrompts.oneLine(label, 80));
                if (!options.contains(label)) options.add(label);
            }
            if (options.size() < OPTIONS_MIN || options.size() > OPTIONS_MAX)
                return new Reply(2, "Offer between " + OPTIONS_MIN + " and " + OPTIONS_MAX + " different options separated by |, or leave --options out for a free-text answer.");
        }
        String header = r.header() == null ? null : RunnerPrompts.oneLine(r.header().strip(), HEADER_MAX);
        if (header != null && header.isBlank()) header = null;
        Question q;
        synchronized (this) {
            if (a.askedUser >= USER_PER_TURN) return new Reply(2, USER_PER_TURN == 1
                    ? "You've already asked the user a question in this turn, which is the limit. Decide the rest yourself and say what you assumed."
                    : "You've asked the user " + USER_PER_TURN + " questions in this turn, the limit. Decide the rest yourself and say what you assumed.");
            a.askedUser++;
            q = new Question(NUMBERS.incrementAndGet(), a, null, live(a).groupOf(a.agent.id()), null, text);
            q.kind = "question";
            q.header = header;
            q.options = List.copyOf(options);
            q.deadlineAt = System.currentTimeMillis() + userAskMillis;
            a.questions.add(q);
            questions.put(q.number, q);
        }
        if (ack != null) ack.accept(q.number);
        changed(q);
        host.activity(a.agent.id(), "ask", "Asked you: " + RunnerPrompts.headline(text, 120), null);
        Question asked = q;
        Thread.ofVirtual().name("pointbridge-ask-user-" + q.number).start(() -> {
            try {
                Thread.sleep(Math.max(100, userAskMillis));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            noAnswer(asked);
        });
        // A little longer than the deadline, so the script hears "carry on" rather than "still waiting".
        return await(q, r.pid(), userAskMillis + 1_500);
    }

    /** Nobody answered in time (or the question was stopped): the turn carries on, told so plainly. */
    private void noAnswer(Question q) {
        synchronized (this) {
            if (q.ended() || !q.forUser()) return;
            q.answer = noAnswer();
            q.endedAt = System.currentTimeMillis();
            q.state = State.ANSWERED;
            questions.remove(q.number, q);
        }
        q.done.countDown();
        changed(q);
    }

    /**
     * The user's answer to an open question: the chosen labels, or free text when none were offered. Returns null when it
     * was taken, else why it wasn't.
     */
    synchronized String answer(int number, List<String> labels, String free) {
        Question q = questions.get(number);
        if (q == null || q.ended() || !q.forUser()) return "There's no open question #" + number + ".";
        String answer;
        if (!q.options.isEmpty()) {
            List<String> chosen = new ArrayList<>();
            for (String label : labels == null ? List.<String>of() : labels) {
                String match = q.options.stream().filter(o -> o.equalsIgnoreCase(label.strip())).findFirst().orElse(null);
                if (match == null) return "“" + RunnerPrompts.oneLine(label, 60) + "” isn't one of the options: " + String.join(", ", q.options) + ".";
                if (!chosen.contains(match)) chosen.add(match);
            }
            if (chosen.isEmpty()) return "Choose one of: " + String.join(", ", q.options) + ".";
            if (chosen.size() > 1 && !q.multi) return "That question takes one answer.";
            answer = String.join(", ", chosen);
        } else {
            answer = free == null ? "" : free.strip();
            if (answer.isEmpty()) return "The answer is empty.";
            if (answer.length() > ANSWER_MAX) answer = answer.substring(0, ANSWER_MAX);
        }
        boolean late = q.waiting.get() == 0;
        q.answer = answer;
        q.byUser = true;
        q.endedAt = System.currentTimeMillis();
        q.state = State.ANSWERED;
        q.done.countDown();
        questions.remove(q.number, q);
        changed(q);
        host.activity(q.asker.agent.id(), "ask", "You answered #" + q.number + ": " + RunnerPrompts.headline(answer, 100), null);
        // Nothing was parked on the question any more — its turn had already moved on — so the answer would otherwise
        // vanish while the desktop said it landed. Say plainly where it went.
        if (late) host.message(q.asker.threadKey, "system", "You answered #" + q.number + " after "
                + q.asker.agent.name() + " had moved on, so it didn't hear it: " + RunnerPrompts.oneLine(answer, 300),
                Conversations.Kind.SYSTEM);
        return null;
    }

    private Reply waitFor(String agentId, Request r, IntConsumer ack) {
        Askable a = askables.get(agentId);
        Question q = null;
        // The turn's own questions, answered ones included: --wait picks up an answer that came meanwhile.
        if (a != null && r.number() != null) synchronized (this) { for (Question x : a.questions) if (x.number == r.number()) q = x; }
        if (q == null) return new Reply(2, "There's no question #" + (r.number() == null ? "?" : r.number()) + " waiting for you.");
        if (ack != null) ack.accept(q.number);
        if (q.ended()) return reply(q);
        return await(q, r.pid(), q.forUser() ? userAskMillis : pendingMillis);
    }

    /** Waits for a question with the asker's process slots lent; see the class comment. */
    private Reply await(Question q, long pid, long waitMillis) {
        Askable a = q.asker;
        // The script's pid, when it really is the script: in a sandbox with its own pid namespace (Codex) the number it
        // wrote names some other host process, which started long before the request.
        ProcessHandle script = pid <= 0 ? null : ProcessHandle.of(pid)
                .filter(h -> h.info().startInstant().map(t -> t.isAfter(java.time.Instant.now().minusSeconds(120))).orElse(false)).orElse(null);
        boolean gone = false;
        q.waiting.incrementAndGet();
        a.lease.lend();
        long until = System.currentTimeMillis() + waitMillis;
        try {
            while (!q.done.await(100, TimeUnit.MILLISECONDS)) {
                if (System.currentTimeMillis() > until || a.closed) break;
                if (script != null && !script.isAlive()) { gone = true; break; }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            q.waiting.decrementAndGet();
        }
        try {
            a.lease.reclaim(a.cancel);
        } catch (AgentBackend.Stopped e) {
            return null; // the asker's turn is being stopped
        }
        // A dead script means its CLI gave up on the call: the answer stays for --wait.
        if (gone || a.cancel.cancelled()) return null;
        return reply(q);
    }

    private Reply reply(Question q) {
        // A question put to the user never fails a turn: whatever happened to it, the agent is told to carry on.
        if (q.forUser() && q.state != State.WAITING) return new Reply(0, q.answer == null ? noAnswer() : userAnswer(q));
        if (q.forUser()) return new Reply(3, "#" + q.number + " is still with you. Run: " + scriptPath(q.asker.agent.id()) + " --wait " + q.number
                + " to keep waiting, or carry on and say what you assumed.");
        return switch (q.state) {
            case ANSWERED -> answered(q);
            case FAILED -> new Reply(2, q.by.name() + " couldn't answer #" + q.number + ": " + q.why);
            case STOPPED -> new Reply(2, q.byUser ? "#" + q.number + " was stopped by you." : "#" + q.number + " was stopped: " + q.why);
            default -> {
                String where = q.state == State.ANSWERING ? "answering for " + AgentProcess.duration((System.currentTimeMillis() - q.answeringSince) / 1000)
                        : q.inLane ? "waiting for a free " + Providers.label(q.by.provider()) + " slot" : "queued behind another question to " + q.by.name();
                yield new Reply(3, "#" + q.number + " is still with " + q.by.name() + " (" + where + "). Run: " + scriptPath(q.asker.agent.id()) + " --wait " + q.number
                        + " to keep waiting, or carry on and check later.");
            }
        };
    }

    private String userAnswer(Question q) {
        if (q.answer != null && q.answer.startsWith("No answer from the user in ")) return q.answer;
        return "The user answered #" + q.number + ", after " + AgentProcess.duration(Math.max(0, (q.endedAt - q.startedAt) / 1000)) + ":\n" + q.answer;
    }

    private Reply answered(Question q) {
        String answer = q.answer == null ? "" : q.answer.strip();
        if (answer.length() > ANSWER_MAX) answer = answer.substring(0, ANSWER_MAX) + "\n… (cut; the full answer is in " + q.by.name() + "'s chat)";
        String bubble = q.toBubble == null ? "" : " (" + q.toBubble.name() + ")";
        String head = q.handedOff ? "Answer from " + q.by.name() + bubble + ", answering for " + q.to.name() + ", who is out of quota, to #" + q.number
                : "Answer from " + q.by.name() + bubble + " to #" + q.number;
        return new Reply(0, head + ", after " + AgentProcess.duration(Math.max(0, (q.endedAt - q.startedAt) / 1000)) + ":\n" + answer);
    }

    // ── The consult ───────────────────────────────────────────────────────

    private RunnerHost.Ask ask(Question q) {
        String state = q.state.name().toLowerCase(Locale.ROOT);
        List<RunnerHost.Ask.Option> options = new ArrayList<>();
        for (String label : q.options) options.add(new RunnerHost.Ask.Option(label, null));
        String from = q.asker.agent.id(), fromBubble = q.fromBubble == null ? "" : q.fromBubble.id();
        if (q.forUser())
            return new RunnerHost.Ask(q.number, from, fromBubble, USER, null, null, q.text, state, q.startedAt, q.endedAt, null,
                    q.kind, q.header, options, q.multi, null, q.deadlineAt, q.answer);
        return new RunnerHost.Ask(q.number, from, fromBubble, q.to.id(), q.toBubble == null ? "" : q.toBubble.id(),
                q.by.id(), q.text, state, q.startedAt, q.endedAt, q.state == State.ANSWERING ? q.process : null);
    }

    private void changed(Question q) { host.askChanged(ask(q)); }

    /** Runs the question's consult: in its lane, as a read-only turn of the asked agent (or a teammate when it is out of quota). */
    private void consult(Question q, RunnerHost.Snapshot live) {
        Askable a = q.asker;
        boolean[] timedOut = {false};
        Thread timer = Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(consultMillis);
                timedOut[0] = true;
                stop(q, q.by.name() + " took longer than " + (consultMillis >= 60_000 ? consultMillis / 60_000 + " minutes" : consultMillis / 1000 + " seconds"), false);
            } catch (InterruptedException ignored) {
                // it ended first
            }
        });
        State state = State.FAILED;
        String why = null, answer = null;
        try {
            while (true) {
                Team.Agent by = q.by;
                Runnable leave;
                try {
                    leave = gate.consult(by, q.cancel, () -> q.inLane = true);
                } catch (AgentBackend.Stopped e) {
                    state = State.STOPPED;
                    break;
                }
                String process = null;
                AgentBackend.Turn turn = null;
                try {
                    if (q.cancel.cancelled()) throw new AgentBackend.Stopped();
                    process = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                    q.process = process;
                    q.answeringSince = System.currentTimeMillis();
                    q.state = State.ANSWERING;
                    host.processStart(process, Conversations.agentKey(by.id()), by.id(), "consult", "Answering " + a.agent.name() + "'s question");
                    changed(q);
                    host.activity(by.id(), "ask", "Answering " + a.agent.name() + ": " + RunnerPrompts.headline(q.text, 100), null);
                    host.processStep(process, "ask", "Answering " + a.agent.name() + ": " + RunnerPrompts.headline(q.text, 100), null, q.text, null);
                    if (gate.holder(by.id()) == null) host.state(by.id(), "Answering", "Answering " + a.agent.name() + "'s question");
                    Path dir = a.job.dir == null ? a.job.team.project() : a.job.dir;
                    RunnerPrompts.Context context = new RunnerPrompts.Context(live, dir, a.job.isolated, a.job.request);
                    String prompt = RunnerPrompts.consult(context, live, by, a.agent, a.job.request, lastReply.apply(by.id()), q.text);
                    turn = TeamRunner.budgeted(new AgentBackend.Turn(by, AgentBackend.Purpose.CONSULT, RunnerPrompts.system(by), prompt, dir, false,
                            TeamRunner.readDir(a.job), List.of(), null), host.budget());
                    String reply = backend.run(turn, listener(by, process), q.cancel);
                    if (reply == null || reply.isBlank()) { why = "returned an empty reply"; state = State.FAILED; }
                    else { answer = reply.strip(); state = State.ANSWERED; }
                    end(process, state);
                } catch (AgentBackend.LimitReached e) {
                    a.job.limited.add(by.id());
                    RunnerHost.Bubble bubble = q.toBubble;
                    Team.Agent next = TeamRunner.substitute(live, bubble, by, a.job.limited);
                    end(process, next == null ? State.FAILED : null);
                    leave.run();
                    if (next == null) {
                        why = by.name() + " is out of quota and nobody else in “" + (bubble == null ? "its bubble" : bubble.name()) + "” could answer.";
                        state = State.FAILED;
                        break;
                    }
                    q.by = next;
                    q.handedOff = true;
                    q.state = State.WAITING;
                    q.inLane = false;
                    changed(q);
                    continue;
                } catch (AgentBackend.Stopped | AgentBackend.Interrupted e) {
                    state = State.STOPPED;
                    end(process, state);
                } catch (Exception e) {
                    if (q.cancel.cancelled()) {
                        state = State.STOPPED;
                    } else {
                        state = State.FAILED;
                        why = CliAgent.clip(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 300);
                    }
                    end(process, state);
                } finally {
                    leave.run(); // before the question ends, so the asker's reclaim can have the slots
                }
                break;
            }
        } finally {
            timer.interrupt();
        }
        if (state == State.STOPPED && q.why != null && timedOut[0]) why = q.why;
        finish(q, state, answer, why);
    }

    private void end(String process, State state) {
        if (process == null) return;
        host.processEnd(process, state == null ? AgentProcess.Status.HANDED_OFF : switch (state) {
            case ANSWERED -> AgentProcess.Status.DONE;
            case STOPPED -> AgentProcess.Status.STOPPED;
            default -> AgentProcess.Status.FAILED;
        });
    }

    private void finish(Question q, State state, String answer, String why) {
        Askable a = q.asker;
        Team.Agent by = q.by;
        synchronized (this) {
            q.answer = answer;
            if (state == State.STOPPED) { if (q.why == null && !q.byUser) q.byUser = true; }
            else q.why = why;
            q.endedAt = System.currentTimeMillis();
            q.state = state;
        }
        String headline = RunnerPrompts.headline(q.text, 80);
        String note = switch (state) {
            case ANSWERED -> "Answered " + a.agent.name() + "'s question #" + q.number + " (" + AgentProcess.duration((q.endedAt - q.startedAt) / 1000) + "): “" + headline + "”";
            case FAILED -> "Couldn't answer " + a.agent.name() + "'s question #" + q.number + ": " + why;
            default -> "Stopped answering " + a.agent.name() + "'s question #" + q.number + (q.byUser || q.why == null ? "" : ": " + q.why);
        };
        // The consult hangs under its note in the answering agent's chat; system notes never reach transcripts.
        if (q.process != null) host.message(Conversations.agentKey(by.id()), "system", note, Conversations.Kind.SYSTEM, List.of(), List.of(q.process));
        if (state == State.ANSWERED) a.job.answered.incrementAndGet();
        host.activity(a.agent.id(), "ask", switch (state) {
            case ANSWERED -> by.name() + " answered #" + q.number;
            case FAILED -> "#" + q.number + " failed";
            default -> "#" + q.number + " stopped";
        }, null);
        if (gate.holder(by.id()) == null && !answering(by.id())) host.state(by.id(), null, null);
        changed(q);
        q.done.countDown();
        questions.remove(q.number, q);
        // Kept on the asker for duplicate answers and --wait until its turn ends.
    }

    /** A consult's listener: its steps and output go to the answering agent's Live rows and the consult's process; its session is never kept. */
    private AgentBackend.Listener listener(Team.Agent by, String process) {
        return new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { step(kind, detail, path, null, null); }
            @Override public void step(String kind, String detail, String path, String text, String call) {
                host.activity(by.id(), kind, detail, path);
                host.processStep(process, kind, detail, path, text, call);
            }
            @Override public void result(String call, String output, Integer exit, boolean failed) { host.processResult(process, call, output, exit, failed); }
            @Override public void doing(String text) { if (gate.holder(by.id()) == null) host.state(by.id(), "Answering", text); }
            @Override public void output(String chunk) { host.output(by.id(), chunk); }
        };
    }

    // ── The channel's poller ──────────────────────────────────────────────

    private synchronized void startPoller() {
        if (poller != null && poller.isAlive()) return;
        poller = Thread.ofVirtual().name("pointbridge-helpdesk").start(this::poll);
    }

    private void poll() {
        while (!closed) {
            synchronized (poke) {
                while (askables.isEmpty() && !closed) {
                    try { poke.wait(); } catch (InterruptedException e) { return; }
                }
            }
            scan();
            try { Thread.sleep(200); } catch (InterruptedException e) { return; }
        }
    }

    /** Picks up request folders in every agent's channel folder, answers each on a thread of its own, and sweeps old answers. */
    void scan() {
        Path dir = root;
        if (!Files.isDirectory(dir)) return;
        long now = System.currentTimeMillis();
        boolean sweep = now - sweptAt > 10_000;
        if (sweep) sweptAt = now;
        // Only the folders Pointbridge named: a request dropped anywhere else (by a shell that guessed an agent's id, say)
        // belongs to nobody and is ignored.
        Map<String, String> byFolder = new LinkedHashMap<>();
        folders.forEach((id, name) -> byFolder.put(name, id));
        try (var agents = Files.list(dir)) {
            for (Path agentDir : agents.filter(Files::isDirectory).toList()) {
                String agentId = byFolder.get(agentDir.getFileName().toString());
                if (agentId == null) continue;
                try (var entries = Files.list(agentDir)) {
                    for (Path entry : entries.toList()) {
                        String name = entry.getFileName().toString();
                        if (sweep && (name.startsWith("ans.") || name.startsWith("ack.")) && now - Files.getLastModifiedTime(entry).toMillis() > 10 * 60_000) {
                            Files.deleteIfExists(entry);
                            continue;
                        }
                        if (!name.startsWith("req.") || name.endsWith(".tmp") || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
                        String id = name.substring(4);
                        if (!id.matches("[A-Za-z0-9-]+") || !inFlight.add(agentId + "/" + id)) continue;
                        Request request = read(entry);
                        Attachments.deleteTree(entry);
                        Thread.ofVirtual().name("pointbridge-ask-" + id).start(() -> {
                            try {
                                Reply reply = handle(agentId, request, n -> write(agentDir, "ack." + id, Integer.toString(n)));
                                if (reply != null) write(agentDir, "ans." + id, reply.code() + "\n" + reply.text() + "\n");
                            } finally {
                                inFlight.remove(agentId + "/" + id);
                            }
                        });
                    }
                } catch (IOException ignored) {
                    // the folder went away meanwhile
                }
            }
        } catch (IOException ignored) {
            // the channel went away meanwhile
        }
    }

    private static Request read(Path req) {
        String op = text(req.resolve("op"), 16), to = text(req.resolve("to"), 400), question = text(req.resolve("question"), 100_000), number = text(req.resolve("number"), 20), pid = text(req.resolve("pid"), 20);
        String options = text(req.resolve("options"), 500), header = text(req.resolve("header"), 100);
        Integer n = null;
        long p = 0;
        try { if (number != null) n = Integer.parseInt(number.strip().replaceFirst("^#", "")); } catch (NumberFormatException ignored) { n = -1; }
        try { if (pid != null) p = Long.parseLong(pid.strip()); } catch (NumberFormatException ignored) { }
        return new Request(op == null ? "" : op.strip(), to, question, n, p, options, header);
    }

    private static String text(Path file, int max) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
            byte[] bytes;
            try (var in = Files.newInputStream(file)) { bytes = in.readNBytes(max * 4); }
            String s = new String(bytes, StandardCharsets.UTF_8);
            return s.length() > max + 1 ? s.substring(0, max + 1) : s;
        } catch (IOException e) {
            return null;
        }
    }

    /** Writes a file atomically (a .tmp renamed into place). */
    private static void write(Path dir, String name, String text) {
        try {
            Path temp = dir.resolve(name + ".tmp");
            Files.writeString(temp, text);
            Files.move(temp, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            // the channel went away: the script reports no reply
        }
    }
}
