import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Stream;

/**
 * Keeps the agent skills shipped in assets/skills (screenshots, screen recordings, web page checks, sharing files in
 * chats) installed in the personal skill folders of the agent CLIs set up on this machine: ~/.claude/skills for
 * Claude Code (opencode reads it too), ~/.agents/skills for Codex and ~/.qwen/skills for Qwen Code. None of them
 * takes a skills folder on the command line, and the project repository is never written to.
 *
 * <p>Only pointbridge-* folders carrying the {@link #MARKER} file are managed: they are installed when missing,
 * replaced when the shipped content changed and removed when no longer shipped. A folder of that name without the
 * marker (the user's own, or one whose marker they deleted to keep their edits) is left alone.
 */
final class AgentSkills {
    static final String PREFIX = "pointbridge-";
    static final String MARKER = ".pointbridge-skill";
    /** Replaced in each installed .md file with the installed skill's absolute folder, so instructions can name its scripts. */
    static final String DIR_TOKEN = "{{SKILL_DIR}}";
    private static final long RECHECK_MILLIS = 30_000;
    private static long lastCheck = Long.MIN_VALUE / 2;

    /** A CLI's personal skills folder. */
    record Target(String clis, Path dir) {}

    /** Skill names per outcome of one {@link #install}. */
    record Report(List<String> installed, List<String> updated, List<String> removed, List<String> leftAlone) {
        boolean changed() { return !installed.isEmpty() || !updated.isEmpty() || !removed.isEmpty(); }
    }

    private AgentSkills() {}

    /** Installs the skills for every CLI set up here and prints what changed. */
    public static void main(String[] args) {
        Path source = Assets.path("skills");
        for (Target target : targets(Path.of(System.getProperty("user.home")))) {
            try {
                Report r = install(source, target.dir());
                System.out.println(target.dir() + " (" + target.clis() + "): installed " + r.installed() + ", updated " + r.updated()
                        + ", removed " + r.removed() + (r.leftAlone().isEmpty() ? "" : ", left alone " + r.leftAlone()));
            } catch (IOException e) {
                System.out.println(target.dir() + ": " + e.getMessage());
            }
        }
    }

    /**
     * Brings the skills up to date before an agent CLI starts. Cheap when nothing changed and checked at most every
     * 30 seconds; never throws. Set POINTBRIDGE_SKILLS=off to turn it off.
     */
    static synchronized void ensureInstalled() {
        if ("off".equalsIgnoreCase(System.getenv("POINTBRIDGE_SKILLS"))) return;
        long now = System.currentTimeMillis();
        if (now - lastCheck < RECHECK_MILLIS) return;
        lastCheck = now;
        Path source = Assets.path("skills");
        if (!Files.isDirectory(source)) return;
        for (Target target : targets(Path.of(System.getProperty("user.home")))) {
            try {
                Report r = install(source, target.dir());
                if (r.changed()) System.err.println("Pointbridge: agent skills in " + target.dir() + ": installed " + r.installed()
                        + ", updated " + r.updated() + ", removed " + r.removed());
            } catch (IOException | RuntimeException e) {
                System.err.println("Pointbridge: could not install agent skills in " + target.dir() + ": " + e.getMessage());
            }
        }
    }

    /**
     * The skill folders to keep up to date under {@code home}: one per CLI whose configuration folder exists.
     * opencode reads ~/.claude/skills and ~/.agents/skills itself, so it only gets its own copy in ~/.agents when
     * neither Claude Code nor Codex is set up.
     */
    static List<Target> targets(Path home) {
        boolean claude = Files.isDirectory(home.resolve(".claude"));
        boolean codex = Files.isDirectory(home.resolve(".codex"));
        boolean opencode = Files.isDirectory(home.resolve(".config/opencode"));
        List<Target> out = new ArrayList<>();
        if (claude) out.add(new Target(opencode ? "Claude Code, opencode" : "Claude Code", home.resolve(".claude/skills")));
        if (codex || opencode && !claude) out.add(new Target(codex ? "Codex" : "opencode", home.resolve(".agents/skills")));
        if (Files.isDirectory(home.resolve(".qwen"))) out.add(new Target("Qwen Code", home.resolve(".qwen/skills")));
        return out;
    }

