import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/**
 * Claude mode: the project is a list of Claude Code sessions instead of a team. A session is exactly {@code claude}
 * running in a folder the user picked — Pointbridge only carries the conversation, so nothing it knows about teams,
 * routing, plans, reports or testers is ever built into a prompt or costs a token.
 *
 * <p>Closing a session doesn't throw it away: it moves to {@link #closed()}, keeping its name, folder, model and its
 * chat, so it can be reopened later and carry on the CLI conversation it had. Only "Delete for good" removes it.
 *
 * <p>Each session becomes a {@link Team.Agent} in native mode, alone in its own bubble: the runner's chat path (which
 * already sends a native agent the user's text and nothing else) drives it, while every coordination path needs a bubble
 * with members or children and so can never fire. Sessions live beside the team in the workspace, so switching modes
 * keeps both.
 */
final class ClaudeSessions {
    /** What a session runs when nothing else was asked for: Claude Code itself, exactly as a terminal would run it. */
    static final String DEFAULT_COMMAND = "claude --dangerously-skip-permissions";

    /**
     * A session: a name, the folder it runs in, the command it runs (Claude Code itself) and the terminal it runs in.
     * {@code model}, {@code effort} and {@code args} are what older Pointbridges put on the command line; they are kept
     * so an old project still reads, and {@link #load} folds them into the command instead of passing them itself.
     */
    /**
     * The two ways to work sessions, and the only difference between them is what you are looking at.
     *
     * <p>{@link #CHAT} is Pointbridge's own chat: you type a message, the answer arrives as messages with
     * the CLI's thinking, tool calls, permission and plan cards under them, and the CLI's own menus —
     * resume, commands, model, effort — are buttons. {@link #TERMINAL} is Claude Code's text interface
     * itself, running in a pty.
     *
     * <p>ONE SETTING FOR THE PROJECT, not a switch per session. A session that is a chat here and a
     * terminal there is two different things to learn, and the answer to "why can't I type in this
     * chat" should never be "because that one is a terminal". Settings picks it; everything follows.
     */
    static final String CHAT = "chat", TERMINAL = "terminal";

    /**
     * The permission modes Claude Code cycles with Shift+Tab, as Pointbridge offers them. {@code ASK} is
     * the CLI's own default — it asks before it acts — and the rest are what the CLI calls them.
     */
    static final String ASK = "", ACCEPT_EDITS = "acceptEdits", PLAN = "plan", BYPASS = "bypassPermissions";

    /** What each one is called where a person reads it. */
    static String permissionLabel(String mode) {
        return switch (mode == null ? "" : mode) {
            case ACCEPT_EDITS -> "Accept edits";
            case PLAN -> "Plan";
            case BYPASS -> "Bypass permissions";
            default -> "Ask first";
        };
    }

    /** The next one round the cycle, in the CLI's own order. */
    static String nextPermission(String mode) {
        return switch (mode == null ? "" : mode) {
            case ASK -> ACCEPT_EDITS;
            case ACCEPT_EDITS -> PLAN;
            case PLAN -> BYPASS;
            default -> ASK;
        };
    }

