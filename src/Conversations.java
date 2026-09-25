import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Chat threads: one direct thread per agent ("agent:&lt;id&gt;") and one group chat per bubble
 * ("bubble:&lt;id&gt;"). Authors are "user", "system", an agent id, or "bubble:&lt;id&gt;" for a job
 * handed down from another bubble. Threads persist as JSON lines in the project workspace's chats folder; the steps of
 * the agent turns messages hold are saved beside them (see {@link AgentProcess}).
 */
final class Conversations {
    enum Kind { TEXT, TASK, REPORT, SYSTEM }

    /**
     * A chat message; {@code attachments} are files in the attachment store (see {@link Attachments}), usually none.
     * {@code processes} are the agent turns it came out of (the author's turn for a reply or report; the lead's planning
     * turns for an assignment note; the failed turn for a failure note), usually one or none.
     */
    record Message(String author, String text, Kind kind, long at, double born, List<Attachments.Attachment> attachments, List<AgentProcess.Run> processes) {
        Message {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
            processes = processes == null ? List.of() : List.copyOf(processes);
        }

        Message(String author, String text, Kind kind, long at, double born, List<Attachments.Attachment> attachments) { this(author, text, kind, at, born, attachments, List.of()); }

        Message(String author, String text, Kind kind, long at, double born) { this(author, text, kind, at, born, List.of(), List.of()); }
    }

    static final class Thread {
        final String key;
        final List<Message> messages = new ArrayList<>();
        /** Long pastes folded to a placeholder in the draft; the text goes back in when the message is sent. */
        final Pastes pastes = new Pastes();
        /**
         * Unsent composer text for this thread. Room for a large message: a folded paste only costs its placeholder
         * here, but one unfolded by hand, or a long one typed out, has to fit.
         */
        final TextInput draft = new TextInput("", 200_000, true);

        {
            draft.atoms = value -> pastes.spans(value);
            draft.onPaste = clipboard -> pastes.take(clipboard);
        }
        /** Files waiting in the composer to go with the next message. */
        final List<Attachments.Attachment> pending = new ArrayList<>();
        /** Agents currently writing in this thread (for typing indicators). */
        final LinkedHashSet<String> typing = new LinkedHashSet<>();
        int unread;

        Thread(String key) { this.key = key; }
    }

    static String agentKey(String agentId) { return "agent:" + agentId; }
    static String bubbleKey(String bubbleId) { return "bubble:" + bubbleId; }
    static boolean isBubble(String key) { return key != null && key.startsWith("bubble:"); }
    static String targetId(String key) { return key == null ? null : key.substring(key.indexOf(':') + 1); }

    final Map<String, Thread> threads = new LinkedHashMap<>();
    /** Open tabs, in order. */
    final List<String> open = new ArrayList<>();
    String active;

    /** Where a paste too large to travel inside a message is stored instead; set by the workspace. */
    Pastes.Filer filer;

    Thread thread(String key) {
        Thread thread = threads.computeIfAbsent(key, Thread::new);
        thread.pastes.filer = filer;
        return thread;
    }

    /** Forgets every thread and tab (before another project's chats load). */
    void clear() {
        threads.clear();
        open.clear();
        active = null;
    }

    Message post(String key, String author, String text, Kind kind, double born) { return post(key, author, text, kind, born, List.of()); }

    Message post(String key, String author, String text, Kind kind, double born, List<Attachments.Attachment> attachments) {
        return post(key, author, text, kind, born, attachments, List.of());
    }

    Message post(String key, String author, String text, Kind kind, double born, List<Attachments.Attachment> attachments, List<AgentProcess.Run> processes) {
        Message message = new Message(author, text, kind, System.currentTimeMillis(), born, attachments, processes);
        Thread thread = thread(key);
        thread.messages.add(message);
        while (thread.messages.size() > 2000) thread.messages.removeFirst();
        if (!key.equals(active)) thread.unread++;
        if (!open.contains(key)) open.add(key);
        return message;
    }

    void activate(String key) {
        if (!open.contains(key)) open.add(key);
        active = key;
        thread(key).unread = 0;
    }

    void close(String key) {
        int index = open.indexOf(key);
        open.remove(key);
        if (key.equals(active)) active = open.isEmpty() ? null : open.get(Math.max(0, Math.min(open.size() - 1, index)));
    }

    /** Drops one thread and its tab for good (a session deleted for good); its file goes at the next save. */
    void forget(String key) {
        close(key);
        threads.remove(key);
    }

    /** Drops threads and tabs whose agent or bubble no longer exists. */
    void retain(Set<String> validKeys) {
        open.removeIf(k -> !validKeys.contains(k));
        threads.keySet().removeIf(k -> !validKeys.contains(k));
        if (active != null && !validKeys.contains(active)) active = open.isEmpty() ? null : open.getFirst();
    }

    // ── Persistence (JSON lines, one file per thread) ─────────────────────

