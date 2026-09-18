import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Questions agents put to the person, through the same ask channel teammates use: {@code ask you "…" --options "A|B"}.
 * The desk opens a question with no connection and no teammate to check, the workspace shows it, an answer from the
 * desktop or the phone comes back to the waiting script, and a question nobody answers lets the turn carry on instead
 * of failing it.
 */
public class QuestionTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    record Run(int code, String out, String err) {}

    static Run sh(Path script, String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(script.toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).start();
        if (stdin != null) p.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        CompletableFuture<String> err = CompletableFuture.supplyAsync(() -> {
            try { return new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
        });
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        check(p.waitFor(90, TimeUnit.SECONDS), "the script finished");
        return new Run(p.exitValue(), out, err.get(5, TimeUnit.SECONDS));
    }

    /** Waits for the workspace to show an open question for the user. */
    static RunnerHost.Ask waitForQuestion(RunnerTests.FakeHost host, long millis) throws Exception {
        long until = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < until) {
            for (RunnerHost.Ask ask : List.copyOf(host.asks.values())) if (ask.forUser() && ask.open()) return ask;
            Thread.sleep(20);
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("pointbridge-questions-");
        Path rootBefore = HelpDesk.root();
        HelpDesk.root(project.resolve("channel"));
        long waitBefore = HelpDesk.userAskMillis;
        int perTurnBefore = HelpDesk.USER_PER_TURN;
        try {
            HelpDesk.root(project.resolve("channel-options"));
            options(project);
            HelpDesk.root(project.resolve("channel-free"));
            freeText(project);
            HelpDesk.root(project.resolve("channel-timeout"));
            timeout(project);
            HelpDesk.root(project.resolve("channel-cap"));
            capAndRefusals(project);
        } finally {
            HelpDesk.userAskMillis = waitBefore;
            HelpDesk.USER_PER_TURN = perTurnBefore;
            HelpDesk.root(rootBefore);
        }
        System.out.println("PASS: questions for the user through the ask script — options and free text answered from the app, "
                + "the timeout that lets the turn carry on, /v1/state fields, the per-turn cap and refusals");
    }

    // ── A question with options, answered from the app ────────────────────

    static void options(Path project) throws Exception {
        HelpDesk.userAskMillis = 60_000;
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        host.snapshot = RunnerTests.askTeam(project, List.of(), true);
        Map<String, Run> runs = new ConcurrentHashMap<>();
        AtomicReference<TeamRunner> runner = new AtomicReference<>();
        RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> {
            if (t.purpose() != AgentBackend.Purpose.CHAT) return "ok";
            Path script = HelpDesk.scriptPath(t.agent().id());
            runs.put("ask", sh(script, null, "you", "Which should I do?", "--options", "Keep both|Replace the old one|Ask me later", "--header", "Overwrite?"));
            return "asked";
        });
        TeamRunner team = new TeamRunner(host, backend, 4, 3);
        runner.set(team);
        Thread answerer = Thread.ofVirtual().start(() -> {
            try {
                RunnerHost.Ask ask = waitForQuestion(host, 20_000);
                check(ask != null, "the question reached the workspace");
                check("question".equals(ask.kind()) && "you".equals(ask.to()) && ask.by() == null, "it is put to you, not a teammate: " + ask);
                check("Overwrite?".equals(ask.header()), "the header: " + ask.header());
                check(ask.options().size() == 3 && ask.options().getFirst().label().equals("Keep both"), "the options: " + ask.options());
                check(ask.deadlineAt() > System.currentTimeMillis(), "it has a deadline: " + ask.deadlineAt());
                check(team.answerQuestion(ask.id(), List.of("Nope"), null) != null, "an option that wasn't offered is refused");
                check(team.answerQuestion(9999, List.of("Keep both"), null) != null, "a question that isn't open is refused");
                check(team.answerQuestion(ask.id(), List.of("keep BOTH"), null) == null, "the answer is taken, however it is cased");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        team.sendToAgent("ui", "Ask me something");
        check(team.awaitIdle(60_000), "the asking chat finished");
        answerer.join(5_000);
        Run ask = runs.get("ask");
        check(ask != null && ask.code() == 0, "the script exited 0: " + ask);
        check(ask.out().contains("Keep both"), "and printed the answer: " + ask.out());
        check(host.asks.values().stream().noneMatch(a -> a.open()), "the question is closed: " + host.asks.values());
        // The answered question still reaches the clients through its change event, which is the only way they ever see
        // one end: /v1/state lists open questions only, so "You answered: …" is drawn from the event, not from the state.
        RunnerHost.Ask ended = host.asks.values().stream().filter(a -> a.forUser()).findFirst().orElse(null);
        check(ended != null && !ended.open(), "the ended question was reported: " + ended);
        check("answered".equals(ended.state()), "with its state: " + ended.state());
        check("Keep both".equals(ended.answer()), "and the answer the user chose: " + ended.answer());
        team.close();
    }

    // ── A question with no options: any text answers it ───────────────────

    static void freeText(Path project) throws Exception {
        HelpDesk.userAskMillis = 60_000;
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        host.snapshot = RunnerTests.askTeam(project, List.of(), true);
        Map<String, Run> runs = new ConcurrentHashMap<>();
        TeamRunner team = new TeamRunner(host, new RunnerTests.AskBackend((t, l, c) -> {
            if (t.purpose() != AgentBackend.Purpose.CHAT) return "ok";
            runs.put("ask", sh(HelpDesk.scriptPath(t.agent().id()), "Where should the cache live?\n", "you", "-"));
            return "asked";
        }), 4, 3);
        Thread answerer = Thread.ofVirtual().start(() -> {
            try {
                RunnerHost.Ask ask = waitForQuestion(host, 20_000);
                check(ask != null && ask.options().isEmpty(), "a free-text question: " + ask);
                check(ask.question().startsWith("Where should the cache live?"), "the question came through stdin: " + ask.question());
                check(team.answerQuestion(ask.id(), List.of(), "  ") != null, "an empty answer is refused");
                check(team.answerQuestion(ask.id(), List.of(), "In the project's .cache folder") == null, "free text is taken");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        team.sendToAgent("ui", "Ask me something");
        check(team.awaitIdle(60_000), "the asking chat finished");
        answerer.join(5_000);
        Run ask = runs.get("ask");
        check(ask != null && ask.code() == 0 && ask.out().contains("In the project's .cache folder"), "the free-text answer reached the script: " + ask);
        team.close();
    }

    // ── Nobody answers: the turn carries on, it never fails ───────────────

    static void timeout(Path project) throws Exception {
        HelpDesk.userAskMillis = 1_200;
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        host.snapshot = RunnerTests.askTeam(project, List.of(), true);
        Map<String, Run> runs = new ConcurrentHashMap<>();
        TeamRunner team = new TeamRunner(host, new RunnerTests.AskBackend((t, l, c) -> {
            if (t.purpose() != AgentBackend.Purpose.CHAT) return "ok";
            runs.put("ask", sh(HelpDesk.scriptPath(t.agent().id()), null, "you", "Anyone there?"));
            return "asked";
        }), 4, 3);
        team.sendToAgent("ui", "Ask me something");
        check(team.awaitIdle(60_000), "the asking chat finished");
        Run ask = runs.get("ask");
        check(ask != null && ask.code() == 0, "a question nobody answered still exits 0, so the turn carries on: " + ask);
        check(ask.out().contains("use your best judgement"), "and says what to do: " + ask.out());
        team.close();
    }

    // ── The per-turn cap, and stopping a question ─────────────────────────

    static void capAndRefusals(Path project) throws Exception {
        HelpDesk.userAskMillis = 900;
        HelpDesk.USER_PER_TURN = 2;
        RunnerTests.FakeHost host = new RunnerTests.FakeHost();
        host.snapshot = RunnerTests.askTeam(project, List.of(), true);
        Map<String, Run> runs = new ConcurrentHashMap<>();
        TeamRunner team = new TeamRunner(host, new RunnerTests.AskBackend((t, l, c) -> {
            if (t.purpose() != AgentBackend.Purpose.CHAT) return "ok";
            Path script = HelpDesk.scriptPath(t.agent().id());
            runs.put("one", sh(script, null, "you", "First?"));
            runs.put("two", sh(script, null, "you", "Second?"));
            runs.put("three", sh(script, null, "you", "Third?"));
            runs.put("bad", sh(script, null, "you", "Too many?", "--options", "only one"));
            return "asked";
        }), 4, 3);
        team.sendToAgent("ui", "Ask me something");
        check(team.awaitIdle(60_000), "the asking chat finished");
        check(runs.get("one").code() == 0 && runs.get("two").code() == 0, "the first two questions are asked");
        Run third = runs.get("three");
        check(third.code() == 2 && third.out().contains("the limit"), "the third is refused: " + third);
        Run bad = runs.get("bad");
        check(bad.code() == 2 && bad.out().contains("between 2 and 6"), "a single option is refused: " + bad);
        team.close();
    }
}
