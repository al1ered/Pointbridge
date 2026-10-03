import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Claude mode's menus: everything you can do to a session, wherever you open it from.
 *
 * <p>There is no list panel any more — the sessions ARE the bubbles on the canvas, and what used to be
 * a row's ⚙ is this menu on the bubble itself, on its terminal's header, and in the Sessions menu.
 * One set of items, one place to change them.
 *
 * <p>A session is a terminal running its command, so the items are about that: what it runs, where it
 * runs, running it again, carrying on a conversation Claude Code already has, and closing it. Nothing
 * about models, effort or prompts, because Pointbridge does not put any of those on the command line.
 */
final class SessionMenus {
    /** How many conversations the "continue one" menu lists before it says there are more. */
    private static final int PICKER = 12;

    private SessionMenus() { }

    /** Everything you can do to an open session. */
    static void session(GpuWorkspace app, ClaudeSessions.Session session, float x, float y) {
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("pencil", "Rename…", () -> app.overlays.prompt("Rename session", "What this session is for.", session.name(), "Rename",
                name -> report(app, app.renameSession(session.id(), name)))));
        items.add(Overlays.Item.of("folder-open", "Working folder…", () -> app.pickFolder("Working folder for " + session.name(),
                session.folder(app.projectPath()).toString(), folder -> report(app, app.setSessionDir(session.id(), folder)))));
        items.add(Overlays.Item.of("folder-git-2", "Follow the project folder",
                () -> report(app, app.setSessionDir(session.id(), ""))).disabledWhen(session.dir().isBlank() ? "This session already runs in the project folder." : null));
        items.add(Overlays.Item.divider());
        // What the CLI is given on its command line, when the user wants to give it something. Blank is
        // the CLI's own choice, which is what both of these are until they are touched.
        items.add(Overlays.Item.sub(ClaudeSessions.BYPASS.equals(session.permission()) ? "lock-open" : "lock",
                "Permissions\t" + ClaudeSessions.permissionLabel(session.permission()), () -> permissions(app, session)));
        items.add(Overlays.Item.sub("bot", "Model", () -> choices(app, session, Providers.byId("claude").models(), true)));
        items.add(Overlays.Item.sub("activity", "Effort", () -> choices(app, session, Providers.byId("claude").efforts(), false)));
        items.add(Overlays.Item.divider());
        // The command is run as written, in that folder, with nothing added: this is the whole of what Pointbridge does.
        items.add(Overlays.Item.of("terminal", "Command…", () -> app.overlays.prompt("Command",
                app.sessionsAreTerminals() ? "Run as written, in the session's folder."
                        : "Run as written when sessions are shown as terminals (Settings → Sessions).",
                session.command(), "Save", ClaudeSessions.DEFAULT_COMMAND, 400,
                command -> report(app, app.setSessionCommand(session.id(), command.equals("—") ? "" : command)))));
        boolean terminals = app.sessionsAreTerminals();
        items.add(Overlays.Item.of("refresh-cw", terminals ? "Run it again" : "Start a new conversation",
                () -> report(app, app.startFreshConversation(session.id()))));
        items.add(Overlays.Item.of("history", "Continue a conversation…", () -> conversations(app, session, x, y)));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.danger("x", "Close session", () -> report(app, app.closeSession(session.id()))));
        app.overlays.menu(x, y, items);
    }

    /** What the session may do without asking: Claude Code's own four modes. */
    private static List<Overlays.Item> permissions(GpuWorkspace app, ClaudeSessions.Session session) {
        List<Overlays.Item> items = new ArrayList<>();
        for (String mode : List.of(ClaudeSessions.ASK, ClaudeSessions.ACCEPT_EDITS, ClaudeSessions.PLAN, ClaudeSessions.BYPASS)) {
            boolean on = session.permission().equals(mode);
            items.add(Overlays.Item.toggle(on ? "check" : null, ClaudeSessions.permissionLabel(mode), () -> on,
                    () -> report(app, app.setSessionPermission(session.id(), mode)), null));
        }
        return items;
    }

    /** The model or effort submenu: the CLI's own first, ticked when nothing was chosen. */
    private static List<Overlays.Item> choices(GpuWorkspace app, ClaudeSessions.Session session, List<Providers.Choice> options, boolean model) {
        List<Overlays.Item> items = new ArrayList<>();
        String current = model ? session.model() : session.effort();
        for (Providers.Choice choice : options) {
            boolean on = choice.value().equals(current);
            items.add(Overlays.Item.toggle(on ? "check" : null, choice.value().isBlank() ? "CLI default" : choice.label(), () -> on,
                    () -> report(app, model ? app.setSessionOptions(session.id(), choice.value(), session.effort(), session.args())
                            : app.setSessionOptions(session.id(), session.model(), choice.value(), session.args())), null));
        }
        return items;
    }

    /** The closed sessions, as a menu: each one reopens, and its own submenu can end it for good. */
    static void closedList(GpuWorkspace app, float x, float y) {
        List<ClaudeSessions.Closed> closed = app.closedSessions();
        List<Overlays.Item> items = new ArrayList<>();
        if (closed.isEmpty()) {
            items.add(Overlays.Item.of(null, "Nothing closed yet", null)
                    .disabledWhen("A session you close is kept here, with its terminal still running."));
        } else {
            for (ClaudeSessions.Closed was : closed) {
                ClaudeSessions.Session s = was.session();
                Terminals.Session shell = app.terminalOfSession(s.id());
                String label = s.name() + "\t" + ago(was.closedAt())
                        + (shell == null ? "" : shell.running() ? " · still running" : " · stopped");
                items.add(Overlays.Item.sub("box", label, () -> closedItems(app, was)));
            }
        }
        app.overlays.menu(x, y, items);
    }

    private static List<Overlays.Item> closedItems(GpuWorkspace app, ClaudeSessions.Closed was) {
        ClaudeSessions.Session session = was.session();
        Terminals.Session shell = app.terminalOfSession(session.id());
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("undo-2", "Reopen", () -> report(app, app.reopenSession(session.id()))));
        items.add(Overlays.Item.of("folder-open", folderLabel(app, session), null).disabledWhen("Where it ran."));
        items.add(Overlays.Item.of("x", "End its terminal", () -> report(app, app.endSessionTerminal(session.id())))
                .disabledWhen(shell == null ? "This session has no terminal running." : null));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.danger("trash-2", "Delete for good…", () -> app.overlays.confirm("Delete " + session.name() + "?",
                "Pointbridge forgets this session. Claude Code's own record of its conversations, the folder and "
                        + "anything it wrote are untouched.", "Delete",
                () -> report(app, app.deleteSession(session.id())))));
        return items;
    }

    /**
     * The conversations Claude Code already has for this session's folder — started here, or in any
     * terminal — so one can be carried on. Picking one runs the session's command again with
     * {@code --resume <id>}, which is what you would type. The store is read on a thread and never
     * written to.
     */
    static void conversations(GpuWorkspace app, ClaudeSessions.Session session, float x, float y) {
        app.overlays.toast("Looking for conversations in " + folderLabel(app, session) + "…", Overlays.INFO);
        Thread.ofVirtual().name("pointbridge-claude-store").start(() -> {
            List<ClaudeStore.Conversation> found = app.attachable(session.id());
            app.post(() -> {
                if (found.isEmpty()) {
                    app.overlays.toast("Claude Code has no conversations for " + folderLabel(app, session) + " yet", Overlays.WARN);
                    return;
                }
                List<Overlays.Item> items = new ArrayList<>();
                items.add(Overlays.Item.of("plus", "Start a new conversation", () -> report(app, app.startFreshConversation(session.id()))));
                items.add(Overlays.Item.divider());
                for (ClaudeStore.Conversation c : found.subList(0, Math.min(PICKER, found.size()))) {
                    String label = (c.first().isBlank() ? "(no message yet)" : c.first())
                            + "\t" + c.messages() + (c.more() ? "+" : "") + " messages · " + ago(c.when());
                    items.add(Overlays.Item.of("message-square", label, () -> report(app, app.continueConversation(session.id(), c.id()))));
                }
                if (found.size() > PICKER)
                    items.add(Overlays.Item.of(null, "…and " + (found.size() - PICKER) + " older", null).disabledWhen("Only the newest are listed."));
                app.overlays.menu(x, y, items);
            });
        });
    }

    /** Roughly how long ago, for a menu nobody reads twice: "just now", "12 min ago", "3 h ago", "5 days ago". */
    static String ago(long when) {
        if (when <= 0) return "earlier";
        long seconds = Math.max(0, (System.currentTimeMillis() - when) / 1000);
        if (seconds < 90) return "just now";
        if (seconds < 3600) return seconds / 60 + " min ago";
        if (seconds < 36 * 3600) return Math.max(1, seconds / 3600) + (seconds < 7200 ? " hour ago" : " hours ago");
        long days = seconds / 86400;
        if (days < 14) return days + (days == 1 ? " day ago" : " days ago");
        return java.time.format.DateTimeFormatter.ofPattern("d MMM").format(
                java.time.Instant.ofEpochMilli(when).atZone(java.time.ZoneId.systemDefault()));
    }

    /** The session's folder as a person reads it: the project's own name, or a path under ~. */
    static String folderLabel(GpuWorkspace app, ClaudeSessions.Session session) {
        Path folder = session.folder(app.projectPath());
        if (session.dir().isBlank()) return folder.getFileName() == null ? folder.toString() : folder.getFileName() + " (project)";
        String home = System.getProperty("user.home", "");
        String text = folder.toString();
        return !home.isBlank() && text.startsWith(home) ? "~" + text.substring(home.length()) : text;
    }

    private static void report(GpuWorkspace app, String refusal) {
        if (refusal != null && app.overlays != null) app.overlays.toast(refusal, Overlays.WARN);
    }
}
