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
                reply = "Handled " + " + ".join(consumed)
                if earlier: reply += " | knows " + ", ".join(earlier)
                if resumed: reply += " | resumed " + resumed
                out({"type": "assistant", "message": {"content": [{"type": "text", "text": reply}]}})
                out({"type": "result", "subtype": "success", "is_error": False, "result": reply, "session_id": session})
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
            check(first.equals("Handled Hello STEPS=2"), "first turn: " + first);
            check(starts(log) == 1 && Files.readString(log).contains("input=True replay=True bg=1"), "started with stream-json input, replays and background tasks off: " + Files.readString(log));
            String sid = session.get();
            check(sid != null && sid.startsWith("sess-"), "session reported: " + sid);

            ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
            Future<String> working = pool.submit(() -> agent.run(chat(ui, dir, "Refactor STEPS=6", sid), listener, new AgentBackend.Cancel()));
            Thread.sleep(250);
            check(agent.deliver("ui", "also the footer"), "delivered mid-turn");
            String combined = working.get(10, TimeUnit.SECONDS);
            check(combined.startsWith("Handled Refactor STEPS=6 + also the footer") && combined.contains("knows Hello STEPS=2"), "one turn took both, in the same process and session: " + combined);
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

            // Coordination turns stay one-shot processes.
            check(!new AgentBackend.Turn(ui, AgentBackend.Purpose.DECIDE, "S", "p", dir, false).conversational() && chat(ui, dir, "x", null).conversational(), "only chat and work turns are live");
            pool.shutdownNow();
        } finally {
            agent.close();
            Attachments.deleteTree(dir);
        }
        System.out.println("PASS: live CLI sessions (Claude stream-json, Codex app server): messages into running turns and late ones, interrupt keeping the process and session, reuse, resume after a changed setup or idle close, fresh turns, cancel, idle cap, codex arguments");
    }

    static AgentBackend.Turn chat(Team.Agent agent, Path dir, String prompt, String resume) {
        return new AgentBackend.Turn(agent, AgentBackend.Purpose.CHAT, "SYS", prompt, dir, true, null, List.of(), resume);
    }

    static long starts(Path log) throws Exception {
        return Files.readAllLines(log).stream().filter(l -> l.startsWith("start ")).count();
    }
}
