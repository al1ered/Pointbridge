import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * What an agent did during one turn, for the chats: every row the Live panel shows for the turn, with the same wording,
 * plus the full text behind it (the whole thinking, messages, commands with their output, errors). A process belongs to
 * the chat its turn works for; the chat shows it live while it runs, and once the turn's message is posted (or the note
 * saying why there is none) the process hangs under that message. Steps are saved per chat in the workspace's
 * chats/processes folder and read back only when someone opens them.
 */
final class AgentProcess {
    /** Steps kept per turn; characters of text and output kept per step and per turn. */
    static final int MAX_STEPS = 400, STEP_TEXT = 16_000, OUTPUT = 4_000, TURN_TEXT = 64_000;
    /** Turns per chat whose steps stay saved; older ones keep only their summary. */
    static final int KEPT_PER_CHAT = 200;

    /** How a turn ended; {@code json} is the API's spelling. */
    enum Status {
        RUNNING("running"), DONE("done"), FAILED("failed"), STOPPED("stopped"), HANDED_OFF("handedOff"), INTERRUPTED("interrupted");

        final String json;

        Status(String json) { this.json = json; }

        static Status of(String json) {
            for (Status s : values()) if (s.json.equals(json)) return s;
            return DONE;
        }
    }

    /** One thing the agent did. {@code title} is the Live row's text; the rest is what the chat can show on top of it. */
    static final class Step {
        final int index;
        final String kind, title, path;
        final long at;
        /** The whole thinking, message, command or error; null when the title says it all. */
        String text;
        /** A tool's result (command output), clipped; null when none came. */
        String output;
        Integer exit;
        boolean failed;
        /** Ties a tool call to its result; not saved. */
        final String call;
        /** The turn's revision when this step last changed (for sending changes to phones). */
        int rev;

        Step(int index, String kind, String title, String path, String text, long at, String call) {
            this.index = index;
            this.kind = kind;
            this.title = title == null ? "" : title;
            this.path = path;
            this.text = text;
            this.at = at;
            this.call = call;
        }

        /** "web" for web searches and fetches (Live calls them search rows), else the kind. */
        String look() {
            if ("search".equals(kind) && (title.startsWith("Web search:") || title.startsWith("Fetched "))) return "web";
            return kind;
        }
    }

    /** One agent turn. Summary fields are always there; {@link #steps} is null until loaded for a saved turn. */
    static final class Run {
        final String id, key, agent, purpose, label;
        final long startedAt;
        long endedAt;
        Status status = Status.RUNNING;
        List<Step> steps = new ArrayList<>();
        int stepCount, dropped, textChars;
        final Map<String, Integer> counts = new TreeMap<>();
        /** Bumped on every change. */
        int rev;
        /** Steps changed since the chats were last saved. */
        boolean dirty;
        /** The steps were saved once but are no longer kept (older than {@link #KEPT_PER_CHAT} turns in their chat). */
        boolean gone;
        /** The process file this turn's steps were read from or written to (null: not saved yet). */
        String storedIn;

        Run(String id, String key, String agent, String purpose, String label, long startedAt) {
            this.id = id;
            this.key = key;
            this.agent = agent;
            this.purpose = purpose == null ? "" : purpose;
            this.label = label == null ? "" : label;
            this.startedAt = startedAt;
        }

        boolean running() { return status == Status.RUNNING; }

        boolean loaded() { return steps != null; }

        long seconds(long now) { return Math.max(0, ((running() ? now : endedAt) - startedAt) / 1000); }

        /** Adds a step (the Live row {@code kind}/{@code title}/{@code path}); null when the turn has no room left. */
        Step add(String kind, String title, String path, String text, String call, long at) {
            if (steps == null) steps = new ArrayList<>();
            counts.merge(kind, 1, Integer::sum);
            rev++;
            dirty = true;
            if (steps.size() >= MAX_STEPS) { dropped++; return null; }
            Step s = new Step(steps.size(), kind, title, path, null, at, call);
            s.text = budget(clipText(text, STEP_TEXT));
            s.rev = rev;
            steps.add(s);
            stepCount = steps.size();
            return s;
        }

