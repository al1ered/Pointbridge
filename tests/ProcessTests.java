import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Agent processes in chats: provider streams become steps with their full text and results, the Live rows keep their
 * wording, turns end up under the messages they belong to (replies, plans, failures, hand-offs, stops), caps, saving
 * and lazy loading, and the phone's process summaries, endpoint and events.
 */
public class ProcessTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        streams();
        planUsage();
        workflows();
        asking();
        commands();
        model();
        echoes();
        directChat();
        teamRun();
        failureAndHandoff();
        stop();
        routed();
        opencodeInChat();
        persistence();
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            endpoints(rig);
        }
        System.out.println("PASS: Claude/Codex/opencode/Qwen steps and results, thinking flags, caps and budgets, summaries, linking for chats, meetings, plans, reports, failures, hand-offs and stops, saving with kept turns and folded chats, phone summaries, /v1/chat/process and process events");
    }

    /**
     * The plan's windows, exactly as Claude Code sends them: rate_limit_info.unifiedWindows is an OBJECT keyed five_hour /
     * seven_day, and a utilization above 1 is legitimate once a window is over its cap. Read as a list, this reported
     * nothing at all and the meter never drew.
     */
    static void planUsage() {
        Recorder r = new Recorder();
        var cs = new CliAgent.ClaudeStream(Path.of("/tmp"));
        cs.line("{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"status\":\"allowed_warning\",\"resetsAt\":1789000000,"
                + "\"rateLimitType\":\"five_hour\",\"utilization\":0.78,\"unifiedWindows\":{"
                + "\"five_hour\":{\"utilization\":0.78,\"resetsAt\":1789000000},"
                + "\"seven_day\":{\"utilization\":0.19,\"resetsAt\":1789500000}}}}", r);
        check(r.limits.equals(List.of("78/19/1789000000000")), "both windows, with resetsAt in millis");

        Recorder over = new Recorder();
        new CliAgent.ClaudeStream(Path.of("/tmp")).line(
                "{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"unifiedWindows\":{\"five_hour\":{\"utilization\":1.15,\"resetsAt\":1789000000}}}}", over);
        check(over.limits.equals(List.of("100/-1/1789000000000")), "over its cap reads 100%, and an unreported window stays unknown");

        Recorder single = new Recorder();
        new CliAgent.ClaudeStream(Path.of("/tmp")).line(
                "{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"rateLimitType\":\"seven_day\",\"utilization\":0.4,\"resetsAt\":1789000000}}", single);
        check(single.limits.equals(List.of("-1/40/0")), "one window named by rateLimitType, when no unifiedWindows came");

        Recorder none = new Recorder();
        new CliAgent.ClaudeStream(Path.of("/tmp")).line("{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"status\":\"allowed\"}}", none);
        check(none.limits.isEmpty(), "nothing reported when nothing was said");
    }

    // ── Streams ───────────────────────────────────────────────────────────

    record Step(String kind, String detail, String path, String text, String call) {}

    record Result(String call, String output, Integer exit, boolean failed) {}

    /** Records steps, results and the Live rows they make (through the default step → activity path). */
    static final class Recorder implements AgentBackend.Listener {
        final List<Step> steps = new ArrayList<>();
        final List<Result> results = new ArrayList<>();
        final List<String> rows = new ArrayList<>();
        final List<String> doing = new ArrayList<>();

        @Override public void activity(String kind, String detail, String path) { rows.add(kind + ": " + detail); }
        @Override public void step(String kind, String detail, String path, String text, String call) {
            steps.add(new Step(kind, detail, path, text, call));
            AgentBackend.Listener.super.step(kind, detail, path, text, call);
        }
        @Override public void result(String call, String output, Integer exit, boolean failed) { results.add(new Result(call, output, exit, failed)); }
        @Override public void doing(String text) { doing.add(text); }
        @Override public void output(String chunk) { }
        final List<String> limits = new ArrayList<>();
        @Override public void limits(int five, int seven, long resetsAt) { limits.add(five + "/" + seven + "/" + resetsAt); }

        Step first(String kind) { return steps.stream().filter(s -> s.kind().equals(kind)).findFirst().orElse(null); }
    }

    static void streams() throws Exception {
        Path dir = Path.of("/tmp/probe-repo");
        String longThinking = "I'm testing whether 3599 is prime by dividing it by each prime up to its square root.\n\n"
                + "7, 11, 13 and 17 don't divide it; 59 × 61 = 3599, so it isn't prime. " + "x".repeat(300);

        Recorder claude = new Recorder();
        var cs = new CliAgent.ClaudeStream(dir);
        for (String line : List.of(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":" + Conversations.quote(longThinking) + ",\"signature\":\"x\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"y\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"Bash\",\"input\":{\"command\":\"./gradlew build\\n  --info\"}}]}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"toolu_1\",\"content\":[{\"type\":\"text\",\"text\":\"BUILD FAILED\"}],\"is_error\":true}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_2\",\"name\":\"Read\",\"input\":{\"file_path\":\"/tmp/probe-repo/src/A.java\"}}]}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"toolu_2\",\"content\":\"class A {}\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_3\",\"name\":\"WebSearch\",\"input\":{\"query\":\"fabric loom 1.9 mixin refmap\"}}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"Not prime.\"}]}}")) cs.line(line, claude);
        Step think = claude.first("think");
        check(think != null && think.text().equals(longThinking) && think.detail().length() <= 200 && !think.detail().contains("\n"), "thinking keeps its whole text; the Live row stays one clipped line: " + think);
        check(claude.steps.stream().filter(s -> s.kind().equals("think")).count() == 1, "empty (omitted) thinking makes no step");
        Step bash = claude.first("command");
        check(bash.call().equals("toolu_1") && bash.detail().equals("./gradlew build --info") && bash.text().equals("./gradlew build\n  --info"), "a command step has its call id and the full command: " + bash);
        check(claude.results.contains(new Result("toolu_1", "BUILD FAILED", null, true)) && claude.results.contains(new Result("toolu_2", "class A {}", null, false)), "tool results arrive for their calls: " + claude.results);
        check(claude.steps.stream().anyMatch(s -> s.kind().equals("error") && "BUILD FAILED".equals(s.text())), "a failed tool result is still an error row");
        check(claude.first("read").detail().equals("Read src/A.java") && claude.first("read").call().equals("toolu_2"), "reads keep their Live wording");
        check(claude.rows.equals(claude.steps.stream().map(s -> s.kind() + ": " + s.detail()).toList()), "every step is exactly the Live row it replaces: " + claude.rows);
        check(claude.rows.contains("search: Web search: fabric loom 1.9 mixin refmap"), "web search wording");

        Recorder codex = new Recorder();
        var cx = new CliAgent.CodexStream(dir);
        for (String line : Files.readAllLines(RunnerTests.fixture("codex-exec.jsonl"))) cx.line(line, codex);
        cx.line("{\"type\":\"item.completed\",\"item\":{\"id\":\"r1\",\"type\":\"reasoning\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"**Checking the build**\"},{\"type\":\"summary_text\",\"text\":\"Gradle 9 needs JDK 21.\"}]}}", codex);
        cx.line("{\"type\":\"item.completed\",\"item\":{\"id\":\"c9\",\"type\":\"command_execution\",\"command\":\"/usr/bin/bash -lc 'false'\",\"aggregated_output\":\"nope\\n\",\"exit_code\":1,\"status\":\"failed\"}}", codex);
        check(codex.steps.stream().map(Step::kind).toList().equals(List.of("message", "command", "edit", "command", "message", "think", "command")), "codex steps in order: " + codex.steps.stream().map(Step::kind).toList());
        check(codex.steps.get(5).text().equals("**Checking the build**\n\nGradle 9 needs JDK 21."), "reasoning summary parts are joined: " + codex.steps.get(5));
        check(codex.steps.get(6).detail().equals("false (exit 1)") && codex.results.contains(new Result("c9", "nope\n", 1, false)), "a failing command keeps its Live wording and reports its exit and output: " + codex.results);
        check(codex.results.stream().anyMatch(r -> r.call().equals("item_1") && Integer.valueOf(0).equals(r.exit())), "successful commands report exit 0");

        Recorder oc = new Recorder();
        var os = new CliAgent.OpencodeStream(dir);
        for (String line : Files.readAllLines(RunnerTests.fixture("opencode-stream.jsonl"))) os.line(line, oc);
        os.line("{\"type\":\"reasoning\",\"part\":{\"text\":\"3599 / 7 = 514.14.\\n3599 / 59 = 61.\"}}", oc);
        check(oc.results.stream().anyMatch(r -> "made.txt\n".equals(r.output()) && Integer.valueOf(0).equals(r.exit())), "opencode bash output and exit: " + oc.results);
        check(oc.steps.stream().anyMatch(s -> s.kind().equals("think") && s.text().equals("3599 / 7 = 514.14.\n3599 / 59 = 61.")), "opencode reasoning keeps its lines");
        check(oc.rows.equals(oc.steps.stream().map(s -> s.kind() + ": " + s.detail()).toList()), "opencode rows are the steps");

        Recorder qwen = new Recorder();
        var qs = new CliAgent.QwenStream(dir);
        qs.line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"q1\",\"name\":\"run_shell_command\",\"input\":{\"command\":\"ls\"}}]}}", qwen);
        qs.line("{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"q1\",\"content\":\"a\\nb\"}]}}", qwen);
        check(qwen.first("command").call().equals("q1") && qwen.results.equals(List.of(new Result("q1", "a\nb", null, false))), "qwen tools and results: " + qwen.results);
    }

    /** A real live Claude Code turn that ran a one-agent workflow (scrubbed): one workflow step whose output is its tree, replaced as it runs. */
    static void workflows() throws Exception {
        Recorder r = new Recorder();
        var stream = new CliAgent.ClaudeStream(Path.of("/tmp/probe-repo"));
        long doingEvery = CliAgent.ClaudeStream.doingEvery, treeEvery = CliAgent.ClaudeStream.treeEvery;
        for (String line : Files.readAllLines(RunnerTests.fixture("claude-workflow.jsonl"))) stream.line(line, r);
        List<Step> workflows = r.steps.stream().filter(s -> s.kind().equals("workflow")).toList();
        check(workflows.size() == 1 && workflows.getFirst().detail().equals("Workflow wf-quick") && workflows.getFirst().text().equals("/tmp/probe-repo/wf-quick.js"),
                "one workflow step titled by its script: " + workflows);
        String call = workflows.getFirst().call();
        List<Result> outputs = r.results.stream().filter(x -> call.equals(x.call())).toList();
        String tree = outputs.getLast().output();
        check(tree.lines().toList().getLast().equals("Workflow probe-quick: Probe: one tiny agent replies pong — completed · 9.7k tokens · 0 tool calls · 1s"),
                "the output ends with the workflow's totals: " + tree);
        check(tree.startsWith("Phase 1 · Ping — 1 of 1 done\n  done     ping · haiku · 9.7k tokens · 0 tools · 1s"), "phases (numbered from 1) and agents: " + tree);
        check(outputs.getFirst().output().startsWith("Workflow launched in background") && !outputs.getLast().failed(), "the launch result is replaced by the tree: " + outputs);
        check(r.doing.contains("Starting workflow wf-quick") && r.doing.contains("Workflow probe-quick running") && r.doing.stream().anyMatch(d -> d.startsWith("Workflow probe-quick · Ping · ")),
                "doing lines follow the workflow: " + r.doing);
        check("quick result: {\"reply\":\"pong\"}".equals(stream.finish(0, "", null)), "a one-shot turn's reply is the answer after the workflow");
        check(CliAgent.ClaudeStream.progressTask("{\"type\":\"system\",\"subtype\":\"task_progress\",\"task_id\":\"w1\"}").equals("w1")
                && CliAgent.ClaudeStream.progressTask("{\"type\":\"assistant\",\"text\":\"task_progress\"}") == null, "progress lines are told apart cheaply");

        // A bigger workflow: phases with queued, running, retried and failed agents; failure makes an error step.
        Recorder big = new Recorder();
        var bs = new CliAgent.ClaudeStream(Path.of("/tmp/probe-repo"));
        bs.line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"wf9\",\"name\":\"Workflow\",\"input\":{\"script\":\"export const meta = {}\"}}]}}", big);
        bs.line("{\"type\":\"system\",\"subtype\":\"task_started\",\"task_id\":\"w9\",\"tool_use_id\":\"wf9\",\"task_type\":\"local_workflow\",\"workflow_name\":\"review-auth\",\"description\":\"Review the auth module\"}", big);
        StringBuilder agents = new StringBuilder();
        for (int i = 1; i <= 64; i++) {
            String state = i == 1 ? "done" : i == 2 ? "failed" : i == 3 ? "queued" : "start";
            // Claude Code reports an agent still waiting its turn as "start" as well, with a queuedAt but no startedAt (a5 here).
            String when = state.equals("start") && i != 5 ? ",\"queuedAt\":1730000000000,\"startedAt\":1730000000500" : ",\"queuedAt\":1730000000000";
            agents.append(",{\"type\":\"workflow_agent\",\"index\":").append(i).append(",\"label\":\"a").append(i).append("\",\"phaseIndex\":2,\"model\":\"claude-sonnet-5\",\"state\":\"")
                    .append(state).append("\",\"attempt\":").append(i == 4 ? 2 : 1).append(when).append(",\"tokens\":1500,\"toolCalls\":1,\"durationMs\":61000}");
        }
        bs.line("{\"type\":\"system\",\"subtype\":\"task_progress\",\"task_id\":\"w9\",\"usage\":{\"total_tokens\":23100,\"tool_uses\":16,\"duration_ms\":72000},\"workflow_progress\":[{\"type\":\"workflow_phase\",\"index\":1,\"title\":\"Explore\"},{\"type\":\"workflow_phase\",\"index\":2,\"title\":\"Fix\"}" + agents + "]}", big);
        String running = big.results.getLast().output();
        check(running.contains("Phase 1 · Explore — 0 of 0 done") && running.contains("Phase 2 · Fix — 1 of 64 done") && running.contains("  done     a1 · sonnet · 1.5k tokens · 1 tool · 1m 1s")
                && running.contains("  failed   a2") && running.contains("  queued   a3\n") && running.contains("  retry 1  a4 · sonnet") && running.contains("… 4 more agents")
                && running.contains("  queued   a5") && running.contains("  running  a6 · sonnet")
                && running.endsWith("Workflow review-auth: Review the auth module — running · 23.1k tokens · 16 tool calls · 1m 12s"), "the tree: " + running);
        bs.line("{\"type\":\"system\",\"subtype\":\"task_progress\",\"task_id\":\"w9\",\"usage\":{\"total_tokens\":24000,\"tool_uses\":17,\"duration_ms\":73000}}", big);
        check(!big.results.getLast().output().contains("24.0k"), "progress within two seconds doesn't replace the output again");
        CliAgent.ClaudeStream.treeEvery = 0;
        bs.line("{\"type\":\"system\",\"subtype\":\"task_progress\",\"task_id\":\"w9\",\"usage\":{\"total_tokens\":24000,\"tool_uses\":17,\"duration_ms\":73000}}", big);
        check(big.results.getLast().output().contains("Phase 2 · Fix — 1 of 64 done") && big.results.getLast().output().endsWith("24.0k tokens · 17 tool calls · 1m 13s"),
                "usage-only progress keeps the phases and agents known so far: " + big.results.getLast().output());
        bs.line("{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"Launched a workflow to review auth.\"}", big);
        check(big.doing.getLast().equals("Waiting for workflow review-auth"), "after the model answered, the turn waits for the workflow: " + big.doing);
        bs.line("{\"type\":\"system\",\"subtype\":\"task_notification\",\"task_id\":\"w9\",\"tool_use_id\":\"wf9\",\"status\":\"failed\",\"summary\":\"Agent a2 threw: out of memory\"}", big);
        check(big.results.getLast().failed() && big.results.getLast().output().contains("— failed ·"), "a failed workflow's step fails");
        check(big.steps.stream().anyMatch(s -> s.kind().equals("error") && s.detail().equals("Workflow review-auth failed: Agent a2 threw: out of memory")), "and says why: " + big.steps);
        check(big.first("workflow").detail().equals("Workflow inline script"), "an inline script is named as one");
        Recorder stopped = new Recorder();
        var ss = new CliAgent.ClaudeStream(Path.of("/tmp"));
        ss.line("{\"type\":\"system\",\"subtype\":\"task_started\",\"task_id\":\"w8\",\"tool_use_id\":\"wf8\",\"task_type\":\"local_workflow\",\"workflow_name\":\"slow\",\"description\":\"Slow\"}", stopped);
        ss.line("{\"type\":\"system\",\"subtype\":\"task_notification\",\"task_id\":\"w8\",\"tool_use_id\":\"wf8\",\"status\":\"stopped\",\"summary\":\"Slow\"}", stopped);
        check(!stopped.results.getLast().failed() && stopped.results.getLast().output().contains("— stopped ·") && stopped.first("error") == null, "a stopped workflow isn't a failure");
        ss.line("{\"type\":\"system\",\"subtype\":\"task_started\",\"task_id\":\"b1\",\"task_type\":\"local_bash\",\"description\":\"npm test\"}", stopped);
        check(!ss.workflows.containsKey("b1"), "other background tasks aren't workflows");
        Path output = Files.createTempFile("pointbridge-workflow-", ".output");
        Files.writeString(output, "{\"summary\":\"x\",\"result\":{\"reply\":\"pong\"}}");
        check("{\"reply\":\"pong\"}".equals(CliAgent.ClaudeStream.outputResult(output.toString())) && CliAgent.ClaudeStream.outputResult("/nonexistent/x") == null, "a completed workflow's result from its output file");
        Files.delete(output);
        CliAgent.ClaudeStream.doingEvery = doingEvery;
        CliAgent.ClaudeStream.treeEvery = treeEvery;
    }

    /** The ask tool in every stream is a step of its own; a consult hangs under its note in the answering agent's chat. */
    static void asking() throws Exception {
        String script = "/tmp/pointbridge-ask-me-0badc0de/ui/ask";
        Recorder claude = new Recorder();
        var cs = new CliAgent.ClaudeStream(Path.of("/tmp"));
        String[][] commands = {
                {script + " 'Backend lead' \"Which endpoint lists chunks?\"", "Asked Backend lead: Which endpoint lists chunks?", "Asking Backend lead"},
                {script + " be2 - <<'EOF'\nA long\nquestion\nEOF", "Asked be2: (question on stdin)", "Asking be2"},
                {script + " --list", "Listed who you can ask", "Listing who can help"},
                {script + " --wait 12", "Waited for #12", "Waiting for #12"}};
        for (int i = 0; i < commands.length; i++)
            cs.line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"a" + i + "\",\"name\":\"Bash\",\"input\":{\"command\":" + Conversations.quote(commands[i][0]) + "}}]}}", claude);
        cs.line("{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"a0\",\"content\":\"Answer from Backend lead (Backend) to #12, after 41s:\\nUse /v1/chunks.\"}]}}", claude);
        for (int i = 0; i < commands.length; i++) {
            Step step = claude.steps.get(i);
            check(step.kind().equals("ask") && step.detail().equals(commands[i][1]) && step.text().equals(commands[i][0]), "claude ask step " + i + ": " + step);
            check(claude.doing.contains(commands[i][2]), "doing " + commands[i][2] + ": " + claude.doing);
        }
        check(claude.results.getFirst().output().startsWith("Answer from Backend lead"), "the step's output is the reply");
        cs.line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"b\",\"name\":\"Bash\",\"input\":{\"command\":\"cat /tmp/pointbridge-ask-me-0badc0de/ui/asked.txt\"}}]}}", claude);
        check(claude.steps.getLast().kind().equals("command"), "other commands stay commands");
        Recorder codex = new Recorder();
        var cx = new CliAgent.CodexStream(Path.of("/tmp"));
        cx.line("{\"type\":\"item.started\",\"item\":{\"type\":\"command_execution\",\"id\":\"c1\",\"command\":" + Conversations.quote("/usr/bin/bash -lc '" + script + " --wait 7'") + "}}", codex);
        cx.line("{\"type\":\"item.completed\",\"item\":{\"type\":\"command_execution\",\"id\":\"c1\",\"command\":" + Conversations.quote("/usr/bin/bash -lc '" + script + " --wait 7'") + ",\"exit_code\":0,\"aggregated_output\":\"Answer from X\"}}", codex);
        check(codex.first("ask") != null && codex.first("ask").detail().equals("Waited for #7") && codex.doing.contains("Waiting for #7") && codex.results.getFirst().output().equals("Answer from X"), "codex ask step: " + codex.steps);
        Recorder oc = new Recorder();
        new CliAgent.OpencodeStream(Path.of("/tmp")).line("{\"type\":\"tool_use\",\"part\":{\"tool\":\"bash\",\"callID\":\"o1\",\"state\":{\"status\":\"completed\",\"input\":{\"command\":" + Conversations.quote(script + " --list") + "},\"output\":\"You can ask\",\"metadata\":{\"exit\":0}}}}", oc);
        check(oc.first("ask") != null && oc.first("ask").detail().equals("Listed who you can ask") && oc.results.getFirst().output().equals("You can ask"), "opencode ask step: " + oc.steps);
        Recorder qw = new Recorder();
        new CliAgent.QwenStream(Path.of("/tmp")).line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"q1\",\"name\":\"run_shell_command\",\"input\":{\"command\":" + Conversations.quote(script + " Render hi there") + "}}]}}", qw);
        check(qw.first("ask") != null && qw.first("ask").detail().equals("Asked Render: hi there"), "qwen ask step: " + qw.steps);
        check(HelpDesk.stepFor("ls /tmp") == null && HelpDesk.stepFor("/tmp/pointbridge-ask-me-1/ui/asker --list") == null, "only the ask script");

        // The consult turn's process: in the helper's chat, under the note saying it answered.
        Path project = Files.createTempDirectory("pointbridge-proc-ask-");
        Path rootBefore = HelpDesk.root();
        HelpDesk.root(project.resolve("channel"));
        try {
            Host host = new Host();
            host.snapshot = RunnerTests.askTeam(project, List.of(List.of("b2", "b3")), false);
            java.util.concurrent.atomic.AtomicReference<TeamRunner> ref = new java.util.concurrent.atomic.AtomicReference<>();
            TeamRunner runner = new TeamRunner(host, new Backend(t -> {
                if (t.purpose() == AgentBackend.Purpose.CONSULT) return "Use /v1/chunks.";
                return ref.get().helpDesk.handle("ui", new HelpDesk.Request("ask", "Backend lead", "Which endpoint?", null, 0)).text();
            }));
            ref.set(runner);
            runner.sendToAgent("ui", "Ask be");
            check(runner.awaitIdle(10_000), "the asking chat finished");
            Conversations.Message note = host.find("agent:be", m -> m.kind() == Conversations.Kind.SYSTEM && m.text().startsWith("Answered UI lead's question #"));
            AgentProcess.Run consult = only(note, "the consult note");
            check(consult.purpose.equals("consult") && consult.status == AgentProcess.Status.DONE && consult.agent.equals("be") && consult.label.equals("Answering UI lead's question")
                    && consult.steps.getFirst().kind.equals("ask") && consult.steps.stream().anyMatch(x -> x.kind.equals("think")), "the consult process: " + consult.summaryJson());
            check(host.find("agent:ui", m -> m.author().equals("ui")).text().startsWith("Answer from Backend lead (Backend) to #"), "the asker's turn got the answer");
        } finally {
            HelpDesk.root(rootBefore);
        }
    }

    static void commands() {
        Path dir = Path.of("/tmp/work");
        var plain = new Team.Agent("a", "A", "claude", "", "R", "", "", "");
        List<String> claude = CliAgent.claudeCommand(new AgentBackend.Turn(plain, AgentBackend.Purpose.WORK, "S", "P", dir, true));
        check(claude.get(claude.indexOf("--thinking-display") + 1).equals("summarized"), "claude asks for thinking summaries: " + claude);
        var own = new Team.Agent("a", "A", "claude", "", "R", "", "", "--thinking-display omitted");
        check(CliAgent.claudeCommand(new AgentBackend.Turn(own, AgentBackend.Purpose.WORK, "S", "P", dir, true)).stream().filter("--thinking-display"::equals).count() == 1, "the agent's own choice wins");
        var oc = new Team.Agent("c", "C", "opencode", "", "R", "", "", "");
        check(CliAgent.opencodeCommand(new AgentBackend.Turn(oc, AgentBackend.Purpose.WORK, "S", "P", dir, true)).contains("--thinking"), "opencode shows reasoning");
        var codex = new Team.Agent("b", "B", "codex", "", "R", "", "", "-c model_reasoning_summary=\"none\"");
        List<String> cx = CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.WORK, "S", "P", dir, true), Path.of("/tmp/last"));
        check(cx.stream().filter(a -> a.startsWith("model_reasoning_summary")).count() == 1, "codex keeps the agent's own summary setting: " + cx);
        check(CliAgent.mentions("--foo 'a b' --thinking-display=summarized", "--thinking-display") && !CliAgent.mentions("'unclosed", "--x"), "argument scan");
    }

    // ── The model ─────────────────────────────────────────────────────────

    static void model() {
        AgentProcess.Run run = new AgentProcess.Run("r1", "bubble:b1", "lead", "work", "Starting on the job", 1000);
        run.add("read", "Read a.txt", "a.txt", null, null, 1100);
        AgentProcess.Step cmd = run.add("command", "make", null, null, "c1", 1200);
        run.result("c1", "ok\n", 2, false);
        check(cmd.exit == 2 && cmd.failed && "ok".equals(cmd.output), "a result fills its step: exit, failure, output");
        check(run.end(AgentProcess.Status.DONE, 5000) && !run.end(AgentProcess.Status.FAILED, 6000) && run.status == AgentProcess.Status.DONE, "a turn ends once");
        run.add("report", "Did it", null, null, null, 7000);
        check(run.total() == 3 && run.counts.get("report") == 1 && run.seconds(99_999) == 4, "rows after the end still count; the duration is the turn's");

        AgentProcess.Run parsed = AgentProcess.Run.fromSummary(Json.parse(run.summaryJson()));
        check(parsed.id.equals("r1") && parsed.status == AgentProcess.Status.DONE && parsed.stepCount == 3 && parsed.counts.equals(run.counts) && !parsed.loaded()
                && parsed.endedAt == 5000 && parsed.label.equals("Starting on the job"), "summary round trip: " + run.summaryJson());
        parsed.readSteps(Json.parse(run.line()));
        check(parsed.steps.size() == 3 && parsed.steps.get(1).exit == 2 && parsed.steps.get(1).failed && "a.txt".equals(parsed.steps.getFirst().path), "saved steps read back");
        AgentProcess.Run running = AgentProcess.Run.fromSummary(Json.parse(new AgentProcess.Run("r2", "k", "a", "", "", 1).summaryJson()));
        check(running.status == AgentProcess.Status.STOPPED, "a turn saved while running comes back stopped");

        AgentProcess.Run big = new AgentProcess.Run("big", "k", "a", "work", "", 0);
        for (int i = 0; i < AgentProcess.MAX_STEPS + 25; i++) big.add("think", "t" + i, null, "y".repeat(2000), null, i);
        check(big.steps.size() == AgentProcess.MAX_STEPS && big.dropped == 25 && big.total() == AgentProcess.MAX_STEPS + 25, "steps are capped; the rest are counted");
        int chars = big.steps.stream().mapToInt(s -> s.text == null ? 0 : s.text.length()).sum();
        check(chars <= AgentProcess.TURN_TEXT + 1 && big.steps.getLast().text == null && big.steps.getFirst().text.length() == 2000, "a turn's text stays within its budget: " + chars);
        check(AgentProcess.clipText("z".repeat(AgentProcess.STEP_TEXT + 10), AgentProcess.STEP_TEXT).length() == AgentProcess.STEP_TEXT + 1, "one step's text is cut too");
        check(AgentProcess.clipOutput("a\n".repeat(5000), 100).startsWith("…") && AgentProcess.duration(72).equals("1m 12s") && AgentProcess.duration(3700).equals("1h 1m"), "output keeps its end; durations");

        AgentProcess.Book book = new AgentProcess.Book();
        book.start("x", "bubble:b1", "lead", "decide", "", 0);
        book.start("y", "bubble:b2", "ui", "work", "", 0);
        check(book.live("bubble:b1", k -> k).size() == 1 && book.live("agent:ui", k -> k.equals("bubble:b2") ? "agent:ui" : k).size() == 1, "live turns by the chat their messages go to");
        List<AgentProcess.Run> taken = book.take(List.of("x", "nope", "x"));
        check(taken.size() == 1 && book.attached(taken.getFirst()) && book.live("bubble:b1", k -> k).isEmpty(), "a turn a message holds isn't live any more");
    }

    static void echoes() {
        AgentProcess.Run run = new AgentProcess.Run("e", "k", "a", "chat", "", 0);
        AgentProcess.Step last = run.add("message", "Done. I tightened them in src/ChatPanel.java.", null, null, null, 1);
        check(ChatPanel.echoes(last, "Done. I tightened them in src/ChatPanel.java:\n- Padding 10 → 8"), "a last message step that starts the reply is an echo");
        check(!ChatPanel.echoes(last, "Something else entirely, not the same words at all"), "a different reply isn't");
        check(!ChatPanel.echoes(run.add("think", "Done.", null, null, null, 2), "Done."), "only message steps echo");
    }

    // ── Linking ───────────────────────────────────────────────────────────

    /** A runner host with a real process book: messages hold the turns they name, like the desktop's. */
    static final class Host implements RunnerHost {
        final Conversations conversations = new Conversations();
        final AgentProcess.Book book = new AgentProcess.Book();
        final List<String> rows = Collections.synchronizedList(new ArrayList<>());
        Snapshot snapshot;

        @Override public Snapshot snapshot() { return snapshot; }
        @Override public synchronized List<Conversations.Message> recent(String key, int count) {
            var all = conversations.thread(key).messages;
            return List.copyOf(all.subList(Math.max(0, all.size() - count), all.size()));
        }
        @Override public synchronized void message(String key, String author, String text, Conversations.Kind kind) { conversations.post(key, author, text, kind, 0); }
        @Override public synchronized void message(String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files, List<String> processes) {
            conversations.post(key, author, text, kind, 0, files, book.take(processes));
        }
        @Override public void typing(String key, String agentId, boolean on) { }
        @Override public void state(String agentId, String status, String doing) { }
        @Override public void clearStates() { }
        @Override public void activity(String agentId, String kind, String detail, String path) { rows.add(agentId + "|" + kind + "|" + detail); }
        @Override public void output(String agentId, String chunk) { }
        @Override public void running(boolean running, String status) { }
        @Override public void runFolder(Path dir, boolean isolated) { }
        @Override public synchronized void processStart(String id, String key, String agentId, String purpose, String label) { book.start(id, key, agentId, purpose, label, System.currentTimeMillis()); }
        @Override public synchronized void processStep(String id, String kind, String detail, String path, String text, String call) { book.step(id, kind, detail, path, text, call, System.currentTimeMillis()); }
        @Override public synchronized void processResult(String id, String call, String output, Integer exit, boolean failed) { book.result(id, call, output, exit, failed); }
        @Override public synchronized void processEnd(String id, AgentProcess.Status status) { book.end(id, status, System.currentTimeMillis()); }

        synchronized List<Conversations.Message> thread(String key) { return List.copyOf(conversations.thread(key).messages); }

        synchronized Conversations.Message find(String key, java.util.function.Predicate<Conversations.Message> test) {
            return conversations.thread(key).messages.stream().filter(test).findFirst().orElse(null);
        }
    }

    /** A backend whose turns think, run a command (with its result) and read a file before answering. */
    static final class Backend implements AgentBackend {
        final Function<Turn, String> script;

        Backend(Function<Turn, String> script) { this.script = script; }

        @Override public String run(Turn turn, Listener l, Cancel cancel) throws Exception {
            cancel.check();
            l.doing("Thinking");
            l.step("think", "Thinking about " + turn.purpose(), null, "Thinking about " + turn.purpose() + "\nin detail", null);
            l.step("command", "ls", null, null, "c-" + turn.purpose());
            l.result("c-" + turn.purpose(), "a.txt\n", 0, false);
            l.activity("read", "Read src/Main.java", "src/Main.java");
            String reply = script.apply(turn);
            if (reply == null) throw new IOException("scripted failure");
            if (reply.equals("LIMIT")) throw new LimitReached("usage limit reached");
            if (reply.equals("BLOCK")) {
                CountDownLatch released = new CountDownLatch(1);
                Runnable unregister = cancel.onCancel(released::countDown);
                try { released.await(10, TimeUnit.SECONDS); } finally { unregister.run(); }
                throw new Stopped();
            }
            return reply;
        }
    }

    static AgentProcess.Run only(Conversations.Message m, String what) {
        check(m != null, what + ": message missing");
        check(m.processes().size() == 1, what + ": one process expected, got " + m.processes().size());
        return m.processes().getFirst();
    }

    static void directChat() throws Exception {
        Host host = new Host();
        host.snapshot = RunnerTests.team(Files.createTempDirectory("pointbridge-proc-chat-"), 0, false, "claude");
        TeamRunner runner = new TeamRunner(host, new Backend(t -> "Here you go."));
        runner.sendToAgent("ui", "Tighten the tabs");
        check(runner.awaitIdle(10_000), "chat finished");
        AgentProcess.Run run = only(host.find("agent:ui", m -> m.author().equals("ui")), "the reply");
        check(run.status == AgentProcess.Status.DONE && run.agent.equals("ui") && run.purpose.equals("chat") && run.endedAt >= run.startedAt, "a finished chat turn: " + run.summaryJson());
        check(run.steps.stream().map(s -> s.kind).toList().equals(List.of("think", "command", "read")), "its steps: " + run.steps.stream().map(s -> s.kind).toList());
        check(run.steps.getFirst().text.equals("Thinking about CHAT\nin detail") && run.steps.get(1).exit == 0 && "a.txt".equals(run.steps.get(1).output), "full text and results kept");
        check(host.book.live("agent:ui", k -> k).isEmpty(), "nothing is live once the reply is posted");
        List<String> uiRows = host.rows.stream().filter(r -> r.startsWith("ui|")).map(r -> r.substring(3)).toList();
        check(uiRows.equals(run.steps.stream().map(s -> s.kind + "|" + s.title).toList()), "every Live row of the turn is a step with the same wording: " + uiRows);
    }

    static void teamRun() throws Exception {
        Host host = new Host();
        host.snapshot = RunnerTests.team(Files.createTempDirectory("pointbridge-proc-team-"), 1, false, "claude");
        TeamRunner runner = new TeamRunner(host, new Backend(t -> switch (t.purpose()) {
            case DISCUSS -> "Proposal from " + t.agent().name();
            case DECIDE -> t.agent().id().equals("lead") ? "TASK agent:planner\nReview the config.\nEND TASK\nTASK agent:lead\nWire the page.\nEND TASK" : "nothing parseable";
            case WORK -> "Reviewed.";
            case REPORT -> "Report from " + t.agent().name();
            case CHAT, ROUTE, CONSULT -> "?";
        }));
        runner.sendToBubble("b1", "Discuss and plan the settings page");
        check(runner.awaitIdle(10_000), "team run finished");
        String main = "bubble:b1";
        check(only(host.find(main, m -> m.author().equals("lead") && m.kind() == Conversations.Kind.TEXT), "lead's proposal").purpose.equals("discuss"), "meeting messages hold their turns");
        check(only(host.find(main, m -> m.author().equals("planner") && m.kind() == Conversations.Kind.TEXT), "planner's proposal").agent.equals("planner"), "each speaker's own turn");
        Conversations.Message assigned = host.find(main, m -> m.kind() == Conversations.Kind.SYSTEM && m.text().startsWith("Management assigned"));
        AgentProcess.Run plan = only(assigned, "the assignment note");
        check(plan.purpose.equals("decide") && plan.agent.equals("lead"), "the plan's turn goes under the note saying what was assigned: " + plan.summaryJson());
        check(plan.steps.stream().anyMatch(s -> s.kind.equals("task") && s.title.startsWith("Assigned “Review the config.” to Planner")), "the assignment rows join the plan's turn: " + plan.steps.stream().map(s -> s.title).toList());
        AgentProcess.Run work = only(host.find(main, m -> m.author().equals("planner") && m.kind() == Conversations.Kind.REPORT), "planner's work report");
        check(work.purpose.equals("work") && work.steps.getLast().kind.equals("report"), "the report row after the reply joins the work turn: " + work.steps.stream().map(s -> s.kind).toList());
        check(host.thread(main).stream().anyMatch(m -> m.author().equals("lead") && m.kind() == Conversations.Kind.REPORT && m.processes().size() == 1 && m.processes().getFirst().purpose.equals("report")),
                "the final report holds its turn");
        long held = host.thread(main).stream().mapToLong(m -> m.processes().size()).sum();
        check(held == host.book.all().size(), "every turn of the run is under some message: " + held + " of " + host.book.all().size());
    }

    static void failureAndHandoff() throws Exception {
        Host host = new Host();
        host.snapshot = RunnerTests.team(Files.createTempDirectory("pointbridge-proc-handoff-"), 0, false, "claude");
        TeamRunner runner = new TeamRunner(host, new Backend(t -> {
            if (t.agent().id().equals("lead")) return "LIMIT";
            return switch (t.purpose()) {
                case DECIDE -> "TASK agent:planner\nDo the work.\nEND TASK\nTASK bubble:b3\nThe core part.\nEND TASK";
                case WORK -> null; // fails
                default -> "Reported";
            };
        }));
        runner.sendToBubble("b1", "Do it");
        check(runner.awaitIdle(10_000), "handoff run finished");
        String main = "bubble:b1";
        AgentProcess.Run limited = only(host.find(main, m -> m.text().contains("hit its usage limit — handing the turn")), "the hand-off note");
        check(limited.status == AgentProcess.Status.HANDED_OFF && limited.agent.equals("lead"), "the handed-off turn goes under the hand-off note: " + limited.summaryJson());
        check(limited.steps.stream().map(s -> s.kind).toList().equals(List.of("think", "command", "read", "error", "handoff")), "it keeps what it did, the limit error and the hand-off row: " + limited.steps.stream().map(s -> s.kind).toList());
        AgentProcess.Run failed = only(host.find(main, m -> m.text().startsWith("Planner failed")), "the failure note");
        check(failed.status == AgentProcess.Status.FAILED && failed.steps.getLast().kind.equals("error") && "scripted failure".equals(failed.steps.getLast().text), "a failed turn goes under the failure note with its error");
        check(host.find(main, m -> m.text().contains("is out of quota")).processes().isEmpty(), "a turn that never ran has no process");
    }

    static void stop() throws Exception {
        Host host = new Host();
        host.snapshot = RunnerTests.team(Files.createTempDirectory("pointbridge-proc-stop-"), 0, false, "claude");
        TeamRunner runner = new TeamRunner(host, new Backend(t -> "BLOCK"));
        runner.sendToAgent("ui", "Wait forever");
        long until = System.currentTimeMillis() + 5000;
        while (host.book.live("agent:ui", k -> k).isEmpty() && System.currentTimeMillis() < until) Thread.sleep(10);
        check(host.book.live("agent:ui", k -> k).size() == 1, "the running turn is live");
        runner.stop();
        check(runner.awaitIdle(10_000), "stopped");
        AgentProcess.Run stopped = only(host.find("agent:ui", m -> m.text().startsWith("Force stopped by you")), "the stop note");
        check(stopped.status == AgentProcess.Status.STOPPED && stopped.steps.size() == 3, "a stopped turn goes under the stop note: " + stopped.summaryJson());
    }

    /** A routed request: the main chat's note holds the routing turn, and the agent's reply holds its own turn. */
    static void routed() throws Exception {
        Host host = new Host();
        RunnerHost.Snapshot base = RunnerTests.team(Files.createTempDirectory("pointbridge-proc-route-"), 0, false, "claude");
        List<Team.Agent> agents = new ArrayList<>(base.agents());
        agents.set(0, agents.getFirst().withRoutes(true));
        host.snapshot = new RunnerHost.Snapshot(agents, base.bubbles(), base.rootId(), base.project(), base.storage(), false, 0);
        TeamRunner runner = new TeamRunner(host, new Backend(t -> t.purpose() == AgentBackend.Purpose.ROUTE
                ? "{\"difficulty\":\"trivial\",\"target\":\"Core lead\",\"why\":\"one runner file\"}" : "Done in the runner."));
        runner.sendToBubble("b1", "Rename the timeout constant");
        check(runner.awaitIdle(10_000), "routed run finished");
        AgentProcess.Run route = only(host.find("bubble:b1", m -> m.text().equals("Sent to Core lead (trivial: one runner file).")), "the routing note");
        check(route.purpose.equals("route") && route.agent.equals("lead") && route.status == AgentProcess.Status.DONE && route.steps.stream().anyMatch(s -> s.kind.equals("think")), "the note holds the routing turn: " + route.summaryJson());
        AgentProcess.Run chat = only(host.find("agent:core", m -> m.author().equals("core")), "the forwarded reply");
        check(chat.purpose.equals("chat") && chat.agent.equals("core"), "the chosen agent's reply holds its own turn: " + chat.summaryJson());
        // The work shows where the user asked: the reply is in the main chat too, holding a copy of the turn with every step.
        AgentProcess.Run copy = only(host.find("bubble:b1", m -> m.author().equals("core") && m.text().equals("Done in the runner.")), "the reply in the main chat");
        check(!copy.id.equals(chat.id) && copy.key.equals("bubble:b1") && copy.agent.equals("core") && copy.purpose.equals("chat") && copy.status == AgentProcess.Status.DONE,
                "a copy of the turn, filed under the main chat: " + copy.summaryJson());
        check(copy.steps.stream().map(st -> st.kind + ":" + st.title).toList().equals(chat.steps.stream().map(st -> st.kind + ":" + st.title).toList())
                && copy.steps.get(1).exit == 0 && "a.txt".equals(copy.steps.get(1).output), "the copy has the same steps and results: " + copy.steps.stream().map(st -> st.kind).toList());

        // While it works, the turn is live in the main chat; stopping from the main chat stops the forwarded turn.
        Host live = new Host();
        live.snapshot = host.snapshot;
        TeamRunner blocking = new TeamRunner(live, new Backend(t -> t.purpose() == AgentBackend.Purpose.ROUTE
                ? "{\"difficulty\":\"small\",\"target\":\"Core lead\",\"why\":\"x\"}" : "BLOCK"));
        blocking.sendToBubble("b1", "Wait forever");
        long until = System.currentTimeMillis() + 5000;
        while (live.book.live("bubble:b1", k -> k).stream().noneMatch(r -> r.agent.equals("core")) && System.currentTimeMillis() < until) Thread.sleep(10);
        check(live.book.live("bubble:b1", k -> k).stream().anyMatch(r -> r.agent.equals("core") && r.purpose.equals("chat")), "the forwarded turn is live in the main chat");
        check(live.book.live("agent:core", k -> k).size() == 1, "and in the agent's own chat");
        check(blocking.chatBusy("bubble:b1"), "the main chat counts as busy while the forwarded turn runs");
        blocking.stopChat("bubble:b1");
        check(blocking.awaitIdle(10_000), "stopped from the main chat");
        AgentProcess.Run stoppedCopy = only(live.find("bubble:b1", m -> m.text().startsWith("Force stopped by you")), "the stop note in the main chat");
        check(stoppedCopy.status == AgentProcess.Status.STOPPED && stoppedCopy.agent.equals("core"), "the stopped copy goes under it: " + stoppedCopy.summaryJson());
        check(live.find("agent:core", m -> m.text().startsWith("Force stopped by you")) != null, "the agent's chat says so too");

        // A request routed to a team: its turns are live in the main chat, and what the team says in its chat shows there too.
        Host teamHost = new Host();
        teamHost.snapshot = host.snapshot;
        TeamRunner teamRunner = new TeamRunner(teamHost, new Backend(t -> switch (t.purpose()) {
            case ROUTE -> "{\"difficulty\":\"large\",\"target\":\"UI team\",\"why\":\"a new screen\"}";
            case DECIDE -> "TASK agent:ui-dev\nBuild it.\nEND TASK";
            default -> "Built the screen.";
        }));
        teamRunner.sendToBubble("b1", "A settings screen");
        check(teamRunner.awaitIdle(10_000), "routed team run finished");
        Conversations.Message report = teamHost.thread("bubble:b2").getLast();
        Conversations.Message mirrored = teamHost.find("bubble:b1", m -> m.author().equals(report.author()) && m.text().equals(report.text()));
        check(mirrored != null && mirrored.processes().size() == report.processes().size(), "the team's last message shows in the main chat with its turns: " + RunnerTests.authorsKinds(teamHost.thread("bubble:b1")));
        long copies = teamHost.book.all().stream().filter(r -> r.key.equals("bubble:b1") && !r.purpose.equals("route")).count();
        long originals = teamHost.book.all().stream().filter(r -> r.key.equals("bubble:b2") || r.key.startsWith("agent:")).count();
        check(copies == originals && copies >= 2, "every turn of the team's job had a copy in the main chat: " + copies + " of " + originals);
    }

    /** opencode turns reach the chat like any other: a real opencode stream, routed, shows its steps in both chats. */
    static void opencodeInChat() throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-proc-oc-");
        Path fake = dir.resolve("fake-opencode.sh");
        Files.writeString(fake, "#!/bin/sh\ncat > /dev/null\ncat '" + RunnerTests.fixture("opencode-stream.jsonl").toAbsolutePath() + "'\n");
        fake.toFile().setExecutable(true);
        RunnerHost.Snapshot base = RunnerTests.team(dir, 0, false, "claude");
        List<Team.Agent> agents = new ArrayList<>();
        for (Team.Agent a : base.agents()) {
            if (a.id().equals("lead")) agents.add(new Team.Agent(a.id(), a.name(), "opencode", "opencode/big-pickle", a.role(), a.parent(), "", "", true));
            else if (a.id().equals("ui-dev")) agents.add(new Team.Agent(a.id(), a.name(), "opencode", "opencode/big-pickle", a.role(), a.parent(), "", "", false));
            else agents.add(a);
        }
        Host host = new Host();
        host.snapshot = new RunnerHost.Snapshot(agents, base.bubbles(), base.rootId(), base.project(), base.storage(), false, 0);
        CliAgent cli = new CliAgent(Map.of("opencode", fake.toString()));
        // The router's own stream is the same recording; its text isn't JSON, so the fallback plans. Route by hand instead:
        TeamRunner runner = new TeamRunner(host, new AgentBackend() {
            @Override public String run(Turn turn, Listener l, Cancel cancel) throws Exception {
                if (turn.purpose() == Purpose.ROUTE) return "{\"difficulty\":\"small\",\"target\":\"UI engineer\",\"why\":\"x\"}";
                return cli.run(turn, l, cancel);
            }
        });
        runner.sendToBubble("b1", "Make made.txt");
        check(runner.awaitIdle(10_000), "opencode run finished");
        AgentProcess.Run own = only(host.find("agent:ui-dev", m -> m.author().equals("ui-dev")), "opencode's reply in its chat");
        AgentProcess.Run copy = only(host.find("bubble:b1", m -> m.author().equals("ui-dev")), "opencode's reply in the main chat");
        List<String> kinds = own.steps.stream().map(st -> st.kind).toList();
        check(kinds.contains("read") && kinds.contains("edit") && kinds.contains("command") && kinds.contains("think"), "opencode's reads, edits, commands and reasoning are steps: " + kinds);
        check(copy.steps.stream().map(st -> st.kind).toList().equals(kinds) && copy.steps.stream().anyMatch(st -> "made.txt\n".equals(st.output) || "made.txt".equals(st.output)),
                "the main chat's copy shows them too, with the command output: " + copy.steps.stream().map(st -> st.kind + "=" + st.output).toList());
    }

    // ── Saving ────────────────────────────────────────────────────────────

    static void persistence() throws Exception {
        Path chats = Files.createTempDirectory("pointbridge-proc-save-").resolve("chats");
        Conversations c = new Conversations();
        AgentProcess.Run a = new AgentProcess.Run("aaa", "agent:ui", "ui", "chat", "", 10);
        a.add("think", "Plan", null, "Plan\nmore", null, 11);
        a.add("command", "ls", null, null, "c", 12);
        a.result("c", "x\n", 0, false);
        a.end(AgentProcess.Status.DONE, 20);
        c.post("agent:ui", "user", "go", Conversations.Kind.TEXT, 0);
        c.post("agent:ui", "ui", "done", Conversations.Kind.TEXT, 0, List.of(), List.of(a));
        for (int i = 0; i < AgentProcess.KEPT_PER_CHAT + 5; i++) {
            AgentProcess.Run r = new AgentProcess.Run("many" + i, "bubble:b1", "lead", "work", "", i);
            r.add("read", "Read f" + i, "f" + i, null, null, i);
            r.end(AgentProcess.Status.DONE, i + 1);
            c.post("bubble:b1", "lead", "report " + i, Conversations.Kind.REPORT, 0, List.of(), List.of(r));
        }
        c.save(chats);
        check(Files.exists(AgentProcess.folder(chats).resolve("agent_ui.jsonl")) && Files.exists(AgentProcess.folder(chats).resolve("bubble_b1.jsonl")), "one process file per chat");
        String line = Files.readAllLines(chats.resolve("agent_ui.jsonl")).get(1);
        check(line.contains("\"processes\":[{\"id\":\"aaa\"") && !line.contains("\"steps\":[{"), "the chat line holds the summary, not the steps: " + line);

        Conversations loaded = new Conversations();
        loaded.load(chats);
        AgentProcess.Run back = loaded.thread("agent:ui").messages.get(1).processes().getFirst();
        check(!back.loaded() && back.stepCount == 2 && back.status == AgentProcess.Status.DONE, "loads as a summary");
        check(AgentProcess.loadSteps(chats, "agent:ui", back) && back.steps.get(0).text.equals("Plan\nmore") && "x".equals(back.steps.get(1).output), "steps load when opened");
        check(loaded.thread("agent:ui").messages.getFirst().processes().isEmpty(), "messages without turns stay without");
        List<Conversations.Message> many = loaded.thread("bubble:b1").messages;
        check(!AgentProcess.loadSteps(chats, "bubble:b1", many.getFirst().processes().getFirst()) && AgentProcess.loadSteps(chats, "bubble:b1", many.getLast().processes().getFirst()),
                "only the newest " + AgentProcess.KEPT_PER_CHAT + " turns per chat keep their steps");

        // A chat folded into another (a one-agent team): its turns' steps move to the new chat's file.
        Conversations.Message moved = loaded.thread("agent:ui").messages.get(1);
        loaded.threads.remove("agent:ui");
        loaded.thread("agent:core").messages.add(moved);
        moved.processes().getFirst().steps = null; // as if never opened
        loaded.save(chats);
        check(!Files.exists(AgentProcess.folder(chats).resolve("agent_ui.jsonl")), "a removed chat's process file goes");
        Conversations again = new Conversations();
        again.load(chats);
        AgentProcess.Run folded = again.thread("agent:core").messages.getFirst().processes().getFirst();
        check(AgentProcess.loadSteps(chats, "agent:core", folded) && folded.steps.size() == 2, "a folded chat's turns keep their steps");

        Path old = Files.createTempDirectory("pointbridge-proc-old-").resolve("chats");
        Files.createDirectories(old);
        Files.writeString(old.resolve("agent_ui.jsonl"), "{\"author\":\"ui\",\"kind\":\"TEXT\",\"at\":5,\"text\":\"from before processes\"}\n");
        Conversations legacy = new Conversations();
        legacy.load(old);
        check(legacy.thread("agent:ui").messages.getFirst().processes().isEmpty(), "chats saved before processes load as before");
    }

    // ── Phone API ─────────────────────────────────────────────────────────

    static void endpoints(RemoteTests.Rig rig) throws Exception {
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        HttpResponse<Stream<String>> events = RemoteTests.HTTP.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/events")).header("Authorization", "Bearer " + RemoteTests.TOKEN).build(),
                HttpResponse.BodyHandlers.ofLines());
        Thread reader = Thread.ofVirtual().start(() -> { try { events.body().forEach(lines::add); } catch (RuntimeException ignored) { } });
        check(RemoteTests.waitFor(lines, "event: state") != null, "stream opens");

        rig.ui(() -> {
            rig.app.processes.start("p1", "agent:ui", "ui", "chat", "Reading your message", System.currentTimeMillis());
            rig.app.processes.step("p1", "think", "Looking", null, "Looking at the tabs\ncarefully", null, System.currentTimeMillis());
            return null;
        });
        String event = waitForData(lines, "event: process");
        check(event != null && event.contains("\"id\":\"p1\"") && event.contains("\"status\":\"running\"") && event.contains("Looking at the tabs\\ncarefully"), "a running turn's steps arrive as a process event: " + event);
        Map<String, Object> state = rig.json(rig.get("/v1/state"));
        check(Json.list(state, "processes").stream().anyMatch(p -> "p1".equals(Json.str(p, "id")) && "agent:ui".equals(Json.str(p, "key"))), "the snapshot lists running turns");
        check("collapsed".equals(Json.str(state, "settings", "processView")), "the setting is in the snapshot");

        rig.ui(() -> {
            rig.app.processes.step("p1", "command", "ls", null, null, "k", System.currentTimeMillis());
            rig.app.processes.result("p1", "k", "a\nb", 0, false);
            rig.app.processes.end("p1", AgentProcess.Status.DONE, System.currentTimeMillis());
            rig.app.postMessage("agent:ui", "ui", "Tabs are tighter.", Conversations.Kind.TEXT, List.of(), rig.app.processes.take(List.of("p1")));
            return null;
        });
        event = waitForData(lines, "event: process");
        check(event != null && event.contains("\"status\":\"done\"") && event.contains("\"output\":\"a\\nb\"") && !event.contains("Looking at the tabs"), "only changed steps are sent again: " + event);
        Map<String, Object> chat = rig.json(rig.get("/v1/chat?key=agent:ui"));
        Object last = Json.list(chat, "messages").getLast();
        check("p1".equals(Json.str(last, "processes", 0, "id")) && Json.num(last, "processes", 0, "steps") == 2 && Json.at(last, "processes", 0, "steps") != null, "messages carry process summaries: " + last);

        Map<String, Object> process = rig.json(rig.get("/v1/chat/process?key=agent:ui&id=p1"));
        check(Json.list(process, "steps").size() == 2 && "Looking at the tabs\ncarefully".equals(Json.str(process, "steps", 0, "text")) && Json.num(process, "steps", 1, "exit") == 0
                && "done".equals(Json.str(process, "process", "status")), "/v1/chat/process returns every step: " + process);
        check(rig.get("/v1/chat/process?key=agent:ui&id=nope").statusCode() == 404 && rig.get("/v1/chat/process?key=agent:ui").statusCode() == 400, "unknown or missing ids");

        check(Boolean.TRUE.equals(rig.json(rig.post("/v1/settings", "{\"processView\":\"expanded\"}")).get("ok")) && rig.ui(() -> rig.app.processView) == GpuWorkspace.PROCESS_EXPANDED, "processView can be set");
        check(rig.post("/v1/settings", "{\"processView\":\"loud\"}").statusCode() == 400, "a bad processView is refused");
        reader.interrupt();
    }

    /** The data line after the next {@code event} line. */
    static String waitForData(BlockingQueue<String> lines, String event) throws InterruptedException {
        if (RemoteTests.waitFor(lines, event) == null) return null;
        return lines.poll(5, TimeUnit.SECONDS);
    }
}
