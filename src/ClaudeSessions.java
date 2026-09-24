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
 * <p>Each session becomes a {@link Team.Agent} in native mode, alone in its own bubble: the runner's chat path (which
 * already sends a native agent the user's text and nothing else) drives it, while every coordination path needs a bubble
 * with members or children and so can never fire. Sessions live beside the team in the workspace, so switching modes
 * keeps both.
 */
final class ClaudeSessions {
    /** A session: a name, the folder it runs in, and the CLI settings the user chose ("" leaves the CLI's own). */
    record Session(String id, String name, String dir, String model, String effort, String args, long created) {
        Session {
            name = name == null || name.isBlank() ? "Claude" : name;
            dir = dir == null ? "" : dir;
            model = model == null ? "" : model;
            effort = effort == null ? "" : effort;
            args = args == null ? "" : args;
        }

        Session renamed(String newName) { return new Session(id, newName, dir, model, effort, args, created); }

        Session in(String folder) { return new Session(id, name, folder, model, effort, args, created); }

        Session with(String newModel, String newEffort, String newArgs) { return new Session(id, name, dir, newModel, newEffort, newArgs, created); }

        /** The folder the session runs in, or {@code project} when it follows the project. */
        Path folder(Path project) { return dir.isBlank() ? project : Path.of(dir); }

        /** A native Claude Code agent: no role, no rules, its own folder. */
        Team.Agent agent() {
            return new Team.Agent(id, name, "claude", model, "", "", effort, args, false, true, dir);
        }
    }

    /** Sessions in the order they show, oldest first. */
    private final List<Session> sessions = new ArrayList<>();
    /** Whether this project opens in Claude mode; the team is untouched either way. */
    private boolean on;

    boolean on() { return on; }

    void setOn(boolean claudeMode) { on = claudeMode; }

    List<Session> sessions() { return List.copyOf(sessions); }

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
        Session session = new Session(UUID.randomUUID().toString(), unique(name), folder == null ? "" : folder, "", "", "", Instant.now().toEpochMilli());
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

    /** Closes a session; its chat is deleted with it. False when there is no such session. */
    boolean close(String id) {
        return sessions.removeIf(s -> s.id().equals(id));
    }

    // ── Persistence ───────────────────────────────────────────────────────

    /** Reads the project's sessions and mode; a missing file means no sessions and Team mode. */
    void load(Path file) {
        sessions.clear();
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
            sessions.add(new Session(id, p.getProperty(i + ".name", ""), p.getProperty(i + ".dir", ""),
                    p.getProperty(i + ".model", ""), p.getProperty(i + ".effort", ""), p.getProperty(i + ".args", ""), created));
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
