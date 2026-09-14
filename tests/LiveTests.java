import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

public class LiveTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        parsing();
        helpers();
        Path dir = Files.createTempDirectory("pointbridge-live-");
        try {
            worktreeRoundTrip(dir.resolve("round"));
            conflicts(dir.resolve("conflict"));
            noCommits(dir.resolve("fresh"));
            notRepository(dir.resolve("plain"));
        } finally {
            deleteTree(dir);
        }
        System.out.println("PASS: porcelain/numstat parsing, renames, quoting, binaries, worktree scan + apply round trip, conflicts, no-commit and non-git folders");
    }

    // ── Pure parsing ──────────────────────────────────────────────────────

    static void parsing() {
        String porcelain = String.join("\n",
                " M src/Ui.java",
                "M  staged.txt",
                "R  old.txt -> new.txt",
                "R  \"old name.txt\" -> \"quo\\\"te.txt\"",
                "A  added.txt",
                "AM added-then-edited.txt",
                " D gone.txt",
                "?? notes/idea.md",
                "?? \"\\303\\274mlaut.txt\"",
                "UU conflict.txt",
                "## main...origin/main",
                "");
        var changes = GitChanges.parseStatus(porcelain);
        check(changes.size() == 10, "status entries: " + changes.size());
        check(changes.get(0).path().equals("src/Ui.java") && changes.get(0).kind() == GitChanges.Kind.MODIFIED && changes.get(0).badge().equals("M"), "worktree modification");
        check(changes.get(1).kind() == GitChanges.Kind.MODIFIED, "staged modification");
        check(changes.get(2).path().equals("new.txt") && "old.txt".equals(changes.get(2).from()) && changes.get(2).badge().equals("R"), "rename: " + changes.get(2));
        check(changes.get(3).path().equals("quo\"te.txt") && "old name.txt".equals(changes.get(3).from()), "quoted rename: " + changes.get(3));
        check(changes.get(4).kind() == GitChanges.Kind.ADDED && changes.get(5).kind() == GitChanges.Kind.ADDED, "added");
        check(changes.get(6).kind() == GitChanges.Kind.DELETED && changes.get(6).badge().equals("D"), "deleted");
        check(changes.get(7).kind() == GitChanges.Kind.UNTRACKED && changes.get(7).path().equals("notes/idea.md") && changes.get(7).badge().equals("A"), "untracked");
        check(changes.get(8).path().equals("ümlaut.txt"), "octal-escaped UTF-8 path: " + changes.get(8).path());
        check(changes.get(9).kind() == GitChanges.Kind.CONFLICT, "conflict");

        String numstat = String.join("\n",
                "12\t3\tsrc/Ui.java",
                "-\t-\tassets/logo.png",
                "0\t0\told.txt => new.txt",
                "4\t1\tsrc/{Old.java => New.java}",
                "2\t2\t{a => b}/x.txt",
                "1\t0\tsrc/{ => sub}/y.java",
                "5\t0\t\"quo\\\"te.txt\"",
                "garbage line",
                "");
        var counts = GitChanges.parseNumstat(numstat);
        check(Arrays.equals(counts.get("src/Ui.java"), new int[]{12, 3}), "numstat counts");
        check(Arrays.equals(counts.get("assets/logo.png"), new int[]{-1, -1}), "binary numstat");
        check(counts.containsKey("new.txt") && counts.containsKey("src/New.java") && counts.containsKey("b/x.txt") && counts.containsKey("src/sub/y.java"), "rename spellings: " + counts.keySet());
        check(counts.containsKey("quo\"te.txt"), "quoted numstat path");
        check(GitChanges.numstatPath("plain path with spaces.txt").equals("plain path with spaces.txt"), "unquoted spaces kept");

        var merged = GitChanges.merge(List.of(
                new GitChanges.Change(" M", "src/Ui.java", null, -1, -1, false),
                new GitChanges.Change(" M", "assets/logo.png", null, -1, -1, false),
                new GitChanges.Change("R ", "src/New.java", "src/Old.java", -1, -1, false),
                new GitChanges.Change("??", "fresh.txt", null, -1, -1, false)), counts);
        check(merged.get(0).adds() == 12 && merged.get(0).dels() == 3 && !merged.get(0).binary(), "merge counts");
        check(merged.get(1).binary() && merged.get(1).adds() == -1, "merge binary");
        check(merged.get(2).adds() == 4 && merged.get(2).dels() == 1, "merge rename");
        check(merged.get(3).adds() == -1, "untracked has no numstat");

        check(GitChanges.firstLine("hint: foo\nerror: patch failed: a.txt:1\n", "x").equals("patch failed: a.txt:1"), "stderr summary");
        check(GitChanges.countPatchFiles("diff --git a/x b/x\n+1\ndiff --git a/y b/y\n".getBytes(StandardCharsets.UTF_8)) == 2, "patch file count");
    }

    static void helpers() {
        check(LivePanel.clock(0).equals("0:00") && LivePanel.clock(75).equals("1:15") && LivePanel.clock(3725).equals("1:02:05"), "elapsed clock");
        String[] split = LivePanel.splitPath("src/deep/Ui.java");
        check(split[0].equals("src/deep/") && split[1].equals("Ui.java"), "path split");
        check(LivePanel.splitPath("README.md")[0].isEmpty(), "path split without directory");
        check(LivePanel.kindTag("command").equals("Run") && LivePanel.kindTag("error").equals("Error") && LivePanel.kindTag("mystery").isEmpty(), "kind labels");
        Path base = Path.of("/work/run");
        check(LivePanel.resolve("src/Ui.java", base).equals(Path.of("/work/run/src/Ui.java")), "relative path resolves against the run folder");
        check(LivePanel.resolve("/abs/File.java", base).equals(Path.of("/abs/File.java")), "absolute path kept");
        check(LivePanel.resolve("", base) == null && LivePanel.resolve(null, base) == null, "blank path");
    }

    // ── Real repositories ─────────────────────────────────────────────────

    static void worktreeRoundTrip(Path root) throws Exception {
        Path repo = root.resolve("project"), wt = root.resolve("worktree");
        Files.createDirectories(repo);
        git(repo, "init", "-q", "-b", "main");
        write(repo.resolve("a.txt"), "one\ntwo\nthree\n");
        write(repo.resolve("old.txt"), "moving\n");
        write(repo.resolve("gone.txt"), "x\ny\n");
        write(repo.resolve("sp ace.txt"), "space\n");
        Files.createDirectories(repo.resolve("src"));
        write(repo.resolve("src/Keep.java"), "class Keep {}\n");
        Files.write(repo.resolve("img.bin"), new byte[]{1, 0, 2, 0, 3});
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "-m", "base");
        git(repo, "worktree", "add", "-q", "-b", "pointbridge/test", wt.toString(), "HEAD");

        write(wt.resolve("a.txt"), "one\nTWO\nthree\nfour\n");
        git(wt, "mv", "old.txt", "new.txt");
        Files.delete(wt.resolve("gone.txt"));
        write(wt.resolve("sp ace.txt"), "space\nmore\n");
        Files.createDirectories(wt.resolve("docs/deep"));
        write(wt.resolve("docs/deep/notes.md"), "a\nb\nc\nd");
        Files.write(wt.resolve("img.bin"), new byte[]{9, 0, 8, 0, 7, 6});

        var snap = GitChanges.scan(wt);
        check(snap.ready(), "worktree scan ready: " + snap.message());
        check(snap.linkedWorktree() && snap.hasCommits() && "pointbridge/test".equals(snap.branch()), "worktree identity: " + snap);
        check(sameFile(snap.root(), wt), "root is the worktree");
        Map<String, GitChanges.Change> byPath = new HashMap<>();
        snap.changes().forEach(c -> byPath.put(c.path(), c));
        check(byPath.size() == 6, "six changes: " + byPath.keySet());
        var a = byPath.get("a.txt");
        check(a.kind() == GitChanges.Kind.MODIFIED && a.adds() == 2 && a.dels() == 1, "a.txt counts: " + a);
        var renamed = byPath.get("new.txt");
        check(renamed != null && renamed.kind() == GitChanges.Kind.RENAMED && "old.txt".equals(renamed.from()), "rename detected: " + renamed);
        var gone = byPath.get("gone.txt");
        check(gone.kind() == GitChanges.Kind.DELETED && gone.dels() == 2, "deletion counts: " + gone);
        var notes = byPath.get("docs/deep/notes.md");
        check(notes.kind() == GitChanges.Kind.UNTRACKED && notes.adds() == 4, "untracked lines counted: " + notes);
        check(byPath.get("img.bin").binary(), "binary change");
        check(byPath.get("sp ace.txt").adds() == 1, "quoted path matched to numstat: " + byPath.get("sp ace.txt"));
        check(snap.adds() == 2 + 1 + 4 && snap.dels() == 1 + 2, "totals: +" + snap.adds() + " -" + snap.dels());

        var main = GitChanges.scan(repo);
        check(main.ready() && !main.linkedWorktree() && main.changes().isEmpty() && "main".equals(main.branch()), "project untouched before apply: " + main);

        var refused = GitChanges.apply(wt, repo, false);
        check(!refused.ok() && Files.exists(repo.resolve("gone.txt")) && !Files.exists(repo.resolve("docs")), "non-isolated apply refused without touching anything");
        check(!GitChanges.apply(repo, repo, true).ok(), "applying a folder onto itself is refused");

        var applied = GitChanges.apply(wt, repo, true);
        check(applied.ok() && applied.files() == 6, "apply: " + applied);
        check(Files.readString(repo.resolve("a.txt")).equals("one\nTWO\nthree\nfour\n"), "modification applied");
        check(Files.exists(repo.resolve("new.txt")) && !Files.exists(repo.resolve("old.txt")), "rename applied");
        check(!Files.exists(repo.resolve("gone.txt")), "deletion applied");
        check(Files.readString(repo.resolve("docs/deep/notes.md")).equals("a\nb\nc\nd"), "new file applied");
        check(Arrays.equals(Files.readAllBytes(repo.resolve("img.bin")), new byte[]{9, 0, 8, 0, 7, 6}), "binary applied byte-for-byte");
        check(Files.readString(repo.resolve("sp ace.txt")).equals("space\nmore\n"), "path with a space applied");

        var again = GitChanges.apply(wt, repo, true);
        check(again.ok() && again.message().startsWith("Already applied"), "second apply detected: " + again);
        check(GitChanges.scan(repo).changes().size() == 6, "project now shows the applied changes");

        Path clean = root.resolve("clean");
        git(repo, "worktree", "add", "-q", "-b", "pointbridge/clean", clean.toString(), "HEAD");
        var nothing = GitChanges.apply(clean, repo, true);
        check(!nothing.ok() && nothing.message().startsWith("Nothing to apply"), "empty worktree: " + nothing);
    }

    static void conflicts(Path root) throws Exception {
        Path repo = root.resolve("project"), wt = root.resolve("worktree");
        Files.createDirectories(repo);
        git(repo, "init", "-q", "-b", "main");
        write(repo.resolve("a.txt"), "first\nsecond\n");
        git(repo, "add", "-A");
        git(repo, "commit", "-q", "-m", "base");
        git(repo, "worktree", "add", "-q", "-b", "pointbridge/c", wt.toString(), "HEAD");
        write(wt.resolve("a.txt"), "agent\nsecond\n");
        write(repo.resolve("a.txt"), "user\nsecond\n");
        git(repo, "commit", "-q", "-am", "user edit");
        var result = GitChanges.apply(wt, repo, true);
        check(!result.ok() && result.message().contains("conflict"), "conflict reported: " + result);
        check(Files.readString(repo.resolve("a.txt")).contains("<<<<<<<"), "3-way merge left markers to resolve");
    }

    static void noCommits(Path repo) throws Exception {
        Files.createDirectories(repo);
        git(repo, "init", "-q", "-b", "trunk");
        write(repo.resolve("staged.txt"), "1\n2\n");
        git(repo, "add", "staged.txt");
        write(repo.resolve("loose.txt"), "1\n2\n3\n");
        var snap = GitChanges.scan(repo);
        check(snap.ready() && !snap.hasCommits() && "trunk".equals(snap.branch()), "no-commit repo scans: " + snap);
        check(snap.changes().size() == 2, "both files listed: " + snap.changes());
        var staged = snap.changes().stream().filter(c -> c.path().equals("staged.txt")).findFirst().orElseThrow();
        var loose = snap.changes().stream().filter(c -> c.path().equals("loose.txt")).findFirst().orElseThrow();
        check(staged.kind() == GitChanges.Kind.ADDED && staged.adds() == 2, "staged addition counted: " + staged);
        check(loose.kind() == GitChanges.Kind.UNTRACKED && loose.adds() == 3, "untracked counted: " + loose);
        check(snap.adds() == 5 && snap.dels() == 0, "no-commit totals");
    }

    static void notRepository(Path folder) throws Exception {
        Files.createDirectories(folder);
        write(folder.resolve("file.txt"), "hello\n");
        var snap = GitChanges.scan(folder);
        if (insideRepository(folder.getParent())) {
            System.out.println("note: temp dir is inside a git repository; skipped the non-git check");
        } else {
            check(snap.state() == GitChanges.State.NOT_REPOSITORY && !snap.ready() && snap.changes().isEmpty(), "non-git folder: " + snap);
        }
        var missing = GitChanges.scan(folder.resolve("does-not-exist"));
        check(missing.state() == GitChanges.State.MISSING_FOLDER, "missing folder: " + missing);
        check(GitChanges.scan(null).state() == GitChanges.State.MISSING_FOLDER, "null folder");
        check(!GitChanges.apply(folder, folder.getParent(), true).ok(), "apply from a non-git folder is refused");
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    static boolean insideRepository(Path dir) throws Exception {
        Process p = builder(dir, "rev-parse", "--is-inside-work-tree").start();
        p.getInputStream().readAllBytes();
        return p.waitFor() == 0;
    }

    static ProcessBuilder builder(Path dir, String... args) {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        ProcessBuilder b = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true);
        Map<String, String> env = b.environment();
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_AUTHOR_NAME", "Pointbridge Tests");
        env.put("GIT_AUTHOR_EMAIL", "tests@pointbridge.invalid");
        env.put("GIT_COMMITTER_NAME", "Pointbridge Tests");
        env.put("GIT_COMMITTER_EMAIL", "tests@pointbridge.invalid");
        return b;
    }

    static void git(Path dir, String... args) throws Exception {
        Process p = builder(dir, args).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new AssertionError("git " + String.join(" ", args) + " failed: " + out);
    }

    static void write(Path file, String text) throws IOException { Files.writeString(file, text); }

    static boolean sameFile(Path a, Path b) throws IOException { return Files.isSameFile(a, b); }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
