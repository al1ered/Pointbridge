import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * Where Pointbridge keeps its data (REMOTE.md, Projects): a data folder the user picks, holding the global state at its
 * root (phone pairing, interface settings, the project index) and one workspace folder per project with that project's
 * team, bubbles, chats, attachments and run folders. Nothing is written inside a project.
 *
 * <pre>
 * &lt;data folder&gt;/
 *   remote.properties   ui.properties   projects.json   migrated.properties
 *   nilmod-3f9a1c20/     project.properties  team.properties  bubbles.properties  chats/  attachments/  runs/
 * </pre>
 *
 * The chosen data folder is remembered in {@code $XDG_CONFIG_HOME/pointbridge/data-folder} (so it survives moving).
 */
final class ProjectStore {
    /** Files that belong to the whole app rather than one project. */
    static final Set<String> GLOBAL_FILES = Set.of("remote.properties", "ui.properties");
    /** Legacy folders never carried over: git worktrees of old runs, which only work where git created them. */
    static final Set<String> NOT_MIGRATED = Set.of("runs", "native-runs", "MIGRATED.txt");
    static final String NOTE = "MIGRATED.txt";

    final Path root;

    ProjectStore(Path root) { this.root = root.toAbsolutePath().normalize(); }

    Path remoteFile() { return root.resolve("remote.properties"); }
    Path settingsFile() { return root.resolve("ui.properties"); }
    Path indexFile() { return root.resolve("projects.json"); }

    // ── The data folder ───────────────────────────────────────────────────

    static Path home(Map<String, String> env) {
        String home = env.get("HOME");
        return Path.of(home != null && !home.isBlank() ? home : System.getProperty("user.home")).toAbsolutePath().normalize();
    }

    /** {@code $XDG_DATA_HOME/pointbridge/projects}, or {@code ~/.local/share/pointbridge/projects}. */
    static Path defaultRoot(Map<String, String> env) {
        String xdg = env.get("XDG_DATA_HOME");
        Path base = xdg != null && !xdg.isBlank() && Path.of(xdg).isAbsolute() ? Path.of(xdg) : home(env).resolve(".local/share");
        return base.resolve("pointbridge").resolve("projects");
    }

    /** Where the chosen data folder is remembered. */
    static Path choiceFile(Map<String, String> env) {
        String xdg = env.get("XDG_CONFIG_HOME");
        Path base = xdg != null && !xdg.isBlank() && Path.of(xdg).isAbsolute() ? Path.of(xdg) : home(env).resolve(".config");
        return base.resolve("pointbridge").resolve("data-folder");
    }

    /** The data folder: {@code POINTBRIDGE_DATA}, else the remembered choice, else the default. */
    static Path resolveRoot(Map<String, String> env) {
        String forced = env.get("POINTBRIDGE_DATA");
        if (forced != null && !forced.isBlank()) return Path.of(forced).toAbsolutePath().normalize();
        Path choice = choiceFile(env);
        try {
            if (Files.isRegularFile(choice)) {
                String text = Files.readString(choice, StandardCharsets.UTF_8).strip();
                if (!text.isEmpty() && Path.of(text).isAbsolute()) return Path.of(text).normalize();
            }
        } catch (IOException | InvalidPathException ignored) {
            // An unreadable choice falls back to the default.
        }
        return defaultRoot(env).toAbsolutePath().normalize();
    }

    static void rememberRoot(Map<String, String> env, Path root) throws IOException {
        Path choice = choiceFile(env);
        Files.createDirectories(choice.getParent());
        writeAtomically(choice, (root.toAbsolutePath().normalize() + "\n").getBytes(StandardCharsets.UTF_8));
    }

    // ── Workspaces ────────────────────────────────────────────────────────

