import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Live CLI sessions ({@link LiveSession}) through {@link CliAgent} with a stand-in Claude Code that speaks stream-json on
 * stdin and stdout the way the real one does (replays, results, the interrupt control request): a message delivered
 * mid-turn lands in that turn, a late one gets the turn Claude starts for it, an interrupt ends the turn but not the
 * process, the next turn reuses the process for the same session, a changed setup or a closed process resumes the session
 * in a new one, cancel kills, and idle sessions close.
 */
public class SessionTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static final String FAKE = """
            import sys, json, os, select, time, uuid
            args = sys.argv[1:]
            log = os.environ["FAKE_LOG"]
            resumed = args[args.index("--resume") + 1] if "--resume" in args else None
            session = resumed or "sess-" + uuid.uuid4().hex[:8]
            with open(log, "a") as f:
                f.write("start pid=%d resume=%s input=%s replay=%s bg=%s\\n" % (os.getpid(), resumed, "--input-format" in args, "--replay-user-messages" in args, os.environ.get("CLAUDE_CODE_DISABLE_BACKGROUND_TASKS")))
            def out(o):
                sys.stdout.write(json.dumps(o) + "\\n"); sys.stdout.flush()
            def text_of(m):
                return m["message"]["content"][0]["text"]
            memory, queue = [], []
            def reply(t):
                out({"type": "assistant", "message": {"content": [{"type": "text", "text": t}]}})
                out({"type": "result", "subtype": "success", "is_error": False, "result": t, "session_id": session})
            def launch(tid, name):
                out({"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "wf-" + tid, "name": "Workflow", "input": {"scriptPath": "/tmp/probe-%s.js" % name}}]}})
                out({"type": "system", "subtype": "background_tasks_changed", "tasks": [{"task_id": tid, "task_type": "local_workflow", "description": "probe"}]})
                out({"type": "system", "subtype": "task_started", "task_id": tid, "tool_use_id": "wf-" + tid, "task_type": "local_workflow", "workflow_name": "probe-" + name, "description": "probe"})
                out({"type": "user", "message": {"content": [{"type": "tool_result", "tool_use_id": "wf-" + tid, "content": "Workflow launched in background. Task ID: " + tid}]}})
            def progress(tid, state, tokens, pad=""):
                out({"type": "system", "subtype": "task_progress", "task_id": tid, "tool_use_id": "wf-" + tid, "description": "Ping: pinger" + pad, "usage": {"total_tokens": tokens, "tool_uses": 1, "duration_ms": 300},
                     "workflow_progress": [{"type": "workflow_phase", "index": 1, "title": "Ping"}, {"type": "workflow_agent", "index": 1, "label": "pinger", "phaseIndex": 1, "model": "haiku", "state": state, "tokens": tokens}]})
            def ended(tid, status="completed"):
                out({"type": "system", "subtype": "background_tasks_changed", "tasks": []})
                out({"type": "system", "subtype": "task_updated", "task_id": tid, "patch": {"status": "killed" if status == "stopped" else status}})
                out({"type": "system", "subtype": "task_notification", "task_id": tid, "tool_use_id": "wf-" + tid, "status": status, "summary": "Dynamic workflow done"})
            def answer_control(m):
                out({"type": "control_response", "response": {"subtype": "success", "request_id": m["request_id"]}})
            def workflow(kind):
                if kind == "quick":
                    # The notice comes before the launching turn's result: finishing when the task list empties would be wrong.
                    launch("w1", "quick"); progress("w1", "start", 1200); time.sleep(0.2); progress("w1", "done", 2400)
                    ended("w1"); reply("launched quick")
                    out({"type": "system", "subtype": "init", "session_id": session}); reply("quick result: pong")
                elif kind == "slow":
                    launch("w2", "slow"); reply("launched slow")
                    deadline = time.time() + 1.5
                    while time.time() < deadline:
                        l = next_line(max(0, deadline - time.time()))
                        if l is None: break
                        if l == "EOF": sys.exit(0)
                        m = json.loads(l)
                        if m.get("type") == "control_request": answer_control(m); continue
                        if m.get("type") == "user":
                            out({"type": "system", "subtype": "init", "session_id": session})
                            out({"type": "user", "isReplay": True, "message": {"role": "user", "content": [{"type": "text", "text": text_of(m)}]}})
                            reply("working on it")
                    ended("w2"); out({"type": "system", "subtype": "init", "session_id": session}); reply("slow done")
                elif kind == "hang":
                    launch("w3", "hang"); reply("launched hang")
                    while True:
                        l = next_line(10)
                        if l is None or l == "EOF": sys.exit(0)
                        m = json.loads(l)
                        if m.get("type") == "control_request":
                            # Interrupting an idle model: the workflow is killed, and no result comes.
                            ended("w3", "stopped"); answer_control(m); return
                elif kind == "busyinterrupt":
                    launch("w4", "busy")
                    for i in range(60):
                        out({"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "b%d" % i, "name": "Bash", "input": {"command": "step %d" % i}}]}})
                        l = next_line(0.15)
                        if l == "EOF": sys.exit(0)
                        if l is None: continue
                        m = json.loads(l)
                        if m.get("type") == "control_request":
                            out({"type": "system", "subtype": "task_notification", "task_id": "w4", "tool_use_id": "wf-w4", "status": "stopped", "summary": "busy"})
                            out({"type": "system", "subtype": "background_tasks_changed", "tasks": []})
                            answer_control(m)
                            out({"type": "user", "message": {"role": "user", "content": [{"type": "text", "text": "[Request interrupted by user]"}]}})
                            out({"type": "result", "subtype": "error_during_execution", "is_error": True, "session_id": session})
                            return
                elif kind == "nofollow":
                    launch("w5", "nofollow"); reply("launched nofollow"); time.sleep(0.1); ended("w5")
                elif kind == "latemsg":
                    # A message taken but not replayed before the result, with the workflow still running: waiting for that
                    # message's own turn (a 5-second fuse) must not end the turn while the workflow runs.
                    launch("w7", "latemsg")
                    held, deadline = None, time.time() + 2.0
                    while held is None and time.time() < deadline:
                        l = next_line(max(0, deadline - time.time()))
                        if l is None: break
                        if l == "EOF": sys.exit(0)
                        m = json.loads(l)
                        if m.get("type") == "control_request": answer_control(m); continue
                        if m.get("type") == "user": held = text_of(m)
                    reply("launched latemsg")
                    time.sleep(0.8)
                    if held:
                        out({"type": "system", "subtype": "init", "session_id": session})
                        out({"type": "user", "isReplay": True, "message": {"role": "user", "content": [{"type": "text", "text": held}]}})
                        reply("answered " + held)
                    ended("w7")
                    out({"type": "system", "subtype": "init", "session_id": session}); reply("latemsg done: pong")
                elif kind == "flood":
                    launch("w6", "flood")
                    for i in range(300): progress("w6", "start", 10 * i, "x" * 2000)
                    ended("w6"); reply("launched flood")
                    out({"type": "system", "subtype": "init", "session_id": session}); reply("flood done")
            def next_line(timeout=None):
                if queue: return queue.pop(0)
                if timeout is not None:
                    r, _, _ = select.select([sys.stdin], [], [], timeout)
                    if not r: return None
                line = sys.stdin.readline()
                return line if line else "EOF"
            while True:
                line = next_line()
                if line == "EOF": break
                msg = json.loads(line)
                if msg.get("type") == "control_request":
                    out({"type": "control_response", "response": {"subtype": "success", "request_id": msg["request_id"]}}); continue
                if msg.get("type") != "user": continue
                text = text_of(msg)
                out({"type": "system", "subtype": "init", "session_id": session})
                out({"type": "user", "isReplay": True, "message": {"role": "user", "content": [{"type": "text", "text": text}]}})
                if "WORKFLOW=" in text:
                    workflow(text.split("WORKFLOW=")[1].split()[0])
                    continue
                consumed, interrupted = [text], False
                steps = int(text.split("STEPS=")[1].split()[0]) if "STEPS=" in text else 2
                for i in range(steps):
                    out({"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "t%d" % i, "name": "Bash", "input": {"command": "step %d" % i}}]}})
                    deadline = time.time() + 0.15
                    while time.time() < deadline:
                        l = next_line(max(0, deadline - time.time()))
                        if l is None: break
                        if l == "EOF": sys.exit(0)
                        m = json.loads(l)
                        if m.get("type") == "control_request":
                            out({"type": "control_response", "response": {"subtype": "success", "request_id": m["request_id"]}})
                            out({"type": "user", "message": {"role": "user", "content": [{"type": "text", "text": "[Request interrupted by user]"}]}})
                            out({"type": "result", "subtype": "error_during_execution", "is_error": True, "session_id": session})
                            interrupted = True; break
                        if m.get("type") == "user":
                            consumed.append(text_of(m))
                            out({"type": "user", "isReplay": True, "message": {"role": "user", "content": [{"type": "text", "text": text_of(m)}]}})
                    if interrupted: break
                    out({"type": "user", "message": {"content": [{"type": "tool_result", "tool_use_id": "t%d" % i, "content": "ok"}]}})
                earlier = list(memory)
                memory += consumed
                if interrupted: continue
                if "PAUSE" in text: time.sleep(0.6)
                answer = "Handled " + " + ".join(consumed)
                if earlier: answer += " | knows " + ", ".join(earlier)
                if resumed: answer += " | resumed " + resumed
                out({"type": "assistant", "message": {"content": [{"type": "text", "text": answer}]}})
                out({"type": "result", "subtype": "success", "is_error": False, "result": answer, "session_id": session})
            """;

    static final String FAKE_CODEX = """
            import sys, json, os, select, time, uuid, threading
            log = os.environ["FAKE_LOG"]
            with open(log, "a") as f: f.write("codex start pid=%d args=%s\\n" % (os.getpid(), " ".join(sys.argv[1:])))
            lock = threading.Lock()
            def out(o):
                with lock:
                    sys.stdout.write(json.dumps(o) + "\\n"); sys.stdout.flush()
            threads = {}
            state = {"turn": None, "inbox": [], "interrupt": False}
            def run_turn(thread, turn_id, text, steps):
                out({"jsonrpc": "2.0", "method": "turn/started", "params": {"threadId": thread, "turn": {"id": turn_id, "status": "inProgress"}}})
                for i in range(steps):
                    item = {"type": "commandExecution", "id": "c%d" % i, "command": "/usr/bin/bash -lc 'step %d'" % i, "status": "inProgress"}
                    out({"jsonrpc": "2.0", "method": "item/started", "params": {"threadId": thread, "turnId": turn_id, "item": item}})
                    time.sleep(0.15)
                    if state["interrupt"]:
                        out({"jsonrpc": "2.0", "method": "turn/completed", "params": {"threadId": thread, "turn": {"id": turn_id, "status": "interrupted", "error": None}}})
                        threads[thread] += [text] + state["inbox"]; state["inbox"] = []; state["turn"] = None; state["interrupt"] = False
                        return
                    item.update({"exitCode": 0, "aggregatedOutput": "ok", "status": "completed"})
                    out({"jsonrpc": "2.0", "method": "item/completed", "params": {"threadId": thread, "turnId": turn_id, "item": item}})
                consumed = [text] + state["inbox"]; state["inbox"] = []
                earlier = list(threads[thread]); threads[thread] += consumed
                reply = "Handled " + " + ".join(consumed) + ((" | knows " + ", ".join(earlier)) if earlier else "")
                out({"jsonrpc": "2.0", "method": "item/completed", "params": {"threadId": thread, "turnId": turn_id, "item": {"type": "agentMessage", "id": "m", "text": reply}}})
                state["turn"] = None
                out({"jsonrpc": "2.0", "method": "turn/completed", "params": {"threadId": thread, "turn": {"id": turn_id, "status": "completed", "error": None}}})
            for line in sys.stdin:
                m = json.loads(line)
                method, mid, params = m.get("method"), m.get("id"), m.get("params") or {}
                if method == "initialize": out({"jsonrpc": "2.0", "id": mid, "result": {}})
                elif method == "thread/start":
                    t = str(uuid.uuid4()); threads[t] = []
                    with open(log, "a") as f: f.write("thread/start sandbox=%s approval=%s dev=%s\\n" % (params.get("sandbox"), params.get("approvalPolicy"), bool(params.get("developerInstructions"))))
                    out({"jsonrpc": "2.0", "id": mid, "result": {"thread": {"id": t}}})
                elif method == "thread/resume":
                    t = params["threadId"]; threads.setdefault(t, ["(resumed)"])
                    out({"jsonrpc": "2.0", "id": mid, "result": {"thread": {"id": t}}})
                elif method == "turn/start":
                    text = params["input"][0]["text"]; turn_id = str(uuid.uuid4()); state["turn"] = turn_id
                    steps = int(text.split("STEPS=")[1].split()[0]) if "STEPS=" in text else 2
                    out({"jsonrpc": "2.0", "id": mid, "result": {"turn": {"id": turn_id, "status": "inProgress"}}})
                    threading.Thread(target=run_turn, args=(params["threadId"], turn_id, text, steps), daemon=True).start()
                elif method == "turn/steer":
                    if state["turn"] and params["expectedTurnId"] == state["turn"]:
                        state["inbox"].append(params["input"][0]["text"]); out({"jsonrpc": "2.0", "id": mid, "result": {"turnId": state["turn"]}})
                    else: out({"jsonrpc": "2.0", "id": mid, "error": {"code": -32600, "message": "no active turn"}})
                elif method == "turn/interrupt":
                    state["interrupt"] = True; out({"jsonrpc": "2.0", "id": mid, "result": {}})
            """;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-sessions-");
        Path script = dir.resolve("fake_claude.py"), log = dir.resolve("log.txt"), launcher = dir.resolve("claude.sh");
        Files.writeString(script, FAKE);
        Files.writeString(log, "");
        Files.writeString(launcher, "#!/bin/sh\nFAKE_LOG='" + log + "' exec python3 '" + script + "' \"$@\"\n");
        launcher.toFile().setExecutable(true);
        CliAgent agent = new CliAgent(Map.of("claude", launcher.toString())).withLiveSessions(true);
        LiveSession.Claude.lateMessageMillis = 3000;
        try {
            Team.Agent ui = new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "");
            AtomicReference<String> session = new AtomicReference<>();
            AgentBackend.Listener listener = new AgentBackend.Listener() {
                @Override public void activity(String kind, String detail, String path) { }
                @Override public void doing(String text) { }
                @Override public void output(String chunk) { }
                @Override public void session(String id) { session.set(id); }
            };

            // A turn, then one delivered while it works.
            String first = agent.run(chat(ui, dir, "Hello STEPS=2", null), listener, new AgentBackend.Cancel());
            // The first message of a session carries the role (it is no longer an appended system prompt); later ones don't.
            check(first.startsWith("Handled SYS") && first.endsWith("Hello STEPS=2"), "first turn: " + first);
            check(starts(log) == 1 && Files.readString(log).contains("input=True replay=True bg=1"), "started with stream-json input, replays and background tasks off: " + Files.readString(log));
            String sid = session.get();
            check(sid != null && sid.startsWith("sess-"), "session reported: " + sid);

            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            Future<String> working = pool.submit(() -> agent.run(chat(ui, dir, "Refactor STEPS=6", sid), listener, new AgentBackend.Cancel()));
            Thread.sleep(250);
            check(agent.deliver("ui", "also the footer"), "delivered mid-turn");
            String combined = working.get(10, TimeUnit.SECONDS);
            check(combined.startsWith("Handled Refactor STEPS=6 + also the footer") && combined.contains("Hello STEPS=2"), "one turn took both, in the same process and session: " + combined);
            check(starts(log) == 1, "the same process was reused: " + Files.readString(log));
            check(!agent.deliver("ui", "nobody is working"), "nothing to deliver to between turns");

            // A message that comes too late for the turn gets the turn Claude starts for it; the reply is both.
            Future<String> late = pool.submit(() -> agent.run(chat(ui, dir, "Quick STEPS=1 PAUSE", sid), listener, new AgentBackend.Cancel()));
            Thread.sleep(400);
            check(agent.deliver("ui", "one more thing"), "delivered while the reply is being written");
            String both = late.get(10, TimeUnit.SECONDS);
            check(both.contains("Handled Quick STEPS=1 PAUSE") && both.contains("Handled one more thing"), "the late message's turn joins the reply: " + both);

            // Interrupt: the turn ends, the process and session stay, and the next turn continues them.
            Future<String> interrupted = pool.submit(() -> agent.run(chat(ui, dir, "Long STEPS=40", sid), listener, new AgentBackend.Cancel()));
            Thread.sleep(300);
            check(agent.interrupt("ui"), "interrupt accepted");
            try {
                interrupted.get(10, TimeUnit.SECONDS);
                throw new AssertionError("an interrupted turn returned");
            } catch (ExecutionException e) {
                check(e.getCause() instanceof AgentBackend.Interrupted, "ends with Interrupted: " + e.getCause());
            }
            check(agent.liveCount() == 1 && starts(log) == 1, "the process survives an interrupt");
            String after = agent.run(chat(ui, dir, "Continue", sid), listener, new AgentBackend.Cancel());
            check(after.contains("Handled Continue") && after.contains("Long STEPS=40"), "the next turn knows the interrupted one: " + after);
            check(!agent.interrupt("ui"), "nothing to interrupt between turns");

            // A different setup (another folder) resumes the session in a new process; so does one closed while idle.
            Path elsewhere = Files.createDirectories(dir.resolve("other"));
            String moved = agent.run(chat(ui, elsewhere, "Moved", sid), listener, new AgentBackend.Cancel());
            check(starts(log) == 2 && moved.contains("resumed " + sid), "a changed setup starts a new process continuing the session: " + moved);
            CliAgent.liveIdleMillis = 200;
            agent.run(chat(ui, elsewhere, "Before idle", sid), listener, new AgentBackend.Cancel());
            long until = System.currentTimeMillis() + 5000;
            while (agent.liveCount() > 0 && System.currentTimeMillis() < until) Thread.sleep(20);
            check(agent.liveCount() == 0, "an idle session closes");
            String back = agent.run(chat(ui, elsewhere, "Back", sid), listener, new AgentBackend.Cancel());
            check(starts(log) == 3 && back.contains("resumed " + sid), "and resumes when talked to again: " + back);
            CliAgent.liveIdleMillis = 10 * 60_000;

            // A turn starting fresh (no session to continue) never reuses another conversation's process.
            agent.run(chat(ui, elsewhere, "Fresh", null), listener, new AgentBackend.Cancel());
            check(starts(log) == 4, "a fresh turn gets its own process");

            // Cancel kills the process.
            AgentBackend.Cancel cancel = new AgentBackend.Cancel();
            Future<String> killed = pool.submit(() -> agent.run(chat(ui, elsewhere, "Endless STEPS=60", session.get()), listener, cancel));
            Thread.sleep(300);
            cancel.cancel();
            try {
                killed.get(10, TimeUnit.SECONDS);
                throw new AssertionError("a cancelled turn returned");
            } catch (ExecutionException e) {
                check(e.getCause() instanceof AgentBackend.Stopped, "cancel ends with Stopped: " + e.getCause());
            }
            until = System.currentTimeMillis() + 5000;
            while (agent.liveCount() > 0 && System.currentTimeMillis() < until) Thread.sleep(20);
            check(agent.liveCount() == 0, "a killed session is gone");

            // At most liveIdleMax idle sessions stay open.
            CliAgent.liveIdleMax = 1;
            Team.Agent dev = new Team.Agent("dev", "UI engineer", "claude", "", "Panels.", "ui");
            agent.run(chat(ui, dir, "A", null), listener, new AgentBackend.Cancel());
            agent.run(chat(dev, dir, "B", null), listener, new AgentBackend.Cancel());
            check(agent.liveCount() == 1, "the longest idle session closes beyond the cap: " + agent.liveCount());
            CliAgent.liveIdleMax = 3;

            // Codex through its app server: the same behaviour with thread/start, turn/steer and turn/interrupt.
            Path codexScript = dir.resolve("fake_codex.py"), codexLauncher = dir.resolve("codex.sh");
            Files.writeString(codexScript, FAKE_CODEX);
            Files.writeString(codexLauncher, "#!/bin/sh\nFAKE_LOG='" + log + "' exec python3 '" + codexScript + "' \"$@\"\n");
            codexLauncher.toFile().setExecutable(true);
            CliAgent codexAgent = new CliAgent(Map.of("claude", launcher.toString(), "codex", codexLauncher.toString())).withLiveSessions(true);
            try {
                Team.Agent core = new Team.Agent("core", "Core lead", "codex", "", "Runners.", "", "", "--dangerously-bypass-approvals-and-sandbox -c model_verbosity=\"low\"", false);
                String c1 = codexAgent.run(chat(core, dir, "Plan STEPS=1", null), listener, new AgentBackend.Cancel());
                String thread = session.get();
                check(c1.equals("Handled Plan STEPS=1") && thread != null, "codex turn: " + c1);
                check(Files.readString(log).contains("codex start") && Files.readString(log).contains("-c model_verbosity=low") && Files.readString(log).contains("thread/start sandbox=danger-full-access approval=never dev=True"),
                        "the app server gets the agent's config, sandbox and instructions: " + Files.readString(log));
                Future<String> steered = pool.submit(() -> codexAgent.run(chat(core, dir, "Build STEPS=6", thread), listener, new AgentBackend.Cancel()));
                Thread.sleep(300);
                check(codexAgent.deliver("core", "and the tests"), "steered mid-turn");
                String c2 = steered.get(10, TimeUnit.SECONDS);
                check(c2.startsWith("Handled Build STEPS=6 + and the tests") && c2.contains("knows Plan STEPS=1"), "one turn took both in the same thread: " + c2);
                Future<String> cut = pool.submit(() -> codexAgent.run(chat(core, dir, "Long STEPS=40", thread), listener, new AgentBackend.Cancel()));
                Thread.sleep(300);
                check(codexAgent.interrupt("core"), "codex interrupt accepted");
                try {
                    cut.get(10, TimeUnit.SECONDS);
                    throw new AssertionError("an interrupted codex turn returned");
                } catch (ExecutionException e) {
                    check(e.getCause() instanceof AgentBackend.Interrupted, "codex ends with Interrupted: " + e.getCause());
                }
                String c3 = codexAgent.run(chat(core, dir, "Carry on", thread), listener, new AgentBackend.Cancel());
                check(c3.contains("Handled Carry on") && c3.contains("Long STEPS=40") && codexAgent.liveCount() == 1, "the thread continues after the interrupt: " + c3);
                check(LiveSession.Codex.setup(List.of("--oss"), true) == null && LiveSession.Codex.setup(List.of("-s", "read-only"), true).sandbox().equals("read-only")
                        && LiveSession.Codex.setup(List.of(), false).sandbox().equals("read-only"), "arguments the app server can't take keep codex exec");
            } finally {
                codexAgent.close();
            }

            workflows(dir, pool);

            // Coordination turns stay one-shot processes.
            check(!new AgentBackend.Turn(ui, AgentBackend.Purpose.DECIDE, "S", "p", dir, false).conversational() && chat(ui, dir, "x", null).conversational(), "only chat and work turns are live");
            pool.shutdownNow();
        } finally {
            agent.close();
            Attachments.deleteTree(dir);
        }
        System.out.println("PASS: live CLI sessions (Claude stream-json, Codex app server): messages into running turns and late ones, interrupt keeping the process and session, reuse, resume after a changed setup or idle close, fresh turns, cancel, idle cap, codex arguments");
    }

    /** What a workflow turn told its listener. */
    static final class Recording implements AgentBackend.Listener {
        final List<String> interims = new CopyOnWriteArrayList<>(), output = new CopyOnWriteArrayList<>();
        final Map<String, String> kinds = new ConcurrentHashMap<>(), results = new ConcurrentHashMap<>();
        volatile String session;
        @Override public void activity(String kind, String detail, String path) { }
        @Override public void step(String kind, String detail, String path, String text, String call) { if (call != null) kinds.put(call, kind); }
        @Override public void result(String call, String output, Integer exit, boolean failed) { if (call != null && output != null) results.put(call, output); }
        @Override public void doing(String text) { }
        @Override public void output(String chunk) { output.add(chunk); }
        @Override public void session(String id) { session = id; }
        @Override public void interim(String text) { interims.add(text); }
    }

    /**
     * Claude Code workflows in a live CLI: the turn waits for the workflow and the answer Claude Code gives after it (even
     * when the notice comes before the launching turn's result), posts what's said meanwhile, survives idle closing while it
     * waits, ends on an interrupt whether the model was idle or busy, gives up on a follow-up that never comes, and keeps
     * progress floods out of the output cap.
     */
    static void workflows(Path dir, ExecutorService pool) throws Exception {
        Path log = dir.resolve("workflow-log.txt"), launcher = dir.resolve("claude-workflow.sh");
        Files.writeString(log, "");
        Files.writeString(launcher, "#!/bin/sh\nFAKE_LOG='" + log + "' exec python3 '" + dir.resolve("fake_claude.py") + "' \"$@\"\n");
        launcher.toFile().setExecutable(true);
        CliAgent agent = new CliAgent(Map.of("claude", launcher.toString())).withLiveSessions(true);
        Team.Agent dev = new Team.Agent("dev", "Backend dev", "claude", "", "Servers.", "", "ultracode", "--dangerously-skip-permissions");
        long idleBefore = CliAgent.liveIdleMillis;
        try {
            CliAgent.liveIdleMillis = 200;
            // T1: quick.
            Recording quick = new Recording();
            String first = agent.run(chat(dev, dir, "Go WORKFLOW=quick", null), quick, new AgentBackend.Cancel());
            check(first.equals("quick result: pong"), "the turn returns the answer after the workflow: " + first);
            check(quick.interims.equals(List.of("launched quick")), "the launching reply is posted at once: " + quick.interims);
            String call = quick.kinds.entrySet().stream().filter(e -> e.getValue().equals("workflow")).map(Map.Entry::getKey).findFirst().orElse(null);
            check(call != null && quick.results.get(call).contains("done") && quick.results.get(call).contains("probe-quick"), "a workflow step with its tree: " + quick.results);
            check(starts(log) == 1, "one process");
            String sid = quick.session;

            // T2: slow, with a message delivered while it waits; idle closing (200 ms) mustn't end the waiting CLI.
            Recording slow = new Recording();
            long started = System.currentTimeMillis();
            Future<String> waiting = pool.submit(() -> agent.run(chat(dev, dir, "Go WORKFLOW=slow", sid), slow, new AgentBackend.Cancel()));
            Thread.sleep(500);
            check(agent.deliver("dev", "status?"), "a message is delivered while the turn waits for its workflow");
            String slowReply = waiting.get(10, TimeUnit.SECONDS);
            long took = System.currentTimeMillis() - started;
            check(slowReply.equals("slow done") && took >= 1400, "the turn waited for the workflow: " + slowReply + " after " + took + " ms");
            check(slow.interims.equals(List.of("launched slow", "working on it")), "replies meanwhile are posted at once: " + slow.interims);
            check(agent.liveCount() == 1 && starts(log) == 1, "the waiting CLI wasn't closed for being idle: " + Files.readString(log));
            CliAgent.liveIdleMillis = idleBefore;

            // T3: interrupting while the model is idle and the workflow runs: no result comes, the turn still ends.
            Recording hang = new Recording();
            Future<String> hung = pool.submit(() -> agent.run(chat(dev, dir, "Go WORKFLOW=hang", sid), hang, new AgentBackend.Cancel()));
            Thread.sleep(500);
            long interruptedAt = System.currentTimeMillis();
            check(agent.interrupt("dev"), "interrupt accepted while waiting for a workflow");
            try {
                hung.get(10, TimeUnit.SECONDS);
                throw new AssertionError("an interrupted workflow turn returned");
            } catch (ExecutionException e) {
                check(e.getCause() instanceof AgentBackend.Interrupted && System.currentTimeMillis() - interruptedAt < 1500, "ends with Interrupted at once: " + e.getCause());
            }
            Thread.sleep(200);
            check(hang.output.stream().filter(l -> l.contains("\"init\"")).count() == 1, "no follow-up turn: " + hang.output);
            String after = agent.run(chat(dev, dir, "Carry on", sid), new Recording(), new AgentBackend.Cancel());
            check(after.startsWith("Handled Carry on") && starts(log) == 1, "the next turn reuses the process: " + after);

            // T4: interrupting while the model works with a workflow running.
            Future<String> busy = pool.submit(() -> agent.run(chat(dev, dir, "Go WORKFLOW=busyinterrupt", sid), new Recording(), new AgentBackend.Cancel()));
            Thread.sleep(500);
            check(agent.interrupt("dev"), "interrupt accepted mid-turn");
            try {
                busy.get(10, TimeUnit.SECONDS);
                throw new AssertionError("an interrupted busy turn returned");
            } catch (ExecutionException e) {
                check(e.getCause() instanceof AgentBackend.Interrupted, "busy interrupt ends with Interrupted: " + e.getCause());
            }

            // T5: a follow-up turn that never comes.
            long noticeBefore = LiveSession.Claude.noticeMillis;
            LiveSession.Claude.noticeMillis = 500;
            started = System.currentTimeMillis();
            Recording nofollow = new Recording();
            String gaveUp = agent.run(chat(dev, dir, "Go WORKFLOW=nofollow", sid), nofollow, new AgentBackend.Cancel());
            took = System.currentTimeMillis() - started;
            LiveSession.Claude.noticeMillis = noticeBefore;
            check(gaveUp.equals("launched nofollow") && took >= 450 && took < 5000, "gives up on a missing follow-up with what it has: " + gaveUp + " after " + took + " ms");
            // That CLI still owes the answer it gave up on: it is closed, so its late words can't become the next turn's reply.
            long startsAfterGiveUp = starts(log);
            check(agent.liveCount() == 0 && startsAfterGiveUp == 1, "the abandoned session was closed: " + agent.liveCount() + " live, " + startsAfterGiveUp + " starts");
            String ownReply = agent.run(chat(dev, dir, "Anything new", sid), new Recording(), new AgentBackend.Cancel());
            check(ownReply.startsWith("Handled Anything new") && starts(log) == 2, "the next turn gets its own reply from a fresh process: " + ownReply);

            // T7: a message delivered mid-turn while a workflow runs. The late-message wait (300 ms here) must not end the
            // turn: the workflow would be killed with the process, and "launched …" would become the turn's answer.
            long lateBefore = LiveSession.Claude.lateMessageMillis;
            LiveSession.Claude.lateMessageMillis = 300;
            Recording latemsg = new Recording();
            Future<String> lateTurn = pool.submit(() -> agent.run(chat(dev, dir, "Go WORKFLOW=latemsg", sid), latemsg, new AgentBackend.Cancel()));
            Thread.sleep(400);
            check(agent.deliver("dev", "status?"), "a message is delivered while the workflow runs");
            String lateReply;
            try {
                lateReply = lateTurn.get(20, TimeUnit.SECONDS);
            } finally {
                LiveSession.Claude.lateMessageMillis = lateBefore;
            }
            check(lateReply.equals("latemsg done: pong"), "the answer from after the workflow, not the launch line: " + lateReply);
            check(latemsg.interims.equals(List.of("launched latemsg", "answered status?")), "both mid-workflow replies were posted at once: " + latemsg.interims);

            // T6: a progress flood counts toward neither the cap nor the raw output.
            long capBefore = LiveSession.Claude.outputCap;
            LiveSession.Claude.outputCap = 100_000;
            started = System.currentTimeMillis();
            Recording flood = new Recording();
            String flooded;
            try {
                flooded = agent.run(chat(dev, dir, "Go WORKFLOW=flood", sid), flood, new AgentBackend.Cancel());
            } finally {
                LiveSession.Claude.outputCap = capBefore;
            }
            double seconds = Math.max(1, (System.currentTimeMillis() - started) / 1000.0);
            long condensed = flood.output.stream().filter(l -> l.startsWith("(workflow probe-flood")).count();
            check(flooded.equals("flood done") && flood.output.stream().noneMatch(l -> l.contains("task_progress")), "the flooded turn succeeds without raw progress: " + flooded);
            check(condensed >= 1 && condensed <= 2 * seconds, "a condensed progress line now and then: " + condensed + " in " + seconds + " s");
        } finally {
            CliAgent.liveIdleMillis = idleBefore;
            agent.close();
        }
    }

    static AgentBackend.Turn chat(Team.Agent agent, Path dir, String prompt, String resume) {
        return new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, "SYS", prompt, dir, true, null, List.of(), resume);
    }

    static long starts(Path log) throws Exception {
        return Files.readAllLines(log).stream().filter(l -> l.startsWith("start ")).count();
    }
}
