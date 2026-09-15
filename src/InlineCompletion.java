import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Inline AI completion: grey text after the caret that Tab accepts, from a fill-in-the-middle code model running in
 * Ollama on this machine (NATIVE.md, AI completion). The editor tells the {@link Controller} about edits and caret moves;
 * after a short pause it sends the text around the caret, streams the answer, stops reading as soon as it has enough,
 * and shapes it into a suggestion ({@link #shape}). Nothing is sent while the editor isn't focused, and no request is
 * made while the user keeps typing: every keystroke cancels the one in flight.
 */
final class InlineCompletion {
    static final String DEFAULT_MODEL = "qwen2.5-coder:3b-base", QUALITY_MODEL = "qwen2.5-coder:7b-base";
    static final double DEBOUNCE = .2;
    static final int PREFIX_CHARS = 3500, SUFFIX_CHARS = 1500, CONTEXT_CHARS = 900;
    static final int[] LINE_CHOICES = {1, 4, 8};
    private static final String[] STOPS = {"<|endoftext|>", "<|fim_pad|>", "<|file_sep|>", "<|fim_prefix|>", "<|fim_suffix|>", "<|fim_middle|>", "<|repo_name|>"};

    private InlineCompletion() {}

    /** Where the suggestion belongs: a tab's document at one version with the caret at line:col. */
    record Anchor(long tab, int version, int line, int col) {}

    /** What is sent: the model, the text before and after the caret, and what shaping needs to know about the caret's line. */
    record Request(String model, String prefix, String suffix, int maxLines, String lineBefore, String lineSuffix, List<String> nextLines) {}

    /** A suggestion shown at {@code at}. */
    record Suggestion(Anchor at, String text) {}

    /** Sends a request and reports the answer so far ({@code partial}) and when it's done; cancelling closes the stream. */
    interface Transport {
        Call start(Request request, Consumer<String> partial, Consumer<String> done, Consumer<String> failed);
    }

    /** An answer in flight. */
    static final class Call {
        private volatile boolean cancelled;
        private volatile HttpURLConnection connection;

        void cancel() {
            cancelled = true;
            HttpURLConnection c = connection;
            if (c != null) c.disconnect();
        }

        boolean cancelled() { return cancelled; }
    }

    // ── Ollama ────────────────────────────────────────────────────────────

    /** The Ollama server: {@code OLLAMA_HOST} when set, else the local default. */
    static String base() {
        String host = System.getenv("OLLAMA_HOST");
        if (host == null || host.isBlank()) return "http://127.0.0.1:11434";
        host = host.strip();
        if (!host.startsWith("http")) host = "http://" + host;
        return host.endsWith("/") ? host.substring(0, host.length() - 1) : host;
    }

    private static volatile List<String> models = List.of();
    private static volatile boolean reachable;
    private static volatile double checkedAt = -1e9;
    private static volatile boolean checking;

    /** Code models Ollama has pulled (fill-in-the-middle capable ones first); empty until the first check or when it isn't running. */
    static List<String> models() { return models; }

    static boolean reachable() { return reachable; }

    /** Pretends Ollama answered with these models (the smoke render, which never reaches outside). */
    static void assumeModels(List<String> names) {
        models = List.copyOf(names);
        reachable = true;
        checkedAt = 1e18;
    }

    /** Refreshes {@link #models} in the background when the last check is older than {@code maxAge} seconds; {@code done} runs after. */
    static void refresh(double now, double maxAge, String server, Runnable done) {
        if (checking || now - checkedAt < maxAge) return;
        checking = true;
        checkedAt = now;
        Thread.ofVirtual().name("pointbridge-ollama-models").start(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) URI.create(server + "/api/tags").toURL().openConnection();
                c.setConnectTimeout(800);
                c.setReadTimeout(1500);
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                String body = new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                models = codeModels(body);
                reachable = true;
            } catch (Exception e) {
                reachable = false;
                models = List.of();
            } finally {
                checking = false;
                if (done != null) done.run();
            }
        });
    }

    /** Model names from an {@code /api/tags} answer: coder models only, the default first. */
    static List<String> codeModels(String tagsJson) {
        List<String> out = new ArrayList<>();
        for (Object m : Json.list(Json.parse(tagsJson), "models")) {
            String name = Json.str(m, "name");
            if (name == null) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("coder") || lower.contains("code") || lower.contains("starcoder") || lower.contains("codestral")) out.add(name);
        }
        out.sort(Comparator.comparing((String n) -> !n.equals(DEFAULT_MODEL)).thenComparing(n -> !n.equals(QUALITY_MODEL)).thenComparing(n -> n));
        return List.copyOf(out);
    }

    /** "Qwen 2.5 Coder 3B" for "qwen2.5-coder:3b-base"; other names as given. */
    static String label(String model) {
        if (model == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("qwen([\\d.]+)-coder:([\\d.]+)b.*").matcher(model);
        if (m.matches()) return "Qwen " + m.group(1) + " Coder " + m.group(2) + "B";
        return model;
    }

    /** A short name for a segmented control: "Coder 3B" for "qwen2.5-coder:3b-base", else the name without its tag. */
    static String shortLabel(String model) {
        if (model == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(".*coder:([\\d.]+)b.*").matcher(model);
        if (m.matches()) return "Coder " + m.group(1) + "B";
        int colon = model.indexOf(':');
        return colon > 0 ? model.substring(0, colon) : model;
    }

    /** The real transport: Ollama's {@code /api/generate} with prompt and suffix (fill in the middle), streamed. */
    static Transport ollama(String server) {
        return (request, partial, done, failed) -> {
            Call call = new Call();
            Thread.ofVirtual().name("pointbridge-inline-completion").start(() -> {
                StringBuilder text = new StringBuilder();
                try {
                    HttpURLConnection c = (HttpURLConnection) URI.create(server + "/api/generate").toURL().openConnection();
                    call.connection = c;
                    if (call.cancelled) return;
                    c.setConnectTimeout(1000);
                    c.setReadTimeout(20_000);
                    c.setDoOutput(true);
                    c.setRequestMethod("POST");
                    c.setRequestProperty("Content-Type", "application/json");
                    String body = Json.write(body(request));
                    try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
                    int code = c.getResponseCode();
                    if (code != 200) {
                        String err = new String(c.getErrorStream() == null ? new byte[0] : c.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
                        throw new IOException(Json.strOr(Json.parse(err), "HTTP " + code, "error"));
                    }
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while (!call.cancelled && (line = r.readLine()) != null) {
                            Object event = Json.parse(line);
                            String piece = Json.str(event, "response");
                            if (piece != null && !piece.isEmpty()) {
                                text.append(piece);
                                if (enough(text.toString(), request.maxLines(), !request.lineSuffix().isBlank())) break;
                                partial.accept(text.toString());
                            }
                            if (Json.bool(event, "done")) break;
                        }
                    }
                    c.disconnect();
                    if (!call.cancelled) done.accept(text.toString());
                } catch (Exception e) {
                    if (!call.cancelled) failed.accept(e.getMessage() == null ? e.toString() : e.getMessage());
                }
            });
            return call;
        };
    }

    /** The {@code /api/generate} body: fill in the middle, streamed, near-greedy, kept loaded for 10 minutes so the GPU can sleep after. */
    static Map<String, Object> body(Request request) {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", 0.1);
        options.put("top_p", 0.9);
        options.put("num_predict", 48 + request.maxLines() * 32);
        options.put("stop", List.of(STOPS));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.model());
        body.put("prompt", request.prefix());
        body.put("suffix", request.suffix());
        body.put("stream", true);
        body.put("keep_alive", "10m");
        body.put("options", options);
        return body;
    }

    // ── Requests ──────────────────────────────────────────────────────────

    /**
     * The request for a caret at {@code cursor} in {@code text}: up to {@link #PREFIX_CHARS} before and
     * {@link #SUFFIX_CHARS} after, whole lines, with a short comment header naming the file and the project types the
     * nearby code uses (so the model sees their members), kept under {@link #CONTEXT_CHARS}.
     */
    static Request request(String model, int maxLines, Syntax.Lang lang, String relativePath, String text, int cursor, SymbolIndex.GroupView group) {
        int from = Math.max(0, cursor - PREFIX_CHARS);
        if (from > 0) {
            int nl = text.indexOf('\n', from);
            from = nl < 0 || nl >= cursor ? from : nl + 1;
        }
        int to = Math.min(text.length(), cursor + SUFFIX_CHARS);
        if (to < text.length()) {
            int nl = text.lastIndexOf('\n', to);
            to = nl <= cursor ? to : nl;
        }
        String before = text.substring(from, cursor), after = text.substring(cursor, to);
        String comment = lang == Syntax.Lang.PYTHON || lang == Syntax.Lang.SHELL || lang == Syntax.Lang.YAML || lang == Syntax.Lang.TOML ? "# " : "// ";
        StringBuilder header = new StringBuilder();
        if (relativePath != null) header.append(comment).append("Path: ").append(relativePath).append('\n');
        if (from > 0) {
            // The window starts below the imports: keep them, they tell the model which types are in play.
            StringBuilder imports = new StringBuilder();
            for (String l : text.substring(0, from).split("\n")) if (l.startsWith("import ") || l.startsWith("package ")) imports.append(l).append('\n');
            if (imports.length() < 1500) header.append(imports);
        }
        String related = related(group, text.substring(Math.max(from, cursor - 2000), cursor), text, comment);
        if (!related.isEmpty()) header.append(related);
        int lineStart = text.lastIndexOf('\n', Math.max(0, cursor - 1)) + 1;
        if (cursor == 0) lineStart = 0;
        int lineEnd = text.indexOf('\n', cursor);
        if (lineEnd < 0) lineEnd = text.length();
        List<String> next = new ArrayList<>();
        int p = lineEnd + 1;
        while (p <= text.length() && next.size() < 8 && lineEnd < text.length()) {
            int e = text.indexOf('\n', p);
            if (e < 0) e = text.length();
            next.add(text.substring(p, e));
            if (e >= text.length()) break;
            p = e + 1;
        }
        return new Request(model, header + before, after, maxLines, text.substring(lineStart, cursor), text.substring(cursor, lineEnd), next);
    }

    /** One comment line per project type the code before the caret names but doesn't declare: its members, briefly. */
    static String related(SymbolIndex.GroupView group, String nearby, String whole, String comment) {
        if (group == null || group.typesByName().isEmpty()) return "";
        LinkedHashSet<String> names = new LinkedHashSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b[A-Z][A-Za-z0-9_]{2,}\\b").matcher(nearby);
        List<String> found = new ArrayList<>();
        while (m.find()) found.add(m.group());
        Collections.reverse(found); // nearest first
        for (String n : found) if (group.typesByName().containsKey(n) && !whole.contains("class " + n + " ") && !whole.contains("interface " + n + " ")) names.add(n);
        StringBuilder out = new StringBuilder();
        for (String n : names) {
            List<SymbolIndex.Symbol> members = group.membersByType().getOrDefault(n, List.of());
            if (members.isEmpty()) continue;
            StringBuilder line = new StringBuilder(comment).append(n).append(": ");
            int count = 0;
            for (SymbolIndex.Symbol s : members) {
                if (s.isPrivate() || count >= 12) continue;
                String sig = (s.type() == null ? "" : simple(s.type()) + " ") + s.name() + (s.params() == null ? "" : s.params());
                if (line.length() + sig.length() > 220) break;
                line.append(count++ == 0 ? "" : "; ").append(sig);
            }
            if (count == 0) continue;
            if (out.length() + line.length() > CONTEXT_CHARS) break;
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static String simple(String type) {
        String t = type.strip();
        int lt = t.indexOf('<');
        String base = lt < 0 ? t : t.substring(0, lt);
        return base.substring(base.lastIndexOf('.') + 1) + (lt < 0 ? "" : t.substring(lt));
    }

    // ── Shaping ───────────────────────────────────────────────────────────

    /** True once the streamed answer can't change what would be shown: enough lines, a block closed, or one line when the caret's line continues. */
    static boolean enough(String raw, int maxLines, boolean singleLine) {
        int lines = 0, depth = 0;
        boolean started = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\n') {
                if (singleLine && started) return true;
                if (started) lines++;
                if (lines >= maxLines) return true;
            } else if (!Character.isWhitespace(c)) started = true;
            if (c == '{' || c == '(' || c == '[') depth++;
            else if (c == '}' || c == ')' || c == ']') { if (--depth < 0) return true; }
            if (raw.startsWith("<|", i)) return true;
        }
        return false;
    }

    /**
     * What to show for the model's raw answer, or "" for nothing: cut at special tokens; at most {@code maxLines} lines;
     * stopped before a bracket that closes a block the caret is already inside; one line when the rest of the caret's
     * line isn't just closing brackets or punctuation; without the part the line's rest already has; and dropped when it
     * only repeats the lines that follow or holds nothing but whitespace.
     */
    static String shape(String raw, int maxLines, String lineBefore, String lineSuffix, List<String> nextLines) {
        if (raw == null) return "";
        String text = raw.replace("\r", "");
        int special = text.indexOf("<|");
        if (special >= 0) text = text.substring(0, special);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 32 && c != '\n' && c != '\t') return "";
        }
        String rest = lineSuffix == null ? "" : lineSuffix;
        boolean midLine = !rest.isBlank();
        if (midLine && !rest.strip().chars().allMatch(c -> ")]}>;,\"'`".indexOf(c) >= 0)) return "";

        // Cut where the model closes a block that began before the caret.
        int depth = 0;
        int cut = text.length();
        boolean inString = false;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\') { i++; continue; }
                if (c == quote) inString = false;
                continue;
            }
            if (c == '"' || c == '\'') { inString = true; quote = c; continue; }
            if (c == '{' || c == '(' || c == '[') depth++;
            else if (c == '}' || c == ')' || c == ']') {
                if (--depth < 0) {
                    // A closer ending the caret's own line is fine when the line's rest doesn't already close it.
                    int lineStart = text.lastIndexOf('\n', i - 1) + 1;
                    boolean firstLine = text.lastIndexOf('\n', i) < 0;
                    if (firstLine && !midLine && !text.substring(lineStart, i).isBlank()) { depth = 0; continue; }
                    cut = text.substring(lineStart, i).isBlank() ? lineStart : i;
                    break;
                }
            }
        }
        text = text.substring(0, cut);

        String[] lines = text.split("\n", -1);
        int keep = Math.min(lines.length, midLine ? 1 : Math.max(1, maxLines) + (lines[0].isEmpty() ? 1 : 0));
        List<String> kept = new ArrayList<>(Arrays.asList(lines).subList(0, keep));
        while (kept.size() > 1 && kept.getLast().isBlank()) kept.removeLast();
        String first = kept.getFirst();
        if (midLine) {
            // "foo)" before a line that already ends in ")" becomes "foo".
            String closers = rest.strip();
            for (int k = Math.min(closers.length(), first.length()); k > 0; k--) {
                if (first.endsWith(closers.substring(0, k))) { first = first.substring(0, first.length() - k); break; }
            }
            first = first.stripTrailing();
            kept.set(0, first);
        }
        // Lines after the first that only repeat what follows the caret add nothing.
        if (kept.size() > 1 && nextLines != null) {
            int same = 0;
            for (int i = 1; i < kept.size() && i - 1 < nextLines.size(); i++) if (!kept.get(i).isBlank() && kept.get(i).strip().equals(nextLines.get(i - 1).strip())) same++;
            if (same > 0 && same >= kept.subList(1, kept.size()).stream().filter(l -> !l.isBlank()).count()) {
                kept = new ArrayList<>(kept.subList(0, 1));
            }
        }
        String result = String.join("\n", kept);
        if (kept.size() == 1) result = result.stripTrailing();
        if (result.isBlank()) return "";
        if (lineBefore != null && lineBefore.isBlank() && kept.size() == 1 && result.strip().equals(nextLines == null || nextLines.isEmpty() ? null : nextLines.getFirst().strip())) return "";
        return result;
    }

    /** The next word of a suggestion for Ctrl+Right: leading spaces, then a run of identifier characters or of one other character. */
    static String nextWord(String suggestion) {
        int i = 0;
        while (i < suggestion.length() && (suggestion.charAt(i) == ' ' || suggestion.charAt(i) == '\t')) i++;
        if (i < suggestion.length() && suggestion.charAt(i) == '\n') {
            i++;
            while (i < suggestion.length() && (suggestion.charAt(i) == ' ' || suggestion.charAt(i) == '\t')) i++;
            return suggestion.substring(0, i);
        }
        if (i < suggestion.length() && Character.isJavaIdentifierPart(suggestion.charAt(i))) {
            while (i < suggestion.length() && Character.isJavaIdentifierPart(suggestion.charAt(i))) i++;
        } else if (i < suggestion.length()) {
            i++;
        }
        return suggestion.substring(0, i);
    }

    // ── Controller ────────────────────────────────────────────────────────

    /**
     * Timing and state for one editor: schedules a request {@link #DEBOUNCE} seconds after the last edit, cancels on any
     * key, keeps the suggestion only while the document and caret are where it was made for, and accepts it whole or a
     * word at a time. All calls happen on the UI thread; answers come back through {@code post}.
     */
    static final class Controller {
        private final Executor post;
        private Transport transport;
        private Anchor dueFor;
        private double dueAt = -1;
        private Call call;
        private Anchor callFor;
        private Suggestion shown;
        private String lastError;
        private int requests;
        private final Runnable changed;

        Controller(Transport transport, Executor post, Runnable changed) {
            this.transport = transport;
            this.post = post;
            this.changed = changed == null ? () -> { } : changed;
        }

        void transport(Transport t) { this.transport = t; }

        /** The document changed at {@code at}: forget the suggestion and ask again after a pause when {@code eligible}. */
        void edited(Anchor at, double now, boolean eligible) {
            cancel();
            shown = null;
            dueFor = eligible ? at : null;
            dueAt = eligible ? now + DEBOUNCE : -1;
        }

        /** The caret moved or the editor lost focus: nothing is shown or asked for until the next edit. */
        void dismiss() {
            cancel();
            shown = null;
            dueFor = null;
            dueAt = -1;
        }

        private void cancel() {
            if (call != null) call.cancel();
            call = null;
            callFor = null;
        }

        /**
         * Called each frame with where the caret is now: starts the request when it's due and nothing moved, drops a
         * suggestion that no longer fits. Returns when the next frame is needed for this (-1: not needed).
         */
        double tick(Anchor now, double time, boolean eligible, Supplier<Request> build) {
            if (shown != null && !shown.at().equals(now)) shown = null;
            if (call != null && (callFor == null || !callFor.equals(now) || !eligible)) cancel();
            if (dueFor == null) return -1;
            if (!eligible || !dueFor.equals(now)) { dueFor = null; dueAt = -1; return -1; }
            if (time < dueAt) return dueAt;
            Anchor at = dueFor;
            dueFor = null;
            dueAt = -1;
            Request request = build.get();
            if (request == null) return -1;
            requests++;
            Call[] self = new Call[1];
            self[0] = transport.start(request,
                    partial -> post.execute(() -> {
                        if (call != self[0]) return;
                        // Show whole lines as soon as they're complete; the finished answer replaces them.
                        int lastBreak = partial.lastIndexOf('\n');
                        if (lastBreak <= firstNonBlank(partial)) return;
                        String s = shape(partial.substring(0, lastBreak), request.maxLines(), request.lineBefore(), request.lineSuffix(), request.nextLines());
                        if (!s.isEmpty()) { shown = new Suggestion(at, s); changed.run(); }
                    }),
                    done -> post.execute(() -> {
                        if (call != self[0]) return;
                        call = null;
                        callFor = null;
                        lastError = null;
                        String s = shape(done, request.maxLines(), request.lineBefore(), request.lineSuffix(), request.nextLines());
                        shown = s.isEmpty() ? null : new Suggestion(at, s);
                        changed.run();
                    }),
                    error -> post.execute(() -> {
                        if (call != self[0]) return;
                        call = null;
                        callFor = null;
                        lastError = error;
                        changed.run();
                    }));
            call = self[0];
            callFor = at;
            return -1;
        }

        private static int firstNonBlank(String s) {
            int i = 0;
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
            return i;
        }

        Suggestion suggestion() { return shown; }

        /** Shows a suggestion without asking the model (the smoke render and tests). */
        void show(Suggestion s) {
            cancel();
            shown = s;
        }

        boolean working() { return call != null; }

        boolean due() { return dueFor != null; }

        String lastError() { return lastError; }

        int requests() { return requests; }

        /** Takes the whole suggestion (the caller inserts it); nothing is asked until the next edit. */
        String acceptAll() {
            Suggestion s = shown;
            shown = null;
            return s == null ? null : s.text();
        }

        /**
         * Takes the suggestion's next word; the rest stays shown for the caret after it, as if typed. {@code after} is
         * the anchor once the word is inserted.
         */
        String acceptWord(java.util.function.Function<String, Anchor> after) {
            Suggestion s = shown;
            if (s == null) return null;
            String word = nextWord(s.text());
            if (word.isEmpty()) return null;
            String rest = s.text().substring(word.length());
            Anchor next = after.apply(word);
            shown = rest.isBlank() || next == null ? null : new Suggestion(next, rest);
            return word;
        }
    }

    /** The project-relative path for the header comment, or the file name. */
    static String relative(Path root, Path file) {
        if (file == null) return null;
        try {
            if (root != null && file.startsWith(root)) return root.relativize(file).toString().replace('\\', '/');
        } catch (IllegalArgumentException ignored) {
            // different roots
        }
        return file.getFileName().toString();
    }
}
