import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Claude Code's own conversation store, read only (NATIVE.md, Claude mode). The CLI keeps one JSON-lines file per
 * conversation under {@code ~/.claude/projects/<folder>}, named by its session id, where {@code <folder>} is the working
 * folder with everything but letters and digits turned into {@code -}. Pointbridge reads it so a session can continue a
 * conversation the CLI already has — one started here, or in a plain terminal — with {@code claude --resume}.
 *
 * <p>Nothing here writes: no file is created, changed or deleted, and the folder is never made. Files are read from the
 * front and only up to {@link #SCAN_BYTES}, because a long conversation's file runs to hundreds of megabytes.
 */
final class ClaudeStore {
    /** How much of a conversation is read for its first message and its count; past that the count is a floor. */
    static final long SCAN_BYTES = 16L << 20;
    /** How many lines are read looking for the folder a conversation ran in (the first lines are the CLI's own bookkeeping). */
    private static final int CWD_LINES = 60;

    private ClaudeStore() { }

    /**
     * One conversation the CLI could resume: {@code id} is what {@code --resume} takes, {@code first} the user's opening
     * message, {@code started} when it began and {@code when} when it last changed, {@code messages} how many turns were
     * counted and {@code more} whether the file was longer than {@link #SCAN_BYTES} (so the count is "at least").
     */
    record Conversation(String id, String first, long started, long when, int messages, boolean more, long size) { }

    /** {@code $CLAUDE_CONFIG_DIR/projects}, else {@code ~/.claude/projects}. */
    static Path defaultRoot() {
        String configured = System.getenv("CLAUDE_CONFIG_DIR");
        Path base = configured != null && !configured.isBlank() ? Path.of(configured) : Path.of(System.getProperty("user.home", ""), ".claude");
        return base.resolve("projects");
    }

    /** The CLI's name for a working folder: every character that isn't a letter or digit becomes {@code -}. */
    static String slug(Path folder) {
        String text = folder.toAbsolutePath().normalize().toString();
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            b.append(Character.isLetterOrDigit(c) ? c : '-');
        }
        return b.toString();
    }

    /**
     * Where {@code project}'s conversations live: the CLI's name for the folder, and failing that the folder whose
     * conversations say they ran there (the name is lossy, so a guess can miss). The path may not exist.
     */
    static Path folderFor(Path root, Path project) {
        Path direct = root.resolve(slug(project));
        if (Files.isDirectory(direct)) return direct;
        String wanted = project.toAbsolutePath().normalize().toString();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                if (wanted.equals(ranIn(dir))) return dir;
            }
        } catch (IOException | RuntimeException ignored) {
            // no store yet, or it can't be read: there is simply nothing to offer
        }
        return direct;
    }

    /** The conversations of {@code project}, most recently used first; empty when the CLI has none. */
    static List<Conversation> list(Path root, Path project, int limit) {
        Path dir = folderFor(root, project);
        if (!Files.isDirectory(dir)) return List.of();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> found = Files.list(dir)) {
            found.filter(p -> p.getFileName().toString().endsWith(".jsonl")).forEach(files::add);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        files.sort(Comparator.comparingLong(ClaudeStore::modified).reversed());
        List<Conversation> out = new ArrayList<>();
        for (Path file : files) {
            if (out.size() >= limit) break;
            Conversation c = read(file);
            if (c != null) out.add(c);
        }
        return out;
    }

    /** One conversation file, or null when it can't be read or holds nothing a person would recognise. */
    static Conversation read(Path file) {
        String name = file.getFileName().toString();
        String id = name.substring(0, name.length() - ".jsonl".length());
        if (id.isBlank()) return null;
        String first = null;
        long started = 0, read = 0;
        int messages = 0;
        boolean more = false;
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (String line; (line = r.readLine()) != null; ) {
                read += line.length() + 1L;
                if (read > SCAN_BYTES) { more = true; break; }
                boolean user = line.contains("\"type\":\"user\""), assistant = line.contains("\"type\":\"assistant\"");
                if (!user && !assistant) continue;
                messages++;
                if (first != null) continue;
                Map<String, Object> entry = Json.object(line);
                if (entry == null || !user || Json.bool(entry, "isMeta")) continue;
                if (started == 0) started = millis(Json.str(entry, "timestamp"));
                String text = text(entry);
                if (text != null && !text.isBlank()) first = clip(unwrap(text.strip()), 400);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        long when = modified(file);
        return new Conversation(id, first == null ? "" : first, started == 0 ? when : started, when, messages, more, size(file));
    }

    /** One past turn of a conversation: who said it, what they said, and when. */
    record Past(boolean user, String text, long at) { }

    /** How many past turns are read into a chat when a session carries a conversation on. */
    static final int HISTORY = 60;

    /**
     * The last {@code limit} things said in a conversation, oldest first — so continuing one in a chat
     * SHOWS the conversation rather than an empty box with a note about where the history lives.
     *
     * <p>Read from the front like everything else here, keeping only a window of the most recent turns
     * in memory: these files run to hundreds of megabytes and the interesting end is the last page of
     * it. Tool calls, results, thinking and the CLI's own bookkeeping carry no text and are skipped;
     * what is left is what a person said and what came back.
     */
    static List<Past> history(Path root, Path project, String id, int limit) {
        if (id == null || id.isBlank() || limit <= 0) return List.of();
        Path file = folderFor(root, project).resolve(id + ".jsonl");
        if (!Files.isReadable(file)) return List.of();
        ArrayDeque<Past> window = new ArrayDeque<>();
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (String line; (line = r.readLine()) != null; ) {
                boolean user = line.contains("\"type\":\"user\"");
                if (!user && !line.contains("\"type\":\"assistant\"")) continue;
                Map<String, Object> entry = Json.object(line);
                if (entry == null || Json.bool(entry, "isMeta")) continue;
                String text = text(entry);
                if (text == null || text.isBlank()) continue;
                text = unwrap(text.strip());
                // The CLI's own scaffolding around a slash command or a hook: not something anyone said.
                if (text.startsWith("<local-command") || text.startsWith("<command-name>")
                        || text.startsWith("<user-prompt-submit-hook>") || text.startsWith("<task-notification>")
                        || text.startsWith("<system-reminder>") || text.startsWith("Caveat: The messages below")) continue;
                window.addLast(new Past(user, clip(text, 8000), millis(Json.str(entry, "timestamp"))));
                while (window.size() > limit) window.removeFirst();
            }
        } catch (IOException | RuntimeException e) {
            return List.copyOf(window);
        }
        return List.copyOf(window);
    }

    /** The folder a conversation in {@code dir} ran in, from its newest file's first lines; null when it doesn't say. */
    private static String ranIn(Path dir) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> found = Files.list(dir)) {
            found.filter(p -> p.getFileName().toString().endsWith(".jsonl")).forEach(files::add);
        } catch (IOException | RuntimeException e) {
            return null;
        }
        files.sort(Comparator.comparingLong(ClaudeStore::modified).reversed());
        for (Path file : files.size() > 3 ? files.subList(0, 3) : files) {
            try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                for (int i = 0; i < CWD_LINES; i++) {
                    String line = r.readLine();
                    if (line == null) break;
                    if (!line.contains("\"cwd\"")) continue;
                    String cwd = Json.str(Json.object(line), "cwd");
                    if (cwd != null && !cwd.isBlank()) return cwd;
                }
            } catch (IOException | RuntimeException ignored) {
                // try the next file
            }
        }
        return null;
    }

    /** A user entry's text: the CLI writes either a string or content blocks, and tool results carry no text at all. */
    private static String text(Map<String, Object> entry) {
        Object content = Json.at(entry, "message", "content");
        if (content instanceof String s) return s;
        StringBuilder out = new StringBuilder();
        for (Object block : Json.list(entry, "message", "content")) {
            String type = Json.str(block, "type");
            if (type != null && !type.equals("text")) continue;
            String text = Json.str(block, "text");
            if (text != null && !text.isBlank()) out.append(out.isEmpty() ? "" : "\n").append(text);
        }
        return out.isEmpty() ? null : out.toString();
    }

    /** An ISO timestamp in milliseconds, or 0 when it isn't one. */
    private static long millis(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) return 0;
        try {
            return java.time.Instant.parse(timestamp).toEpochMilli();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** A slash command as the user typed it: the CLI records it wrapped in tags nobody wants to read. */
    private static String unwrap(String text) {
        int name = text.indexOf("<command-name>");
        if (name < 0) return text;
        int end = text.indexOf("</command-name>", name);
        if (end < 0) return text;
        String command = text.substring(name + "<command-name>".length(), end).strip();
        int args = text.indexOf("<command-args>");
        String written = args < 0 ? "" : text.substring(args + "<command-args>".length(), Math.max(args, text.indexOf("</command-args>", args))).strip();
        return (command + " " + written).strip();
    }

    private static String clip(String text, int max) {
        String one = text.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").strip();
        return one.length() <= max ? one : one.substring(0, max - 1).strip() + "…";
    }
}