    /** A project's stable id: the first 12 hex digits of the SHA-256 of its absolute path. */
    static String id(Path project) {
        String path = project.toAbsolutePath().normalize().toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The workspace folder's name: the project's name made safe, then the id's first 8 digits. */
    static String folderName(Path project) {
        Path name = project.toAbsolutePath().normalize().getFileName();
        String base = name == null ? "root" : name.toString().replaceAll("[^A-Za-z0-9._-]", "_");
        if (base.isEmpty() || base.startsWith(".")) base = "project" + base;
        if (base.length() > 48) base = base.substring(0, 48);
        return base + "-" + id(project).substring(0, 8);
    }

    /** The workspace of {@code project} (not created). */
    Path workspace(Path project) { return root.resolve(folderName(project)); }

    /** Whether {@code project} has a workspace yet. */
    boolean hasWorkspace(Path project) { return Files.isDirectory(workspace(project)); }

    /** Creates the workspace of {@code project} if needed, recording which folder it belongs to. */
    Path ensureWorkspace(Path project) throws IOException {
        Path dir = workspace(project);
        Files.createDirectories(dir);
        Path info = dir.resolve("project.properties");
        if (!Files.exists(info)) {
            Properties p = new Properties();
            p.setProperty("path", project.toAbsolutePath().normalize().toString());
            p.setProperty("id", id(project));
            p.setProperty("created", Instant.now().toString());
            StringWriter text = new StringWriter();
            p.store(text, "Pointbridge workspace");
            writeAtomically(info, text.toString().getBytes(StandardCharsets.UTF_8));
        }
        return dir;
    }

    // ── Migration from the old layout (.pointbridge in the launch folder) ──

    /** What {@link #migrate} did: {@code copied} lists relative paths; {@code note} is for the log (null when nothing happened). */
    record Migration(boolean changed, List<String> copied, String note) {}

    /**
     * Carries an old-layout folder into this store: remote pairing and interface settings to the root, everything else
     * (team, bubbles, chats, attachments) into {@code project}'s workspace. Copies and verifies; the old folder stays,
     * with a {@value #NOTE} saying where its data went. Runs again only when the old folder was written after the last
     * migration (an older Pointbridge kept running) and the copies haven't been changed since, so nothing newer is lost.
     */
    Migration migrate(Path legacy, Path project) throws IOException {
        legacy = legacy.toAbsolutePath().normalize();
        if (!Files.isDirectory(legacy) || legacy.startsWith(root) || root.startsWith(legacy)) return new Migration(false, List.of(), null);
        List<Path> files = legacyFiles(legacy);
        if (files.isEmpty()) return new Migration(false, List.of(), null);

        Path markers = root.resolve("migrated.properties");
        Properties done = new Properties();
        if (Files.exists(markers)) try (Reader r = Files.newBufferedReader(markers, StandardCharsets.UTF_8)) { done.load(r); }
        String key = legacy.toString();
        Path workspace = ensureWorkspace(project);
        long previous = -1;
        try { previous = Long.parseLong(done.getProperty(key, "-1").split("\\|")[0]); } catch (NumberFormatException ignored) { }

        boolean again = previous >= 0;
        if (again) {
            long legacyNewest = newest(files);
            long copiesNewest = newestCopy(legacy, files, workspace);
            // Nothing new in the old folder, or the migrated copies have been used since: leave both alone.
            if (legacyNewest <= previous || copiesNewest > previous + 2000) return new Migration(false, List.of(), null);
        }

        Files.createDirectories(root);
        List<String> copied = new ArrayList<>();
        for (Path file : files) {
            String relative = legacy.relativize(file).toString();
            boolean global = GLOBAL_FILES.contains(relative);
            Path target = global ? root.resolve(relative) : workspace.resolve(relative);
            // First migration never overwrites what the store already has; a re-sync refreshes only the copies it made.
            if (Files.exists(target) && (!again || Files.getLastModifiedTime(target).toMillis() > previous + 2000)) continue;
            Files.createDirectories(target.getParent());
            byte[] bytes = Files.readAllBytes(file);
            writeAtomically(target, bytes);
            if (!Arrays.equals(bytes, Files.readAllBytes(target))) throw new IOException("Copy of " + relative + " didn't verify");
            copyPermissions(file, target);
            copied.add(relative);
        }
        long now = System.currentTimeMillis();
        done.setProperty(key, now + "|" + workspace.getFileName());
        StringWriter text = new StringWriter();
        done.store(text, "Old Pointbridge folders already carried into this data folder");
        writeAtomically(markers, text.toString().getBytes(StandardCharsets.UTF_8));
        // Stamp the copies with the marker time so a later re-sync can tell whether they were changed.
        for (String relative : copied) {
            Path target = GLOBAL_FILES.contains(relative) ? root.resolve(relative) : workspace.resolve(relative);
            Files.setLastModifiedTime(target, java.nio.file.attribute.FileTime.fromMillis(now));
        }
        Files.writeString(legacy.resolve(NOTE), """
                Pointbridge now keeps its data outside projects. This folder's team, bubbles, chats and attachments were
                copied into the workspace below, and phone pairing and interface settings into the data folder, on %s.

                Workspace: %s
                Data folder: %s

                Pointbridge no longer reads this folder once it has been restarted; you can delete it.
                """.formatted(Instant.ofEpochMilli(now), workspace, root), StandardCharsets.UTF_8);
        return new Migration(!copied.isEmpty(), List.copyOf(copied), (again ? "Re-synced " : "Migrated ") + copied.size() + " files from " + legacy + " to " + workspace);
    }

    private static List<Path> legacyFiles(Path legacy) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(legacy)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                Path relative = legacy.relativize(p);
                if (NOT_MIGRATED.contains(relative.getName(0).toString()) || p.getFileName().toString().endsWith(".tmp")) continue;
                out.add(p);
            }
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private static long newest(List<Path> files) throws IOException {
        long max = 0;
        for (Path f : files) max = Math.max(max, Files.getLastModifiedTime(f).toMillis());
        return max;
    }

