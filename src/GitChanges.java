import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * What changed in a git working folder — status letters plus added/removed line counts — and
 * the "apply an isolated worktree to the project" operation. Everything here blocks on git
 * processes, so the UI calls it from a background thread and posts the result back.
 *
 * Parsing is kept in pure static functions ({@link #parseStatus}, {@link #parseNumstat},
 * {@link #merge}) so it can be tested without a repository.
 */
final class GitChanges {
    /** Most rows a snapshot keeps; huge untracked trees (a missing .gitignore) would otherwise flood the panel. */
    static final int MAX_CHANGES = 2000;
    private static final int MAX_COUNTED_FILES = 400;
    private static final long MAX_COUNTED_BYTES = 2_000_000;

    enum Kind { MODIFIED, ADDED, UNTRACKED, DELETED, RENAMED, COPIED, CONFLICT }

    /** One changed path. {@code from} is the old path of a rename or copy; counts are -1 when unknown, {@code binary} when git can't count lines. */
    record Change(String code, String path, String from, int adds, int dels, boolean binary) {
        Kind kind() { return kindOf(code); }

        /** Single-letter badge for the row. */
        String badge() {
            return switch (kind()) {
                case MODIFIED -> "M";
                case ADDED, UNTRACKED -> "A";
                case DELETED -> "D";
                case RENAMED -> "R";
                case COPIED -> "C";
                case CONFLICT -> "!";
            };
        }

        String describe() {
            return switch (kind()) {
                case MODIFIED -> "Modified";
                case ADDED -> "Added";
                case UNTRACKED -> "New file (untracked)";
                case DELETED -> "Deleted";
                case RENAMED -> from == null ? "Renamed" : "Renamed from " + from;
                case COPIED -> from == null ? "Copied" : "Copied from " + from;
                case CONFLICT -> "Merge conflict";
            };
        }

        Change withCounts(int a, int d, boolean bin) { return new Change(code, path, from, a, d, bin); }
    }

    enum State { READY, NOT_REPOSITORY, MISSING_FOLDER, GIT_UNAVAILABLE, FAILED }

    /**
     * Result of one scan. {@code root} is the repository top level that change paths are relative
     * to; {@code linkedWorktree} is true for a {@code git worktree} checkout separate from the main one.
     */
    record Snapshot(Path folder, Path root, State state, String branch, boolean linkedWorktree, boolean hasCommits,
                    List<Change> changes, int adds, int dels, boolean truncated, String message) {
        boolean ready() { return state == State.READY; }

        static Snapshot problem(Path folder, State state, String message) {
            return new Snapshot(folder, null, state, null, false, false, List.of(), 0, 0, false, message);
        }
    }

    record Applied(boolean ok, String message, int files) {}

    record Result(int code, byte[] out, String err) {
        boolean ok() { return code == 0; }
        String text() { return new String(out, StandardCharsets.UTF_8); }
    }

    private GitChanges() {}

    // ── Parsing ───────────────────────────────────────────────────────────

    static Kind kindOf(String code) {
        char x = code.length() > 0 ? code.charAt(0) : ' ', y = code.length() > 1 ? code.charAt(1) : ' ';
        if (code.equals("??")) return Kind.UNTRACKED;
        if (x == 'U' || y == 'U' || code.equals("AA") || code.equals("DD")) return Kind.CONFLICT;
        if (x == 'R' || y == 'R') return Kind.RENAMED;
        if (x == 'C' || y == 'C') return Kind.COPIED;
        if (x == 'D' || y == 'D') return Kind.DELETED;
        if (x == 'A') return Kind.ADDED;
        return Kind.MODIFIED;
    }

    /** Parses {@code git status --porcelain=v1} output (without -z): {@code XY path} or {@code XY from -> to}, C-quoted when needed. */
    static List<Change> parseStatus(String porcelain) {
        List<Change> out = new ArrayList<>();
        for (String line : porcelain.split("\n")) {
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.length() < 4 || line.startsWith("##") || line.startsWith("!!")) continue;
            String code = line.substring(0, 2), rest = line.substring(3);
            Kind kind = kindOf(code);
            if (kind == Kind.RENAMED || kind == Kind.COPIED) {
                String[] first = readPath(rest, 0, " -> ");
                int next = Integer.parseInt(first[1]);
                if (rest.startsWith(" -> ", next)) {
                    String to = readPath(rest, next + 4, null)[0];
                    out.add(new Change(code, to, first[0], -1, -1, false));
                    continue;
                }
                out.add(new Change(code, first[0], null, -1, -1, false));
            } else {
                out.add(new Change(code, readPath(rest, 0, null)[0], null, -1, -1, false));
            }
        }
        return out;
    }

    /** Reads a possibly quoted path starting at {@code from}; an unquoted path ends at {@code stop} (or the end). Returns {path, nextIndex}. */
    private static String[] readPath(String s, int from, String stop) {
        if (from < s.length() && s.charAt(from) == '"') {
            int end = from + 1;
            while (end < s.length() && s.charAt(end) != '"') end += s.charAt(end) == '\\' ? 2 : 1;
            end = Math.min(end, s.length() - 1);
            return new String[]{unquote(s.substring(from, end + 1)), Integer.toString(end + 1)};
        }
        int end = stop == null ? -1 : s.indexOf(stop, from);
        if (end < 0) end = s.length();
        return new String[]{s.substring(from, end), Integer.toString(end)};
    }

    /** Undoes git's C-style path quoting ({@code "a\"b\303\274"}); unquoted input is returned unchanged. */
    static String unquote(String s) {
        if (s.length() < 2 || s.charAt(0) != '"' || s.charAt(s.length() - 1) != '"') return s;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 1; i < s.length() - 1; i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length() - 1) {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bytes.write(b, 0, b.length);
                continue;
            }
            char e = s.charAt(++i);
            switch (e) {
                case 'a' -> bytes.write(7);
                case 'b' -> bytes.write(8);
                case 't' -> bytes.write('\t');
                case 'n' -> bytes.write('\n');
                case 'v' -> bytes.write(11);
                case 'f' -> bytes.write(12);
                case 'r' -> bytes.write('\r');
                default -> {
                    if (e >= '0' && e <= '7' && i + 2 < s.length() - 1) {
                        bytes.write(Integer.parseInt(s.substring(i, i + 3), 8));
                        i += 2;
                    } else {
                        bytes.write(e);
                    }
                }
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    /** Parses {@code git diff --numstat} output into path → {adds, dels}; binary files are {-1, -1}. Renames are keyed by their new path. */
    static Map<String, int[]> parseNumstat(String numstat) {
        Map<String, int[]> out = new LinkedHashMap<>();
        for (String line : numstat.split("\n")) {
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            String[] parts = line.split("\t", 3);
            if (parts.length < 3 || parts[2].isEmpty()) continue;
            int adds, dels;
            try {
                adds = parts[0].equals("-") ? -1 : Integer.parseInt(parts[0]);
                dels = parts[1].equals("-") ? -1 : Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                continue;
            }
            out.put(numstatPath(parts[2]), new int[]{adds, dels});
        }
        return out;
    }

    /** The destination path of a numstat entry: {@code a => b} and {@code dir/{a => b}/x} spell renames. */
    static String numstatPath(String raw) {
        String path = raw;
        if (path.startsWith("\"") && path.endsWith("\"") && !path.contains("\" => \"")) return unquote(path);
        int open = path.indexOf('{'), arrow = path.indexOf(" => "), close = path.lastIndexOf('}');
        if (open >= 0 && arrow > open && close > arrow) {
            String joined = path.substring(0, open) + path.substring(arrow + 4, close) + path.substring(close + 1);
            return joined.replace("//", "/").replaceAll("^/", "");
        }
        if (arrow >= 0) return unquote(path.substring(arrow + 4));
        return unquote(path);
    }

    /** Attaches numstat counts to status entries (matching by path, then by a rename's old path). */
    static List<Change> merge(List<Change> status, Map<String, int[]> numstat) {
        List<Change> out = new ArrayList<>(status.size());
        for (Change c : status) {
            int[] n = numstat.get(c.path());
            if (n == null && c.from() != null) n = numstat.get(c.from());
            if (n == null) { out.add(c); continue; }
            boolean binary = n[0] < 0 || n[1] < 0;
            out.add(c.withCounts(binary ? -1 : n[0], binary ? -1 : n[1], binary));
        }
        return out;
    }

    // ── Scanning ──────────────────────────────────────────────────────────

    /** Status and line counts for {@code folder}. Never throws; problems come back as a non-ready snapshot. */
    static Snapshot scan(Path folder) {
        if (folder == null) return Snapshot.problem(null, State.MISSING_FOLDER, "No project folder is open.");
        if (!Files.isDirectory(folder)) return Snapshot.problem(folder, State.MISSING_FOLDER, "The folder " + folder + " no longer exists.");
        try {
            Result where = git(folder, null, 20, "rev-parse", "--path-format=absolute", "--git-dir", "--git-common-dir", "--show-toplevel");
            if (!where.ok()) {
                String err = where.err().toLowerCase(Locale.ROOT);
                if (err.contains("not a git repository"))
                    return Snapshot.problem(folder, State.NOT_REPOSITORY, "This folder isn't a git repository, so changes can't be tracked.");
                return Snapshot.problem(folder, State.FAILED, firstLine(where.err(), "git could not read this folder."));
            }
            String[] lines = where.text().strip().split("\n");
            if (lines.length < 3) return Snapshot.problem(folder, State.NOT_REPOSITORY, "This folder isn't inside a git working tree.");
            Path gitDir = Path.of(lines[0].strip()), commonDir = Path.of(lines[1].strip()), root = Path.of(lines[2].strip());
            boolean linked = !gitDir.normalize().equals(commonDir.normalize());
            boolean hasCommits = git(folder, null, 20, "rev-parse", "--verify", "-q", "HEAD").ok();

            String branch = git(folder, null, 20, "branch", "--show-current").text().strip();
            if (branch.isEmpty() && hasCommits) branch = git(folder, null, 20, "rev-parse", "--short", "HEAD").text().strip();

            Result status = git(folder, null, 60, "status", "--porcelain=v1", "-uall");
            if (!status.ok()) return Snapshot.problem(folder, State.FAILED, firstLine(status.err(), "git status failed."));
            List<Change> changes = parseStatus(status.text());
            if (hasCommits && !changes.isEmpty()) {
                Result numstat = git(root, null, 60, "diff", "--numstat", "HEAD");
                if (numstat.ok()) changes = merge(changes, parseNumstat(numstat.text()));
            }
            boolean truncated = changes.size() > MAX_CHANGES;
            if (truncated) changes = new ArrayList<>(changes.subList(0, MAX_CHANGES));
            changes = countNewFiles(root, changes);
            int adds = 0, dels = 0;
            for (Change c : changes) { adds += Math.max(0, c.adds()); dels += Math.max(0, c.dels()); }
            return new Snapshot(folder, root, State.READY, branch.isEmpty() ? null : branch, linked, hasCommits, List.copyOf(changes), adds, dels, truncated, null);
        } catch (IOException e) {
            String m = String.valueOf(e.getMessage());
            if (m.contains("error=2") || m.contains("No such file")) return Snapshot.problem(folder, State.GIT_UNAVAILABLE, "git isn't installed or couldn't be started.");
            return Snapshot.problem(folder, State.FAILED, m);
        }
    }

    /** Untracked files and additions without numstat (no commits yet) get their line counts from the file itself. */
    private static List<Change> countNewFiles(Path root, List<Change> changes) {
        int counted = 0;
        List<Change> out = new ArrayList<>(changes.size());
        for (Change c : changes) {
            Kind k = c.kind();
            if (c.adds() >= 0 || c.binary() || (k != Kind.UNTRACKED && k != Kind.ADDED) || counted >= MAX_COUNTED_FILES) { out.add(c); continue; }
            counted++;
            int[] lines = countLines(root.resolve(c.path()));
            out.add(lines == null ? c : c.withCounts(lines[0], 0, lines[1] == 1));
        }
        return out;
    }

    /** {lines, binary?1:0} for a file, or null when it can't be read or is too large. */
    static int[] countLines(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_COUNTED_BYTES) return null;
            byte[] bytes = Files.readAllBytes(file);
            for (int i = 0; i < Math.min(bytes.length, 8000); i++) if (bytes[i] == 0) return new int[]{-1, 1};
            int lines = 0;
            for (byte b : bytes) if (b == '\n') lines++;
            if (bytes.length > 0 && bytes[bytes.length - 1] != '\n') lines++;
            return new int[]{lines, 0};
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    // ── Applying a worktree to the project ────────────────────────────────

    /**
     * Stages everything in the isolated {@code worktree}, diffs it against its HEAD and applies that
     * patch to {@code project} (3-way first, plain apply as a fallback). Refuses to do anything unless
     * {@code isolated} is true and the two folders are different checkouts.
     */
    static Applied apply(Path worktree, Path project, boolean isolated) {
        if (!isolated) return new Applied(false, "This run worked directly in the project folder — there is nothing to apply.", 0);
        if (worktree == null || project == null) return new Applied(false, "No worktree to apply.", 0);
        try {
            Result wt = git(worktree, null, 20, "rev-parse", "--path-format=absolute", "--show-toplevel");
            Result pr = git(project, null, 20, "rev-parse", "--path-format=absolute", "--show-toplevel");
            if (!wt.ok()) return new Applied(false, "The run's worktree is missing or isn't a git checkout.", 0);
            if (!pr.ok()) return new Applied(false, "The project folder isn't a git repository.", 0);
            Path wtRoot = Path.of(wt.text().strip()), projectRoot = Path.of(pr.text().strip());
            if (sameFile(wtRoot, projectRoot)) return new Applied(false, "The worktree is the project folder — nothing to apply.", 0);

            Result add = git(wtRoot, null, 60, "add", "-A");
            if (!add.ok()) return new Applied(false, "Couldn't stage the worktree: " + firstLine(add.err(), "git add failed"), 0);
            Result diff = git(wtRoot, null, 120, "diff", "--cached", "--binary", "HEAD");
            if (!diff.ok()) return new Applied(false, "Couldn't diff the worktree: " + firstLine(diff.err(), "git diff failed"), 0);
            if (diff.out().length == 0) return new Applied(false, "Nothing to apply — the worktree has no changes.", 0);
            byte[] patch = diff.out();
            int files = countPatchFiles(patch);
            String plural = files == 1 ? " file" : " files";

            if (git(projectRoot, patch, 60, "apply", "--check", "--reverse", "--whitespace=nowarn").ok())
                return new Applied(true, "Already applied — the project has these changes.", files);

            Result threeWay = git(projectRoot, patch, 120, "apply", "--3way", "--whitespace=nowarn");
            if (threeWay.ok()) return new Applied(true, "Applied " + files + plural + " to the project", files);
            if (threeWay.err().contains("with conflicts"))
                return new Applied(false, "Applied with conflicts — resolve the markers in the project (" + files + plural + ")", files);

            Result plain = git(projectRoot, patch, 120, "apply", "--whitespace=nowarn");
            if (plain.ok()) return new Applied(true, "Applied " + files + plural + " to the project", files);
            return new Applied(false, "Couldn't apply: " + firstLine(plain.err().isBlank() ? threeWay.err() : plain.err(), "git apply failed"), 0);
        } catch (IOException e) {
            return new Applied(false, "Couldn't run git: " + e.getMessage(), 0);
        }
    }

    static int countPatchFiles(byte[] patch) {
        String text = new String(patch, StandardCharsets.ISO_8859_1);
        int count = text.startsWith("diff --git ") ? 1 : 0;
        for (int i = text.indexOf("\ndiff --git "); i >= 0; i = text.indexOf("\ndiff --git ", i + 1)) count++;
        return count;
    }

    private static boolean sameFile(Path a, Path b) {
        try { return Files.isSameFile(a, b); } catch (IOException e) { return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize()); }
    }

    /** First non-hint line of git's stderr, trimmed of the "error: " / "fatal: " prefix. */
    static String firstLine(String stderr, String fallback) {
        if (stderr != null) {
            for (String line : stderr.split("\n")) {
                String l = line.strip();
                if (l.isEmpty() || l.startsWith("hint:")) continue;
                if (l.startsWith("error: ")) l = l.substring(7);
                else if (l.startsWith("fatal: ")) l = l.substring(7);
                return l.length() > 200 ? l.substring(0, 200) + "…" : l;
            }
        }
        return fallback;
    }

    // ── Process plumbing ──────────────────────────────────────────────────

    /** Runs git in {@code dir} with optional stdin bytes, capturing stdout as bytes and stderr as text. */
    static Result git(Path dir, byte[] input, int timeoutSeconds, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of("git", "--no-pager", "-c", "core.quotepath=off", "-c", "color.ui=never"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile());
        Map<String, String> env = builder.environment();
        env.put("GIT_OPTIONAL_LOCKS", "0"); // never take index.lock while agents may be working
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("LC_ALL", "C");
        Process process = builder.start();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread errReader = Thread.ofVirtual().start(() -> drain(process.getErrorStream(), err));
        Thread writer = Thread.ofVirtual().start(() -> {
            try (OutputStream in = process.getOutputStream()) {
                if (input != null) in.write(input);
            } catch (IOException ignored) {
                // git exited before reading all input; its exit code reports why
            }
        });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread outReader = Thread.ofVirtual().start(() -> drain(process.getInputStream(), out));
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new IOException("git " + args[0] + " timed out");
            }
            outReader.join();
            errReader.join();
            writer.join(1000);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        return new Result(process.exitValue(), out.toByteArray(), err.toString(StandardCharsets.UTF_8));
    }

    private static void drain(InputStream stream, ByteArrayOutputStream into) {
        byte[] buffer = new byte[16384];
        try (stream) {
            int n;
            while ((n = stream.read(buffer)) != -1) {
                synchronized (into) { into.write(buffer, 0, n); }
            }
        } catch (IOException ignored) {
            // process killed; whatever was read is kept
        }
    }
}
