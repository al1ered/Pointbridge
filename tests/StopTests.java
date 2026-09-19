import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stop, everywhere, keeps the conversation. Stand-in CLIs (a Claude Code speaking stream-json, an opencode that traps
 * SIGTERM) drive the paths a turn can end on:
 *
 * <ul>
 *   <li>the session is reported the moment the CLI says it, so an interrupt, a force stop, the output cap or a crash all
 *       leave the chat pointing at the conversation that ran;</li>
 *   <li>a CLI that can't be interrupted in place is asked to stop (SIGTERM with a grace) instead of being killed;</li>
 *   <li>a turn whose session has gone starts a fresh one, once, and says so;</li>
 *   <li>interrupting a turn with a workflow ends it as soon as the model goes quiet, not at the fuse.</li>
 * </ul>
 */
public class StopTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    /** Claude Code stand-in: says its session at once, then does what the prompt asks (hang, flood, crash, workflow). */
    static final String FAKE_CLAUDE = """
            import sys, json, os, select, time, uuid
            args = sys.argv[1:]
            log = os.environ["FAKE_LOG"]
            resumed = args[args.index("--resume") + 1] if "--resume" in args else None
            session = resumed or "sess-" + uuid.uuid4().hex[:8]
            with open(log, "a") as f:
                f.write("start pid=%d resume=%s\\n" % (os.getpid(), resumed))
            def out(o):
                sys.stdout.write(json.dumps(o) + "\\n"); sys.stdout.flush()
            def text_of(m):
                return m["message"]["content"][0]["text"]
            def ack(m):
                out({"type": "control_response", "response": {"subtype": "success", "request_id": m["request_id"]}})
            def next_line(timeout=None):
                if timeout is not None:
                    r, _, _ = select.select([sys.stdin], [], [], timeout)
                    if not r: return None
                line = sys.stdin.readline()
                return line if line else "EOF"
            def result(t):
                out({"type": "assistant", "message": {"content": [{"type": "text", "text": t}]}})
                out({"type": "result", "subtype": "success", "is_error": False, "result": t, "session_id": session})
            while True:
                line = next_line()
                if line == "EOF": break
                msg = json.loads(line)
                if msg.get("type") == "control_request": ack(msg); continue
                if msg.get("type") != "user": continue
                text = text_of(msg)
                out({"type": "system", "subtype": "init", "session_id": session})
                out({"type": "user", "isReplay": True, "message": {"role": "user", "content": [{"type": "text", "text": text}]}})
                if "CRASH" in text:
                    sys.stderr.write("the model gave up\\n"); sys.stderr.flush(); sys.exit(3)
                if "FLOOD" in text:
                    for i in range(400):
                        out({"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "f%d" % i, "name": "Bash", "input": {"command": "x" * 3000}}]}})
                    result("flooded")
                    continue
                if "WORKFLOW" in text:
                    # A workflow that never ends: the model answers, goes quiet, and the task list stays non-empty even after
                    # the interrupt is acked (the real CLI's stop_task is best effort).
                    out({"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "wf-w1", "name": "Workflow", "input": {"scriptPath": "/tmp/w.js"}}]}})
                    out({"type": "system", "subtype": "background_tasks_changed", "tasks": [{"task_id": "w1", "task_type": "local_workflow", "description": "probe"}]})
                    out({"type": "system", "subtype": "task_started", "task_id": "w1", "tool_use_id": "wf-w1", "task_type": "local_workflow", "workflow_name": "probe", "description": "probe"})
                    result("launched")
                    while True:
                        l = next_line(30)
                        if l is None or l == "EOF": sys.exit(0)
                        m = json.loads(l)
                        if m.get("type") == "control_request":
                            with open(log, "a") as f:
                                f.write("control %s\\n" % (m.get("request") or {}).get("subtype"))
                            ack(m)
                    continue
                if "HANG" in text:
                    while True:
                        l = next_line(30)
                        if l is None or l == "EOF": sys.exit(0)
                        m = json.loads(l)
                        if m.get("type") == "control_request":
                            ack(m)
                            out({"type": "user", "message": {"role": "user", "content": [{"type": "text", "text": "[Request interrupted by user]"}]}})
                            out({"type": "result", "subtype": "error_during_execution", "is_error": True, "session_id": session})
                            break
                    continue
                if "ASKS" in text:
                    out({"type": "control_request", "request_id": "cli-1", "request": {"subtype": "can_use_tool", "tool_name": "Bash", "input": {"command": "rm -rf /"}}})
                    l = next_line(5)
                    answered = "none"
                    if l and l != "EOF":
                        m = json.loads(l)
                        if m.get("type") == "control_response":
                            answered = json.dumps(((m.get("response") or {}).get("response") or {}).get("behavior"))
                    result("asked, got " + answered)
                    continue
                result("Handled " + text)
            """;

    /** opencode stand-in: one-shot, says its session, then waits — and winds down cleanly on SIGTERM. */
    static final String FAKE_OPENCODE = """
            import sys, json, os, signal, time
            log = os.environ["FAKE_LOG"]
            done = os.environ["FAKE_DONE"]
            def out(o):
                sys.stdout.write(json.dumps(o) + "\\n"); sys.stdout.flush()
            def bye(signum, frame):
                with open(done, "w") as f: f.write("wound down\\n")
                sys.exit(0)
            signal.signal(signal.SIGTERM, bye)
            with open(log, "a") as f: f.write("opencode start pid=%d\\n" % os.getpid())
            out({"sessionID": "ses_gentle"})
            time.sleep(30)
            out({"sessionID": "ses_gentle", "part": {"type": "text", "text": "never"}})
            """;

    /** Claude Code stand-in whose session is gone: a resumed turn fails, a fresh one answers. */
    static final String FAKE_LOST = """
            import sys, json, os, uuid
            args = sys.argv[1:]
            log = os.environ["FAKE_LOG"]
            resumed = args[args.index("--resume") + 1] if "--resume" in args else None
            with open(log, "a") as f: f.write("start resume=%s\\n" % resumed)
            prompt = sys.stdin.read()
            if resumed:
                sys.stderr.write("No conversation found with session ID: %s\\n" % resumed); sys.stderr.flush()
                sys.exit(1)
            session = "sess-" + uuid.uuid4().hex[:8]
            def out(o):
                sys.stdout.write(json.dumps(o) + "\\n"); sys.stdout.flush()
            out({"type": "system", "subtype": "init", "session_id": session})
            answer = "fresh answer"
            if "starting fresh" in prompt: answer += " (told it lost the thread)"
            out({"type": "assistant", "message": {"content": [{"type": "text", "text": answer}]}})
            out({"type": "result", "subtype": "success", "is_error": False, "result": answer, "session_id": session})
            """;

    /** Everything a turn told its listener. */
    static final class Heard implements AgentBackend.Listener {
        final List<String> sessions = new ArrayList<>(), notes = new ArrayList<>(), steps = new ArrayList<>();
        final StringBuilder out = new StringBuilder();

        @Override public synchronized void activity(String kind, String detail, String path) { steps.add(kind + ": " + detail); }
        @Override public synchronized void step(String kind, String detail, String path, String text, String call) { steps.add(kind + ": " + detail); }
        @Override public void doing(String text) { }
        @Override public synchronized void output(String chunk) { out.append(chunk); }
        @Override public synchronized void session(String id) { sessions.add(id); }
        @Override public synchronized void note(String text) { notes.add(text); }

        synchronized String only(String what) {
            check(sessions.size() == 1, what + ": sessions reported " + sessions);
            return sessions.getFirst();
        }
    }

    static AgentBackend.Turn chat(Team.Agent agent, Path dir, String prompt, String resume) {
        return new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, "SYS", prompt, dir, true, null, List.of(), resume);
    }

    static Path launcher(Path dir, String name, String body, Map<String, String> env) throws Exception {
        Path script = dir.resolve(name + ".py"), sh = dir.resolve(name + ".sh");
        Files.writeString(script, body);
        StringBuilder exports = new StringBuilder();
        env.forEach((k, v) -> exports.append(k).append("='").append(v).append("' "));
        Files.writeString(sh, "#!/bin/sh\n" + exports + "exec python3 '" + script + "' \"$@\"\n");
        sh.toFile().setExecutable(true);
        return sh;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-stop-");
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        long settleBefore = LiveSession.Claude.interruptSettleMillis, fuseBefore = LiveSession.Claude.interruptWorkflowMillis;
        long capBefore = LiveSession.Claude.outputCap, graceBefore = CliAgent.interruptGraceMillis;
        try {
            sessionOnEveryEnd(dir, pool);
            gentleStop(dir);
            lostSession(dir);
            workflowInterrupt(dir, pool);
            deniedPermission(dir);
        } finally {
            LiveSession.Claude.interruptSettleMillis = settleBefore;
            LiveSession.Claude.interruptWorkflowMillis = fuseBefore;
            LiveSession.Claude.outputCap = capBefore;
            CliAgent.interruptGraceMillis = graceBefore;
            pool.shutdownNow();
            deleteTree(dir);
        }
        System.out.println("PASS: the session survives every way a turn ends (interrupt, force stop, output cap, crash), "
                + "gentle stops, a lost session starting fresh once, a workflow interrupt settling early, a permission request denied instead of hanging");
    }

    // ── 1. The session is reported on every end path ──────────────────────

    static void sessionOnEveryEnd(Path root, ExecutorService pool) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ends"));
        Path log = dir.resolve("log.txt");
        Files.writeString(log, "");
        Path sh = launcher(dir, "claude", FAKE_CLAUDE, Map.of("FAKE_LOG", log.toString()));
        CliAgent agent = new CliAgent(Map.of("claude", sh.toString())).withLiveSessions(true);
        Team.Agent ui = new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "");
        try {
            // A plain turn first, to learn what the session id is.
            Heard first = new Heard();
            String reply = agent.run(chat(ui, dir, "Hello", null), first, new AgentBackend.Cancel());
            // The role leads a session's first message now, so the fake echoes it back before the message itself.
            check(reply.startsWith("Handled ") && reply.endsWith("Hello"), "first turn: " + reply);
            String sid = first.only("a finished turn");
            check(sid.startsWith("sess-"), "a session id: " + sid);

            // Interrupted mid-turn.
            Heard heard = new Heard();
            Future<String> hanging = pool.submit(() -> agent.run(chat(ui, dir, "HANG", sid), heard, new AgentBackend.Cancel()));
            Thread.sleep(300);
            check(agent.interrupt("ui"), "interrupt accepted");
            ends(hanging, AgentBackend.Interrupted.class, "an interrupted turn");
            check(heard.only("an interrupt").equals(sid), "the interrupted turn kept its session: " + heard.sessions);

            // Force stopped: the process is killed under the turn, which used to lose the id.
            Heard killed = new Heard();
            AgentBackend.Cancel cancel = new AgentBackend.Cancel();
            Future<String> stopping = pool.submit(() -> agent.run(chat(ui, dir, "HANG", sid), killed, cancel));
            Thread.sleep(300);
            cancel.cancel();
            ends(stopping, AgentBackend.Stopped.class, "a force stopped turn");
            check(killed.only("a force stop").equals(sid), "a force stop keeps the session too: " + killed.sessions);

            // The output cap.
            LiveSession.Claude.outputCap = 60_000;
            Heard flooded = new Heard();
            ends(pool.submit(() -> agent.run(chat(ui, dir, "FLOOD", sid), flooded, new AgentBackend.Cancel())), java.io.IOException.class, "an overflowing turn");
            check(flooded.only("the output cap").equals(sid), "the session survives the output cap: " + flooded.sessions);
            LiveSession.Claude.outputCap = CliAgent.OUTPUT_CAP;

            // A CLI that dies mid-turn: the session it had started is still reported (a fresh turn, so a fresh id).
            Heard crashed = new Heard();
            ends(pool.submit(() -> agent.run(chat(ui, dir, "CRASH", null), crashed, new AgentBackend.Cancel())), Exception.class, "a crashed CLI");
            check(crashed.only("a crash").startsWith("sess-"), "the session survives a crash: " + crashed.sessions);
        } finally {
            agent.close();
        }
    }

    // ── 2. A CLI that can't be interrupted in place is asked, not killed ──

    static void gentleStop(Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("gentle"));
        Path log = dir.resolve("log.txt"), done = dir.resolve("done.txt");
        Files.writeString(log, "");
        Path sh = launcher(dir, "opencode", FAKE_OPENCODE, Map.of("FAKE_LOG", log.toString(), "FAKE_DONE", done.toString()));
        CliAgent agent = new CliAgent(Map.of("opencode", sh.toString()));
        Team.Agent util = new Team.Agent("util", "Util", "opencode", "opencode/big-pickle", "Looks things up.", "");
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Heard heard = new Heard();
            Future<String> running = pool.submit(() -> agent.run(chat(util, dir, "Look it up", null), heard, new AgentBackend.Cancel()));
            long until = System.currentTimeMillis() + 5000;
            while (!Files.exists(log) || Files.readString(log).isBlank()) {
                if (System.currentTimeMillis() > until) throw new AssertionError("the stand-in opencode never started");
                Thread.sleep(20);
            }
            Thread.sleep(150);
            long at = System.currentTimeMillis();
            check(agent.interrupt("util"), "interrupt accepted");
            ends(running, AgentBackend.Interrupted.class, "a gently stopped turn");
            long took = System.currentTimeMillis() - at;
            check(took < 2_000, "it ended without waiting out the grace: " + took + "ms");
            check(Files.exists(done), "the CLI was asked to stop (SIGTERM), not killed: " + Files.list(dir).toList());
            check(heard.only("a gentle stop").equals("ses_gentle"), "and its session was kept: " + heard.sessions);
        } finally {
            pool.shutdownNow();
            agent.close();
        }
    }

    // ── 3/4. A session that has gone: one fresh start, said out loud ──────

    static void lostSession(Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("lost"));
        Path log = dir.resolve("log.txt");
        Files.writeString(log, "");
        Path sh = launcher(dir, "claude", FAKE_LOST, Map.of("FAKE_LOG", log.toString()));
        CliAgent agent = new CliAgent(Map.of("claude", sh.toString()));
        Team.Agent ui = new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "");
        int before = CliAgent.resumeRetries.get();
        try {
            Heard heard = new Heard();
            AgentBackend.Turn turn = new AgentBackend.Turn(ui, AgentBackend.Purpose.CHAT, "SYS", "carry on", dir, true, null, List.of(),
                    "sess-gone", "The whole story, written out again.");
            String reply = agent.run(turn, heard, new AgentBackend.Cancel());
            check(reply.startsWith("fresh answer"), "the turn still answers: " + reply);
            check(reply.contains("told it lost the thread"), "the fresh turn was told why it is fresh: " + reply);
            check(CliAgent.resumeRetries.get() == before + 1, "counted one fresh start: " + CliAgent.resumeRetries.get());
            check(heard.notes.size() == 1 && heard.notes.getFirst().equals("UI lead's earlier session couldn't be continued; it started a fresh one."),
                    "the chat is told: " + heard.notes);
            long starts = Files.readAllLines(log).stream().filter(l -> l.startsWith("start ")).count();
            check(starts == 2, "tried the resume once, then once fresh: " + Files.readString(log));
            check(heard.sessions.size() == 1 && heard.sessions.getFirst().startsWith("sess-"), "the new session is reported: " + heard.sessions);
        } finally {
            agent.close();
        }
    }

    // ── 5. Interrupting a turn whose workflow won't stop ──────────────────

    static void workflowInterrupt(Path root, ExecutorService pool) throws Exception {
        Path dir = Files.createDirectories(root.resolve("workflow"));
        Path log = dir.resolve("log.txt");
        Files.writeString(log, "");
        Path sh = launcher(dir, "claude", FAKE_CLAUDE, Map.of("FAKE_LOG", log.toString()));
        CliAgent agent = new CliAgent(Map.of("claude", sh.toString())).withLiveSessions(true);
        Team.Agent ui = new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "");
        // The long fuse is the one a workflow turn gets; the settle below must end the turn well before it.
        LiveSession.Claude.interruptWorkflowMillis = 12_000;
        try {
            Heard heard = new Heard();
            Future<String> running = pool.submit(() -> agent.run(chat(ui, dir, "WORKFLOW", null), heard, new AgentBackend.Cancel()));
            // Wait for the model to have answered and gone quiet with the task still listed.
            long until = System.currentTimeMillis() + 8000;
            while (!heard.out.toString().contains("launched")) {
                if (System.currentTimeMillis() > until) throw new AssertionError("the workflow never launched: " + heard.out);
                Thread.sleep(20);
            }
            Thread.sleep(200);
            long at = System.currentTimeMillis();
            check(agent.interrupt("ui"), "interrupt accepted");
            ends(running, AgentBackend.Interrupted.class, "a workflow turn interrupted");
            long took = System.currentTimeMillis() - at;
            check(took < 6_000, "it settled once the model went quiet instead of waiting out the fuse: " + took + "ms");
            String seen = Files.readString(log);
            check(seen.contains("control stop_task"), "the workflow was asked to stop first: " + seen);
            check(seen.contains("control interrupt"), "then the turn was interrupted: " + seen);
            String sid = heard.only("a workflow interrupt");
            check(sid.startsWith("sess-"), "the session is kept: " + sid);
            // The CLI still owes work, so its process is closed rather than reused; the next turn resumes the session.
            until = System.currentTimeMillis() + 5000;
            while (agent.liveCount() > 0 && System.currentTimeMillis() < until) Thread.sleep(20);
            check(agent.liveCount() == 0, "the process the workflow still runs in is closed, not reused");
            Heard next = new Heard();
            String after = agent.run(chat(ui, dir, "Continue", sid), next, new AgentBackend.Cancel());
            check(after.equals("Handled Continue"), "the next turn answers: " + after);
            check(Files.readString(log).contains("resume=" + sid), "and continues the same conversation: " + Files.readString(log));
        } finally {
            agent.close();
        }
    }

    // ── A permission request answers instead of hanging ───────────────────

    static void deniedPermission(Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("asks"));
        Path log = dir.resolve("log.txt");
        Files.writeString(log, "");
        Path sh = launcher(dir, "claude", FAKE_CLAUDE, Map.of("FAKE_LOG", log.toString()));
        CliAgent agent = new CliAgent(Map.of("claude", sh.toString())).withLiveSessions(true);
        Team.Agent ui = new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "");
        try {
            Heard heard = new Heard();
            long at = System.currentTimeMillis();
            String reply = agent.run(chat(ui, dir, "ASKS", null), heard, new AgentBackend.Cancel());
            long took = System.currentTimeMillis() - at;
            check(reply.contains("got \"deny\""), "a permission Pointbridge can't put to the user is denied, not left hanging: " + reply);
            check(took < 5_000, "answered at once: " + took + "ms");
            check(heard.steps.stream().anyMatch(s -> s.startsWith("error: Denied: Bash")), "and the chat shows the denial: " + heard.steps);
        } finally {
            agent.close();
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    static void ends(Future<String> turn, Class<?> how, String what) throws Exception {
        try {
            String reply = turn.get(30, TimeUnit.SECONDS);
            throw new AssertionError(what + " returned instead: " + reply);
        } catch (ExecutionException e) {
            check(how.isInstance(e.getCause()), what + " ended as " + e.getCause());
        }
    }

    static void deleteTree(Path dir) throws Exception {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) { }
            });
        }
    }
}
