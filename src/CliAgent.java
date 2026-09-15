import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Headless agent turns: Claude Code ({@code claude -p --output-format stream-json}), Codex ({@code codex exec --json}),
 * opencode ({@code opencode run --format json}) and Qwen Code ({@code qwen -o stream-json}). Parses their event streams
 * into activity rows, enforces an output cap, and tells usage limits apart from other failures so the
 * runner can hand the turn to a teammate on another provider. Each agent's model, effort and extra arguments are
 * passed on its command line.
 */
final class CliAgent implements AgentBackend {
    /** Wall-clock limit for an agent turn in seconds; 0 means none. Agents run as long as they need: Stop and Force Stop end a turn. */
    static final long TIMEOUT_SECONDS = 0;
    /**
     * A runaway guard, not a size limit on real work: stream-json repeats every file an agent reads and every command's
     * output, so a long turn passes a few megabytes. Lines are handled one at a time and only trimmed copies are kept.
     */
    static final long OUTPUT_CAP = 256_000_000;
    static final int STDERR_TAIL = 4096;

    private static final Pattern LIMIT = Pattern.compile(
            "usage limit|rate[ _-]?limit|quota|\\b429\\b|session limit|try again later|too many requests|limit reached|hit your limit|reached your limit|out of credits|credit balance is too low|resets? at",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SHELL_BARE = Pattern.compile("^(?:\\S*/)?(?:bash|sh|zsh)\\s+-l?c\\s+([^'\"\\s]+)\\s*$");
    private static final Pattern SHELL_WRAPPER = Pattern.compile("^(?:\\S*/)?(?:bash|sh|zsh)\\s+-l?c\\s+(['\"])(.*)\\1\\s*$", Pattern.DOTALL);

    /** opencode config for read-only turns: the edit tools (write, edit, patch) and the shell are denied, so they are not offered. */
    static final String OPENCODE_READ_ONLY = "{\"snapshot\":false,\"permission\":{\"edit\":\"deny\",\"bash\":\"deny\"}}";

    /** Executable per provider id; missing entries run the provider id itself. */
    private final Map<String, String> executables;

    /**
     * Chat and work turns keep their CLI running between turns ({@link LiveSession}) where the CLI can take input while it
     * works: Claude Code. Set POINTBRIDGE_LIVE_SESSIONS=off to run every turn as its own process, as before.
     */
    static volatile boolean liveSessions = !"off".equalsIgnoreCase(System.getenv("POINTBRIDGE_LIVE_SESSIONS"));
    /** A live CLI nobody has talked to for this long is closed (its session stays resumable). */
    static volatile long liveIdleMillis = 10 * 60_000;
    /** At most this many live CLIs wait idle at once (each holds a few hundred MB); the longest idle closes first. */
    static volatile int liveIdleMax = 3;
    /** Live CLIs by agent id. */
    private final Map<String, LiveSession> live = new ConcurrentHashMap<>();
    /** One-shot turns running now, by agent id, so an interrupt can end them as an interruption. */
    private final Map<String, Once> once = new ConcurrentHashMap<>();

    /** A one-shot turn's process, and whether the user interrupted it. */
    private record Once(Process process, AtomicBoolean interrupted) {}

    /**
     * Claude Code sends empty thinking blocks in stream-json unless asked for summaries with --thinking-display (not in
     * its --help); a CLI too old to know the flag refuses it, and then it's left off for the rest of the session.
     */
    static volatile boolean claudeThinkingDisplay = true;
    private static volatile Boolean codexSummaryConfigured;

    CliAgent() { this(Map.of()); }

    /** Executables are overridable so tests can drive the process plumbing with stand-in scripts. */
    CliAgent(String claudeExe, String codexExe) { this(Map.of("claude", claudeExe, "codex", codexExe)); }

    CliAgent(Map<String, String> executables) {
        this.executables = Map.copyOf(executables);
        // Stand-in executables are tests, most of which read one prompt and exit: they opt in with withLiveSessions.
        this.useLive = executables.isEmpty();
    }

    /** Whether chat and work turns use live CLIs here (real CLIs do; tests with stand-ins choose). */
    private volatile boolean useLive;

    CliAgent withLiveSessions(boolean on) {
        useLive = on;
        return this;
    }

    // ── Command lines ─────────────────────────────────────────────────────

    private static String model(Turn turn) { return turn.agent().model() == null ? "" : turn.agent().model().strip(); }

    /** Effort levels from least to most, as the CLIs name them. */
    static final List<String> LEVELS = List.of("low", "medium", "high", "xhigh", "max", "ultracode");

    /** The most a coordination turn (meeting, plan, report, routing) thinks: those are short, and max there cost minutes per turn. */
    static final String COORDINATION_EFFORT = "medium";

    /**
     * The effort a turn runs at: the agent's when its CLI offers it (a value from another provider is ignored). Coordination
     * turns run at most at {@link #COORDINATION_EFFORT}, so an agent set to max or ultracode only thinks that hard when it
     * works; with no effort set they get it too where the CLI takes it for every model (Claude except Haiku, Codex), since
     * a CLI's own default may be higher. Ultracode's workflows therefore only ever start in work and chat turns.
     */
    static String effort(Turn turn) {
        String effort = turn.agent().effort().strip();
        Providers.Provider provider = Providers.byId(turn.agent().provider());
        if (provider == null) return "";
        String own = !effort.isEmpty() && provider.hasEffort(effort) ? effort : "";
        if (!turn.purpose().coordination() || provider.efforts().stream().noneMatch(c -> c.value().equals(COORDINATION_EFFORT))) return own;
        if (own.isEmpty()) {
            boolean everyModel = "codex".equals(provider.id()) || ("claude".equals(provider.id()) && !model(turn).toLowerCase(Locale.ROOT).contains("haiku"));
            return everyModel ? COORDINATION_EFFORT : "";
        }
        return LEVELS.indexOf(own) > LEVELS.indexOf(COORDINATION_EFFORT) ? COORDINATION_EFFORT : own;
    }

    /** CLIs whose sessions a later turn continues: Claude Code (--resume) and opencode (--session). Codex's `exec resume` takes no --sandbox or -C, so a read-only turn couldn't continue as a writing one. */
    static boolean resumable(String provider) { return "claude".equals(provider) || "opencode".equals(provider); }

    private static boolean hasSystem(Turn turn) { return turn.system() != null && !turn.system().isBlank(); }

    static List<String> claudeCommand(Turn turn) { return claudeCommand(turn, List.of()); }

    /**
     * {@code skillRules} are permission rules that pre-approve the Pointbridge skill scripts ({@link AgentSkills#allowRules}).
     * Edit turns pass them in the one trailing --allowedTools list, together with any the agent's extra arguments give;
     * read-only turns deny the shell anyway and ignore them.
     */
    static List<String> claudeCommand(Turn turn, List<String> skillRules) {
        List<String> cmd = new ArrayList<>(List.of("claude", "-p", "--output-format", "stream-json", "--verbose"));
        // Continuing the agent's earlier turn keeps what it already read; flags still apply per turn.
        if (turn.resume() != null) Collections.addAll(cmd, "--resume", turn.resume());
        // Thinking summaries for the chats' process view; the agent's own --thinking-display wins.
        if (claudeThinkingDisplay && !mentions(turn.agent().args(), "--thinking-display")) Collections.addAll(cmd, "--thinking-display", "summarized");
        if (!model(turn).isEmpty()) Collections.addAll(cmd, "--model", model(turn));
        if (!effort(turn).isEmpty()) Collections.addAll(cmd, "--effort", effort(turn));
        if (hasSystem(turn)) Collections.addAll(cmd, "--append-system-prompt", turn.system());
        // Attached files live outside an isolated worktree; Claude reads them (images included) with its Read tool.
        if (turn.readDir() != null) Collections.addAll(cmd, "--add-dir", turn.readDir().toString());
        List<String> extra = splitArgs(turn.agent().args()), allowed = new ArrayList<>();
        boolean skills = turn.canEdit() && !skillRules.isEmpty();
        if (skills) extra = takeAllowedTools(extra, allowed);
        cmd.addAll(extra);
        // Variadic flags go last so nothing after them is swallowed; the prompt arrives on stdin.
        if (turn.canEdit()) Collections.addAll(cmd, "--permission-mode", "acceptEdits");
        else Collections.addAll(cmd, "--disallowedTools", "Edit", "Write", "MultiEdit", "NotebookEdit", "Bash");
        if (skills) {
            for (String rule : skillRules) if (!allowed.contains(rule)) allowed.add(rule);
            cmd.add("--allowedTools");
            cmd.addAll(allowed);
        }
        return cmd;
    }

    /**
     * Moves the values of every --allowedTools / --allowed-tools in extra arguments ("--allowedTools a b" and
     * "--allowedTools=a") into {@code into}, the way the CLI would read them, and returns the other arguments in order.
     */
    static List<String> takeAllowedTools(List<String> args, List<String> into) {
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (arg.equals("--allowedTools") || arg.equals("--allowed-tools")) {
                while (i + 1 < args.size() && !args.get(i + 1).startsWith("-")) into.add(args.get(++i));
            } else if (arg.startsWith("--allowedTools=") || arg.startsWith("--allowed-tools=")) {
                if (arg.indexOf('=') + 1 < arg.length()) into.add(arg.substring(arg.indexOf('=') + 1));
            } else {
                rest.add(arg);
            }
        }
        return rest;
    }

