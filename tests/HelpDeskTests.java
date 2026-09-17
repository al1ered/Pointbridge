import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The ask channel end to end with the real shell script (HelpDesk): an agent's turn runs its ask script, which drops a
 * request into the channel; the desk answers through a consult; the script prints the answer and exits with its code.
 * No CLIs: the agents are a scripted backend.
 */
public class HelpDeskTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    record Run(int code, String out, String err) {}

    static Run sh(Path script, String stdin, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(script.toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).start();
        if (stdin != null) p.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        CompletableFuture<String> err = CompletableFuture.supplyAsync(() -> { try { return new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8); } catch (Exception e) { return ""; } });
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        check(p.waitFor(60, TimeUnit.SECONDS), "the script finished");
        return new Run(p.exitValue(), out, err.get(5, TimeUnit.SECONDS));
    }

    public static void main(String[] args) throws Exception {
        Path project = Files.createTempDirectory("pointbridge-helpdesk-");
        Path rootBefore = HelpDesk.root();
        HelpDesk.root(project.resolve("channel"));
        long pendingBefore = HelpDesk.pendingMillis;
        try {
            RunnerTests.FakeHost host = new RunnerTests.FakeHost();
            host.snapshot = RunnerTests.askTeam(project, List.of(List.of("b2", "b3")), true);
            Map<String, Run> runs = new ConcurrentHashMap<>();
            AtomicReference<String> mode = new AtomicReference<>("normal");
            CountDownLatch slowConsult = new CountDownLatch(1);
            AtomicReference<Process> killed = new AtomicReference<>();
            RunnerTests.AskBackend backend = new RunnerTests.AskBackend((t, l, c) -> {
                if (t.purpose() == AgentBackend.Purpose.CONSULT) {
                    if (mode.get().equals("slow")) slowConsult.await(10, TimeUnit.SECONDS);
                    String q = t.prompt().substring(t.prompt().indexOf(" asks you:\n") + 11, t.prompt().indexOf("\n\nRules:"));
                    return "Use /v1/chunks for: " + q;
                }
                Path script = HelpDesk.scriptPath(t.agent().id());
                check(Files.isExecutable(script), "the ask script exists for the asker: " + script);
                switch (mode.get()) {
                    case "normal" -> {
                        runs.put("ask", sh(script, null, "Backend lead", "Which", "endpoint?"));
                        runs.put("stdin", sh(script, "A long question\nover two lines\n", "Backend dev", "-"));
                        runs.put("list", sh(script, null, "--list"));
                        runs.put("unknown", sh(script, null, "Nobody", "hi"));
                        runs.put("usage", sh(script, null));
                    }
                    case "slow" -> {
                        Run pending = sh(script, null, "Backend lead", "Slow?");
                        runs.put("pending", pending);
                        slowConsult.countDown();
                        String number = pending.out().replaceFirst("(?s)^#(\\d+) .*", "$1");
                        runs.put("wait", sh(script, null, "--wait", number));
                    }
                    case "kill" -> {
                        Process p = new ProcessBuilder(script.toString(), "Backend lead", "Hang?").start();
                        p.getOutputStream().close();
                        killed.set(p);
                        long until = System.currentTimeMillis() + 10_000;
                        while (System.currentTimeMillis() < until && !mode.get().equals("killed")) Thread.sleep(20);
                        return "after kill";
                    }
                    default -> { }
                }
                return "asked";
            });
            TeamRunner runner = new TeamRunner(host, backend, 4, 3);
            runner.sendToAgent("ui", "Ask through the script");
            check(runner.awaitIdle(60_000), "the asking chat finished");
            Run ask = runs.get("ask");
            check(ask.code() == 0 && ask.out().matches("(?s)Answer from Backend lead \\(Backend\\) to #\\d+, after \\d+s:\nUse /v1/chunks for: Which endpoint\\?\n"), "an answer: " + ask);
            Run stdin = runs.get("stdin");
            check(stdin.code() == 0 && stdin.out().contains("Use /v1/chunks for: A long question\nover two lines"), "a question on stdin: " + stdin);
            check(runs.get("list").code() == 0 && runs.get("list").out().startsWith("You can ask (connected bubbles):"), "--list: " + runs.get("list"));
            check(runs.get("unknown").code() == 2 && runs.get("unknown").out().startsWith("Nobody called “Nobody” can be asked."), "unknown: " + runs.get("unknown"));
            check(runs.get("usage").code() == 64 && runs.get("usage").err().startsWith("usage: "), "usage: " + runs.get("usage"));

            // Pending, then --wait.
            mode.set("slow");
            HelpDesk.pendingMillis = 300;
            runner.sendToAgent("ui", "Slow ask");
            check(runner.awaitIdle(60_000), "the slow chat finished");
            HelpDesk.pendingMillis = pendingBefore;
            check(runs.get("pending").code() == 3 && runs.get("pending").out().contains("to keep waiting, or carry on and check later."), "pending: " + runs.get("pending"));
            check(runs.get("wait").code() == 0 && runs.get("wait").out().contains("Use /v1/chunks for: Slow?"), "--wait: " + runs.get("wait"));

            // A script killed while it waits: the asker takes its slots back at once.
            TeamRunner.Gate gate = runner.gate;
            mode.set("kill");
            CountDownLatch never = new CountDownLatch(1);
            backend.script = wrapConsult(backend.script, never);
            runner.sendToAgent("ui", "Kill the script");
            check(RunnerTests.waitUntil(() -> killed.get() != null && !runner.asks().isEmpty() && runner.asks().getFirst().state().equals("answering"), 10_000), "the script asked");
            Thread.sleep(300);
            int lent = gate.running();
            check(lent == 1, "the asker lent its slot and the consult took one: " + lent);
            killed.get().destroy();
            long killedAt = System.currentTimeMillis();
            check(RunnerTests.waitUntil(() -> gate.running() == lent + 1, 2000) && System.currentTimeMillis() - killedAt < 500, "reclaimed within 500 ms: " + (System.currentTimeMillis() - killedAt) + " ms, running " + gate.running());
            mode.set("killed");
            runner.stopQuestion(runner.asks().getFirst().id());
            never.countDown();
            check(runner.awaitIdle(10_000), "the killed-script chat finished");

            // Without the channel: 69; a channel the script can't write: 73.
            Path lonely = project.resolve("lonely");
            Files.createDirectories(lonely);
            Path orphan = lonely.resolve("ask");
            Files.writeString(orphan, HelpDesk.scriptText("Orphan", project.resolve("nowhere")));
            orphan.toFile().setExecutable(true);
            Run none = sh(orphan, null, "x", "y");
            check(none.code() == 69 && none.err().contains("Pointbridge isn't running"), "no channel: " + none);
            Path locked = project.resolve("locked");
            Files.createDirectories(locked);
            Path lockedScript = project.resolve("locked-ask");
            Files.writeString(lockedScript, HelpDesk.scriptText("Locked", locked));
            lockedScript.toFile().setExecutable(true);
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-x------"));
            Run readOnly = sh(lockedScript, null, "x", "y");
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
            check(readOnly.code() == 73 && readOnly.err().contains("can't write"), "read-only channel: " + readOnly);

            // The poller: ack within 500 ms of a request, and old answers are swept.
            Path uiChannel = HelpDesk.scriptPath("ui").getParent();
            HelpDesk desk = new HelpDesk(host, backend, gate, id -> null);
            Path stale = uiChannel.resolve("ans.stale-1");
            Files.writeString(stale, "0\nold\n");
            Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 11 * 60_000));
            Path req = uiChannel.resolve("req.99-1");
            Files.createDirectories(req);
            Files.writeString(req.resolve("op"), "list");
            long before = System.currentTimeMillis();
            desk.scan();
            check(RunnerTests.waitUntil(() -> Files.exists(uiChannel.resolve("ans.99-1")), 500), "a list answer within 500 ms");
            check(!Files.exists(req) && !Files.exists(stale) && System.currentTimeMillis() - before < 500, "the request folder is taken and old answers swept");
            Files.createDirectories(uiChannel.resolve("req.98-1.tmp"));
            desk.scan();
            Thread.sleep(100);
            check(Files.exists(uiChannel.resolve("req.98-1.tmp")), "requests still being written are left alone");

            // A request dropped in a folder named after an agent's id (a guessed path) belongs to nobody: never answered.
            check(!uiChannel.getFileName().toString().equals("ui"), "an agent's folder isn't just its id: " + uiChannel.getFileName());
            Path guessed = HelpDesk.root().resolve("ui");
            Files.createDirectories(guessed.resolve("req.97-1"));
            Files.writeString(guessed.resolve("req.97-1").resolve("op"), "list");
            desk.scan();
            Thread.sleep(200);
            check(Files.isDirectory(guessed.resolve("req.97-1")) && !Files.exists(guessed.resolve("ans.97-1")), "a guessed folder's request is ignored");
            Attachments.deleteTree(guessed);
            runner.close();
            check(!Files.exists(HelpDesk.root()), "closing deletes the channel");
        } finally {
            HelpDesk.pendingMillis = pendingBefore;
            HelpDesk.root(rootBefore);
            Attachments.deleteTree(project);
        }
        System.out.println("PASS: the ask script against the desk: answers, stdin questions, --list, refusals, usage, pending and --wait, a killed script's slots taken back, no channel, read-only channel, acks, sweeping and closing");
        System.exit(0);
    }

    /** Makes consults block until {@code release} (or their cancel). */
    static RunnerTests.Scripted wrapConsult(RunnerTests.Scripted inner, CountDownLatch release) {
        return (t, l, c) -> {
            if (t.purpose() != AgentBackend.Purpose.CONSULT) return inner.run(t, l, c);
            while (!release.await(20, TimeUnit.MILLISECONDS)) if (c.cancelled()) throw new AgentBackend.Stopped();
            return "late";
        };
    }
}
