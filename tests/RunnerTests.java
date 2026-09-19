import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicReference;

/** Runner engine without a window: JSON, CLI stream parsing, plan parsing and full meetings against fakes. */
public class RunnerTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        json();
        claudeFixture();
        codexFixture();
        opencodeFixture();
        qwenStream();
        limits();
        commands();
        workflowCommands();
        effortsAndSessions();
        extraArgs();
        plans();
        meeting();
        sharedUtility();
        handoff();
        noSubstitute();
        retryAndFallback();
        directChat();
        stopAndBusy();
        concurrency();
        dependencies();
        sessions();
        interruptAndDeliver();
        routing();
        worktrees();
        processPlumbing();
        helpDesk();
        perTurnCost();
        System.out.println("PASS: JSON, Claude/Codex/opencode/Qwen streams, limit detection, command lines with model/effort/extra args, effort caps and sessions, shell-style splitting, plan parsing with AFTER, meetings on request, recursion, shared bubbles, reports, hand-off, direct chat, follow-ups, stops per job and agent, concurrency and caps, dependencies, interrupts and messages into running turns, routing, worktrees and process handling, asking for help (who may ask whom, consult lane, slot lending, cycles, stops, limits, hand-off, pending and --wait, live permissions, prompts, one-shot slots, the run summary)");
    }

    /**
     * What a turn actually runs as. Budget mode rewrites every Claude turn, consults included; the router's difficulty
     * only caps a turn when the user has asked for it, because an agent chosen for ultracode must not be talked down by
     * a guess about someone else's work.
     */
    static void perTurnCost() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-cost-");
        List<Team.Agent> agents = new ArrayList<>(team(project, 0, false, "claude").agents());
        // The lead routes, and the UI engineer is the expensive seat: opus at ultracode.
        agents.set(0, agents.getFirst().withRoutes(true));
        agents.set(3, new Team.Agent("ui-dev", "UI engineer", "claude", "opus", "Implements panels.", "ui", "ultracode", ""));
        RunnerHost.Snapshot snap = new RunnerHost.Snapshot(agents, team(project, 0, false, "claude").bubbles(), "b1",
                project, project.resolve(".pointbridge"), false, 1);

        // Off (the default): the router calls it small and the agent still thinks at ultracode.
        AgentBackend.Turn work = costTurn(snap, project, false, false);
        check(work.effortOverride() == null && work.modelOverride() == null, "nothing is rewritten by default: " + work.effortOverride());
        check(CliAgent.effort(work).equals("ultracode"), "the agent runs at what the user chose: " + CliAgent.effort(work));

        // On: a small request is capped at high, and the turn says so rather than quietly shortening.
        AgentBackend.Turn capped = costTurn(snap, project, false, true);
        check("high".equals(capped.effortOverride()), "a small request is capped: " + capped.effortOverride());
        check(capped.modelOverride() == null, "the model is untouched by the difficulty cap: " + capped.modelOverride());

        // Budget mode: opus becomes sonnet and the top efforts become xhigh, whatever the router said.
        AgentBackend.Turn cheap = costTurn(snap, project, true, false);
        check("sonnet".equals(cheap.modelOverride()) && "xhigh".equals(cheap.effortOverride()), "budget mode rewrites both: " + cheap);

        // A consult is a paid Claude turn too, so it is rewritten the same way (it never passes through the job's tuning).
        AgentBackend.Turn consult = new AgentBackend.Turn(agents.get(3), AgentBackend.Purpose.CONSULT, "S", "P", project, false);
        check(TeamRunner.budgeted(consult, true).modelOverride().equals("sonnet"), "a consult follows budget mode");
        check(TeamRunner.budgeted(consult, false) == consult, "and is untouched when it is off");
        check(TeamRunner.budgeted(new AgentBackend.Turn(agents.get(1), AgentBackend.Purpose.CONSULT, "S", "P", project, false), true).modelOverride() == null,
                "a Codex agent is not rewritten");
    }

    /** One routed work turn, with the two cost switches set: returns the turn the backend was actually asked to run. */
    static AgentBackend.Turn costTurn(RunnerHost.Snapshot snap, Path project, boolean budget, boolean fromDifficulty) throws Exception {
        FakeHost host = new FakeHost();
        host.snapshot = snap;
        host.budget = budget;
        host.effortFromDifficulty = fromDifficulty;
        FakeBackend backend = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.ROUTE
                ? "{\"difficulty\":\"small\",\"target\":\"UI engineer\",\"why\":\"a panel tweak\"}" : "done");
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Round the panel corners");
        check(runner.awaitIdle(20_000), "the routed run finished");
        runner.close();
        return backend.turns.stream().filter(t -> t.purpose() == AgentBackend.Purpose.CHAT).findFirst().orElseThrow();
    }

    // ── JSON ──────────────────────────────────────────────────────────────

    static void json() {
        Object v = Json.parse(" {\"a\": [1, -2.5e1, true, false, null, \"x\\\"y\\\\z\\n\\u00e9\\ud83d\\ude00\"], \"b\": {\"c\": 9007199254740993}} ");
        check(Json.num(v, "a", 0) == 1.0 && Json.at(v, "a", 0) instanceof Long, "integers are Long");
        check(Json.num(v, "a", 1) == -25.0, "exponent numbers");
        check(Json.bool(v, "a", 2) && !Json.bool(v, "a", 3) && Json.at(v, "a", 4) == null, "literals");
        check("x\"y\\z\né😀".equals(Json.str(v, "a", 5)), "escapes and surrogate pairs: " + Json.str(v, "a", 5));
        check(Long.valueOf(9007199254740993L).equals(Json.at(v, "b", "c")), "large integers keep precision");
        check(Json.str(v, "missing", "deeper") == null && Json.list(v, "nope").isEmpty() && Json.map(v, "a") == null, "absent paths are null/empty");
        check("fallback".equals(Json.strOr(v, "fallback", "zzz")), "strOr fallback");
        check(Json.parse("[]") instanceof List<?> l && l.isEmpty(), "empty array");
        for (String bad : new String[]{"{", "{\"a\":}", "[1,]", "\"unterminated", "{\"a\":1} x", "tru", "01x", "\"bad\\q\""}) {
            try { Json.parse(bad); throw new AssertionError("accepted malformed JSON: " + bad); } catch (IllegalArgumentException expected) { }
        }
        check(Json.object("Reading prompt from stdin...") == null && Json.object("{broken") == null, "non-JSON lines are skipped");
    }

    // ── CLI streams ───────────────────────────────────────────────────────

    record Act(String kind, String detail, String path) {}

    static final class Recorder implements AgentBackend.Listener {
        final List<Act> acts = new ArrayList<>();
        final List<String> doing = new ArrayList<>();
        @Override public void activity(String kind, String detail, String path) { acts.add(new Act(kind, detail, path)); }
        @Override public void doing(String text) { doing.add(text); }
        @Override public void output(String chunk) { }
        long count(String kind) { return acts.stream().filter(a -> a.kind().equals(kind)).count(); }
    }

    static Path fixture(String name) {
        Path p = Path.of("tests", "fixtures", name);
        check(Files.exists(p), "fixture present (run from the project root): " + p);
        return p;
    }

    static void claudeFixture() throws Exception {
        Recorder r = new Recorder();
        var stream = new CliAgent.ClaudeStream(Path.of("/tmp/probe-repo"));
        for (String line : Files.readAllLines(fixture("claude-stream.jsonl"))) stream.line(line, r);
        check("61469fdf-3775-47be-afb0-410eea247e33".equals(stream.sessionId), "session id");
        check(!stream.rateLimited, "an allowed rate_limit_event (with rejected overage) is not a limit");
        check(r.count("think") == 0, "empty thinking blocks produce no rows: " + r.acts);
        check(r.count("edit") == 1, "one edit: " + r.acts);
        Act edit = r.acts.stream().filter(a -> a.kind().equals("edit")).findFirst().orElseThrow();
        check(edit.path().equals("hello.txt") && edit.detail().equals("Wrote hello.txt"), "edit path relative to the working folder: " + edit);
        var elsewhere = new Recorder();
        new CliAgent.ClaudeStream(Path.of("/tmp/probe-repo")).line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"name\":\"Read\",\"input\":{\"file_path\":\"/etc/hosts\"}}]}}", elsewhere);
        check(elsewhere.acts.getFirst().path().equals("/etc/hosts") && elsewhere.acts.getFirst().kind().equals("read"), "paths outside the folder stay absolute: " + elsewhere.acts);
        check(r.acts.stream().noneMatch(a -> a.detail().contains("\"hi\"") || a.detail().equals("hi")), "file contents never reach activity rows");
        check(r.count("message") == 1 && r.acts.stream().anyMatch(a -> a.kind().equals("message") && a.detail().equals("DONE")), "text becomes a message row");
        check(r.doing.contains("Thinking") && r.doing.contains("Writing hello.txt"), "doing text: " + r.doing);
        check("DONE".equals(stream.finish(0, "", null)), "final text from result");
        check(stream.cost != null && stream.cost > 0, "cost parsed");
    }

    static void codexFixture() throws Exception {
        Recorder r = new Recorder();
        var stream = new CliAgent.CodexStream(Path.of("/tmp/probe-repo"));
        for (String line : Files.readAllLines(fixture("codex-exec.jsonl"))) stream.line(line, r);
        check("01a09cc7-749d-7e80-898f-aa65328aca72".equals(stream.sessionId), "thread id");
        check(r.count("command") == 2, "commands counted once each (completed only): " + r.acts);
        List<String> commands = r.acts.stream().filter(a -> a.kind().equals("command")).map(Act::detail).toList();
        check(commands.get(0).equals("touch hello.txt"), "bash -lc wrapper stripped: " + commands);
        check(commands.get(1).equals("test \"$(cat hello.txt)\" = hi"), "quoted command kept intact: " + commands);
        check(r.count("edit") == 1, "one file change: " + r.acts);
        Act edit = r.acts.stream().filter(a -> a.kind().equals("edit")).findFirst().orElseThrow();
        check(edit.path().equals("hello.txt") && edit.detail().equals("Edited hello.txt"), "file change path: " + edit);
        check(r.count("message") == 2, "two agent messages: " + r.acts);
        check(r.doing.contains("Running touch hello.txt"), "doing while a command runs: " + r.doing);
        check(stream.completed, "turn completed");
        check("DONE".equals(stream.finish(0, "Reading prompt from stdin...\n", null)), "final text falls back to the last agent message");
        Path last = Files.createTempFile("codex-last", ".txt");
        Files.writeString(last, "Final summary\n");
        check("Final summary".equals(stream.finish(0, "", last)), "final text prefers --output-last-message");
        Files.delete(last);
    }

    /** Real `opencode run --format json` output (a read, then write/read/edit/bash, then reasoning), paths moved to /tmp/probe-repo. */
    static void opencodeFixture() throws Exception {
        Recorder r = new Recorder();
        var stream = new CliAgent.OpencodeStream(Path.of("/tmp/probe-repo"));
        for (String line : Files.readAllLines(fixture("opencode-stream.jsonl"))) stream.line(line, r);
        check(stream.sessionId != null && stream.sessionId.startsWith("ses_"), "session id: " + stream.sessionId);
        check(r.count("read") == 2 && r.acts.stream().anyMatch(a -> a.kind().equals("read") && a.path().equals("notes.txt") && a.detail().equals("Read notes.txt")), "reads, relative to the folder: " + r.acts);
        check(r.acts.stream().anyMatch(a -> a.kind().equals("edit") && a.detail().equals("Wrote made.txt")) && r.acts.stream().anyMatch(a -> a.kind().equals("edit") && a.detail().equals("Edited made.txt")), "write and edit: " + r.acts);
        check(r.acts.stream().anyMatch(a -> a.kind().equals("command") && a.detail().equals("ls")), "bash command: " + r.acts);
        check(r.count("think") == 1, "reasoning becomes a think row: " + r.acts);
        check(r.doing.contains("Thinking") && r.doing.contains("Running ls"), "doing: " + r.doing);
        check("`made.txt`".equals(stream.finish(0, "", null)), "the reply is the last message's text, not earlier steps': " + stream.reply);

        var failed = new CliAgent.OpencodeStream(Path.of("/tmp"));
        Recorder errors = new Recorder();
        for (String line : Files.readAllLines(fixture("opencode-error.jsonl"))) failed.line(line, errors);
        check(errors.count("error") == 1, "error event row");
        expectFailure(() -> failed.finish(1, "", null), "an unknown model is a failure");
        var limited = new CliAgent.OpencodeStream(Path.of("/tmp"));
        limited.line("{\"type\":\"error\",\"error\":{\"name\":\"APIError\",\"data\":{\"message\":\"Rate limit exceeded, try again later\"}}}", r);
        expectLimit(() -> limited.finish(1, "", null), "opencode rate limit");
        var toolError = new Recorder();
        new CliAgent.OpencodeStream(Path.of("/tmp")).line("{\"type\":\"tool_use\",\"part\":{\"tool\":\"edit\",\"state\":{\"status\":\"error\",\"error\":\"oldString not found\",\"input\":{\"filePath\":\"/tmp/a\"}}}}", toolError);
        check(toolError.count("error") == 1 && toolError.count("edit") == 0, "a failed tool is an error row, not an edit: " + toolError.acts);
    }

    /** Qwen Code's stream-json (real init/API-error output from `qwen -o stream-json`, plus its tool names). */
    static void qwenStream() throws Exception {
        Recorder r = new Recorder();
        var failed = new CliAgent.QwenStream(Path.of("/tmp/probe-repo"));
        for (String line : Files.readAllLines(fixture("qwen-api-error.jsonl"))) failed.line(line, r);
        check("qwen3.6-plus".equals(failed.model) && failed.sessionId != null, "init: model and session");
        expectFailure(() -> failed.finish(0, "", null), "an [API Error: 401] result is a failure even though is_error is false");
        var limited = new CliAgent.QwenStream(Path.of("/tmp"));
        limited.line("{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"[API Error: 429 Too many requests]\"}", r);
        expectLimit(() -> limited.finish(0, "", null), "a 429 API error is a limit");

        Recorder tools = new Recorder();
        var ok = new CliAgent.QwenStream(Path.of("/tmp/probe-repo"));
        for (String[] t : new String[][]{{"read_file", "{\"file_path\":\"/tmp/probe-repo/src/A.java\"}"}, {"write_file", "{\"file_path\":\"/tmp/probe-repo/B.md\",\"content\":\"x\"}"},
                {"edit", "{\"file_path\":\"/tmp/probe-repo/src/A.java\",\"old_string\":\"a\",\"new_string\":\"b\"}"}, {"run_shell_command", "{\"command\":\"npm test\"}"},
                {"grep_search", "{\"pattern\":\"TODO\"}"}, {"glob", "{\"pattern\":\"**/*.java\"}"}})
            ok.line("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"name\":\"" + t[0] + "\",\"input\":" + t[1] + "}]}}", tools);
        ok.line("{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"Done.\"}", tools);
        check(tools.acts.get(0).equals(new Act("read", "Read src/A.java", "src/A.java")) && tools.acts.get(1).detail().equals("Wrote B.md")
                && tools.acts.get(2).equals(new Act("edit", "Edited src/A.java", "src/A.java")) && tools.acts.get(3).equals(new Act("command", "npm test", null))
                && tools.count("search") == 2, "Qwen tool names map to rows: " + tools.acts);
        check("Done.".equals(ok.finish(0, "", null)), "Qwen reply from the result");
    }

    static void limits() throws Exception {
        Recorder r = new Recorder();
        var claude = new CliAgent.ClaudeStream(Path.of("/tmp"));
        claude.line("{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"status\":\"rejected\",\"rateLimitType\":\"five_hour\"}}", r);
        claude.line("{\"type\":\"result\",\"is_error\":true,\"result\":\"You've hit your limit · resets 3pm\"}", r);
        expectLimit(() -> claude.finish(1, "", null), "claude rejected rate limit");

        var claude2 = new CliAgent.ClaudeStream(Path.of("/tmp"));
        claude2.line("{\"type\":\"result\",\"is_error\":true,\"result\":\"Claude AI usage limit reached|1789351800\"}", r);
        expectLimit(() -> claude2.finish(1, "", null), "claude usage limit wording");

        var claude3 = new CliAgent.ClaudeStream(Path.of("/tmp"));
        claude3.line("{\"type\":\"result\",\"is_error\":true,\"result\":\"API Error: 500 Internal server error\"}", r);
        expectFailure(() -> claude3.finish(1, "", null), "claude server error is not a limit");

        var claude4 = new CliAgent.ClaudeStream(Path.of("/tmp"));
        claude4.line("{\"type\":\"result\",\"is_error\":false,\"result\":\"I added rate limit handling and quota checks.\"}", r);
        check(claude4.finish(0, "", null).contains("quota"), "limit words in a successful reply are just words");

        var codex = new CliAgent.CodexStream(Path.of("/tmp"));
        codex.line("{\"type\":\"turn.started\"}", r);
        codex.line("{\"type\":\"error\",\"message\":\"You've hit your usage limit. Try again in 3 hours.\"}", r);
        codex.line("{\"type\":\"turn.failed\",\"error\":{\"message\":\"usage limit\"}}", r);
        expectLimit(() -> codex.finish(1, "Reading prompt from stdin...\n", null), "codex usage limit event");

        var codex2 = new CliAgent.CodexStream(Path.of("/tmp"));
        expectLimit(() -> codex2.finish(1, "Reading prompt from stdin...\nERROR: exceeded retry limit, last status: 429 Too Many Requests\n", null), "codex 429 on stderr");

        var codex3 = new CliAgent.CodexStream(Path.of("/tmp"));
        expectFailure(() -> codex3.finish(2, "Reading prompt from stdin...\nerror: unexpected argument '--foo'\n", null), "codex usage error is a plain failure");

        check(CliAgent.limitWording("Session limit reached") && CliAgent.limitWording("quota exceeded") && !CliAgent.limitWording("all good"), "limit wording");
    }

    interface Call { String run() throws Exception; }

    static void expectLimit(Call call, String what) {
        try { call.run(); throw new AssertionError(what + ": no exception"); }
        catch (AgentBackend.LimitReached expected) { }
        catch (Exception e) { throw new AssertionError(what + ": wrong exception " + e); }
    }

    static void expectFailure(Call call, String what) {
        try { call.run(); throw new AssertionError(what + ": no exception"); }
        catch (AgentBackend.LimitReached e) { throw new AssertionError(what + ": misread as a limit: " + e.getMessage()); }
        catch (Exception expected) { }
    }

    static void commands() {
        var claude = new Team.Agent("a", "A", "claude", "haiku", "Role", "");
        var codex = new Team.Agent("b", "B", "codex", "gpt-5-codex", "Role", "");
        Path dir = Path.of("/tmp/work");
        List<String> read = CliAgent.claudeCommand(new AgentBackend.Turn(claude, AgentBackend.Purpose.DISCUSS, "SYS", "P", dir, false));
        check(read.subList(0, 5).equals(List.of("claude", "-p", "--output-format", "stream-json", "--verbose")), "claude base: " + read);
        check(read.containsAll(List.of("--model", "haiku")) && !read.contains("--append-system-prompt"), "claude model, and no appended system prompt: " + read);
        // The role leads the prompt: an appended system prompt changes the prefix Claude Code's cache is keyed on.
        check(CliAgent.input(new AgentBackend.Turn(claude, AgentBackend.Purpose.DISCUSS, "SYS", "P", dir, false)).matches("(?s)SYS.*P"), "claude gets the role in the prompt");
        var resumingClaude = new AgentBackend.Turn(claude, AgentBackend.Purpose.CHAT, "SYS", "P", dir, true, null, List.of(), "sess-1");
        check(CliAgent.input(resumingClaude, "SYS").equals("P"), "a continuing session isn't told its role again: " + CliAgent.input(resumingClaude, "SYS"));
        check(CliAgent.input(resumingClaude, "OLD ROLE").matches("(?s)" + CliAgent.ROLE_CHANGED + ".*SYS.*P"), "a role edited meanwhile is sent again: " + CliAgent.input(resumingClaude, "OLD ROLE"));
        check(CliAgent.input(resumingClaude, null).equals("P"), "a session we have no record of is left alone");
        check(CliAgent.wrappedArgs(List.of("--strict-mcp-config", "--settings", "{}")).equals(List.of("--settings", "{}")), "a lone --strict-mcp-config only hides the user's MCP servers");
        check(CliAgent.wrappedArgs(List.of("--strict-mcp-config", "--mcp-config", "/tmp/m.json")).equals(List.of("--strict-mcp-config", "--mcp-config", "/tmp/m.json")), "an agent with its own MCP config keeps it");
        check(!CliAgent.claudeCommand(new AgentBackend.Turn(new Team.Agent("s", "S", "claude", "", "R", "", "", "--strict-mcp-config"), AgentBackend.Purpose.WORK, "SYS", "P", dir, true)).contains("--strict-mcp-config"),
                "a wrapped work turn reaches the user's MCP servers");
        check(read.subList(read.size() - 6, read.size()).equals(List.of("--disallowedTools", "Edit", "Write", "MultiEdit", "NotebookEdit", "Bash")), "read-only tools last: " + read);
        check(!read.contains("acceptEdits"), "read-only turn has no edit permission");
        List<String> edit = CliAgent.claudeCommand(new AgentBackend.Turn(new Team.Agent("a", "A", "claude", "", "R", ""), AgentBackend.Purpose.WORK, "SYS", "P", dir, true));
        check(edit.containsAll(List.of("--permission-mode", "acceptEdits")) && !edit.contains("--model") && !edit.contains("--disallowedTools"), "edit turn: " + edit);
        List<String> cx = CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.WORK, "SYS", "P", dir, true), Path.of("/tmp/last.txt"));
        check(cx.subList(0, 6).equals(List.of("codex", "exec", "--json", "--color", "never", "--skip-git-repo-check")), "codex base: " + cx);
        int sandbox = cx.indexOf("--sandbox");
        check(cx.get(sandbox + 1).equals("workspace-write") && cx.get(cx.indexOf("-C") + 1).equals("/tmp/work") && cx.get(cx.indexOf("--output-last-message") + 1).equals("/tmp/last.txt") && cx.get(cx.indexOf("-m") + 1).equals("gpt-5-codex"), "codex flags: " + cx);
        List<String> cxRead = CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.DECIDE, "SYS", "P", dir, false), Path.of("/tmp/last.txt"));
        check(cxRead.get(cxRead.indexOf("--sandbox") + 1).equals("read-only"), "codex read-only sandbox");
        check(CliAgent.codexPrompt(new AgentBackend.Turn(codex, AgentBackend.Purpose.WORK, "SYS", "PROMPT", dir, true)).matches("(?s)SYS.*PROMPT"), "codex prompt starts with the role");
        check(CliAgent.stripShell("/usr/bin/bash -lc ls").equals("ls"), "bare wrapper");
        check(CliAgent.stripShell("/usr/bin/bash -lc 'echo '\\''hi'\\'''").equals("echo 'hi'"), "quote escapes: " + CliAgent.stripShell("/usr/bin/bash -lc 'echo '\\''hi'\\'''"));
        check(CliAgent.stripShell("npm test").equals("npm test"), "plain command unchanged");

        // Effort and extra arguments, per CLI.
        var tuned = new Team.Agent("a", "A", "claude", "opus", "Role", "", "xhigh", "--dangerously-skip-permissions --add-dir '/tmp/other dir'");
        List<String> claudeTuned = CliAgent.claudeCommand(new AgentBackend.Turn(tuned, AgentBackend.Purpose.WORK, "SYS", "P", dir, false));
        int extra = claudeTuned.indexOf("--dangerously-skip-permissions");
        check(claudeTuned.get(claudeTuned.indexOf("--effort") + 1).equals("xhigh") && extra > 0 && claudeTuned.get(extra + 2).equals("/tmp/other dir"), "claude effort and extra args: " + claudeTuned);
        check(extra < claudeTuned.indexOf("--disallowedTools"), "extra args come before the variadic tool list so they aren't swallowed: " + claudeTuned);
        var foreignEffort = new Team.Agent("a", "A", "qwen", "", "Role", "", "high", "");
        check(!CliAgent.qwenCommand(new AgentBackend.Turn(foreignEffort, AgentBackend.Purpose.WORK, "S", "P", dir, true)).contains("high"), "an effort the CLI doesn't offer is not passed");
        var codexTuned = new Team.Agent("b", "B", "codex", "gpt-5.6-sol", "Role", "", "max", "--dangerously-bypass-approvals-and-sandbox");
        List<String> cxTuned = CliAgent.codexCommand(new AgentBackend.Turn(codexTuned, AgentBackend.Purpose.WORK, "SYS", "P", dir, true), Path.of("/tmp/last.txt"));
        check(cxTuned.get(cxTuned.indexOf("-c") + 1).equals("model_reasoning_effort=\"max\"") && cxTuned.getLast().equals("--dangerously-bypass-approvals-and-sandbox"), "codex effort and extra args: " + cxTuned);

        var oc = new Team.Agent("c", "C", "opencode", "opencode/big-pickle", "Role", "", "high", "--auto");
        List<String> ocWork = CliAgent.opencodeCommand(new AgentBackend.Turn(oc, AgentBackend.Purpose.WORK, "SYS", "PROMPT", dir, true));
        check(ocWork.subList(0, 6).equals(List.of("opencode", "run", "--format", "json", "--dir", "/tmp/work")) && ocWork.get(ocWork.indexOf("-m") + 1).equals("opencode/big-pickle")
                && ocWork.get(ocWork.indexOf("--variant") + 1).equals("high") && ocWork.getLast().equals("--auto"), "opencode command: " + ocWork);
        var ocRead = new AgentBackend.Turn(oc, AgentBackend.Purpose.DISCUSS, "SYS", "PROMPT", dir, false);
        check(CliAgent.OPENCODE_READ_ONLY.equals(CliAgent.environment(ocRead).get("OPENCODE_CONFIG_CONTENT")), "read-only opencode turns deny edits and the shell");
        var ocWorkTurn = new AgentBackend.Turn(oc, AgentBackend.Purpose.WORK, "S", "P", dir, true);
        check("{\"snapshot\":false}".equals(CliAgent.opencodeConfig(ocWorkTurn)), "work turns keep opencode's own permissions and only turn snapshots off: " + CliAgent.opencodeConfig(ocWorkTurn));
        check(CliAgent.environment(ocWorkTurn).containsKey("OPENCODE_CONFIG_CONTENT"), "every opencode turn gets the inline config");
        // The user's own inline config is kept: their keys stay, snapshots go off unless they chose, read-only turns add their denials.
        String mine = "{\"model\":\"opencode/big-pickle\",\"permission\":{\"webfetch\":\"allow\"}}";
        Map<String, Object> merged = Json.object(CliAgent.opencodeConfig(ocRead, mine));
        check(merged != null && "opencode/big-pickle".equals(Json.str(merged, "model")) && Boolean.FALSE.equals(merged.get("snapshot"))
                && "allow".equals(Json.str(merged, "permission", "webfetch")) && "deny".equals(Json.str(merged, "permission", "edit")) && "deny".equals(Json.str(merged, "permission", "bash")),
                "the user's inline config merges: " + merged);
        check(Boolean.TRUE.equals(Json.object(CliAgent.opencodeConfig(ocWorkTurn, "{\"snapshot\":true}")).get("snapshot")), "a snapshot choice in the user's config stands");
        check("{\"snapshot\":false}".equals(CliAgent.opencodeConfig(ocWorkTurn, "not json")), "an unreadable user config is replaced");
        check(Json.object(CliAgent.OPENCODE_READ_ONLY) != null && "deny".equals(Json.str(Json.parse(CliAgent.OPENCODE_READ_ONLY), "permission", "bash")), "read-only config is valid JSON");
        check(CliAgent.input(ocRead).matches("(?s)SYS.*PROMPT"), "opencode gets the role in the prompt");

        var qwen = new Team.Agent("d", "D", "qwen", "qwen3.6-plus", "Role", "", "", "--max-session-turns 20");
        List<String> qwWork = CliAgent.qwenCommand(new AgentBackend.Turn(qwen, AgentBackend.Purpose.WORK, "SYS", "PROMPT", dir, true));
        check(qwWork.subList(0, 5).equals(List.of("qwen", "-o", "stream-json", "--approval-mode", "auto-edit")) && qwWork.get(qwWork.indexOf("--append-system-prompt") + 1).equals("SYS")
                && qwWork.subList(qwWork.size() - 2, qwWork.size()).equals(List.of("--max-session-turns", "20")), "qwen command: " + qwWork);
        check(CliAgent.qwenCommand(new AgentBackend.Turn(qwen, AgentBackend.Purpose.DECIDE, "SYS", "P", dir, false)).contains("plan"), "read-only qwen turns use plan mode");
        check(CliAgent.input(new AgentBackend.Turn(qwen, AgentBackend.Purpose.WORK, "SYS", "PROMPT", dir, true)).equals("PROMPT"), "qwen takes the role as a system prompt");
        check(CliAgent.commandLine(List.of("claude", "--append-system-prompt", "long role text", "--add-dir", "/tmp/a b")).equals("claude --append-system-prompt '…' --add-dir '/tmp/a b'"), "command line for the Live output");
    }

    /** Claude agents on ultracode: workflows are allowed where they'd need approval, consults never run one, prompts say so, the editor warns. */
    static void workflowCommands() throws Exception {
        Path dir = Path.of("/tmp/work");
        var ultra = new Team.Agent("u", "U", "claude", "opus", "Role", "", "ultracode", "");
        var turn = new AgentBackend.Turn(ultra, AgentBackend.Purpose.WORK, "S", "P", dir, true);
        check("3600000".equals(CliAgent.environment(turn).get("CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS")), "one-shot Claude waits up to 60 minutes for workflows: " + CliAgent.environment(turn));
        check(!CliAgent.environment(new AgentBackend.Turn(new Team.Agent("c", "C", "codex", "", "R", ""), AgentBackend.Purpose.WORK, "S", "P", dir, true)).containsKey("CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS"), "only for Claude");
        List<String> work = CliAgent.claudeCommand(turn);
        check(work.subList(work.size() - 2, work.size()).equals(List.of("--allowedTools", "Workflow")), "ultracode in acceptEdits pre-approves the Workflow tool: " + work);
        List<String> withSkills = CliAgent.claudeCommand(turn, List.of("Bash(/x/screenshot.sh *)"));
        check(withSkills.subList(withSkills.size() - 3, withSkills.size()).equals(List.of("--allowedTools", "Bash(/x/screenshot.sh *)", "Workflow")), "in the one trailing list: " + withSkills);
        var bypass = new Team.Agent("u", "U", "claude", "opus", "Role", "", "ultracode", "--dangerously-skip-permissions --strict-mcp-config");
        check(!CliAgent.claudeCommand(new AgentBackend.Turn(bypass, AgentBackend.Purpose.WORK, "S", "P", dir, true)).contains("Workflow"), "skipped permissions need no rule");
        var bypassSettings = new Team.Agent("u", "U", "claude", "opus", "Role", "", "ultracode", "--settings '{\"permissions\":{\"defaultMode\":\"bypassPermissions\"}}'");
        check(!CliAgent.claudeCommand(new AgentBackend.Turn(bypassSettings, AgentBackend.Purpose.CHAT, "S", "P", dir, true)).contains("--allowedTools"), "nor bypassPermissions");
        check(!CliAgent.claudeCommand(new AgentBackend.Turn(new Team.Agent("h", "H", "claude", "opus", "Role", "", "high", ""), AgentBackend.Purpose.WORK, "S", "P", dir, true)).contains("--allowedTools"), "other efforts add nothing");
        List<String> consult = CliAgent.claudeCommand(new AgentBackend.Turn(ultra, AgentBackend.Purpose.CONSULT, "S", "P", dir, false));
        check(consult.subList(consult.size() - 7, consult.size()).equals(List.of("--disallowedTools", "Edit", "Write", "MultiEdit", "NotebookEdit", "Bash", "Workflow")), "a consult can't run workflows or the shell: " + consult);
        check(consult.get(consult.indexOf("--effort") + 1).equals("medium"), "a consult thinks at most at medium: " + consult);
        check(CliAgent.effort(new AgentBackend.Turn(new Team.Agent("l", "L", "claude", "opus", "R", "", "low", ""), AgentBackend.Purpose.CONSULT, "S", "P", dir, false)).equals("low")
                && CliAgent.effort(new AgentBackend.Turn(new Team.Agent("l", "L", "claude", "opus", "R", "", "", ""), AgentBackend.Purpose.CONSULT, "S", "P", dir, false)).isEmpty()
                && CliAgent.effort(new AgentBackend.Turn(new Team.Agent("c", "C", "codex", "", "R", "", "max", ""), AgentBackend.Purpose.CONSULT, "S", "P", dir, false)).equals("medium"), "consult effort caps");
        // Per-turn overrides: Budget mode and the router's difficulty change what a turn runs as without touching the team.
        var budgeted = new AgentBackend.Turn(ultra, AgentBackend.Purpose.WORK, "S", "P", dir, true).as("sonnet", "xhigh", null);
        List<String> cheap = CliAgent.claudeCommand(budgeted);
        check(cheap.get(cheap.indexOf("--model") + 1).equals("sonnet") && cheap.get(cheap.indexOf("--effort") + 1).equals("xhigh"), "overrides win over the agent: " + cheap);
        check(!CliAgent.liveSignature(cheap, budgeted).equals(CliAgent.liveSignature(CliAgent.claudeCommand(new AgentBackend.Turn(ultra, AgentBackend.Purpose.WORK, "S", "P", dir, true)),
                new AgentBackend.Turn(ultra, AgentBackend.Purpose.WORK, "S", "P", dir, true))), "a changed override starts a fresh live session");
        List<String> planning = CliAgent.claudeCommand(new AgentBackend.Turn(ultra, AgentBackend.Purpose.CHAT, "S", "P", dir, true).as(null, null, "plan"));
        check(planning.get(planning.indexOf("--permission-mode") + 1).equals("plan"), "plan mode replaces acceptEdits: " + planning);
        List<String> decide = CliAgent.claudeCommand(new AgentBackend.Turn(ultra, AgentBackend.Purpose.DECIDE, "S", "P", dir, false));
        check(decide.get(decide.indexOf("--effort") + 1).equals("medium") && decide.getLast().equals("Bash"), "plans stay at medium, without the Workflow denial: " + decide);
        check(!AgentBackend.Purpose.CONSULT.coordination() && !new AgentBackend.Turn(ultra, AgentBackend.Purpose.CONSULT, "S", "P", dir, false).conversational(), "a consult is neither coordination nor conversational");
        check(CliAgent.onceKey(turn).equals("u") && CliAgent.onceKey(new AgentBackend.Turn(ultra, AgentBackend.Purpose.CONSULT, "S", "P", dir, false)).equals("u#consult"), "consults keep their own one-shot slot");

        // Prompts: the ultracode rule line invites workflows; every other agent's is exactly what it was.
        Path project = Files.createTempDirectory("pointbridge-workflow-prompts-");
        RunnerHost.Snapshot team = new RunnerHost.Snapshot(List.of(ultra, new Team.Agent("h", "H", "claude", "opus", "Role", "u", "high", "")),
                List.of(new RunnerHost.Bubble("b1", "Main", List.of("u", "h"), "")), "b1", project, project.resolve(".pointbridge"), false, 0);
        RunnerPrompts.Context context = new RunnerPrompts.Context(team, project, false, "Do it");
        String ultraWork = RunnerPrompts.work(context, team.bubble("b1"), ultra, "Do it", "the user");
        check(ultraWork.contains("use Claude Code's Workflow tool") && !ultraWork.contains("start other agents") && ultraWork.contains("give your summary after its result arrives"), "ultracode work: " + ultraWork);
        String highWork = RunnerPrompts.work(context, team.bubble("b1"), team.agent("h"), "Do it", "the user");
        check(highWork.endsWith("Rules:\n- Implement the job in the working folder and verify it (build, run tests or check the result) where practical.\n"
                + "- Stay within your job; keep changes focused. Do not commit, create branches or start other agents.\n"
                + "- Finish with a summary of at most 6 lines: what changed (files), how you verified it, and anything left undone."), "other agents' rules are unchanged: " + highWork);
        String ultraChat = RunnerPrompts.chat(context, ultra, List.of(), "Hi");
        check(ultraChat.contains("- Do not commit. You may use Claude Code's Workflow tool for substantial work; don't start Pointbridge agents yourself.\n"), "ultracode chat: " + ultraChat);
        check(RunnerPrompts.chat(context, team.agent("h"), List.of(), "Hi").endsWith("Rules:\n- Do what the user asks. You may read and edit files in the working folder and run commands to verify.\n- Do not commit or start other agents.\n- Reply to the user concisely; if you changed files, say which."), "other chats unchanged");
        check(!RunnerPrompts.workflows(new Team.Agent("c", "C", "codex", "", "R", "", "max", "")) && RunnerPrompts.workflows(ultra), "only Claude on ultracode");

        // The editor's warning, with the user's own arguments.
        String userArgs = "--dangerously-skip-permissions --strict-mcp-config --settings '{\"advisorModel\":\"\",\"workflowKeywordTriggerEnabled\":false,\"workflowSizeGuideline\":\"small\",\"permissions\":{\"deny\":[\"Workflow\"]}}'";
        check("Ultracode needs Claude Code's Workflow tool, but these arguments deny it. Remove \"Workflow\" from permissions.deny in --settings.".equals(Providers.effortWarning("claude", "opus", "ultracode", userArgs)), "deny Workflow warns");
        check(Providers.effortWarning("claude", "opus", "ultracode", userArgs.replace(",\"permissions\":{\"deny\":[\"Workflow\"]}", "")) == null, "without the deny: no warning");
        check(Providers.effortWarning("claude", "opus", "high", userArgs) == null && Providers.effortWarning("codex", "", "ultracode", userArgs) == null, "only ultracode on Claude");
        check("Haiku can't run ultracode; Claude Code falls back to its normal effort.".equals(Providers.effortWarning("claude", "haiku", "ultracode", "")), "Haiku warns");
        check(Providers.effortWarning("claude", "opus", "ultracode", "--disallowedTools Workflow Bash") != null && Providers.effortWarning("claude", "opus", "ultracode", "--settings='{\"permissions\":{\"deny\":[\"Workflow(x)\"]}}'") != null
                && Providers.effortWarning("claude", "opus", "ultracode", "--settings '{broken") == null, "other denials, and unreadable arguments: " + Providers.effortWarning("claude", "opus", "ultracode", "--disallowedTools Workflow Bash"));

        // A reply given while the turn keeps running is posted at once, before the final one, which holds the process.
        FakeHost host = new FakeHost();
        host.snapshot = team;
        TeamRunner runner = new TeamRunner(host, new AgentBackend() {
            @Override public String run(Turn t, Listener listener, Cancel cancel) {
                listener.interim("Launched a workflow to review auth.");
                return "Reviewed auth: two fixes.";
            }
        });
        runner.sendToAgent("u", "Review auth");
        check(runner.awaitIdle(5000), "interim chat finished");
        check(authorsKinds(host.thread("agent:u")).equals(List.of("user/TEXT", "u/TEXT", "u/TEXT")) && host.thread("agent:u").get(1).text().equals("Launched a workflow to review auth.")
                && host.thread("agent:u").get(2).text().equals("Reviewed auth: two fixes."), "interim then final: " + authorsKinds(host.thread("agent:u")));
    }

    /** Coordination turns think at most at medium; work keeps the agent's effort; sessions continue where the CLI can. */
    static void effortsAndSessions() {
        Path dir = Path.of("/tmp/work");
        java.util.function.BiFunction<Team.Agent, AgentBackend.Purpose, String> claudeEffort = (a, p) -> {
            List<String> cmd = CliAgent.claudeCommand(new AgentBackend.Turn(a, p, "S", "P", dir, p == AgentBackend.Purpose.WORK));
            return cmd.contains("--effort") ? cmd.get(cmd.indexOf("--effort") + 1) : "";
        };
        var ultra = new Team.Agent("a", "A", "claude", "opus", "Role", "", "ultracode", "");
        check(claudeEffort.apply(ultra, AgentBackend.Purpose.WORK).equals("ultracode") && claudeEffort.apply(ultra, AgentBackend.Purpose.CHAT).equals("ultracode"), "work and chat keep ultracode");
        for (var p : List.of(AgentBackend.Purpose.DISCUSS, AgentBackend.Purpose.DECIDE, AgentBackend.Purpose.REPORT, AgentBackend.Purpose.ROUTE))
            check(claudeEffort.apply(ultra, p).equals("medium"), p + " is capped at medium");
        check(claudeEffort.apply(new Team.Agent("a", "A", "claude", "opus", "Role", "", "low", ""), AgentBackend.Purpose.DECIDE).equals("low"), "a lower effort stays");
        check(claudeEffort.apply(new Team.Agent("a", "A", "claude", "opus", "Role", "", "", ""), AgentBackend.Purpose.DECIDE).equals("medium"), "no effort set: medium for coordination");
        check(claudeEffort.apply(new Team.Agent("a", "A", "claude", "opus", "Role", "", "", ""), AgentBackend.Purpose.WORK).isEmpty(), "no effort set: the CLI default for work");
        check(claudeEffort.apply(new Team.Agent("a", "A", "claude", "haiku", "Role", "", "", ""), AgentBackend.Purpose.DECIDE).isEmpty(), "Haiku gets no effort it may not take");
        var codex = new Team.Agent("b", "B", "codex", "", "Role", "", "max", "");
        List<String> plan = CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.DECIDE, "S", "P", dir, false), Path.of("/tmp/l"));
        check(plan.contains("model_reasoning_effort=\"medium\""), "codex plans at medium: " + plan);
        var pickle = new Team.Agent("c", "C", "opencode", "opencode/big-pickle", "Role", "", "", "");
        check(!CliAgent.opencodeCommand(new AgentBackend.Turn(pickle, AgentBackend.Purpose.ROUTE, "S", "P", dir, false)).contains("--variant"), "opencode without an effort stays on its default");
        check(CliAgent.qwenCommand(new AgentBackend.Turn(new Team.Agent("d", "D", "qwen", "", "R", ""), AgentBackend.Purpose.DECIDE, "S", "P", dir, false)).stream().noneMatch(w -> w.equals("medium")), "qwen has no effort");

        var resumed = new AgentBackend.Turn(ultra, AgentBackend.Purpose.WORK, "S", "P", dir, true, null, List.of(), "sess-1");
        List<String> claude = CliAgent.claudeCommand(resumed);
        check(claude.get(claude.indexOf("--resume") + 1).equals("sess-1"), "claude continues the session: " + claude);
        check(!CliAgent.claudeCommand(resumed.fresh()).contains("--resume"), "a fresh turn doesn't");
        List<String> oc = CliAgent.opencodeCommand(new AgentBackend.Turn(pickle, AgentBackend.Purpose.WORK, "S", "P", dir, true, null, List.of(), "ses_x"));
        check(oc.get(oc.indexOf("--session") + 1).equals("ses_x"), "opencode continues the session: " + oc);
        check(!CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.WORK, "S", "P", dir, true, null, List.of(), "t"), Path.of("/tmp/l")).contains("t"), "codex never resumes (exec resume takes no sandbox)");
        check(CliAgent.resumable("claude") && CliAgent.resumable("opencode") && !CliAgent.resumable("codex") && !CliAgent.resumable("qwen"), "resumable CLIs");
    }

    static void extraArgs() {
        check(CliAgent.splitArgs("").isEmpty() && CliAgent.splitArgs("   ").isEmpty() && CliAgent.splitArgs(null).isEmpty(), "blank is no arguments");
        check(CliAgent.splitArgs("--a  --b=1\t-c").equals(List.of("--a", "--b=1", "-c")), "whitespace splits");
        check(CliAgent.splitArgs("--name 'two words' \"say \\\"hi\\\"\"").equals(List.of("--name", "two words", "say \"hi\"")), "quotes: " + CliAgent.splitArgs("--name 'two words' \"say \\\"hi\\\"\""));
        check(CliAgent.splitArgs("a\\ b 'it'\\''s' \"\\n\"").equals(List.of("a b", "it's", "\\n")), "backslashes: " + CliAgent.splitArgs("a\\ b 'it'\\''s' \"\\n\""));
        check(CliAgent.splitArgs("--x=''").equals(List.of("--x=")) && CliAgent.splitArgs("''").equals(List.of("")), "empty quoted words are kept");
        check(CliAgent.splitArgs("-c 'model=\"o3\"'").equals(List.of("-c", "model=\"o3\"")), "double quotes inside single quotes");
        for (String bad : List.of("'open", "\"open", "trailing\\"))
            try { CliAgent.splitArgs(bad); throw new AssertionError("accepted: " + bad); } catch (IllegalArgumentException expected) { }
        check("Unclosed double quote".equals(Overlays.argsProblem("--x \"y")) && Overlays.argsProblem("--x 'y'") == null, "editor wording");
    }

    // ── Plans ─────────────────────────────────────────────────────────────

    static void plans() {
        List<RunnerPrompts.Target> targets = List.of(
                new RunnerPrompts.Target("bubble:b2", "b2", "UI team", true),
                new RunnerPrompts.Target("bubble:b3", "b3", "Core team", true),
                new RunnerPrompts.Target("agent:lead", "lead", "Project lead", false),
                new RunnerPrompts.Target("agent:planner", "planner", "Planner", false));
        String plan = """
                Here's the plan. Task breakdown below.

                TASK bubble:b2
                Build the settings page.
                END TASK

                **TASK Core team**
                Expose the provider list.
                **END TASK**

                - task: agent:planner (Planner)
                Review the config format.
                end task

                TASK agent:ghost
                Nobody by that name.
                END TASK

                TASK `b2`
                Also add motion.
                END TASK

                task Project Lead
                Coordinate the rest.""";
        List<RunnerPrompts.Assignment> jobs = RunnerPrompts.parsePlan(plan, targets);
        check(jobs.size() == 4, "four targets parsed: " + jobs);
        check(jobs.get(0).target().id().equals("b2") && jobs.get(0).job().contains("Build the settings page.") && jobs.get(0).job().contains("Also add motion."), "duplicate target merged: " + jobs.get(0));
        check(jobs.get(1).target().id().equals("b3") && jobs.get(1).job().equals("Expose the provider list."), "names and markdown: " + jobs.get(1));
        check(jobs.get(2).target().id().equals("planner") && jobs.get(2).job().equals("Review the config format."), "lowercase and parenthetical: " + jobs.get(2));
        check(jobs.get(3).target().id().equals("lead") && jobs.get(3).job().equals("Coordinate the rest."), "missing END TASK at the end: " + jobs.get(3));
        check(jobs.stream().noneMatch(j -> j.job().contains("Nobody")), "unknown targets are ignored: " + jobs);
        check(RunnerPrompts.parsePlan("I think we should split it between UI and Core.", targets).isEmpty(), "prose only → nothing");
        check(RunnerPrompts.parsePlan("TASK bubble:b2\n\nEND TASK", targets).isEmpty(), "empty body ignored");
        check(RunnerPrompts.resolve("team: UI team", targets).id().equals("b2") && RunnerPrompts.resolve("agent:PLANNER", targets).id().equals("planner"), "type prefixes and case");
        check(RunnerPrompts.resolve("the core team", targets).id().equals("b3"), "loose name match");
        check(RunnerPrompts.resolve("breakdown below", targets) == null, "junk target");

        List<RunnerPrompts.Assignment> ordered = RunnerPrompts.parsePlan("""
                TASK agent:planner
                Write the config format.
                END TASK
                TASK bubble:b2 AFTER agent:planner
                Build the page on it.
                END TASK
                TASK Core team
                AFTER: Planner and UI team
                Wire it up.
                END TASK
                TASK agent:lead after bubble:b3, agent:ghost
                Review.
                END TASK""", targets);
        check(ordered.size() == 4 && ordered.get(0).after().isEmpty(), "first job waits for nothing: " + ordered);
        check(ordered.get(1).target().id().equals("b2") && ordered.get(1).after().equals(List.of(targets.get(3))) && ordered.get(1).job().equals("Build the page on it."), "AFTER on the TASK line: " + ordered.get(1));
        check(ordered.get(2).after().equals(List.of(targets.get(3), targets.get(0))) && ordered.get(2).job().equals("Wire it up."), "an AFTER line opening the block: " + ordered.get(2));
        check(ordered.get(3).after().equals(List.of(targets.get(1))), "unknown names are dropped: " + ordered.get(3));
        List<RunnerPrompts.Assignment> backwards = RunnerPrompts.parsePlan("TASK agent:planner AFTER bubble:b2\nFirst.\nEND TASK\nTASK bubble:b2 AFTER bubble:b2\nSecond.\nEND TASK", targets);
        check(backwards.get(0).after().isEmpty() && backwards.get(1).after().isEmpty(), "only earlier jobs, never itself, so nothing loops: " + backwards);
        check(RunnerPrompts.asksForMeeting("**MEETING**") && RunnerPrompts.asksForMeeting("meeting.") && !RunnerPrompts.asksForMeeting("TASK agent:x\nmeeting notes\nEND TASK"), "a lead asking for a meeting");
        check(RunnerPrompts.wantsDiscussion("Discuss how to add undo") && RunnerPrompts.wantsDiscussion("brainstorming ideas first") && !RunnerPrompts.wantsDiscussion("Fix the discount code"), "requests that ask for a meeting");

        List<RunnerPrompts.Target> people = List.of(new RunnerPrompts.Target("agent:d1", "d1", "BackendDev1", false), new RunnerPrompts.Target("bubble:bk", "bk", "Backend", true));
        RunnerPrompts.Route route = RunnerPrompts.parseRoute("Sure!\n```json\n{\"difficulty\": \"Small\", \"target\": \"BackendDev1\", \"why\": \"reuses {the} freeze code\"}\n```", people);
        check(route != null && route.difficulty().equals("small") && route.target().id().equals("d1") && route.why().equals("reuses {the} freeze code") && !route.large(), "a routing answer in a fence: " + route);
        check(RunnerPrompts.parseRoute("{\"difficulty\":\"large\",\"target\":\"bubble:bk\"}", people).target().bubble(), "a bubble by key, no reason");
        check(RunnerPrompts.parseRoute("{\"difficulty\":\"huge\",\"target\":\"Backend\"}", people) == null && RunnerPrompts.parseRoute("{\"difficulty\":\"small\",\"target\":\"Nobody\"}", people) == null
                && RunnerPrompts.parseRoute("BackendDev1 should do it", people) == null, "unusable answers");
        check(RunnerPrompts.messages(List.of("one")).equals("one") && RunnerPrompts.messages(List.of("one", "two")).equals(RunnerPrompts.MESSAGES + "\n\n1. one\n\n2. two"), "several waiting messages");
    }

    // ── Fakes ─────────────────────────────────────────────────────────────

    static final class FakeHost implements RunnerHost {
        final Conversations conversations = new Conversations();
        final Map<String, String> statuses = new ConcurrentHashMap<>();
        final List<String> stateLog = Collections.synchronizedList(new ArrayList<>());
        final List<Act> activity = Collections.synchronizedList(new ArrayList<>());
        final List<String> running = Collections.synchronizedList(new ArrayList<>());
        final Map<String, Set<String>> typing = new ConcurrentHashMap<>();
        final Map<Integer, RunnerHost.Ask> asks = new ConcurrentHashMap<>();
        final StringBuilder output = new StringBuilder();
        volatile Path runDir;
        volatile boolean runIsolated;
        volatile boolean budget, effortFromDifficulty;
        Snapshot snapshot;

        @Override public Snapshot snapshot() { return snapshot; }

        @Override public boolean budget() { return budget; }

        @Override public boolean effortFromDifficulty() { return effortFromDifficulty; }

        @Override public void askChanged(Ask ask) { asks.put(ask.id(), ask); }

        @Override public synchronized List<Conversations.Message> recent(String key, int count) {
            var all = conversations.thread(key).messages;
            return List.copyOf(all.subList(Math.max(0, all.size() - count), all.size()));
        }

        @Override public synchronized void message(String key, String author, String text, Conversations.Kind kind) { conversations.post(key, author, text, kind, 0); }

        @Override public void typing(String key, String agentId, boolean on) {
            Set<String> set = typing.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet());
            if (on) set.add(agentId); else set.remove(agentId);
        }

        @Override public void state(String agentId, String status, String doing) {
            if (status == null) statuses.remove(agentId); else statuses.put(agentId, status);
            stateLog.add(agentId + "=" + status);
        }

        @Override public void clearStates() { statuses.clear(); }
        @Override public void activity(String agentId, String kind, String detail, String path) { activity.add(new Act(kind, agentId + ": " + detail, path)); }
        @Override public synchronized void output(String agentId, String chunk) { output.append(chunk); }
        @Override public void running(boolean on, String status) { running.add(on + ":" + status); }
        @Override public void runFolder(Path dir, boolean isolated) { runDir = dir; runIsolated = isolated; }
        /** How each turn ended, in order. */
        final List<String> ends = Collections.synchronizedList(new ArrayList<>());
        @Override public void processEnd(String id, AgentProcess.Status status) { ends.add(status.json); }

        synchronized List<Conversations.Message> thread(String key) { return List.copyOf(conversations.thread(key).messages); }

        boolean anyTyping() { return typing.values().stream().anyMatch(s -> !s.isEmpty()); }
    }

    static final class FakeBackend implements AgentBackend {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final List<Turn> turns = Collections.synchronizedList(new ArrayList<>());
        final Function<Turn, String> script;
        final java.util.concurrent.atomic.AtomicInteger live = new java.util.concurrent.atomic.AtomicInteger(), peak = new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean sawCancel, sessions;

        FakeBackend(Function<Turn, String> script) { this.script = script; }

        @Override public String run(Turn turn, Listener listener, Cancel cancel) throws Exception {
            peak.accumulateAndGet(live.incrementAndGet(), Math::max);
            try {
                return runCounted(turn, listener, cancel);
            } finally {
                live.decrementAndGet();
            }
        }

        private String runCounted(Turn turn, Listener listener, Cancel cancel) throws Exception {
            cancel.check();
            calls.add(turn.agent().id() + ":" + turn.purpose());
            turns.add(turn);
            if (sessions) listener.session("s-" + turn.agent().id() + "-" + turns.size());
            listener.doing("Thinking");
            listener.activity("read", "Read src/Main.java", turn.dir().resolve("src/Main.java").toString());
            String reply = script.apply(turn);
            if (reply == null) throw new IOException("scripted failure");
            if (reply.startsWith("LIMIT")) throw new LimitReached("usage limit reached");
            if (reply.equals("BLOCK")) {
                CountDownLatch released = new CountDownLatch(1);
                Runnable unregister = cancel.onCancel(released::countDown);
                try {
                    released.await(10, TimeUnit.SECONDS);
                } finally {
                    unregister.run();
                }
                sawCancel = cancel.cancelled();
                throw new Stopped();
            }
            return reply;
        }
    }

    static RunnerHost.Snapshot team(Path project, int rounds, boolean isolate, String leadProvider) {
        List<Team.Agent> agents = List.of(
                new Team.Agent("lead", "Project lead", leadProvider, "", "Plans and splits work.", ""),
                new Team.Agent("planner", "Planner", "codex", "", "Challenges the plan.", "lead"),
                new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "lead"),
                new Team.Agent("ui-dev", "UI engineer", "codex", "", "Implements panels.", "ui"),
                new Team.Agent("core", "Core lead", "codex", "", "Owns runners.", "lead"));
        List<RunnerHost.Bubble> bubbles = List.of(
                new RunnerHost.Bubble("b1", "Management", List.of("lead", "planner"), ""),
                new RunnerHost.Bubble("b2", "UI team", List.of("ui", "ui-dev"), "b1"),
                new RunnerHost.Bubble("b3", "Core team", List.of("core"), "b1"));
        return new RunnerHost.Snapshot(agents, bubbles, "b1", project, project.resolve(".pointbridge"), isolate, rounds);
    }

    static String jobText(String prompt) {
        int at = prompt.indexOf("Your job, from ");
        String rest = prompt.substring(prompt.indexOf(":\n", at) + 2);
        return rest.substring(0, rest.indexOf("\n\nRules:")).strip();
    }

    static List<String> authorsKinds(List<Conversations.Message> messages) {
        return messages.stream().map(m -> m.author() + "/" + m.kind()).toList();
    }

    // ── Meetings ──────────────────────────────────────────────────────────

    /** A utility bubble serving UI team and Core team: each hands it a job, and each report goes back to the bubble that asked. */
    static void sharedUtility() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-shared-");
        FakeHost host = new FakeHost();
        List<Team.Agent> agents = List.of(
                new Team.Agent("lead", "Project lead", "claude", "", "Plans.", ""),
                new Team.Agent("ui", "UI lead", "claude", "", "Interface.", "lead"),
                new Team.Agent("ui-dev", "UI engineer", "codex", "", "Panels.", "ui"),
                new Team.Agent("core", "Core lead", "codex", "", "Runners.", "lead"),
                new Team.Agent("fetch", "Fetcher", "claude", "", "Fetches files.", "ui"),
                new Team.Agent("fetch-dev", "Fetch engineer", "codex", "", "Downloads.", "fetch"));
        host.snapshot = new RunnerHost.Snapshot(agents, List.of(
                new RunnerHost.Bubble("b1", "Management", List.of("lead"), ""),
                new RunnerHost.Bubble("b2", "UI team", List.of("ui", "ui-dev"), "b1"),
                new RunnerHost.Bubble("b3", "Core team", List.of("core"), "b1"),
                new RunnerHost.Bubble("b4", "Utility", List.of("fetch", "fetch-dev"), List.of("b2", "b3"))),
                "b1", project, project.resolve(".pointbridge"), false, 0);
        FakeBackend backend = new FakeBackend(t -> switch (t.purpose()) {
            case DECIDE -> switch (t.agent().id()) {
                case "lead" -> "TASK bubble:b2\nBuild the icon picker.\nEND TASK\nTASK bubble:b3\nWire the provider list.\nEND TASK";
                case "ui" -> "TASK bubble:b4\nFetch the icon files.\nEND TASK";
                case "core" -> "TASK bubble:b4\nFetch the provider manifest.\nEND TASK";
                default -> "TASK agent:fetch-dev\n" + (t.prompt().contains("icon files") ? "Download the icons." : "Download the manifest.") + "\nEND TASK";
            };
            case WORK -> "Did: " + jobText(t.prompt());
            case REPORT -> "Report from " + t.agent().name();
            default -> "?";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Ship the provider picker.");
        check(runner.awaitIdle(10_000), "shared run finished");

        List<String> calls = List.copyOf(backend.calls);
        check(calls.getFirst().equals("lead:DECIDE") && calls.getLast().equals("lead:REPORT") && calls.size() == 8, "a plan, both branches, one report: " + calls);
        check(new TreeSet<>(calls.subList(1, 7)).equals(new TreeSet<>(List.of("ui:DECIDE", "core:DECIDE", "fetch:DECIDE", "fetch-dev:WORK")))
                && Collections.frequency(calls, "fetch:DECIDE") == 2 && Collections.frequency(calls, "fetch-dev:WORK") == 2, "both controllers use the utility, and single-job plans skip their report turn: " + calls);

        var utility = host.thread("bubble:b4");
        Set<String> tasks = new HashSet<>();
        for (var m : utility) if (m.kind() == Conversations.Kind.TASK) tasks.add(m.author() + "|" + m.text());
        check(tasks.equals(Set.of("bubble:b2|Fetch the icon files.", "bubble:b3|Fetch the provider manifest.")), "the utility's chat shows a job from each controller: " + authorsKinds(utility));

        var uiThread = host.thread("bubble:b2");
        var coreThread = host.thread("bubble:b3");
        check(uiThread.stream().anyMatch(m -> m.author().equals("bubble:b4") && m.kind() == Conversations.Kind.REPORT && m.text().equals("Did: Download the icons.")), "UI team gets its report: " + authorsKinds(uiThread));
        check(coreThread.stream().anyMatch(m -> m.author().equals("bubble:b4") && m.kind() == Conversations.Kind.REPORT && m.text().equals("Did: Download the manifest.")), "Core team gets its report: " + authorsKinds(coreThread));
        check(uiThread.stream().noneMatch(m -> m.text().contains("manifest")) && coreThread.stream().noneMatch(m -> m.text().contains("icons")), "reports never cross to the other controller");

        List<AgentBackend.Turn> fetchPlans = backend.turns.stream().filter(t -> t.agent().id().equals("fetch") && t.purpose() == AgentBackend.Purpose.DECIDE).toList();
        String fromUi = fetchPlans.stream().map(AgentBackend.Turn::prompt).filter(x -> x.contains("icon files")).findFirst().orElseThrow();
        String fromCore = fetchPlans.stream().map(AgentBackend.Turn::prompt).filter(x -> x.contains("provider manifest")).findFirst().orElseThrow();
        check(fromUi.contains("“Utility” is a shared team: it serves “UI team” and “Core team”") && fromUi.contains("This job comes from “UI team”, and your report goes back to “UI team” only.")
                && fromUi.contains("from “UI team” (one of the bubbles yours serves)"), "the shared bubble's prompt names the teams it serves and who asked");
        check(fromCore.contains("This job comes from “Core team”"), "the second job names its own controller");
        check(backend.turns.stream().filter(t -> t.agent().id().equals("fetch-dev")).allMatch(t -> t.prompt().contains("is a shared team: it serves “UI team” and “Core team”")), "workers in it know it is shared");
        String uiPlan = backend.turns.stream().filter(t -> t.agent().id().equals("ui") && t.purpose() == AgentBackend.Purpose.DECIDE).findFirst().orElseThrow().prompt();
        String corePlan = backend.turns.stream().filter(t -> t.agent().id().equals("core") && t.purpose() == AgentBackend.Purpose.DECIDE).findFirst().orElseThrow().prompt();
        check(uiPlan.contains("Utility [bubble:b4]") && uiPlan.contains("shared: it also takes jobs from “Core team”") && corePlan.contains("shared: it also takes jobs from “UI team”"), "each controller sees it may use the utility and who else does");
        check(!backend.turns.getFirst().prompt().contains("Utility"), "the main bubble only lists the bubbles it controls");
        List<String> reports = host.thread("bubble:b1").stream().filter(m -> m.kind() == Conversations.Kind.REPORT).map(Conversations.Message::author).toList();
        check(reports.size() == 3 && new HashSet<>(reports.subList(0, 2)).equals(Set.of("bubble:b2", "bubble:b3")) && reports.getLast().equals("lead"), "management gets UI and Core reports, then its own: " + reports);
    }

    static void meeting() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-meeting-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 1, false, "claude");
        FakeBackend backend = new FakeBackend(t -> switch (t.purpose()) {
            case DISCUSS -> "Hi team, " + t.agent().name() + " here with a proposal.";
            case DECIDE -> t.agent().id().equals("lead")
                    ? "Plan:\nTASK bubble:b2\nBuild the settings page.\nEND TASK\n**TASK Core team**\nExpose the provider list.\nEND TASK\nTASK agent:planner\nReview the config.\nEND TASK"
                    : "TASK agent:ui-dev\nImplement the panel.\nEND TASK";
            case WORK -> "Did: " + jobText(t.prompt());
            case REPORT -> "Report from " + t.agent().name();
            case CHAT, ROUTE, CONSULT -> "?";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Discuss, then build the settings page and wire providers.");
        check(runner.busy(), "busy as soon as the job is accepted");
        check(runner.awaitIdle(10_000), "run finished");
        check(!runner.busy(), "idle after the run");

        List<String> calls = List.copyOf(backend.calls);
        check(calls.subList(0, 3).equals(List.of("lead:DISCUSS", "planner:DISCUSS", "lead:DECIDE")) && calls.getLast().equals("lead:REPORT") && calls.size() == 8, "meeting, plan, jobs, report: " + calls);
        check(new HashSet<>(calls.subList(3, 7)).equals(Set.of("ui:DECIDE", "ui-dev:WORK", "core:WORK", "planner:WORK")), "the three jobs run (UI team plans without a meeting nobody asked for, and skips its report turn): " + calls);
        check(calls.indexOf("ui:DECIDE") < calls.indexOf("ui-dev:WORK"), "a bubble plans before its worker starts");

        Map<String, AgentBackend.Turn> byCall = new HashMap<>();
        for (var t : backend.turns) byCall.putIfAbsent(t.agent().id() + ":" + t.purpose(), t);
        check(!byCall.get("lead:DISCUSS").canEdit() && !byCall.get("lead:DECIDE").canEdit() && !byCall.get("lead:REPORT").canEdit(), "meeting turns are read-only");
        check(byCall.get("ui-dev:WORK").canEdit() && byCall.get("ui-dev:WORK").dir().equals(project), "workers edit in the run folder");
        check(byCall.get("planner:DISCUSS").prompt().contains("Hi team, Project lead here"), "later speakers see the meeting so far");
        check(byCall.get("lead:DISCUSS").prompt().contains("The meeting is just starting"), "first speaker opens");
        String decide = byCall.get("lead:DECIDE").prompt();
        check(decide.contains("bubble:b2") && decide.contains("bubble:b3") && decide.contains("agent:planner") && decide.contains("END TASK") && decide.contains("Jobs run at the same time"), "decision prompt lists targets and format");
        check(!decide.contains("reply with just the word MEETING"), "no meeting offer after a meeting");
        check(byCall.get("ui:DECIDE").prompt().contains("Build the settings page.") && byCall.get("ui:DECIDE").prompt().contains("from “Management”") && byCall.get("ui:DECIDE").prompt().contains("reply with just the word MEETING"), "child bubble sees its job, who sent it and that it may ask for a meeting");
        check(byCall.get("ui-dev:WORK").prompt().contains("Implement the panel.") && byCall.get("ui-dev:WORK").prompt().contains("Do not commit"), "worker prompt");
        check(RunnerPrompts.system(byCall.get("ui-dev:WORK").agent()).contains("Implements panels."), "role in the system text");
        check(byCall.get("lead:REPORT").prompt().contains("Did: Implement the panel.") && byCall.get("lead:REPORT").prompt().contains("Did: Review the config."), "report prompt sees results");

        var main = host.thread("bubble:b1");
        List<String> kinds = authorsKinds(main);
        check(kinds.subList(0, 5).equals(List.of("user/TEXT", "system/SYSTEM", "lead/TEXT", "planner/TEXT", "system/SYSTEM")) && kinds.subList(kinds.size() - 2, kinds.size()).equals(List.of("lead/REPORT", "system/SYSTEM"))
                && new HashSet<>(kinds.subList(5, 8)).equals(Set.of("bubble:b2/REPORT", "bubble:b3/REPORT", "planner/REPORT")) && kinds.size() == 10, "main thread: " + kinds);
        check(main.get(1).text().contains("Isolated runs are off"), "explains why the project folder is used");
        check(main.get(4).text().equals("Management assigned 3 jobs: UI team, Core team, Planner"), "assignment summary: " + main.get(4).text());
        check(main.stream().anyMatch(m -> m.author().equals("bubble:b2") && m.text().equals("Did: Implement the panel.")), "a one-job bubble reports its worker's summary as it is");
        check(main.stream().anyMatch(m -> m.author().equals("bubble:b3") && m.text().equals("Did: Expose the provider list.")), "single-agent bubble reports its work");
        check(main.getLast().text().startsWith("Run complete") && main.getLast().text().contains("project folder"), "final message: " + main.getLast().text());

        var ui = host.thread("bubble:b2");
        check(authorsKinds(ui).equals(List.of("bubble:b1/TASK", "system/SYSTEM", "ui-dev/REPORT")), "UI thread: " + authorsKinds(ui));
        check(ui.getFirst().text().equals("Build the settings page."), "job handed down verbatim");
        var core = host.thread("bubble:b3");
        check(authorsKinds(core).equals(List.of("bubble:b1/TASK", "core/REPORT")), "core thread: " + authorsKinds(core));

        check(host.running.getFirst().equals("true:Running") && host.running.getLast().equals("false:Complete"), "running status: " + host.running);
        for (String id : List.of("lead", "planner", "ui", "ui-dev", "core")) check("Done".equals(host.statuses.get(id)), id + " done: " + host.statuses);
        check(host.stateLog.contains("lead=Delegated") && host.stateLog.contains("planner=Waiting") && host.stateLog.contains("ui-dev=Working") && host.stateLog.contains("lead=Discussing"), "intermediate states: " + host.stateLog);
        check(!host.anyTyping(), "typing indicators cleared");
        check(host.activity.stream().anyMatch(a -> a.kind().equals("task") && a.detail().contains("to UI team")), "task activity");
        check(host.activity.stream().anyMatch(a -> a.kind().equals("report") && a.detail().startsWith("core:")), "report activity");
        check(host.output.toString().contains("── UI engineer · codex ──"), "live output section headers");
        check(host.runDir.equals(project) && !host.runIsolated, "run folder published");

        // No meeting unless asked; one job: no report turn.
        FakeHost quiet = new FakeHost();
        quiet.snapshot = team(project, 1, false, "claude");
        FakeBackend direct = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:planner\nCheck it.\nEND TASK" : "ok " + t.purpose());
        TeamRunner r2 = new TeamRunner(quiet, direct);
        r2.sendToBubble("b1", "Small fix");
        check(r2.awaitIdle(10_000), "quiet run finished");
        check(direct.calls.equals(List.of("lead:DECIDE", "planner:WORK")), "no meeting and no report turn: " + direct.calls);
        check(quiet.thread("bubble:b1").stream().anyMatch(m -> m.author().equals("planner") && m.kind() == Conversations.Kind.REPORT && m.text().equals("ok WORK")), "the worker's report is the answer");

        // The lead asks for a meeting: it happens, then the lead plans again.
        FakeHost asked = new FakeHost();
        asked.snapshot = team(project, 2, false, "claude");
        int[] plans = {0};
        FakeBackend meet = new FakeBackend(t -> switch (t.purpose()) {
            case DECIDE -> ++plans[0] == 1 ? "MEETING" : "TASK agent:lead\nDo it.\nEND TASK";
            case DISCUSS -> "Thoughts from " + t.agent().name();
            default -> "done";
        });
        TeamRunner r3 = new TeamRunner(asked, meet);
        r3.sendToBubble("b1", "Rework the storage layer");
        check(r3.awaitIdle(10_000), "asked meeting finished");
        check(meet.calls.equals(List.of("lead:DECIDE", "lead:DISCUSS", "planner:DISCUSS", "lead:DISCUSS", "planner:DISCUSS", "lead:DECIDE", "lead:WORK")), "MEETING runs the rounds, then a plan: " + meet.calls);

        // Rounds = 0: never a meeting, even when asked.
        FakeHost none = new FakeHost();
        none.snapshot = team(project, 0, false, "claude");
        FakeBackend never = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:planner\nCheck it.\nEND TASK" : "ok");
        TeamRunner r4 = new TeamRunner(none, never);
        r4.sendToBubble("b1", "Discuss the fix");
        check(r4.awaitIdle(10_000), "no-rounds run finished");
        check(never.calls.equals(List.of("lead:DECIDE", "planner:WORK")) && !never.turns.getFirst().prompt().contains("MEETING"), "no discussion with 0 rounds: " + never.calls);
    }

    static void handoff() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-handoff-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        FakeBackend backend = new FakeBackend(t -> {
            if (t.agent().id().equals("lead")) return "LIMIT";
            return switch (t.purpose()) {
                case DECIDE -> "TASK agent:planner\nDo the work.\nEND TASK\nTASK bubble:b3\nThe core part.\nEND TASK";
                case WORK -> "Worked";
                case REPORT -> "Reported by " + t.agent().name();
                default -> "x";
            };
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Do it");
        check(runner.awaitIdle(10_000), "handoff run finished");
        List<String> calls = List.copyOf(backend.calls);
        check(calls.subList(0, 2).equals(List.of("lead:DECIDE", "planner:DECIDE")) && new HashSet<>(calls.subList(2, 4)).equals(Set.of("planner:WORK", "core:WORK"))
                && calls.getLast().equals("planner:REPORT") && calls.size() == 5, "known-limited agents are skipped straight to the substitute: " + calls);
        var main = host.thread("bubble:b1");
        List<String> system = main.stream().filter(m -> m.kind() == Conversations.Kind.SYSTEM).map(Conversations.Message::text).toList();
        check(system.contains("Claude (Project lead) hit its usage limit — handing the turn to Codex (Planner)"), "handoff message: " + system);
        check(system.contains("Claude (Project lead) is out of quota — handing the turn to Codex (Planner)"), "second handoff message: " + system);
        check(main.stream().anyMatch(m -> m.author().equals("planner") && m.kind() == Conversations.Kind.REPORT && m.text().equals("Reported by Planner")), "substitute's report posted as itself");
        check(host.activity.stream().anyMatch(a -> a.kind().equals("handoff") && a.detail().startsWith("lead:")), "handoff activity");
        check("Failed".equals(host.statuses.get("lead")) && "Done".equals(host.statuses.get("planner")), "statuses: " + host.statuses);
        check(host.running.getLast().equals("false:Complete"), "handed-off run still completes: " + host.running);
    }

    static void noSubstitute() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-nosub-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        FakeBackend backend = new FakeBackend(t -> {
            if (t.agent().id().equals("core")) return "LIMIT";
            return switch (t.purpose()) {
                case DECIDE -> "TASK bubble:b3\nCore job.\nEND TASK\nTASK agent:planner\nPlanner job.\nEND TASK";
                default -> "ok";
            };
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Go");
        check(runner.awaitIdle(10_000), "run finished");
        List<String> calls = List.copyOf(backend.calls);
        check(calls.getFirst().equals("lead:DECIDE") && new HashSet<>(calls.subList(1, 3)).equals(Set.of("core:WORK", "planner:WORK")) && calls.getLast().equals("lead:REPORT"), "run continues after a failed bubble: " + calls);
        check(host.thread("bubble:b3").stream().anyMatch(m -> m.kind() == Conversations.Kind.SYSTEM && m.text().contains("no teammate could take over")), "explains the skipped turn");
        check("Failed".equals(host.statuses.get("core")), "core failed");
        check(host.thread("bubble:b1").stream().anyMatch(m -> m.author().equals("bubble:b3") && m.text().contains("could not complete")), "parent hears about the failure");
        check(host.running.getLast().equals("false:Run ended"), "run ended with failures: " + host.running);
    }

    static void retryAndFallback() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-retry-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        int[] decides = {0};
        FakeBackend backend = new FakeBackend(t -> switch (t.purpose()) {
            case DECIDE -> ++decides[0] == 1 ? "I'd give it to the planner." : "TASK Planner\nFix it.\nEND TASK";
            default -> "ok";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Fix");
        check(runner.awaitIdle(10_000), "retry run finished");
        check(backend.calls.equals(List.of("lead:DECIDE", "lead:DECIDE", "planner:WORK")), "one corrective retry: " + backend.calls);
        check(backend.turns.get(1).prompt().contains("no valid assignments") && backend.turns.get(1).prompt().contains("I'd give it to the planner."), "retry prompt quotes the bad reply");

        FakeHost host2 = new FakeHost();
        host2.snapshot = team(project, 0, false, "claude");
        FakeBackend lazy = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "Sounds good." : "done " + t.purpose());
        TeamRunner r2 = new TeamRunner(host2, lazy);
        r2.sendToBubble("b1", "Everything");
        check(r2.awaitIdle(10_000), "fallback run finished");
        check(lazy.calls.equals(List.of("lead:DECIDE", "lead:DECIDE", "lead:WORK")), "lead implements when nothing parses: " + lazy.calls);
        check(jobText(lazy.turns.get(2).prompt()).equals("Everything"), "fallback job is the whole request");
        check(host2.thread("bubble:b1").stream().anyMatch(m -> m.kind() == Conversations.Kind.SYSTEM && m.text().contains("implement the whole job directly")), "fallback explained");
    }

    static void directChat() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-chat-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 1, true, "claude");
        host.message("agent:ui", "user", "Earlier question", Conversations.Kind.TEXT);
        host.message("agent:ui", "ui", "Earlier answer", Conversations.Kind.TEXT);
        FakeBackend backend = new FakeBackend(t -> "Sure — changed src/Ui.java.");
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToAgent("ui", "Make the buttons rounder");
        check(runner.awaitIdle(10_000), "chat finished");
        check(backend.calls.equals(List.of("ui:CHAT")), "one chat turn");
        AgentBackend.Turn t = backend.turns.getFirst();
        check(t.canEdit() && t.dir().equals(project), "direct chats edit in the project folder even when runs are isolated");
        check(t.prompt().contains("User: Earlier question") && t.prompt().contains("UI lead: Earlier answer") && t.prompt().contains("Make the buttons rounder"), "transcript and message in the prompt");
        check(t.prompt().contains("UI engineer [agent:ui-dev]"), "teammates listed");
        var thread = host.thread("agent:ui");
        check(authorsKinds(thread).equals(List.of("user/TEXT", "ui/TEXT", "user/TEXT", "ui/TEXT")), "chat thread: " + authorsKinds(thread));
        check(host.running.equals(List.of("true:Running", "false:Complete")), "running: " + host.running);
        check(host.stateLog.contains("ui=Working") && !host.statuses.containsKey("ui"), "working then idle: " + host.stateLog);
        check(host.runDir == null, "direct chats don't change the team run folder");
    }

    static boolean waitUntil(java.util.function.BooleanSupplier condition, long millis) throws InterruptedException {
        long end = System.currentTimeMillis() + millis;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) return false;
            Thread.sleep(5);
        }
        return true;
    }

    /** Follow-ups while agents work: nothing is refused, a busy agent's messages wait and go out together, and stops hit only what they name. */
    static void stopAndBusy() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-stop-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        java.util.concurrent.atomic.AtomicInteger uiChats = new java.util.concurrent.atomic.AtomicInteger();
        FakeBackend backend = new FakeBackend(t -> {
            if (t.agent().id().equals("ui") && t.purpose() == AgentBackend.Purpose.CHAT)
                return uiChats.incrementAndGet() == 1 ? "BLOCK" : "Answered: " + t.prompt().substring(t.prompt().indexOf("New messages"));
            return "BLOCK";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToAgent("ui", "Long task");
        check(waitUntil(() -> backend.calls.contains("ui:CHAT"), 5000), "turn started");
        check(runner.busy() && runner.agentBusy("ui") && !runner.agentBusy("core"), "busy while working");
        check(host.typing.getOrDefault("agent:ui", Set.of()).contains("ui"), "typing indicator while working");

        runner.sendToBubble("b1", "Something else");
        check(waitUntil(() -> backend.calls.contains("lead:DECIDE"), 5000), "a second job starts next to the first");
        check(host.thread("bubble:b1").stream().noneMatch(m -> m.text().contains("in progress")), "nothing is refused");
        check(runner.jobs().size() == 2 && runner.jobs().stream().anyMatch(j -> j.key().equals("agent:ui") && j.working().equals(List.of("ui")) && !j.team())
                && runner.jobs().stream().anyMatch(j -> j.key().equals("bubble:b1") && j.team() && j.title().equals("Something else")), "both jobs listed: " + runner.jobs());
        check(host.running.getLast().equals("true:Running 2 jobs"), "status counts the jobs: " + host.running);

        runner.sendToAgent("ui", "Follow-up one");
        runner.sendToAgent("ui", "Follow-up two");
        check(waitUntil(() -> host.thread("agent:ui").stream().filter(m -> m.kind() == Conversations.Kind.SYSTEM).count() == 1, 2000), "one note that the messages wait");
        check(host.thread("agent:ui").stream().anyMatch(m -> m.text().equals("UI lead is busy with another job, so your message goes out as soon as it's free.")), "the waiting note: " + authorsKinds(host.thread("agent:ui")));
        Thread.sleep(150);
        check(Collections.frequency(backend.calls, "ui:CHAT") == 1, "no second turn for a busy agent: " + backend.calls);
        check(runner.jobs().stream().anyMatch(j -> j.queued().equals(List.of("ui"))), "the waiting turn is listed as queued: " + runner.jobs());

        runner.stopAgent("ui");
        check(waitUntil(() -> host.thread("agent:ui").stream().anyMatch(m -> m.author().equals("ui")), 5000), "the waiting messages get their turn once the agent is free: " + authorsKinds(host.thread("agent:ui")));
        check(host.thread("agent:ui").stream().anyMatch(m -> m.text().equals("Stopped UI lead's turn.")), "stopping the agent ends only its turn");
        String answered = host.thread("agent:ui").stream().filter(m -> m.author().equals("ui")).findFirst().orElseThrow().text();
        check(answered.contains("1. Follow-up one") && answered.contains("2. Follow-up two") && !answered.contains("Long task\n\n2."), "both follow-ups in one turn: " + answered);
        AgentBackend.Turn second = backend.turns.stream().filter(t -> t.agent().id().equals("ui")).toList().get(1);
        check(second.prompt().contains("User: Long task"), "the earlier message is history, not new: " + second.prompt());
        check(runner.busy() && backend.calls.contains("lead:DECIDE"), "the team job still runs");

        runner.stopChat("bubble:b1");
        check(!runner.busy(), "not busy right after the last job stops");
        check("Stopped".equals(host.statuses.get("lead")), "running agent marked Stopped: " + host.statuses);
        check(host.running.getLast().equals("false:Stopped"), "status Stopped: " + host.running);
        check(host.thread("bubble:b1").getLast().text().startsWith("Force stopped by you."), "stop message");
        check(runner.awaitIdle(5000), "workers exit after stop");
        check(backend.sawCancel, "the backend turn was cancelled");
        int messages = host.thread("bubble:b1").size();
        Thread.sleep(50);
        check(host.thread("bubble:b1").size() == messages && host.running.getLast().equals("false:Stopped") && "Stopped".equals(host.statuses.get("lead")), "nothing posted after stop");
        check(!host.anyTyping(), "typing cleared on stop");

        // Stop by id, and a new job afterwards.
        FakeBackend blocking = new FakeBackend(t -> "BLOCK");
        TeamRunner again = new TeamRunner(host, blocking);
        again.sendToAgent("core", "hello");
        check(waitUntil(() -> !blocking.calls.isEmpty(), 5000) && again.jobs().size() == 1, "job listed");
        check(!again.stopJob("nope") && again.stopJob(again.jobs().getFirst().id()) && again.awaitIdle(5000), "stop by id");
        FakeBackend next = new FakeBackend(t -> "fine");
        TeamRunner third = new TeamRunner(host, next);
        third.sendToAgent("core", "hello again");
        check(third.awaitIdle(5000) && next.calls.equals(List.of("core:CHAT")), "new job runs");
    }

    /** Independent jobs of a plan and separate requests run at once; the process cap and one-turn-per-agent hold. */
    static void concurrency() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-parallel-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        CountDownLatch both = new CountDownLatch(2);
        FakeBackend backend = new FakeBackend(t -> {
            if (t.purpose() == AgentBackend.Purpose.DECIDE) return "TASK agent:planner\nPart A.\nEND TASK\nTASK bubble:b3\nPart B.\nEND TASK";
            if (t.purpose() == AgentBackend.Purpose.WORK) {
                both.countDown();
                try { if (!both.await(5, TimeUnit.SECONDS)) return "alone"; } catch (InterruptedException e) { return "interrupted"; }
                return "together";
            }
            return "summary";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Two parts");
        check(runner.awaitIdle(10_000), "parallel run finished");
        check(backend.peak.get() >= 2 && host.thread("bubble:b1").stream().filter(m -> m.text().equals("together")).count() == 2, "both jobs ran at the same time: peak " + backend.peak.get());

        // Four chats at once, capped at two processes and one per provider: never more than that, and all get answered.
        FakeHost busy = new FakeHost();
        busy.snapshot = team(project, 0, false, "claude");
        FakeBackend slow = new FakeBackend(t -> { try { Thread.sleep(80); } catch (InterruptedException ignored) { } return "hi from " + t.agent().id(); });
        TeamRunner capped = new TeamRunner(busy, slow, 2, 1);
        for (String id : List.of("lead", "ui", "planner", "core")) capped.sendToAgent(id, "hello");
        check(capped.awaitIdle(10_000), "capped chats finished");
        check(slow.peak.get() <= 2 && capped.gate.peak() <= 2 && slow.calls.size() == 4, "at most two at once: " + slow.peak.get());
        Map<String, String> providers = Map.of("lead", "claude", "ui", "claude", "planner", "codex", "core", "codex");
        for (String id : providers.keySet()) check(busy.thread("agent:" + id).stream().anyMatch(m -> m.text().equals("hi from " + id)), id + " answered");

        // One agent never runs two turns at once, even for two jobs.
        FakeHost same = new FakeHost();
        same.snapshot = team(project, 0, false, "claude");
        FakeBackend one = new FakeBackend(t -> { try { Thread.sleep(60); } catch (InterruptedException ignored) { } return "ok"; });
        TeamRunner serial = new TeamRunner(same, one);
        serial.sendToAgent("core", "first");
        serial.sendToBubble("b3", "second");
        check(serial.awaitIdle(10_000) && one.peak.get() == 1 && one.calls.size() == 2, "the agent's turns wait for each other: " + one.calls + " peak " + one.peak.get());
    }

    /** AFTER: a job waits for the one it names and gets its result; the others don't wait. */
    static void dependencies() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-after-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        List<String> started = Collections.synchronizedList(new ArrayList<>());
        FakeBackend backend = new FakeBackend(t -> {
            if (t.purpose() == AgentBackend.Purpose.DECIDE) return "TASK bubble:b3\nMake the schema.\nEND TASK\nTASK agent:planner AFTER bubble:b3\nReview the schema.\nEND TASK";
            if (t.purpose() == AgentBackend.Purpose.WORK) {
                started.add(t.agent().id());
                if (t.agent().id().equals("core")) { try { Thread.sleep(150); } catch (InterruptedException ignored) { } return "Schema in db/schema.sql"; }
                return "Reviewed";
            }
            return "summary";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Schema and review");
        check(runner.awaitIdle(10_000), "ordered run finished");
        check(started.equals(List.of("core", "planner")), "the dependent job starts after: " + started);
        String review = backend.turns.stream().filter(t -> t.agent().id().equals("planner")).findFirst().orElseThrow().prompt();
        check(review.contains("Review the schema.") && review.contains("Results of the jobs this one waited for:") && review.contains("Schema in db/schema.sql"), "it gets the earlier result: " + review);
    }

    /** An agent's next turn in the same job continues the session its last one left; other jobs start fresh. */
    static void sessions() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-sessions-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        FakeBackend backend = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:lead\nDo it myself.\nEND TASK" : "done");
        backend.sessions = true;
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Small thing");
        check(runner.awaitIdle(10_000), "session run finished");
        check(backend.calls.equals(List.of("lead:DECIDE", "lead:WORK")), "a lead takes a small job itself with no report turn: " + backend.calls);
        check(backend.turns.get(0).resume() == null && "s-lead-1".equals(backend.turns.get(1).resume()), "the work turn continues the plan's session: " + backend.turns.get(1).resume());
        runner.sendToAgent("lead", "next");
        check(runner.awaitIdle(10_000) && backend.turns.get(2).resume() == null, "a new job starts fresh");
    }

    /** A backend like a live CLI: a turn it holds takes messages while it runs and can be interrupted, keeping its session. */
    static final class LiveFake implements AgentBackend {
        final List<Turn> turns = Collections.synchronizedList(new ArrayList<>());
        final Map<String, List<String>> inbox = new ConcurrentHashMap<>();
        final Map<String, java.util.concurrent.atomic.AtomicBoolean> interrupts = new ConcurrentHashMap<>(), releases = new ConcurrentHashMap<>();
        final Set<String> running = ConcurrentHashMap.newKeySet();
        final Function<Turn, String> script;

        LiveFake(Function<Turn, String> script) { this.script = script; }

        @Override public String run(Turn turn, Listener listener, Cancel cancel) throws Exception {
            String id = turn.agent().id();
            turns.add(turn);
            listener.session("live-" + id);
            String reply = script.apply(turn);
            if (!"HOLD".equals(reply)) return reply;
            var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
            var released = new java.util.concurrent.atomic.AtomicBoolean();
            interrupts.put(id, interrupted);
            releases.put(id, released);
            inbox.put(id, Collections.synchronizedList(new ArrayList<>()));
            running.add(id);
            try {
                while (!released.get()) {
                    if (cancel.cancelled()) throw new Stopped();
                    if (interrupted.get()) throw new Interrupted();
                    Thread.sleep(5);
                }
                return "Done, also: " + String.join(" + ", inbox.get(id));
            } finally {
                running.remove(id);
            }
        }

        @Override public boolean deliver(String agentId, String text) {
            if (!running.contains(agentId)) return false;
            inbox.get(agentId).add(text);
            return true;
        }

        @Override public boolean interrupt(String agentId) {
            var flag = interrupts.get(agentId);
            if (flag == null || !running.contains(agentId)) return false;
            flag.set(true);
            return true;
        }

        void release(String agentId) { releases.get(agentId).set(true); }
    }

    /**
     * Like a CLI in a terminal: a message sent while an agent works goes into its running turn; Stop interrupts, keeping the
     * session, and the next message continues it; interrupting a team job stops further steps; an agent's own interrupt
     * lets the job go on; a backend that can't interrupt in place is ended but still reported as an interruption.
     */
    static void interruptAndDeliver() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-interrupt-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        LiveFake backend = new LiveFake(t -> {
            String p = t.prompt();
            if (t.purpose() == AgentBackend.Purpose.DECIDE && p.contains("Build and review"))
                return "TASK agent:ui-dev\nBuild the panel.\nEND TASK\nTASK agent:ui AFTER agent:ui-dev\nReview the panel.\nEND TASK";
            if (t.purpose() == AgentBackend.Purpose.DECIDE && p.contains("Build and document"))
                return "TASK agent:ui-dev\nBuild the panel.\nEND TASK\nTASK agent:ui\nWrite the docs.\nEND TASK";
            if (t.purpose() == AgentBackend.Purpose.WORK && t.agent().id().equals("ui-dev")) return "HOLD";
            if (t.purpose() == AgentBackend.Purpose.CHAT && (p.contains("Long task") || p.contains("Refactor the panel"))) return "HOLD";
            return t.purpose() == AgentBackend.Purpose.REPORT ? "summary" : "ok";
        });
        TeamRunner runner = new TeamRunner(host, backend);

        // A message while the agent works goes into that turn.
        runner.sendToAgent("ui", "Long task");
        check(waitUntil(() -> backend.running.contains("ui"), 5000), "the chat turn is running");
        runner.sendToAgent("ui", "Also check the footer");
        check("running".equals(runner.lastDelivery("agent:ui")), "delivered into the running turn: " + runner.lastDelivery("agent:ui"));
        check(host.thread("agent:ui").stream().anyMatch(m -> m.author().equals("user") && m.text().equals("Also check the footer"))
                && host.thread("agent:ui").stream().anyMatch(m -> m.text().equals("Delivered to UI lead while it works.")), "posted and marked delivered: " + authorsKinds(host.thread("agent:ui")));
        check(runner.jobs().size() == 1 && backend.turns.size() == 1, "no second turn or job for it: " + runner.jobs());
        backend.release("ui");
        check(runner.awaitIdle(5000), "turn finished");
        check(host.thread("agent:ui").getLast().author().equals("ui") && host.thread("agent:ui").getLast().text().equals("Done, also: Also check the footer"), "the reply covers the delivered message: " + host.thread("agent:ui").getLast().text());

        // Interrupt keeps the session; the next message continues it and knows it was interrupted.
        runner.sendToAgent("ui", "Refactor the panel");
        check(waitUntil(() -> backend.running.contains("ui"), 5000), "second chat turn running");
        runner.interruptChat("agent:ui");
        check(runner.awaitIdle(5000), "an interrupted job winds down");
        check(host.thread("agent:ui").getLast().text().equals("Interrupted by you. Send a message to continue."), "the interrupt note: " + host.thread("agent:ui").getLast().text());
        check(host.thread("agent:ui").stream().noneMatch(m -> m.text().startsWith("Stopped")), "not reported as stopped");
        check(host.ends.contains("interrupted") && host.running.getLast().equals("false:Interrupted") && "Interrupted".equals(host.statuses.get("ui")), "turn and job end interrupted: " + host.ends + " " + host.running);
        runner.sendToAgent("ui", "Carry on but skip the tests");
        check(runner.awaitIdle(5000), "continued");
        AgentBackend.Turn continued = backend.turns.getLast();
        check("live-ui".equals(continued.resume()), "the next turn continues the chat's session: " + continued.resume());
        check(continued.prompt().startsWith(RunnerPrompts.INTERRUPTED) && continued.prompt().contains("Carry on but skip the tests") && !continued.prompt().contains("Recent conversation"),
                "a continuing prompt has only what's new: " + continued.prompt());
        check(continued.freshPrompt() != null && continued.freshPrompt().contains("Recent conversation") && continued.freshPrompt().contains(RunnerPrompts.INTERRUPTED),
                "and the full prompt for a fresh session: " + continued.freshPrompt());
        runner.sendToAgent("ui", "Thanks");
        check(runner.awaitIdle(5000) && "live-ui".equals(backend.turns.getLast().resume()) && !backend.turns.getLast().prompt().contains(RunnerPrompts.INTERRUPTED), "later turns carry on normally");

        // Force stop: the CLIs are ended outright, but the session was reported as the turn started, so the next message
        // continues the killed turn's conversation and tells the agent it was cut short.
        runner.sendToAgent("ui", "Refactor the panel");
        check(waitUntil(() -> backend.running.contains("ui"), 5000), "a turn to force stop");
        runner.stopChat("agent:ui");
        check(runner.awaitIdle(5000), "a force stopped job winds down");
        check(host.thread("agent:ui").getLast().text().startsWith("Force stopped by you."), "the force stop note: " + host.thread("agent:ui").getLast().text());
        runner.sendToAgent("ui", "Carry on from there");
        check(runner.awaitIdle(5000), "continued after a force stop");
        AgentBackend.Turn afterKill = backend.turns.getLast();
        check("live-ui".equals(afterKill.resume()), "the next turn continues the force stopped turn's session: " + afterKill.resume());
        check(afterKill.prompt().startsWith(RunnerPrompts.INTERRUPTED), "and is told it was cut short: " + afterKill.prompt());

        // Interrupting a team job: the running work ends, the job doesn't go on to later steps or a report.
        int before = backend.turns.size();
        runner.sendToBubble("b2", "Build and review");
        check(waitUntil(() -> backend.running.contains("ui-dev"), 5000), "the first job runs");
        runner.sendToAgent("ui-dev", "hey");
        check("queued".equals(runner.lastDelivery("agent:ui-dev")), "a message to its own chat waits: its turn works for the team: " + runner.lastDelivery("agent:ui-dev"));
        String teamJob = runner.jobs().stream().filter(Execution.JobInfo::team).findFirst().orElseThrow().id();
        check(runner.interruptJob(teamJob) && !runner.interruptJob("nope"), "interrupt by id");
        check(waitUntil(() -> host.thread("bubble:b2").getLast().text().equals("Interrupted by you. Send a message to continue."), 5000), "team chat says interrupted: " + authorsKinds(host.thread("bubble:b2")));
        check(runner.awaitIdle(5000), "idle after the waiting chat turn");
        List<String> after = backend.turns.subList(before, backend.turns.size()).stream().map(t -> t.agent().id() + ":" + t.purpose()).toList();
        check(!after.contains("ui:WORK") && !after.contains("ui:REPORT"), "no later step or report after the interrupt: " + after);
        check(after.contains("ui-dev:CHAT"), "the waiting chat message still got its turn: " + after);

        // Interrupting one agent: its turn ends, the job carries on. Stop in the member's own chat means exactly this: the chat
        // has no job of its own working there (chatBusy), but its agent is running a turn for the team (agentRunningIn), and the
        // composer stops only that turn.
        runner.sendToBubble("b2", "Build and document");
        check(waitUntil(() -> backend.running.contains("ui-dev"), 5000), "parallel jobs running");
        check(!runner.chatBusy("agent:ui-dev"), "the member's own chat has no job working in it");
        check("ui-dev".equals(runner.agentRunningIn("agent:ui-dev")), "but its agent is working for the team: " + runner.agentRunningIn("agent:ui-dev"));
        check(runner.agentRunningIn("bubble:b2") == null, "a bubble chat is never one agent's turn: " + runner.agentRunningIn("bubble:b2"));
        check(runner.agentRunningIn("agent:ui") == null, "and an idle member's chat shows no Stop: " + runner.agentRunningIn("agent:ui"));
        runner.interruptAgent(runner.agentRunningIn("agent:ui-dev"));
        check(runner.awaitIdle(5000), "the job finishes without that turn");
        check(host.thread("bubble:b2").stream().anyMatch(m -> m.text().equals("Interrupted UI engineer's turn.")), "the agent's interrupt note: " + authorsKinds(host.thread("bubble:b2")));
        check(backend.turns.stream().anyMatch(t -> t.agent().id().equals("ui") && t.purpose() == AgentBackend.Purpose.REPORT), "the rest of the job went on to its report");

        // A backend that can't interrupt in place is ended, and still reported as an interruption.
        FakeBackend blocking = new FakeBackend(t -> "BLOCK");
        FakeHost other = new FakeHost();
        other.snapshot = team(project, 0, false, "claude");
        TeamRunner plain = new TeamRunner(other, blocking);
        plain.sendToAgent("core", "hello");
        check(waitUntil(() -> !blocking.calls.isEmpty(), 5000), "blocking turn started");
        plain.interruptChat("agent:core");
        check(plain.awaitIdle(5000) && blocking.sawCancel, "the process was ended");
        check(other.thread("agent:core").getLast().text().equals("Interrupted by you. Send a message to continue."), "reported as interrupted: " + other.thread("agent:core").getLast().text());
    }

    /** A router as the main bubble's lead: one routing turn, then the user's message goes to the chosen agent or team as it is. */
    static void routing() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-route-");
        List<Team.Agent> agents = new ArrayList<>(team(project, 0, false, "claude").agents());
        agents.set(0, agents.getFirst().withRoutes(true));
        RunnerHost.Snapshot routed = new RunnerHost.Snapshot(agents, team(project, 0, false, "claude").bubbles(), "b1", project, project.resolve(".pointbridge"), false, 1);

        FakeHost host = new FakeHost();
        host.snapshot = routed;
        FakeBackend backend = new FakeBackend(t -> switch (t.purpose()) {
            case ROUTE -> "{\"difficulty\":\"small\",\"target\":\"UI engineer\",\"why\":\"a panel tweak\"}";
            case CHAT -> "Changed the panel.";
            default -> "?";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Round the panel corners");
        check(runner.awaitIdle(10_000), "routed run finished");
        check(backend.calls.equals(List.of("lead:ROUTE", "ui-dev:CHAT")), "one routing turn, then the chosen agent: " + backend.calls);
        AgentBackend.Turn route = backend.turns.getFirst();
        check(!route.canEdit() && route.prompt().contains("UI engineer [agent:ui-dev]") && route.prompt().contains("UI team [bubble:b2]") && !route.prompt().contains("[agent:lead]") && route.prompt().contains("\"difficulty\""), "the routing prompt lists everyone else: " + route.prompt());
        var main = host.thread("bubble:b1");
        // The work shows where the user asked: the agent's reply is posted in the main chat too.
        check(authorsKinds(main).equals(List.of("user/TEXT", "system/SYSTEM", "ui-dev/TEXT")) && main.get(1).text().equals("Sent to UI engineer (small: a panel tweak).")
                && main.getLast().text().equals("Changed the panel."), "the note and the reply in the main chat: " + authorsKinds(main));
        var chat = host.thread("agent:ui-dev");
        check(authorsKinds(chat).equals(List.of("user/TEXT", "ui-dev/TEXT")) && chat.getFirst().text().equals("Round the panel corners"), "the message goes to the agent as the user's: " + authorsKinds(chat));
        check(host.running.getLast().equals("false:Complete"), "status after the forwarded turn: " + host.running);

        // A follow-up in the same chat: the router is told who took the last request, so the same work goes back to them.
        runner.sendToBubble("b1", "Also round the buttons");
        check(runner.awaitIdle(10_000), "follow-up finished");
        AgentBackend.Turn followUp = backend.turns.get(2);
        check(followUp.purpose() == AgentBackend.Purpose.ROUTE && followUp.prompt().contains("The last request in this chat went to UI engineer."), "the router knows who took the last request: " + followUp.prompt());
        // After a restart the note in the chat says it.
        FakeHost later = new FakeHost();
        later.snapshot = routed;
        later.message("bubble:b1", "system", "Sent to “UI team” (large: a new screen).", Conversations.Kind.SYSTEM);
        FakeBackend again = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.ROUTE ? "{\"difficulty\":\"small\",\"target\":\"UI engineer\",\"why\":\"x\"}" : "ok");
        TeamRunner laterRunner = new TeamRunner(later, again);
        laterRunner.sendToBubble("b1", "Make it blue");
        check(laterRunner.awaitIdle(10_000) && again.turns.getFirst().prompt().contains("The last request in this chat went to the “UI team” team."), "read from the last note: " + again.turns.getFirst().prompt());

        // Large work goes to that team as a request; a bad answer retries once, then the main bubble plans.
        FakeHost big = new FakeHost();
        big.snapshot = routed;
        FakeBackend team = new FakeBackend(t -> switch (t.purpose()) {
            case ROUTE -> "{\"difficulty\":\"large\",\"target\":\"UI team\",\"why\":\"a new screen\"}";
            case DECIDE -> "TASK agent:ui-dev\nBuild it.\nEND TASK";
            default -> "built";
        });
        TeamRunner bigRunner = new TeamRunner(big, team);
        bigRunner.sendToBubble("b1", "A settings screen");
        check(bigRunner.awaitIdle(10_000), "large run finished");
        check(team.calls.equals(List.of("lead:ROUTE", "ui:DECIDE", "ui-dev:WORK")), "large work becomes the team's request: " + team.calls);
        check(big.thread("bubble:b2").getFirst().author().equals("user") && big.thread("bubble:b2").getFirst().text().equals("A settings screen"), "posted in the team's chat as the user's");
        var teamLast = big.thread("bubble:b2").getLast();
        check(big.thread("bubble:b1").stream().anyMatch(m -> m.author().equals(teamLast.author()) && m.text().equals(teamLast.text())), "the team's report shows in the main chat too: " + authorsKinds(big.thread("bubble:b1")));

        FakeHost confused = new FakeHost();
        confused.snapshot = routed;
        FakeBackend lost = new FakeBackend(t -> switch (t.purpose()) {
            case ROUTE -> "I think the UI people?";
            case DECIDE -> "TASK agent:planner\nHandle it.\nEND TASK";
            default -> "handled";
        });
        TeamRunner lostRunner = new TeamRunner(confused, lost);
        lostRunner.sendToBubble("b1", "Something");
        check(lostRunner.awaitIdle(10_000), "fallback run finished");
        check(lost.calls.equals(List.of("lead:ROUTE", "lead:ROUTE", "lead:DECIDE", "planner:WORK")), "retry once, then plan: " + lost.calls);
        check(lost.turns.get(1).prompt().contains("couldn't be used") && confused.thread("bubble:b1").stream().anyMatch(m -> m.text().startsWith("The routing answer couldn't be used")), "explained");

        // Without the flag nothing routes.
        FakeHost plain = new FakeHost();
        plain.snapshot = team(project, 0, false, "claude");
        FakeBackend normal = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:planner\nx\nEND TASK" : "ok");
        TeamRunner plainRunner = new TeamRunner(plain, normal);
        plainRunner.sendToBubble("b1", "Something");
        check(plainRunner.awaitIdle(10_000) && normal.calls.getFirst().equals("lead:DECIDE"), "no router by default");
    }

    static void worktrees() throws Exception {
        Path repo = Files.createTempDirectory("pointbridge-git-");
        if (TeamRunner.git(repo, "init", "-q").code() != 0) { System.out.println("(git unavailable: skipping worktree checks)"); return; }
        // Zero commits: no worktree possible.
        FakeHost empty = new FakeHost();
        empty.snapshot = team(repo, 0, true, "claude");
        TeamRunner r1 = new TeamRunner(empty, new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:lead\nx\nEND TASK" : "ok"));
        r1.sendToBubble("b1", "Go");
        check(r1.awaitIdle(10_000), "zero-commit run finished");
        check(empty.thread("bubble:b1").stream().anyMatch(m -> m.kind() == Conversations.Kind.SYSTEM && m.text().contains("Commit once to enable isolated runs")), "explains zero-commit repos");
        check(empty.runDir.equals(repo) && !empty.runIsolated, "falls back to the project folder");

        Files.writeString(repo.resolve("README.md"), "hi\n");
        TeamRunner.git(repo, "add", "README.md");
        check(TeamRunner.git(repo, "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-qm", "init").code() == 0, "test commit");
        FakeHost host = new FakeHost();
        host.snapshot = team(repo, 0, true, "claude");
        FakeBackend backend = new FakeBackend(t -> {
            if (t.purpose() == AgentBackend.Purpose.WORK) {
                try { Files.writeString(t.dir().resolve("NEW.txt"), "made by the worker\n"); } catch (IOException e) { throw new RuntimeException(e); }
                return "Created NEW.txt";
            }
            return t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:planner\nCreate NEW.txt\nEND TASK" : "ok";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Make a file");
        check(runner.awaitIdle(10_000), "worktree run finished");
        check(host.runIsolated && host.runDir.startsWith(repo.resolve(".pointbridge").resolve("runs")) && host.runDir.endsWith("worktree"), "worktree under .pointbridge/runs: " + host.runDir);
        check(Files.exists(host.runDir.resolve("NEW.txt")) && !Files.exists(repo.resolve("NEW.txt")), "worker edits land in the worktree only");
        check(backend.turns.stream().allMatch(t -> t.dir().equals(host.runDir)), "every team turn runs in the worktree");
        String branch = TeamRunner.git(host.runDir, "rev-parse", "--abbrev-ref", "HEAD").output().strip();
        check(branch.startsWith("pointbridge/"), "branch pointbridge/<runId>: " + branch);
        String last = host.thread("bubble:b1").getLast().text();
        check(last.contains("worktree") && last.contains("1 file changed") && last.contains("Live → Changes"), "final message points at the worktree: " + last);
    }

    // ── Asking for help ───────────────────────────────────────────────────

    interface Scripted { String run(AgentBackend.Turn turn, AgentBackend.Listener listener, AgentBackend.Cancel cancel) throws Exception; }

    /** A backend whose turns run a lambda (which may ask through the runner's desk, block, or throw). */
    static final class AskBackend implements AgentBackend {
        final List<Turn> turns = Collections.synchronizedList(new ArrayList<>());
        volatile Scripted script;
        AskBackend(Scripted script) { this.script = script; }
        @Override public String run(Turn turn, Listener listener, Cancel cancel) throws Exception {
            cancel.check();
            turns.add(turn);
            listener.session("s-" + turn.agent().id() + "-" + turns.size());
            return script.run(turn, listener, cancel);
        }
    }

    /** Lead (main) over Ui and Backend (hierarchy only) and Render (Hierarchy + communication); Ui and Backend talk. */
    static RunnerHost.Snapshot askTeam(Path project, List<List<String>> peers, boolean renderTalks) {
        List<Team.Agent> agents = List.of(
                new Team.Agent("lead", "Project lead", "claude", "", "Plans.", ""),
                new Team.Agent("ui", "UI lead", "claude", "", "Owns the interface.", "lead"),
                new Team.Agent("ui-dev", "UI dev", "codex", "", "Panels.", "ui"),
                new Team.Agent("be", "Backend lead", "claude", "", "Owns the server API.", "lead"),
                new Team.Agent("be2", "Backend dev", "codex", "", "Endpoints.", "be"),
                new Team.Agent("re", "Render lead", "claude", "", "Shaders.", "lead"));
        List<RunnerHost.Bubble> bubbles = List.of(
                new RunnerHost.Bubble("b1", "Lead", List.of("lead"), List.of(), List.of()),
                new RunnerHost.Bubble("b2", "Ui", List.of("ui", "ui-dev"), List.of("b1"), List.of()),
                new RunnerHost.Bubble("b3", "Backend", List.of("be", "be2"), List.of("b1"), List.of()),
                new RunnerHost.Bubble("b4", "Render", List.of("re"), List.of("b1"), renderTalks ? List.of("b1") : List.of()));
        return new RunnerHost.Snapshot(agents, bubbles, "b1", project, project.resolve(".pointbridge"), false, 0, peers);
    }

    static HelpDesk.Reply asks(TeamRunner runner, String agent, String to, String question) {
        return runner.helpDesk.handle(agent, new HelpDesk.Request("ask", to, question, null, 0));
    }

    static void helpDesk() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-ask-");
        Path rootBefore = HelpDesk.root();
        HelpDesk.root(project.resolve("channel"));
        List<List<String>> talk = List.of(List.of("b2", "b3"));
        long pendingBefore = HelpDesk.pendingMillis;

        // 1. Who may ask whom, and what a refusal says.
        FakeHost host = new FakeHost();
        host.snapshot = askTeam(project, talk, true);
        Map<String, List<HelpDesk.Reply>> replies = new ConcurrentHashMap<>();
        AtomicReference<TeamRunner> ref = new AtomicReference<>();
        AskBackend backend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "Answer about: " + t.prompt().substring(t.prompt().indexOf(" asks you:\n") + 11, t.prompt().indexOf("\n\nRules:"));
            String p = t.prompt();
            if (p.contains("ASKS ")) {
                String[] lines = p.substring(p.indexOf("ASKS ") + 5).split("\n")[0].split(";");
                List<HelpDesk.Reply> got = new ArrayList<>();
                for (String line : lines) {
                    String[] parts = line.split("=", 2);
                    got.add(parts[0].equals("--list") ? ref.get().helpDesk.handle(t.agent().id(), new HelpDesk.Request("list", null, null, null, 0)) : asks(ref.get(), t.agent().id(), parts[0], parts[1]));
                }
                replies.put(t.agent().id() + ":" + p.substring(p.indexOf("ASKS ") + 5).split("\n")[0], got);
            }
            return "done";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        ref.set(runner);
        check(asks(runner, "ui", "Backend lead", "q").text().equals("You aren't in a Pointbridge work or chat turn right now, so you can't ask anyone."), "no turn, no asking");
        runner.sendToAgent("ui", "ASKS Backend lead=Which endpoint lists chunks?;Project lead=hi;UI dev=hi;Render lead=hi;Backend=Who owns auth?;agent:be2=Is it paged?;UI lead=hi;Nobody=hi;--list=");
        check(runner.awaitIdle(10_000), "ui's asks finished");
        List<HelpDesk.Reply> got = replies.values().iterator().next();
        check(got.get(0).code() == 0 && got.get(0).text().matches("Answer from Backend lead \\(Backend\\) to #\\d+, after \\d+s:\nAnswer about: Which endpoint lists chunks\\?"), "Communication lets Ui ask Backend: " + got.get(0));
        check(got.get(1).equals(new HelpDesk.Reply(2, "Project lead (in “Lead”) isn't connected to “Ui” for communication. You can ask: Backend lead, Backend dev.")), "Hierarchy alone allows none: " + got.get(1));
        check(got.get(2).code() == 2 && got.get(2).text().startsWith("UI dev (in “Ui”) isn't connected"), "not within the same bubble: " + got.get(2));
        check(got.get(3).code() == 2 && got.get(3).text().startsWith("Render lead (in “Render”) isn't connected"), "not transitive: " + got.get(3));
        check(got.get(4).code() == 0 && got.get(4).text().startsWith("Answer from Backend lead (Backend)"), "a bubble's name asks its lead: " + got.get(4));
        check(got.get(5).code() == 0 && got.get(5).text().startsWith("Answer from Backend dev (Backend)"), "agent:id: " + got.get(5));
        check(got.get(6).equals(new HelpDesk.Reply(2, "That's you.")), "yourself: " + got.get(6));
        check(got.get(7).equals(new HelpDesk.Reply(2, "Nobody called “Nobody” can be asked. You can ask: Backend lead, Backend dev.")), "unknown: " + got.get(7));
        check(got.get(8).code() == 0 && got.get(8).text().startsWith("You can ask (connected bubbles):\n- Backend lead [agent:be] — in “Backend” · Claude Code · Owns the server API. · free\n- Backend dev [agent:be2]")
                && got.get(8).text().endsWith("Ask with: " + HelpDesk.scriptPath("ui") + " <name> \"<question>\""), "the list: " + got.get(8).text());
        List<String> helperChat = host.thread("agent:be").stream().filter(m -> m.kind() == Conversations.Kind.SYSTEM).map(Conversations.Message::text).toList();
        check(helperChat.size() == 2 && helperChat.getFirst().matches("Answered UI lead's question #\\d+ \\(\\d+s\\): “Which endpoint lists chunks\\?”"), "the consult ends under a note in the helper's chat: " + helperChat);
        AgentBackend.Turn consult = backend.turns.stream().filter(t -> t.purpose() == AgentBackend.Purpose.CONSULT).findFirst().orElseThrow();
        check(!consult.canEdit() && consult.resume() == null && consult.dir().equals(project) && consult.prompt().contains("UI lead (Claude Code, in “Ui”, Owns the interface.) is working on:")
                && consult.prompt().contains("- At most 200 words."), "8. the consult turn: " + consult.prompt());
        check(host.activity.stream().anyMatch(a -> a.kind().equals("ask") && a.detail().startsWith("ui: Asked Backend lead: Which endpoint"))
                && host.activity.stream().anyMatch(a -> a.kind().equals("ask") && a.detail().matches("ui: Backend lead answered #\\d+")), "Live rows for the asker");
        // Both ways, and Hierarchy + communication both ways.
        runner.sendToAgent("be", "ASKS UI lead=What does the panel need?");
        runner.sendToAgent("lead", "ASKS Render=Shader budget?");
        runner.sendToAgent("re", "ASKS Project lead=Deadline?");
        check(runner.awaitIdle(10_000), "the other asks finished");
        check(replies.get("be:UI lead=What does the panel need?").getFirst().code() == 0 && replies.get("lead:Render=Shader budget?").getFirst().code() == 0
                && replies.get("re:Project lead=Deadline?").getFirst().code() == 0, "Backend asks Ui; Lead and Render ask each other: " + replies);

        // Ambiguous names.
        FakeHost twins = new FakeHost();
        List<Team.Agent> twinAgents = new ArrayList<>(askTeam(project, talk, true).agents());
        twinAgents.set(4, new Team.Agent("be2", "Twin", "codex", "", "x", "be"));
        twinAgents.add(new Team.Agent("be3", "twin", "claude", "", "y", "be"));
        List<RunnerHost.Bubble> twinBubbles = new ArrayList<>(askTeam(project, talk, true).bubbles());
        twinBubbles.set(2, new RunnerHost.Bubble("b3", "Backend", List.of("be", "be2", "be3"), List.of("b1"), List.of()));
        twins.snapshot = new RunnerHost.Snapshot(twinAgents, twinBubbles, "b1", project, project.resolve(".pointbridge"), false, 0, talk);
        replies.clear();
        TeamRunner twinRunner = new TeamRunner(twins, backend);
        ref.set(twinRunner);
        twinRunner.sendToAgent("ui", "ASKS Twin=which?");
        check(twinRunner.awaitIdle(10_000), "twin ask finished");
        check(replies.values().iterator().next().getFirst().equals(new HelpDesk.Reply(2, "Several teammates are called “Twin”: Twin [agent:be2], twin [agent:be3]. Ask by id.")), "ambiguous: " + replies);

        // 2. The consult never takes the helper's agent: Backend lead works for 2 s while it answers.
        FakeHost busy = new FakeHost();
        busy.snapshot = askTeam(project, talk, true);
        CountDownLatch working = new CountDownLatch(1);
        long[] answeredAt = {0}, workEnded = {0};
        AskBackend busyBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "consulted";
            if (t.agent().id().equals("be")) { working.countDown(); Thread.sleep(2000); workEnded[0] = System.currentTimeMillis(); return "worked"; }
            working.await(5, TimeUnit.SECONDS);
            HelpDesk.Reply r = asks(ref.get(), t.agent().id(), "Backend lead", "Quick one?");
            answeredAt[0] = System.currentTimeMillis();
            return r.code() == 0 ? "got it" : "no: " + r.text();
        });
        TeamRunner busyRunner = new TeamRunner(busy, busyBackend);
        ref.set(busyRunner);
        busyRunner.sendToAgent("be", "Long work");
        busyRunner.sendToAgent("ui", "Ask while it works");
        check(busyRunner.awaitIdle(10_000), "busy helper finished");
        check(answeredAt[0] > 0 && answeredAt[0] < workEnded[0] && busy.thread("agent:ui").getLast().text().equals("got it"), "the answer came while the helper worked: " + busy.thread("agent:ui").getLast().text());

        // 3. Three Claude askers blocked on a fourth Claude agent: lending their slots gets all three answered, within the caps.
        FakeHost crowd = new FakeHost();
        List<Team.Agent> crowdAgents = List.of(new Team.Agent("a1", "Asker 1", "claude", "", "", ""), new Team.Agent("a2", "Asker 2", "claude", "", "", "a1"),
                new Team.Agent("a3", "Asker 3", "claude", "", "", "a1"), new Team.Agent("h", "Helper", "claude", "", "", "a1"));
        crowd.snapshot = new RunnerHost.Snapshot(crowdAgents, List.of(new RunnerHost.Bubble("c1", "Askers", List.of("a1", "a2", "a3"), List.of(), List.of()),
                new RunnerHost.Bubble("c2", "Helpers", List.of("h"), List.of("c1"), List.of("c1"))), "c1", project, project.resolve(".pointbridge"), false, 0, List.of());
        CountDownLatch allIn = new CountDownLatch(3);
        AskBackend crowdBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) { Thread.sleep(100); return "helped"; }
            allIn.countDown();
            allIn.await(5, TimeUnit.SECONDS);
            HelpDesk.Reply r = asks(ref.get(), t.agent().id(), "Helper", "Help " + t.agent().id());
            return r.code() == 0 ? "answered" : "no: " + r.text();
        });
        TeamRunner crowdRunner = new TeamRunner(crowd, crowdBackend, 4, 3);
        ref.set(crowdRunner);
        for (String a : List.of("a1", "a2", "a3")) crowdRunner.sendToAgent(a, "Go");
        check(crowdRunner.awaitIdle(15_000), "crowd finished");
        for (String a : List.of("a1", "a2", "a3")) check(crowd.thread("agent:" + a).getLast().text().equals("answered"), a + " answered: " + crowd.thread("agent:" + a).getLast().text());
        check(crowdRunner.gate.peak() <= 4 && crowdBackend.turns.stream().filter(t -> t.purpose() == AgentBackend.Purpose.CONSULT).count() == 3, "within the caps: peak " + crowdRunner.gate.peak());

        // 4. A asks B while B asks A.
        FakeHost cycle = new FakeHost();
        cycle.snapshot = askTeam(project, talk, true);
        CountDownLatch both = new CountDownLatch(2);
        AskBackend cycleBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "sure";
            both.countDown();
            both.await(5, TimeUnit.SECONDS);
            return asks(ref.get(), t.agent().id(), t.agent().id().equals("ui") ? "Backend lead" : "UI lead", "Cycle?").code() == 0 ? "answered" : "refused";
        });
        TeamRunner cycleRunner = new TeamRunner(cycle, cycleBackend);
        ref.set(cycleRunner);
        cycleRunner.sendToAgent("ui", "Cycle");
        cycleRunner.sendToAgent("be", "Cycle");
        check(cycleRunner.awaitIdle(15_000), "cycle finished");
        check(cycle.thread("agent:ui").stream().anyMatch(m -> m.author().equals("ui") && m.text().equals("answered")) && cycle.thread("agent:be").stream().anyMatch(m -> m.author().equals("be") && m.text().equals("answered")), "both answered: " + cycle.thread("agent:ui").stream().map(Conversations.Message::text).toList() + " " + cycle.thread("agent:be").stream().map(Conversations.Message::text).toList());

        // 5, 6. Stops: the asker's job stops its consult; stopping the helper tells the asker.
        FakeHost stops = new FakeHost();
        stops.snapshot = askTeam(project, talk, true);
        List<HelpDesk.Reply> stopReplies = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch consulting = new CountDownLatch(1);
        AskBackend stopBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) {
                consulting.countDown();
                for (int i = 0; i < 500 && !c.cancelled(); i++) Thread.sleep(10);
                throw new AgentBackend.Stopped();
            }
            stopReplies.add(asks(ref.get(), t.agent().id(), "Backend lead", "Slow one " + stopReplies.size()));
            return "after";
        });
        TeamRunner stopRunner = new TeamRunner(stops, stopBackend);
        ref.set(stopRunner);
        stopRunner.sendToAgent("ui", "Ask slowly");
        check(consulting.await(5, TimeUnit.SECONDS), "the consult runs");
        check(stopRunner.asks().size() == 1 && stopRunner.asks().getFirst().state().equals("answering") && stopRunner.agentBusy("be"), "an open question, and its helper counts as busy: " + stopRunner.asks());
        stopRunner.stopChat("agent:ui");
        check(stopRunner.awaitIdle(5000), "stopped job wound down");
        check(waitUntil(() -> stops.thread("agent:be").stream().anyMatch(m -> m.text().matches("Stopped answering UI lead's question #\\d+")), 3000), "5. the helper's chat says it stopped: " + authorsKinds(stops.thread("agent:be")));
        check(stops.ends.contains("stopped") && stopRunner.asks().isEmpty(), "the consult process ends stopped: " + stops.ends);
        CountDownLatch second = new CountDownLatch(1);
        stopBackend.script = (t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) { second.countDown(); for (int i = 0; i < 500 && !c.cancelled(); i++) Thread.sleep(10); throw new AgentBackend.Stopped(); }
            stopReplies.clear();
            stopReplies.add(asks(ref.get(), t.agent().id(), "Backend lead", "Stop me"));
            return "after";
        };
        stopRunner.sendToAgent("ui", "Ask again");
        check(second.await(5, TimeUnit.SECONDS), "second consult runs");
        stopRunner.stopAgent("be");
        check(stopRunner.awaitIdle(5000) && stopReplies.size() == 1 && stopReplies.getFirst().code() == 2 && stopReplies.getFirst().text().matches("#\\d+ was stopped by you\\."), "6. stopping the helper tells the asker: " + stopReplies);

        // 7. Limits and duplicates.
        FakeHost limits = new FakeHost();
        limits.snapshot = askTeam(project, talk, true);
        List<HelpDesk.Reply> limitReplies = Collections.synchronizedList(new ArrayList<>());
        AskBackend limitBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "fine";
            for (int i = 0; i < 6; i++) limitReplies.add(asks(ref.get(), "ui", "Backend lead", "Question " + i));
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "Question 7"));
            return "x";
        });
        TeamRunner limitRunner = new TeamRunner(limits, limitBackend);
        ref.set(limitRunner);
        limitRunner.sendToAgent("ui", "Many");
        check(limitRunner.awaitIdle(10_000), "many asks finished");
        check(limitReplies.subList(0, 6).stream().allMatch(r -> r.code() == 0) && limitReplies.get(6).equals(new HelpDesk.Reply(2, "You've asked 6 questions in this turn, the limit. Carry on with what you have.")), "7th in a turn: " + limitReplies.get(6));
        limitReplies.clear();
        limitBackend.script = (t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "fine";
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "  REPEAT   me "));
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "repeat me"));
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "x".repeat(4001)));
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "   "));
            return "x";
        };
        limitRunner.sendToAgent("ui", "Dupes");
        check(limitRunner.awaitIdle(10_000), "dupes finished");
        check(limitReplies.get(1).code() == 0 && limitReplies.get(1).text().equals("(asked before) " + limitReplies.get(0).text()), "a duplicate gets the cached answer: " + limitReplies.get(1));
        check(limitReplies.get(2).equals(new HelpDesk.Reply(2, "The question is too long (4001 characters, max 4000). Shorten it or name the files to read.")) && limitReplies.get(3).equals(new HelpDesk.Reply(2, "The question is empty.")), "long and empty questions");
        int perJob = HelpDesk.PER_JOB;
        HelpDesk.PER_JOB = 2;
        limitReplies.clear();
        limitBackend.script = (t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "fine";
            for (int i = 0; i < 3; i++) limitReplies.add(asks(ref.get(), t.agent().id(), t.agent().id().equals("ui") ? "Backend lead" : "UI lead", "Job question " + i + " from " + t.agent().id()));
            return "x";
        };
        limitRunner.sendToBubble("b2", "Team job");
        check(limitRunner.awaitIdle(10_000), "job limit finished");
        HelpDesk.PER_JOB = perJob;
        check(limitReplies.stream().anyMatch(r -> r.equals(new HelpDesk.Reply(2, "This job has used its 2 questions. Carry on with what you have."))), "per job: " + limitReplies);
        // Two waiting at once, then a third: refused; --wait picks one up.
        HelpDesk.pendingMillis = 300;
        limitReplies.clear();
        CountDownLatch slowGo = new CountDownLatch(1);
        limitBackend.script = (t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) { slowGo.await(5, TimeUnit.SECONDS); return "slow answer to " + t.prompt().substring(t.prompt().indexOf(" asks you:\n") + 11, t.prompt().indexOf("\n\nRules:")); }
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "Slow A"));
            limitReplies.add(asks(ref.get(), "ui", "Backend dev", "Slow B"));
            limitReplies.add(asks(ref.get(), "ui", "Backend lead", "Slow C"));
            slowGo.countDown();
            String number = limitReplies.getFirst().text().replaceFirst("^#(\\d+) .*", "$1");
            limitReplies.add(ref.get().helpDesk.handle("ui", new HelpDesk.Request("wait", null, null, Integer.parseInt(number), 0)));
            limitReplies.add(ref.get().helpDesk.handle("ui", new HelpDesk.Request("wait", null, null, 99999, 0)));
            return "x";
        };
        limitRunner.sendToAgent("ui", "Slow");
        check(limitRunner.awaitIdle(10_000), "slow asks finished");
        HelpDesk.pendingMillis = pendingBefore;
        check(limitReplies.get(0).code() == 3 && limitReplies.get(0).text().matches("#\\d+ is still with Backend lead \\(answering for \\d+s\\)\\. Run: .*/ui-[0-9a-f]+/ask --wait \\d+ to keep waiting, or carry on and check later\\."), "10. pending: " + limitReplies.get(0));
        check(limitReplies.get(1).code() == 3 && limitReplies.get(2).code() == 2 && limitReplies.get(2).text().matches("You already have 2 questions waiting \\(#\\d+, #\\d+\\)\\. Wait for one with: .*/ui-[0-9a-f]+/ask --wait \\d+"), "a third while two wait: " + limitReplies.get(2));
        check(limitReplies.get(3).code() == 0 && limitReplies.get(3).text().contains("slow answer to Slow A"), "--wait gets the answer: " + limitReplies.get(3));
        check(limitReplies.get(4).text().equals("There's no question #99999 waiting for you."), "unknown --wait");

        // 8. A consult's session never becomes the helper's.
        FakeHost sessions = new FakeHost();
        sessions.snapshot = askTeam(project, talk, true);
        // Chat sessions now persist in the workspace, so this phase starts from a clean one (a restart resuming them is
        // what the sessions file is for, and RunnerTests.processPlumbing covers the file itself).
        Files.deleteIfExists(sessions.snapshot.storage().resolve("chats").resolve("sessions.properties"));
        AskBackend sessionBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "consulted";
            if (t.agent().id().equals("ui")) return asks(ref.get(), "ui", "Backend lead", "Sessions?").code() == 0 ? "ok" : "no";
            return "chat";
        });
        TeamRunner sessionRunner = new TeamRunner(sessions, sessionBackend);
        ref.set(sessionRunner);
        sessionRunner.sendToAgent("be", "First");
        check(sessionRunner.awaitIdle(5000), "be's first chat");
        sessionRunner.sendToAgent("ui", "Ask be");
        check(sessionRunner.awaitIdle(5000), "ui asked");
        sessionRunner.sendToAgent("be", "Second");
        check(sessionRunner.awaitIdle(5000), "be's second chat");
        List<AgentBackend.Turn> beChats = sessionBackend.turns.stream().filter(t -> t.agent().id().equals("be") && t.purpose() == AgentBackend.Purpose.CHAT).toList();
        check(beChats.size() == 2 && "s-be-1".equals(beChats.get(1).resume()), "the consult's session didn't replace the chat's: " + beChats.get(1).resume());
        // 12. Prompts: the ask block and rule clause with partners; a continuing chat hears when that changes.
        String firstPrompt = beChats.get(0).prompt();
        check(firstPrompt.contains("You can ask teammates in connected bubbles for help while you work.") && firstPrompt.contains("- UI lead [agent:ui] — lead of “Ui” · Claude Code · Owns the interface.")
                && firstPrompt.contains("Ask: " + HelpDesk.scriptPath("be") + " 'UI lead' \"<one specific question, naming the files involved>\"")
                && firstPrompt.contains("- Do not commit or start other agents; asking the teammates listed above is fine."), "the chat's ask block: " + firstPrompt);
        check(!beChats.get(1).prompt().contains("You can ask teammates") && !beChats.get(1).prompt().contains("no longer ask"), "unchanged partners: nothing added to a continuing chat: " + beChats.get(1).prompt());
        check(Files.isExecutable(HelpDesk.scriptPath("be")), "the ask script was written");
        sessions.snapshot = askTeam(project, List.of(), true);
        sessionRunner.sendToAgent("be", "Third");
        check(sessionRunner.awaitIdle(5000), "be's third chat");
        String third = sessionBackend.turns.getLast().prompt();
        check(third.contains("You can no longer ask other bubbles for help.") && third.contains(RunnerPrompts.USER_ASK), "a lost connection is said, and the user is still askable: " + third);
        check(sessionBackend.turns.getLast().freshPrompt() != null && !sessionBackend.turns.getLast().freshPrompt().contains("You can ask teammates"), "and the fresh prompt has no block");
        String work = RunnerPrompts.work(new RunnerPrompts.Context(askTeam(project, talk, true), project, false, "x"), askTeam(project, talk, true).bubble("b2"), askTeam(project, talk, true).agent("ui"), "x", "the user",
                RunnerPrompts.askBlock(askTeam(project, talk, true), askTeam(project, talk, true).agent("ui"), HelpDesk.scriptPath("ui")));
        check(work.contains("- Stay within your job; keep changes focused. Do not commit, create branches or start other agents; asking the teammates listed above is fine.")
                && work.indexOf("You can ask teammates") < work.indexOf("Your job, from"), "work prompt: " + work);
        String codexBlock = RunnerPrompts.askBlock(askTeam(project, talk, true), askTeam(project, talk, true).agent("be2"), HelpDesk.scriptPath("be2"));
        check(codexBlock.contains("Allow the command up to 2 minutes (for example timeout_ms 120000).")
                && codexBlock.endsWith("Allow this command up to 25 minutes (for example timeout_ms 1500000).")
                && RunnerPrompts.askBlock(askTeam(project, talk, true), askTeam(project, talk, true).agent("lead"), HelpDesk.scriptPath("lead")).contains("Render lead"),
                "Codex gets a timeout hint for both kinds of question: " + codexBlock);
        // No teammates to ask, but the user is always askable: no connection is needed for that.
        String alone = RunnerPrompts.askBlock(askTeam(project, List.of(), false), askTeam(project, List.of(), false).agent("ui"), HelpDesk.scriptPath("ui"));
        check(!alone.contains("You can ask teammates") && alone.startsWith(RunnerPrompts.USER_ASK), "no partners: only the user can be asked: " + alone);
        check(RunnerPrompts.askBlock(askTeam(project, List.of(), false), askTeam(project, List.of(), false).agent("ui"), null).isEmpty(), "no script, no block");

        // 9. Out of quota: a teammate in the helper's bubble answers for it.
        FakeHost quota = new FakeHost();
        quota.snapshot = askTeam(project, talk, true);
        List<HelpDesk.Reply> quotaReplies = Collections.synchronizedList(new ArrayList<>());
        AskBackend quotaBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) {
                if (t.agent().id().equals("be")) throw new AgentBackend.LimitReached("usage limit reached");
                return "covered by " + t.agent().name();
            }
            quotaReplies.add(asks(ref.get(), "ui", "Backend lead", "Anyone?"));
            quotaReplies.add(asks(ref.get(), "ui", "Backend lead", "Again?"));
            return "x";
        });
        TeamRunner quotaRunner = new TeamRunner(quota, quotaBackend);
        ref.set(quotaRunner);
        quotaRunner.sendToAgent("ui", "Quota");
        check(quotaRunner.awaitIdle(10_000), "quota asks finished");
        check(quotaReplies.get(0).code() == 0 && quotaReplies.get(0).text().matches("Answer from Backend dev \\(Backend\\), answering for Backend lead, who is out of quota, to #\\d+, after \\d+s:\ncovered by Backend dev"), "9. hand-off: " + quotaReplies.get(0));
        check(quotaReplies.get(1).text().contains("answering for Backend lead"), "a known-limited helper goes straight to its teammate: " + quotaReplies.get(1));
        check(quota.ends.contains("handedOff"), "the limited consult ends handed off: " + quota.ends);

        // 11. Removing the connection mid-question: that one is answered, the next is refused.
        FakeHost removed = new FakeHost();
        removed.snapshot = askTeam(project, talk, true);
        List<HelpDesk.Reply> removedReplies = Collections.synchronizedList(new ArrayList<>());
        AskBackend removedBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) { removed.snapshot = askTeam(project, List.of(), true); return "still answered"; }
            removedReplies.add(asks(ref.get(), "ui", "Backend lead", "Before"));
            removedReplies.add(asks(ref.get(), "ui", "Backend lead", "After"));
            return "x";
        });
        TeamRunner removedRunner = new TeamRunner(removed, removedBackend);
        ref.set(removedRunner);
        removedRunner.sendToAgent("ui", "Remove");
        check(removedRunner.awaitIdle(10_000), "removal finished");
        check(removedReplies.get(0).code() == 0 && removedReplies.get(1).equals(new HelpDesk.Reply(2, "“Ui” has no communication connections, so there's nobody to ask.")), "11. live permissions: " + removedReplies);

        // 14. The run summary counts answered questions.
        FakeHost summary = new FakeHost();
        summary.snapshot = askTeam(project, talk, true);
        AskBackend summaryBackend = new AskBackend((t, l, c) -> {
            if (t.purpose() == AgentBackend.Purpose.CONSULT) return "yes";
            if (t.purpose() == AgentBackend.Purpose.DECIDE) return "TASK agent:ui-dev\nDo it.\nEND TASK";
            if (t.agent().id().equals("ui-dev")) return asks(ref.get(), "ui-dev", "Backend dev", "OK?").code() == 0 ? "did it" : "no";
            return "x";
        });
        TeamRunner summaryRunner = new TeamRunner(summary, summaryBackend);
        ref.set(summaryRunner);
        summaryRunner.sendToBubble("b2", "Team work");
        check(summaryRunner.awaitIdle(10_000), "summary run finished");
        String last = summary.thread("bubble:b2").getLast().text();
        check(last.matches("Run complete in \\d+s · 1 question answered\\. .*"), "14. the summary: " + last);
        AgentBackend.Turn uiDevWork = summaryBackend.turns.stream().filter(t -> t.agent().id().equals("ui-dev") && t.purpose() == AgentBackend.Purpose.WORK).findFirst().orElseThrow();
        check(uiDevWork.prompt().contains("Allow the command up to 2 minutes") && uiDevWork.prompt().contains("asking the teammates listed above is fine"), "a work prompt with partners");

        // 13. One-shot slots: an agent's own turn and a consult it answers run at once; interrupting ends only its own.
        Path slowDir = Files.createTempDirectory("pointbridge-once-");
        Path slow = slowDir.resolve("slow-claude.sh");
        Files.writeString(slow, "#!/bin/sh\ncat > /dev/null\nsleep 30\n");
        slow.toFile().setExecutable(true);
        CliAgent once = new CliAgent(Map.of("claude", slow.toString()));
        Team.Agent helper = new Team.Agent("hh", "H", "claude", "", "R", "", "ultracode", "");
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        AgentBackend.Cancel consultCancel = new AgentBackend.Cancel();
        AgentBackend.Listener quiet = new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { }
            @Override public void doing(String text) { }
            @Override public void output(String chunk) { }
        };
        Future<String> own = pool.submit(() -> once.run(new AgentBackend.Turn(helper, AgentBackend.Purpose.WORK, "S", "P", slowDir, true), quiet, new AgentBackend.Cancel()));
        Future<String> consulting2 = pool.submit(() -> once.run(new AgentBackend.Turn(helper, AgentBackend.Purpose.CONSULT, "S", "P", slowDir, false), quiet, consultCancel));
        Thread.sleep(400);
        check(once.interrupt("hh"), "interrupt the agent's own turn");
        try { own.get(5, TimeUnit.SECONDS); throw new AssertionError("interrupted turn returned"); }
        catch (ExecutionException e) { check(e.getCause() instanceof AgentBackend.Interrupted, "its own turn ends interrupted: " + e.getCause()); }
        Thread.sleep(300);
        check(!consulting2.isDone(), "the consult keeps running");
        consultCancel.cancel();
        try { consulting2.get(5, TimeUnit.SECONDS); throw new AssertionError("cancelled consult returned"); }
        catch (ExecutionException e) { check(e.getCause() instanceof AgentBackend.Stopped, "the consult stops on its own cancel: " + e.getCause()); }
        pool.shutdownNow();

        // The Gate's lease: lending gives the slots away, taking them back comes first, leaving after a lend frees only the agent.
        TeamRunner.Gate gate = new TeamRunner.Gate(1, 1);
        Team.Agent g1 = new Team.Agent("g1", "G1", "claude", "", "", ""), g2 = new Team.Agent("g2", "G2", "claude", "", "", "");
        TeamRunner.Gate.Lease lease = gate.enter(g1, "job1", new AgentBackend.Cancel());
        check(gate.running() == 1, "a lease holds a slot");
        lease.lend();
        check(gate.running() == 0 && gate.holder("g1").equals("job1"), "lending gives the slot away but keeps the agent");
        CompletableFuture<TeamRunner.Gate.Lease> other = CompletableFuture.supplyAsync(() -> { try { return gate.enter(g2, "job2", new AgentBackend.Cancel()); } catch (AgentBackend.Stopped e) { throw new RuntimeException(e); } });
        TeamRunner.Gate.Lease second2 = other.get(2, TimeUnit.SECONDS);
        CompletableFuture<Void> back = CompletableFuture.runAsync(() -> { try { lease.reclaim(new AgentBackend.Cancel()); } catch (AgentBackend.Stopped e) { throw new RuntimeException(e); } });
        Thread.sleep(100);
        Team.Agent g3 = new Team.Agent("g3", "G3", "claude", "", "", "");
        CompletableFuture<TeamRunner.Gate.Lease> queued = CompletableFuture.supplyAsync(() -> { try { return gate.enter(g3, "job3", new AgentBackend.Cancel()); } catch (AgentBackend.Stopped e) { throw new RuntimeException(e); } });
        Thread.sleep(100);
        second2.run();
        back.get(2, TimeUnit.SECONDS);
        check(!queued.isDone() && lease.holdsSlots() && gate.running() == 1, "the reclaim went ahead of the queued turn");
        lease.lend();
        lease.run();
        queued.get(2, TimeUnit.SECONDS).run();
        check(gate.running() == 0 && gate.holder("g1") == null && gate.peak() <= 1, "leaving after a lend frees the agent; the peak stayed within the cap: " + gate.peak());
        lease.reclaim(new AgentBackend.Cancel());
        check(gate.running() == 0, "a reclaim after leaving does nothing");

        // A reclaim must not stop the turn holding the very slot it waits for from taking its own process slot: that turn
        // would keep its provider slot for ever and the reclaim would wait behind it (both stuck, all scheduling frozen).
        TeamRunner.Gate tight = new TeamRunner.Gate(1, 1);
        Team.Agent asker = new Team.Agent("ask", "Asker", "claude", "", "", ""),
                peer = new Team.Agent("peer", "Peer", "claude", "", "", ""),
                elsewhere = new Team.Agent("other", "Other", "codex", "", "", "");
        TeamRunner.Gate.Lease lent = tight.enter(asker, "jobA", new AgentBackend.Cancel());
        lent.lend();
        TeamRunner.Gate.Lease holdsGlobal = tight.enter(elsewhere, "jobB", new AgentBackend.Cancel());
        CompletableFuture<TeamRunner.Gate.Lease> sameProvider = CompletableFuture.supplyAsync(() -> {
            try { return tight.enter(peer, "jobC", new AgentBackend.Cancel()); } catch (AgentBackend.Stopped e) { throw new RuntimeException(e); }
        });
        Thread.sleep(200);
        check(!sameProvider.isDone(), "the same-provider turn holds its provider slot and waits for the process slot");
        CompletableFuture<Void> takeBack = CompletableFuture.runAsync(() -> {
            try { lent.reclaim(new AgentBackend.Cancel()); } catch (AgentBackend.Stopped e) { throw new RuntimeException(e); }
        });
        Thread.sleep(100);
        holdsGlobal.run();
        sameProvider.get(3, TimeUnit.SECONDS).run();
        takeBack.get(3, TimeUnit.SECONDS);
        check(lent.holdsSlots() && tight.running() == 1 && tight.peak() <= 1, "both got through: running " + tight.running() + ", peak " + tight.peak());
        lent.run();
        HelpDesk.root(rootBefore);
    }

    static void processPlumbing() throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-proc-");
        Path fixture = fixture("claude-stream.jsonl").toAbsolutePath();
        Path fake = dir.resolve("fake-claude.sh");
        Files.writeString(fake, "#!/bin/sh\ncat > \"$(dirname \"$0\")/stdin.txt\"\nenv | grep -E '^(CLAUDECODE|CLAUDE_CODE_ENTRYPOINT)=' > \"$(dirname \"$0\")/env.txt\"\necho 'noise on stderr' >&2\ncat '" + fixture + "'\n");
        fake.toFile().setExecutable(true);
        Path slow = dir.resolve("slow-codex.sh");
        Files.writeString(slow, "#!/bin/sh\ncat > /dev/null\necho '{\"type\":\"turn.started\"}'\nsleep 30\n");
        slow.toFile().setExecutable(true);
        Path limited = dir.resolve("limited-codex.sh");
        Files.writeString(limited, "#!/bin/sh\ncat > /dev/null\necho 'Reading prompt from stdin...' >&2\necho '{\"type\":\"error\",\"message\":\"You have hit your usage limit\"}'\nexit 1\n");
        limited.toFile().setExecutable(true);

        CliAgent agent = new CliAgent(fake.toString(), limited.toString());
        Recorder r = new Recorder();
        StringBuilder raw = new StringBuilder();
        AgentBackend.Listener listener = new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { r.activity(kind, detail, path); }
            @Override public void doing(String text) { r.doing(text); }
            @Override public void output(String chunk) { raw.append(chunk); }
        };
        var claudeTurn = new AgentBackend.Turn(new Team.Agent("a", "A", "claude", "", "R", ""), AgentBackend.Purpose.WORK, "SYS", "the prompt", dir, true);
        check("DONE".equals(agent.run(claudeTurn, listener, new AgentBackend.Cancel())), "fake claude run returns the result");
        check(Files.readString(dir.resolve("stdin.txt")).matches("(?s)SYS.*the prompt"), "role then prompt delivered on stdin: " + Files.readString(dir.resolve("stdin.txt")));
        check(Files.readString(dir.resolve("env.txt")).isBlank(), "CLAUDECODE / CLAUDE_CODE_ENTRYPOINT are removed for the child: " + Files.readString(dir.resolve("env.txt")));
        if (System.getenv("CLAUDECODE") == null) System.out.println("(note: CLAUDECODE is not set in this environment, so the env check is vacuous here)");
        check(raw.toString().lines().count() == 13 && r.count("edit") == 1, "raw lines forwarded and parsed, after the command line: " + raw.toString().lines().count());
        check(raw.toString().startsWith("$ claude -p --output-format stream-json --verbose --thinking-display summarized --permission-mode acceptEdits\n"), "the command goes to the output first: " + raw.toString().lines().findFirst().orElse(""));

        // A long turn repeats every file it reads in stream-json: several megabytes is normal work, not a runaway.
        Path bulk = dir.resolve("bulk.jsonl");
        String result = "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t\",\"content\":\"" + "x".repeat(100_000) + "\"}]}}\n";
        Files.writeString(bulk, result.repeat(60));
        Path verbose = dir.resolve("verbose-claude.sh");
        Files.writeString(verbose, "#!/bin/sh\ncat > /dev/null\ncat '" + bulk + "'\ncat '" + fixture + "'\n");
        verbose.toFile().setExecutable(true);
        check("DONE".equals(new CliAgent(verbose.toString(), limited.toString()).run(claudeTurn, new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { }
            @Override public void doing(String text) { }
            @Override public void output(String chunk) { }
        }, new AgentBackend.Cancel())), "a turn with 6 MB of stream-json finishes");
        check(CliAgent.TIMEOUT_SECONDS == 0, "agent turns have no wall-clock limit; Stop and Force Stop end them");

        // A chat's session is written to the workspace, so a restart continues the conversation instead of starting over.
        Path ws = Files.createTempDirectory("pointbridge-sessions-");
        Files.createDirectories(ws.resolve("chats"));
        Path sessionFile = ws.resolve("chats").resolve("sessions.properties");
        Properties written = new Properties();
        written.setProperty("agent:a1|a1", "sess-42");
        written.setProperty("agent:b2|b2", "!sess-7");
        try (var sessionsWriter = Files.newBufferedWriter(sessionFile)) { written.store(sessionsWriter, "Pointbridge chat sessions"); }
        Properties saved = new Properties();
        try (var sessionsReader = Files.newBufferedReader(sessionFile)) { saved.load(sessionsReader); }
        check("sess-42".equals(saved.getProperty("agent:a1|a1")) && "!sess-7".equals(saved.getProperty("agent:b2|b2")),
                "keys with colons round-trip through the sessions file: " + saved);

        // opencode's free tier refuses for a few seconds at a time; the turn waits instead of failing.
        Path flaky = dir.resolve("flaky-opencode.sh");
        Files.writeString(flaky, "#!/bin/sh\ncat > /dev/null\nn=$(cat \"$(dirname \"$0\")/tries.txt\" 2>/dev/null || echo 0)\nn=$((n+1))\necho $n > \"$(dirname \"$0\")/tries.txt\"\n"
                + "if [ $n -lt 3 ]; then echo 'Error from provider (Console): OpenCode'\"'\"'s free tier can only be used from within OpenCode' >&2; exit 1; fi\n"
                + "cat '" + fixture("opencode-stream.jsonl").toAbsolutePath() + "'\n");
        flaky.toFile().setExecutable(true);
        long[] backoff = CliAgent.busyBackoffMillis;
        CliAgent.busyBackoffMillis = new long[]{10, 10, 10};
        int retriesBefore = CliAgent.busyRetries.get();
        try {
            CliAgent flakyAgent = new CliAgent(Map.of("opencode", flaky.toString()));
            var ocTurn = new AgentBackend.Turn(new Team.Agent("o", "O", "opencode", "", "R", ""), AgentBackend.Purpose.WORK, "SYS", "p", dir, true);
            check(!flakyAgent.run(ocTurn, new AgentBackend.Listener() {
                @Override public void activity(String kind, String detail, String path) { }
                @Override public void doing(String text) { }
                @Override public void output(String chunk) { }
            }, new AgentBackend.Cancel()).isBlank(), "a busy provider is waited out, not failed");
            check(CliAgent.busyRetries.get() - retriesBefore == 2, "two retries: " + (CliAgent.busyRetries.get() - retriesBefore));
        } finally {
            CliAgent.busyBackoffMillis = backoff;
        }

        // A one-shot turn that ran a workflow: its progress lines stay out of the raw output (a short line stands in), and
        // the reply is the answer given after the workflow; a workflow Claude Code stopped at its ceiling is an error step.
        Path workflowFixture = fixture("claude-workflow.jsonl").toAbsolutePath();
        Path oneShot = dir.resolve("workflow-claude.sh");
        Files.writeString(oneShot, "#!/bin/sh\ncat > /dev/null\nprintf '%s' \"$CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS\" > \"$(dirname \"$0\")/ceiling.txt\"\ncat '" + workflowFixture
                + "'\necho 'Background tasks still running after 3600000ms; stopping them.' >&2\n");
        oneShot.toFile().setExecutable(true);
        StringBuilder workflowRaw = new StringBuilder();
        List<String> errorSteps = new ArrayList<>();
        String answer = new CliAgent(oneShot.toString(), limited.toString()).run(claudeTurn, new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { if (kind.equals("error")) errorSteps.add(detail); }
            @Override public void doing(String text) { }
            @Override public void output(String chunk) { workflowRaw.append(chunk); }
        }, new AgentBackend.Cancel());
        check(answer.equals("quick result: {\"reply\":\"pong\"}"), "the one-shot reply is the follow-up answer: " + answer);
        check(!workflowRaw.toString().contains("\"task_progress\"") && workflowRaw.toString().contains("(workflow probe-quick: Probe: one tiny agent replies pong · "), "progress stays out of the raw output: " + workflowRaw);
        check(Files.readString(dir.resolve("ceiling.txt")).equals("3600000"), "the ceiling reaches the CLI");
        check(errorSteps.equals(List.of("Claude Code stopped a workflow still running after 60 minutes")), "the ceiling's stop is reported: " + errorSteps);

        var codexTurn = new AgentBackend.Turn(new Team.Agent("b", "B", "codex", "", "R", ""), AgentBackend.Purpose.WORK, "SYS", "p", dir, true);
        expectLimit(() -> agent.run(codexTurn, listener, new AgentBackend.Cancel()), "limit from a failing codex process");

        CliAgent slowAgent = new CliAgent(fake.toString(), slow.toString());
        AgentBackend.Cancel cancel = new AgentBackend.Cancel();
        long started = System.nanoTime();
        Thread.ofVirtual().start(() -> { try { Thread.sleep(400); } catch (InterruptedException ignored) { } cancel.cancel(); });
        try {
            slowAgent.run(codexTurn, listener, cancel);
            throw new AssertionError("cancelled run returned");
        } catch (AgentBackend.Stopped expected) {
            check((System.nanoTime() - started) / 1e9 < 5, "cancel kills the process promptly");
        }
        // opencode through a stand-in that records its environment and replays real output.
        Path ocFixture = fixture("opencode-stream.jsonl").toAbsolutePath();
        Path fakeOpencode = dir.resolve("fake-opencode.sh");
        Files.writeString(fakeOpencode, "#!/bin/sh\ncat > \"$(dirname \"$0\")/oc-stdin.txt\"\nprintf '%s' \"$OPENCODE_CONFIG_CONTENT\" > \"$(dirname \"$0\")/oc-env.txt\"\nprintf '%s\\n' \"$@\" > \"$(dirname \"$0\")/oc-args.txt\"\ncat '" + ocFixture + "'\n");
        fakeOpencode.toFile().setExecutable(true);
        CliAgent ocAgent = new CliAgent(Map.of("opencode", fakeOpencode.toString()));
        StringBuilder ocRaw = new StringBuilder();
        AgentBackend.Listener ocListener = new AgentBackend.Listener() {
            @Override public void activity(String kind, String detail, String path) { }
            @Override public void doing(String text) { }
            @Override public void output(String chunk) { ocRaw.append(chunk); }
        };
        var ocTurn = new AgentBackend.Turn(new Team.Agent("c", "C", "opencode", "", "R", "", "", "--title 'a b'"), AgentBackend.Purpose.DISCUSS, "SYS", "the prompt", dir, false);
        check("`made.txt`".equals(ocAgent.run(ocTurn, ocListener, new AgentBackend.Cancel())), "fake opencode run returns the last reply");
        check(Files.readString(dir.resolve("oc-env.txt")).equals(CliAgent.OPENCODE_READ_ONLY), "read-only config reaches the process");
        check(Files.readString(dir.resolve("oc-stdin.txt")).matches("(?s)SYS.*the prompt"), "opencode prompt on stdin");
        check(Files.readAllLines(dir.resolve("oc-args.txt")).subList(6, 8).equals(List.of("--title", "a b")), "extra args reach the process as words: " + Files.readAllLines(dir.resolve("oc-args.txt")));
        check(ocRaw.toString().startsWith("$ opencode run --format json --dir ") && ocRaw.toString().lines().findFirst().orElse("").endsWith("(extra: --title 'a b')"), "extra args shown on the command line: " + ocRaw.toString().lines().findFirst().orElse(""));
        try {
            new CliAgent(Map.of("opencode", dir.resolve("x").toString())).run(new AgentBackend.Turn(new Team.Agent("c", "C", "opencode", "", "R", "", "", "'unclosed"), AgentBackend.Purpose.WORK, "S", "P", dir, true), ocListener, new AgentBackend.Cancel());
            throw new AssertionError("unreadable extra args ran");
        } catch (IOException e) {
            check(e.getMessage().contains("Extra arguments"), "unreadable extra args explained: " + e.getMessage());
        }
        try {
            new CliAgent(dir.resolve("missing").toString(), "x").run(claudeTurn, listener, new AgentBackend.Cancel());
            throw new AssertionError("missing CLI ran");
        } catch (IOException e) {
            check(e.getMessage().contains("installed"), "missing CLI explained: " + e.getMessage());
        }
    }
}
