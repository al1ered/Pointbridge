import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An agent CLI kept running between the agent's turns, so it behaves like the CLI in a terminal: a message the user sends
 * while it works goes into the turn it's running ({@link #deliver}), and Stop interrupts that turn ({@link #interrupt})
 * instead of ending the process, so the session and everything the agent read carry on into its next turn. One per agent;
 * {@link CliAgent} starts, reuses and closes them.
 */
abstract class LiveSession {
    final String agentId;
    /** What the process was started with (its command without the session, and folder): a turn that needs anything else starts another. */
    final List<String> signature;
    /** The CLI's session, once it has reported one; a later process continues it. */
    volatile String sessionId;
    /** When the last turn ended (for closing sessions nobody talks to). */
    volatile long idleSince = System.currentTimeMillis();

    LiveSession(String agentId, List<String> signature) {
        this.agentId = agentId;
        this.signature = List.copyOf(signature);
    }

    abstract boolean alive();

    /** A turn is in progress. */
    abstract boolean running();

    /** Runs one turn with {@code input} as the user's message and returns the reply, like {@link AgentBackend#run}. */
    abstract String turn(AgentBackend.Turn turn, String input, AgentBackend.Listener listener, AgentBackend.Cancel cancel) throws Exception;

    /** Adds a message to the turn in progress; false when none is (or it's ending). */
    abstract boolean deliver(String text);

    /** Interrupts the turn in progress; false when none is. The turn then ends with {@link AgentBackend.Interrupted}. */
    abstract boolean interrupt();

    /** Ends the process (its session stays resumable). */
    abstract void close();

    /**
     * The CLI still owes the turn that just ended work of its own (a workflow running, or the turn it starts after one): its
     * output would land on whoever talks to it next, so it is closed instead of kept for the next turn.
     */
    boolean owes() { return false; }

    // ── Codex: codex app-server (JSON-RPC over stdio) ─────────────────────

    /**
     * Codex's app server: one thread per conversation ({@code thread/start}, or {@code thread/resume} for a session an
     * earlier process left), one {@code turn/start} per turn. A message sent while it works goes in with {@code turn/steer};
     * interrupting is {@code turn/interrupt}, which ends the turn and leaves the thread ready for the next one. Item
     * notifications become the same steps {@code codex exec --json} gives.
     */
    static final class Codex extends LiveSession {
        /** How long a request to the app server may take before the turn fails. */
        static long requestMillis = 60_000;
        /** A message for the running turn is sent from the UI thread: it gives up quickly (and then waits for the next turn). */
        static long steerMillis = 3_000;

        /** What the agent's extra arguments mean for the app server; null from {@link #setup} when one isn't understood. */
        record Setup(String sandbox, String model, List<String> processArgs) {}

        private final Process process;
        private final Writer stdin;
        private final CliAgent.Tail stderr = new CliAgent.Tail(CliAgent.STDERR_TAIL);
        private final Object lock = new Object();
        private final AtomicInteger ids = new AtomicInteger();
        private final Map<Integer, java.util.concurrent.CompletableFuture<Map<String, Object>>> pending = new java.util.concurrent.ConcurrentHashMap<>();
        private final Setup setup;
        private volatile String threadId;
        /** The turn in progress, or null. Guarded by {@link #lock}. */
        private Current current;

        private static final class Current {
            final java.nio.file.Path dir;
            final AgentBackend.Listener listener;
            volatile String turnId;
            String lastMessage, status;
            final StringBuilder errors = new StringBuilder();
            boolean finished, interrupting, sessionReported;
            long interruptAt;

            Current(java.nio.file.Path dir, AgentBackend.Listener listener) {
                this.dir = dir;
                this.listener = listener;
            }
        }

        Codex(String agentId, List<String> signature, Process process, Setup setup) throws IOException {
            super(agentId, signature);
            this.process = process;
            this.setup = setup;
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread.ofVirtual().name("pointbridge-live-codex-" + agentId).start(this::read);
            Thread.ofVirtual().name("pointbridge-live-codex-stderr").start(() -> {
                try (Reader r = new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)) {
                    char[] buffer = new char[1024];
                    int n;
                    while ((n = r.read(buffer)) != -1) stderr.append(buffer, n);
                } catch (IOException ignored) {
                    // Process went away.
                }
            });
            Map<String, Object> client = new LinkedHashMap<>();
            client.put("name", "pointbridge");
            client.put("version", "0.9");
            request("initialize", Map.of("clientInfo", client));
            notify("initialized");
        }