        /** A tool's result: the step it belongs to gets its output, exit code and whether it failed. */
        void result(String call, String output, Integer exit, boolean failed) {
            if (call == null || steps == null) return;
            for (int i = steps.size() - 1; i >= 0; i--) {
                Step s = steps.get(i);
                if (!call.equals(s.call)) continue;
                if (output != null && !output.isBlank()) {
                    if (s.output != null) textChars -= s.output.length();
                    s.output = budget(clipOutput(output, OUTPUT));
                }
                if (exit != null) s.exit = exit;
                s.failed |= failed || (exit != null && exit != 0);
                s.rev = ++rev;
                dirty = true;
                return;
            }
        }

        /** Text within what's left of the turn's {@link #TURN_TEXT}: cut to fit, or null when nothing is left. */
        private String budget(String value) {
            if (value == null) return null;
            int room = TURN_TEXT - textChars;
            if (room < 40) return null;
            String kept = value.length() <= room ? value : value.substring(0, room) + "…";
            textChars += kept.length();
            return kept;
        }

        boolean end(Status how, long at) {
            if (!running()) return false;
            status = how;
            endedAt = Math.max(startedAt, at);
            rev++;
            dirty = true;
            return true;
        }

        int total() { return stepCount + dropped; }

        // ── JSON ──────────────────────────────────────────────────────────

        /** The summary: everything but the steps. */
        void summary(StringBuilder b) {
            b.append("{\"id\":").append(Conversations.quote(id)).append(",\"agent\":").append(Conversations.quote(agent))
                    .append(",\"key\":").append(Conversations.quote(key))
                    .append(",\"purpose\":").append(Conversations.quote(purpose)).append(",\"label\":").append(Conversations.quote(label))
                    .append(",\"startedAt\":").append(startedAt).append(",\"endedAt\":").append(endedAt)
                    .append(",\"status\":").append(Conversations.quote(status.json)).append(",\"steps\":").append(stepCount)
                    .append(",\"dropped\":").append(dropped).append(",\"kept\":").append(!gone).append(",\"counts\":{");
            boolean first = true;
            for (var e : counts.entrySet()) {
                if (!first) b.append(',');
                b.append(Conversations.quote(e.getKey())).append(':').append(e.getValue());
                first = false;
            }
            b.append("}}");
        }

        String summaryJson() {
            StringBuilder b = new StringBuilder();
            summary(b);
            return b.toString();
        }

        static void step(StringBuilder b, Step s) {
            b.append("{\"i\":").append(s.index).append(",\"kind\":").append(Conversations.quote(s.kind)).append(",\"at\":").append(s.at)
                    .append(",\"title\":").append(Conversations.quote(s.title));
            if (s.text != null) b.append(",\"text\":").append(Conversations.quote(s.text));
            if (s.path != null) b.append(",\"path\":").append(Conversations.quote(s.path));
            if (s.output != null) b.append(",\"output\":").append(Conversations.quote(s.output));
            if (s.exit != null) b.append(",\"exit\":").append(s.exit);
            if (s.failed) b.append(",\"failed\":true");
            b.append('}');
        }

        /** One saved line: the id first (so a reader can find it without parsing the rest), then the summary and steps. */
        String line() {
            StringBuilder b = new StringBuilder("{\"id\":").append(Conversations.quote(id)).append(",\"summary\":");
            summary(b);
            b.append(",\"steps\":[");
            if (steps != null) for (int i = 0; i < steps.size(); i++) {
                if (i > 0) b.append(',');
                step(b, steps.get(i));
            }
            return b.append("]}").toString();
        }

        /** A turn from its summary object (steps not loaded); null when it isn't one. */
        static Run fromSummary(Object o) {
            String id = Json.str(o, "id");
            if (id == null || id.isBlank()) return null;
            Double started = Json.num(o, "startedAt"), ended = Json.num(o, "endedAt"), steps = Json.num(o, "steps"), dropped = Json.num(o, "dropped");
            Run r = new Run(id, Json.strOr(o, "", "key"), Json.strOr(o, "", "agent"), Json.strOr(o, "", "purpose"), Json.strOr(o, "", "label"),
                    started == null ? 0 : started.longValue());
            r.endedAt = ended == null ? r.startedAt : ended.longValue();
            r.status = Status.of(Json.strOr(o, "done", "status"));
            // A saved turn that was still running when Pointbridge went away never finished.
            if (r.status == Status.RUNNING) r.status = Status.STOPPED;
            r.stepCount = steps == null ? 0 : steps.intValue();
            r.dropped = dropped == null ? 0 : dropped.intValue();
            r.gone = Boolean.FALSE.equals(Json.at(o, "kept"));
            Map<String, Object> counts = Json.map(o, "counts");
            if (counts != null) for (var e : counts.entrySet()) if (e.getValue() instanceof Number n) r.counts.put(e.getKey(), n.intValue());
            r.steps = null;
            return r;
        }

