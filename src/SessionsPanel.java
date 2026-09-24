import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Claude mode's centre view: the project's Claude Code sessions. One row per session — its name, the folder it runs in,
 * the model it was given (or the CLI's own) and what it is doing — with New session, and a menu per row for renaming,
 * changing the folder, the model, the effort and the extra arguments, and closing it.
 *
 * <p>It shows nothing about teams because there is nothing: a session is {@code claude} in a folder, and the chat beside
 * this panel is that CLI.
 */
final class SessionsPanel {
    private static final float ROW = 56;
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
        float cy = y + Ui.HEADER / 2;
        gpu.textMid("Sessions", x + 14, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);
        String count = sessions.size() == 1 ? "1 session" : sessions.size() + " sessions";
        gpu.textMid(count, x + 14 + gpu.textWidth("Sessions", Ui.TITLE_SIZE, GpuContext.MEDIUM) + 10, cy, 11, Ui.TEXT_3, GpuContext.REGULAR);
        ui.button("sessions.new", "New session", x + w - 130, y + 6, 120, 24, false, true, app::newSessionHere);
        ui.hairline(x + 10, y + Ui.HEADER, x + w - 10, Ui.HAIRLINE);

        float listY = y + Ui.HEADER + 8, viewH = y + h - listY - 8;
        float maxScroll = Math.max(0, sessions.size() * ROW - viewH);
        target = Ui.clamp(target, 0, maxScroll);
        float k = ui.instant ? 1 : 1 - (float) Math.exp(-18 * ui.dt);
        scroll += (target - scroll) * k;
        if (Math.abs(target - scroll) > .01f) ui.animating = true; else scroll = target;

        gpu.clip(x + 2, listY, w - 4, viewH);
        if (sessions.isEmpty()) {
            gpu.textMid("No sessions yet — New session runs claude in a folder you pick.", x + 16, listY + 16, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
        }
        for (int i = 0; i < sessions.size(); i++) {
            ClaudeSessions.Session session = sessions.get(i);
            float rowY = listY - scroll + i * ROW;
            if (rowY > y + h || rowY + ROW < listY) continue;
            row(x, w, rowY, session);
        }
        gpu.unclip();
        if (maxScroll > 0) {
            float show = ui.ease("sessions.scrollbar", ui.hoverPrefix("sessions") || Math.abs(target - scroll) > .5f);
            float thumbH = Math.max(24, viewH * viewH / (sessions.size() * ROW));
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
            app.openChat(Conversations.agentKey(session.id()));
        });
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        Render2D.fillRound(gpu, x + 8, rowY + 2, w - 16, ROW - 6, 9, selected ? Ui.mix(Ui.RAISED, Ui.RAISED_HI, hoverT) : Ui.mix(Ui.SURFACE, Ui.RAISED, hoverT));

        app.icons.draw(Icons.provider("claude", session.model()), x + 20, rowY + 13, 18, selected ? Ui.TEXT : Ui.TEXT_2);
        float textX = x + 46, textW = w - 16 - (textX - x) - 40;
        gpu.textMid(gpu.ellipsize(session.name(), textW, 12.5f, GpuContext.SEMIBOLD), textX, rowY + 18, 12.5f, Ui.TEXT, GpuContext.SEMIBOLD);

        String doing = app.doing.get(session.id()), status = app.statuses.get(session.id());
        String second = doing != null && !doing.isBlank() ? doing : status != null && !status.isBlank() ? status : folderLabel(session);
        int colour = doing != null || status != null ? Ui.BLUE : Ui.TEXT_3;
        gpu.textMid(gpu.ellipsize(second, textW, 11, GpuContext.REGULAR), textX, rowY + 35, 11, colour, GpuContext.REGULAR);

        // The CLI's own model unless the user picked one, said plainly so nobody wonders what Pointbridge chose.
        String model = session.model().isBlank() ? "CLI default" : session.model();
        float mw = gpu.textWidth(model, 10.5f, GpuContext.MEDIUM);
        float mx = x + w - 28 - 14 - mw - 16;
        Render2D.fillRound(gpu, mx, rowY + 14, mw + 16, 18, 9, Ui.RAISED_HI);
        gpu.textMid(model, mx + 8, rowY + 23, 10.5f, Ui.TEXT_2, GpuContext.MEDIUM);

        float bx = x + w - 34;
        ui.iconButton(id + ".menu", "settings", bx, rowY + 16, 24, 14, "Session options", () -> menu(session, bx, rowY + 40));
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
        items.add(Overlays.Item.sub("bot", "Model", () -> choices(session, Providers.byId("claude").models(), true)));
        items.add(Overlays.Item.sub("activity", "Effort", () -> choices(session, Providers.byId("claude").efforts(), false)));
        items.add(Overlays.Item.of("terminal", "Extra arguments…", () -> app.overlays.prompt("Extra arguments", "Passed to claude as written.",
                session.args(), "Save", "e.g. --dangerously-skip-permissions", 400,
                args -> report(app.setSessionOptions(session.id(), session.model(), session.effort(), args.equals("—") ? "" : args)))));
        items.add(Overlays.Item.divider());
        items.add(Overlays.Item.danger("x", "Close session", () -> app.overlays.confirm("Close " + session.name() + "?",
                "Its conversation is deleted. The folder and anything it wrote are untouched.", "Close", () -> report(app.closeSession(session.id())))));
        app.overlays.menu(x, y, items);
    }

    /** The model or effort submenu: the CLI's own first, ticked when nothing was chosen. */
    private List<Overlays.Item> choices(ClaudeSessions.Session session, List<Providers.Choice> options, boolean model) {
        List<Overlays.Item> items = new ArrayList<>();
        String current = model ? session.model() : session.effort();
        for (Providers.Choice choice : options) {
            boolean on = choice.value().equals(current);
            items.add(Overlays.Item.toggle(on ? "check" : null, choice.value().isBlank() ? "CLI default" : choice.label(), () -> on,
                    () -> report(model ? app.setSessionOptions(session.id(), choice.value(), session.effort(), session.args())
                            : app.setSessionOptions(session.id(), session.model(), choice.value(), session.args())), null));
        }
        return items;
    }

    private void report(String refusal) {
        if (refusal != null) app.overlays.toast(refusal, Overlays.WARN);
    }
}
