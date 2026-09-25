import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Claude mode's list: the project's Claude Code sessions. One row per session — its name, the folder it runs in and
 * whether it is running — with New session, and a menu per row for renaming, changing the folder, editing the command,
 * running it again, continuing a conversation the CLI already has, and closing it.
 *
 * <p>Closed sessions don't disappear: they gather in a quiet <em>Closed</em> list under the open ones. Reopen brings one
 * back; Delete for good is the only thing that throws anything away, and it asks first.
 *
 * <p>There is nothing here about teams, models or effort, because a session is a terminal running the command beside it
 * — {@code claude --dangerously-skip-permissions} unless the user changed it — and Pointbridge adds nothing to it.
 */
final class SessionsPanel {
    private static final float ROW = 56, CLOSED_HEADER = 30;
    /** How many conversations the "continue an existing one" menu lists before it says there are more. */
    private static final int PICKER = 12;
    private final GpuWorkspace app;
    private float scroll, target;

    SessionsPanel(GpuWorkspace app) { this.app = app; }

    void scrollBy(double dy) { target -= (float) dy * ROW; }

    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        ui.panel(x, y, w, h, Ui.CANVAS);
        ui.region("sessions", x, y, w, h, Ui.CURSOR_ARROW, null);

        List<ClaudeSessions.Session> sessions = app.sessions();
        List<ClaudeSessions.Closed> closed = app.closedSessions();
        float cy = y + Ui.HEADER / 2;
        gpu.textMid("Sessions", x + 14, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);
        String count = (sessions.size() == 1 ? "1 session" : sessions.size() + " sessions")
                + (closed.isEmpty() ? "" : closed.size() == 1 ? " · 1 closed" : " · " + closed.size() + " closed");
        gpu.textMid(count, x + 14 + gpu.textWidth("Sessions", Ui.TITLE_SIZE, GpuContext.MEDIUM) + 10, cy, 11, Ui.TEXT_3, GpuContext.REGULAR);
        ui.button("sessions.new", "New session", x + w - 130, y + 6, 120, 24, false, true, app::newSessionHere);
        ui.hairline(x + 10, y + Ui.HEADER, x + w - 10, Ui.HAIRLINE);

        float listY = y + Ui.HEADER + 8, viewH = y + h - listY - 8;
        float content = sessions.size() * ROW + (closed.isEmpty() ? 0 : CLOSED_HEADER + closed.size() * ROW);
        float maxScroll = Math.max(0, content - viewH);
        target = Ui.clamp(target, 0, maxScroll);
        float k = ui.instant ? 1 : 1 - (float) Math.exp(-18 * ui.dt);
        scroll += (target - scroll) * k;
        if (Math.abs(target - scroll) > .01f) ui.animating = true; else scroll = target;

        gpu.clip(x + 2, listY, w - 4, viewH);
        if (sessions.isEmpty()) {
            gpu.textMid("No sessions yet — New session runs claude in a folder you pick.", x + 16, listY + 16, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
        }
        float rowY = listY - scroll;
        for (ClaudeSessions.Session session : sessions) {
            if (rowY <= y + h && rowY + ROW >= listY) row(x, w, rowY, session);
            rowY += ROW;
        }
        if (!closed.isEmpty()) {
            if (rowY <= y + h && rowY + CLOSED_HEADER >= listY) {
                gpu.textMid("Closed", x + 20, rowY + CLOSED_HEADER - 12, 11, Ui.TEXT_3, GpuContext.MEDIUM);
                float from = x + 20 + gpu.textWidth("Closed", 11, GpuContext.MEDIUM) + 10;
                ui.hairline(from, rowY + CLOSED_HEADER - 12, x + w - 20, Ui.HAIRLINE);
            }
            rowY += CLOSED_HEADER;
            for (ClaudeSessions.Closed was : closed) {
                if (rowY <= y + h && rowY + ROW >= listY) closedRow(x, w, rowY, was);
                rowY += ROW;
            }
        }
        gpu.unclip();
        if (maxScroll > 0) {
            float show = ui.ease("sessions.scrollbar", ui.hoverPrefix("sessions") || Math.abs(target - scroll) > .5f);
            float thumbH = Math.max(24, viewH * viewH / content);
            Render2D.fillRound(gpu, x + w - 6, listY + (viewH - thumbH) * (scroll / maxScroll), 3, thumbH, 1.5f, Ui.alpha(0xffffffff, .16f * show));
        }
    }