    static List<String> codexCommand(Turn turn, Path lastMessage) {
        List<String> cmd = new ArrayList<>(List.of("codex", "exec", "--json", "--color", "never", "--skip-git-repo-check",
                "--sandbox", turn.canEdit() ? "workspace-write" : "read-only",
                "-C", turn.dir().toString(), "--output-last-message", lastMessage.toString()));
        if (!model(turn).isEmpty()) Collections.addAll(cmd, "-m", model(turn));
        // The value is TOML: quoted, as in ~/.codex/config.toml.
        if (!effort(turn).isEmpty()) Collections.addAll(cmd, "-c", "model_reasoning_effort=\"" + effort(turn) + "\"");
        // Codex only reports its reasoning when summaries are on; a choice in the agent's arguments or config.toml stands.
        if (!mentions(turn.agent().args(), "model_reasoning_summary") && !codexSummaryConfigured()) Collections.addAll(cmd, "-c", "model_reasoning_summary=\"auto\"");
        // Both sandboxes read anywhere, so attached files only need images passed in; --image splits its value on commas.
        for (Path image : turn.images()) if (image.toString().indexOf(',') < 0) cmd.add("--image=" + image);
        cmd.addAll(splitArgs(turn.agent().args()));
        return cmd;
    }

    /** Read-only turns deny edits and the shell through OPENCODE_CONFIG_CONTENT (see {@link #environment}). */
    static List<String> opencodeCommand(Turn turn) {
        List<String> cmd = new ArrayList<>(List.of("opencode", "run", "--format", "json", "--dir", turn.dir().toString()));
        if (turn.resume() != null) Collections.addAll(cmd, "--session", turn.resume());
        // Reasoning parts only come with --thinking.
        if (!mentions(turn.agent().args(), "--thinking")) cmd.add("--thinking");
        if (!model(turn).isEmpty()) Collections.addAll(cmd, "-m", model(turn));
        if (!effort(turn).isEmpty()) Collections.addAll(cmd, "--variant", effort(turn));
        for (Path image : turn.images()) cmd.add("--file=" + image);
        cmd.addAll(splitArgs(turn.agent().args()));
        return cmd;
    }

    static List<String> qwenCommand(Turn turn) { return qwenCommand(turn, List.of()); }

    /**
     * Like {@link #claudeCommand(Turn, List)}: edit turns (auto-edit, which otherwise leaves the shell to approval nobody
     * can give) get the skill rules and any --allowed-tools from the extra arguments, one "--allowed-tools=rule" each
     * so no value can swallow the arguments after it; plan turns never run the shell and ignore them.
     */
    static List<String> qwenCommand(Turn turn, List<String> skillRules) {
        List<String> cmd = new ArrayList<>(List.of("qwen", "-o", "stream-json", "--approval-mode", turn.canEdit() ? "auto-edit" : "plan"));
        if (!model(turn).isEmpty()) Collections.addAll(cmd, "-m", model(turn));
        if (hasSystem(turn)) Collections.addAll(cmd, "--append-system-prompt", turn.system());
        if (turn.readDir() != null) cmd.add("--include-directories=" + turn.readDir());
        List<String> extra = splitArgs(turn.agent().args());
        if (turn.canEdit() && !skillRules.isEmpty()) {
            List<String> allowed = new ArrayList<>();
            extra = takeAllowedTools(extra, allowed);
            for (String rule : skillRules) if (!allowed.contains(rule)) allowed.add(rule);
            for (String rule : allowed) cmd.add("--allowed-tools=" + rule);
        }
        cmd.addAll(extra);
        return cmd;
    }

    /** Whether extra arguments contain a word starting with {@code flag} (unreadable arguments count as not). */
    static boolean mentions(String args, String flag) {
        try {
            for (String word : splitArgs(args)) if (word.startsWith(flag) || word.contains(flag + "=")) return true;
        } catch (IllegalArgumentException ignored) {
            // run() reports unreadable arguments
        }
        return false;
    }

    /** Whether Codex's config.toml chooses model_reasoning_summary itself (read once). */
    static boolean codexSummaryConfigured() {
        Boolean known = codexSummaryConfigured;
        if (known != null) return known;
        boolean found = false;
        try {
            String home = System.getenv("CODEX_HOME");
            Path config = (home == null || home.isBlank() ? Path.of(System.getProperty("user.home"), ".codex") : Path.of(home)).resolve("config.toml");
            if (Files.isReadable(config)) for (String line : Files.readAllLines(config)) if (line.strip().matches("model_reasoning_summary\\s*=.*")) { found = true; break; }
        } catch (IOException | RuntimeException ignored) {
            // no readable config: summaries on
        }
        codexSummaryConfigured = found;
        return found;
    }