    private long newestCopy(Path legacy, List<Path> files, Path workspace) throws IOException {
        long max = 0;
        for (Path f : files) {
            String relative = legacy.relativize(f).toString();
            Path target = GLOBAL_FILES.contains(relative) ? root.resolve(relative) : workspace.resolve(relative);
            if (Files.exists(target)) max = Math.max(max, Files.getLastModifiedTime(target).toMillis());
        }
        // Files the app created in the workspace since (a first chat, a saved team) count as use too.
        try (Stream<Path> walk = Files.walk(workspace)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                if (p.getFileName().toString().equals("project.properties")) continue;
                max = Math.max(max, Files.getLastModifiedTime(p).toMillis());
            }
        }
        return max;
    }

    // ── Moving the data folder ────────────────────────────────────────────

    /**
     * Copies everything under {@code from} into {@code to}, verifies every file byte for byte, then deletes the
     * originals. Refuses a target inside the source (or the reverse) and a target that already holds a data folder.
     * On any failure the source is left untouched and the partial copy is removed.
     */
    static void move(Path from, Path to) throws IOException {
        from = from.toAbsolutePath().normalize();
        to = to.toAbsolutePath().normalize();
        if (from.equals(to)) return;
        if (to.startsWith(from) || from.startsWith(to)) throw new IOException("Pick a folder outside the current data folder.");
        if (Files.exists(to.resolve("projects.json")) || Files.exists(to.resolve("remote.properties"))) throw new IOException(to + " already holds Pointbridge data.");
        if (!Files.isDirectory(from)) { Files.createDirectories(to); return; }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(from)) { files = walk.filter(Files::isRegularFile).toList(); }
        List<Path> created = new ArrayList<>();
        try {
            for (Path file : files) {
                Path target = to.resolve(from.relativize(file).toString());
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
                created.add(target);
                if (Files.size(file) != Files.size(target) || !sameBytes(file, target)) throw new IOException("Copy of " + from.relativize(file) + " didn't verify");
            }
        } catch (IOException e) {
            for (int i = created.size() - 1; i >= 0; i--) Files.deleteIfExists(created.get(i));
            throw e;
        }
        Attachments.deleteTree(from);
    }

    private static boolean sameBytes(Path a, Path b) throws IOException {
        try (InputStream x = Files.newInputStream(a); InputStream y = Files.newInputStream(b)) {
            byte[] bx = new byte[64 * 1024], by = new byte[64 * 1024];
            while (true) {
                int nx = x.readNBytes(bx, 0, bx.length), ny = y.readNBytes(by, 0, by.length);
                if (nx != ny || !Arrays.equals(bx, 0, nx, by, 0, ny)) return false;
                if (nx == 0) return true;
            }
        }
    }

    // ── Small file helpers ────────────────────────────────────────────────

    static void writeAtomically(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "." + target.getFileName(), ".tmp");
        try {
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void copyPermissions(Path from, Path to) {
        try {
            Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Not a POSIX file system: the default permissions stay.
        }
    }

    /** Total bytes under {@code dir} (0 when missing), for the move dialog. */
    static long size(Path dir) {
        if (!Files.isDirectory(dir)) return 0;
        long[] total = {0};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) { total[0] += attrs.size(); return FileVisitResult.CONTINUE; }
            });
        } catch (IOException ignored) {
            // A partial size is fine for a hint.
        }
        return total[0];
    }

    /** Writes a Properties file atomically. */
    static void storeProperties(Path file, Properties p, String comment) throws IOException {
        StringWriter text = new StringWriter();
        p.store(text, comment);
        writeAtomically(file, text.toString().getBytes(StandardCharsets.UTF_8));
    }

}