    private void row(float x, float w, float rowY, ClaudeSessions.Session session) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = "sessions.row." + session.id();
        boolean selected = session.id().equals(app.selected);
        ui.region(id, x + 8, rowY + 2, w - 16, ROW - 6, Ui.CURSOR_HAND, () -> {
            app.select(session.id());
            app.focusSessionTerminal();
        });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, x + 8, rowY + 2, w - 16, ROW - 6, 9, selected ? Ui.mix(Ui.RAISED, Ui.RAISED_HI, hoverT) : Ui.mix(Ui.SURFACE, Ui.RAISED, hoverT));

        app.icons.draw(Icons.provider("claude", session.model()), x + 20, rowY + 13, 18, selected ? Ui.TEXT : Ui.TEXT_2);
        float textX = x + 46, textW = w - 16 - (textX - x) - 40;
        gpu.textMid(gpu.ellipsize(session.name(), textW, 12.5f, GpuContext.SEMIBOLD), textX, rowY + 18, 12.5f, Ui.TEXT, GpuContext.SEMIBOLD);

        Terminals.Session shell = app.sessionTerminal(session.id(), false);
        String second = shell == null ? folderLabel(session) : shell.running() ? folderLabel(session) : "stopped · " + folderLabel(session);
        gpu.textMid(gpu.ellipsize(second, textW, 11, GpuContext.REGULAR), textX, rowY + 35, 11,
                shell != null && !shell.running() ? Ui.TEXT_4 : Ui.TEXT_3, GpuContext.REGULAR);

        // A live dot while the session's terminal is running: nothing else to say, because nothing else is added to it.
        if (shell != null && shell.running()) Render2D.fillRound(gpu, x + w - 34 - 14, rowY + 21, 6, 6, 3, Ui.BLUE);

        float bx = x + w - 34;
        ui.iconButton(id + ".menu", "settings", bx, rowY + 16, 24, 14, "Session options", () -> menu(session, bx, rowY + 40));
    }

    /** A closed session: what it was, when it was closed, and whether its CLI conversation can be carried on. */
    private void closedRow(float x, float w, float rowY, ClaudeSessions.Closed was) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        ClaudeSessions.Session session = was.session();
        String id = "sessions.closed." + session.id();
        ui.region(id, x + 8, rowY + 2, w - 16, ROW - 6, Ui.CURSOR_HAND, () -> report(app.reopenSession(session.id())));
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, x + 8, rowY + 2, w - 16, ROW - 6, 9, Ui.mix(Ui.PANEL, Ui.SURFACE, hoverT));

        app.icons.draw("ui/box", x + 20, rowY + 13, 18, Ui.TEXT_4);
        float reopenW = gpu.textWidth("Reopen", 11.5f, GpuContext.MEDIUM) + 24;
        float textX = x + 46, textW = w - 16 - (textX - x) - reopenW - 44;
        gpu.textMid(gpu.ellipsize(session.name(), textW, 12.5f, GpuContext.MEDIUM), textX, rowY + 18, 12.5f, Ui.TEXT_2, GpuContext.MEDIUM);
        // A closed session keeps its terminal: say so here, because Claude mode shows no other terminal list.
        Terminals.Session shell = app.terminalOfSession(session.id());
        String second = "Closed " + ago(was.closedAt()) + " · " + folderLabel(session)
                + (shell == null ? "" : shell.running() ? " · still running" : " · stopped");
        gpu.textMid(gpu.ellipsize(second, textW, 11, GpuContext.REGULAR), textX, rowY + 35, 11, Ui.TEXT_4, GpuContext.REGULAR);

        float bx = x + w - 34;
        ui.iconButton(id + ".menu", "chevron-down", bx, rowY + 16, 24, 14, "What to do with this session", () -> closedMenu(was, bx, rowY + 40));
        ui.button(id + ".reopen", "Reopen", bx - 10 - reopenW, rowY + 15, reopenW, 26, false, false, () -> report(app.reopenSession(session.id())));
    }

    private void closedMenu(ClaudeSessions.Closed was, float x, float y) {
        ClaudeSessions.Session session = was.session();
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("undo-2", "Reopen", () -> report(app.reopenSession(session.id()))));
        Terminals.Session shell = app.terminalOfSession(session.id());
        items.add(Overlays.Item.of("x", "End its terminal", () -> report(app.endSessionTerminal(session.id())))
                .disabledWhen(shell == null ? "This session has no terminal running." : null));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.danger("trash-2", "Delete for good…", () -> app.overlays.confirm("Delete " + session.name() + "?",
                "Pointbridge forgets this session. Claude Code's own record of its conversations, the folder and "
                        + "anything it wrote are untouched.", "Delete",
                () -> report(app.deleteSession(session.id())))));
        app.overlays.menu(x, y, items);
    }

    /** Roughly how long ago, for a list nobody reads twice: "just now", "12 min ago", "3 h ago", "5 days ago". */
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

    private String folderLabel(ClaudeSessions.Session session) {
        Path folder = session.folder(app.projectPath());
        if (session.dir().isBlank()) return folder.getFileName() == null ? folder.toString() : folder.getFileName() + " (project)";
        String home = System.getProperty("user.home", "");
        String text = folder.toString();
        return !home.isBlank() && text.startsWith(home) ? "~" + text.substring(home.length()) : text;
    }

    private void menu(ClaudeSessions.Session session, float x, float y) {
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("pencil", "Rename…", () -> app.overlays.prompt("Rename session", "What this session is for.", session.name(), "Rename",
                name -> report(app.renameSession(session.id(), name)))));
        items.add(Overlays.Item.of("folder-open", "Working folder…", () -> app.pickFolder("Working folder for " + session.name(),
                session.folder(app.projectPath()).toString(), folder -> report(app.setSessionDir(session.id(), folder)))));
        items.add(Overlays.Item.of("folder-git-2", "Follow the project folder",
                () -> report(app.setSessionDir(session.id(), ""))).disabledWhen(session.dir().isBlank() ? "This session already runs in the project folder." : null));
        items.add(Overlays.Item.divider());
        // The command is run as written, in that folder, with nothing added: this is the whole of what Pointbridge does.
        items.add(Overlays.Item.of("terminal", "Command…", () -> app.overlays.prompt("Command", "Run as written, in the session's folder.",
                session.command(), "Save", ClaudeSessions.DEFAULT_COMMAND, 400,
                command -> report(app.setSessionCommand(session.id(), command.equals("—") ? "" : command)))));
        items.add(Overlays.Item.of("refresh-cw", "Run it again", () -> report(app.restartSessionTerminal(session.id()))));
        items.add(Overlays.Item.of("history", "Continue a conversation…", () -> pickConversation(session, x, y)));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.danger("x", "Close session", () -> report(app.closeSession(session.id()))));
        app.overlays.menu(x, y, items);
    }

    /**
     * Offers the conversations Claude Code already has for this session's folder — including ones started in a plain
     * terminal — so the next message continues one of them. The store is read on a thread and never written to.
     */
    private void pickConversation(ClaudeSessions.Session session, float x, float y) {
        app.overlays.toast("Looking for conversations in " + folderLabel(session) + "…", Overlays.INFO);
        // What the CLI itself has for that folder — started here or in any terminal; picking one runs claude --resume on it.
        Thread.ofVirtual().name("pointbridge-claude-store").start(() -> {
            List<ClaudeStore.Conversation> found = app.attachable(session.id());
            app.post(() -> {
                if (found.isEmpty()) {
                    app.overlays.toast("Claude Code has no conversations for " + folderLabel(session) + " yet", Overlays.WARN);
                    return;
                }
                String current = app.cliSessionOf(session.id());
                List<Overlays.Item> items = new ArrayList<>();
                for (ClaudeStore.Conversation c : found.subList(0, Math.min(PICKER, found.size()))) {
                    String label = (c.first().isBlank() ? "(no message yet)" : c.first())
                            + "\t" + c.messages() + (c.more() ? "+" : "") + " messages · " + ago(c.when());
                    boolean on = c.id().equals(current);
                    items.add(Overlays.Item.toggle(on ? "check" : "message-square", label, () -> on,
                            () -> report(app.continueConversation(session.id(), c.id())), null));
                }
                if (found.size() > PICKER)
                    items.add(Overlays.Item.of(null, "…and " + (found.size() - PICKER) + " older", null).disabledWhen("Only the newest are listed."));
                app.overlays.menu(x, y, items);
            });
        });
    }

    private void report(String refusal) {
        if (refusal != null) app.overlays.toast(refusal, Overlays.WARN);
    }
}
