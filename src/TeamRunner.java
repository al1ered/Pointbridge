import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * The execution engine. A request to a bubble becomes a meeting: members discuss, the lead
 * assigns jobs to members and to the bubbles under it (recursively), workers implement, and
 * reports flow back up. Direct chats run one agent in the project folder. One job at a time,
 * on a virtual thread; every workspace change goes through {@link RunnerHost}, which posts to the
 * UI thread. When an agent's provider runs out of quota its turn is handed to a teammate.
 */
final class TeamRunner implements Execution {
    private static final Set<String> FINISHED = Set.of("Done", "Failed", "Stopped");

    private final RunnerHost host;
    private final AgentBackend backend;
    private final AtomicReference<Job> current = new AtomicReference<>();

    TeamRunner(GpuWorkspace app) { this(new AppHost(app), new CliAgent()); }

    TeamRunner(RunnerHost host, AgentBackend backend) {
        this.host = host;
        this.backend = backend;
    }

    /** One request from the user and everything it sets in motion. */
    private static final class Job {
        final String threadKey, request;
        /** Files the user attached to the request, and the store agents share files into (null: none). */
        final List<Attachments.Attachment> requestFiles;
        final Attachments store;
        final RunnerHost.Snapshot team;
        final boolean teamRun;
        final AgentBackend.Cancel cancel = new AgentBackend.Cancel();
        final double started = System.nanoTime() / 1e9;
        /** Agents with an unfinished status, for marking them Stopped. */
        final Map<String, String> active = new ConcurrentHashMap<>();
        /** Last status posted per agent. */
        final Map<String, String> last = new ConcurrentHashMap<>();
        final Set<String> participants = ConcurrentHashMap.newKeySet(), failed = ConcurrentHashMap.newKeySet(), limited = ConcurrentHashMap.newKeySet();
        final Set<List<String>> typing = ConcurrentHashMap.newKeySet();
        volatile boolean stopped;
        volatile Path dir;
        volatile boolean isolated;
        volatile String runId, branch;
        volatile Thread worker;
        int failures;

        Job(String threadKey, String request, List<Attachments.Attachment> requestFiles, Attachments store, RunnerHost.Snapshot team, boolean teamRun) {
            this.threadKey = threadKey;
            this.request = request;
            this.requestFiles = List.copyOf(requestFiles);
            this.store = store;
            this.team = team;
            this.teamRun = teamRun;
        }

        /** Text with the absolute paths of its files appended, as agents read it. */
        String withFiles(String text, List<Attachments.Attachment> files) { return RunnerPrompts.withFiles(text, files, store); }

        RunnerPrompts.Context context() { return new RunnerPrompts.Context(team, dir, isolated, withFiles(request, requestFiles)); }
    }

    /** A turn's reply with its ATTACH lines taken out, and the files they attached. */
    private record Outcome(Team.Agent by, String text, List<Attachments.Attachment> files) {}

    /** What a bubble sends back up: its report and the files attached to it. */
    private record Reported(String text, List<Attachments.Attachment> files) {}

    /** A job the lead handed out, with the files ATTACH lines inside its block attached. */
    private record Planned(RunnerPrompts.Target target, String job, List<Attachments.Attachment> files) {}

    // ── Execution ─────────────────────────────────────────────────────────

    @Override public boolean busy() {
        Job job = current.get();
        return job != null && !job.stopped;
    }

    @Override public void sendToBubble(String bubbleId, String text) { sendToBubble(bubbleId, text, List.of()); }

    @Override public void sendToAgent(String agentId, String text) { sendToAgent(agentId, text, List.of()); }

    @Override public void sendToBubble(String bubbleId, String text, List<Attachments.Attachment> attachments) {
        String key = Conversations.bubbleKey(bubbleId);
        List<Attachments.Attachment> files = attachments == null ? List.of() : List.copyOf(attachments);
        if ((text == null || text.isBlank()) && files.isEmpty()) return;
        String request = text == null ? "" : text.strip();
        RunnerHost.Snapshot team = host.snapshot();
        RunnerHost.Bubble bubble = team.bubble(bubbleId);
        if (bubble == null) { host.message(key, "system", "That bubble no longer exists.", Conversations.Kind.SYSTEM); return; }
        List<Conversations.Message> history = host.recent(key, 6);
        Job job = new Job(key, request, files, host.attachments(), team, true);
        if (!claim(job, key)) return;
        userMessage(key, request, files);
        start(job, () -> runTeam(job, bubble, lines(job, history)));
    }