    /** The skills folder a provider's CLI reads under {@code home}, when it is one Pointbridge keeps up to date; else null. */
    static Path skillsDir(String provider, Path home) {
        Path dir = switch (provider == null ? "" : provider) {
            case "claude" -> home.resolve(".claude/skills");
            case "codex" -> home.resolve(".agents/skills");
            case "qwen" -> home.resolve(".qwen/skills");
            case "opencode" -> home.resolve(Files.isDirectory(home.resolve(".claude")) ? ".claude/skills" : ".agents/skills");
            default -> null;
        };
        for (Target target : targets(home)) if (target.dir().equals(dir)) return dir;
        return null;
    }

    /**
     * A shipped script as the provider's CLI should run it: the installed copy when that skill is installed unchanged,
     * else the one in assets/skills. Null when Pointbridge doesn't ship it.
     */
    static Path script(String provider, String skill, String file) {
        Path source = Assets.path("skills", skill);
        if (!Files.isRegularFile(source.resolve("scripts").resolve(file))) return null;
        Path dir = skillsDir(provider, Path.of(System.getProperty("user.home")));
        if (dir != null) {
            try {
                if (AgentSkills.hash(source).equals(installedHash(dir.resolve(skill)))) return dir.resolve(skill).resolve("scripts").resolve(file);
            } catch (IOException ignored) {
                // Fall back to the shipped copy.
            }
        }
        return source.resolve("scripts").resolve(file).toAbsolutePath();
    }