    /** Environment changes for a turn: variables to set (null values are removed). */
    static Map<String, String> environment(Turn turn) {
        Map<String, String> env = new HashMap<>();
        env.put("CLAUDECODE", null);
        env.put("CLAUDE_CODE_ENTRYPOINT", null);
        if ("opencode".equals(turn.agent().provider())) env.put("OPENCODE_CONFIG_CONTENT", opencodeConfig(turn, System.getenv("OPENCODE_CONFIG_CONTENT")));
        return env;
    }

    static String opencodeConfig(Turn turn) { return opencodeConfig(turn, null); }

    /**
     * opencode's inline config for a turn, on top of any the user set in {@code OPENCODE_CONFIG_CONTENT} ({@code existing}).
     * Snapshots are off unless that config chooses: opencode snapshots the git work tree around every step, and a project
     * inside a larger repository (a home folder with {@code git init}) turned a one-second answer into minutes; Pointbridge
     * never uses opencode's undo. Read-only turns deny edits and the shell, and a turn with attached files may read the
     * attachment store (outside the working folder opencode would otherwise ask, and nobody can answer).
     */
    static String opencodeConfig(Turn turn, String existing) {
        Map<String, Object> config = Json.object(existing);
        config = config == null ? new LinkedHashMap<>() : new LinkedHashMap<>(config);
        config.putIfAbsent("snapshot", false);
        Map<String, Object> permission = new LinkedHashMap<>();
        if (config.get("permission") instanceof Map<?, ?> theirs) theirs.forEach((k, v) -> permission.put(String.valueOf(k), v));
        if (!turn.canEdit()) {
            permission.put("edit", "deny");
            permission.put("bash", "deny");
        }
        if (turn.readDir() != null) {
            Map<String, Object> outside = new LinkedHashMap<>();
            if (permission.get("external_directory") instanceof Map<?, ?> theirs) theirs.forEach((k, v) -> outside.put(String.valueOf(k), v));
            outside.put(turn.readDir() + "/*", "allow");
            permission.put("external_directory", outside);
        }
        if (!permission.isEmpty()) config.put("permission", permission);
        return Json.write(config);
    }

    /** Codex has no system-prompt flag, so the role and rules lead the prompt. */
    static String codexPrompt(Turn turn) {
        if (!hasSystem(turn)) return turn.prompt();
        return turn.system().strip() + "\n\n---\n\n" + turn.prompt();
    }

    /** What goes to the CLI on stdin: Claude Code and Qwen Code take the role as a system prompt, the others lead with it. */
    static String input(Turn turn) {
        return switch (turn.agent().provider()) {
            case "claude", "qwen" -> turn.prompt();
            default -> codexPrompt(turn);
        };
    }