    record Session(String id, String name, String dir, String model, String effort, String args, long created,
                   String command, String terminal, String permission) {
        Session {
            name = name == null || name.isBlank() ? "Claude" : name;
            dir = dir == null ? "" : dir;
            model = model == null ? "" : model;
            effort = effort == null ? "" : effort;
            args = args == null ? "" : args;
            command = command == null || command.isBlank() ? DEFAULT_COMMAND : command.strip();
            terminal = terminal == null ? "" : terminal.strip();
            permission = switch (permission == null ? "" : permission.strip()) {
                case ACCEPT_EDITS -> ACCEPT_EDITS;
                case PLAN -> PLAN;
                case BYPASS -> BYPASS;
                default -> ASK;
            };
        }

        /** A session as older code wrote one: the default command, no terminal yet. */
        Session(String id, String name, String dir, String model, String effort, String args, long created) {
            this(id, name, dir, model, effort, args, created, "", "", ASK);
        }

        Session renamed(String newName) { return new Session(id, newName, dir, model, effort, args, created, command, terminal, permission); }

        Session in(String folder) { return new Session(id, name, folder, model, effort, args, created, command, terminal, permission); }

        Session with(String newModel, String newEffort, String newArgs) { return new Session(id, name, dir, newModel, newEffort, newArgs, created, command, terminal, permission); }

        /** The same session running {@code newCommand} ("" puts {@link #DEFAULT_COMMAND} back). */
        Session running(String newCommand) { return new Session(id, name, dir, model, effort, args, created, newCommand, terminal, permission); }

        /** The same session bound to terminal {@code id} ("" when it has none). */
        Session inTerminal(String terminalId) { return new Session(id, name, dir, model, effort, args, created, command, terminalId, permission); }


        /** The folder the session runs in, or {@code project} when it follows the project. */
        Path folder(Path project) { return dir.isBlank() ? project : Path.of(dir); }

        /** A native Claude Code agent: no role, no rules, its own folder. */
        /** The same session asking for a different permission mode. */
        Session asking(String mode) { return new Session(id, name, dir, model, effort, args, created, command, terminal, mode); }

        /**
         * A native Claude Code agent: no role, no rules, its own folder — and THE COMMAND'S OWN FLAGS.
         *
         * <p>That last part is the whole of a bug worth remembering. A session's command is what runs in
         * a terminal, and the chat builds its own command line, so a command of
         * {@code claude --dangerously-skip-permissions} did nothing at all in a chat: the chat asked for
         * permission on every tool while the setting plainly said not to. The flags after the program
         * name are the user's answer to "how should this session run", and both views now carry them.
         */
        Team.Agent agent() {
            return new Team.Agent(id, name, "claude", model, "", "", effort, chatArgs(), false, true, dir);
        }

        /** The flags a chat turn runs with: the command's own, the permission mode, then any extra arguments. */
        String chatArgs() {
            StringBuilder out = new StringBuilder(commandFlags());
            String flag = permissionFlag();
            if (!flag.isEmpty() && !mentionsPermission(out.toString())) out.append(out.isEmpty() ? "" : " ").append(flag);
            if (!args.isBlank()) out.append(out.isEmpty() ? "" : " ").append(args.strip());
            return out.toString();
        }

        /** Everything after {@code claude} in the command; empty when the command runs something else entirely. */
        String commandFlags() {
            List<String> words;
            try {
                words = CliAgent.splitArgs(command);
            } catch (RuntimeException e) {
                return "";
            }
            if (words.isEmpty()) return "";
            String program = words.getFirst();
            int slash = program.lastIndexOf('/');
            if (!"claude".equals(slash < 0 ? program : program.substring(slash + 1))) return "";
            return String.join(" ", words.subList(1, words.size()));
        }

        /** The flag this permission mode is, as the CLI takes it ({@code ASK} is the CLI's own default: none). */
        String permissionFlag() {
            return switch (permission) {
                case BYPASS -> "--dangerously-skip-permissions";
                case ACCEPT_EDITS, PLAN -> "--permission-mode " + permission;
                default -> "";
            };
        }
    }

    /** Whether a command line already says something about permissions, so nothing of ours is added on top. */
    static boolean mentionsPermission(String text) {
        return text != null && (text.contains("--dangerously-skip-permissions") || text.contains("--permission-mode"));
    }

    /** A session the user closed: the record it had, and when it was closed. Its chat and CLI conversation are kept. */
    record Closed(Session session, long closedAt) { }

    /** Sessions in the order they show, oldest first. */
    private final List<Session> sessions = new ArrayList<>();
    /** Closed sessions, most recently closed first. */
    private final List<Closed> closed = new ArrayList<>();
    /** Whether this project opens in Claude mode; the team is untouched either way. */
    private boolean on;

    boolean on() { return on; }

    void setOn(boolean claudeMode) { on = claudeMode; }

    List<Session> sessions() { return List.copyOf(sessions); }

    /** Closed sessions, most recently closed first. */
    List<Closed> closed() { return List.copyOf(closed); }

    Closed closedById(String id) {
        for (Closed c : closed) if (c.session().id().equals(id)) return c;
        return null;
    }