        /** Reads the steps of a saved line into this turn. */
        void readSteps(Object line) {
            List<Step> out = new ArrayList<>();
            int chars = 0;
            for (Object o : Json.list(line, "steps")) {
                Double at = Json.num(o, "at"), exit = Json.num(o, "exit");
                Step s = new Step(out.size(), Json.strOr(o, "read", "kind"), Json.strOr(o, "", "title"), Json.str(o, "path"), Json.str(o, "text"),
                        at == null ? 0 : at.longValue(), null);
                s.output = Json.str(o, "output");
                s.exit = exit == null ? null : exit.intValue();
                s.failed = Boolean.TRUE.equals(Json.at(o, "failed"));
                chars += (s.text == null ? 0 : s.text.length()) + (s.output == null ? 0 : s.output.length());
                out.add(s);
            }
            steps = out;
            stepCount = out.size();
            textChars = chars;
            gone = false;
        }
    }

    static String clipText(String text, int max) {
        if (text == null) return null;
        String t = text.strip();
        if (t.isEmpty()) return null;
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    /** Output keeps its end (where errors and results usually are) when it's too long. */
    static String clipOutput(String text, int max) {
        String t = text.stripTrailing();
        if (t.length() <= max) return t;
        return "…" + t.substring(t.length() - max);
    }

    /** "12s", "1m 12s", "1h 3m". */
    static String duration(long seconds) {
        if (seconds < 60) return seconds + "s";
        if (seconds < 3600) return seconds / 60 + "m " + seconds % 60 + "s";
        return seconds / 3600 + "h " + seconds / 60 % 60 + "m";
    }

    // ── The session's turns ───────────────────────────────────────────────

    /**
     * Turns started in this session, by id: the runner starts, feeds and ends them (through the UI thread), and posting
     * a message takes the ones it belongs to. Old finished turns are forgotten here once there are many; the messages
     * holding them keep them.
     */
    static final class Book {
        static final int KEEP = 600;
        private final LinkedHashMap<String, Run> runs = new LinkedHashMap<>();
        private final Set<String> attached = new HashSet<>();

        Run start(String id, String key, String agent, String purpose, String label, long at) {
            Run r = new Run(id, key, agent, purpose, label, at);
            runs.put(id, r);
            prune();
            return r;
        }

        Run get(String id) { return id == null ? null : runs.get(id); }

        Step step(String id, String kind, String title, String path, String text, String call, long at) {
            Run r = runs.get(id);
            return r == null ? null : r.add(kind, title, path, text, call, at);
        }

        void result(String id, String call, String output, Integer exit, boolean failed) {
            Run r = runs.get(id);
            if (r != null) r.result(call, output, exit, failed);
        }

        void end(String id, Status status, long at) {
            Run r = runs.get(id);
            if (r != null) r.end(status, at);
        }

        /** The turns a message is about to hold, in the order given (unknown ids are skipped). */
        List<Run> take(List<String> ids) {
            if (ids == null || ids.isEmpty()) return List.of();
            List<Run> out = new ArrayList<>();
            for (String id : ids) {
                Run r = runs.get(id);
                if (r != null && !out.contains(r)) { out.add(r); attached.add(id); }
            }
            return out;
        }

        boolean attached(Run r) { return attached.contains(r.id); }

        /** Running turns for the chat {@code key} ({@code resolve} maps a turn's chat to where its messages go). */
        List<Run> live(String key, java.util.function.UnaryOperator<String> resolve) {
            List<Run> out = new ArrayList<>();
            for (Run r : runs.values()) if (r.running() && !attached.contains(r.id) && key.equals(resolve.apply(r.key))) out.add(r);
            return out;
        }

        Collection<Run> all() { return Collections.unmodifiableCollection(runs.values()); }

        boolean anyRunning() {
            for (Run r : runs.values()) if (r.running()) return true;
            return false;
        }

        void clear() {
            runs.clear();
            attached.clear();
        }

        private void prune() {
            if (runs.size() <= KEEP) return;
            Iterator<Run> it = runs.values().iterator();
            while (runs.size() > KEEP && it.hasNext()) {
                Run r = it.next();
                if (r.running()) continue;
                it.remove();
                attached.remove(r.id);
            }
        }
    }

    // ── Saving ────────────────────────────────────────────────────────────

    static Path folder(Path chats) { return chats.resolve("processes"); }

    /**
     * Writes the process file of every thread whose turns changed, keeping steps for the newest {@link #KEPT_PER_CHAT}
     * turns, and deletes the files of threads that no longer exist. Turns whose steps aren't loaded are copied from
     * wherever they were saved before.
     */
    static void save(Path chats, Map<String, Conversations.Thread> threads) throws IOException {
        Path dir = folder(chats);
        Map<String, String> index = null;
        Set<String> names = new HashSet<>();
        for (Conversations.Thread thread : threads.values()) {
            String name = Conversations.fileName(thread.key);
            List<Run> held = new ArrayList<>();
            for (Conversations.Message m : thread.messages) for (Run r : m.processes()) if (!r.running()) held.add(r);
            if (held.isEmpty()) continue;
            names.add(name);
            boolean changed = false;
            for (Run r : held) if (r.dirty || !name.equals(r.storedIn)) { changed = true; break; }
            if (!changed && Files.exists(dir.resolve(name))) continue;
            if (index == null) {
                index = new HashMap<>();
                Files.createDirectories(dir);
            }
            Map<String, String> lines = index;
            List<String> out = new ArrayList<>();
            int keepFrom = Math.max(0, held.size() - KEPT_PER_CHAT);
            for (int i = 0; i < held.size(); i++) {
                Run r = held.get(i);
                if (i < keepFrom) { r.gone = true; r.steps = null; continue; }
                if (r.loaded()) {
                    out.add(r.line());
                } else {
                    if (lines.isEmpty()) readAll(dir, lines);
                    String line = lines.get(r.id);
                    if (line != null) out.add(line); else r.gone = true;
                }
            }
            Path file = dir.resolve(name), temp = dir.resolve(name + ".tmp");
            try (Writer w = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                for (String line : out) w.write(line + "\n");
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            for (Run r : held) { r.dirty = false; r.storedIn = name; }
        }
        if (!Files.isDirectory(dir)) return;
        try (var existing = Files.list(dir)) {
            for (Path file : existing.filter(f -> f.getFileName().toString().endsWith(".jsonl")).toList())
                if (!names.contains(file.getFileName().toString())) Files.deleteIfExists(file);
        }
    }

    /** Every saved line in the folder by turn id (only the id is read up front). */
    private static void readAll(Path dir, Map<String, String> into) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (var files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".jsonl")).toList()) {
                try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        String id = idOf(line);
                        if (id != null) into.putIfAbsent(id, line);
                    }
                }
            }
        }
    }

    private static String idOf(String line) {
        if (!line.startsWith("{\"id\":\"")) return null;
        int end = line.indexOf('"', 7);
        return end < 0 ? null : line.substring(7, end);
    }

    /**
     * Loads a saved turn's steps: from its own chat's file first, then any other (a chat folded into another). Returns
     * false when they're not kept any more.
     */
    static boolean loadSteps(Path chats, String key, Run run) {
        if (run.loaded()) return true;
        if (run.gone) return false;
        Path dir = folder(chats);
        List<Path> order = new ArrayList<>();
        if (run.storedIn != null) order.add(dir.resolve(run.storedIn));
        if (key != null) order.add(dir.resolve(Conversations.fileName(key)));
        if (Files.isDirectory(dir)) try (var files = Files.list(dir)) {
            files.filter(f -> f.getFileName().toString().endsWith(".jsonl")).sorted().forEach(f -> { if (!order.contains(f)) order.add(f); });
        } catch (IOException ignored) {
            // fall through with what we have
        }
        String prefix = "{\"id\":" + Conversations.quote(run.id) + ",";
        for (Path file : order) {
            if (!Files.exists(file)) continue;
            try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.startsWith(prefix)) continue;
                    Object parsed = Json.parse(line);
                    run.readSteps(parsed);
                    run.storedIn = file.getFileName().toString();
                    run.dirty = false;
                    return true;
                }
            } catch (IOException | RuntimeException ignored) {
                // an unreadable file: try the next
            }
        }
        run.gone = true;
        return false;
    }
}