    /**
     * Splits extra arguments the way a POSIX shell would, without expansion: whitespace separates words, single quotes
     * keep everything literally, double quotes keep spaces and honour backslash before " \\ $ and `, and a backslash
     * outside quotes escapes the next character. An unclosed quote or trailing backslash is an error.
     */
    static List<String> splitArgs(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        StringBuilder word = new StringBuilder();
        boolean inWord = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'') {
                int end = text.indexOf('\'', i + 1);
                if (end < 0) throw new IllegalArgumentException("unclosed single quote");
                word.append(text, i + 1, end);
                i = end;
                inWord = true;
            } else if (c == '"') {
                int j = i + 1;
                for (; j < text.length() && text.charAt(j) != '"'; j++) {
                    char d = text.charAt(j);
                    if (d == '\\' && j + 1 < text.length() && "\"\\$`".indexOf(text.charAt(j + 1)) >= 0) word.append(text.charAt(++j));
                    else word.append(d);
                }
                if (j >= text.length()) throw new IllegalArgumentException("unclosed double quote");
                i = j;
                inWord = true;
            } else if (c == '\\') {
                if (i + 1 >= text.length()) throw new IllegalArgumentException("trailing backslash");
                char next = text.charAt(++i);
                if (next != '\n') word.append(next); // backslash-newline continues the line
                inWord = true;
            } else if (Character.isWhitespace(c)) {
                if (inWord) { out.add(word.toString()); word.setLength(0); inWord = false; }
            } else {
                word.append(c);
                inWord = true;
            }
        }
        if (inWord) out.add(word.toString());
        return out;
    }

    /** A command for the Live output: shell-quoted, with the long system prompt shortened. */
    static String commandLine(List<String> command) {
        StringJoiner line = new StringJoiner(" ");
        for (int i = 0; i < command.size(); i++) {
            String arg = command.get(i);
            boolean prompt = i > 0 && (command.get(i - 1).equals("--append-system-prompt"));
            if (prompt) { line.add("'…'"); continue; }
            line.add(arg.matches("[A-Za-z0-9_@%+=:,./-]+") ? arg : "'" + arg.replace("'", "'\\''") + "'");
        }
        return line.toString();
    }

    // ── Running ───────────────────────────────────────────────────────────

    @Override
    public boolean deliver(String agentId, String text) {
        LiveSession session = live.get(agentId);
        return session != null && session.deliver(text);
    }

    @Override
    public boolean interrupt(String agentId) {
        LiveSession session = live.get(agentId);
        if (session != null && session.running() && session.interrupt()) return true;
        Once running = once.get(agentId);
        if (running == null) return false;
        // A CLI that can't be interrupted in place: end its process; its session (when it has one) continues next turn.
        running.interrupted().set(true);
        terminate(running.process());
        return true;
    }

    @Override
    public void close() {
        for (LiveSession session : live.values()) session.close();
        live.clear();
    }

    /** Live CLIs (tests). */
    int liveCount() { return live.size(); }

    @Override
    public String run(Turn turn, Listener listener, Cancel cancel) throws Exception {
        try {
            return runWithThinking(turn, listener, cancel);
        } catch (IOException e) {
            // A session that can't be continued (gone, or refused) must not cost the turn: start a fresh one.
            String why = e.getMessage() == null ? "" : e.getMessage();
            if (turn.resume() == null || cancel.cancelled() || why.startsWith("Timed out") || why.startsWith("Output exceeded")) throw e;
            listener.output("(couldn't continue the earlier session: " + clip(why, 160) + "; starting a fresh one)\n");
            return runWithThinking(turn.fresh(), listener, cancel);
        }
    }

    private String runWithThinking(Turn turn, Listener listener, Cancel cancel) throws Exception {
        try {
            return runOnce(turn, listener, cancel);
        } catch (IOException e) {
            boolean refused = e.getMessage() != null && e.getMessage().contains("unknown option") && e.getMessage().contains("--thinking-display");
            if (!"claude".equals(turn.agent().provider()) || !claudeThinkingDisplay || !refused) throw e;
            claudeThinkingDisplay = false;
            listener.output("(this Claude Code doesn't know --thinking-display; running again without thinking summaries)\n");
            return runOnce(turn, listener, cancel);
        }
    }

    private String runOnce(Turn turn, Listener listener, Cancel cancel) throws Exception {
        cancel.check();
        if (executables.isEmpty()) AgentSkills.ensureInstalled(); // real CLIs only: stand-in executables are tests
        String provider = turn.agent().provider();
        boolean codex = "codex".equals(provider);
        List<String> args;
        try {
            args = splitArgs(turn.agent().args());
        } catch (IllegalArgumentException e) {
            throw new IOException("Extra arguments for " + turn.agent().name() + " can't be read: " + e.getMessage());
        }
        // A prompt written for a continuing session needs the whole conversation when this CLI can't continue it.
        if (turn.resume() != null && turn.freshPrompt() != null && !continues(turn, args)) turn = turn.fresh();
        String agentId = turn.agent().id();
        Path lastMessage = codex ? Files.createTempFile("pointbridge-codex-", ".txt") : null;
        try {
            List<String> command = switch (provider) {
                case "codex" -> codexCommand(turn, lastMessage);
                case "opencode" -> opencodeCommand(turn);
                case "qwen" -> qwenCommand(turn, executables.isEmpty() ? AgentSkills.allowRules("qwen") : List.of());
                default -> claudeCommand(turn, executables.isEmpty() ? AgentSkills.allowRules("claude") : List.of());
            };
            String input = input(turn);
            if (liveSessions && useLive && turn.conversational() && "claude".equals(provider)) {
                List<String> started = new ArrayList<>(command);
                // After "claude -p": messages arrive on stdin, and each is echoed when the model takes it.
                started.addAll(2, List.of("--input-format", "stream-json", "--replay-user-messages"));
                return runLive(turn, listener, cancel, started, liveSignature(started, turn), args, input,
                        (process, signature) -> new LiveSession.Claude(agentId, signature, process));
            }
            LiveSession.Codex.Setup codexLive = liveSessions && useLive && turn.conversational() && codex ? LiveSession.Codex.setup(args, turn.canEdit()) : null;
            if (codexLive != null) {
                List<String> started = new ArrayList<>(List.of("codex", "app-server"));
                started.addAll(codexLive.processArgs());
                List<String> signature = new ArrayList<>(started);
                Collections.addAll(signature, "sandbox=" + codexLive.sandbox(), "model=" + (codexLive.model() != null ? codexLive.model() : model(turn)),
                        "system=" + (hasSystem(turn) ? turn.system() : ""), "dir=" + turn.dir().toAbsolutePath().normalize());
                return runLive(turn, listener, cancel, started, signature, args, turn.prompt(),
                        (process, sig) -> new LiveSession.Codex(agentId, sig, process, codexLive));
            }
            Stream stream = switch (provider) {
                case "codex" -> new CodexStream(turn.dir());
                case "opencode" -> new OpencodeStream(turn.dir());
                case "qwen" -> new QwenStream(turn.dir());
                default -> new ClaudeStream(turn.dir());
            };
            listener.output("$ " + commandLine(command) + (args.isEmpty() ? "" : "   (extra: " + commandLine(args) + ")") + "\n");
            command.set(0, executables.getOrDefault(command.getFirst(), command.getFirst()));
            ProcessBuilder builder = new ProcessBuilder(command).directory(turn.dir().toFile());
            environment(turn).forEach((key, value) -> {
                if (value == null) builder.environment().remove(key); else builder.environment().put(key, value);
            });
            Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                throw new IOException(Providers.label(provider) + " could not start — is `" + command.getFirst() + "` installed and on PATH? (" + e.getMessage() + ")");
            }
            Runnable unregister = cancel.onCancel(() -> terminate(process));
            Once running = new Once(process, new AtomicBoolean());
            once.put(turn.agent().id(), running);
            AtomicBoolean expired = new AtomicBoolean();
            Thread watchdog = Thread.ofVirtual().name("pointbridge-timeout").start(() -> {
                if (TIMEOUT_SECONDS <= 0) return;
                try {
                    if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) { expired.set(true); terminate(process); }
                } catch (InterruptedException ignored) {
                    // Turn finished first.
                }
            });
            Tail stderr = new Tail(STDERR_TAIL);
            Thread errors = Thread.ofVirtual().name("pointbridge-stderr").start(() -> {
                try (Reader r = new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8)) {
                    char[] buffer = new char[1024];
                    int n;
                    while ((n = r.read(buffer)) != -1) stderr.append(buffer, n);
                } catch (IOException ignored) {
                    // Process went away.
                }
            });
            Thread.ofVirtual().name("pointbridge-stdin").start(() -> {
                try (Writer w = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)) {
                    w.write(input);
                } catch (IOException ignored) {
                    // The CLI exited before reading its prompt; stderr explains why.
                }
            });
            boolean overflow = false;
            try {
                long total = 0;
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        total += line.length() + 1;
                        if (total > OUTPUT_CAP) { overflow = true; terminate(process); break; }
                        listener.output((line.length() > 4000 ? line.substring(0, 4000) + " …" : line) + "\n");
                        stream.line(line, listener);
                    }
                }
                int code = process.waitFor();
                errors.join(2000);
                if (cancel.cancelled()) throw new Stopped();
                if (running.interrupted().get()) {
                    if (stream.sessionId != null && resumable(provider)) listener.session(stream.sessionId);
                    throw new Interrupted();
                }
                if (expired.get()) throw new IOException("Timed out after " + TIMEOUT_SECONDS / 60 + " minutes.");
                if (overflow) throw new IOException("Output exceeded " + OUTPUT_CAP / 1_000_000 + " MB; the turn was stopped.");
                String reply = stream.finish(code, stderr.text(), lastMessage);
                if (stream.sessionId != null && resumable(provider)) listener.session(stream.sessionId);
                return reply;
            } finally {
                once.remove(turn.agent().id(), running);
                unregister.run();
                watchdog.interrupt();
                if (process.isAlive()) terminate(process);
            }
        } finally {
            if (lastMessage != null) Files.deleteIfExists(lastMessage);
        }
    }

    /**
     * A chat or work turn in the agent's live CLI: the one already running continues when it was started the same way and
     * holds the session this turn continues; otherwise a new one starts (continuing that session when there is one).
     */
    /** Makes the live session for a started process (its constructor may talk to the CLI first). */
    private interface LiveStart {
        LiveSession start(Process process, List<String> signature) throws IOException;
    }

    private String runLive(Turn turn, Listener listener, Cancel cancel, List<String> started, List<String> signature, List<String> args, String input, LiveStart create) throws Exception {
        String agentId = turn.agent().id();
        String product = Providers.label(turn.agent().provider());
        LiveSession session = live.get(agentId);
        boolean reuse = session != null && session.alive() && !session.running() && session.signature.equals(signature)
                && turn.resume() != null && turn.resume().equals(session.sessionId);
        if (reuse) {
            listener.output("(continuing " + turn.agent().name() + "'s live session " + session.sessionId + ")\n");
        } else {
            if (session != null) {
                live.remove(agentId, session);
                session.close();
            }
            listener.output("$ " + commandLine(started) + (args.isEmpty() ? "" : "   (extra: " + commandLine(args) + ")") + "\n");
            started.set(0, executables.getOrDefault(started.getFirst(), started.getFirst()));
            ProcessBuilder builder = new ProcessBuilder(started).directory(turn.dir().toFile());
            environment(turn).forEach((key, value) -> {
                if (value == null) builder.environment().remove(key); else builder.environment().put(key, value);
            });
            // Nothing may start a turn nobody asked for between the user's messages.
            builder.environment().put("CLAUDE_CODE_DISABLE_BACKGROUND_TASKS", "1");
            Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                throw new IOException(product + " could not start — is `" + started.getFirst() + "` installed and on PATH? (" + e.getMessage() + ")");
            }
            try {
                session = create.start(process, signature);
            } catch (IOException e) {
                terminate(process);
                throw e;
            }
            live.put(agentId, session);
        }
        LiveSession used = session;
        try {
            return used.turn(turn, input, listener, cancel);
        } finally {
            if (!used.alive() || cancel.cancelled()) {
                live.remove(agentId, used);
                used.close();
            } else {
                idle(used);
            }
        }
    }

    /** Whether this turn can continue its CLI session: Claude Code and opencode resume sessions; Codex only through its app server. */
    private boolean continues(Turn turn, List<String> args) {
        return switch (turn.agent().provider()) {
            case "claude", "opencode" -> true;
            case "codex" -> liveSessions && useLive && turn.conversational() && LiveSession.Codex.setup(args, turn.canEdit()) != null;
            default -> false;
        };
    }

    /** What decides whether a live CLI can take a turn: its command without the session it resumed, and the folder. */
    static List<String> liveSignature(List<String> command, Turn turn) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < command.size(); i++) {
            if (command.get(i).equals("--resume")) { i++; continue; }
            out.add(command.get(i));
        }
        out.add("dir=" + turn.dir().toAbsolutePath().normalize());
        return out;
    }

    /** Closes a live CLI left idle too long, and the longest idle ones beyond {@link #liveIdleMax}. */
    private void idle(LiveSession session) {
        long since = session.idleSince;
        List<LiveSession> idle = new ArrayList<>();
        for (LiveSession s : live.values()) if (s.alive() && !s.running()) idle.add(s);
        idle.sort(Comparator.comparingLong(s -> s.idleSince));
        for (int i = 0; i < idle.size() - liveIdleMax; i++) {
            LiveSession oldest = idle.get(i);
            if (live.remove(oldest.agentId, oldest)) oldest.close();
        }
        Thread.ofVirtual().name("pointbridge-live-idle").start(() -> {
            try {
                Thread.sleep(liveIdleMillis);
            } catch (InterruptedException e) {
                return;
            }
            if (session.idleSince == since && !session.running() && live.remove(session.agentId, session)) session.close();
        });
    }

    /** Destroys a process and its descendants, escalating to a forced kill after 1.5 s. */
    static void terminate(Process p) {
        if (p == null) return;
        List<ProcessHandle> children = p.descendants().toList();
        children.forEach(ProcessHandle::destroy);
        p.destroy();
        // A platform (non-daemon) thread so app exit waits for the forced kill.
        Thread.ofPlatform().name("pointbridge-process-cleanup").start(() -> {
            try { Thread.sleep(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            if (p.isAlive()) p.destroyForcibly();
        });
    }

    // ── Shared helpers ────────────────────────────────────────────────────

    static boolean limitWording(String text) { return text != null && LIMIT.matcher(text).find(); }

    /** The most informative line mentioning a limit, for the hand-off message. */
    static String limitLine(String text) {
        if (text == null) return "usage limit reached";
        for (String line : text.split("\\R")) if (limitWording(line)) return clip(line.strip(), 200);
        return "usage limit reached";
    }

    /** Strips the {@code /usr/bin/bash -lc '…'} wrapper Codex puts around commands. */
    static String stripShell(String command) {
        if (command == null) return "";
        Matcher m = SHELL_WRAPPER.matcher(command.strip());
        if (m.matches()) {
            String inner = m.group(2);
            return m.group(1).equals("'") ? inner.replace("'\\''", "'") : inner.replace("\\\"", "\"");
        }
        Matcher bare = SHELL_BARE.matcher(command.strip());
        return bare.matches() ? bare.group(1) : command.strip();
    }

    static String clip(String text, int max) {
        if (text == null) return "";
        String one = text.strip();
        return one.length() <= max ? one : one.substring(0, Math.max(0, max - 1)).stripTrailing() + "…";
    }

    static String oneLine(String text, int max) { return clip(text == null ? "" : text.strip().replaceAll("\\s*\\R\\s*", " "), max); }

    /** A path for display: relative to the working folder when inside it. */
    static String display(Path dir, String path) {
        if (path == null || path.isBlank()) return "";
        try {
            Path p = Path.of(path);
            if (dir != null && p.isAbsolute() && p.normalize().startsWith(dir.toAbsolutePath().normalize())) return dir.toAbsolutePath().normalize().relativize(p.normalize()).toString();
        } catch (InvalidPathException ignored) {
            // Show as given.
        }
        return path;
    }

    /**
     * The path for activity rows: relative to the working folder when inside it (the Live panel
     * resolves it against the run folder), absolute otherwise; null when there is none.
     */
    static String absolute(Path dir, String path) {
        if (path == null || path.isBlank()) return null;
        return display(dir, path);
    }

    static final class Tail {
        private final StringBuilder text = new StringBuilder();
        private final int max;

        Tail(int max) { this.max = max; }

        synchronized void append(char[] chars, int n) {
            text.append(chars, 0, n);
            if (text.length() > max) text.delete(0, text.length() - max);
        }

        synchronized String text() { return text.toString(); }
    }

    /** Incremental parser for one CLI's stdout. */
    abstract static class Stream {
        final Path dir;
        String sessionId;
        /** Non-JSON stdout lines (kept briefly for error wording). */
        final StringBuilder stray = new StringBuilder();

        Stream(Path dir) { this.dir = dir; }

        abstract void line(String raw, Listener listener);

        abstract String finish(int exitCode, String stderr, Path lastMessage) throws LimitReached, IOException;

        void stray(String raw) {
            if (raw.isBlank()) return;
            stray.append(raw).append('\n');
            if (stray.length() > 4096) stray.delete(0, stray.length() - 4096);
        }
    }

    // ── Claude Code stream-json ───────────────────────────────────────────

    static class ClaudeStream extends Stream {
        String model, resultText, subtype, lastText, limitMessage;
        Boolean isError;
        boolean rateLimited;
        Double cost;
        Long apiStatus;

        ClaudeStream(Path dir) { super(dir); }

        String product() { return "Claude Code"; }

        @Override
        void line(String raw, Listener l) {
            Map<String, Object> event = Json.object(raw);
            if (event == null) { stray(raw); return; }
            switch (Json.strOr(event, "", "type")) {
                case "system" -> {
                    if ("init".equals(Json.str(event, "subtype"))) {
                        sessionId = Json.str(event, "session_id");
                        model = Json.str(event, "model");
                        l.doing("Starting" + (model == null ? "" : " " + model));
                    }
                }
                case "rate_limit_event" -> {
                    String status = Json.str(event, "rate_limit_info", "status");
                    // "allowed" and "allowed_warning" still run; overage fields alone mean nothing.
                    if (status != null && !status.startsWith("allowed")) {
                        rateLimited = true;
                        String type = Json.str(event, "rate_limit_info", "rateLimitType");
                        limitMessage = "Claude " + (type == null ? "usage" : type.replace('_', '-')) + " limit reached";
                    }
                }
                case "assistant" -> {
                    for (Object block : Json.list(event, "message", "content")) assistantBlock(block, l);
                }
                case "user" -> {
                    for (Object block : Json.list(event, "message", "content")) {
                        if (!"tool_result".equals(Json.str(block, "type"))) continue;
                        String text = resultText(Json.at(block, "content"));
                        boolean error = Json.bool(block, "is_error");
                        l.result(Json.str(block, "tool_use_id"), text, null, error);
                        // A tool call the user's interrupt cut off isn't an error of the agent's.
                        boolean interrupted = text != null && text.startsWith("The user doesn't want to proceed with this tool use");
                        if (error && !interrupted && text != null && !text.isBlank()) l.step("error", oneLine(text, 200), null, text, null);
                    }
                }
                case "result" -> {
                    resultText = Json.str(event, "result");
                    isError = Json.bool(event, "is_error");
                    subtype = Json.str(event, "subtype");
                    cost = Json.num(event, "total_cost_usd");
                    Double status = Json.num(event, "api_error_status");
                    apiStatus = status == null ? null : status.longValue();
                    if (sessionId == null) sessionId = Json.str(event, "session_id");
                }
                default -> { /* thinking_tokens, stream deltas and future events are ignored */ }
            }
        }

        private void assistantBlock(Object block, Listener l) {
            switch (Json.strOr(block, "", "type")) {
                case "thinking" -> {
                    String text = Json.str(block, "thinking");
                    l.doing("Thinking");
                    if (text != null && !text.isBlank()) l.step("think", oneLine(text, 200), null, text, null);
                }
                case "text" -> {
                    String text = Json.str(block, "text");
                    if (text != null && !text.isBlank()) {
                        lastText = text;
                        l.doing("Writing");
                        l.step("message", oneLine(text, 200), null, text, null);
                    }
                }
                case "tool_use" -> tool(Json.strOr(block, "", "name"), Json.map(block, "input"), Json.str(block, "id"), l);
                default -> { }
            }
        }

        void tool(String name, Map<String, Object> input, String call, Listener l) {
            String file = Json.str(input, "file_path");
            if (file == null) file = Json.str(input, "notebook_path");
            String shown = display(dir, file), abs = absolute(dir, file);
            switch (name) {
                case "Read" -> { l.doing("Reading " + shown); l.step("read", "Read " + shown, abs, null, call); }
                case "Grep" -> {
                    String pattern = Json.strOr(input, "", "pattern"), where = display(dir, Json.str(input, "path"));
                    String detail = "Searched for “" + clip(pattern, 80) + "”" + (where.isEmpty() ? "" : " in " + where);
                    l.doing("Searching for “" + clip(pattern, 40) + "”");
                    l.step("search", detail, absolute(dir, Json.str(input, "path")), fuller(detail, pattern), call);
                }
                case "Glob", "LS" -> {
                    String pattern = Json.str(input, "pattern");
                    if (pattern == null) pattern = display(dir, Json.str(input, "path"));
                    l.doing("Listing " + clip(pattern, 40));
                    l.step("search", "Listed " + clip(pattern, 120), null, null, call);
                }
                case "Edit", "MultiEdit", "NotebookEdit" -> { l.doing("Editing " + shown); l.step("edit", "Edited " + shown, abs, null, call); }
                case "Write" -> { l.doing("Writing " + shown); l.step("edit", "Wrote " + shown, abs, null, call); }
                case "Bash" -> {
                    String full = Json.strOr(input, "", "command"), command = oneLine(full, 240);
                    l.doing("Running " + clip(command, 60));
                    l.step("command", command, null, fuller(command, full), call);
                }
                case "Task", "Agent" -> {
                    String description = Json.str(input, "description");
                    l.doing("Delegating " + clip(description, 50));
                    l.step("task", "Subagent: " + oneLine(description == null ? "" : description, 160), null, Json.str(input, "prompt"), call);
                }
                case "WebFetch" -> {
                    String url = Json.strOr(input, "", "url"), detail = "Fetched " + clip(url, 160);
                    l.doing("Fetching a page");
                    l.step("search", detail, null, fuller(detail, url), call);
                }
                case "WebSearch" -> {
                    String query = Json.strOr(input, "", "query"), detail = "Web search: " + clip(query, 160);
                    l.doing("Searching the web");
                    l.step("search", detail, null, fuller(detail, query), call);
                }
                case "TodoWrite" -> l.doing("Planning");
                default -> { l.doing("Using " + name); l.step("command", name, null, null, call); }
            }
        }

        @Override
        String finish(int exitCode, String stderr, Path lastMessage) throws LimitReached, IOException {
            if (Boolean.FALSE.equals(isError) && resultText != null) return resultText.isBlank() && lastText != null ? lastText : resultText;
            String detail = String.join("\n", resultText == null ? "" : resultText, stderr == null ? "" : stderr, stray.toString()).strip();
            if (rateLimited || (apiStatus != null && apiStatus == 429) || limitWording(detail))
                throw new LimitReached(limitMessage != null ? limitMessage : limitLine(detail));
            if (isError == null && exitCode == 0 && lastText != null) return lastText;
            String reason = detail.isEmpty() ? (subtype == null ? "no result" : subtype) : lastLines(detail, 3);
            throw new IOException(product() + " failed" + (exitCode != 0 ? " (exit " + exitCode + ")" : "") + ": " + clip(reason, 400));
        }
    }

    // ── Qwen Code stream-json ─────────────────────────────────────────────

    /**
     * Qwen Code's stream-json has Claude Code's shape (system init, assistant content blocks, result); its tools have
     * their own names, and an API failure arrives as a successful result whose text starts with "[API Error:".
     */
    static final class QwenStream extends ClaudeStream {
        QwenStream(Path dir) { super(dir); }

        @Override String product() { return "Qwen Code"; }

        @Override
        void tool(String name, Map<String, Object> input, String call, Listener l) {
            String file = Json.str(input, "file_path");
            if (file == null) file = Json.str(input, "absolute_path");
            if (file == null) file = Json.str(input, "path");
            String shown = display(dir, file), abs = absolute(dir, file);
            switch (name) {
                case "read_file", "read_many_files" -> { l.doing("Reading " + shown); l.step("read", "Read " + shown, abs, null, call); }
                case "grep_search" -> {
                    String pattern = Json.strOr(input, "", "pattern");
                    String detail = "Searched for “" + clip(pattern, 80) + "”" + (shown.isEmpty() ? "" : " in " + shown);
                    l.doing("Searching for “" + clip(pattern, 40) + "”");
                    l.step("search", detail, abs, fuller(detail, pattern), call);
                }
                case "glob", "list_directory" -> {
                    String pattern = Json.str(input, "pattern");
                    if (pattern == null) pattern = shown;
                    l.doing("Listing " + clip(pattern, 40));
                    l.step("search", "Listed " + clip(pattern, 120), null, null, call);
                }
                case "edit", "replace", "notebook_edit" -> { l.doing("Editing " + shown); l.step("edit", "Edited " + shown, abs, null, call); }
                case "write_file" -> { l.doing("Writing " + shown); l.step("edit", "Wrote " + shown, abs, null, call); }
                case "run_shell_command" -> {
                    String full = Json.strOr(input, "", "command"), command = oneLine(full, 240);
                    l.doing("Running " + clip(command, 60));
                    l.step("command", command, null, fuller(command, full), call);
                }
                case "agent", "task" -> {
                    String description = Json.str(input, "description");
                    l.doing("Delegating " + clip(description, 50));
                    l.step("task", "Subagent: " + oneLine(description == null ? "" : description, 160), null, Json.str(input, "prompt"), call);
                }
                case "web_fetch" -> {
                    String url = Json.strOr(input, "", "url"), detail = "Fetched " + clip(url, 160);
                    l.doing("Fetching a page");
                    l.step("search", detail, null, fuller(detail, url), call);
                }
                case "web_search" -> {
                    String query = Json.strOr(input, "", "query"), detail = "Web search: " + clip(query, 160);
                    l.doing("Searching the web");
                    l.step("search", detail, null, fuller(detail, query), call);
                }
                case "todo_write" -> l.doing("Planning");
                default -> { l.doing("Using " + name); l.step("command", name, null, null, call); }
            }
        }

        @Override
        String finish(int exitCode, String stderr, Path lastMessage) throws LimitReached, IOException {
            if (resultText != null && resultText.strip().startsWith("[API Error")) {
                if (limitWording(resultText)) throw new LimitReached(limitLine(resultText));
                throw new IOException("Qwen Code failed: " + clip(oneLine(resultText, 400), 400));
            }
            return super.finish(exitCode, stderr, lastMessage);
        }
    }

    // ── opencode run --format json ────────────────────────────────────────

    /**
     * opencode's JSON events: step_start / step_finish around each model step, text and reasoning parts, tool_use
     * parts (reported once, when the tool has finished) and error. The reply is the text of the last step that wrote any.
     */
    static final class OpencodeStream extends Stream {
        final StringBuilder errors = new StringBuilder();
        String replyMessage, finishReason;
        final StringBuilder reply = new StringBuilder();

        OpencodeStream(Path dir) { super(dir); }

        @Override
        void line(String raw, Listener l) {
            Map<String, Object> event = Json.object(raw);
            if (event == null) { stray(raw); return; }
            if (sessionId == null) sessionId = Json.str(event, "sessionID");
            Map<String, Object> part = Json.map(event, "part");
            switch (Json.strOr(event, "", "type")) {
                case "step_start" -> l.doing("Thinking");
                case "step_finish" -> finishReason = Json.str(part, "reason");
                case "reasoning" -> {
                    String text = Json.str(part, "text");
                    l.doing("Thinking");
                    if (text != null && !text.isBlank()) l.step("think", oneLine(text, 200), null, text, null);
                }
                case "text" -> {
                    String text = Json.str(part, "text");
                    if (text == null || text.isBlank()) return;
                    String message = Json.str(part, "messageID");
                    if (!Objects.equals(message, replyMessage)) { reply.setLength(0); replyMessage = message; }
                    if (!reply.isEmpty()) reply.append("\n\n");
                    reply.append(text);
                    l.doing("Writing");
                    l.step("message", oneLine(text, 200), null, text, null);
                }
                case "tool_use" -> tool(Json.strOr(part, "", "tool"), Json.map(part, "state"), Json.str(part, "callID"), l);
                case "error" -> {
                    String message = Json.str(event, "error", "data", "message");
                    if (message == null) message = Json.str(event, "error", "message");
                    if (message == null) message = Json.strOr(event, "unknown error", "error", "name");
                    errors.append(message).append('\n');
                    l.step("error", oneLine(message, 200), null, message, null);
                }
                default -> { }
            }
        }

        private void tool(String name, Map<String, Object> state, String call, Listener l) {
            Map<String, Object> input = Json.map(state, "input");
            if ("error".equals(Json.str(state, "status"))) {
                String error = Json.strOr(state, name + " failed", "error");
                l.step("error", oneLine(name + ": " + error, 200), null, name + ": " + error, null);
                return;
            }
            String file = Json.str(input, "filePath");
            String shown = display(dir, file), abs = absolute(dir, file);
            // opencode reports a tool once it has finished, so its result follows straight away.
            String output = Json.str(state, "output");
            switch (name) {
                case "read" -> { l.doing("Reading " + shown); l.step("read", "Read " + shown, abs, null, call); }
                case "grep" -> {
                    String pattern = Json.strOr(input, "", "pattern"), where = display(dir, Json.str(input, "path"));
                    String detail = "Searched for “" + clip(pattern, 80) + "”" + (where.isEmpty() ? "" : " in " + where);
                    l.doing("Searching for “" + clip(pattern, 40) + "”");
                    l.step("search", detail, absolute(dir, Json.str(input, "path")), fuller(detail, pattern), call);
                    l.result(call, output, null, false);
                }
                case "glob", "list" -> {
                    String pattern = Json.str(input, "pattern");
                    if (pattern == null) pattern = display(dir, Json.str(input, "path"));
                    l.doing("Listing " + clip(pattern, 40));
                    l.step("search", "Listed " + clip(pattern, 120), null, null, call);
                    l.result(call, output, null, false);
                }
                case "edit", "multiedit", "patch" -> { l.doing("Editing " + shown); l.step("edit", "Edited " + shown, abs, null, call); }
                case "write" -> { l.doing("Writing " + shown); l.step("edit", "Wrote " + shown, abs, null, call); }
                case "bash" -> {
                    String full = Json.strOr(input, "", "command"), command = oneLine(full, 240);
                    Double exit = Json.num(state, "metadata", "exit");
                    l.doing("Running " + clip(command, 60));
                    l.step("command", command, null, fuller(command, full), call);
                    l.result(call, output, exit == null ? null : exit.intValue(), false);
                }
                case "task" -> {
                    String description = Json.str(input, "description");
                    l.doing("Delegating " + clip(description, 50));
                    l.step("task", "Subagent: " + oneLine(description == null ? "" : description, 160), null, Json.str(input, "prompt"), call);
                }
                case "webfetch" -> {
                    String url = Json.strOr(input, "", "url"), detail = "Fetched " + clip(url, 160);
                    l.doing("Fetching a page");
                    l.step("search", detail, null, fuller(detail, url), call);
                }
                case "websearch", "codesearch" -> {
                    String query = Json.strOr(input, "", "query"), detail = "Web search: " + clip(query, 160);
                    l.doing("Searching the web");
                    l.step("search", detail, null, fuller(detail, query), call);
                }
                case "todowrite", "todoread" -> l.doing("Planning");
                case "invalid" -> { }
                default -> { l.doing("Using " + name); l.step("command", name, null, null, call); }
            }
        }

        @Override
        String finish(int exitCode, String stderr, Path lastMessage) throws LimitReached, IOException {
            if (errors.isEmpty() && exitCode == 0 && !reply.isEmpty()) return reply.toString().strip();
            String detail = String.join("\n", errors.toString(), stderr == null ? "" : stderr, stray.toString()).strip();
            if (limitWording(detail)) throw new LimitReached(limitLine(detail));
            throw new IOException("opencode failed" + (exitCode != 0 ? " (exit " + exitCode + ")" : "") + ": " + clip(detail.isEmpty() ? "no reply" : lastLines(detail, 3), 400));
        }
    }

    // ── Codex exec --json ─────────────────────────────────────────────────

    static final class CodexStream extends Stream {
        String lastMessageText;
        boolean completed, failed;
        final StringBuilder errors = new StringBuilder();

        CodexStream(Path dir) { super(dir); }

        @Override
        void line(String raw, Listener l) {
            Map<String, Object> event = Json.object(raw);
            if (event == null) { stray(raw); return; }
            switch (Json.strOr(event, "", "type")) {
                case "thread.started" -> sessionId = Json.str(event, "thread_id");
                case "turn.started" -> l.doing("Thinking");
                case "turn.completed" -> completed = true;
                case "turn.failed" -> { failed = true; error(Json.str(event, "error", "message"), l); }
                case "error" -> error(Json.str(event, "message"), l);
                case "item.started" -> started(Json.map(event, "item"), l);
                case "item.completed" -> completedItem(Json.map(event, "item"), l);
                default -> { }
            }
        }

        private void error(String message, Listener l) {
            if (message == null || message.isBlank()) return;
            errors.append(message).append('\n');
            l.step("error", oneLine(message, 200), null, message, null);
        }

        private void started(Map<String, Object> item, Listener l) {
            switch (Json.strOr(item, "", "type")) {
                case "command_execution" -> l.doing("Running " + clip(oneLine(stripShell(Json.str(item, "command")), 200), 60));
                case "file_change" -> {
                    String path = Json.str(item, "changes", 0, "path");
                    l.doing("Editing " + display(dir, path));
                }
                case "reasoning" -> l.doing("Thinking");
                case "agent_message" -> l.doing("Writing");
                default -> { }
            }
        }

        // Activity is emitted on completion only: Codex reports each item twice (started, completed).
        private void completedItem(Map<String, Object> item, Listener l) {
            switch (Json.strOr(item, "", "type")) {
                case "agent_message" -> {
                    String text = Json.str(item, "text");
                    if (text != null && !text.isBlank()) {
                        lastMessageText = text;
                        l.step("message", oneLine(text, 200), null, text, null);
                    }
                }
                case "command_execution" -> {
                    String full = stripShell(Json.str(item, "command")), command = oneLine(full, 240);
                    Double exit = Json.num(item, "exit_code");
                    String call = Json.str(item, "id");
                    l.step("command", command + (exit != null && exit != 0 ? " (exit " + exit.longValue() + ")" : ""), null, fuller(command, full), call);
                    l.result(call, Json.str(item, "aggregated_output"), exit == null ? null : exit.intValue(), false);
                }
                case "file_change" -> {
                    for (Object change : Json.list(item, "changes")) {
                        String path = Json.str(change, "path");
                        String verb = switch (Json.strOr(change, "", "kind")) {
                            case "add" -> "Created ";
                            case "delete" -> "Deleted ";
                            default -> "Edited ";
                        };
                        l.step("edit", verb + display(dir, path), absolute(dir, path), null, null);
                    }
                }
                case "reasoning" -> {
                    String text = reasoningText(item);
                    if (text != null && !text.isBlank()) l.step("think", oneLine(text, 200), null, text, null);
                }
                case "web_search" -> {
                    String query = Json.strOr(item, "", "query"), detail = "Web search: " + clip(query, 160);
                    l.step("search", detail, null, fuller(detail, query), null);
                }
                case "mcp_tool_call" -> l.step("command", "Tool " + Json.strOr(item, "", "tool"), null, null, null);
                default -> { }
            }
        }

        /** A reasoning item's text: its own, else every summary part joined (Codex sends one part per paragraph). */
        static String reasoningText(Map<String, Object> item) {
            String text = Json.str(item, "text");
            if (text != null) return text;
            StringBuilder b = new StringBuilder();
            for (Object part : Json.list(item, "summary")) {
                String t = part instanceof String s ? s : Json.str(part, "text");
                if (t == null || t.isBlank()) continue;
                if (!b.isEmpty()) b.append("\n\n");
                b.append(t.strip());
            }
            return b.isEmpty() ? null : b.toString();
        }

        @Override
        String finish(int exitCode, String stderr, Path lastMessage) throws LimitReached, IOException {
            String text = null;
            try {
                if (lastMessage != null && Files.exists(lastMessage)) text = Files.readString(lastMessage, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                // Fall back to the streamed message.
            }
            if (text == null || text.isBlank()) text = lastMessageText;
            if (!failed && text != null && !text.isBlank() && (completed || exitCode == 0)) return text.strip();
            String detail = String.join("\n", errors.toString(), stderr == null ? "" : stderr.replace("Reading prompt from stdin...", ""), stray.toString()).strip();
            if (limitWording(detail)) throw new LimitReached(limitLine(detail));
            throw new IOException("Codex failed" + (exitCode != 0 ? " (exit " + exitCode + ")" : "") + ": " + clip(detail.isEmpty() ? "no reply" : lastLines(detail, 3), 400));
        }
    }

    /** The whole text when the one-line detail shortened it, else null (the detail says it all). */
    static String fuller(String detail, String whole) {
        if (whole == null || whole.isBlank()) return null;
        return detail != null && detail.contains(whole.strip()) ? null : whole;
    }

    /** A tool result's text: a string, or its text blocks joined. */
    static String resultText(Object content) {
        if (content instanceof String s) return s;
        StringBuilder b = new StringBuilder();
        for (Object block : content instanceof List<?> list ? list : List.of()) {
            String t = Json.str(block, "text");
            if (t == null) continue;
            if (!b.isEmpty()) b.append('\n');
            b.append(t);
        }
        return b.isEmpty() ? null : b.toString();
    }

    static String lastLines(String text, int n) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\\R")) if (!line.isBlank()) lines.add(line.strip());
        return String.join(" / ", lines.subList(Math.max(0, lines.size() - n), lines.size()));
    }
}