    @Override public void sendToAgent(String agentId, String text, List<Attachments.Attachment> attachments) {
        String key = Conversations.agentKey(agentId);
        List<Attachments.Attachment> files = attachments == null ? List.of() : List.copyOf(attachments);
        if ((text == null || text.isBlank()) && files.isEmpty()) return;
        String request = text == null ? "" : text.strip();
        RunnerHost.Snapshot team = host.snapshot();
        Team.Agent agent = team.agent(agentId);
        if (agent == null) { host.message(key, "system", "That agent no longer exists.", Conversations.Kind.SYSTEM); return; }
        List<Conversations.Message> history = host.recent(key, RunnerPrompts.TRANSCRIPT);
        Job job = new Job(key, request, files, host.attachments(), team, false);
        if (!claim(job, key)) return;
        userMessage(key, request, files);
        start(job, () -> runChat(job, agent, lines(job, history)));
    }

    private void userMessage(String key, String text, List<Attachments.Attachment> files) {
        if (files.isEmpty()) host.message(key, "user", text, Conversations.Kind.TEXT);
        else host.message(key, "user", text, Conversations.Kind.TEXT, files);
    }

    @Override public void stop() {
        Job job = current.get();
        if (job == null || job.stopped) return;
        synchronized (job) {
            job.stopped = true;
            for (List<String> t : job.typing) host.typing(t.get(0), t.get(1), false);
            job.typing.clear();
            for (String id : job.active.keySet()) host.state(id, "Stopped", null);
            job.active.clear();
            String where = job.teamRun && job.dir != null ? " " + whereChanges(job, false) : "";
            host.message(job.threadKey, "system", "Stopped by you." + where, Conversations.Kind.SYSTEM);
            host.running(false, "Stopped");
        }
        job.cancel.cancel();
    }

    /** Waits for the worker of the current job to finish (tests). */
    boolean awaitIdle(long millis) throws InterruptedException {
        Job job = current.get();
        Thread worker = job == null ? null : job.worker;
        if (worker == null) return true;
        return worker.join(java.time.Duration.ofMillis(millis));
    }

    private boolean claim(Job job, String key) {
        while (true) {
            Job running = current.get();
            if (running != null && !running.stopped) {
                host.message(key, "system", "Another run is still in progress — wait for it to finish or stop it first.", Conversations.Kind.SYSTEM);
                return false;
            }
            if (current.compareAndSet(running, job)) return true;
        }
    }

    private void start(Job job, Runnable body) {
        job.worker = Thread.ofVirtual().name("pointbridge-run").unstarted(() -> {
            try {
                body.run();
            } catch (RuntimeException e) {
                say(job, job.threadKey, "system", "The run crashed: " + e, Conversations.Kind.SYSTEM);
                running(job, false, "Run ended");
            } finally {
                current.compareAndSet(job, null);
            }
        });
        job.worker.start();
    }

    // ── Direct chat ───────────────────────────────────────────────────────

    private void runChat(Job job, Team.Agent agent, List<RunnerPrompts.Line> history) {
        job.dir = job.team.project();
        running(job, true, "Running");
        String key = job.threadKey;
        try {
            RunnerHost.Bubble bubble = job.team.groupOf(agent.id());
            Outcome reply = turn(job, bubble, agent, AgentBackend.Purpose.CHAT, key, "Working", "Reading your message", true, job.requestFiles,
                    a -> RunnerPrompts.chat(job.context(), a, history, job.withFiles(job.request, job.requestFiles)));
            if (reply != null) {
                say(job, key, reply.by().id(), reply.text().strip(), Conversations.Kind.TEXT, reply.files());
                state(job, reply.by().id(), null, null);
            }
            running(job, false, reply == null ? "Run ended" : "Complete");
        } catch (AgentBackend.Stopped stopped) {
            // stop() already reported it.
        }
    }

    // ── Team run ──────────────────────────────────────────────────────────

