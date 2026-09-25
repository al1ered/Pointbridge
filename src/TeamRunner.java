import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * The execution engine. A request to a bubble becomes a job: the lead plans (the members meet first only when the request
 * asks for it or the lead does), jobs go to members and to the bubbles under it (recursively) and run at the same time
 * unless one waits for another, and reports flow back up (a plan with a single job passes that job's report up as it is).
 * With a router as the main bubble's lead, a request to the main chat first goes through a short routing turn that hands
 * the user's message to whoever fits. Direct chats run one agent in the project folder.
 *
 * <p>Any number of jobs run at once, each on a virtual thread. Every agent takes one turn at a time and later turns wait in
 * line for it (messages to a direct chat that arrive meanwhile join its next turn), and {@link Gate} caps CLI processes
 * overall and per provider. Every workspace change goes through {@link RunnerHost}, which posts to the UI thread. When an
 * agent's provider runs out of quota its turn is handed to a teammate. Every turn is also an {@link AgentProcess}: its Live
 * rows go into it, and the message the turn ends in holds it.
 */
final class TeamRunner implements Execution {
    private static final Set<String> FINISHED = Set.of("Done", "Failed", "Stopped", "Interrupted");
    /** CLI processes at once, overall and per provider. */
    static final int MAX_PROCESSES = 4, MAX_PER_PROVIDER = 3;

    private final RunnerHost host;
    private final AgentBackend backend;
    final Gate gate;
    /** Jobs whose worker hasn't finished, oldest first (a stopped job stays until its worker winds down). */
    private final List<Job> jobs = new CopyOnWriteArrayList<>();
    private final Object idle = new Object(), statusLock = new Object();
    private final AtomicInteger ids = new AtomicInteger();
    /** Direct chats: messages waiting for a turn that hasn't started yet. */
    private final Map<String, Mailbox> mailboxes = new ConcurrentHashMap<>();
    /** Who took the last routed request, by the chat it came in (shown to the router so follow-ups go back to them). */
    private final Map<String, String> lastRoute = new ConcurrentHashMap<>();
    /**
     * The CLI session an agent's direct chat continues, by {@link #sessionKey}: the next message there, after a reply or an
     * interrupt, carries on the same conversation (the CLI already knows what was said and done).
     */
    private final Map<String, String> chatSessions = new ConcurrentHashMap<>();
    /** Direct chats (by {@link #sessionKey}) whose agent was interrupted in its last turn there: the next turn is told. */
    private final Set<String> interruptedChats = ConcurrentHashMap.newKeySet();
    /** The workspace whose sessions are loaded, so a project switch reads that project's file instead of reusing this one's. */
    private Path sessionsFor;
    /** "chat|tool" pairs the user allowed for the rest of the chat (native Claude mode). */
    private final Set<String> allowedAlways = ConcurrentHashMap.newKeySet();
    /** What each native agent's CLI last reported it loaded, for the snapshot and the chat's session card. */
    private final Map<String, AgentBackend.Harness> harnesses = new ConcurrentHashMap<>();
    /** Session ids whose card was already posted, so a chat says it once per conversation. */
    private final Set<String> harnessShown = ConcurrentHashMap.newKeySet();
    /** How the last message to each chat went ({@link #lastDelivery}). */
    private final Map<String, String> deliveries = new ConcurrentHashMap<>();
    /** Each agent's latest work, chat or report reply (clipped), which its consults get as context. */
    private final Map<String, String> lastReply = new ConcurrentHashMap<>();
    /** What each direct chat's session was told it may ask (HelpDesk#fingerprint), by {@link #sessionKey}. */
    private final Map<String, String> askTold = new ConcurrentHashMap<>();
    /** Agents asking each other for help. */
    final HelpDesk helpDesk;
    private String lastStatus = "Ready";

    TeamRunner(GpuWorkspace app) { this(new AppHost(app), new CliAgent()); }

    /**
     * Chat sessions survive a restart: they live in the project's workspace, so after a quit, a crash or an update the next
     * message in a chat continues the conversation the agent already had instead of starting from nothing.
     */
    private synchronized void loadSessions(Path storage) {
        if (storage == null || storage.equals(sessionsFor)) return;
        sessionsFor = storage;
        chatSessions.clear();
        interruptedChats.clear();
        Path file = storage.resolve("chats").resolve("sessions.properties");
        if (!Files.isReadable(file)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        } catch (IOException | IllegalArgumentException e) {
            return; // a broken file just means the chats start fresh
        }
        for (String key : p.stringPropertyNames()) {
            String value = p.getProperty(key, "");
            if (value.startsWith("!")) { interruptedChats.add(key); value = value.substring(1); }
            if (!value.isBlank()) chatSessions.put(key, value);
        }
    }

    private synchronized void saveSessions() {
        Path storage = sessionsFor;
        if (storage == null) return;
        Properties p = new Properties();
        chatSessions.forEach((key, session) -> p.setProperty(key, (interruptedChats.contains(key) ? "!" : "") + session));
        for (String key : interruptedChats) if (!chatSessions.containsKey(key)) p.setProperty(key, "!");
        Path file = storage.resolve("chats").resolve("sessions.properties");
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "sessions-", ".tmp");
            try (Writer w = Files.newBufferedWriter(temp)) {
                p.store(w, "Pointbridge chat sessions");
            }
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("Pointbridge: couldn't save chat sessions: " + e.getMessage());
        }
    }

    TeamRunner(RunnerHost host, AgentBackend backend) { this(host, backend, MAX_PROCESSES, MAX_PER_PROVIDER); }

    TeamRunner(RunnerHost host, AgentBackend backend, int processes, int perProvider) {
        this.host = host;
        this.backend = backend;
        this.gate = new Gate(processes, perProvider);
        this.helpDesk = new HelpDesk(host, backend, gate, lastReply::get);
        HelpDesk.cleanStale();
    }

    /** One request from the user and everything it sets in motion (or one turn of a direct chat). */
    static final class Job {
        final String id, threadKey, request;
        /** Files the user attached to the request, and the store agents share files into (null: none). */
        final List<Attachments.Attachment> requestFiles;
        final Attachments store;
        final RunnerHost.Snapshot team;
        final boolean teamRun;
        /** A direct chat's messages this job answers, or null. */
        final Mailbox mailbox;
        final AgentBackend.Cancel cancel = new AgentBackend.Cancel();
        final double started = System.nanoTime() / 1e9;
        final long startedAt = System.currentTimeMillis();
        /** Agents with an unfinished status, for marking them Stopped. */
        final Map<String, String> active = new ConcurrentHashMap<>();
        /** Last status posted per agent. */
        final Map<String, String> last = new ConcurrentHashMap<>();
        final Set<String> participants = ConcurrentHashMap.newKeySet(), failed = ConcurrentHashMap.newKeySet(), limited = ConcurrentHashMap.newKeySet();
        final Set<List<String>> typing = ConcurrentHashMap.newKeySet();
        /** Each agent's latest turn (its Live rows between turns, like a report or a hand-off, belong to it too). */
        final Map<String, String> lastProcess = new ConcurrentHashMap<>();
        /** Turns still running, and turns no message holds yet, by id, with the chat they work for. */
        final Map<String, String> runningProcesses = new ConcurrentHashMap<>(), unattached = new ConcurrentHashMap<>();
        /** Its turns running or waiting to run, by their own cancel, with their agent: each can be stopped alone. */
        final Map<AgentBackend.Cancel, String> turns = new ConcurrentHashMap<>();
        /** The CLI session each agent's last turn in this job left, so its next turn continues warm. */
        final Map<String, String> sessions = new ConcurrentHashMap<>();
        /**
         * The chat a routed request came in (null: none). The job's turns show there live too, as copies that follow the
         * originals step by step, and what it says in its own chat is posted there as well, so the user watches the work
         * where they asked for it. Set before the job's first turn starts.
         */
        volatile String mirror;
        /** Each turn's copy in {@link #mirror}, by the turn's id. */
        final Map<String, String> mirrors = new ConcurrentHashMap<>();
        final AtomicInteger failures = new AtomicInteger();
        /** Questions its turns asked other agents, and how many were answered (see HelpDesk). */
        final AtomicInteger asked = new AtomicInteger(), answered = new AtomicInteger();
        /** Running turns a user can talk into (direct chats and work), by process id, with their agent. */
        final Map<String, String> conversational = new ConcurrentHashMap<>();
        volatile boolean stopped;
        /** Interrupted by the user: running turns ended keeping their sessions, and nothing further starts. */
        volatile boolean interrupted;
        /** The status it ended with; null while it runs. */
        volatile String ended;
        volatile Path dir;
        /** How hard the router called this request (trivial/small/medium/large), when one routed it; null otherwise. */
        volatile String difficulty;
        volatile boolean isolated;
        volatile String runId, branch;
        volatile Thread worker;

        Job(String id, String threadKey, String request, List<Attachments.Attachment> requestFiles, Attachments store, RunnerHost.Snapshot team, boolean teamRun, Mailbox mailbox) {
            this.id = id;
            this.threadKey = threadKey;
            this.request = request;
            this.requestFiles = List.copyOf(requestFiles);
            this.store = store;
            this.team = team;
            this.teamRun = teamRun;
            this.mailbox = mailbox;
        }

        boolean live() { return !stopped && ended == null; }

        /** Throws when the job was stopped or interrupted, so nothing further starts. */
        void check() throws AgentBackend.Stopped {
            if (interrupted) throw new AgentBackend.Stopped();
            cancel.check();
        }

        /** Text with the absolute paths of its files appended, as agents read it. */
        String withFiles(String text, List<Attachments.Attachment> files) { return RunnerPrompts.withFiles(text, files, store); }

        RunnerPrompts.Context context() { return new RunnerPrompts.Context(team, dir, isolated, withFiles(request, requestFiles)); }
    }

    /** A message to a direct chat, waiting for the agent's next turn. */
    private record Note(String text, List<Attachments.Attachment> files) {}

    /** A direct chat's messages waiting for a turn, and the job that will answer them. */
    private static final class Mailbox {
        List<Note> pending;
        Job taker;
    }

    /** A turn's reply with its ATTACH lines taken out, the files they attached, and the turn's process id. */
    private record Outcome(Team.Agent by, String text, List<Attachments.Attachment> files, String process) {
        List<String> processes() { return process == null ? List.of() : List.of(process); }
    }

    /** What a bubble sends back up: its report and the files attached to it. */
    private record Reported(String text, List<Attachments.Attachment> files) {}

    /** A job the lead handed out, with the files ATTACH lines inside its block attached, and the jobs (by index) it waits for. */
    private record Planned(RunnerPrompts.Target target, String job, List<Attachments.Attachment> files, List<Integer> after) {}

    /** A finished job of a plan: its line for the lead's report prompt, and what it reports as it is. */
    private record Result(RunnerPrompts.Line line, Reported reported) {}

    // ── Gate ──────────────────────────────────────────────────────────────

    /**
     * Who may run: one turn per agent at a time (the next waits in line, first come first served), and at most a number of
     * CLI processes overall and per provider. A turn holds its agent while it waits for a process slot, so nothing jumps
     * the line. Waiting ends when the turn is cancelled.
     */
    static final class Gate {
        private final Semaphore all;
        private final int perProvider;
        private final Map<String, Semaphore> providers = new ConcurrentHashMap<>(), agents = new ConcurrentHashMap<>();
        private final Map<String, AtomicInteger> waiting = new ConcurrentHashMap<>();
        private final Map<String, Object> holders = new ConcurrentHashMap<>();
        private final AtomicInteger running = new AtomicInteger(), peak = new AtomicInteger();
        /** Askers taking back the slots they lent (see {@link Lease#reclaim}): other entrants let them go first. */
        private final Map<Semaphore, AtomicInteger> reclaiming = new ConcurrentHashMap<>();
        /** Consults (answering another agent's question) at once overall, and one per answering agent (see HelpDesk). */
        private final Semaphore consults = new Semaphore(Math.max(1, HelpDesk.MAX_CONSULTS), true);
        private final Map<String, Semaphore> helpers = new ConcurrentHashMap<>();

        Gate(int all, int perProvider) {
            this.all = new Semaphore(Math.max(1, all), true);
            this.perProvider = Math.max(1, perProvider);
        }

        private Semaphore provider(String id) { return providers.computeIfAbsent(id, k -> new Semaphore(perProvider, true)); }

        private AtomicInteger reclaimers(Semaphore permit) { return reclaiming.computeIfAbsent(permit, k -> new AtomicInteger()); }

        /** Waits for the agent, then for a process slot; returns what gives them back. {@code holder} is who the agent works for meanwhile. */
        Lease enter(Team.Agent agent, Object holder, AgentBackend.Cancel cancel) throws AgentBackend.Stopped {
            Semaphore own = agents.computeIfAbsent(agent.id(), k -> new Semaphore(1, true));
            AtomicInteger line = waiting.computeIfAbsent(agent.id(), k -> new AtomicInteger());
            line.incrementAndGet();
            try {
                take(own, null, cancel);
            } finally {
                line.decrementAndGet();
            }
            holders.put(agent.id(), holder);
            Semaphore provider = provider(agent.provider());
            try {
                take(provider, reclaimers(provider), cancel);
                try {
                    take(all, reclaimers(all), cancel);
                } catch (AgentBackend.Stopped e) {
                    provider.release();
                    throw e;
                }
            } catch (AgentBackend.Stopped e) {
                holders.remove(agent.id(), holder);
                own.release();
                throw e;
            }
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            return new Lease(agent, holder, own, provider);
        }

        /**
         * A turn's hold on its agent and process slots. While the agent waits for an answer to a question it asked, it lends
         * its process slots ({@link #lend}) so the agent answering (or anyone) can run, and takes them back first when it
         * goes on ({@link #reclaim}); its agent stays held, since its turn isn't over. {@link #run} gives everything back.
         */
        final class Lease implements Runnable {
            private final Team.Agent agent;
            private final Object holder;
            private final Semaphore own, provider;
            private int lent;
            private boolean held = true, left;

            private Lease(Team.Agent agent, Object holder, Semaphore own, Semaphore provider) {
                this.agent = agent;
                this.holder = holder;
                this.own = own;
                this.provider = provider;
            }

            /** Lends the process slots while the turn waits (nested lends count). */
            void lend() {
                synchronized (this) {
                    if (left) return;
                    lent++;
                    if (lent != 1 || !held) return;
                    held = false;
                    running.decrementAndGet();
                }
                all.release();
                provider.release();
            }

            /** Takes the slots back, ahead of turns waiting for them; a no-op after {@link #run}. Throws when cancelled meanwhile. */
            void reclaim(AgentBackend.Cancel cancel) throws AgentBackend.Stopped {
                synchronized (this) {
                    if (left) return;
                    if (lent > 0) lent--;
                    if (lent > 0 || held) return;
                }
                AtomicInteger first = reclaimers(provider), second = reclaimers(all);
                // Each flag covers only the wait it guards: a thread that already holds the provider slot this reclaim
                // needs must be free to take its own process slot, or the two wait for each other for ever.
                first.incrementAndGet();
                try {
                    take(provider, null, cancel);
                } finally {
                    first.decrementAndGet();
                }
                second.incrementAndGet();
                try {
                    take(all, null, cancel);
                } catch (AgentBackend.Stopped e) {
                    provider.release();
                    throw e;
                } finally {
                    second.decrementAndGet();
                }
                boolean keep;
                synchronized (this) {
                    keep = !left && lent == 0 && !held;
                    if (keep) {
                        held = true;
                        peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                    }
                }
                if (!keep) { all.release(); provider.release(); }
            }

            synchronized boolean holdsSlots() { return held; }

            @Override public void run() {
                boolean release;
                synchronized (this) {
                    if (left) return;
                    left = true;
                    release = held;
                    if (held) { held = false; running.decrementAndGet(); }
                }
                if (release) { all.release(); provider.release(); }
                holders.remove(agent.id(), holder);
                own.release();
            }
        }

        /**
         * The lane a consult runs in: the answering agent's own consult slot (one at a time, first come first served), then the
         * consult cap, a provider and a process slot. That order matters: a question queued behind another question to the same
         * agent holds no slot of the overall cap, so it can't keep consults to other agents waiting. It never takes the agent
         * itself, so it runs next to (and never waits for) the agent's own turn. {@code queued} runs once it has the agent's
         * consult slot. Returns what gives them back.
         */
        Runnable consult(Team.Agent helper, AgentBackend.Cancel cancel, Runnable queued) throws AgentBackend.Stopped {
            Semaphore mine = helpers.computeIfAbsent(helper.id(), k -> new Semaphore(1, true));
            Semaphore provider = provider(helper.provider());
            take(mine, null, cancel);
            if (queued != null) queued.run();
            try {
                take(consults, null, cancel);
            } catch (AgentBackend.Stopped e) {
                mine.release();
                throw e;
            }
            try {
                take(provider, reclaimers(provider), cancel);
            } catch (AgentBackend.Stopped e) {
                consults.release();
                mine.release();
                throw e;
            }
            try {
                take(all, reclaimers(all), cancel);
            } catch (AgentBackend.Stopped e) {
                provider.release();
                consults.release();
                mine.release();
                throw e;
            }
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            AtomicBoolean left = new AtomicBoolean();
            return () -> {
                if (!left.compareAndSet(false, true)) return;
                running.decrementAndGet();
                all.release();
                provider.release();
                consults.release();
                mine.release();
            };
        }

        /** Whether another question to this agent is being answered or waits ahead (its consult slot is taken). */
        boolean consultQueued(String agentId) {
            Semaphore mine = helpers.get(agentId);
            return mine != null && mine.availablePermits() == 0;
        }

        /** Takes a permit, checking for cancellation; with {@code reclaimers}, first lets askers taking back lent slots go. */
        private static void take(Semaphore permit, AtomicInteger reclaimers, AgentBackend.Cancel cancel) throws AgentBackend.Stopped {
            try {
                cancel.check();
                while (true) {
                    if (reclaimers != null && reclaimers.get() > 0) {
                        Thread.sleep(40);
                    } else if (permit.tryAcquire(40, TimeUnit.MILLISECONDS)) {
                        break;
                    }
                    cancel.check();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AgentBackend.Stopped();
            } catch (AgentBackend.Stopped e) {
                throw e;
            }
            if (cancel.cancelled()) {
                permit.release();
                throw new AgentBackend.Stopped();
            }
        }

        /** Running a turn, or with turns waiting for it. */
        boolean busy(String agentId) { return holders.containsKey(agentId) || queued(agentId); }

        boolean queued(String agentId) {
            AtomicInteger line = waiting.get(agentId);
            return line != null && line.get() > 0;
        }

        /** Who the agent is working for right now, or null. */
        Object holder(String agentId) { return holders.get(agentId); }

        int running() { return running.get(); }

        /** The most processes that ran at once (tests). */
        int peak() { return peak.get(); }
    }

    // ── Execution ─────────────────────────────────────────────────────────

    @Override public boolean busy() {
        for (Job job : jobs) if (job.live()) return true;
        return false;
    }

    @Override public List<JobInfo> jobs() {
        List<JobInfo> out = new ArrayList<>();
        for (Job job : jobs) {
            if (!job.live()) continue;
            Set<String> working = new LinkedHashSet<>(), queued = new LinkedHashSet<>();
            for (String agent : job.turns.values()) (gate.holder(agent) == job ? working : queued).add(agent);
            queued.removeAll(working);
            String title = RunnerPrompts.headline(job.request, 80);
            if (title.isEmpty() && !job.requestFiles.isEmpty()) title = job.requestFiles.size() == 1 ? job.requestFiles.getFirst().name() : job.requestFiles.size() + " files";
            out.add(new JobInfo(job.id, job.threadKey, title, job.teamRun, job.startedAt, List.copyOf(working), List.copyOf(queued)));
        }
        return out;
    }

    @Override public boolean agentBusy(String agentId) { return gate.busy(agentId) || helpDesk.answering(agentId); }

    @Override public boolean agentTurnRunning(String agentId) { return gate.holder(agentId) != null || helpDesk.answering(agentId); }

    @Override public List<RunnerHost.Ask> asks() { return helpDesk.open(); }

    @Override public boolean stopQuestion(int id) { return helpDesk.stop(id, null); }

    @Override public String answerQuestion(int id, List<String> options, String text) { return helpDesk.answer(id, options, text); }

    @Override public boolean chatBusy(String key) {
        for (Job job : jobs) if (job.live() && worksIn(job, key)) return true;
        return false;
    }

    /**
     * The agent running a turn in {@code key} when no job <em>belongs</em> to that chat, or null: Stop there then means "stop
     * this agent's turn", and the job it works for carries on.
     *
     * <p>Deliberately not {@link #worksIn}: that one also drives {@link #chatBusy}, {@link #stopChat} and {@link
     * #interruptChat}, and it counts a chat a job merely posts a turn in. A worker in a one-member bubble is exactly that
     * case — its bubble chat folds to its own chat — and widening worksIn would make Stop there end the whole job again.
     */
    @Override public String agentRunningIn(String key) {
        String id = Conversations.targetId(host.chatKey(key));
        if (id == null || host.snapshot().agent(id) == null || jobOwns(key)) return null;
        // holder, not busy: a queued agent has no turn to interrupt yet, and claiming otherwise would put a Stop button
        // in its chat that does nothing — and hide the job-scoped Stop that would have worked.
        return gate.holder(id) != null || helpDesk.answering(id) ? id : null;
    }

    /** A live job's own chat is {@code key} (its thread, or the chat a routed request came in): Stop there is the job's. */
    private boolean jobOwns(String key) {
        String chat = host.chatKey(key);
        for (Job job : jobs) {
            if (!job.live()) continue;
            if (host.chatKey(job.threadKey).equals(chat)) return true;
            if (job.mirror != null && host.chatKey(job.mirror).equals(chat)) return true;
        }
        return false;
    }

    @Override public void stopChat(String key) {
        for (Job job : jobs) if (job.live() && worksIn(job, key)) stop(job);
    }

    /** The job's own chat, or a chat one of its turns is posting in right now (a one-agent team's chat is its agent's). */
    private boolean worksIn(Job job, String key) {
        String chat = host.chatKey(key);
        if (host.chatKey(job.threadKey).equals(chat)) return true;
        String mirror = job.mirror;
        if (mirror != null && host.chatKey(mirror).equals(chat)) return true;
        for (List<String> t : job.typing) if (host.chatKey(t.getFirst()).equals(chat)) return true;
        for (String k : job.runningProcesses.values()) if (host.chatKey(k).equals(chat)) return true;
        return false;
    }

    /** Stops the turn an agent is running; turns waiting for it go ahead (so a follow-up can redirect it). */
    @Override public void stopAgent(String agentId) {
        helpDesk.stopConsults(agentId);
        Object holder = gate.holder(agentId);
        for (Job job : jobs) {
            if (!job.live() || holder != job) continue;
            job.turns.forEach((cancel, agent) -> { if (agent.equals(agentId)) cancel.cancel(); });
        }
    }

    @Override public boolean stopJob(String id) {
        for (Job job : jobs) if (job.id.equals(id) && job.live()) { stop(job); return true; }
        return false;
    }

    @Override public void stop() {
        for (Job job : jobs) stop(job);
    }

    @Override public void interruptChat(String key) {
        for (Job job : jobs) if (job.live() && worksIn(job, key)) interrupt(job);
    }

    /** Interrupts the turn an agent is running; the job carries on without it, and its session continues in the agent's next turn. */
    @Override public void interruptAgent(String agentId) {
        helpDesk.stopConsults(agentId);
        Object holder = gate.holder(agentId);
        for (Job job : jobs) {
            if (!job.live() || holder != job) continue;
            job.turns.forEach((cancel, agent) -> { if (agent.equals(agentId) && !backend.interrupt(agentId)) cancel.cancel(); });
        }
    }

    @Override public boolean interruptJob(String id) {
        for (Job job : jobs) if (job.id.equals(id) && job.live()) { interrupt(job); return true; }
        return false;
    }

    @Override public String lastDelivery(String key) { return deliveries.get(host.chatKey(key)); }

    @Override public void close() {
        helpDesk.close();
        backend.close();
    }

    /**
     * Interrupts a job: its running turns end at once keeping their sessions (a CLI that can't be interrupted in place is
     * ended), turns waiting for their agent don't start, and no further steps of the plan run. Its chat says so once they've
     * wound down; the next message there continues where the agent was.
     */
    private void interrupt(Job job) {
        synchronized (job) {
            if (!job.live() || job.interrupted) return;
            job.interrupted = true;
        }
        helpDesk.stopJob(job);
        job.turns.forEach((cancel, agentId) -> {
            if (gate.holder(agentId) == job && backend.interrupt(agentId)) return;
            cancel.cancel();
        });
    }

    /** The job wound down after {@link #interrupt}: ends what still runs as interrupted and says so where it worked. */
    private void interrupted(Job job) {
        synchronized (job) {
            if (job.stopped || job.ended != null) return;
            for (List<String> t : job.typing) host.typing(t.get(0), t.get(1), false);
            job.typing.clear();
            for (String id : job.active.keySet()) if (shows(job, id)) host.state(id, "Interrupted", null);
            job.active.clear();
            for (String id : job.runningProcesses.keySet()) {
                host.processEnd(id, AgentProcess.Status.INTERRUPTED);
                String copy = job.mirrors.get(id);
                if (copy != null) host.processEnd(copy, AgentProcess.Status.INTERRUPTED);
            }
            Map<String, List<String>> held = new LinkedHashMap<>();
            held.put(job.threadKey, new ArrayList<>());
            job.unattached.forEach((id, key) -> held.computeIfAbsent(key, k -> new ArrayList<>()).add(id));
            List<String> copies = new ArrayList<>();
            for (List<String> ids : held.values()) for (String id : ids) if (job.mirrors.containsKey(id)) copies.add(job.mirrors.get(id));
            job.runningProcesses.clear();
            job.unattached.clear();
            String note = "Interrupted by you. Send a message to continue.";
            host.message(job.threadKey, "system", note, Conversations.Kind.SYSTEM, List.of(), held.remove(job.threadKey));
            held.forEach((key, ids) -> host.message(key, "system", note, Conversations.Kind.SYSTEM, List.of(), ids));
            if (job.mirror != null) host.message(job.mirror, "system", note, Conversations.Kind.SYSTEM, List.of(), copies);
        }
        finish(job, "Interrupted");
        // Messages that waited for this job's turn still get answered, continuing where the agent was.
        List<Note> waiting = null;
        Team.Agent agent = null;
        if (job.mailbox != null) synchronized (job.mailbox) {
            if (job.mailbox.taker == job && job.mailbox.pending != null) {
                waiting = job.mailbox.pending;
                job.mailbox.pending = null;
                job.mailbox.taker = null;
                agent = job.team.agent(Conversations.targetId(job.threadKey));
            }
        }
        if (waiting != null && agent != null) for (Note n : waiting) submitChat(job.team, agent, n.text(), n.files(), job.mirror, false, false);
    }

    /** A direct chat's session slot: the chat (as it shows) and the agent answering there. */
    private static String sessionKey(String chatKey, String agentId) { return chatKey + "|" + agentId; }

    /**
     * The CLI conversation this chat continues, or null. Read by Claude mode's Closed list and by the picker that offers
     * conversations the CLI already has.
     */
    synchronized String chatSession(Path storage, String chatKey, String agentId) {
        loadSessions(storage);
        return chatSessions.get(sessionKey(chatKey, agentId));
    }

    /**
     * Makes this chat continue {@code cli} from its next message (attaching a conversation the CLI already has), or
     * forgets the one it had when {@code cli} is null. Written through to the project so a restart keeps it.
     */
    synchronized void setChatSession(Path storage, String chatKey, String agentId, String cli) {
        loadSessions(storage);
        String slot = sessionKey(chatKey, agentId);
        interruptedChats.remove(slot);
        if (cli == null || cli.isBlank()) chatSessions.remove(slot);
        else chatSessions.put(slot, cli.strip());
        saveSessions();
    }

    /**
     * Hands a message sent to {@code key} to a turn working there right now (a direct chat's, or a routed request's shown in
     * the chat it came from), like typing into a CLI while it works; returns the agent that got it, or null. UI thread.
     */
    private Team.Agent deliverRunning(RunnerHost.Snapshot team, String key, String text, List<Attachments.Attachment> files) {
        String chat = host.chatKey(key);
        for (Job job : jobs) {
            if (!job.live() || job.interrupted) continue;
            boolean mirrored = job.mirror != null && host.chatKey(job.mirror).equals(chat);
            for (Map.Entry<String, String> e : job.conversational.entrySet()) {
                String thread = job.runningProcesses.get(e.getKey()), agentId = e.getValue();
                if (thread == null || gate.holder(agentId) != job) continue;
                if (!mirrored && !host.chatKey(thread).equals(chat)) continue;
                if (!backend.deliver(agentId, job.withFiles(text, files))) continue;
                Team.Agent agent = team.agent(agentId);
                String name = agent == null ? "the agent" : agent.name();
                userMessage(key, text, files);
                if (!host.chatKey(thread).equals(chat)) userMessage(thread, text, files);
                host.message(key, "system", "Delivered to " + name + " while it works.", Conversations.Kind.SYSTEM);
                deliveries.put(chat, "running");
                return agent;
            }
        }
        return null;
    }

    @Override public void sendToBubble(String bubbleId, String text) { sendToBubble(bubbleId, text, List.of()); }

    @Override public void sendToAgent(String agentId, String text) { sendToAgent(agentId, text, List.of()); }

    @Override public void sendToBubble(String bubbleId, String text, List<Attachments.Attachment> attachments) {
        String key = Conversations.bubbleKey(bubbleId);
        List<Attachments.Attachment> files = attachments == null ? List.of() : List.copyOf(attachments);
        if ((text == null || text.isBlank()) && files.isEmpty()) return;
        RunnerHost.Snapshot team = host.snapshot();
        RunnerHost.Bubble bubble = team.bubble(bubbleId);
        if (bubble == null) { host.message(key, "system", "That bubble no longer exists.", Conversations.Kind.SYSTEM); return; }
        deliveries.remove(host.chatKey(key));
        if (deliverRunning(team, key, text == null ? "" : text.strip(), files) != null) return;
        submitTeam(team, bubble, text == null ? "" : text.strip(), files, host.recent(key, 6), true, null);
    }

    @Override public void sendToAgent(String agentId, String text, List<Attachments.Attachment> attachments) {
        String key = Conversations.agentKey(agentId);
        List<Attachments.Attachment> files = attachments == null ? List.of() : List.copyOf(attachments);
        if ((text == null || text.isBlank()) && files.isEmpty()) return;
        RunnerHost.Snapshot team = host.snapshot();
        Team.Agent agent = team.agent(agentId);
        if (agent == null) { host.message(key, "system", "That agent no longer exists.", Conversations.Kind.SYSTEM); return; }
        deliveries.remove(host.chatKey(key));
        if (deliverRunning(team, key, text == null ? "" : text.strip(), files) != null) return;
        submitChat(team, agent, text == null ? "" : text.strip(), files, null, true, true);
    }

    /** A request to a bubble: its own job, next to whatever else runs. {@code mayRoute}: a request to the main bubble may go through its router. */
    private void submitTeam(RunnerHost.Snapshot team, RunnerHost.Bubble bubble, String request, List<Attachments.Attachment> files, List<Conversations.Message> history, boolean mayRoute, String origin) {
        String key = Conversations.bubbleKey(bubble.id());
        Job job = new Job(nextId(), key, request, files, host.attachments(), team, true, null);
        job.mirror = origin;
        if (origin != null) job.difficulty = routedDifficulty.get(origin);
        List<RunnerPrompts.Line> earlier = lines(job, history);
        userMessage(key, request, files);
        Team.Agent router = mayRoute ? router(team, bubble) : null;
        Team.Agent first = router != null ? router : team.members(bubble).stream().findFirst().orElse(null);
        if (first != null && gate.busy(first.id())) {
            String note = first.name() + " is busy with another job, so this starts as soon as it's free.";
            host.message(key, "system", note, Conversations.Kind.SYSTEM);
            if (origin != null) host.message(origin, "system", note, Conversations.Kind.SYSTEM);
        }
        String previous = router == null ? null : previousRoute(team, key, history);
        start(job, () -> {
            if (router != null) runRouted(job, bubble, router, earlier, previous);
            else runTeam(job, bubble, earlier);
        });
    }

    /**
     * A message to an agent's direct chat. It's posted at once; the agent answers it in its next turn, which starts now when
     * the agent is free or waits for its current one. Messages that arrive while that turn waits join it.
     */
    private void submitChat(RunnerHost.Snapshot team, Team.Agent agent, String request, List<Attachments.Attachment> files, String origin, boolean fromUser, boolean post) {
        String key = Conversations.agentKey(agent.id());
        Mailbox box = mailboxes.computeIfAbsent(key, k -> new Mailbox());
        Job job;
        synchronized (box) {
            if (post) userMessage(key, request, files);
            if (fromUser && (box.pending != null || gate.busy(agent.id()))) deliveries.put(host.chatKey(key), "queued");
            if (box.pending != null) {
                box.pending.add(new Note(request, files));
                // It joins a turn that hasn't started yet, which then shows in the chat it was routed from too.
                if (origin != null && box.taker != null && box.taker.mirror == null) box.taker.mirror = origin;
                return;
            }
            box.pending = new ArrayList<>(List.of(new Note(request, files)));
            job = new Job(nextId(), key, request, files, host.attachments(), team, false, box);
            job.mirror = origin;
            if (origin != null) job.difficulty = routedDifficulty.get(origin);
            box.taker = job;
        }
        if (gate.busy(agent.id())) {
            String note = agent.name() + " is busy with another job, so your message goes out as soon as it's free.";
            host.message(key, "system", note, Conversations.Kind.SYSTEM);
            if (origin != null) host.message(origin, "system", note, Conversations.Kind.SYSTEM);
        }
        start(job, () -> runChat(job, agent));
    }

    /** The messages a chat job answers, taken when its turn starts (later messages then start the next turn). */
    private static List<Note> takeMail(Job job) {
        Mailbox box = job.mailbox;
        if (box == null) return List.of(new Note(job.request, job.requestFiles));
        synchronized (box) {
            if (box.taker != job || box.pending == null) return List.of(new Note(job.request, job.requestFiles));
            List<Note> taken = box.pending;
            box.pending = null;
            box.taker = null;
            return taken;
        }
    }

    private String nextId() { return "j" + ids.incrementAndGet(); }

    /** The difficulty the router gave the request now being handed to a chat or a team, by the chat it came from. */
    private final Map<String, String> routedDifficulty = new ConcurrentHashMap<>();

    /**
     * What a turn actually runs as. Two levers, applied per turn and never written to the team, so both are undone by a
     * switch rather than by re-editing agents:
     *
     * <ul>
     *   <li>Budget mode: opus becomes sonnet, and ultracode/max/xhigh become xhigh. The measured saving on a big run is
     *       about two thirds, which is the difference between one prompt per five-hour window and three.</li>
     *   <li>The router already says how hard a request is; a small one doesn't need the agent's top effort.</li>
     * </ul>
     *
     * Both join the CLI's command line, so a changed override starts a fresh live session instead of silently reusing a
     * process running the expensive model ({@link CliAgent#liveSignature}).
     */
    private AgentBackend.Turn tuned(Job job, AgentBackend.Turn t) {
        if (!"claude".equals(t.agent().provider())) return t;
        t = budgeted(t, host.budget());
        // The router's difficulty is a guess about someone else's work, so it never quietly overrules an agent the user
        // chose ultracode for: it caps effort only while "Effort from difficulty" is on, and says so in the turn.
        String difficulty = job.difficulty;
        if (!host.effortFromDifficulty() || difficulty == null || !t.conversational()) return t;
        String cap = switch (difficulty) { case "trivial", "small" -> "high"; case "medium" -> "xhigh"; default -> null; };
        if (cap == null) return t;
        String now = t.effortOverride() != null ? t.effortOverride() : t.agent().effort().strip();
        if (CliAgent.LEVELS.indexOf(now) <= CliAgent.LEVELS.indexOf(cap)) return t;
        return t.as(t.modelOverride(), cap, t.permissionMode());
    }

    /**
     * Budget mode's rewrite of a Claude turn: opus becomes sonnet, and ultracode/max/xhigh become xhigh. Nothing is written
     * to the team, so the full layout comes back the moment the switch goes off.
     *
     * <p>Static and shared, so a consult a teammate asked for costs what the turn that asked for it costs ({@link HelpDesk}).
     * Both overrides join the CLI's command line, so a changed one starts a fresh live session instead of silently reusing a
     * process running the expensive model ({@link CliAgent#liveSignature}).
     */
    static AgentBackend.Turn budgeted(AgentBackend.Turn t, boolean budget) {
        // A native session is the CLI as the user set it up: Pointbridge doesn't swap its model or thinking, budget or not.
        if (!budget || !"claude".equals(t.agent().provider()) || t.agent().nativeClaude()) return t;
        String model = null, effort = null;
        if (t.agent().model() != null && t.agent().model().toLowerCase(Locale.ROOT).contains("opus")) model = "sonnet";
        String own = t.agent().effort().strip();
        if (own.equals("ultracode") || own.equals("max") || own.equals("xhigh")) effort = "xhigh";
        return model == null && effort == null ? t : t.as(model, effort, t.permissionMode());
    }

    private void userMessage(String key, String text, List<Attachments.Attachment> files) {
        if (files.isEmpty()) host.message(key, "user", text, Conversations.Kind.TEXT);
        else host.message(key, "user", text, Conversations.Kind.TEXT, files);
    }

    private void stop(Job job) {
        helpDesk.stopJob(job);
        synchronized (job) {
            if (job.stopped || job.ended != null) return;
            job.stopped = true;
            for (List<String> t : job.typing) host.typing(t.get(0), t.get(1), false);
            job.typing.clear();
            for (String id : job.active.keySet()) if (shows(job, id)) host.state(id, "Stopped", null);
            job.active.clear();
            // Turns cut short (and finished ones nothing holds yet) go under the stop note in the chat they worked for.
            for (String id : job.runningProcesses.keySet()) {
                host.processEnd(id, AgentProcess.Status.STOPPED);
                String copy = job.mirrors.get(id);
                if (copy != null) host.processEnd(copy, AgentProcess.Status.STOPPED);
            }
            Map<String, List<String>> held = new LinkedHashMap<>();
            held.put(job.threadKey, new ArrayList<>());
            job.unattached.forEach((id, key) -> held.computeIfAbsent(key, k -> new ArrayList<>()).add(id));
            List<String> copies = new ArrayList<>();
            for (List<String> ids : held.values()) for (String id : ids) if (job.mirrors.containsKey(id)) copies.add(job.mirrors.get(id));
            job.runningProcesses.clear();
            job.unattached.clear();
            String where = job.teamRun && job.dir != null ? " " + whereChanges(job, false) : "";
            // The CLIs were ended outright, but each turn reported its session as it started: the conversations are still there.
            String note = "Force stopped by you. Send a message to continue where it stopped.";
            host.message(job.threadKey, "system", note + where, Conversations.Kind.SYSTEM, List.of(), held.remove(job.threadKey));
            held.forEach((key, ids) -> host.message(key, "system", note, Conversations.Kind.SYSTEM, List.of(), ids));
            if (job.mirror != null) host.message(job.mirror, "system", note + where, Conversations.Kind.SYSTEM, List.of(), copies);
            // Messages still waiting for this job's turn are dropped with it, so the next message starts a turn of its own.
            if (job.mailbox != null) synchronized (job.mailbox) {
                if (job.mailbox.taker == job) { job.mailbox.pending = null; job.mailbox.taker = null; }
            }
        }
        job.cancel.cancel();
        publish("Stopped");
    }

    /** Waits until every job's worker has finished (tests). */
    boolean awaitIdle(long millis) throws InterruptedException {
        long end = System.currentTimeMillis() + millis;
        synchronized (idle) {
            while (!jobs.isEmpty()) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) return false;
                idle.wait(Math.min(left, 50));
            }
        }
        return true;
    }

    private void start(Job job, Runnable body) {
        jobs.add(job);
        job.worker = Thread.ofVirtual().name("pointbridge-job-" + job.id).unstarted(() -> {
            try {
                body.run();
            } catch (RuntimeException e) {
                say(job, job.threadKey, "system", "The run crashed: " + e, Conversations.Kind.SYSTEM);
                finish(job, "Run ended");
            } finally {
                jobs.remove(job);
                synchronized (idle) { idle.notifyAll(); }
            }
        });
        job.worker.start();
    }

    /** Tells the workspace a job started (the status counts the jobs running). */
    private void begin(Job job) {
        if (job.live()) publish(null);
    }

    /** A job ended with {@code status}: the workspace shows it once nothing else runs. */
    private void finish(Job job, String status) {
        synchronized (job) {
            if (job.stopped || job.ended != null) return;
            job.ended = status;
        }
        publish(status);
    }

    private void publish(String endedWith) {
        synchronized (statusLock) {
            if (endedWith != null) lastStatus = endedWith;
            long live = jobs.stream().filter(Job::live).count();
            if (live == 0) host.running(false, lastStatus);
            else host.running(true, live == 1 ? "Running" : "Running " + live + " jobs");
        }
    }

    // ── Direct chat ───────────────────────────────────────────────────────

    private void runChat(Job job, Team.Agent agent) {
        // Chats run where the agent works: the project, or the folder a Claude-mode session is bound to.
        job.dir = agent.workDir(job.team.project());
        begin(job);
        String key = job.threadKey;
        try {
            RunnerHost.Bubble bubble = job.team.groupOf(agent.id());
            List<Note> taken = new ArrayList<>();
            List<Attachments.Attachment> files = new ArrayList<>();
            // The chat's session continues: after a reply or an interrupt, the CLI already has the conversation.
            loadSessions(job.team.storage());
            String slot = sessionKey(chat(job.team, key), agent.id());
            String session = chatSessions.get(slot);
            if (session != null) job.sessions.put(agent.id(), session);
            boolean afterInterrupt = interruptedChats.remove(slot);
            // Built when the turn starts: it answers every message that waited for it, after the replies to earlier ones.
            Function<Team.Agent, List<String>> texts = a -> {
                if (taken.isEmpty()) {
                    taken.addAll(takeMail(job));
                    for (Note n : taken) files.addAll(n.files());
                }
                List<String> out = new ArrayList<>();
                for (Note n : taken) out.add(job.withFiles(n.text(), n.files()));
                return out;
            };
            // What the chat's session was told it may ask: a continuing session hears only when that changed.
            String[] told = new String[2];
            Outcome reply = turn(job, bubble, agent, AgentBackend.Purpose.CHAT, key, "Working", "Reading your message", true, files, a -> {
                List<String> said = texts.apply(a);
                List<Conversations.Message> recent = host.recent(key, RunnerPrompts.TRANSCRIPT + taken.size());
                List<RunnerPrompts.Line> history = lines(job, withoutLastUser(recent, taken.size()));
                RunnerHost.Snapshot live = live(job);
                // Native Claude mode: the CLI gets what the user typed and nothing else. Its own session holds the
                // conversation, its CLAUDE.md and memory hold the project, and a slash command must arrive as written.
                if (a.nativeClaude()) return RunnerPrompts.messages(said);
                told[0] = askBlock(live, a);
                told[1] = HelpDesk.fingerprint(live, a);
                return RunnerPrompts.chat(job.context(), a, history, RunnerPrompts.messages(said), afterInterrupt, told[0]);
            }, a -> {
                if (a.nativeClaude()) return RunnerPrompts.messages(texts.apply(a));
                String continued = RunnerPrompts.chatContinued(RunnerPrompts.messages(texts.apply(a)), afterInterrupt);
                String before = askTold.getOrDefault(sessionKey(chat(job.team, key), a.id()), "");
                return told[1] == null || told[1].equals(before) ? continued : continued + "\n\n" + RunnerPrompts.askChanged(told[0]);
            });
            if (told[1] != null) askTold.put(slot, told[1]);
            if (reply != null) {
                say(job, key, reply.by().id(), reply.text().strip(), Conversations.Kind.TEXT, reply.files(), reply.processes());
                state(job, reply.by().id(), null, null);
            }
            finish(job, reply == null ? "Run ended" : "Complete");
        } catch (AgentBackend.Stopped stopped) {
            // stop() already reported it; an interrupt is reported once the job has wound down.
            if (job.interrupted) interrupted(job);
        }
    }

    /** The messages without the last {@code count} of the user's (the ones a turn answers as new). */
    private static List<Conversations.Message> withoutLastUser(List<Conversations.Message> messages, int count) {
        List<Conversations.Message> out = new ArrayList<>(messages);
        for (int i = out.size() - 1; i >= 0 && count > 0; i--) {
            if (!"user".equals(out.get(i).author())) continue;
            out.remove(i);
            count--;
        }
        return out;
    }

    // ── Routing ───────────────────────────────────────────────────────────

    /** The main bubble's router: its lead when that agent routes requests and there is someone to route to; else null. */
    static Team.Agent router(RunnerHost.Snapshot team, RunnerHost.Bubble bubble) {
        RunnerHost.Bubble root = team.root();
        if (root == null || !root.id().equals(bubble.id())) return null;
        List<Team.Agent> members = team.members(bubble);
        if (members.isEmpty() || !members.getFirst().routes()) return null;
        return team.agents().size() > 1 ? members.getFirst() : null;
    }

    /** Everyone a router may hand a request to: every other agent, and every bubble. */
    static List<RunnerPrompts.Target> routeTargets(RunnerHost.Snapshot team, Team.Agent router) {
        List<RunnerPrompts.Target> out = new ArrayList<>();
        for (Team.Agent a : team.agents()) if (!a.id().equals(router.id())) out.add(new RunnerPrompts.Target("agent:" + a.id(), a.id(), a.name(), false));
        for (RunnerHost.Bubble b : team.bubbles()) out.add(new RunnerPrompts.Target("bubble:" + b.id(), b.id(), b.name(), true));
        return out;
    }

    /** One line per target for the routing prompt: who they are and whether they're free. */
    private String routeOptions(RunnerHost.Snapshot team, List<RunnerPrompts.Target> targets) {
        StringBuilder b = new StringBuilder();
        RunnerHost.Bubble root = team.root();
        for (RunnerPrompts.Target t : targets) {
            b.append("- ").append(t.name()).append(" [").append(t.key()).append("] — ");
            if (t.bubble()) {
                RunnerHost.Bubble bubble = team.bubble(t.id());
                List<String> names = new ArrayList<>();
                for (Team.Agent a : team.members(bubble)) names.add(a.name());
                b.append(root != null && root.id().equals(t.id()) ? "the main team" : "team").append(names.isEmpty() ? ", no members" : ": " + String.join(", ", names) + " (" + names.getFirst() + " leads)");
                List<String> under = new ArrayList<>();
                for (RunnerHost.Bubble child : team.children(bubble)) under.add(child.name());
                if (!under.isEmpty()) b.append("; teams under it: ").append(String.join(", ", under));
            } else {
                Team.Agent a = team.agent(t.id());
                RunnerHost.Bubble home = team.groupOf(a.id());
                b.append(RunnerPrompts.provider(a)).append(home == null ? "" : ", in “" + home.name() + "”")
                        .append(gate.holder(a.id()) != null ? ", busy with another job" : gate.queued(a.id()) ? ", has work waiting" : "")
                        .append(" — ").append(RunnerPrompts.oneLine(a.role(), 200));
            }
            b.append('\n');
        }
        return b.toString();
    }

    /**
     * The router's job: one short turn picks who takes the request, then the user's message goes to them as it is (a direct
     * chat for trivial to medium work, a request to a team for large work) and this job ends. An answer that can't be used
     * gets one retry, then the main bubble plans the request as it would without a router.
     */
    private void runRouted(Job job, RunnerHost.Bubble main, Team.Agent router, List<RunnerPrompts.Line> history, String previous) {
        begin(job);
        String key = job.threadKey;
        job.dir = job.team.project();
        try {
            List<RunnerPrompts.Target> targets = routeTargets(job.team, router);
            String request = job.withFiles(job.request, job.requestFiles);
            Outcome answer = turn(job, main, router, AgentBackend.Purpose.ROUTE, key, "Thinking", "Choosing who takes this", false, job.requestFiles,
                    a -> RunnerPrompts.route(job.context(), a, routeOptions(job.team, routeTargets(job.team, a)), history, request, previous));
            List<String> held = new ArrayList<>(answer == null ? List.of() : answer.processes());
            RunnerPrompts.Route route = answer == null ? null : RunnerPrompts.parseRoute(answer.text(), routeTargets(job.team, answer.by()));
            if (answer != null && route == null) {
                Outcome again = turn(job, main, answer.by(), AgentBackend.Purpose.ROUTE, key, "Thinking", "Choosing again", false, job.requestFiles,
                        a -> RunnerPrompts.route(job.context(), a, routeOptions(job.team, routeTargets(job.team, a)), history, request, previous) + "\n\n" + RunnerPrompts.routeRetry(answer.text()));
                if (again != null) {
                    held.addAll(again.processes());
                    route = RunnerPrompts.parseRoute(again.text(), routeTargets(job.team, again.by()));
                }
            }
            state(job, router.id(), null, null);
            RunnerHost.Bubble root = job.team.root();
            if (route == null || (route.target().bubble() && root != null && route.target().id().equals(root.id()))) {
                String note = route == null ? "The routing answer couldn't be used, so “" + main.name() + "” plans this."
                        : "Sent to the whole team (" + route.difficulty() + (route.why().isBlank() ? "" : ": " + route.why()) + ").";
                say(job, key, "system", note, Conversations.Kind.SYSTEM, List.of(), held);
                prepareFolder(job);
                job.check();
                deliver(job, main, job.request, job.requestFiles, null, history, 0);
                wrapUp(job);
                return;
            }
            String why = route.why().isBlank() ? route.difficulty() : route.difficulty() + ": " + route.why();
            RunnerPrompts.Target t = route.target();
            RunnerHost.Bubble toTeam = t.bubble() ? job.team.bubble(t.id()) : route.large() ? teamLedBy(job.team, t.id()) : null;
            // The work then shows in this chat as well as the one it's sent to (see Job.mirror).
            routedDifficulty.put(key, route.difficulty());
            if (toTeam != null) {
                say(job, key, "system", "Sent to “" + toTeam.name() + "” (" + why + ").", Conversations.Kind.SYSTEM, List.of(), held);
                lastRoute.put(chat(job.team, key), "the “" + toTeam.name() + "” team");
                submitTeam(job.team, toTeam, job.request, job.requestFiles, List.of(), false, key);
            } else {
                Team.Agent target = job.team.agent(t.id());
                say(job, key, "system", "Sent to " + target.name() + " (" + why + ").", Conversations.Kind.SYSTEM, List.of(), held);
                lastRoute.put(chat(job.team, key), target.name());
                submitChat(job.team, target, job.request, job.requestFiles, key, false, true);
            }
            routedDifficulty.remove(key);
            finish(job, "Routed");
        } catch (AgentBackend.Stopped stopped) {
            // stop() already reported it; an interrupt is reported once the job has wound down.
            if (job.interrupted) interrupted(job);
        }
    }

    /**
     * Who took the last routed request in the chat {@code key}: remembered while Pointbridge runs, else read from the latest
     * "Sent to …" note in {@code history}. Null when nothing was routed there.
     */
    private String previousRoute(RunnerHost.Snapshot team, String key, List<Conversations.Message> history) {
        String known = lastRoute.get(chat(team, key));
        if (known != null) return known;
        return previousRoute(history);
    }

    static String previousRoute(List<Conversations.Message> history) {
        if (history == null) return null;
        for (int i = history.size() - 1; i >= 0; i--) {
            Conversations.Message m = history.get(i);
            if (m.kind() != Conversations.Kind.SYSTEM || !m.text().startsWith("Sent to ")) continue;
            int end = m.text().lastIndexOf(" (");
            if (end <= "Sent to ".length()) continue;
            String name = m.text().substring("Sent to ".length(), end).strip();
            if (name.equals("the whole team")) return null;
            return name.startsWith("“") && name.endsWith("”") ? "the " + name + " team" : name;
        }
        return null;
    }

    /** The bubble an agent leads when it's a team (more members, or bubbles under it), else null. */
    private static RunnerHost.Bubble teamLedBy(RunnerHost.Snapshot team, String agentId) {
        RunnerHost.Bubble home = team.groupOf(agentId);
        if (home == null || !agentId.equals(home.lead())) return null;
        return home.members().size() > 1 || !team.children(home).isEmpty() ? home : null;
    }

    // ── Team run ──────────────────────────────────────────────────────────

    private void runTeam(Job job, RunnerHost.Bubble bubble, List<RunnerPrompts.Line> history) {
        begin(job);
        clearStates(job);
        try {
            prepareFolder(job);
            job.check();
            deliver(job, bubble, job.request, job.requestFiles, null, history, 0);
            wrapUp(job);
        } catch (AgentBackend.Stopped stopped) {
            // stop() already reported it; an interrupt is reported once the job has wound down.
            if (job.interrupted) interrupted(job);
        }
    }

    private void wrapUp(Job job) {
        for (String id : job.participants) if (!job.failed.contains(id)) done(job, id);
        long seconds = Math.round(System.nanoTime() / 1e9 - job.started);
        String duration = seconds >= 60 ? seconds / 60 + "m " + seconds % 60 + "s" : seconds + "s";
        int failures = job.failures.get();
        int answered = job.answered.get();
        String questions = answered == 0 ? "" : " · " + answered + (answered == 1 ? " question answered" : " questions answered");
        String headline = failures == 0 ? "Run complete in " + duration + questions + "." : "Run ended in " + duration + " with " + failures + (failures == 1 ? " failed turn" : " failed turns") + questions + ".";
        say(job, job.threadKey, "system", headline + " " + whereChanges(job, true), Conversations.Kind.SYSTEM);
        finish(job, failures == 0 ? "Complete" : "Run ended");
    }

    /**
     * Runs a bubble's part of a job for {@code task} (with {@code taskFiles} attached) and returns the bubble's report, which
     * the caller posts to {@code from}: the bubble that assigned this job (for a shared bubble, whichever of its controllers
     * did), or the user when null. {@code depth} counts the hand-offs above this one.
     */
    private Reported deliver(Job job, RunnerHost.Bubble bubble, String task, List<Attachments.Attachment> taskFiles, RunnerHost.Bubble from,
                             List<RunnerPrompts.Line> history, int depth) throws AgentBackend.Stopped {
        job.check();
        RunnerHost.Snapshot team = job.team;
        String key = Conversations.bubbleKey(bubble.id());
        if (depth > 16) return new Reported("“" + bubble.name() + "” is nested too deeply; the job was not delivered.", List.of());
        List<Team.Agent> members = team.members(bubble);
        List<RunnerHost.Bubble> children = team.children(bubble);
        if (members.isEmpty()) {
            say(job, key, "system", "“" + bubble.name() + "” has no members, so the job was skipped.", Conversations.Kind.SYSTEM);
            job.failures.incrementAndGet();
            return new Reported("“" + bubble.name() + "” has no members; nothing was done.", List.of());
        }
        Team.Agent lead = members.getFirst();
        String assignedBy = from == null ? "the user" : "“" + from.name() + "”";
        String brief = job.withFiles(task, taskFiles);

        // A lone agent with nobody under it simply does the job.
        if (members.size() == 1 && children.isEmpty()) {
            Outcome done = work(job, bubble, lead, task, taskFiles, assignedBy, key);
            return done == null ? new Reported(lead.name() + " could not complete the job.", List.of()) : new Reported(done.text().strip(), done.files());
        }

        // 1. A meeting only when the request asks for one, or the lead does (it can answer MEETING instead of a plan).
        List<RunnerPrompts.Line> meeting = new ArrayList<>();
        int rounds = members.size() > 1 ? Math.max(0, team.rounds()) : 0;
        boolean met = rounds > 0 && RunnerPrompts.wantsDiscussion(task);
        if (met) meet(job, bubble, members, brief, from, history, taskFiles, rounds, meeting);

        // 2. Decision.
        List<RunnerPrompts.Target> targets = targets(team, bubble, members, children);
        boolean offerMeeting = rounds > 0 && !met;
        List<String> planning = new ArrayList<>();
        Outcome plan = turn(job, bubble, lead, AgentBackend.Purpose.DECIDE, key, "Thinking", "Deciding who does what", false, taskFiles,
                a -> RunnerPrompts.decide(job.context(), bubble, a, brief, from, history, meeting, targets, offerMeeting));
        if (plan != null && offerMeeting && RunnerPrompts.asksForMeeting(plan.text())) {
            planning.addAll(plan.processes());
            meet(job, bubble, members, brief, from, history, taskFiles, rounds, meeting);
            plan = turn(job, bubble, plan.by(), AgentBackend.Purpose.DECIDE, key, "Thinking", "Deciding who does what", false, taskFiles,
                    a -> RunnerPrompts.decide(job.context(), bubble, a, brief, from, history, meeting, targets, false));
        }
        List<RunnerPrompts.Assignment> parsed = plan == null ? List.of() : RunnerPrompts.parsePlan(plan.text(), targets);
        // A plan isn't posted itself: its turns go under the note saying what was assigned.
        if (plan != null) planning.addAll(plan.processes());
        if (plan != null && parsed.isEmpty()) {
            String previous = plan.text();
            Outcome retry = turn(job, bubble, plan.by(), AgentBackend.Purpose.DECIDE, key, "Thinking", "Restating the assignments", false, taskFiles,
                    a -> RunnerPrompts.decide(job.context(), bubble, a, brief, from, history, meeting, targets) + "\n\n" + RunnerPrompts.retry(targets, previous));
            if (retry != null) {
                parsed = RunnerPrompts.parsePlan(retry.text(), targets);
                planning.addAll(retry.processes());
            }
        }
        Team.Agent decider = plan != null ? plan.by() : lead;
        List<Planned> jobs = new ArrayList<>();
        for (RunnerPrompts.Assignment a : parsed) {
            // ATTACH lines inside a job's block attach those files to the job.
            Attachments.Shared shared = job.store == null ? new Attachments.Shared(a.job(), List.of()) : job.store.extract(a.job(), job.dir);
            List<Integer> after = new ArrayList<>();
            for (RunnerPrompts.Target d : a.after()) for (int i = 0; i < jobs.size(); i++) if (jobs.get(i).target().equals(d)) after.add(i);
            jobs.add(new Planned(a.target(), shared.text().strip(), shared.files(), after));
        }
        if (jobs.isEmpty()) {
            RunnerPrompts.Target self = targets.stream().filter(t -> !t.bubble() && t.id().equals(decider.id())).findFirst().orElse(new RunnerPrompts.Target("agent:" + decider.id(), decider.id(), decider.name(), false));
            say(job, key, "system", children.isEmpty()
                    ? "No assignments came back, so " + decider.name() + " will do the whole job."
                    : decider.name() + " didn't hand out any jobs, so " + decider.name() + " will implement the whole job directly.", Conversations.Kind.SYSTEM, List.of(), planning);
            planning = List.of();
            jobs.add(new Planned(self, task, taskFiles, List.of()));
        }

        // 3. Assignments, at the same time unless one waits for another.
        List<String> names = new ArrayList<>();
        for (Planned a : jobs) names.add(a.target().name());
        say(job, key, "system", bubble.name() + " assigned " + jobs.size() + (jobs.size() == 1 ? " job" : " jobs") + ": " + String.join(", ", names), Conversations.Kind.SYSTEM, List.of(), planning);
        for (Planned a : jobs) activity(job, decider.id(), "task", "Assigned “" + RunnerPrompts.headline(a.job(), 70) + "” to " + a.target().name(), null);
        Set<String> assigned = new HashSet<>();
        for (Planned a : jobs) if (!a.target().bubble()) assigned.add(a.target().id());
        for (Team.Agent m : members)
            if (!assigned.contains(m.id())) waiting(job, m.id(), m.id().equals(decider.id()) ? "Delegated" : "Waiting", "Waiting for " + String.join(", ", names));
        List<Result> results = runPlanned(job, bubble, members, decider, jobs, depth, key);

        // 4. Report back: one job's report goes up as it is; several get the lead's summary.
        job.check();
        Reported sent;
        if (results.size() == 1) {
            sent = results.getFirst().reported();
        } else {
            List<RunnerPrompts.Line> lines = new ArrayList<>();
            for (Result r : results) lines.add(r.line());
            Outcome report = turn(job, bubble, lead, AgentBackend.Purpose.REPORT, key, "Thinking", "Writing the report", false, List.of(),
                    a -> RunnerPrompts.report(job.context(), bubble, a, brief, from, lines));
            if (report != null) {
                sent = new Reported(report.text().strip(), report.files());
                say(job, key, report.by().id(), sent.text(), Conversations.Kind.REPORT, sent.files(), report.processes());
            } else {
                StringBuilder b = new StringBuilder();
                for (RunnerPrompts.Line r : lines) b.append(r.author()).append(": ").append(RunnerPrompts.headline(r.text(), 160)).append('\n');
                sent = new Reported(b.isEmpty() ? "Nothing was completed." : b.toString().strip(), List.of());
                say(job, key, "system", sent.text(), Conversations.Kind.REPORT);
            }
        }
        // Failed agents keep their reason; everyone else who took part is done, bystanders go idle.
        for (Team.Agent m : members) {
            if (job.failed.contains(m.id())) continue;
            if (job.participants.contains(m.id())) done(job, m.id()); else state(job, m.id(), null, null);
        }
        return sent;
    }

    private void meet(Job job, RunnerHost.Bubble bubble, List<Team.Agent> members, String brief, RunnerHost.Bubble from, List<RunnerPrompts.Line> history,
                      List<Attachments.Attachment> taskFiles, int rounds, List<RunnerPrompts.Line> meeting) throws AgentBackend.Stopped {
        String key = Conversations.bubbleKey(bubble.id());
        for (int round = 1; round <= rounds; round++) {
            for (Team.Agent member : members) {
                int r = round;
                List<RunnerPrompts.Line> sofar = List.copyOf(meeting);
                Outcome said = turn(job, bubble, member, AgentBackend.Purpose.DISCUSS, key, "Discussing", "In the " + bubble.name() + " meeting", false, taskFiles,
                        a -> RunnerPrompts.discuss(job.context(), bubble, a, brief, from, history, sofar, r, rounds));
                if (said == null) continue;
                say(job, key, said.by().id(), said.text().strip(), Conversations.Kind.TEXT, said.files(), said.processes());
                meeting.add(new RunnerPrompts.Line(said.by().name(), job.withFiles(said.text().strip(), said.files())));
                waiting(job, said.by().id(), "Waiting", "In the " + bubble.name() + " meeting");
            }
        }
    }

    /**
     * Runs a plan's jobs: each starts once the jobs it waits for have finished (with their results appended to its text),
     * so independent jobs run at the same time. Returns the results in plan order.
     */
    private List<Result> runPlanned(Job job, RunnerHost.Bubble bubble, List<Team.Agent> members, Team.Agent decider, List<Planned> jobs, int depth, String key) throws AgentBackend.Stopped {
        if (jobs.size() == 1) return List.of(runOne(job, bubble, decider, jobs.getFirst(), List.of(), depth, key));
        List<CompletableFuture<Result>> futures = new ArrayList<>();
        for (Planned planned : jobs) {
            List<CompletableFuture<Result>> waitsFor = new ArrayList<>();
            for (int i : planned.after()) waitsFor.add(futures.get(i));
            CompletableFuture<Result> future = new CompletableFuture<>();
            futures.add(future);
            Thread.ofVirtual().name("pointbridge-job-" + job.id + "-" + planned.target().name()).start(() -> {
                try {
                    List<RunnerPrompts.Line> earlier = new ArrayList<>();
                    for (CompletableFuture<Result> d : waitsFor) earlier.add(d.join().line());
                    job.check();
                    future.complete(runOne(job, bubble, decider, planned, earlier, depth, key));
                } catch (Throwable e) {
                    future.completeExceptionally(e instanceof CompletionException && e.getCause() != null ? e.getCause() : e);
                }
            });
        }
        List<Result> results = new ArrayList<>();
        AgentBackend.Stopped stopped = null;
        RuntimeException crashed = null;
        for (CompletableFuture<Result> future : futures) {
            try {
                results.add(future.join());
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof AgentBackend.Stopped s) stopped = s;
                else if (cause instanceof RuntimeException r) crashed = r;
                else crashed = new IllegalStateException(cause);
            }
        }
        if (stopped != null) throw stopped;
        if (crashed != null) throw crashed;
        return results;
    }

    private Result runOne(Job job, RunnerHost.Bubble bubble, Team.Agent decider, Planned a, List<RunnerPrompts.Line> earlier, int depth, String key) throws AgentBackend.Stopped {
        job.check();
        RunnerHost.Snapshot team = job.team;
        String text = RunnerPrompts.withEarlier(a.job(), earlier);
        if (a.target().bubble()) {
            RunnerHost.Bubble child = team.bubble(a.target().id());
            if (child == null) {
                String gone = "“" + a.target().name() + "” no longer exists; its job was skipped.";
                return new Result(new RunnerPrompts.Line(a.target().name() + " (bubble)", gone), new Reported(gone, List.of()));
            }
            say(job, Conversations.bubbleKey(child.id()), "bubble:" + bubble.id(), text, Conversations.Kind.TASK, a.files());
            Reported report = deliver(job, child, text, a.files(), bubble, List.of(), depth + 1);
            say(job, key, "bubble:" + child.id(), report.text(), Conversations.Kind.REPORT, report.files());
            return new Result(new RunnerPrompts.Line(child.name() + " (bubble)", job.withFiles(report.text(), report.files())), report);
        }
        Team.Agent worker = team.agent(a.target().id());
        if (worker == null) {
            String gone = a.target().name() + " no longer exists; its job was skipped.";
            return new Result(new RunnerPrompts.Line(a.target().name(), gone), new Reported(gone, List.of()));
        }
        Outcome done = work(job, bubble, worker, text, a.files(), decider.id().equals(worker.id()) ? "yourself (as lead of “" + bubble.name() + "”)" : decider.name() + " (lead of “" + bubble.name() + "”)", key);
        if (done == null) {
            String failed = "Failed: the job was not completed.";
            return new Result(new RunnerPrompts.Line(worker.name(), failed), new Reported(worker.name() + " could not complete the job.", List.of()));
        }
        return new Result(new RunnerPrompts.Line(done.by().name(), job.withFiles(done.text().strip(), done.files())), new Reported(done.text().strip(), done.files()));
    }

    /** The team as it is now, for who may ask whom (the job's own snapshot when the workspace can't say). */
    private RunnerHost.Snapshot live(Job job) {
        RunnerHost.Snapshot live = host.live();
        return live == null ? job.team : live;
    }

    /** The ask block for an agent's work or chat prompt ("" when it may ask nobody or its script can't be written). */
    private String askBlock(RunnerHost.Snapshot live, Team.Agent agent) {
        try {
            return RunnerPrompts.askBlock(live, agent, HelpDesk.script(agent));
        } catch (IOException e) {
            return "";
        }
    }

    private Outcome work(Job job, RunnerHost.Bubble bubble, Team.Agent agent, String task, List<Attachments.Attachment> files, String assignedBy, String key) throws AgentBackend.Stopped {
        // A work turn the user stopped continues in the same CLI session, told it was cut short: that is what the chat's
        // "send a message to continue" note promises, and it is the difference between resuming an Opus turn and paying to
        // rebuild its whole context. A job that follows a finished one starts fresh, as before.
        loadSessions(job.team.storage());
        String slot = sessionKey(chat(job.team, key), agent.id());
        boolean afterInterrupt = interruptedChats.remove(slot);
        if (afterInterrupt) {
            String session = chatSessions.get(slot);
            if (session != null) job.sessions.putIfAbsent(agent.id(), session);
        }
        Outcome done = turn(job, bubble, agent, AgentBackend.Purpose.WORK, key, "Working", "Starting on the job", true, files,
                a -> (afterInterrupt ? RunnerPrompts.INTERRUPTED + "\n\n" : "")
                        // A native agent is spoken to, not briefed: the job arrives in its chat the way the user would type it.
                        + (a.nativeClaude() ? RunnerPrompts.handedOver(job.withFiles(task, files), assignedBy)
                        : RunnerPrompts.work(job.context(), bubble, a, job.withFiles(task, files), assignedBy, askBlock(live(job), a))));
        if (done != null) {
            say(job, key, done.by().id(), done.text().strip(), Conversations.Kind.REPORT, done.files(), done.processes());
            activity(job, done.by().id(), "report", RunnerPrompts.headline(done.text(), 140), null);
            state(job, done.by().id(), "Done", "Finished: " + RunnerPrompts.headline(done.text(), 60));
        }
        return done;
    }

    static List<RunnerPrompts.Target> targets(RunnerHost.Snapshot team, RunnerHost.Bubble bubble, List<Team.Agent> members, List<RunnerHost.Bubble> children) {
        List<RunnerPrompts.Target> out = new ArrayList<>();
        for (RunnerHost.Bubble child : children) out.add(new RunnerPrompts.Target("bubble:" + child.id(), child.id(), child.name(), true));
        for (Team.Agent m : members) out.add(new RunnerPrompts.Target("agent:" + m.id(), m.id(), m.name(), false));
        return out;
    }

    // ── Turns and quota hand-off ──────────────────────────────────────────

    /**
     * Runs one turn: waits in line for the agent (and a process slot), then builds the prompt (so it sees what happened
     * meanwhile) and runs it. When the agent hits a usage limit (now or earlier in this job) the turn goes once to a
     * teammate, preferring another provider. Returns null when the turn failed, or was stopped on its own (Stop on the
     * agent: the job carries on without it). {@code files} is read after the prompt is built.
     */
    private Outcome turn(Job job, RunnerHost.Bubble bubble, Team.Agent agent, AgentBackend.Purpose purpose, String threadKey,
                         String status, String doing, boolean canEdit, List<Attachments.Attachment> files, Function<Team.Agent, String> prompt) throws AgentBackend.Stopped {
        return turn(job, bubble, agent, purpose, threadKey, status, doing, canEdit, files, prompt, null);
    }

    /**
     * {@code continued}, when given, is the prompt for a turn that continues the agent's session (the CLI already has the
     * conversation, so it only needs what's new); {@code prompt} is then the one for a fresh session.
     */
    private Outcome turn(Job job, RunnerHost.Bubble bubble, Team.Agent agent, AgentBackend.Purpose purpose, String threadKey,
                         String status, String doing, boolean canEdit, List<Attachments.Attachment> files, Function<Team.Agent, String> prompt,
                         Function<Team.Agent, String> continued) throws AgentBackend.Stopped {
        Team.Agent who = agent;
        boolean handedOff = false;
        while (true) {
            job.check();
            if (job.limited.contains(who.id())) {
                // No turn runs, so the notes and the hand-off row don't belong to an earlier turn of this agent.
                job.lastProcess.remove(who.id());
                Team.Agent next = handedOff ? null : substitute(job, bubble, who);
                if (next == null) return limitFailure(job, who, threadKey, null);
                handoff(job, who, next, threadKey, "is out of quota", null);
                who = next;
                handedOff = true;
                continue;
            }
            Team.Agent actor = who;
            AgentBackend.Cancel cancel = new AgentBackend.Cancel();
            Runnable unlink = job.cancel.onCancel(cancel::cancel);
            job.turns.put(cancel, actor.id());
            Gate.Lease leave;
            try {
                leave = gate.enter(actor, job, cancel);
            } catch (AgentBackend.Stopped e) {
                job.turns.remove(cancel);
                unlink.run();
                if (job.cancel.cancelled() || job.interrupted) throw e;
                say(job, threadKey, "system", "Stopped " + actor.name() + " before its turn started.", Conversations.Kind.SYSTEM);
                return null;
            }
            try {
                job.participants.add(actor.id());
                Path dir = job.dir == null ? job.team.project() : job.dir;
                String resume = job.sessions.get(actor.id());
                String text = prompt.apply(actor);
                AgentBackend.Turn t = resume != null && continued != null
                        ? new AgentBackend.Turn(actor, purpose, system(actor, purpose), continued.apply(actor), dir, canEdit, readDir(job), images(job, files), resume, text)
                        : new AgentBackend.Turn(actor, purpose, system(actor, purpose), text, dir, canEdit, readDir(job), images(job, files), resume);
                AgentBackend.Turn asked = budgeted(t, host.budget());
                t = tuned(job, t);
                // The router's difficulty lowered this agent's own effort: say so in the turn, so a short answer from an
                // agent the user pays ultracode for is never a mystery.
                boolean capped = t.effortOverride() != null && !t.effortOverride().equals(asked.effortOverride());
                state(job, actor.id(), status, doing);
                typing(job, threadKey, actor.id(), true);
                output(job, actor.id(), "── " + actor.name() + " · " + actor.provider() + " ──\n");
                String process = startProcess(job, threadKey, actor, purpose, doing);
                if (capped) host.processStep(process, "warn", "Thinking at " + t.effortOverride() + " — the router called this "
                        + job.difficulty, null, null, null);
                if (t.conversational()) job.conversational.put(process, actor.id());
                // Work and chat turns may ask agents in connected bubbles for help while they run.
                Runnable closeAsks = t.conversational() ? helpDesk.open(new HelpDesk.Askable(job, actor, process, threadKey, leave, cancel)) : () -> { };
                try {
                    String reply;
                    boolean[] cutShort = {false};
                    try {
                        try {
                            reply = backend.run(t, listener(job, actor, status, process, threadKey), cancel);
                        } catch (AgentBackend.Interrupted | AgentBackend.Stopped e) {
                            // Only a Stop of any kind makes the next turn hear RunnerPrompts.INTERRUPTED, which names the
                            // user. A crash, an empty reply or a usage limit ended the turn too, but the user did nothing.
                            cutShort[0] = true;
                            throw e;
                        }
                    } finally {
                        // However a chat turn ended — a reply, an interrupt, a force stop, a crash — the chat keeps the
                        // session it ran, so the next message continues it rather than paying to rebuild the context. A work
                        // turn only leaves its session behind when the user cut it short, which is what the chat's "send a
                        // message to continue" note promises; a job that finished still starts the next one fresh.
                        if (purpose == AgentBackend.Purpose.CHAT || (purpose == AgentBackend.Purpose.WORK && cutShort[0])) {
                            String slot = sessionKey(chat(job.team, threadKey), actor.id());
                            if (job.sessions.get(actor.id()) != null) chatSessions.put(slot, job.sessions.get(actor.id()));
                            if (cutShort[0]) interruptedChats.add(slot);
                            saveSessions();
                        }
                    }
                    if (reply == null || reply.isBlank()) throw new IOException("returned an empty reply");
                    job.failed.remove(actor.id());
                    if (purpose == AgentBackend.Purpose.WORK || purpose == AgentBackend.Purpose.CHAT || purpose == AgentBackend.Purpose.REPORT) lastReply.put(actor.id(), CliAgent.clip(reply, 1500));
                    endProcess(job, process, AgentProcess.Status.DONE);
                    // A plan's ATTACH lines belong to the jobs they sit in, so plans are read whole (see deliver).
                    if (job.store == null || purpose == AgentBackend.Purpose.DECIDE || purpose == AgentBackend.Purpose.ROUTE) return new Outcome(actor, reply, List.of(), process);
                    Attachments.Shared shared = job.store.extract(reply, dir);
                    if (shared.text().isBlank() && shared.files().isEmpty()) return new Outcome(actor, reply, List.of(), process);
                    return new Outcome(actor, shared.text(), shared.files(), process);
                } catch (AgentBackend.Interrupted e) {
                    if (job.stopped) throw new AgentBackend.Stopped();
                    // interruptedChats was recorded by the finally above, whatever ended the turn.
                    if (job.interrupted) {
                        // The whole job was interrupted: interrupted(job) ends this turn's process with the others and says so once.
                        state(job, actor.id(), "Interrupted", null);
                        throw new AgentBackend.Stopped();
                    }
                    // Only this agent's turn: it ends keeping its session, the job goes on.
                    endProcess(job, process, AgentProcess.Status.INTERRUPTED);
                    state(job, actor.id(), "Interrupted", null);
                    say(job, threadKey, "system", "Interrupted " + actor.name() + "'s turn.", Conversations.Kind.SYSTEM, List.of(), List.of(process));
                    return null;
                } catch (AgentBackend.Stopped e) {
                    if (job.stopped || job.cancel.cancelled() || job.interrupted) throw e;
                    // Stopped on its own: this turn ends, the job goes on.
                    endProcess(job, process, AgentProcess.Status.STOPPED);
                    state(job, actor.id(), "Stopped", null);
                    say(job, threadKey, "system", "Stopped " + actor.name() + "'s turn.", Conversations.Kind.SYSTEM, List.of(), List.of(process));
                    return null;
                } catch (AgentBackend.LimitReached e) {
                    if (job.stopped) throw new AgentBackend.Stopped();
                    job.limited.add(actor.id());
                    activity(job, actor.id(), "error", CliAgent.clip(e.getMessage(), 160), null, e.getMessage(), null);
                    Team.Agent next = handedOff ? null : substitute(job, bubble, actor);
                    if (next == null) {
                        endProcess(job, process, AgentProcess.Status.FAILED);
                        return limitFailure(job, actor, threadKey, process);
                    }
                    state(job, actor.id(), "Failed", "Usage limit reached");
                    job.failed.add(actor.id());
                    endProcess(job, process, AgentProcess.Status.HANDED_OFF);
                    handoff(job, actor, next, threadKey, "hit its usage limit", process);
                    who = next;
                    handedOff = true;
                } catch (Exception e) {
                    if (job.stopped || job.cancel.cancelled() || job.interrupted) throw new AgentBackend.Stopped();
                    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    job.failures.incrementAndGet();
                    job.failed.add(actor.id());
                    state(job, actor.id(), "Failed", CliAgent.clip(message, 80));
                    activity(job, actor.id(), "error", CliAgent.clip(message, 200), null, message, null);
                    endProcess(job, process, AgentProcess.Status.FAILED);
                    say(job, threadKey, "system", actor.name() + " failed: " + CliAgent.clip(message, 300), Conversations.Kind.SYSTEM, List.of(), List.of(process));
                    return null;
                } finally {
                    closeAsks.run();
                    job.conversational.remove(process);
                    typing(job, threadKey, actor.id(), false);
                }
            } finally {
                leave.run();
                job.turns.remove(cancel);
                unlink.run();
            }
        }
    }

    /** The attachment store, for CLIs that must be allowed to read it; null until something has been attached. */
    static Path readDir(Job job) {
        return job.store != null && Files.isDirectory(job.store.root) ? job.store.root : null;
    }

    private static List<Path> images(Job job, List<Attachments.Attachment> files) {
        if (job.store == null || files == null) return List.of();
        List<Path> out = new ArrayList<>();
        for (Attachments.Attachment a : files) if (a.image()) out.add(job.store.path(a));
        return out;
    }

    private Outcome limitFailure(Job job, Team.Agent agent, String threadKey, String process) {
        job.failures.incrementAndGet();
        job.failed.add(agent.id());
        state(job, agent.id(), "Failed", "Usage limit reached");
        say(job, threadKey, "system", label(agent) + " hit its usage limit and no teammate could take over — skipping this turn.", Conversations.Kind.SYSTEM,
                List.of(), process == null ? List.of() : List.of(process));
        return null;
    }

    private void handoff(Job job, Team.Agent from, Team.Agent to, String threadKey, String why, String process) {
        say(job, threadKey, "system", label(from) + " " + why + " — handing the turn to " + label(to), Conversations.Kind.SYSTEM,
                List.of(), process == null ? List.of() : List.of(process));
        activity(job, from.id(), "handoff", "Handed the turn to " + to.name() + " (usage limit)", null);
    }

    /** A teammate in the same bubble on another provider, else any available teammate. */
    static Team.Agent substitute(RunnerHost.Snapshot team, RunnerHost.Bubble bubble, Team.Agent agent, Set<String> limited) {
        if (bubble == null) return null;
        Team.Agent fallback = null;
        for (Team.Agent m : team.members(bubble)) {
            if (m.id().equals(agent.id()) || limited.contains(m.id())) continue;
            if (!m.provider().equals(agent.provider())) return m;
            if (fallback == null) fallback = m;
        }
        return fallback;
    }

    private Team.Agent substitute(Job job, RunnerHost.Bubble bubble, Team.Agent agent) {
        return substitute(job.team, bubble == null ? job.team.groupOf(agent.id()) : bubble, agent, job.limited);
    }

    static String label(Team.Agent a) {
        Providers.Provider known = Providers.byId(a.provider());
        String provider = known == null ? Icons.providerLabel(a.provider()) : known.shortLabel();
        return provider + " (" + a.name() + ")";
    }

    /**
     * The rules a turn runs under. A native Claude agent gets none in its chat and work turns: no role, no Pointbridge
     * rules, nothing appended to the system prompt, so the CLI behaves exactly as it does in a terminal. Its coordination
     * turns (planning for a team, reports) still get them, because those speak Pointbridge's TASK and report protocol.
     */
    private static String system(Team.Agent actor, AgentBackend.Purpose purpose) {
        return actor.nativeClaude() && purpose.conversational() ? null : RunnerPrompts.system(actor);
    }

    private AgentBackend.Listener listener(Job job, Team.Agent agent, String status, String process, String threadKey) {
        return new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { TeamRunner.this.activity(job, agent.id(), kind, detail, path, null, null); }
            @Override public void step(String kind, String detail, String path, String text, String call) { TeamRunner.this.activity(job, agent.id(), kind, detail, path, text, call); }
            @Override public void result(String call, String output, Integer exit, boolean failed) {
                synchronized (job) {
                    if (job.stopped) return;
                    host.processResult(process, call, output, exit, failed);
                    String copy = job.mirrors.get(process);
                    if (copy != null) host.processResult(copy, call, output, exit, failed);
                }
            }
            @Override public void doing(String text) { state(job, agent.id(), status, text); }
            @Override public void output(String chunk) { TeamRunner.this.output(job, agent.id(), chunk); }
            @Override public void session(String id) { if (id != null && !id.isBlank()) job.sessions.put(agent.id(), id); }
            @Override public void note(String text) { if (text != null && !text.isBlank()) say(job, threadKey, "system", text.strip(), Conversations.Kind.SYSTEM); }
            @Override public void limits(int five, int seven, long resetsAt) { host.limits(five, seven, resetsAt); }
            @Override public void harness(AgentBackend.Harness h) { TeamRunner.this.harness(job, agent, threadKey, h); }
            @Override public boolean permission(AgentBackend.Permission p, AgentBackend.Decision decide) {
                String chatKey = chat(job.team, threadKey);
                if (allowedAlways.contains(chatKey + "|" + p.tool())) {
                    TeamRunner.this.activity(job, agent.id(), "ask", "Allowed " + p.tool() + " (always in this chat)", null, p.detail(), null);
                    decide.made(true, false, null);
                    return true;
                }
                return helpDesk.permission(agent.id(), p, (allow, always, reason) -> {
                    if (allow && always) allowedAlways.add(chatKey + "|" + p.tool());
                    decide.made(allow, always, reason);
                });
            }
            // What the agent says while its turn keeps running (a workflow still goes) is posted at once; the final reply holds the process.
            @Override public void interim(String text) { if (text != null && !text.isBlank()) say(job, threadKey, agent.id(), text.strip(), Conversations.Kind.TEXT); }
        };
    }

    /** What a native agent's CLI loaded, or null: the phone and the desktop show it beside the agent. */
    @Override public AgentBackend.Harness harness(String agentId) { return harnesses.get(agentId); }

    /**
     * A native session reported what it loaded. Kept for the snapshot, and said once per conversation in the chat, so the
     * session's memory, skills and MCP servers are visible rather than guessed at.
     */
    private void harness(Job job, Team.Agent agent, String threadKey, AgentBackend.Harness h) {
        if (h == null || !agent.nativeClaude()) return;
        harnesses.put(agent.id(), h);
        host.harnessChanged(agent.id());
        String id = h.sessionId();
        if (id == null || id.isBlank() || !harnessShown.add(agent.id() + "|" + id)) return;
        List<String> parts = new ArrayList<>();
        if (h.model() != null && !h.model().isBlank()) parts.add(h.model());
        if (!h.skills().isEmpty()) parts.add(h.skills().size() + (h.skills().size() == 1 ? " skill" : " skills"));
        if (!h.commands().isEmpty()) parts.add(h.commands().size() + " commands");
        if (!h.mcpServers().isEmpty()) parts.add("MCP: " + String.join(", ", h.mcpServers()));
        if (!h.plugins().isEmpty()) parts.add(h.plugins().size() + (h.plugins().size() == 1 ? " plugin" : " plugins"));
        if (h.memoryDir() != null && !h.memoryDir().isBlank()) parts.add("memory on");
        say(job, threadKey, "system", agent.name() + " is a Claude Code session of its own" + (parts.isEmpty() ? "." : ": " + String.join(" · ", parts) + "."),
                Conversations.Kind.SYSTEM);
    }

    /** Starts the process of a turn in {@code threadKey}; returns its id. */
    private String startProcess(Job job, String threadKey, Team.Agent actor, AgentBackend.Purpose purpose, String label) {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        synchronized (job) {
            if (job.stopped) return id;
            job.lastProcess.put(actor.id(), id);
            job.runningProcesses.put(id, threadKey);
            job.unattached.put(id, threadKey);
            host.processStart(id, threadKey, actor.id(), purpose.name().toLowerCase(Locale.ROOT), label);
            String copyKey = mirrorKey(job, threadKey);
            if (copyKey != null) {
                String copy = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                job.mirrors.put(id, copy);
                host.processStart(copy, copyKey, actor.id(), purpose.name().toLowerCase(Locale.ROOT), label);
            }
        }
        return id;
    }

    /** Where a turn or message in {@code key} is copied to: the job's routed-from chat, unless that's the same chat. */
    private String mirrorKey(Job job, String key) {
        String mirror = job.mirror;
        if (mirror == null || key == null) return null;
        return chat(job.team, mirror).equals(chat(job.team, key)) ? null : mirror;
    }

    /** The chat a thread key shows in, from the job's snapshot (a one-member bubble's thread is its agent's chat), without asking the UI thread. */
    static String chat(RunnerHost.Snapshot team, String key) {
        if (key == null || !Conversations.isBubble(key)) return key;
        RunnerHost.Bubble b = team.bubble(Conversations.targetId(key));
        return b != null && b.members().size() == 1 ? Conversations.agentKey(b.members().getFirst()) : key;
    }

    private void endProcess(Job job, String id, AgentProcess.Status status) {
        synchronized (job) {
            if (job.runningProcesses.remove(id) != null && !job.stopped) {
                host.processEnd(id, status);
                String copy = job.mirrors.get(id);
                if (copy != null) host.processEnd(copy, status);
            }
        }
    }

    // ── Run folder ────────────────────────────────────────────────────────

    private void prepareFolder(Job job) {
        Path project = job.team.project();
        job.dir = project;
        job.isolated = false;
        String why = null;
        if (!job.team.isolate()) {
            why = "Isolated runs are off, so agents work directly in the project folder.";
        } else if (git(project, "rev-parse", "--is-inside-work-tree").code() != 0) {
            why = "The project folder isn't a git repository, so agents work in it directly. Run `git init` and commit once to enable isolated runs.";
        } else if (git(project, "rev-parse", "--verify", "HEAD").code() != 0) {
            why = "This repository has no commits yet, so Pointbridge can't create an isolated worktree — agents work directly in the project folder. Commit once to enable isolated runs.";
        } else {
            boolean dirty = !git(project, "status", "--porcelain", "--untracked-files=no").output().isBlank();
            String runId = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + UUID.randomUUID().toString().substring(0, 4);
            Path runDir = job.team.storage().resolve("runs").resolve(runId);
            Path worktree = runDir.resolve("worktree");
            try {
                Files.createDirectories(runDir);
                Files.writeString(runDir.resolve("request.txt"), job.request, StandardCharsets.UTF_8);
            } catch (IOException e) {
                why = "Couldn't create " + runDir + " (" + e.getMessage() + "), so agents work directly in the project folder.";
            }
            if (why == null) {
                Git add = git(project, "worktree", "add", "-b", "pointbridge/" + runId, worktree.toString(), "HEAD");
                if (add.code() != 0) {
                    why = "Couldn't create a worktree (" + CliAgent.clip(add.output().strip(), 200) + "), so agents work directly in the project folder.";
                } else {
                    job.dir = worktree;
                    job.isolated = true;
                    job.runId = runId;
                    job.branch = "pointbridge/" + runId;
                    say(job, job.threadKey, "system", "Working in an isolated worktree on branch " + job.branch + "."
                            + (dirty ? " Uncommitted changes in the project folder aren't included." : ""), Conversations.Kind.SYSTEM);
                }
            }
        }
        if (why != null) say(job, job.threadKey, "system", why, Conversations.Kind.SYSTEM);
        runFolder(job, job.dir, job.isolated);
    }

    private String whereChanges(Job job, boolean countFiles) {
        Path dir = job.dir == null ? job.team.project() : job.dir;
        Git status = countFiles ? git(dir, "status", "--porcelain") : new Git(-1, "");
        String count = "";
        if (status.code() == 0) {
            long n = status.output().lines().filter(l -> !l.isBlank()).count();
            count = n == 0 ? " (no files changed)" : " (" + n + (n == 1 ? " file" : " files") + " changed)";
        }
        if (job.isolated) return "Changes are in the worktree " + dir + " on branch " + job.branch + count + " — review them in Live → Changes.";
        return "Changes were made directly in the project folder" + count + ".";
    }

    record Git(int code, String output) {}

    static Git git(Path dir, String... args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        Collections.addAll(command, args);
        try {
            Process p = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
            p.getOutputStream().close();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); return new Git(-1, "git timed out"); }
            return new Git(p.exitValue(), new String(out, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new Git(-1, e.getMessage() == null ? "git unavailable" : e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Git(-1, "interrupted");
        }
    }

    // ── Host calls from the worker (suppressed once the job is stopped) ───

    private static List<RunnerPrompts.Line> lines(Job job, List<Conversations.Message> messages) {
        List<RunnerPrompts.Line> out = new ArrayList<>();
        for (Conversations.Message m : messages) {
            if (m.kind() == Conversations.Kind.SYSTEM) continue;
            out.add(new RunnerPrompts.Line(authorName(job.team, m.author()), job.withFiles(m.text(), m.attachments())));
        }
        return out;
    }

    static String authorName(RunnerHost.Snapshot team, String author) {
        if (author == null || author.equals("user")) return "User";
        if (author.equals("system")) return "Pointbridge";
        if (author.startsWith("bubble:")) {
            RunnerHost.Bubble b = team.bubble(author.substring(7));
            return (b == null ? "A bubble" : "“" + b.name() + "”") + " (bubble)";
        }
        Team.Agent a = team.agent(author);
        return a == null ? author : a.name();
    }

    private void say(Job job, String key, String author, String text, Conversations.Kind kind) {
        say(job, key, author, text, kind, List.of(), List.of());
    }

    private void say(Job job, String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) {
        say(job, key, author, text, kind, files, List.of());
    }

    /**
     * A message holding the turns {@code processes}. What the job says in its own chat also goes to the chat it was routed
     * from, holding the copies of those turns.
     */
    private void say(Job job, String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files, List<String> processes) {
        synchronized (job) {
            if (job.stopped) return;
            post(key, author, text, kind, files, processes);
            if (processes != null) processes.forEach(job.unattached::remove);
            String copyKey = job.mirror == null || !chat(job.team, key).equals(chat(job.team, job.threadKey)) ? null : mirrorKey(job, key);
            if (copyKey != null) {
                List<String> copies = new ArrayList<>();
                if (processes != null) for (String id : processes) if (job.mirrors.containsKey(id)) copies.add(job.mirrors.get(id));
                post(copyKey, author, text, kind, files, copies);
            }
        }
    }

    private void post(String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files, List<String> processes) {
        if (processes != null && !processes.isEmpty()) host.message(key, author, text, kind, files == null ? List.of() : files, processes);
        else if (files != null && !files.isEmpty()) host.message(key, author, text, kind, files);
        else host.message(key, author, text, kind);
    }

    /** Whether this job's statuses show on an agent: not while another job's turn has it. */
    private boolean shows(Job job, String agentId) {
        Object holder = gate.holder(agentId);
        return holder == null || holder == job;
    }

    private void state(Job job, String agentId, String status, String doing) {
        synchronized (job) {
            if (job.stopped) return;
            if (status == null || FINISHED.contains(status)) job.active.remove(agentId); else job.active.put(agentId, status);
            if (status == null) job.last.remove(agentId); else job.last.put(agentId, status);
            if (shows(job, agentId)) host.state(agentId, status, doing);
        }
    }

    /** Marks an agent Done unless it already is (keeping its "Finished: …" description). */
    private void done(Job job, String agentId) {
        if (!"Done".equals(job.last.get(agentId))) state(job, agentId, "Done", null);
    }

    /** A between-turns status that never hides an earlier failure (e.g. an agent out of quota). */
    private void waiting(Job job, String agentId, String status, String doing) {
        if (!job.failed.contains(agentId)) state(job, agentId, status, doing);
    }

    private void typing(Job job, String key, String agentId, boolean on) {
        if (key == null) return;
        synchronized (job) {
            if (job.stopped) return;
            if (on) job.typing.add(List.of(key, agentId)); else job.typing.remove(List.of(key, agentId));
            host.typing(key, agentId, on);
            String copyKey = chat(job.team, key).equals(chat(job.team, job.threadKey)) ? mirrorKey(job, key) : null;
            if (copyKey != null) {
                if (on) job.typing.add(List.of(copyKey, agentId)); else job.typing.remove(List.of(copyKey, agentId));
                host.typing(copyKey, agentId, on);
            }
        }
    }

    private void activity(Job job, String agentId, String kind, String detail, String path) { activity(job, agentId, kind, detail, path, null, null); }

    /** A Live row, which is also a step of the agent's latest turn in this job (with {@code text}, its full wording). */
    private void activity(Job job, String agentId, String kind, String detail, String path, String text, String call) {
        synchronized (job) {
            if (job.stopped) return;
            host.activity(agentId, kind, detail, path);
            String process = job.lastProcess.get(agentId);
            if (process != null) {
                host.processStep(process, kind, detail, path, text, call);
                String copy = job.mirrors.get(process);
                if (copy != null) host.processStep(copy, kind, detail, path, text, call);
            }
        }
    }

    private void output(Job job, String agentId, String chunk) {
        synchronized (job) { if (!job.stopped) host.output(agentId, chunk); }
    }

    /** Clears every agent's status for a new team run, unless other jobs are running (their agents keep theirs). */
    private void clearStates(Job job) {
        for (Job other : jobs) if (other != job && other.live()) return;
        synchronized (job) { if (!job.stopped) host.clearStates(); }
    }

    private void runFolder(Job job, Path dir, boolean isolated) {
        synchronized (job) { if (!job.stopped) host.runFolder(dir, isolated); }
    }

    // ── Workspace adapter ─────────────────────────────────────────────────

    /** Reads on the UI thread (a worker's read is handed to it and waited for); writes are posted to it. */
    static final class AppHost implements RunnerHost {
        private final GpuWorkspace app;
        private final Thread ui = Thread.currentThread();

        AppHost(GpuWorkspace app) { this.app = app; }

        @Override public Snapshot snapshot() {
            List<Bubble> bubbles = new ArrayList<>();
            for (BubbleLayout.Bubble b : app.layout.bubbles) {
                List<String> talk = new ArrayList<>();
                for (String id : b.parents) if (b.talk.contains(id)) talk.add(id);
                bubbles.add(new Bubble(b.id, b.name, List.copyOf(b.members), List.copyOf(b.parents), talk));
            }
            List<List<String>> peers = new ArrayList<>();
            for (String pair : app.layout.peers) {
                int bar = pair.indexOf('|');
                if (bar > 0) peers.add(List.of(pair.substring(0, bar), pair.substring(bar + 1)));
            }
            BubbleLayout.Bubble root = app.layout.root();
            return new Snapshot(List.copyOf(app.agents), List.copyOf(bubbles), root == null ? "" : root.id,
                    app.projectPath().toAbsolutePath().normalize(), app.storage, app.isolateRuns, app.discussionRounds, peers);
        }

        @Override public Snapshot live() {
            if (Thread.currentThread() == ui) return snapshot();
            CompletableFuture<Snapshot> result = new CompletableFuture<>();
            app.post(() -> {
                try { result.complete(snapshot()); } catch (RuntimeException e) { result.completeExceptionally(e); }
            });
            try {
                return result.get(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException | TimeoutException e) {
                return null;
            }
        }

        @Override public List<Conversations.Message> recent(String threadKey, int count) {
            if (Thread.currentThread() == ui) return read(threadKey, count);
            CompletableFuture<List<Conversations.Message>> result = new CompletableFuture<>();
            app.post(() -> {
                try { result.complete(read(threadKey, count)); } catch (RuntimeException e) { result.completeExceptionally(e); }
            });
            try {
                return result.get(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return List.of();
            } catch (ExecutionException | TimeoutException e) {
                return List.of();
            }
        }

        private List<Conversations.Message> read(String threadKey, int count) {
            Conversations.Thread thread = app.conversations.threads.get(app.chatKey(threadKey)); // a one-agent team's chat is its agent's
            if (thread == null) return List.of();
            List<Conversations.Message> all = thread.messages;
            return List.copyOf(all.subList(Math.max(0, all.size() - count), all.size()));
        }

        @Override public String chatKey(String key) { return app.chatKey(key); }

        @Override public void message(String threadKey, String author, String text, Conversations.Kind kind) {
            app.post(() -> app.postMessage(threadKey, author, text, kind));
        }

        @Override public void message(String threadKey, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) {
            app.post(() -> app.postMessage(threadKey, author, text, kind, files));
        }

        @Override public void message(String threadKey, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files, List<String> processes) {
            List<String> ids = List.copyOf(processes);
            app.post(() -> app.postMessage(threadKey, author, text, kind, files, app.processes.take(ids)));
        }

        @Override public void processStart(String id, String threadKey, String agentId, String purpose, String label) {
            long at = System.currentTimeMillis();
            app.post(() -> app.processes.start(id, threadKey, agentId, purpose, label, at));
        }

        @Override public void processStep(String id, String kind, String detail, String path, String text, String call) {
            long at = System.currentTimeMillis();
            app.post(() -> { app.processes.step(id, kind, detail, path, text, call, at); app.processChanged(id); });
        }

        @Override public void processResult(String id, String call, String output, Integer exit, boolean failed) {
            app.post(() -> { app.processes.result(id, call, output, exit, failed); app.processChanged(id); });
        }

        @Override public void processEnd(String id, AgentProcess.Status status) {
            long at = System.currentTimeMillis();
            app.post(() -> app.processes.end(id, status, at));
        }

        @Override public Attachments attachments() { return app.attachments; }

        @Override public void typing(String threadKey, String agentId, boolean on) {
            app.post(() -> {
                var typing = app.conversations.thread(app.chatKey(threadKey)).typing;
                if (on) typing.add(agentId); else typing.remove(agentId);
            });
        }

        @Override public void limits(int five, int seven, long resetsAt) { app.post(() -> app.setLimits(five, seven, resetsAt)); }

        @Override public boolean budget() { return app.budgetMode; }
        @Override public boolean effortFromDifficulty() { return app.effortFromDifficulty; }

        @Override public void state(String agentId, String status, String doing) {
            app.post(() -> {
                // Same status: only refresh the description so status badges don't re-animate.
                if (status != null && status.equals(app.statuses.get(agentId))) {
                    if (doing == null) app.doing.remove(agentId); else app.doing.put(agentId, doing);
                } else {
                    app.setAgentState(agentId, status, doing);
                }
            });
        }

        @Override public void clearStates() { app.post(app::clearAgentStates); }

        @Override public void activity(String agentId, String kind, String detail, String path) {
            app.post(() -> app.addActivity(agentId, kind, detail, path));
        }

        @Override public void output(String agentId, String chunk) { app.post(() -> app.appendOutput(agentId, chunk)); }

        @Override public void askChanged(Ask ask) { app.post(() -> app.askChanged(ask)); }

        @Override public void running(boolean running, String status) { app.post(() -> app.setRunning(running, status)); }

        @Override public void runFolder(Path dir, boolean isolated) {
            app.post(() -> {
                app.runDir = dir;
                app.runIsolated = isolated;
            });
        }
    }
}