    boolean isEmpty() { return sessions.isEmpty(); }

    Session byId(String id) {
        for (Session s : sessions) if (s.id().equals(id)) return s;
        return null;
    }

    /** Every session as an agent, in order. */
    List<Team.Agent> agents() {
        List<Team.Agent> out = new ArrayList<>();
        for (Session s : sessions) out.add(s.agent());
        return out;
    }

    /** A new session in {@code folder} (blank follows the project), named so it doesn't repeat another. */
    Session add(String name, String folder) {
        Session session = new Session(UUID.randomUUID().toString(), unique(name), folder == null ? "" : folder,
                "", "", "", Instant.now().toEpochMilli(), "", "", ASK);
        sessions.add(session);
        return session;
    }

    /** The first session, created on demand, so Claude mode always has one chat to type into. */
    Session first() {
        if (sessions.isEmpty()) add("Claude", "");
        return sessions.getFirst();
    }

    private String unique(String wanted) {
        String base = wanted == null || wanted.isBlank() ? "Claude" : wanted.strip();
        String name = base;
        for (int n = 2; taken(name); n++) name = base + " " + n;
        return name;
    }

    private boolean taken(String name) {
        for (Session s : sessions) if (s.name().equalsIgnoreCase(name)) return true;
        for (Closed c : closed) if (c.session().name().equalsIgnoreCase(name)) return true;
        return false;
    }