    void save(Path dir) throws IOException {
        Files.createDirectories(dir);
        // Threads that no longer exist (a removed bubble, a one-agent team's chat folded into its agent's) lose their files too.
        Set<String> files = new HashSet<>();
        for (String key : threads.keySet()) files.add(fileName(key));
        try (var existing = Files.list(dir)) {
            for (Path file : existing.filter(f -> f.getFileName().toString().endsWith(".jsonl")).toList())
                if (!files.contains(file.getFileName().toString())) Files.deleteIfExists(file);
        }
        for (Thread thread : threads.values()) {
            Path file = dir.resolve(fileName(thread.key));
            try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                for (Message m : thread.messages) {
                    w.write("{\"author\":" + quote(m.author()) + ",\"kind\":" + quote(m.kind().name()) + ",\"at\":" + m.at() + ",\"text\":" + quote(m.text())
                            + (m.attachments().isEmpty() ? "" : ",\"attachments\":" + attachmentsJson(m.attachments()))
                            + (m.processes().isEmpty() ? "" : ",\"processes\":" + processesJson(m.processes())) + "}\n");
                }
            }
        }
        AgentProcess.save(dir, threads);
        Files.writeString(dir.resolve("tabs.txt"), String.join("\n", open) + "\n" + (active == null ? "" : "active=" + active));
    }

    void load(Path dir) {
        if (!Files.isDirectory(dir)) return;
        try (var files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".jsonl")).toList()) {
                String key = fromFileName(file.getFileName().toString());
                Thread thread = thread(key);
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) continue;
                    try {
                        String author = field(line, "author"), kind = field(line, "kind"), text = field(line, "text");
                        long at = Long.parseLong(line.replaceAll(".*\"at\":(\\d+).*", "$1"));
                        // Lines saved before attachments existed have no such field.
                        List<Attachments.Attachment> attached = line.contains("\"attachments\":") ? attachments(Json.list(Json.parse(line), "attachments")) : List.of();
                        // Lines saved before agent processes existed have none either.
                        List<AgentProcess.Run> runs = line.contains("\"processes\":") ? processes(Json.list(Json.parse(line), "processes"), fileName(key)) : List.of();
                        thread.messages.add(new Message(author, text, Kind.valueOf(kind), at, -10, attached, runs));
                    } catch (RuntimeException ignored) {
                        // Skip a damaged line rather than losing the whole thread.
                    }
                }
            }
            Path tabs = dir.resolve("tabs.txt");
            if (Files.exists(tabs)) {
                for (String line : Files.readAllLines(tabs)) {
                    if (line.startsWith("active=")) active = line.substring(7);
                    else if (!line.isBlank() && !open.contains(line)) open.add(line);
                }
            }
        } catch (IOException ignored) {
            // Chats are a convenience; a missing or unreadable folder starts fresh.
        }
    }

    /** Attachment objects as REMOTE.md describes them: {"id","name","type","kind","size","w","h"}. */
    static String attachmentJson(Attachments.Attachment a) {
        return "{\"id\":" + quote(a.id()) + ",\"name\":" + quote(a.name()) + ",\"type\":" + quote(a.type()) + ",\"kind\":" + quote(a.kind())
                + ",\"size\":" + a.size() + ",\"w\":" + a.w() + ",\"h\":" + a.h() + "}";
    }

    static String attachmentsJson(List<Attachments.Attachment> list) {
        StringJoiner out = new StringJoiner(",", "[", "]");
        for (Attachments.Attachment a : list) out.add(attachmentJson(a));
        return out.toString();
    }

    /** Parses saved attachment objects, skipping any with a malformed id. */
    static List<Attachments.Attachment> attachments(List<Object> list) {
        if (list == null) return List.of();
        List<Attachments.Attachment> out = new ArrayList<>();
        for (Object o : list) {
            String id = Json.str(o, "id");
            if (!Attachments.validId(id)) continue;
            Double size = Json.num(o, "size"), w = Json.num(o, "w"), h = Json.num(o, "h");
            String type = Json.strOr(o, "application/octet-stream", "type");
            out.add(new Attachments.Attachment(id, Attachments.sanitize(Json.strOr(o, "file", "name")), type, Json.strOr(o, Attachments.kindOf(type), "kind"),
                    size == null ? 0 : size.longValue(), w == null ? 0 : w.intValue(), h == null ? 0 : h.intValue()));
        }
        return out;
    }

    /** Process summaries (no steps), as REMOTE.md describes them. */
    static String processesJson(List<AgentProcess.Run> runs) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < runs.size(); i++) {
            if (i > 0) b.append(',');
            runs.get(i).summary(b);
        }
        return b.append(']').toString();
    }

    /** Saved process summaries; their steps stay on disk until opened. */
    static List<AgentProcess.Run> processes(List<Object> list, String storedIn) {
        if (list == null) return List.of();
        List<AgentProcess.Run> out = new ArrayList<>();
        for (Object o : list) {
            AgentProcess.Run r = AgentProcess.Run.fromSummary(o);
            if (r == null) continue;
            r.storedIn = storedIn;
            out.add(r);
        }
        return out;
    }

    static String fileName(String key) { return key.replace(':', '_') + ".jsonl"; }
    static String fromFileName(String name) { return name.substring(0, name.length() - 6).replaceFirst("_", ":"); }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.append('"').toString();
    }

    /** Reads a top-level string field from a single-line JSON object written by {@link #save}. */
    static String field(String json, String name) {
        int start = json.indexOf("\"" + name + "\":\"");
        if (start < 0) throw new IllegalArgumentException(name);
        StringBuilder out = new StringBuilder();
        for (int i = start + name.length() + 4; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') return out.toString();
            if (c == '\\' && i + 1 < json.length()) {
                char n = json.charAt(++i);
                switch (n) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> { out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16)); i += 4; }
                    default -> out.append(n);
                }
            } else out.append(c);
        }
        throw new IllegalArgumentException("unterminated " + name);
    }
}