    /** Rules that pre-approve the installed skill scripts for a CLI with a permission allow list (Claude Code, Qwen Code). */
    static List<String> allowRules(String provider) {
        if (!"claude".equals(provider) && !"qwen".equals(provider)) return List.of();
        Path dir = skillsDir(provider, Path.of(System.getProperty("user.home")));
        Path source = Assets.path("skills");
        if (dir == null || !Files.isDirectory(source)) return List.of();
        try {
            return allowRules(source, dir);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /**
     * Bash permission rules (the syntax Claude Code and Qwen Code share) for every script of every shipped skill that
     * is installed unchanged in {@code skillsDir}: run by its absolute path, or through sh (.sh) or node (.mjs, .js), with
     * any arguments. Nothing else is approved: no other program, no other path, and a skill whose installed copy
     * differs from what Pointbridge ships (the user's own edits) gets no rules. A path that would need quoting in a
     * command is skipped, since a rule only matches the command as written.
     */
    static List<String> allowRules(Path source, Path skillsDir) throws IOException {
        List<String> rules = new ArrayList<>();
        List<Path> skills;
        try (Stream<Path> list = Files.list(source)) {
            skills = list.filter(p -> p.getFileName().toString().startsWith(PREFIX) && Files.isRegularFile(p.resolve("SKILL.md"))).sorted().toList();
        }
        for (Path skill : skills) {
            Path installed = skillsDir.resolve(skill.getFileName().toString());
            if (!hash(skill).equals(installedHash(installed)) || !Files.isDirectory(skill.resolve("scripts"))) continue;
            List<Path> scripts;
            try (Stream<Path> list = Files.list(skill.resolve("scripts"))) {
                scripts = list.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(p)).sorted().toList();
            }
            for (Path script : scripts) {
                String name = script.getFileName().toString();
                String path = installed.resolve("scripts").resolve(name).toAbsolutePath().normalize().toString();
                if (!path.matches("[A-Za-z0-9_@%+=:./-]+")) continue;
                rules.add("Bash(" + path + " *)");
                if (name.endsWith(".sh")) rules.add("Bash(sh " + path + " *)");
                else if (name.endsWith(".mjs") || name.endsWith(".js")) rules.add("Bash(node " + path + " *)");
            }
        }
        return rules;
    }

    /** Makes the pointbridge-* skills in {@code skillsDir} match those shipped in {@code source}. */
    static Report install(Path source, Path skillsDir) throws IOException {
        Report report = new Report(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        Map<String, Path> shipped = new TreeMap<>();
        try (Stream<Path> skills = Files.list(source)) {
            skills.filter(p -> p.getFileName().toString().startsWith(PREFIX) && Files.isRegularFile(p.resolve("SKILL.md")))
                    .forEach(p -> shipped.put(p.getFileName().toString(), p));
        }
        Files.createDirectories(skillsDir);
        clearStaging(skillsDir);
        for (Map.Entry<String, Path> skill : shipped.entrySet()) {
            Path dest = skillsDir.resolve(skill.getKey());
            String hash = hash(skill.getValue());
            boolean exists = Files.exists(dest, LinkOption.NOFOLLOW_LINKS);
            if (exists) {
                String mark = installedHash(dest);
                if (mark == null) { report.leftAlone().add(skill.getKey()); continue; }
                if (mark.equals(hash)) continue;
            }
            place(skill.getValue(), dest, hash);
            (exists ? report.updated() : report.installed()).add(skill.getKey());
        }
        try (Stream<Path> present = Files.list(skillsDir)) {
            for (Path dir : present.toList()) {
                String name = dir.getFileName().toString();
                if (name.startsWith(PREFIX) && !shipped.containsKey(name) && installedHash(dir) != null) {
                    deleteTree(dir);
                    report.removed().add(name);
                }
            }
        }
        return report;
    }

    /** The content hash an installed skill was made from, or null when the folder isn't one Pointbridge manages. */
    static String installedHash(Path dir) {
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return null;
        Path marker = dir.resolve(MARKER);
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            String first = Files.readString(marker).lines().findFirst().orElse("").strip();
            return first.isEmpty() ? null : first;
        } catch (IOException e) {
            return null;
        }
    }

    /** SHA-256 over each shipped file's relative path, executable bit and bytes. */
    static String hash(Path skill) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        digest.update("pointbridge-skill 1\n".getBytes(StandardCharsets.UTF_8));
        for (Path file : files(skill)) {
            digest.update((relative(skill, file) + "\0" + (Files.isExecutable(file) ? "x" : "-") + "\0").getBytes(StandardCharsets.UTF_8));
            byte[] bytes = Files.readAllBytes(file);
            digest.update((bytes.length + "\0").getBytes(StandardCharsets.UTF_8));
            digest.update(bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Copies a skill next to {@code dest}, then swaps it in, so a CLI never sees a half-written skill. */
    private static void place(Path skill, Path dest, String hash) throws IOException {
        Path parent = dest.getParent();
        String suffix = Long.toHexString(new Random().nextLong() & Long.MAX_VALUE);
        Path staging = parent.resolve("." + dest.getFileName() + ".staging-" + suffix);
        try {
            Files.createDirectory(staging);
            for (Path file : files(skill)) {
                Path to = staging.resolve(relative(skill, file));
                Files.createDirectories(to.getParent());
                if (file.getFileName().toString().endsWith(".md")) {
                    String text = Files.readString(file, StandardCharsets.UTF_8).replace(DIR_TOKEN, dest.toAbsolutePath().toString());
                    Files.writeString(to, text, StandardCharsets.UTF_8);
                } else {
                    Files.copy(file, to);
                }
                permissions(to, Files.isExecutable(file));
            }
            Files.writeString(staging.resolve(MARKER), hash + "\nInstalled by Pointbridge from " + skill.toAbsolutePath()
                    + ". It is replaced whenever Pointbridge ships a new version; delete this file to keep your own edits.\n");
            if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                Path old = parent.resolve("." + dest.getFileName() + ".staging-old-" + suffix);
                Files.move(dest, old, StandardCopyOption.ATOMIC_MOVE);
                Files.move(staging, dest, StandardCopyOption.ATOMIC_MOVE);
                deleteTree(old);
            } else {
                Files.move(staging, dest, StandardCopyOption.ATOMIC_MOVE);
            }
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) deleteTree(staging);
        }
    }

    /** Regular files of a skill in path order, skipping hidden files and editor backups. */
    private static List<Path> files(Path skill) throws IOException {
        try (Stream<Path> walk = Files.walk(skill)) {
            return walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> {
                        for (Path part : skill.relativize(p)) {
                            String name = part.toString();
                            if (name.startsWith(".") || name.endsWith("~")) return false;
                        }
                        return true;
                    })
                    .sorted(Comparator.comparing(p -> relative(skill, p)))
                    .toList();
        }
    }

    private static String relative(Path root, Path file) { return root.relativize(file).toString().replace('\\', '/'); }

    private static void permissions(Path file, boolean executable) {
        try {
            Set<PosixFilePermission> perms = PosixFilePermissions.fromString(executable ? "rwxr-xr-x" : "rw-r--r--");
            Files.setPosixFilePermissions(file, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Not a POSIX file system: the copy keeps what it has.
        }
    }

    /** Staging folders an interrupted install left behind. */
    private static void clearStaging(Path skillsDir) throws IOException {
        try (Stream<Path> present = Files.list(skillsDir)) {
            for (Path dir : present.toList())
                if (dir.getFileName().toString().startsWith("." + PREFIX) && dir.getFileName().toString().contains(".staging-")) deleteTree(dir);
        }
    }

    /** Deletes a folder and everything in it without following symbolic links. */
    static void deleteTree(Path root) throws IOException {
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(root);
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
