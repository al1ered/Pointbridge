import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Git change markers for the editor gutter. The base is the file's version in the git index
 * (what {@code git diff} compares the working tree against); markers come from a Myers line
 * diff of that base against the live buffer, so they stay correct while typing.
 */
final class CodeDiff {
    static final byte NONE = 0, ADDED = 1, MODIFIED = 2;
    private static final int MAX_EDITS = 3000;

    /** {@code lines[i]} marks buffer line i; {@code deletedAbove[i]} marks base lines removed just above line i (index = line count for the end). */
    record Markers(byte[] lines, boolean[] deletedAbove) {
        static final Markers NONE = new Markers(new byte[0], new boolean[1]);
        byte at(int line) { return line < lines.length ? lines[line] : CodeDiff.NONE; }
        boolean deletedAbove(int line) { return line < deletedAbove.length && deletedAbove[line]; }
        boolean any() {
            for (byte b : lines) if (b != CodeDiff.NONE) return true;
            for (boolean d : deletedAbove) if (d) return true;
            return false;
        }
    }

    private CodeDiff() {}

    static Markers compute(List<String> base, List<String> current) {
        byte[] marks = new byte[current.size()];
        boolean[] deleted = new boolean[current.size() + 1];
        int n = base.size(), m = current.size(), prefix = 0, suffix = 0;
        while (prefix < n && prefix < m && base.get(prefix).equals(current.get(prefix))) prefix++;
        while (suffix < n - prefix && suffix < m - prefix && base.get(n - 1 - suffix).equals(current.get(m - 1 - suffix))) suffix++;
        List<String> a = base.subList(prefix, n - suffix), b = current.subList(prefix, m - suffix);
        if (a.isEmpty() && b.isEmpty()) return new Markers(marks, deleted);
        int[] ops = script(a, b);
        if (ops == null) {
            // Too different to diff cheaply: treat the whole changed middle as one hunk.
            hunk(marks, deleted, prefix, a.size(), b.size());
            return new Markers(marks, deleted);
        }
        int x = 0, y = 0, i = 0;
        while (i < ops.length) {
            if (ops[i] == 0) { x++; y++; i++; continue; }
            int removed = 0, added = 0, start = y;
            while (i < ops.length && ops[i] != 0) {
                if (ops[i] < 0) { removed++; x++; } else { added++; y++; }
                i++;
            }
            hunk(marks, deleted, prefix + start, removed, added);
        }
        return new Markers(marks, deleted);
    }

    private static void hunk(byte[] marks, boolean[] deleted, int at, int removed, int added) {
        if (added == 0) { if (removed > 0) deleted[at] = true; return; }
        Arrays.fill(marks, at, at + added, removed == 0 ? ADDED : MODIFIED);
    }

    /** Myers edit script: 0 keep, -1 delete from a, +1 insert from b; null when more than MAX_EDITS edits. */
    private static int[] script(List<String> a, List<String> b) {
        int n = a.size(), m = b.size(), max = Math.min(n + m, MAX_EDITS);
        if (n == 0 || m == 0) {
            int[] ops = new int[n + m];
            Arrays.fill(ops, n == 0 ? 1 : -1);
            return ops;
        }
        int offset = max + 1;
        int[] v = new int[2 * max + 3];
        List<int[]> trace = new ArrayList<>();
        for (int d = 0; d <= max; d++) {
            int[] snapshot = new int[2 * d + 1];
            System.arraycopy(v, offset - d, snapshot, 0, 2 * d + 1);
            trace.add(snapshot);
            for (int k = -d; k <= d; k += 2) {
                int x = k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1]) ? v[offset + k + 1] : v[offset + k - 1] + 1;
                int y = x - k;
                while (x < n && y < m && a.get(x).equals(b.get(y))) { x++; y++; }
                v[offset + k] = x;
                if (x >= n && y >= m) return backtrack(trace, a, b, d);
            }
        }
        return null;
    }

    private static int[] backtrack(List<int[]> trace, List<String> a, List<String> b, int depth) {
        int x = a.size(), y = b.size();
        ArrayList<Integer> reversed = new ArrayList<>();
        for (int d = depth; d > 0; d--) {
            int[] previous = trace.get(d);
            int k = x - y;
            boolean down = k == -d || (k != d && previous[k - 1 + d] < previous[k + 1 + d]);
            int prevK = down ? k + 1 : k - 1;
            int prevX = previous[prevK + d], prevY = prevX - prevK;
            while (x > prevX && y > prevY) { reversed.add(0); x--; y--; }
            reversed.add(down ? 1 : -1);
            x = prevX;
            y = prevY;
        }
        while (x > 0 && y > 0) { reversed.add(0); x--; y--; }
        int[] ops = new int[reversed.size()];
        for (int i = 0; i < ops.length; i++) ops[i] = reversed.get(ops.length - 1 - i);
        return ops;
    }

    /**
     * The file's content in the git index, split into lines, or null when the file is not in a
     * repository, untracked, or git is unavailable. Blocks: call it off the UI thread.
     */
    static List<String> gitBase(Path file) {
        Path dir = file.toAbsolutePath().getParent();
        if (dir == null || !Files.isDirectory(dir)) return null;
        try {
            Process process = new ProcessBuilder("git", "-C", dir.toString(), "--no-optional-locks", "show", ":./" + file.getFileName())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            process.getOutputStream().close();
            byte[] bytes;
            try (InputStream in = process.getInputStream()) { bytes = in.readNBytes((int) CodeDocument.MAX_BYTES + 1); }
            if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); return null; }
            if (process.exitValue() != 0 || bytes.length > CodeDocument.MAX_BYTES) return null;
            int offset = bytes.length >= 3 && (bytes[0] & 255) == 0xef && (bytes[1] & 255) == 0xbb && (bytes[2] & 255) == 0xbf ? 3 : 0;
            return CodeDocument.split(new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8)).lines();
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }
}