        /**
         * The app server's reading of the agent's extra arguments (the same flags {@code codex exec} takes), or null when an
         * argument has no counterpart there: the turn then runs through {@code codex exec} as before.
         */
        static Setup setup(List<String> args, boolean canEdit) {
            String sandbox = canEdit ? "workspace-write" : "read-only", model = null;
            List<String> processArgs = new ArrayList<>();
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                String value = i + 1 < args.size() ? args.get(i + 1) : null;
                switch (a) {
                    case "--dangerously-bypass-approvals-and-sandbox", "--yolo" -> sandbox = "danger-full-access";
                    case "--full-auto" -> { if (canEdit) sandbox = "workspace-write"; }
                    case "--skip-git-repo-check" -> { }
                    case "-m", "--model" -> { if (value == null) return null; model = value; i++; }
                    case "-s", "--sandbox" -> { if (value == null) return null; sandbox = value; i++; }
                    case "-c", "--config", "--enable", "--disable" -> { if (value == null) return null; processArgs.add(a); processArgs.add(value); i++; }
                    default -> {
                        if (a.startsWith("--model=")) model = a.substring(8);
                        else if (a.startsWith("--sandbox=")) sandbox = a.substring(10);
                        else if (a.startsWith("--config=") || a.startsWith("--enable=") || a.startsWith("--disable=")) processArgs.add(a);
                        else return null;
                    }
                }
            }
            return new Setup(sandbox, model, processArgs);
        }

        @Override boolean alive() { return process.isAlive(); }

        @Override boolean running() {
            synchronized (lock) { return current != null && !current.finished; }
        }

        private void read() {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) line(line);
            } catch (IOException ignored) {
                // Process went away.
            }
            for (var f : pending.values()) f.completeExceptionally(new IOException("Codex's app server exited"));
            synchronized (lock) {
                if (current != null) { current.finished = true; lock.notifyAll(); }
            }
        }

        private void line(String raw) {
            Map<String, Object> m = Json.object(raw);
            if (m == null) return;
            Object id = m.get("id");
            String method = Json.str(m, "method");
            if (method == null && id instanceof Number n) {
                var f = pending.remove(n.intValue());
                if (f != null) f.complete(m);
                return;
            }
            if (method != null && id != null) {
                // The server asks something (an approval); with approvals off nothing should, and nobody could answer.
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("code", -32601);
                error.put("message", "Pointbridge doesn't answer " + method);
                Map<String, Object> reply = new LinkedHashMap<>();
                reply.put("jsonrpc", "2.0");
                reply.put("id", id);
                reply.put("error", error);
                write(reply);
                return;
            }
            if (method == null) return;
            Current c;
            synchronized (lock) { c = current; }
            if (c == null) return;
            Map<String, Object> params = Json.map(m, "params");
            if (!method.contains("/delta") && !method.endsWith("Delta") && !method.startsWith("thread/tokenUsage") && !method.startsWith("account/") && !method.startsWith("mcpServer/"))
                c.listener.output((raw.length() > 4000 ? raw.substring(0, 4000) + " …" : raw) + "\n");
            String turn = Json.str(params, "turnId");
            if (turn == null) turn = Json.str(params, "turn", "id");
            if (turn != null && c.turnId != null && !turn.equals(c.turnId)) return;
            switch (method) {
                case "turn/started" -> c.listener.doing("Thinking");
                case "item/started" -> started(c, Json.map(params, "item"));
                case "item/completed" -> completed(c, Json.map(params, "item"));
                case "error" -> {
                    if (!Json.bool(params, "willRetry")) error(c, Json.str(params, "error", "message"));
                }
                case "turn/completed" -> {
                    String status = Json.str(params, "turn", "status");
                    String message = Json.str(params, "turn", "error", "message");
                    synchronized (lock) {
                        if (c.turnId == null && turn != null) c.turnId = turn;
                        if (message != null) error(c, message);
                        c.status = status;
                        c.finished = true;
                        lock.notifyAll();
                    }
                }
                default -> { }
            }
        }

        private static void started(Current c, Map<String, Object> item) {
            switch (Json.strOr(item, "", "type")) {
                case "commandExecution" -> {
                    HelpDesk.Label ask = HelpDesk.stepFor(CliAgent.stripShell(Json.str(item, "command")));
                    c.listener.doing(ask != null ? ask.doing() : "Running " + CliAgent.clip(CliAgent.oneLine(CliAgent.stripShell(Json.str(item, "command")), 200), 60));
                }
                case "fileChange" -> c.listener.doing("Editing " + CliAgent.display(c.dir, Json.str(item, "changes", 0, "path")));
                case "reasoning" -> c.listener.doing("Thinking");
                case "agentMessage" -> c.listener.doing("Writing");
                default -> { }
            }
        }

        private static void completed(Current c, Map<String, Object> item) {
            AgentBackend.Listener l = c.listener;
            switch (Json.strOr(item, "", "type")) {
                case "agentMessage" -> {
                    String text = Json.str(item, "text");
                    if (text != null && !text.isBlank()) {
                        c.lastMessage = text;
                        l.step("message", CliAgent.oneLine(text, 200), null, text, null);
                    }
                }
                case "reasoning" -> {
                    String text = CliAgent.CodexStream.reasoningText(item);
                    if (text != null && !text.isBlank()) l.step("think", CliAgent.oneLine(text, 200), null, text, null);
                }
                case "commandExecution" -> {
                    String full = CliAgent.stripShell(Json.str(item, "command")), command = CliAgent.oneLine(full, 240);
                    Double exit = Json.num(item, "exitCode");
                    String call = Json.str(item, "id");
                    HelpDesk.Label ask = HelpDesk.stepFor(full);
                    if (ask != null) l.step("ask", ask.title(), null, full, call);
                    else l.step("command", command + (exit != null && exit != 0 ? " (exit " + exit.longValue() + ")" : ""), null, CliAgent.fuller(command, full), call);
                    l.result(call, Json.str(item, "aggregatedOutput"), exit == null ? null : exit.intValue(), false);
                }
                case "fileChange" -> {
                    for (Object change : Json.list(item, "changes")) {
                        String path = Json.str(change, "path");
                        String kind = Json.at(change, "kind") instanceof String k ? k : Json.strOr(change, "", "kind", "type");
                        String verb = switch (kind) {
                            case "add" -> "Created ";
                            case "delete" -> "Deleted ";
                            default -> "Edited ";
                        };
                        l.step("edit", verb + CliAgent.display(c.dir, path), CliAgent.absolute(c.dir, path), null, null);
                    }
                }
                case "webSearch" -> {
                    String query = Json.strOr(item, "", "query"), detail = "Web search: " + CliAgent.clip(query, 160);
                    l.step("search", detail, null, CliAgent.fuller(detail, query), null);
                }
                case "mcpToolCall" -> l.step("command", "Tool " + Json.strOr(item, "", "tool"), null, null, null);
                default -> { }
            }
        }

        private static void error(Current c, String message) {
            if (message == null || message.isBlank()) return;
            c.errors.append(message).append('\n');
            c.listener.step("error", CliAgent.oneLine(message, 200), null, message, null);
        }

        private boolean write(Map<String, Object> message) {
            synchronized (stdin) {
                try {
                    stdin.write(Json.write(message));
                    stdin.write('\n');
                    stdin.flush();
                    return true;
                } catch (IOException e) {
                    return false;
                }
            }
        }

        private void notify(String method) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("jsonrpc", "2.0");
            m.put("method", method);
            write(m);
        }

        /** Sends a request and waits for its answer: the result, or an IOException with the error. */
        private Map<String, Object> request(String method, Map<String, Object> params) throws IOException { return request(method, params, requestMillis); }

        private Map<String, Object> request(String method, Map<String, Object> params, long millis) throws IOException {
            int id = ids.incrementAndGet();
            var f = new java.util.concurrent.CompletableFuture<Map<String, Object>>();
            pending.put(id, f);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("jsonrpc", "2.0");
            m.put("id", id);
            m.put("method", method);
            m.put("params", params);
            if (!write(m)) { pending.remove(id); throw new IOException("Codex's app server isn't reading"); }
            Map<String, Object> answer;
            try {
                answer = f.get(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                pending.remove(id);
                throw new IOException("Codex's app server didn't answer " + method);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException(e.getCause().getMessage() + "; " + CliAgent.lastLines(stderr.text(), 2));
            }
            if (answer.get("error") != null) throw new IOException(method + " failed: " + Json.strOr(answer, "unknown error", "error", "message"));
            Map<String, Object> result = Json.map(answer, "result");
            return result == null ? Map.of() : result;
        }

        private Map<String, Object> threadParams(AgentBackend.Turn turn) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("cwd", turn.dir().toAbsolutePath().toString());
            p.put("sandbox", setup.sandbox());
            p.put("approvalPolicy", "never");
            if (setup.model() != null) p.put("model", setup.model());
            else if (turn.agent().model() != null && !turn.agent().model().isBlank()) p.put("model", turn.agent().model().strip());
            if (turn.system() != null && !turn.system().isBlank()) p.put("developerInstructions", turn.system());
            return p;
        }

        @Override
        String turn(AgentBackend.Turn turn, String input, AgentBackend.Listener listener, AgentBackend.Cancel cancel) throws Exception {
            cancel.check();
            Current c = new Current(turn.dir(), listener);
            synchronized (lock) {
                if (current != null && !current.finished) throw new IOException("a turn is already running");
                current = c;
            }
            Runnable unregister = cancel.onCancel(() -> CliAgent.terminate(process));
            boolean timedOut = false;
            try {
                // The conversation: the thread already open here, the session an earlier turn left, or a new one.
                if (threadId == null || turn.resume() == null || !turn.resume().equals(threadId)) {
                    Map<String, Object> params = threadParams(turn);
                    Map<String, Object> opened;
                    if (turn.resume() != null) {
                        params.put("threadId", turn.resume());
                        opened = request("thread/resume", params);
                    } else {
                        opened = request("thread/start", params);
                    }
                    threadId = Json.str(opened, "thread", "id");
                    if (threadId == null) throw new IOException("Codex's app server opened no thread");
                    sessionId = threadId;
                }
                // Reported now, not at the end: a force stop or a crash then still leaves the chat on this conversation.
                if (!c.sessionReported) { c.sessionReported = true; listener.session(threadId); }
                List<Object> items = new ArrayList<>();
                Map<String, Object> text = new LinkedHashMap<>();
                text.put("type", "text");
                text.put("text", input);
                text.put("text_elements", List.of());
                items.add(text);
                for (java.nio.file.Path image : turn.images()) {
                    Map<String, Object> picture = new LinkedHashMap<>();
                    picture.put("type", "localImage");
                    picture.put("path", image.toString());
                    items.add(picture);
                }
                Map<String, Object> start = new LinkedHashMap<>();
                start.put("threadId", threadId);
                start.put("input", items);
                String effort = CliAgent.effort(turn);
                if (!effort.isEmpty()) start.put("effort", effort);
                if (!CliAgent.mentions(turn.agent().args(), "model_reasoning_summary") && !CliAgent.codexSummaryConfigured()) start.put("summary", "auto");
                Map<String, Object> started = request("turn/start", start);
                String turnId = Json.str(started, "turn", "id");
                synchronized (lock) { if (c.turnId == null) c.turnId = turnId; }
                long deadline = CliAgent.TIMEOUT_SECONDS > 0 ? System.currentTimeMillis() + CliAgent.TIMEOUT_SECONDS * 1000 : Long.MAX_VALUE;
                synchronized (lock) {
                    while (!c.finished) {
                        lock.wait(100);
                        long now = System.currentTimeMillis();
                        if (cancel.cancelled()) break;
                        if (now > deadline) { timedOut = true; break; }
                        if (c.interruptAt > 0 && now - c.interruptAt > Claude.interruptMillis) { c.interruptAt = 0; CliAgent.terminate(process); }
                    }
                    c.finished = true;
                }
            } finally {
                synchronized (lock) {
                    c.finished = true;
                    if (current == c) current = null;
                }
                unregister.run();
                idleSince = System.currentTimeMillis();
            }
            if (timedOut) {
                CliAgent.terminate(process);
                throw new IOException("Timed out after " + CliAgent.TIMEOUT_SECONDS / 60 + " minutes.");
            }
            if (cancel.cancelled()) throw new AgentBackend.Stopped();
            if (threadId != null && !c.sessionReported) listener.session(threadId);
            if (c.interrupting || "interrupted".equals(c.status)) throw new AgentBackend.Interrupted();
            if ("completed".equals(c.status) && c.lastMessage != null && !c.lastMessage.isBlank()) return c.lastMessage.strip();
            String detail = String.join("\n", c.errors.toString(), stderr.text()).strip();
            if (CliAgent.limitWording(detail)) throw new AgentBackend.LimitReached(CliAgent.limitLine(detail));
            throw new IOException("Codex failed: " + CliAgent.clip(detail.isEmpty() ? (process.isAlive() ? "no reply" : "the app server exited") : CliAgent.lastLines(detail, 3), 400));
        }

        @Override
        boolean deliver(String text) {
            Current c;
            synchronized (lock) {
                c = current;
                if (c == null || c.finished || c.interrupting || c.turnId == null || threadId == null) return false;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "text");
            item.put("text", text);
            item.put("text_elements", List.of());
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("threadId", threadId);
            params.put("expectedTurnId", c.turnId);
            params.put("input", List.of(item));
            try {
                request("turn/steer", params, steerMillis);
                return true;
            } catch (IOException e) {
                return false; // the turn ended meanwhile: the message waits for the next one
            }
        }

        @Override
        boolean interrupt() {
            Current c;
            synchronized (lock) {
                c = current;
                if (c == null || c.finished) return false;
                if (c.interrupting) return true;
                c.interrupting = true;
                c.interruptAt = System.currentTimeMillis();
            }
            if (c.turnId == null || threadId == null) {
                CliAgent.terminate(process);
                return true;
            }
            String turnId = c.turnId;
            Thread.ofVirtual().start(() -> {
                try {
                    request("turn/interrupt", Map.of("threadId", threadId, "turnId", turnId));
                } catch (IOException e) {
                    CliAgent.terminate(process);
                }
            });
            return true;
        }

        @Override
        void close() {
            try {
                stdin.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            Thread.ofVirtual().start(() -> {
                try {
                    if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) CliAgent.terminate(process);
                } catch (InterruptedException e) {
                    CliAgent.terminate(process);
                }
            });
        }
    }

    // ── Claude Code: claude -p --input-format stream-json ─────────────────

    /**
     * Claude Code reading stream-json on stdin. A user message written while a turn runs is taken into that turn at its next
     * step; {@code --replay-user-messages} echoes each message when the model takes it, which tells a turn that ended before
     * a late message was read (Claude then runs another turn for it, and the reply is both parts) from one that read them all.
     * Interrupting sends the {@code interrupt} control request: the turn ends with "[Request interrupted by user]" and the
     * process waits for the next message. Background Bash/Agent tasks are off; a workflow keeps the turn open until it and the
     * answer after it are done.
     *
     * <p>Workflows: Claude Code answers {@code result} as soon as the model stops talking, while a workflow it started runs on
     * ({@code background_tasks_changed} lists it), and when a workflow completes or fails it starts a turn of its own
     * ({@code task_notification}, then {@code system/init}) to answer with the result. The turn stays open until no top-level
     * task runs, every such follow-up turn has answered and every delivered message has been answered; replies given before
     * then go to {@link AgentBackend.Listener#interim} at once, and the turn returns the answers given after the last task
     * ended.
     */
    static final class Claude extends LiveSession {
        /** How long a turn that ended with a message still unread waits for the turn Claude starts for it. */
        static long lateMessageMillis = 5_000;
        /** How long an interrupt may take before the process is stopped (the session stays resumable). */
        static long interruptMillis = 6_000;
        /** The same, for a turn with a workflow running: it has more to wind down. */
        static long interruptWorkflowMillis = 12_000;
        /** How long after an interrupt a quiet model ends the turn, even when the task list is stale. */
        static long interruptSettleMillis = 2_500;
        /** How long a turn waits for the turn Claude Code starts by itself after a workflow completed or failed. */
        static long noticeMillis = 10_000;
        /** The runaway guard for one turn's output (tests lower it); workflow progress lines don't count. */
        static long outputCap = CliAgent.OUTPUT_CAP;

        private final Process process;
        private final Writer stdin;
        private final CliAgent.Tail stderr = new CliAgent.Tail(CliAgent.STDERR_TAIL);
        private final Object lock = new Object();
        /** Guards a whole line on stdin; separate from {@link #lock} so the reader thread never waits on a turn. */
        private final Object writeLock = new Object();
        private final AtomicInteger requests = new AtomicInteger();
        /** The turn in progress, or null. Guarded by {@link #lock}. */
        private Current current;
        private volatile int exitCode;
        /** The last turn ended while a workflow ran or a follow-up turn was still owed: this process can't take another turn. */
        private volatile boolean owes;
        /** The newest init event, kept so the harness can be reported again when the command list arrives. */
        private volatile Map<String, Object> lastInit;
        /** The CLI's slash commands with descriptions, from the initialize control request (asked once per process). */
        private volatile List<AgentBackend.Command> commands = List.of();
        private final AtomicBoolean askedInitialize = new AtomicBoolean();

        /** A result's text, and whether nothing ran or was about to answer when it came (it then belongs to the final reply). */
        private record Reply(String text, boolean settled) {}

        private static final class Current {
            final CliAgent.ClaudeStream stream;
            final AgentBackend.Listener listener;
            /** Replies of the results so far (one per Claude turn: a late message, or a workflow's follow-up, gets its own). */
            final List<Reply> replies = new ArrayList<>();
            /** Top-level background tasks (workflows) still running: task id → description. */
            final Map<String, String> tasks = new LinkedHashMap<>();
            int written, replayed;
            boolean replaySeen, interrupting, finished, overflow, ended;
            /** A model turn is in progress: set by writing a message, by each system/init and by replays; cleared by result. */
            boolean modelBusy = true;
            /** A completed or failed task_notification whose follow-up turn (system/init) hasn't come yet. */
            boolean pendingNotice;
            /** The task list just went empty and its notification hasn't come yet: a result in between isn't the final answer. */
            boolean justEmptied;
            long total, interruptAt, waitingSince;
            /** When nothing ran any more with a notice pending and the model idle: waiting for Claude Code's own follow-up turn (0: not waiting). */
            long settledAt;

            Current(CliAgent.ClaudeStream stream, AgentBackend.Listener listener) {
                this.stream = stream;
                this.listener = listener;
            }
        }

        Claude(String agentId, List<String> signature, Process process) {
            super(agentId, signature);
            this.process = process;
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread.ofVirtual().name("pointbridge-live-" + agentId).start(this::read);
            Thread.ofVirtual().name("pointbridge-live-stderr").start(() -> {
                try (Reader r = new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)) {
                    char[] buffer = new char[1024];
                    int n;
                    while ((n = r.read(buffer)) != -1) stderr.append(buffer, n);
                } catch (IOException ignored) {
                    // Process went away.
                }
            });
        }

        @Override boolean alive() { return process.isAlive(); }

        /**
         * A turn is in progress, including one that waits for its workflows. This must stay true while it waits: running
         * turns are never closed for being idle or replaced ({@link CliAgent}), and closing the process would kill them.
         */
        @Override boolean running() {
            synchronized (lock) { return current != null && !current.finished; }
        }

        @Override boolean owes() { return owes; }

        private void read() {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) line(line);
            } catch (IOException ignored) {
                // Process went away.
            }
            try {
                exitCode = process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            synchronized (lock) {
                if (current != null) { current.ended = true; current.finished = true; lock.notifyAll(); }
            }
        }

        private void line(String raw) {
            Map<String, Object> event = Json.object(raw);
            String type = event == null ? "" : Json.strOr(event, "", "type");
            String subtype = "system".equals(type) ? Json.strOr(event, "", "subtype") : "";
            if ("init".equals(subtype)) {
                String id = Json.str(event, "session_id");
                if (id != null) sessionId = id;
                lastInit = event;
            }
            Current c;
            synchronized (lock) { c = current; }
            // Claude Code asking us something (a permission, a question). Unanswered, the CLI waits for ever and the turn hangs,
            // so every request gets an answer here even when nothing is listening; see answerControl.
            if ("control_request".equals(type)) { answerControl(event, c); return; }
            // Our own initialize answered: the CLI's slash commands with their descriptions, for the chat's / menu.
            if ("control_response".equals(type) && Json.strOr(event, "", "response", "request_id").startsWith("pb-initialize")) {
                List<AgentBackend.Command> found = new ArrayList<>();
                for (Object entry : Json.list(event, "response", "response", "commands")) {
                    String name = Json.str(entry, "name");
                    if (name != null && !name.isBlank()) found.add(new AgentBackend.Command(name, Json.strOr(entry, "", "description"), Json.strOr(entry, "", "argumentHint")));
                }
                if (!found.isEmpty()) {
                    commands = List.copyOf(found);
                    Map<String, Object> init = lastInit;
                    if (c != null && init != null) {
                        c.stream.commands = commands;
                        c.stream.harness(init, c.listener);
                    }
                }
                return;
            }
            // Between turns nobody listens: a turn stays open while its workflows run, so nothing arrives then.
            if (c == null) return;
            // The session is reported the moment Claude Code says it, by the stream below (CliAgent.Stream.session): whatever
            // ends the turn after that — an interrupt, a force stop, the output cap, a crash — the chat is left pointing at the
            // conversation that actually ran.
            // A workflow's progress repeats its whole state several times a second: it counts toward neither the cap nor the
            // raw output, which gets a short line about it now and then instead.
            boolean progress = "task_progress".equals(subtype);
            if (!progress) {
                c.total += raw.length() + 1;
                if (c.total > outputCap) {
                    synchronized (lock) { c.overflow = true; }
                    CliAgent.terminate(process);
                    return;
                }
                c.listener.output((raw.length() > 4000 ? raw.substring(0, 4000) + " …" : raw) + "\n");
            }
            if ("user".equals(type) && Json.bool(event, "isReplay")) {
                // The echo of a message we wrote: the model has it now. It isn't a step.
                synchronized (lock) { c.replaySeen = true; c.replayed++; c.waitingSince = 0; c.modelBusy = true; }
                return;
            }
            if ("init".equals(subtype)) {
                synchronized (lock) { c.waitingSince = 0; c.modelBusy = true; c.pendingNotice = false; c.justEmptied = false; c.settledAt = 0; }
            }
            c.stream.line(raw, c.listener);
            String taskId = Json.str(event, "task_id");
            switch (subtype) {
                case "task_progress" -> {
                    String condensed = taskId == null ? null : c.stream.condensed(taskId);
                    if (condensed != null) c.listener.output(condensed + "\n");
                    return;
                }
                case "background_tasks_changed" -> {
                    synchronized (lock) {
                        boolean had = !c.tasks.isEmpty();
                        c.tasks.clear();
                        for (Object task : Json.list(event, "tasks")) {
                            String id = Json.str(task, "task_id");
                            if (id != null) c.tasks.put(id, Json.strOr(task, "", "description"));
                        }
                        // The task's own notification follows this: until it comes, a result is no more final than one given
                        // with the task still listed (it may be the "launched …" line, with the real answer still to come).
                        if (had && c.tasks.isEmpty()) c.justEmptied = true;
                        settle(c, false);
                    }
                    return;
                }
                case "task_started" -> {
                    // A workflow agent's own shell commands are its business, not tasks of this turn.
                    if (taskId != null && !Json.bool(event, "owned_by_subagent"))
                        synchronized (lock) { c.tasks.put(taskId, Json.strOr(event, "", "description")); }
                    return;
                }
                case "task_notification" -> {
                    String status = Json.strOr(event, "", "status");
                    synchronized (lock) {
                        if (taskId != null) c.tasks.remove(taskId);
                        c.justEmptied = false;
                        // Claude Code starts a turn of its own to answer a completed or failed task (not a stopped one).
                        if (status.equals("completed") || status.equals("failed")) c.pendingNotice = true;
                        settle(c, true);
                    }
                    return;
                }
                default -> { }
            }
            if (!"result".equals(type)) return;
            String text = Json.str(event, "result");
            String interim = null;
            synchronized (lock) {
                c.modelBusy = false;
                boolean settled = c.tasks.isEmpty() && !c.pendingNotice && !c.justEmptied;
                if (!Json.bool(event, "is_error") && text != null && !text.isBlank()) {
                    c.replies.add(new Reply(text.strip(), settled));
                    if (!settled) interim = text.strip();
                }
                long now = System.currentTimeMillis();
                if (c.interrupting) {
                    // An interrupt stops the workflows too; their stopped notices may come after the result.
                    if (c.tasks.isEmpty()) { c.finished = true; lock.notifyAll(); }
                } else if (!c.tasks.isEmpty()) {
                    // A workflow still runs: the turn waits for it (and the turn Claude Code starts when it ends). This comes
                    // before the late-message wait on purpose: that wait has a 5-second fuse, and ending a turn whose workflow
                    // still runs would let the idle closer kill the workflow and return "launched …" as the turn's answer.
                } else if (c.pendingNotice || c.justEmptied) {
                    c.settledAt = now;
                } else if (c.replaySeen && c.replayed < c.written) {
                    // A message delivered too late for this Claude turn gets one of its own right after: wait for it.
                    c.waitingSince = now;
                } else {
                    c.finished = true;
                    lock.notifyAll();
                }
            }
            if (interim != null) c.listener.interim(interim);
        }

        /**
         * The model is idle and no task runs (holds {@link #lock}): an interrupt stopped them, which gives no result, so the
         * turn ends; a completed or failed one gets Claude Code's follow-up turn, which the turn waits for (up to
         * {@link #noticeMillis}). A task's own notice ({@code notice}) that needs no follow-up (one stopped from elsewhere)
         * ends the turn with what it has; the task list emptying alone doesn't, since the notice follows it.
         */
        private void settle(Current c, boolean notice) {
            if (c.modelBusy || !c.tasks.isEmpty() || c.finished) return;
            if (c.interrupting) {
                c.finished = true;
                lock.notifyAll();
            } else if (c.pendingNotice) {
                if (c.settledAt == 0) c.settledAt = System.currentTimeMillis();
            } else if (notice && c.waitingSince == 0) {
                c.finished = true;
                lock.notifyAll();
            } else if (c.settledAt == 0 && c.waitingSince == 0 && !c.replies.isEmpty()) {
                // Everything has gone quiet after an answer with no notice to wait for (a task that left the list without one):
                // no other timer is armed here, so borrow the notice's, or the turn would hold its slots for ever.
                c.settledAt = System.currentTimeMillis();
            }
        }

        /**
         * One JSON line, written whole. BufferedWriter synchronises each call but not the sequence, and answerControl writes
         * from the reader thread while turn/deliver/interrupt write under {@code lock} — interleaved halves would be
         * unparseable and end the session. A monitor of its own, so answering a control request never waits on a turn.
         */
        private boolean write(Map<String, Object> message) {
            try {
                String line = Json.write(message);
                synchronized (writeLock) {
                    stdin.write(line);
                    stdin.write('\n');
                    stdin.flush();
                }
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        private static Map<String, Object> user(String text) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "text");
            block.put("text", text);
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("role", "user");
            message.put("content", List.of(block));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("type", "user");
            out.put("message", message);
            return out;
        }

        @Override
        String turn(AgentBackend.Turn turn, String input, AgentBackend.Listener listener, AgentBackend.Cancel cancel) throws Exception {
            cancel.check();
            Current c = new Current(new CliAgent.ClaudeStream(turn.dir()), listener);
            c.stream.commands = commands;
            // Asked once per process, before the first message: the CLI answers with its slash commands and their
            // descriptions, which costs no tokens and gives the chat's / menu the same list a terminal shows.
            if (process.isAlive() && askedInitialize.compareAndSet(false, true)) {
                Map<String, Object> request = new LinkedHashMap<>();
                request.put("subtype", "initialize");
                Map<String, Object> envelope = new LinkedHashMap<>();
                envelope.put("type", "control_request");
                envelope.put("request_id", "pb-initialize-" + requests.incrementAndGet());
                envelope.put("request", request);
                write(envelope);
            }
            synchronized (lock) {
                if (current != null && !current.finished) throw new IOException("a turn is already running");
                current = c;
                if (!process.isAlive() || !write(user(input))) {
                    c.finished = true;
                    c.ended = true;
                } else {
                    c.written = 1;
                }
            }
            Runnable unregister = cancel.onCancel(() -> CliAgent.terminate(process));
            long deadline = CliAgent.TIMEOUT_SECONDS > 0 ? System.currentTimeMillis() + CliAgent.TIMEOUT_SECONDS * 1000 : Long.MAX_VALUE;
            boolean timedOut = false;
            try {
                synchronized (lock) {
                    while (!c.finished) {
                        lock.wait(100);
                        long now = System.currentTimeMillis();
                        if (cancel.cancelled()) break;
                        if (now > deadline) { timedOut = true; break; }
                        // The late message's turn never came. A workflow or a notice waiting for its follow-up turn keeps the
                        // turn open anyway: ending it here would kill the workflow with the process.
                        if (c.waitingSince > 0 && now - c.waitingSince > lateMessageMillis
                                && c.tasks.isEmpty() && !c.pendingNotice && !c.justEmptied && c.settledAt == 0) c.finished = true;
                        // A workflow's follow-up turn that never comes ends the turn with what it has.
                        if (c.settledAt > 0 && now - c.settledAt > noticeMillis) c.finished = true;
                        // The model has gone quiet after an interrupt: the turn is over, whatever the task list still says.
                        // The process is closed cleanly afterwards (owes), not killed, so the session stays resumable.
                        if (c.interrupting && !c.modelBusy && c.interruptAt > 0 && now - c.interruptAt > interruptSettleMillis) c.finished = true;
                        long fuse = c.tasks.isEmpty() ? interruptMillis : interruptWorkflowMillis;
                        if (c.interruptAt > 0 && now - c.interruptAt > fuse) { c.interruptAt = 0; CliAgent.stopGently(process, 2_000); }
                    }
                    // Anything still running (or a follow-up turn still to come) would answer into the next turn: say so, so
                    // this process is closed rather than reused, which also stops an abandoned workflow burning tokens.
                    // justEmptied isn't one of these: it either becomes a notice (counted above) or belongs to an interrupt,
                    // which the CLI owes nothing for.
                    owes = !c.tasks.isEmpty() || c.pendingNotice || c.settledAt > 0;
                    c.finished = true;
                    if (current == c) current = null;
                }
            } finally {
                unregister.run();
                idleSince = System.currentTimeMillis();
            }
            if (timedOut) {
                CliAgent.terminate(process);
                throw new IOException("Timed out after " + CliAgent.TIMEOUT_SECONDS / 60 + " minutes.");
            }
            if (cancel.cancelled()) throw new AgentBackend.Stopped();
            // Only for a turn that never saw an init of its own: the stream has reported anything it did see.
            if (sessionId != null && !c.stream.reported) listener.session(sessionId);
            if (c.interrupting) throw new AgentBackend.Interrupted();
            if (c.overflow) throw new IOException("Output exceeded " + outputCap / 1_000_000 + " MB; the turn was stopped.");
            // The answers given once nothing ran any more; a turn that never settled keeps its last answer.
            List<String> settled = new ArrayList<>();
            for (Reply reply : c.replies) if (reply.settled()) settled.add(reply.text());
            if (!settled.isEmpty()) return String.join("\n\n", settled);
            if (!c.replies.isEmpty()) return c.replies.getLast().text();
            if (c.ended) {
                // The process ended mid-turn: its output and stderr say why (a session that can't be resumed, a limit, a crash).
                try {
                    process.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return c.stream.finish(process.isAlive() ? 0 : process.exitValue(), stderr.text(), null);
            }
            return c.stream.finish(0, stderr.text(), null);
        }

        /**
         * Answers a control request from Claude Code. Unanswered, the CLI waits for ever and the turn hangs, so every request
         * is answered — but only with something true. {@code can_use_tool} is denied with a reason the model can act on
         * (Pointbridge has no way to put the question to the user from here yet, and a visible "no" beats a hang);
         * {@code elicitation} is cancelled, which is that protocol's own "we can't show this"; anything else gets the
         * protocol's error response rather than a success with an empty body, which would claim a request was honoured when
         * nothing happened. Unknown requests also show up as a step, so a new one from a future CLI is visible, not swallowed.
         */
        private void answerControl(Map<String, Object> event, Current c) {
            String id = Json.str(event, "request_id");
            if (id == null) return;
            String subtype = Json.strOr(event, "", "request", "subtype");
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("request_id", id);
            if ("can_use_tool".equals(subtype)) {
                String tool = Json.strOr(event, "a tool", "request", "tool_name");
                Map<String, Object> input = Json.map(event, "request", "input");
                if (c != null && c.listener.permission(permission(tool, input), (allow, always, reason) -> decided(id, allow, reason))) {
                    c.listener.step("ask", "Asked you to allow " + tool, null, CliAgent.toolDetail(tool, input), null);
                    return; // the answer is written when the user gives one
                }
                Map<String, Object> answer = new LinkedHashMap<>();
                answer.put("behavior", "deny");
                answer.put("message", "Pointbridge can't ask the user from here; assume no and carry on.");
                answer.put("interrupt", false);
                response.put("subtype", "success");
                response.put("response", answer);
                if (c != null) c.listener.step("error", "Denied: " + tool + " (Pointbridge can't ask you from here)", null, null, null);
            } else if ("elicitation".equals(subtype)) {
                Map<String, Object> answer = new LinkedHashMap<>();
                answer.put("action", "cancel");
                response.put("subtype", "success");
                response.put("response", answer);
                if (c != null) c.listener.step("warn", "Claude Code asked for input Pointbridge can't show; cancelled", null, null, null);
            } else {
                String what = subtype.isEmpty() ? "that request" : subtype;
                response.put("subtype", "error");
                response.put("error", "Pointbridge can't handle control request " + what + ".");
                if (c != null) c.listener.step("warn", "Claude Code asked for " + what + "; Pointbridge can't answer it", null, null, null);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("type", "control_response");
            out.put("response", response);
            write(out);
        }

        /** The card for a tool the CLI wants to run: its name, one line for the question, and the detail to show. */
        private static AgentBackend.Permission permission(String tool, Map<String, Object> input) {
            return new AgentBackend.Permission(tool, CliAgent.toolSummary(tool, input), CliAgent.toolDetail(tool, input));
        }

        /** Writes the answer to a permission request once the user gave one (from whichever thread that happens on). */
        private void decided(String id, boolean allow, String reason) {
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("behavior", allow ? "allow" : "deny");
            if (!allow) {
                answer.put("message", reason == null || reason.isBlank() ? "The user said no; carry on without it." : reason);
                answer.put("interrupt", false);
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("request_id", id);
            response.put("subtype", "success");
            response.put("response", answer);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("type", "control_response");
            out.put("response", response);
            write(out);
        }

        @Override
        boolean deliver(String text) {
            synchronized (lock) {
                Current c = current;
                if (c == null || c.finished || c.interrupting || !process.isAlive()) return false;
                if (!write(user(text))) return false;
                c.written++;
                // The model takes it up now: an interrupt before its replay isn't one of an idle model.
                c.modelBusy = true;
                return true;
            }
        }

        @Override
        boolean interrupt() {
            synchronized (lock) {
                Current c = current;
                if (c == null || c.finished) return false;
                if (c.interrupting) return true;
                c.interrupting = true;
                c.interruptAt = System.currentTimeMillis();
                // Best effort, never waited on: a workflow that takes it winds down instead of being killed with the process.
                // Correctness doesn't depend on it — the settle below and the fuse still end the turn.
                for (String task : c.tasks.keySet()) {
                    Map<String, Object> stop = new LinkedHashMap<>();
                    stop.put("subtype", "stop_task");
                    stop.put("task_id", task);
                    Map<String, Object> ask = new LinkedHashMap<>();
                    ask.put("type", "control_request");
                    ask.put("request_id", "pointbridge-" + requests.incrementAndGet());
                    ask.put("request", stop);
                    write(ask);
                }
                Map<String, Object> request = new LinkedHashMap<>();
                request.put("subtype", "interrupt");
                Map<String, Object> control = new LinkedHashMap<>();
                control.put("type", "control_request");
                control.put("request_id", "pointbridge-" + requests.incrementAndGet());
                control.put("request", request);
                if (!write(control)) CliAgent.terminate(process);
                lock.notifyAll();
                return true;
            }
        }

        @Override
        void close() {
            try {
                stdin.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            // Claude exits when its input ends; make sure it does.
            Thread.ofVirtual().start(() -> {
                try {
                    if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) CliAgent.terminate(process);
                } catch (InterruptedException e) {
                    CliAgent.terminate(process);
                }
            });
        }
    }
}