    /** Replaces a session, keeping its place (its chat is keyed by id, so it stays put). */
    void replace(Session session) {
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).id().equals(session.id())) { sessions.set(i, session); return; }
        }
    }

    /** Renames a session, avoiding a name another already uses. */
    Session rename(String id, String name) {
        Session session = byId(id);
        if (session == null) return null;
        String wanted = name == null ? "" : name.strip();
        if (wanted.equalsIgnoreCase(session.name())) return session;
        Session renamed = session.renamed(unique(wanted));
        replace(renamed);
        return renamed;
    }

    /**
     * Closes a session: it leaves the list and joins {@link #closed()}, keeping everything about it. Its chat and the CLI
     * conversation it was having are untouched, so {@link #reopen} carries on where it left off. False when there is no
     * such session.
     */
    boolean close(String id) {
        Session session = byId(id);
        if (session == null) return false;
        sessions.remove(session);
        closed.removeIf(c -> c.session().id().equals(id));
        closed.addFirst(new Closed(session, Instant.now().toEpochMilli()));
        while (closed.size() > MAX_CLOSED) closed.removeLast();
        return true;
    }

    /** Puts a closed session back at the end of the list, keeping its id (so its chat and CLI session come back with it). */
    Session reopen(String id) {
        Closed was = closedById(id);
        if (was == null) return null;
        closed.remove(was);
        Session session = was.session();
        if (taken(session.name())) session = session.renamed(unique(session.name()));
        sessions.add(session);
        return session;
    }

    /** Forgets a closed session for good. False when there is no such closed session. */
    boolean forget(String id) {
        return closed.removeIf(c -> c.session().id().equals(id));
    }

    /**
     * Claude Code's own commands, as Pointbridge offers them: the label to show, what is sent, and what
     * it does. Sent as written — into the chat, where the CLI reads it as the slash command it is, or
     * typed into the terminal. Either way it is the CLI's command doing the CLI's thing; this list is
     * only somewhere to click.
     */
    static final String[][] COMMANDS = {
            {"/model", "Model…", "Which model this session uses"},
            {"/context", "Context", "How full the context window is"},
            {"/cost", "Cost", "What this conversation has cost"},
            {"/compact", "Compact", "Summarise the conversation and free the context"},
            {"/clear", "Clear", "Start over, keeping the session"},
            {"/status", "Status", "Version, account, model, tools"},
            {"/memory", "Memory…", "Edit the CLAUDE.md files this session loads"},
            {"/agents", "Subagents…", "The agents this session can hand work to"},
            {"/mcp", "MCP servers", "What is connected"},
            {"/config", "Config…", "Claude Code's own settings"},
            {"/help", "Help", "Everything the CLI can do"},
    };

    // ══ What a session is doing ═══════════════════════════════════════════════════════════════════

    /**
     * What Claude Code's own status line says this session is doing — "Cerebrating… 7s" — or null when
     * it is waiting for you.
     *
     * <p>Read off the terminal's screen, because in Claude mode that is the only thing that knows:
     * the CLI is a real program in a real pty, not a stream Pointbridge parses, and its own footer is
     * the honest answer. The line it prints while it works always ends in "esc to interrupt", which is
     * what makes this a search for a string rather than a guess about layout — everything before the
     * bracket is the verb it chose, and the first thing inside the bracket is how long it has been at
     * it. A permission question it cannot answer alone says so instead.
     *
     * <p>Nothing is sent to the CLI to find this out and nothing is parsed out of the conversation: it
     * is the same text you are looking at.
     */
    static String activity(TerminalEmulator emu) {
        if (emu == null) return null;
        synchronized (emu) {
            int rows = emu.rows(), cols = emu.cols();
            for (int r = rows - 1; r >= 0; r--) {
                String line = emu.line(r).text(0, cols).strip();
                if (line.isEmpty()) continue;
                if (line.contains("Do you want") || line.contains("Would you like")) return "Waiting for you";
                int hint = line.indexOf("esc to interrupt");
                if (hint < 0) continue;
                return working(line);
            }
        }
        return null;
    }

    /** "✻ Cerebrating… (7s · ↑ 1.4k tokens · esc to interrupt)" → "Cerebrating… 7s". */
    static String working(String line) {
        int hint = line.indexOf("esc to interrupt");
        String head = (hint < 0 ? line : line.substring(0, hint)).strip();
        while (!head.isEmpty() && "\u00b7(,".indexOf(head.charAt(head.length() - 1)) >= 0)
            head = head.substring(0, head.length() - 1).strip();
        int from = 0;
        while (from < head.length() && !Character.isLetter(head.charAt(from))) from++;
        int bracket = head.indexOf('(');
        // A line whose first letter is INSIDE the bracket has no verb of its own to show.
        if (bracket >= 0 && from > bracket) return "Working";
        head = head.substring(from);
        int open = head.indexOf('(');
        String verb = (open < 0 ? head : head.substring(0, open)).strip();
        if (verb.isEmpty()) return "Working";
        if (open < 0) return verb;
        String inside = head.substring(open + 1);
        int dot = inside.indexOf('\u00b7');
        String first = (dot < 0 ? inside : inside.substring(0, dot)).strip();
        // Only the duration is worth the room; the token counts belong on the screen, not on a bubble.
        return first.isEmpty() ? verb : verb + " " + first;
    }

    /**
     * The command a session written by an older Pointbridge runs: what it would have put on the command line, so a project
     * saved before terminals keeps the model, effort and arguments it was given — as text the user can now see and edit.
     */
    static String commandOf(String model, String effort, String args) {
        StringBuilder out = new StringBuilder("claude");
        if (model != null && !model.isBlank()) out.append(" --model ").append(model.strip());
        if (effort != null && !effort.isBlank()) out.append(" --effort ").append(effort.strip());
        if (args != null && !args.isBlank()) out.append(' ').append(args.strip());
        return out.length() == "claude".length() ? DEFAULT_COMMAND : out.toString();
    }

    // ── Persistence ───────────────────────────────────────────────────────

    /** How many closed sessions a project keeps; the oldest drop off (their chats go at the next save). */
    static final int MAX_CLOSED = 50;

    /** Reads the project's sessions and mode; a missing file means no sessions and Team mode. */
    void load(Path file) {
        sessions.clear();
        closed.clear();
        on = false;
        if (!Files.isReadable(file)) return;
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        } catch (IOException | IllegalArgumentException e) {
            return; // an unreadable file just means this project starts in Team mode
        }
        on = Boolean.parseBoolean(p.getProperty("claude", "false"));
        int count;
        try {
            count = Integer.parseInt(p.getProperty("count", "0"));
        } catch (NumberFormatException e) {
            count = 0;
        }
        for (int i = 0; i < Math.min(count, 200); i++) {
            String id = p.getProperty(i + ".id", "");
            if (id.isBlank()) continue;
            long created = 0;
            try {
                created = Long.parseLong(p.getProperty(i + ".created", "0"));
            } catch (NumberFormatException ignored) {
                // an unreadable timestamp only costs the ordering hint
            }
            String model = p.getProperty(i + ".model", ""), effort = p.getProperty(i + ".effort", ""), args = p.getProperty(i + ".args", "");
            sessions.add(new Session(id, p.getProperty(i + ".name", ""), p.getProperty(i + ".dir", ""), model, effort, args, created,
                    p.getProperty(i + ".command", commandOf(model, effort, args)), p.getProperty(i + ".terminal", ""),
                    p.getProperty(i + ".permission", ASK)));
        }
        int closedCount;
        try {
            closedCount = Integer.parseInt(p.getProperty("closed.count", "0"));
        } catch (NumberFormatException e) {
            closedCount = 0;
        }
        for (int i = 0; i < Math.min(closedCount, MAX_CLOSED); i++) {
            String id = p.getProperty("closed." + i + ".id", "");
            if (id.isBlank() || byId(id) != null || closedById(id) != null) continue;
            String model = p.getProperty("closed." + i + ".model", ""), effort = p.getProperty("closed." + i + ".effort", ""),
                    args = p.getProperty("closed." + i + ".args", "");
            closed.add(new Closed(new Session(id, p.getProperty("closed." + i + ".name", ""), p.getProperty("closed." + i + ".dir", ""),
                    model, effort, args, number(p, "closed." + i + ".created"),
                    p.getProperty("closed." + i + ".command", commandOf(model, effort, args)), "",
                    p.getProperty("closed." + i + ".permission", ASK)),
                    number(p, "closed." + i + ".closed")));
        }
    }

    private static long number(Properties p, String key) {
        try {
            return Long.parseLong(p.getProperty(key, "0"));
        } catch (NumberFormatException e) {
            return 0; // an unreadable timestamp only costs the ordering hint
        }
    }

    void save(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("claude", Boolean.toString(on));
        p.setProperty("count", Integer.toString(sessions.size()));
        for (int i = 0; i < sessions.size(); i++) {
            Session s = sessions.get(i);
            p.setProperty(i + ".id", s.id());
            p.setProperty(i + ".name", s.name());
            p.setProperty(i + ".dir", s.dir());
            p.setProperty(i + ".model", s.model());
            p.setProperty(i + ".effort", s.effort());
            p.setProperty(i + ".args", s.args());
            p.setProperty(i + ".created", Long.toString(s.created()));
            p.setProperty(i + ".command", s.command());
            p.setProperty(i + ".terminal", s.terminal());
            p.setProperty(i + ".permission", s.permission());
        }
        p.setProperty("closed.count", Integer.toString(closed.size()));
        for (int i = 0; i < closed.size(); i++) {
            Closed c = closed.get(i);
            Session s = c.session();
            p.setProperty("closed." + i + ".id", s.id());
            p.setProperty("closed." + i + ".name", s.name());
            p.setProperty("closed." + i + ".dir", s.dir());
            p.setProperty("closed." + i + ".model", s.model());
            p.setProperty("closed." + i + ".effort", s.effort());
            p.setProperty("closed." + i + ".args", s.args());
            p.setProperty("closed." + i + ".created", Long.toString(s.created()));
            p.setProperty("closed." + i + ".command", s.command());
            p.setProperty("closed." + i + ".permission", s.permission());
            p.setProperty("closed." + i + ".closed", Long.toString(c.closedAt()));
        }
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "claude-", ".tmp");
        try {
            try (Writer w = Files.newBufferedWriter(temp)) {
                p.store(w, "Pointbridge Claude sessions");
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Whether {@code folder} is one a session may run in: an existing, readable directory. */
    static String refuse(String folder) {
        if (folder == null || folder.isBlank()) return null; // follows the project
        Path path;
        try {
            path = Path.of(folder).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return "That isn't a folder path.";
        }
        if (!Files.isDirectory(path)) return "“" + folder + "” isn't a folder.";
        if (!Files.isReadable(path)) return "“" + folder + "” can't be read.";
        return null;
    }
}
