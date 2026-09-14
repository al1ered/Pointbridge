import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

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
        extraArgs();
        plans();
        meeting();
        sharedUtility();
        handoff();
        noSubstitute();
        retryAndFallback();
        directChat();
        stopAndBusy();
        worktrees();
        processPlumbing();
        System.out.println("PASS: JSON, Claude/Codex/opencode/Qwen streams, limit detection, command lines with model/effort/extra args, shell-style splitting, plan parsing, meetings, recursion, shared bubbles, reports, hand-off, direct chat, stop, worktrees and process handling");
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
        check(read.containsAll(List.of("--model", "haiku", "--append-system-prompt", "SYS")), "claude model/system: " + read);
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
        List<String> claudeTuned = CliAgent.claudeCommand(new AgentBackend.Turn(tuned, AgentBackend.Purpose.DISCUSS, "SYS", "P", dir, false));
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
        check(!CliAgent.environment(new AgentBackend.Turn(oc, AgentBackend.Purpose.WORK, "S", "P", dir, true)).containsKey("OPENCODE_CONFIG_CONTENT"), "work turns keep opencode's own permissions");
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
    }

    // ── Fakes ─────────────────────────────────────────────────────────────

    static final class FakeHost implements RunnerHost {
        final Conversations conversations = new Conversations();
        final Map<String, String> statuses = new ConcurrentHashMap<>();
        final List<String> stateLog = Collections.synchronizedList(new ArrayList<>());
        final List<Act> activity = Collections.synchronizedList(new ArrayList<>());
        final List<String> running = Collections.synchronizedList(new ArrayList<>());
        final Map<String, Set<String>> typing = new ConcurrentHashMap<>();
        final StringBuilder output = new StringBuilder();
        volatile Path runDir;
        volatile boolean runIsolated;
        Snapshot snapshot;

        @Override public Snapshot snapshot() { return snapshot; }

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

        synchronized List<Conversations.Message> thread(String key) { return List.copyOf(conversations.thread(key).messages); }

        boolean anyTyping() { return typing.values().stream().anyMatch(s -> !s.isEmpty()); }
    }

    static final class FakeBackend implements AgentBackend {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final List<Turn> turns = Collections.synchronizedList(new ArrayList<>());
        final Function<Turn, String> script;
        volatile boolean sawCancel;

        FakeBackend(Function<Turn, String> script) { this.script = script; }

        @Override public String run(Turn turn, Listener listener, Cancel cancel) throws Exception {
            cancel.check();
            calls.add(turn.agent().id() + ":" + turn.purpose());
            turns.add(turn);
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
            case REPORT -> t.agent().id().equals("fetch") ? (t.prompt().contains("icon files") ? "Utility: icons fetched" : "Utility: manifest fetched") : "Report from " + t.agent().name();
            default -> "?";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Ship the provider picker.");
        check(runner.awaitIdle(10_000), "shared run finished");

        check(backend.calls.equals(List.of("lead:DECIDE", "ui:DECIDE", "fetch:DECIDE", "fetch-dev:WORK", "fetch:REPORT", "ui:REPORT",
                "core:DECIDE", "fetch:DECIDE", "fetch-dev:WORK", "fetch:REPORT", "core:REPORT", "lead:REPORT")), "both controllers use the utility: " + backend.calls);

        var utility = host.thread("bubble:b4");
        List<Conversations.Message> tasks = utility.stream().filter(m -> m.kind() == Conversations.Kind.TASK).toList();
        check(tasks.size() == 2 && tasks.get(0).author().equals("bubble:b2") && tasks.get(0).text().equals("Fetch the icon files.")
                && tasks.get(1).author().equals("bubble:b3") && tasks.get(1).text().equals("Fetch the provider manifest."), "the utility's chat shows a job from each controller: " + authorsKinds(utility));

        var uiThread = host.thread("bubble:b2");
        var coreThread = host.thread("bubble:b3");
        check(uiThread.stream().anyMatch(m -> m.author().equals("bubble:b4") && m.kind() == Conversations.Kind.REPORT && m.text().equals("Utility: icons fetched")), "UI team gets its report: " + authorsKinds(uiThread));
        check(coreThread.stream().anyMatch(m -> m.author().equals("bubble:b4") && m.kind() == Conversations.Kind.REPORT && m.text().equals("Utility: manifest fetched")), "Core team gets its report: " + authorsKinds(coreThread));
        check(uiThread.stream().noneMatch(m -> m.text().contains("manifest")) && coreThread.stream().noneMatch(m -> m.text().contains("icons fetched")), "reports never cross to the other controller");

        Map<String, List<AgentBackend.Turn>> byCall = new HashMap<>();
        for (var t : backend.turns) byCall.computeIfAbsent(t.agent().id() + ":" + t.purpose(), k -> new ArrayList<>()).add(t);
        String fromUi = byCall.get("fetch:DECIDE").get(0).prompt(), fromCore = byCall.get("fetch:DECIDE").get(1).prompt();
        check(fromUi.contains("“Utility” is a shared team: it serves “UI team” and “Core team”") && fromUi.contains("This job comes from “UI team”, and your report goes back to “UI team” only.")
                && fromUi.contains("from “UI team” (one of the bubbles yours serves)"), "the shared bubble's prompt names the teams it serves and who asked");
        check(fromCore.contains("This job comes from “Core team”"), "the second job names its own controller");
        check(byCall.get("fetch:REPORT").get(1).prompt().contains("sends back to “Core team”"), "the report prompt addresses the assigning controller");
        check(byCall.get("fetch-dev:WORK").get(0).prompt().contains("is a shared team: it serves “UI team” and “Core team”"), "workers in it know it is shared");
        check(byCall.get("ui:DECIDE").get(0).prompt().contains("Utility [bubble:b4]") && byCall.get("ui:DECIDE").get(0).prompt().contains("shared: it also takes jobs from “Core team”")
                && byCall.get("core:DECIDE").get(0).prompt().contains("shared: it also takes jobs from “UI team”"), "each controller sees it may use the utility and who else does");
        check(!byCall.get("lead:DECIDE").get(0).prompt().contains("Utility"), "the main bubble only lists the bubbles it controls");
        check(host.thread("bubble:b1").stream().filter(m -> m.kind() == Conversations.Kind.REPORT).map(Conversations.Message::author).toList().equals(List.of("bubble:b2", "bubble:b3", "lead")), "management gets UI and Core reports, then its own");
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
            case CHAT -> "?";
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Build the settings page and wire providers.");
        check(runner.busy(), "busy as soon as the job is accepted");
        check(runner.awaitIdle(10_000), "run finished");
        check(!runner.busy(), "idle after the run");

        check(backend.calls.equals(List.of("lead:DISCUSS", "planner:DISCUSS", "lead:DECIDE",
                "ui:DISCUSS", "ui-dev:DISCUSS", "ui:DECIDE", "ui-dev:WORK", "ui:REPORT",
                "core:WORK", "planner:WORK", "lead:REPORT")), "turn order: " + backend.calls);

        Map<String, AgentBackend.Turn> byCall = new HashMap<>();
        for (var t : backend.turns) byCall.putIfAbsent(t.agent().id() + ":" + t.purpose(), t);
        check(!byCall.get("lead:DISCUSS").canEdit() && !byCall.get("lead:DECIDE").canEdit() && !byCall.get("lead:REPORT").canEdit(), "meeting turns are read-only");
        check(byCall.get("ui-dev:WORK").canEdit() && byCall.get("ui-dev:WORK").dir().equals(project), "workers edit in the run folder");
        check(byCall.get("planner:DISCUSS").prompt().contains("Hi team, Project lead here"), "later speakers see the meeting so far");
        check(byCall.get("lead:DISCUSS").prompt().contains("The meeting is just starting"), "first speaker opens");
        String decide = byCall.get("lead:DECIDE").prompt();
        check(decide.contains("bubble:b2") && decide.contains("bubble:b3") && decide.contains("agent:planner") && decide.contains("END TASK"), "decision prompt lists targets and format");
        check(byCall.get("ui:DECIDE").prompt().contains("Build the settings page.") && byCall.get("ui:DECIDE").prompt().contains("from “Management”"), "child bubble sees its job and who sent it");
        check(byCall.get("ui-dev:WORK").prompt().contains("Implement the panel.") && byCall.get("ui-dev:WORK").prompt().contains("Do not commit"), "worker prompt");
        check(RunnerPrompts.system(byCall.get("ui-dev:WORK").agent()).contains("Implements panels."), "role in the system text");
        check(byCall.get("lead:REPORT").prompt().contains("Report from UI lead") && byCall.get("lead:REPORT").prompt().contains("Did: Review the config."), "report prompt sees results");

        var main = host.thread("bubble:b1");
        check(authorsKinds(main).equals(List.of("user/TEXT", "system/SYSTEM", "lead/TEXT", "planner/TEXT", "system/SYSTEM",
                "bubble:b2/REPORT", "bubble:b3/REPORT", "planner/REPORT", "lead/REPORT", "system/SYSTEM")), "main thread: " + authorsKinds(main));
        check(main.get(1).text().contains("Isolated runs are off"), "explains why the project folder is used");
        check(main.get(4).text().equals("Management assigned 3 jobs: UI team, Core team, Planner"), "assignment summary: " + main.get(4).text());
        check(main.get(5).text().equals("Report from UI lead"), "child report relayed as the bubble");
        check(main.get(6).text().equals("Did: Expose the provider list."), "single-agent bubble reports its work");
        check(main.getLast().text().startsWith("Run complete") && main.getLast().text().contains("project folder"), "final message: " + main.getLast().text());

        var ui = host.thread("bubble:b2");
        check(authorsKinds(ui).equals(List.of("bubble:b1/TASK", "ui/TEXT", "ui-dev/TEXT", "system/SYSTEM", "ui-dev/REPORT", "ui/REPORT")), "UI thread: " + authorsKinds(ui));
        check(ui.getFirst().text().equals("Build the settings page."), "job handed down verbatim");
        var core = host.thread("bubble:b3");
        check(authorsKinds(core).equals(List.of("bubble:b1/TASK", "core/REPORT")), "core thread: " + authorsKinds(core));

        check(host.running.getFirst().equals("true:Running") && host.running.getLast().equals("false:Complete"), "running status: " + host.running);
        for (String id : List.of("lead", "planner", "ui", "ui-dev", "core")) check("Done".equals(host.statuses.get(id)), id + " done: " + host.statuses);
        check(host.stateLog.contains("lead=Delegated") && host.stateLog.contains("planner=Waiting") && host.stateLog.contains("ui-dev=Working") && host.stateLog.contains("ui=Discussing"), "intermediate states: " + host.stateLog);
        check(!host.anyTyping(), "typing indicators cleared");
        check(host.activity.stream().anyMatch(a -> a.kind().equals("task") && a.detail().contains("to UI team")), "task activity");
        check(host.activity.stream().anyMatch(a -> a.kind().equals("report") && a.detail().startsWith("core:")), "report activity");
        check(host.output.toString().contains("── UI engineer · codex ──"), "live output section headers");
        check(host.runDir.equals(project) && !host.runIsolated, "run folder published");

        // Rounds = 0: the lead decides without discussion.
        FakeHost quiet = new FakeHost();
        quiet.snapshot = team(project, 0, false, "claude");
        FakeBackend direct = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "TASK agent:planner\nCheck it.\nEND TASK" : "ok " + t.purpose());
        TeamRunner r2 = new TeamRunner(quiet, direct);
        r2.sendToBubble("b1", "Small fix");
        check(r2.awaitIdle(10_000), "quiet run finished");
        check(direct.calls.equals(List.of("lead:DECIDE", "planner:WORK", "lead:REPORT")), "no discussion with 0 rounds: " + direct.calls);
    }

    static void handoff() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-handoff-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        FakeBackend backend = new FakeBackend(t -> {
            if (t.agent().id().equals("lead")) return "LIMIT";
            return switch (t.purpose()) {
                case DECIDE -> "TASK agent:planner\nDo the work.\nEND TASK";
                case WORK -> "Worked";
                case REPORT -> "Reported by " + t.agent().name();
                default -> "x";
            };
        });
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToBubble("b1", "Do it");
        check(runner.awaitIdle(10_000), "handoff run finished");
        check(backend.calls.equals(List.of("lead:DECIDE", "planner:DECIDE", "planner:WORK", "planner:REPORT")), "known-limited agents are skipped straight to the substitute: " + backend.calls);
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
        check(backend.calls.equals(List.of("lead:DECIDE", "core:WORK", "planner:WORK", "lead:REPORT")), "run continues after a failed bubble: " + backend.calls);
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
        check(backend.calls.equals(List.of("lead:DECIDE", "lead:DECIDE", "planner:WORK", "lead:REPORT")), "one corrective retry: " + backend.calls);
        check(backend.turns.get(1).prompt().contains("no valid assignments") && backend.turns.get(1).prompt().contains("I'd give it to the planner."), "retry prompt quotes the bad reply");

        FakeHost host2 = new FakeHost();
        host2.snapshot = team(project, 0, false, "claude");
        FakeBackend lazy = new FakeBackend(t -> t.purpose() == AgentBackend.Purpose.DECIDE ? "Sounds good." : "done " + t.purpose());
        TeamRunner r2 = new TeamRunner(host2, lazy);
        r2.sendToBubble("b1", "Everything");
        check(r2.awaitIdle(10_000), "fallback run finished");
        check(lazy.calls.equals(List.of("lead:DECIDE", "lead:DECIDE", "lead:WORK", "lead:REPORT")), "lead implements when nothing parses: " + lazy.calls);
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

    static void stopAndBusy() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-stop-");
        FakeHost host = new FakeHost();
        host.snapshot = team(project, 0, false, "claude");
        FakeBackend backend = new FakeBackend(t -> "BLOCK");
        TeamRunner runner = new TeamRunner(host, backend);
        runner.sendToAgent("ui", "Long task");
        long deadline = System.currentTimeMillis() + 5000;
        while (backend.calls.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5);
        check(!backend.calls.isEmpty(), "turn started");
        check(runner.busy(), "busy while working");
        check(host.typing.getOrDefault("agent:ui", Set.of()).contains("ui"), "typing indicator while working");

        runner.sendToBubble("b1", "Something else");
        check(host.thread("bubble:b1").getLast().text().contains("Another run is still in progress"), "second job refused while busy");
        check(backend.calls.size() == 1, "refused job didn't start");

        runner.stop();
        check(!runner.busy(), "not busy right after stop");
        check("Stopped".equals(host.statuses.get("ui")), "running agent marked Stopped: " + host.statuses);
        check(!host.anyTyping(), "typing cleared on stop");
        check(host.running.getLast().equals("false:Stopped"), "status Stopped: " + host.running);
        check(host.thread("agent:ui").getLast().text().startsWith("Stopped by you."), "stop message");
        check(runner.awaitIdle(5000), "worker exits after stop");
        check(backend.sawCancel, "the backend turn was cancelled");
        int messages = host.thread("agent:ui").size();
        check(host.thread("agent:ui").getLast().kind() == Conversations.Kind.SYSTEM && messages == 2, "nothing posted after stop: " + authorsKinds(host.thread("agent:ui")));
        check(host.running.getLast().equals("false:Stopped") && "Stopped".equals(host.statuses.get("ui")), "the stopped worker doesn't overwrite the final state");

        // A new job can start after a stop.
        FakeBackend next = new FakeBackend(t -> "fine");
        TeamRunner again = new TeamRunner(host, next);
        again.sendToAgent("core", "hello");
        check(again.awaitIdle(5000) && next.calls.equals(List.of("core:CHAT")), "new job runs");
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
        check(Files.readString(dir.resolve("stdin.txt")).equals("the prompt"), "prompt delivered on stdin");
        check(Files.readString(dir.resolve("env.txt")).isBlank(), "CLAUDECODE / CLAUDE_CODE_ENTRYPOINT are removed for the child: " + Files.readString(dir.resolve("env.txt")));
        if (System.getenv("CLAUDECODE") == null) System.out.println("(note: CLAUDECODE is not set in this environment, so the env check is vacuous here)");
        check(raw.toString().lines().count() == 13 && r.count("edit") == 1, "raw lines forwarded and parsed, after the command line: " + raw.toString().lines().count());
        check(raw.toString().startsWith("$ claude -p --output-format stream-json --verbose --append-system-prompt '…' --permission-mode acceptEdits\n"), "the command goes to the output first: " + raw.toString().lines().findFirst().orElse(""));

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
        check(Files.readAllLines(dir.resolve("oc-args.txt")).subList(5, 7).equals(List.of("--title", "a b")), "extra args reach the process as words: " + Files.readAllLines(dir.resolve("oc-args.txt")));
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
