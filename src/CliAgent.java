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
    /** How long a CLI that can't be interrupted in place has to wind down before it is killed (tests lower it). */
    static long interruptGraceMillis = 2_500;
    /** Turns that started fresh because their session couldn't be continued (tests). */
    static final java.util.concurrent.atomic.AtomicInteger resumeRetries = new java.util.concurrent.atomic.AtomicInteger();
    /** What a CLI says when the session it was told to continue is gone. */
    static final Pattern LOST_SESSION = Pattern.compile(
            "no conversation found|session not found|unknown session|could not resume|no such session",
            Pattern.CASE_INSENSITIVE);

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
    /**
     * The role and rules each CLI session was told, by session id. A turn that continues a session leaves them out (they
     * are already in its first message); when the agent's role changed meanwhile, the turn says so and sends the new one.
     */
    private final Map<String, String> sessionSystem = new ConcurrentHashMap<>();
    /**
     * One-shot turns running now, by {@link #onceKey}, so an interrupt can end them as an interruption. An agent's consult
     * (answering another agent's question) runs next to its own turn under a key of its own.
     */
    private final Map<String, Once> once = new ConcurrentHashMap<>();

    /** The one-shot map's key: the agent's id, with "#consult" for a consult so it never replaces the agent's own turn. */
    static String onceKey(Turn turn) { return turn.agent().id() + (turn.purpose() == Purpose.CONSULT ? "#consult" : ""); }

    /** How long a one-shot Claude Code waits for workflows still running after its model went quiet (60 minutes). */
    static final String BG_WAIT_CEILING_MS = "3600000";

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

    /** The model the turn runs as: an override (Budget mode) wins over the agent's own. */
    private static String model(Turn turn) {
        if (turn.modelOverride() != null && !turn.modelOverride().isBlank()) return turn.modelOverride().strip();
        return turn.agent().model() == null ? "" : turn.agent().model().strip();
    }

    /** Effort levels from least to most, as the CLIs name them. */
    static final List<String> LEVELS = List.of("low", "medium", "high", "xhigh", "max", "ultracode");

    /** The most a coordination turn (meeting, plan, report, routing) thinks: those are short, and max there cost minutes per turn. */
    static final String COORDINATION_EFFORT = "medium";

    /** The most a consult (answering another agent's question) thinks: a short read-only answer never needs ultracode. */
    static final String CONSULT_EFFORT = "medium";

    /**
     * The effort a turn runs at: the agent's when its CLI offers it (a value from another provider is ignored). Coordination
     * turns run at most at {@link #COORDINATION_EFFORT}, so an agent set to max or ultracode only thinks that hard when it
     * works; with no effort set they get it too where the CLI takes it for every model (Claude except Haiku, Codex), since
     * a CLI's own default may be higher. Claude agents on ultracode may therefore run workflows in work and chat turns only.
     * Consults run at most at {@link #CONSULT_EFFORT}; with no effort set they keep the CLI's default.
     */
    static String effort(Turn turn) {
        String effort = (turn.effortOverride() != null ? turn.effortOverride() : turn.agent().effort()).strip();
        Providers.Provider provider = Providers.byId(turn.agent().provider());
        if (provider == null) return "";
        String own = !effort.isEmpty() && provider.hasEffort(effort) ? effort : "";
        String cap = turn.purpose().coordination() ? COORDINATION_EFFORT : turn.purpose() == Purpose.CONSULT ? CONSULT_EFFORT : null;
        if (cap == null || provider.efforts().stream().noneMatch(c -> c.value().equals(cap))) return own;
        if (own.isEmpty()) {
            // A consult with no effort set keeps the CLI's default (the cap value may equal the coordination one).
            if (turn.purpose() == Purpose.CONSULT) return "";
            boolean everyModel = "codex".equals(provider.id()) || ("claude".equals(provider.id()) && !model(turn).toLowerCase(Locale.ROOT).contains("haiku"));
            return everyModel ? COORDINATION_EFFORT : "";
        }
        return LEVELS.indexOf(own) > LEVELS.indexOf(cap) ? cap : own;
    }

    /** Whether an agent's extra arguments skip Claude Code's permission checks (every tool, the Workflow tool included, is allowed). */
    static boolean bypassesPermissions(String args) {
        return mentions(args, "--dangerously-skip-permissions") || (args != null && args.contains("bypassPermissions"));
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
        if (turn.agent().nativeClaude() && turn.conversational()) return nativeCommand(turn);
        List<String> cmd = new ArrayList<>(List.of("claude", "-p", "--output-format", "stream-json", "--verbose"));
        // Continuing the agent's earlier turn keeps what it already read; flags still apply per turn.
        if (turn.resume() != null) Collections.addAll(cmd, "--resume", turn.resume());
        // Thinking summaries for the chats' process view; the agent's own --thinking-display wins.
        if (claudeThinkingDisplay && !mentions(turn.agent().args(), "--thinking-display")) Collections.addAll(cmd, "--thinking-display", "summarized");
        if (!model(turn).isEmpty()) Collections.addAll(cmd, "--model", model(turn));
        if (!effort(turn).isEmpty()) Collections.addAll(cmd, "--effort", effort(turn));
        // The role and rules lead the prompt instead of being appended to the CLI's system prompt: an appended prompt
        // changes the prefix every cached entry is keyed on, so a new session writes a bigger cache entry and reads less
        // of Claude Code's own (measured cold, three turns: $0.0322 against $0.0235). See input(Turn, String).
        // Attached files live outside an isolated worktree; Claude reads them (images included) with its Read tool.
        if (turn.readDir() != null) Collections.addAll(cmd, "--add-dir", turn.readDir().toString());
        List<String> extra = wrappedArgs(splitArgs(turn.agent().args())), allowed = new ArrayList<>();
        List<String> rules = new ArrayList<>(skillRules);
        // Ultracode starts workflows; in acceptEdits mode the Workflow tool would ask for approval nobody can give headless.
        if (turn.canEdit() && "ultracode".equals(effort(turn)) && !bypassesPermissions(turn.agent().args())) rules.add("Workflow");
        boolean skills = turn.canEdit() && !rules.isEmpty();
        if (skills) extra = takeAllowedTools(extra, allowed);
        cmd.addAll(extra);
        // Variadic flags go last so nothing after them is swallowed; the prompt arrives on stdin.
        if (turn.permissionMode() != null && !turn.permissionMode().isBlank()) Collections.addAll(cmd, "--permission-mode", turn.permissionMode().strip());
        else if (turn.canEdit()) Collections.addAll(cmd, "--permission-mode", "acceptEdits");
        else if (turn.purpose() == Purpose.CONSULT) Collections.addAll(cmd, "--disallowedTools", "Edit", "Write", "MultiEdit", "NotebookEdit", "Bash", "Workflow");
        else Collections.addAll(cmd, "--disallowedTools", "Edit", "Write", "MultiEdit", "NotebookEdit", "Bash");
        if (skills) {
            for (String rule : rules) if (!allowed.contains(rule)) allowed.add(rule);
            cmd.add("--allowedTools");
            cmd.addAll(allowed);
        }
        return cmd;
    }

    /** Settings keys Pointbridge's own layouts write; native mode drops them so the user's Claude Code config stands. */
    static final List<String> POINTBRIDGE_SETTINGS = List.of("advisorModel", "workflowKeywordTriggerEnabled", "workflowSizeGuideline");

    /**
     * Native Claude mode: the command a terminal would run, plus what Pointbridge needs to read the stream. No appended
     * system prompt, no tool lists and no permission mode of ours, so the CLI applies the user's own CLAUDE.md and memory,
     * skills, plugins, MCP servers, hooks, output style and slash commands, and asks about tools the way it does in a
     * terminal (answered from the chat). Effort and model still follow the agent when it sets them.
     */
    static List<String> nativeCommand(Turn turn) {
        List<String> cmd = new ArrayList<>(List.of("claude", "-p", "--output-format", "stream-json", "--verbose"));
        if (turn.resume() != null) Collections.addAll(cmd, "--resume", turn.resume());
        if (claudeThinkingDisplay && !mentions(turn.agent().args(), "--thinking-display")) Collections.addAll(cmd, "--thinking-display", "summarized");
        if (!model(turn).isEmpty()) Collections.addAll(cmd, "--model", model(turn));
        if (!effort(turn).isEmpty()) Collections.addAll(cmd, "--effort", effort(turn));
        if (turn.readDir() != null) Collections.addAll(cmd, "--add-dir", turn.readDir().toString());
        cmd.addAll(nativeArgs(turn.agent().args()));
        // Plan mode when the chat asked for it; otherwise the CLI's own default, which asks before it acts.
        if (turn.permissionMode() != null && !turn.permissionMode().isBlank()) Collections.addAll(cmd, "--permission-mode", turn.permissionMode().strip());
        return cmd;
    }

    /**
     * An agent's extra arguments as native mode uses them: {@code --strict-mcp-config} goes (it hides the user's MCP
     * servers) and a {@code --settings} JSON loses the keys Pointbridge's layouts wrote, including a Workflow deny, so the
     * CLI behaves as it does in a terminal. Anything else the user set, {@code --dangerously-skip-permissions} included,
     * stays exactly as written; unreadable arguments are left alone for {@link #run} to report.
     */
    /**
     * What a live Claude session adds to {@link #claudeCommand}: messages on stdin, each echoed when the model takes it,
     * and — in native mode — the permission surface. Without {@code --permission-prompt-tool stdio} the CLI has nowhere to
     * put a permission question, so every tool that would ask is refused on the spot and the agent can't edit anything;
     * with it, the request arrives as a {@code can_use_tool} control request that {@link LiveSession} puts to the user.
     * An agent that names the flag itself (or skips permissions altogether) keeps what it wrote.
     */
    static List<String> liveFlags(Turn turn) {
        List<String> flags = new ArrayList<>(List.of("--input-format", "stream-json", "--replay-user-messages"));
        // An agent that skips permissions is never going to ask, so it needs nowhere to ask: adding the
        // prompt tool anyway is how a session set to bypass still came up asking about every tool.
        if (turn.agent().nativeClaude() && !mentions(turn.agent().args(), "--permission-prompt-tool")
                && !bypassesPermissions(turn.agent().args()))
            Collections.addAll(flags, "--permission-prompt-tool", "stdio");
        return flags;
    }

    static List<String> nativeArgs(String args) {
        List<String> words;
        try {
            words = splitArgs(args);
        } catch (IllegalArgumentException e) {
            return splitArgsOrEmpty(args);
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String w = words.get(i);
            if (w.equals("--strict-mcp-config")) continue;
            String settings = w.equals("--settings") && i + 1 < words.size() ? words.get(i + 1) : w.startsWith("--settings=") ? w.substring("--settings=".length()) : null;
            if (settings == null) { out.add(w); continue; }
            String kept = withoutPointbridgeSettings(settings);
            if (w.equals("--settings")) i++;
            if (kept == null) continue;
            if (w.startsWith("--settings=")) out.add("--settings=" + kept);
            else { out.add("--settings"); out.add(kept); }
        }
        return out;
    }

    private static List<String> splitArgsOrEmpty(String args) {
        try {
            return splitArgs(args);
        } catch (IllegalArgumentException e) {
            return List.of();
        }
    }

    /** {@code settings} JSON without Pointbridge's own keys, or null when nothing of the user's is left. */
    static String withoutPointbridgeSettings(String settings) {
        Map<String, Object> json = Json.object(settings);
        if (json == null) return settings; // not ours to rewrite: pass a file path or odd value through untouched
        Map<String, Object> kept = new LinkedHashMap<>(json);
        POINTBRIDGE_SETTINGS.forEach(kept::remove);
        if (kept.get("permissions") instanceof Map<?, ?> permissions) {
            Map<String, Object> copy = new LinkedHashMap<>();
            permissions.forEach((k, v) -> copy.put(String.valueOf(k), v));
            if (copy.get("deny") instanceof List<?> deny) {
                List<Object> rest = new ArrayList<>();
                for (Object rule : deny) if (!"Workflow".equals(rule)) rest.add(rule);
                if (rest.isEmpty()) copy.remove("deny"); else copy.put("deny", rest);
            }
            if (copy.isEmpty()) kept.remove("permissions"); else kept.put("permissions", copy);
        }
        return kept.isEmpty() ? null : Json.write(kept);
    }

    /**
     * The rules pre-approving what an edit turn of a real CLI may run without asking: the Pointbridge skill scripts, and in
     * work and chat turns the agent's ask script (HelpDesk), which doesn't depend on skills being installed.
     */
    static List<String> allowRules(String provider, Turn turn) {
        List<String> rules = new ArrayList<>(AgentSkills.allowRules(provider));
        String ask = turn.conversational() && turn.canEdit() ? HelpDesk.allowRule(provider, turn.agent().id()) : null;
        if (ask != null && !rules.contains(ask)) rules.add(ask);
        return rules;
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

    /** One line for a permission card: what the CLI is asking to do, in the words the chat's steps use. */
    static String toolSummary(String tool, Map<String, Object> input) {
        String file = Json.str(input, "file_path");
        if (file == null) file = Json.str(input, "notebook_path");
        return switch (tool) {
            case "Bash" -> "Run " + oneLine(Json.strOr(input, "", "command"), 120);
            case "Read" -> "Read " + shortPath(file);
            case "Edit", "MultiEdit", "NotebookEdit" -> "Edit " + shortPath(file);
            case "Write" -> "Write " + shortPath(file);
            case "WebFetch" -> "Fetch " + clip(Json.strOr(input, "", "url"), 120);
            case "WebSearch" -> "Search the web for “" + clip(Json.strOr(input, "", "query"), 80) + "”";
            case "ExitPlanMode" -> "Start building the plan it wrote";
            case "Task", "Agent" -> "Start a subagent: " + clip(Json.strOr(input, "", "description"), 100);
            case "Workflow" -> "Run a workflow: " + clip(Json.strOr(input, "", "description"), 100);
            default -> "Use " + tool;
        };
    }

    /** The whole of what a permission card is about: the command, the plan, or the tool's input as JSON. */
    static String toolDetail(String tool, Map<String, Object> input) {
        if (input == null || input.isEmpty()) return null;
        String detail = switch (tool) {
            case "Bash" -> Json.strOr(input, "", "command");
            case "ExitPlanMode" -> Json.strOr(input, "", "plan");
            case "Task", "Agent", "Workflow" -> Json.strOr(input, "", "prompt");
            default -> "";
        };
        if (detail != null && !detail.isBlank()) return detail;
        String json = Json.write(input);
        return json == null || json.length() > 4000 ? null : json;
    }

    private static String shortPath(String file) {
        if (file == null || file.isBlank()) return "a file";
        int cut = file.lastIndexOf('/');
        return cut > 0 && file.length() > 60 ? "…/" + file.substring(cut + 1) : file;
    }

    /** Names in a stream event's list field, in order, skipping anything that isn't a string. */
    static List<String> names(Map<String, Object> event, String key) {
        List<String> out = new ArrayList<>();
        for (Object value : Json.list(event, key)) if (value instanceof String name && !name.isBlank()) out.add(name);
        return out;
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
    /**
     * What another Claude Code session leaves in the environment of everything it starts. A CLI that inherits these
     * believes it is a child of that session: {@code CLAUDE_CODE_CHILD_SESSION} turns its transcript off, so the
     * conversation never reaches {@code ~/.claude/projects} and {@code claude --resume} can't list it. Pointbridge
     * clears them from every CLI and terminal it starts, so a session behaves exactly as one started by hand does.
     * Nothing else of the user's environment is touched — an API key, OAuth token or config folder is theirs.
     */
    static final List<String> CLAUDE_SESSION_MARKERS = List.of("CLAUDECODE", "CLAUDE_CODE_ENTRYPOINT",
            "CLAUDE_CODE_CHILD_SESSION", "CLAUDE_CODE_SESSION_ID", "CLAUDE_CODE_SESSION_ATTENDED",
            "CLAUDE_CODE_BRIDGE_SESSION_ID", "CLAUDE_CODE_MESSAGING_SOCKET", "CLAUDE_CODE_MESSAGING_TOKEN",
            "CLAUDE_CODE_SSE_PORT", "CLAUDE_CODE_EXECPATH", "CLAUDE_PID", "CLAUDE_EFFORT");

    static Map<String, String> environment(Turn turn) {
        Map<String, String> env = new HashMap<>();
        for (String marker : CLAUDE_SESSION_MARKERS) env.put(marker, null);
        // A one-shot Claude Code waits for its workflows before it exits; after this long with the model quiet it stops them
        // (a live CLI only reads it once its input ends, and is ended 3 s later anyway).
        if ("claude".equals(turn.agent().provider())) env.put("CLAUDE_CODE_PRINT_BG_WAIT_CEILING_MS", BG_WAIT_CEILING_MS);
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

    /**
     * An agent's extra arguments as a wrapped turn runs them: {@code --strict-mcp-config} without an {@code --mcp-config}
     * of its own can only hide the MCP servers the user configured, so it goes and the agent gets its tools. Everything
     * else the agent sets is passed through untouched.
     */
    static List<String> wrappedArgs(List<String> args) {
        if (!args.contains("--strict-mcp-config")) return args;
        for (String a : args) if (a.equals("--mcp-config") || a.startsWith("--mcp-config=")) return args;
        List<String> out = new ArrayList<>(args);
        out.removeIf("--strict-mcp-config"::equals);
        return out;
    }

    /** Told to a session whose agent's role or tools changed since it was started, before the current version. */
    static final String ROLE_CHANGED = "Your role or the tools available to you changed. This replaces what you were told at the start of this session:";

    static String input(Turn turn) { return input(turn, null); }

    /**
     * What goes to the CLI on stdin. Claude Code and the rest take the role and rules at the top of the prompt, not as a
     * system prompt: that keeps the CLI's own system prompt (and its cache) exactly as a plain session has it. A turn that
     * continues a session leaves the role out, because the session's first message already carries it; {@code toldSystem}
     * is what that session was told, so a role edited meanwhile is sent again. Qwen Code keeps the appended system prompt.
     */
    static String input(Turn turn, String toldSystem) {
        if ("qwen".equals(turn.agent().provider())) return turn.prompt();
        if (!hasSystem(turn)) return turn.prompt();
        String system = turn.system().strip();
        if (turn.resume() == null) return system + "\n\n---\n\n" + turn.prompt();
        if (toldSystem != null && !toldSystem.equals(system)) return ROLE_CHANGED + "\n\n" + system + "\n\n---\n\n" + turn.prompt();
        return turn.prompt();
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
        Once running = once.get(agentId); // the agent's own turn; a consult it answers meanwhile is stopped through its Cancel
        if (running == null) return false;
        // A CLI that can't be interrupted in place: ask its process to stop; its session (when it has one) continues next turn.
        running.interrupted().set(true);
        stopGently(running.process());
        return true;
    }

    @Override
    public void close() {
        for (LiveSession session : live.values()) session.close();
        live.clear();
    }

    /** Live CLIs (tests). */
    int liveCount() { return live.size(); }

    /** opencode's free models are sometimes refused for a few seconds ("free tier can only be used from within OpenCode"). */
    static final Pattern BUSY_PROVIDER = Pattern.compile(
            "free tier can only be used|overloaded|temporarily unavailable|service unavailable|\\b503\\b", Pattern.CASE_INSENSITIVE);
    /** Waits between attempts; usage limits are a different failure (LimitReached) and are never retried here. */
    static long[] busyBackoffMillis = {3_000, 8_000, 20_000};
    static final java.util.concurrent.atomic.AtomicInteger busyRetries = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * The listener with the session ids it reports remembered against the role this turn sent, so the next turn in that
     * session knows whether it still holds the current one. Bounded: forgetting one only means a role is sent again.
     */
    private Listener remembering(Turn turn, Listener listener) {
        String system = hasSystem(turn) ? turn.system().strip() : "";
        if (system.isEmpty()) return listener;
        return new Listener() {
            @Override public void activity(String kind, String detail, String path) { listener.activity(kind, detail, path); }
            @Override public void step(String kind, String detail, String path, String text, String call) { listener.step(kind, detail, path, text, call); }
            @Override public void result(String call, String output, Integer exit, boolean failed) { listener.result(call, output, exit, failed); }
            @Override public void doing(String text) { listener.doing(text); }
            @Override public void output(String chunk) { listener.output(chunk); }
            @Override public void note(String text) { listener.note(text); }
            @Override public void limits(int fiveHourPct, int sevenDayPct, long resetsAt) { listener.limits(fiveHourPct, sevenDayPct, resetsAt); }
            @Override public void interim(String text) { listener.interim(text); }
            @Override public void harness(Harness harness) { listener.harness(harness); }
            @Override public boolean permission(Permission permission, Decision decide) { return listener.permission(permission, decide); }
            @Override public void session(String id) {
                if (id != null) {
                    if (sessionSystem.size() > 1000) sessionSystem.clear();
                    sessionSystem.put(id, system);
                }
                listener.session(id);
            }
        };
    }

    @Override
    public String run(Turn turn, Listener listener, Cancel cancel) throws Exception {
        Listener told = remembering(turn, listener);
        try {
            return runBusyTolerant(turn, told, cancel);
        } catch (IOException e) {
            // A session that can't be continued (gone, or refused) must not cost the turn: start a fresh one.
            String why = e.getMessage() == null ? "" : e.getMessage();
            if (turn.resume() == null || cancel.cancelled() || why.startsWith("Timed out") || why.startsWith("Output exceeded")) throw e;
            told.output("(couldn't continue the earlier session: " + clip(why, 160) + "; starting a fresh one)\n");
            // The session is gone, not just a turn that went wrong: the agent is told it lost the thread and the chat says so,
            // because a fresh answer that pretends to remember is worse than one that says it doesn't.
            if (!LOST_SESSION.matcher(why).find()) return runWithThinking(turn.fresh(), told, cancel);
            resumeRetries.incrementAndGet();
            told.step("warn", "Couldn't continue the earlier session; starting a fresh one", null, why, null);
            told.note(turn.agent().name() + "'s earlier session couldn't be continued; it started a fresh one.");
            return runBusyTolerant(turn.fresh(RunnerPrompts.LOST_SESSION), told, cancel);
        }
    }

    /**
     * Runs a turn, waiting out a provider that is briefly refusing (opencode's free tier, a rate limit): the turn is worth
     * more than the few seconds, and a refusal that isn't transient still fails on the last attempt.
     */
    private String runBusyTolerant(Turn turn, Listener listener, Cancel cancel) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return runWithThinking(turn, listener, cancel);
            } catch (IOException e) {
                String why = e.getMessage() == null ? "" : e.getMessage();
                if (attempt >= busyBackoffMillis.length || cancel.cancelled() || !BUSY_PROVIDER.matcher(why).find()) throw e;
                long wait = busyBackoffMillis[attempt];
                busyRetries.incrementAndGet();
                listener.output("(" + Providers.label(turn.agent().provider()) + " is busy: " + clip(why, 120) + "; retrying in " + wait / 1000 + "s)\n");
                listener.step("warn", Providers.label(turn.agent().provider()) + " is busy, retrying in " + wait / 1000 + "s", null, why, null);
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                cancel.check();
            }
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
                case "qwen" -> qwenCommand(turn, executables.isEmpty() ? allowRules("qwen", turn) : List.of());
                default -> claudeCommand(turn, executables.isEmpty() ? allowRules("claude", turn) : List.of());
            };
            String input = input(turn, turn.resume() == null ? null : sessionSystem.get(turn.resume()));
            if (liveSessions && useLive && turn.conversational() && "claude".equals(provider)) {
                List<String> started = new ArrayList<>(command);
                // After "claude -p": messages arrive on stdin, and each is echoed when the model takes it.
                started.addAll(2, liveFlags(turn));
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
            String onceKey = onceKey(turn);
            once.put(onceKey, running);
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
                        // A workflow's progress repeats its whole state several times a second: it counts toward neither the
                        // cap nor the raw output, which gets a short line about it now and then instead.
                        String progress = stream instanceof ClaudeStream ? ClaudeStream.progressTask(line) : null;
                        if (progress == null) {
                            total += line.length() + 1;
                            if (total > OUTPUT_CAP) { overflow = true; terminate(process); break; }
                            listener.output((line.length() > 4000 ? line.substring(0, 4000) + " …" : line) + "\n");
                        }
                        stream.line(line, listener);
                        if (progress != null) {
                            String condensed = ((ClaudeStream) stream).condensed(progress);
                            if (condensed != null) listener.output(condensed + "\n");
                        }
                    }
                }
                int code = process.waitFor();
                errors.join(2000);
                if (stream instanceof ClaudeStream) {
                    String stopped = null;
                    for (String l : stderr.text().split("\\R")) if (l.contains("Background tasks still running after")) stopped = l.strip();
                    if (stopped != null) listener.step("error", "Claude Code stopped a workflow still running after 60 minutes", null, stopped, null);
                }
                if (cancel.cancelled()) throw new Stopped();
                if (running.interrupted().get()) {
                    if (stream.sessionId != null && !stream.reported && resumable(provider)) listener.session(stream.sessionId);
                    throw new Interrupted();
                }
                if (expired.get()) throw new IOException("Timed out after " + TIMEOUT_SECONDS / 60 + " minutes.");
                if (overflow) throw new IOException("Output exceeded " + OUTPUT_CAP / 1_000_000 + " MB; the turn was stopped.");
                String reply = stream.finish(code, stderr.text(), lastMessage);
                if (stream.sessionId != null && !stream.reported && resumable(provider)) listener.session(stream.sessionId);
                return reply;
            } finally {
                once.remove(onceKey, running);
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
        boolean reuse = session != null && session.alive() && !session.running() && !session.owes() && session.signature.equals(signature)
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
            // Background Bash and Agent calls stay off (nothing of the main loop runs unattended). Workflows still run;
            // LiveSession.Claude keeps the turn open until they end.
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
            // A CLI that still owes the turn work of its own (a workflow left running, a follow-up turn that never came) would
            // answer into whoever talks to it next: end it now, and let the next turn resume its session in a fresh process.
            if (!used.alive() || cancel.cancelled() || used.owes()) {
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
    static void stopGently(Process p) { stopGently(p, interruptGraceMillis); }

    /**
     * Asks a CLI to stop and lets it wind down: its input ends, then SIGTERM, then SIGKILL once the grace is up. A CLI that
     * writes its session out or flushes a log on the way down gets the chance to; {@link #terminate} is the hard kill the
     * timeout watchdog and the output cap still want. Never blocks the caller.
     */
    static void stopGently(Process p, long graceMillis) {
        if (p == null) return;
        List<ProcessHandle> children = p.descendants().toList();
        Thread.ofPlatform().name("pointbridge-stop").start(() -> {
            try { p.getOutputStream().close(); } catch (IOException ignored) { /* already closed */ }
            children.forEach(ProcessHandle::destroy);
            p.destroy();
            try {
                if (!p.waitFor(graceMillis, TimeUnit.MILLISECONDS)) {
                    children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        });
    }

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

        /** Whether a later turn can continue this CLI's session; only then is the id worth reporting. */
        boolean resumableSession() { return false; }

        /** The session has been given to this turn's listener: the end-of-turn report would only repeat it. */
        boolean reported;

        /**
         * The session id, the moment the CLI says it — not at the end of the turn. Whatever ends the turn (an interrupt, a
         * force stop, the timeout, the output cap, a crash) then still leaves the chat pointing at the conversation that ran.
         */
        void session(String id, Listener l) {
            if (id == null || sessionId != null) return;
            sessionId = id;
            if (!resumableSession()) return;
            reported = true;
            l.session(id);
        }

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
        /** What the turn ran as when it wasn't what was asked for, the models the result reports, and why it ended. */
        String fellBackTo, ranAs, stopReason;
        long subagents, apiRetries;
        @Override boolean resumableSession() { return true; }
        Boolean isError;
        boolean rateLimited;
        Double cost;
        Long apiStatus;

        ClaudeStream(Path dir) { super(dir); }

        /** Slash commands with their descriptions, once the initialize control response gives them (else the init names). */
        volatile List<AgentBackend.Command> commands = List.of();
        private boolean harnessSent;

        /**
         * What the CLI loaded, from its init event: shown in a native chat so the session's memory, skills, MCP servers and
         * commands are visible. Sent once per turn; the richer command list (descriptions, hints) replaces it when
         * {@link LiveSession.Claude} asks for it.
         */
        void harness(Map<String, Object> event, AgentBackend.Listener l) {
            List<AgentBackend.Command> named = new ArrayList<>(commands);
            if (named.isEmpty()) for (String name : names(event, "slash_commands")) named.add(new AgentBackend.Command(name, "", ""));
            l.harness(new AgentBackend.Harness(Json.str(event, "session_id"), Json.str(event, "model"), Json.str(event, "permissionMode"),
                    Json.str(event, "output_style"), Json.str(event, "memory_paths", "auto"), named,
                    names(event, "skills"), mcpNames(event), names(event, "plugins"), names(event, "agents")));
            harnessSent = true;
        }

        /** Whether this stream already reported its harness (a later command list is only worth sending if it did). */
        boolean harnessSent() { return harnessSent; }

        /** MCP server names: the CLI lists objects with a name, or plain strings in older versions. */
        private static List<String> mcpNames(Map<String, Object> event) {
            List<String> out = new ArrayList<>();
            for (Object value : Json.list(event, "mcp_servers")) {
                if (value instanceof String name) { if (!name.isBlank()) out.add(name); continue; }
                String name = Json.str(value, "name");
                if (name != null && !name.isBlank()) out.add(name + (Json.str(value, "status") == null ? "" : " (" + Json.str(value, "status") + ")"));
            }
            return out;
        }

        String product() { return "Claude Code"; }

        /**
         * The plan's windows from a {@code rate_limit_event}: how much of the five-hour and seven-day allowance is used, and
         * when the short window resets. Claude Code sends {@code rate_limit_info.unifiedWindows} as an <em>object</em> keyed
         * by window name ({@code five_hour}, {@code seven_day}), each {@code {utilization, resetsAt}}, where utilization is a
         * fraction and may legitimately pass 1 once a window is over its cap. A plain {@code rate_limit_info.utilization}
         * with a {@code rateLimitType} is read as the fallback, and a list shape is still accepted in case it comes back.
         */
        void windows(Map<String, Object> event, Listener l) {
            Map<String, Object> info = Json.map(event, "rate_limit_info");
            Map<String, Object> named = Json.map(event, "rate_limit_info", "unifiedWindows");
            if (named == null) named = Json.map(event, "unifiedWindows");
            int five = -1, seven = -1;
            long resets = 0;
            if (named != null && !named.isEmpty()) {
                for (Map.Entry<String, Object> e : named.entrySet()) {
                    int pct = usedPct(e.getValue());
                    if (pct < 0) continue;
                    if (shortWindow(e.getKey())) {
                        five = pct;
                        long at = resetsAt(e.getValue());
                        if (at > 0) resets = at;
                    } else if (longWindow(e.getKey())) {
                        seven = Math.max(seven, pct);
                    }
                }
            } else {
                for (Object w : Json.list(event, "rate_limit_info", "unifiedWindows")) {
                    int pct = usedPct(w);
                    if (pct < 0) continue;
                    String kind = (Json.strOr(w, "", "windowType") + " " + Json.strOr(w, "", "window") + " " + Json.strOr(w, "", "type"));
                    if (shortWindow(kind)) {
                        five = pct;
                        long at = resetsAt(w);
                        if (at > 0) resets = at;
                    } else if (longWindow(kind)) {
                        seven = Math.max(seven, pct);
                    }
                }
            }
            if (five < 0 && seven < 0 && info != null) {
                // One window at a time, named by rateLimitType.
                int pct = usedPct(info);
                String kind = Json.strOr(info, "", "rateLimitType");
                if (pct >= 0 && shortWindow(kind)) { five = pct; resets = resetsAt(info); }
                else if (pct >= 0 && longWindow(kind)) { seven = pct; }
            }
            if (five >= 0 || seven >= 0) l.limits(five, seven, resets);
        }

        /** A window's utilization as a whole percent, clamped to 100 (the CLI reports over-cap windows above 1); -1: absent. */
        private static int usedPct(Object window) {
            Double used = Json.num(window, "utilization");
            if (used == null) used = Json.num(window, "utilizationPercent");
            if (used == null) used = Json.num(window, "percentUsed");
            if (used == null) return -1;
            return Math.max(0, Math.min(100, (int) Math.round(used * 100)));
        }

        /** A window's reset time in epoch millis (the CLI sends epoch seconds); 0: absent. */
        private static long resetsAt(Object window) {
            Double at = Json.num(window, "resetsAt");
            if (at == null) at = Json.num(window, "resets_at");
            if (at == null) return 0;
            return at > 4_000_000_000L ? at.longValue() : at.longValue() * 1000;
        }

        private static boolean shortWindow(String name) {
            String k = name.toLowerCase(Locale.ROOT);
            return k.contains("five") || k.contains("5h") || k.contains("hour");
        }

        private static boolean longWindow(String name) {
            String k = name.toLowerCase(Locale.ROOT);
            return k.contains("seven") || k.contains("7d") || k.contains("week") || k.contains("day");
        }

        @Override
        void line(String raw, Listener l) {
            Map<String, Object> event = Json.object(raw);
            if (event == null) { stray(raw); return; }
            switch (Json.strOr(event, "", "type")) {
                case "system" -> {
                    switch (Json.strOr(event, "", "subtype")) {
                        case "init" -> {
                            session(Json.str(event, "session_id"), l);
                            model = Json.str(event, "model");
                            l.doing("Starting" + (model == null ? "" : " " + model));
                            harness(event, l);
                        }
                        case "task_started" -> taskStarted(event, l);
                        case "task_progress" -> taskProgress(event, l);
                        case "task_updated" -> {
                            Workflow wf = workflows.get(Json.strOr(event, "", "task_id"));
                            String status = Json.str(event, "patch", "status");
                            if (wf != null && status != null) wf.status = status;
                        }
                        case "task_notification" -> taskNotification(event, l);
                        // The model was not the one that was asked for. On a plan paid for Opus this matters enough to say.
                        case "model_fallback", "model_refusal_fallback", "model_consent_fallback" -> {
                            String to = Json.str(event, "fallback_model");
                            if (to == null) to = Json.str(event, "model");
                            String from = Json.str(event, "original_model");
                            if (from == null) from = Json.str(event, "original_model_name");
                            // model_refusal_fallback carries no model, only what it did about the refusal.
                            String why = Json.strOr(event, "", "trigger");
                            if (why.isBlank()) why = Json.strOr(event, "", "direction");
                            if (to != null) model = to;
                            fellBackTo = to;
                            String title = to == null ? "Running another model" : "Running " + to;
                            if (from != null && !from.equals(to)) title += " instead of " + from;
                            if (!why.isBlank()) title += " — " + oneLine(why, 60);
                            l.step("warn", title, null, Json.str(event, "content"), null);
                        }
                        case "compact_boundary" -> l.step("warn", "Context compacted", null, null, null);
                        case "api_error", "api_retry" -> {
                            apiRetries++;
                            l.step("warn", "API error, retrying (" + apiRetries + ")", null, Json.str(event, "error"), null);
                        }
                        case "permission_denied" -> {
                            String why = Json.str(event, "message");
                            if (why == null) why = Json.str(event, "decision_reason");
                            l.step("error", "Denied: " + Json.strOr(event, "a tool", "tool_name"), null, why, null);
                        }
                        case "turn_duration", "post_turn_summary" -> { /* folded into the turn's summary */ }
                        default -> { }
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
                    windows(event, l);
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
                    // Tools the CLI refused: the agent may have worked around them silently, so each one is shown.
                    for (Object denial : Json.list(event, "permission_denials")) {
                        String tool = Json.strOr(denial, "a tool", "tool_name");
                        // What was refused lives in tool_input: for Bash that is the command itself, which is the whole point.
                        Map<String, Object> input = Json.map(denial, "tool_input");
                        String what = Json.str(denial, "tool_input", "command");
                        if (what == null) what = Json.str(denial, "tool_input", "file_path");
                        if (what == null && input != null && !input.isEmpty()) what = Json.write(input);
                        l.step("error", "Denied: " + tool + (what == null ? "" : " " + oneLine(what, 120)), null,
                                input == null ? null : Json.write(input), null);
                    }
                    // The model that actually ran and what the subagents cost, for the turn's summary.
                    Map<String, Object> usage = Json.map(event, "modelUsage");
                    if (usage != null && !usage.isEmpty()) ranAs = String.join(", ", usage.keySet());
                    Double agents = Json.num(event, "subagent_stats", "spawned");
                    if (agents != null) subagents = agents.longValue();
                    stopReason = Json.str(event, "stop_reason");
                    if (stopReason == null) stopReason = Json.str(event, "terminal_reason");
                    // What the turn actually was, when that isn't what was asked for: the model that ran (a plan paid for
                    // Opus can quietly serve Sonnet), how many subagents it spent, and an ending that wasn't a finished turn.
                    List<String> notes = new ArrayList<>();
                    if (ranAs != null && !ranAs.isBlank() && (model == null || !ranAs.contains(model))) notes.add("ran as " + oneLine(ranAs, 80));
                    if (fellBackTo != null && (ranAs == null || !ranAs.contains(fellBackTo))) notes.add("fell back to " + fellBackTo);
                    if (subagents > 0) notes.add(subagents + (subagents == 1 ? " subagent" : " subagents"));
                    if (stopReason != null && !stopReason.isBlank() && !"end_turn".equals(stopReason)) notes.add("ended: " + oneLine(stopReason, 60));
                    if (!notes.isEmpty()) l.step("warn", String.join(" · ", notes), null, null, null);
                    session(Json.str(event, "session_id"), l);
                    // The model has answered, but a workflow it started still runs: the turn waits for it.
                    for (Workflow wf : workflows.values()) {
                        if (!wf.running()) continue;
                        l.doing("Waiting for workflow " + wf.name);
                        break;
                    }
                }
                default -> { /* thinking_tokens, stream deltas and future events are ignored */ }
            }
        }

        // ── Workflows (Claude Code's Workflow tool, on ultracode) ─────────

        /** One agent of a workflow, as its progress reports it. */
        static final class WorkflowAgent {
            long index, phase = -1, tokens, toolCalls, durationMs, attempt = 1;
            /** When the agent actually started (0: only queued — Claude Code reports both as state "start"). */
            long startedAt;
            String label = "", model = "", state = "";
        }

        /** A workflow the agent started: what its progress and notifications said so far. */
        static final class Workflow {
            final String taskId;
            String call, name, description, status = "running", summary, result;
            /** Phases by their index (as the CLI numbers them), with their titles. */
            final TreeMap<Long, String> phases = new TreeMap<>();
            final LinkedHashMap<Long, WorkflowAgent> agents = new LinkedHashMap<>();
            long tokens, toolUses, durationMs;
            long shownDoing, shownTree, shownOutput;

            Workflow(String taskId) { this.taskId = taskId; }

            boolean running() { return "running".equals(status) || "pending".equals(status); }

            int done() {
                int n = 0;
                for (WorkflowAgent a : agents.values()) if ("done".equals(agentState(a))) n++;
                return n;
            }

            /** The title of the phase work is happening in: the latest running agent's, else the last phase. */
            String currentPhase() {
                WorkflowAgent running = null;
                for (WorkflowAgent a : agents.values()) if (agentState(a).equals("running") || agentState(a).startsWith("retry")) running = a;
                if (running != null && phases.containsKey(running.phase)) return phases.get(running.phase);
                return phases.isEmpty() ? null : phases.lastEntry().getValue();
            }
        }

        /** Workflows this stream saw start, by background task id. */
        final Map<String, Workflow> workflows = new LinkedHashMap<>();

        /** Throttles for the turn's status line, its tree in the process view and the condensed Live output line (ms). */
        static long doingEvery = 1000, treeEvery = 2000, outputEvery = 5000;

        /** The task id when a raw stdout line is a system/task_progress event, else null (cheap: most lines never parse twice). */
        static String progressTask(String raw) {
            if (raw == null || !raw.contains("task_progress")) return null;
            Map<String, Object> event = Json.object(raw);
            if (event == null || !"system".equals(Json.str(event, "type")) || !"task_progress".equals(Json.str(event, "subtype"))) return null;
            return Json.strOr(event, "", "task_id");
        }

        /** A short Live output line about a workflow's progress, at most once every {@link #outputEvery} per workflow; null otherwise. */
        String condensed(String taskId) {
            Workflow wf = workflows.get(taskId);
            if (wf == null) return null;
            long now = System.currentTimeMillis();
            if (now - wf.shownOutput < outputEvery) return null;
            wf.shownOutput = now;
            return "(workflow " + wf.name + ": " + (wf.description == null ? "" : wf.description) + " · " + wf.done() + "/" + wf.agents.size()
                    + " agents · " + kilo(wf.tokens) + "k tokens)";
        }

        private Workflow workflow(Map<String, Object> event, boolean create) {
            String id = Json.str(event, "task_id");
            if (id == null) return null;
            Workflow wf = workflows.get(id);
            if (wf == null && create) {
                wf = new Workflow(id);
                wf.name = firstNonBlank(Json.str(event, "workflow_name"), "workflow");
                workflows.put(id, wf);
            }
            if (wf != null && wf.call == null) wf.call = Json.str(event, "tool_use_id");
            return wf;
        }

        private void taskStarted(Map<String, Object> event, Listener l) {
            if (!"local_workflow".equals(Json.str(event, "task_type"))) return;
            Workflow wf = workflow(event, true);
            wf.name = firstNonBlank(Json.str(event, "workflow_name"), wf.name);
            wf.description = firstNonBlank(Json.str(event, "description"), wf.description);
            l.doing("Workflow " + wf.name + " running");
        }

        private void taskProgress(Map<String, Object> event, Listener l) {
            Object progress = Json.at(event, "workflow_progress");
            Workflow wf = workflow(event, progress instanceof List<?>);
            if (wf == null) return;
            if (wf.description == null) wf.description = Json.str(event, "summary");
            usage(wf, event);
            // Some progress events carry only the usage: the phases and agents known so far stay.
            if (progress instanceof List<?> items) for (Object item : items) {
                switch (Json.strOr(item, "", "type")) {
                    case "workflow_phase" -> {
                        Double index = Json.num(item, "index");
                        if (index != null) wf.phases.put(index.longValue(), Json.strOr(item, "", "title"));
                    }
                    case "workflow_agent" -> {
                        Double index = Json.num(item, "index");
                        if (index == null) continue;
                        WorkflowAgent a = wf.agents.computeIfAbsent(index.longValue(), k -> new WorkflowAgent());
                        a.index = index.longValue();
                        Double phase = Json.num(item, "phaseIndex"), tokens = Json.num(item, "tokens"), tools = Json.num(item, "toolCalls"),
                                duration = Json.num(item, "durationMs"), attempt = Json.num(item, "attempt");
                        if (phase != null) a.phase = phase.longValue();
                        if (phase != null && !wf.phases.containsKey(phase.longValue()) && Json.str(item, "phaseTitle") != null)
                            wf.phases.put(phase.longValue(), Json.str(item, "phaseTitle"));
                        a.label = firstNonBlank(Json.str(item, "label"), a.label);
                        a.model = firstNonBlank(Json.str(item, "model"), a.model);
                        a.state = firstNonBlank(Json.str(item, "state"), a.state);
                        if (tokens != null) a.tokens = tokens.longValue();
                        if (tools != null) a.toolCalls = tools.longValue();
                        if (duration != null) a.durationMs = duration.longValue();
                        if (attempt != null) a.attempt = attempt.longValue();
                        Double started = Json.num(item, "startedAt");
                        if (started != null) a.startedAt = started.longValue();
                    }
                    default -> { }
                }
            }
            long now = System.currentTimeMillis();
            if (now - wf.shownDoing >= doingEvery) {
                wf.shownDoing = now;
                String phase = wf.currentPhase();
                l.doing("Workflow " + wf.name + (phase == null || phase.isBlank() ? "" : " · " + phase) + " · " + wf.done() + "/" + wf.agents.size()
                        + " agents · " + kilo(wf.tokens) + "k tokens");
            }
            if (now - wf.shownTree >= treeEvery && wf.call != null) {
                wf.shownTree = now;
                l.result(wf.call, tree(wf), null, false);
            }
        }

        private void taskNotification(Map<String, Object> event, Listener l) {
            Workflow wf = workflow(event, false);
            if (wf == null) return;
            String status = Json.strOr(event, "completed", "status");
            wf.summary = Json.str(event, "summary");
            usage(wf, event);
            switch (status) {
                case "completed" -> {
                    wf.status = "completed";
                    wf.result = outputResult(Json.str(event, "output_file"));
                    if (wf.call != null) l.result(wf.call, tree(wf), null, false);
                }
                case "failed" -> {
                    wf.status = "failed";
                    if (wf.call != null) l.result(wf.call, tree(wf), null, true);
                    String why = wf.summary == null || wf.summary.isBlank() ? "no reason given" : wf.summary;
                    l.step("error", "Workflow " + wf.name + " failed: " + oneLine(why, 160), null, why, null);
                }
                default -> {
                    // Stopped by an interrupt or killed: not the agent's failure, like a cut-off tool call.
                    wf.status = "stopped";
                    if (wf.call != null) l.result(wf.call, tree(wf), null, false);
                }
            }
        }

        private static void usage(Workflow wf, Map<String, Object> event) {
            Double tokens = Json.num(event, "usage", "total_tokens"), tools = Json.num(event, "usage", "tool_uses"), duration = Json.num(event, "usage", "duration_ms");
            if (tokens != null) wf.tokens = tokens.longValue();
            if (tools != null) wf.toolUses = tools.longValue();
            if (duration != null) wf.durationMs = duration.longValue();
        }

        /** A completed workflow's result from its output file (at most 64 KB read; its "result", clipped to 1500 characters). */
        static String outputResult(String file) {
            if (file == null || file.isBlank()) return null;
            try {
                Path path = Path.of(file);
                if (!Files.isRegularFile(path)) return null;
                byte[] bytes;
                try (InputStream in = Files.newInputStream(path)) { bytes = in.readNBytes(64_000); }
                Map<String, Object> output = Json.object(new String(bytes, StandardCharsets.UTF_8));
                Object result = output == null ? null : output.get("result");
                if (result == null) return null;
                return clip(result instanceof String s ? s : Json.write(result), 1500);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        /**
         * What a workflow agent's state reads as: queued, running, done, failed or retry n. Claude Code reports an agent
         * waiting for its turn as state "start" like a running one, with no {@code startedAt}: that's what tells them apart.
         */
        static String agentState(WorkflowAgent a) {
            String state = a.state == null ? "" : a.state.toLowerCase(Locale.ROOT);
            return switch (state) {
                case "done", "completed", "complete", "success", "succeeded" -> "done";
                case "failed", "error", "errored" -> "failed";
                case "queued", "pending", "waiting" -> "queued";
                case "start", "progress" -> a.startedAt == 0 ? "queued" : (a.attempt > 1 ? "retry " + (a.attempt - 1) : "running");
                default -> a.attempt > 1 ? "retry " + (a.attempt - 1) : "running";
            };
        }

        /** "haiku" for claude-haiku-4-5-20251001; other models as given. */
        static String shortModel(String model) {
            if (model == null) return "";
            String m = model.toLowerCase(Locale.ROOT);
            for (String family : List.of("haiku", "sonnet", "opus", "fable")) if (m.contains(family)) return family;
            return model;
        }

        static String kilo(long tokens) { return String.format(Locale.ROOT, "%.1f", tokens / 1000.0); }

        private static String firstNonBlank(String a, String b) { return a != null && !a.isBlank() ? a : b; }

        /**
         * A workflow as plain text for its step's output: each phase with its agents, the result once it completed, and the
         * totals last (a long output keeps its end).
         */
        static String tree(Workflow wf) {
            StringBuilder b = new StringBuilder();
            int lines = 0, hidden = 0;
            List<Long> order = new ArrayList<>(wf.phases.keySet());
            List<WorkflowAgent> unphased = new ArrayList<>();
            for (WorkflowAgent a : wf.agents.values()) if (!wf.phases.containsKey(a.phase)) unphased.add(a);
            for (int i = 0; i <= order.size(); i++) {
                List<WorkflowAgent> in = new ArrayList<>();
                if (i < order.size()) {
                    for (WorkflowAgent a : wf.agents.values()) if (a.phase == order.get(i)) in.add(a);
                    int done = 0;
                    for (WorkflowAgent a : in) if (agentState(a).equals("done")) done++;
                    String title = wf.phases.get(order.get(i));
                    b.append("Phase ").append(i + 1).append(title == null || title.isBlank() ? "" : " · " + title)
                            .append(" — ").append(done).append(" of ").append(in.size()).append(" done\n");
                } else {
                    if (unphased.isEmpty()) break;
                    in = unphased;
                    if (!order.isEmpty()) b.append("Other agents\n");
                }
                for (WorkflowAgent a : in) {
                    if (lines >= 60) { hidden++; continue; }
                    lines++;
                    String state = agentState(a);
                    b.append("  ").append(String.format(Locale.ROOT, "%-9s", state)).append(a.label.isBlank() ? "agent " + a.index : a.label);
                    if (!state.equals("queued")) {
                        if (!a.model.isBlank()) b.append(" · ").append(shortModel(a.model));
                        b.append(" · ").append(kilo(a.tokens)).append("k tokens · ").append(a.toolCalls).append(a.toolCalls == 1 ? " tool" : " tools");
                        if (!state.equals("running") && a.durationMs > 0) b.append(" · ").append(AgentProcess.duration(a.durationMs / 1000));
                    }
                    b.append('\n');
                }
            }
            if (hidden > 0) b.append("… ").append(hidden).append(hidden == 1 ? " more agent\n" : " more agents\n");
            if (wf.result != null && !wf.result.isBlank()) b.append("Result: ").append(wf.result.strip()).append('\n');
            b.append("Workflow ").append(wf.name).append(": ").append(wf.description == null ? "" : wf.description).append(" — ").append(wf.status)
                    .append(" · ").append(kilo(wf.tokens)).append("k tokens · ").append(wf.toolUses).append(wf.toolUses == 1 ? " tool call" : " tool calls")
                    .append(" · ").append(AgentProcess.duration(wf.durationMs / 1000));
            return b.toString();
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
                    HelpDesk.Label ask = HelpDesk.stepFor(full);
                    if (ask != null) { l.doing(ask.doing()); l.step("ask", ask.title(), null, full, call); return; }
                    l.doing("Running " + clip(command, 60));
                    l.step("command", command, null, fuller(command, full), call);
                }
                case "Task", "Agent" -> {
                    String description = Json.str(input, "description");
                    l.doing("Delegating " + clip(description, 50));
                    l.step("task", "Subagent: " + oneLine(description == null ? "" : description, 160), null, Json.str(input, "prompt"), call);
                }
                case "Workflow" -> {
                    String path = Json.str(input, "scriptPath");
                    String script = "inline script";
                    try {
                        if (path != null && !path.isBlank() && Path.of(path).getFileName() != null) script = Path.of(path).getFileName().toString().replaceFirst("\\.m?js$", "");
                    } catch (InvalidPathException ignored) {
                        // keep the generic name
                    }
                    l.doing("Starting workflow " + script);
                    l.step("workflow", "Workflow " + script, null, path, call);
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

        // Qwen Code has no --resume: its session id is never worth reporting.
        @Override boolean resumableSession() { return false; }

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
                    HelpDesk.Label ask = HelpDesk.stepFor(full);
                    if (ask != null) { l.doing(ask.doing()); l.step("ask", ask.title(), null, full, call); return; }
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
        @Override boolean resumableSession() { return true; }

        final StringBuilder errors = new StringBuilder();
        String replyMessage, finishReason;
        final StringBuilder reply = new StringBuilder();

        OpencodeStream(Path dir) { super(dir); }

        @Override
        void line(String raw, Listener l) {
            Map<String, Object> event = Json.object(raw);
            if (event == null) { stray(raw); return; }
            session(Json.str(event, "sessionID"), l);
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
                    HelpDesk.Label ask = HelpDesk.stepFor(full);
                    if (ask != null) { l.doing(ask.doing()); l.step("ask", ask.title(), null, full, call); }
                    else { l.doing("Running " + clip(command, 60)); l.step("command", command, null, fuller(command, full), call); }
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
                case "thread.started" -> session(Json.str(event, "thread_id"), l); // codex exec has no resume: not reported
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
                case "command_execution" -> {
                    HelpDesk.Label ask = HelpDesk.stepFor(stripShell(Json.str(item, "command")));
                    l.doing(ask != null ? ask.doing() : "Running " + clip(oneLine(stripShell(Json.str(item, "command")), 200), 60));
                }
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
                    HelpDesk.Label ask = HelpDesk.stepFor(full);
                    if (ask != null) l.step("ask", ask.title(), null, full, call);
                    else l.step("command", command + (exit != null && exit != 0 ? " (exit " + exit.longValue() + ")" : ""), null, fuller(command, full), call);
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