    private void runTeam(Job job, RunnerHost.Bubble bubble, List<RunnerPrompts.Line> history) {
        running(job, true, "Running");
        clearStates(job);
        try {
            prepareFolder(job);
            job.cancel.check();
            deliver(job, bubble, job.request, job.requestFiles, null, history, 0);
            for (String id : job.participants) if (!job.failed.contains(id)) done(job, id);
            long seconds = Math.round(System.nanoTime() / 1e9 - job.started);
            String duration = seconds >= 60 ? seconds / 60 + "m " + seconds % 60 + "s" : seconds + "s";
            String headline = job.failures == 0 ? "Run complete in " + duration + "." : "Run ended in " + duration + " with " + job.failures + (job.failures == 1 ? " failed turn." : " failed turns.");
            say(job, job.threadKey, "system", headline + " " + whereChanges(job, true), Conversations.Kind.SYSTEM);
            running(job, false, job.failures == 0 ? "Complete" : "Run ended");
        } catch (AgentBackend.Stopped stopped) {
            // stop() already reported it.
        }
    }

    /**
     * Runs a bubble meeting for {@code task} (with {@code taskFiles} attached) and returns the bubble's report, which the
     * caller posts to {@code from}: the bubble that assigned this job (for a shared bubble, whichever of its controllers
     * did), or the user when null. {@code depth} counts the hand-offs above this one.
     */
    private Reported deliver(Job job, RunnerHost.Bubble bubble, String task, List<Attachments.Attachment> taskFiles, RunnerHost.Bubble from,
                             List<RunnerPrompts.Line> history, int depth) throws AgentBackend.Stopped {
        job.cancel.check();
        RunnerHost.Snapshot team = job.team;
        String key = Conversations.bubbleKey(bubble.id());
        if (depth > 16) return new Reported("“" + bubble.name() + "” is nested too deeply; the job was not delivered.", List.of());
        List<Team.Agent> members = team.members(bubble);
        List<RunnerHost.Bubble> children = team.children(bubble);
        if (members.isEmpty()) {
            say(job, key, "system", "“" + bubble.name() + "” has no members, so the job was skipped.", Conversations.Kind.SYSTEM);
            job.failures++;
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

        // 1. Discussion.
        List<RunnerPrompts.Line> meeting = new ArrayList<>();
        int rounds = members.size() > 1 ? Math.max(0, team.rounds()) : 0;
        for (int round = 1; round <= rounds; round++) {
            for (Team.Agent member : members) {
                int r = round;
                List<RunnerPrompts.Line> sofar = List.copyOf(meeting);
                Outcome said = turn(job, bubble, member, AgentBackend.Purpose.DISCUSS, key, "Discussing", "In the " + bubble.name() + " meeting", false, taskFiles,
                        a -> RunnerPrompts.discuss(job.context(), bubble, a, brief, from, history, sofar, r, rounds));
                if (said == null) continue;
                say(job, key, said.by().id(), said.text().strip(), Conversations.Kind.TEXT, said.files());
                meeting.add(new RunnerPrompts.Line(said.by().name(), job.withFiles(said.text().strip(), said.files())));
                waiting(job, said.by().id(), "Waiting", "In the " + bubble.name() + " meeting");
            }
        }

        // 2. Decision.
        List<RunnerPrompts.Target> targets = targets(team, bubble, members, children);
        Outcome plan = turn(job, bubble, lead, AgentBackend.Purpose.DECIDE, key, "Thinking", "Deciding who does what", false, taskFiles,
                a -> RunnerPrompts.decide(job.context(), bubble, a, brief, from, history, meeting, targets));
        List<RunnerPrompts.Assignment> parsed = plan == null ? List.of() : RunnerPrompts.parsePlan(plan.text(), targets);
        if (plan != null && parsed.isEmpty()) {
            Outcome retry = turn(job, bubble, plan.by(), AgentBackend.Purpose.DECIDE, key, "Thinking", "Restating the assignments", false, taskFiles,
                    a -> RunnerPrompts.decide(job.context(), bubble, a, brief, from, history, meeting, targets) + "\n\n" + RunnerPrompts.retry(targets, plan.text()));
            if (retry != null) parsed = RunnerPrompts.parsePlan(retry.text(), targets);
        }
        Team.Agent decider = plan != null ? plan.by() : lead;
        List<Planned> jobs = new ArrayList<>();
        for (RunnerPrompts.Assignment a : parsed) {
            // ATTACH lines inside a job's block attach those files to the job.
            Attachments.Shared shared = job.store == null ? new Attachments.Shared(a.job(), List.of()) : job.store.extract(a.job(), job.dir);
            jobs.add(new Planned(a.target(), shared.text().strip(), shared.files()));
        }
        if (jobs.isEmpty()) {
            RunnerPrompts.Target self = targets.stream().filter(t -> !t.bubble() && t.id().equals(decider.id())).findFirst().orElse(new RunnerPrompts.Target("agent:" + decider.id(), decider.id(), decider.name(), false));
            say(job, key, "system", children.isEmpty()
                    ? "No assignments came back, so " + decider.name() + " will do the whole job."
                    : decider.name() + " didn't hand out any jobs, so " + decider.name() + " will implement the whole job directly.", Conversations.Kind.SYSTEM);
            jobs.add(new Planned(self, task, taskFiles));
        }

        // 3. Assignments, one after another.
        List<String> names = new ArrayList<>();
        for (Planned a : jobs) names.add(a.target().name());
        say(job, key, "system", bubble.name() + " assigned " + jobs.size() + (jobs.size() == 1 ? " job" : " jobs") + ": " + String.join(", ", names), Conversations.Kind.SYSTEM);
        for (Planned a : jobs) activity(job, decider.id(), "task", "Assigned “" + RunnerPrompts.headline(a.job(), 70) + "” to " + a.target().name(), null);

        List<RunnerPrompts.Line> results = new ArrayList<>();
        for (Planned a : jobs) {
            job.cancel.check();
            if (a.target().bubble()) {
                RunnerHost.Bubble child = team.bubble(a.target().id());
                if (child == null) continue;
                say(job, Conversations.bubbleKey(child.id()), "bubble:" + bubble.id(), a.job(), Conversations.Kind.TASK, a.files());
                for (Team.Agent m : members) waiting(job, m.id(), m.id().equals(decider.id()) ? "Delegated" : "Waiting", "Waiting for " + child.name());
                Reported report = deliver(job, child, a.job(), a.files(), bubble, List.of(), depth + 1);
                say(job, key, "bubble:" + child.id(), report.text(), Conversations.Kind.REPORT, report.files());
                results.add(new RunnerPrompts.Line(child.name() + " (bubble)", job.withFiles(report.text(), report.files())));
            } else {
                Team.Agent worker = team.agent(a.target().id());
                if (worker == null) continue;
                for (Team.Agent m : members) if (!m.id().equals(worker.id())) waiting(job, m.id(), m.id().equals(decider.id()) ? "Delegated" : "Waiting", "Waiting for " + worker.name());
                Outcome done = work(job, bubble, worker, a.job(), a.files(), decider.id().equals(worker.id()) ? "yourself (as lead of “" + bubble.name() + "”)" : decider.name() + " (lead of “" + bubble.name() + "”)", key);
                results.add(new RunnerPrompts.Line(done == null ? worker.name() : done.by().name(), done == null ? "Failed: the job was not completed." : job.withFiles(done.text().strip(), done.files())));
            }
        }

        // 4. Report back.
        job.cancel.check();
        Outcome report = turn(job, bubble, lead, AgentBackend.Purpose.REPORT, key, "Thinking", "Writing the report", false, List.of(),
                a -> RunnerPrompts.report(job.context(), bubble, a, brief, from, results));
        Reported sent;
        if (report != null) {
            sent = new Reported(report.text().strip(), report.files());
            say(job, key, report.by().id(), sent.text(), Conversations.Kind.REPORT, sent.files());
        } else {
            StringBuilder b = new StringBuilder();
            for (RunnerPrompts.Line r : results) b.append(r.author()).append(": ").append(RunnerPrompts.headline(r.text(), 160)).append('\n');
            sent = new Reported(b.isEmpty() ? "Nothing was completed." : b.toString().strip(), List.of());
            say(job, key, "system", sent.text(), Conversations.Kind.REPORT);
        }
        // Failed agents keep their reason; everyone else who took part is done, bystanders go idle.
        for (Team.Agent m : members) {
            if (job.failed.contains(m.id())) continue;
            if (job.participants.contains(m.id())) done(job, m.id()); else state(job, m.id(), null, null);
        }
        return sent;
    }

    private Outcome work(Job job, RunnerHost.Bubble bubble, Team.Agent agent, String task, List<Attachments.Attachment> files, String assignedBy, String key) throws AgentBackend.Stopped {
        Outcome done = turn(job, bubble, agent, AgentBackend.Purpose.WORK, key, "Working", "Starting on the job", true, files,
                a -> RunnerPrompts.work(job.context(), bubble, a, job.withFiles(task, files), assignedBy));
        if (done != null) {
            say(job, key, done.by().id(), done.text().strip(), Conversations.Kind.REPORT, done.files());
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
     * Runs one turn. When the agent hits a usage limit (now or earlier in this job) the turn goes
     * once to a teammate, preferring another provider. Returns null when the turn failed.
     */
    private Outcome turn(Job job, RunnerHost.Bubble bubble, Team.Agent agent, AgentBackend.Purpose purpose, String threadKey,
                         String status, String doing, boolean canEdit, List<Attachments.Attachment> files, Function<Team.Agent, String> prompt) throws AgentBackend.Stopped {
        Team.Agent who = agent;
        boolean handedOff = false;
        while (true) {
            job.cancel.check();
            if (job.limited.contains(who.id())) {
                Team.Agent next = handedOff ? null : substitute(job, bubble, who);
                if (next == null) return limitFailure(job, who, threadKey);
                handoff(job, who, next, threadKey, "is out of quota");
                who = next;
                handedOff = true;
                continue;
            }
            job.participants.add(who.id());
            Team.Agent actor = who;
            Path dir = job.dir == null ? job.team.project() : job.dir;
            AgentBackend.Turn t = new AgentBackend.Turn(actor, purpose, RunnerPrompts.system(actor), prompt.apply(actor), dir, canEdit, readDir(job), images(job, files));
            state(job, actor.id(), status, doing);
            typing(job, threadKey, actor.id(), true);
            output(job, actor.id(), "── " + actor.name() + " · " + actor.provider() + " ──\n");
            try {
                String text = backend.run(t, listener(job, actor, status), job.cancel);
                if (text == null || text.isBlank()) throw new IOException("returned an empty reply");
                job.failed.remove(actor.id());
                // A plan's ATTACH lines belong to the jobs they sit in, so plans are read whole (see deliver).
                if (job.store == null || purpose == AgentBackend.Purpose.DECIDE) return new Outcome(actor, text, List.of());
                Attachments.Shared shared = job.store.extract(text, dir);
                if (shared.text().isBlank() && shared.files().isEmpty()) return new Outcome(actor, text, List.of());
                return new Outcome(actor, shared.text(), shared.files());
            } catch (AgentBackend.Stopped e) {
                throw e;
            } catch (AgentBackend.LimitReached e) {
                if (job.stopped) throw new AgentBackend.Stopped();
                job.limited.add(actor.id());
                activity(job, actor.id(), "error", CliAgent.clip(e.getMessage(), 160), null);
                Team.Agent next = handedOff ? null : substitute(job, bubble, actor);
                if (next == null) return limitFailure(job, actor, threadKey);
                state(job, actor.id(), "Failed", "Usage limit reached");
                job.failed.add(actor.id());
                handoff(job, actor, next, threadKey, "hit its usage limit");
                who = next;
                handedOff = true;
            } catch (Exception e) {
                if (job.stopped || job.cancel.cancelled()) throw new AgentBackend.Stopped();
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                job.failures++;
                job.failed.add(actor.id());
                state(job, actor.id(), "Failed", CliAgent.clip(message, 80));
                activity(job, actor.id(), "error", CliAgent.clip(message, 200), null);
                say(job, threadKey, "system", actor.name() + " failed: " + CliAgent.clip(message, 300), Conversations.Kind.SYSTEM);
                return null;
            } finally {
                typing(job, threadKey, actor.id(), false);
            }
        }
    }

    /** The attachment store, for CLIs that must be allowed to read it; null until something has been attached. */
    private static Path readDir(Job job) {
        return job.store != null && Files.isDirectory(job.store.root) ? job.store.root : null;
    }

    private static List<Path> images(Job job, List<Attachments.Attachment> files) {
        if (job.store == null || files == null) return List.of();
        List<Path> out = new ArrayList<>();
        for (Attachments.Attachment a : files) if (a.image()) out.add(job.store.path(a));
        return out;
    }

    private Outcome limitFailure(Job job, Team.Agent agent, String threadKey) {
        job.failures++;
        job.failed.add(agent.id());
        state(job, agent.id(), "Failed", "Usage limit reached");
        say(job, threadKey, "system", label(agent) + " hit its usage limit and no teammate could take over — skipping this turn.", Conversations.Kind.SYSTEM);
        return null;
    }

    private void handoff(Job job, Team.Agent from, Team.Agent to, String threadKey, String why) {
        say(job, threadKey, "system", label(from) + " " + why + " — handing the turn to " + label(to), Conversations.Kind.SYSTEM);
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

    private AgentBackend.Listener listener(Job job, Team.Agent agent, String status) {
        return new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { TeamRunner.this.activity(job, agent.id(), kind, detail, path); }
            @Override public void doing(String text) { state(job, agent.id(), status, text); }
            @Override public void output(String chunk) { TeamRunner.this.output(job, agent.id(), chunk); }
        };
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
        synchronized (job) { if (!job.stopped) host.message(key, author, text, kind); }
    }

    private void say(Job job, String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) {
        if (files == null || files.isEmpty()) { say(job, key, author, text, kind); return; }
        synchronized (job) { if (!job.stopped) host.message(key, author, text, kind, files); }
    }

    private void state(Job job, String agentId, String status, String doing) {
        synchronized (job) {
            if (job.stopped) return;
            if (status == null || FINISHED.contains(status)) job.active.remove(agentId); else job.active.put(agentId, status);
            if (status == null) job.last.remove(agentId); else job.last.put(agentId, status);
            host.state(agentId, status, doing);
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
        }
    }

    private void activity(Job job, String agentId, String kind, String detail, String path) {
        synchronized (job) { if (!job.stopped) host.activity(agentId, kind, detail, path); }
    }

    private void output(Job job, String agentId, String chunk) {
        synchronized (job) { if (!job.stopped) host.output(agentId, chunk); }
    }

    private void running(Job job, boolean running, String status) {
        synchronized (job) { if (!job.stopped) host.running(running, status); }
    }

    private void clearStates(Job job) {
        synchronized (job) { if (!job.stopped) host.clearStates(); }
    }

    private void runFolder(Job job, Path dir, boolean isolated) {
        synchronized (job) { if (!job.stopped) host.runFolder(dir, isolated); }
    }

    // ── Workspace adapter ─────────────────────────────────────────────────

    /** Reads on the UI thread; writes are posted to it. */
    static final class AppHost implements RunnerHost {
        private final GpuWorkspace app;

        AppHost(GpuWorkspace app) { this.app = app; }

        @Override public Snapshot snapshot() {
            List<Bubble> bubbles = new ArrayList<>();
            for (BubbleLayout.Bubble b : app.layout.bubbles) bubbles.add(new Bubble(b.id, b.name, List.copyOf(b.members), List.copyOf(b.parents)));
            BubbleLayout.Bubble root = app.layout.root();
            return new Snapshot(List.copyOf(app.agents), List.copyOf(bubbles), root == null ? "" : root.id,
                    app.projectPath().toAbsolutePath().normalize(), app.storage, app.isolateRuns, app.discussionRounds);
        }

        @Override public List<Conversations.Message> recent(String threadKey, int count) {
            Conversations.Thread thread = app.conversations.threads.get(app.chatKey(threadKey)); // a one-agent team's chat is its agent's
            if (thread == null) return List.of();
            List<Conversations.Message> all = thread.messages;
            return List.copyOf(all.subList(Math.max(0, all.size() - count), all.size()));
        }

        @Override public void message(String threadKey, String author, String text, Conversations.Kind kind) {
            app.post(() -> app.postMessage(threadKey, author, text, kind));
        }

        @Override public void message(String threadKey, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) {
            app.post(() -> app.postMessage(threadKey, author, text, kind, files));
        }

        @Override public Attachments attachments() { return app.attachments; }

        @Override public void typing(String threadKey, String agentId, boolean on) {
            app.post(() -> {
                var typing = app.conversations.thread(app.chatKey(threadKey)).typing;
                if (on) typing.add(agentId); else typing.remove(agentId);
            });
        }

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

        @Override public void running(boolean running, String status) { app.post(() -> app.setRunning(running, status)); }

        @Override public void runFolder(Path dir, boolean isolated) {
            app.post(() -> {
                app.runDir = dir;
                app.runIsolated = isolated;
            });
        }
    }
}
