import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.lwjgl.glfw.GLFW.*;

/**
 * Chats, laid out like Telegram. The panel opens on a list of even rows: each bubble's group chat
 * followed by the agents in it, every row a round avatar, a name, the last message and its time.
 * Clicking a row opens the conversation: a header with the avatar and who is typing, message
 * bubbles with tails and timestamps (yours on the right), service notes and date pills in the
 * middle, and the composer box. What agents did for a message (their thinking, searches, reads, edits and commands) sits
 * inside it behind a "Worked for …" disclosure, and turns still running show as live rows at the bottom.
 */
final class ChatPanel {
    private static final float PAD = 12, LIST_HEADER = Ui.HEADER, ROW = 58, LIST_AVATAR = 42, HEADER = Ui.HEADER, HEADER_AVATAR = 22,
            AVATAR = 30, SIZE = 12.5f, LINE = 19, CODE_SIZE = 11.5f, CODE_LINE = 17, BX = 10, BY = 6, RADIUS = 14,
            JOINED = 5, TAIL = 6, NAME_LINE = 18, TIME_SIZE = 10.5f, PILL_SIZE = 11.5f;
    private static final int IN = 0xff212121, OUT = 0xff3a3a3a,
            CODE_PLATE = 0xff111111, PILL = 0xff1c1c1c, ROW_HOVER = 0xff171717,
            BADGE = 0xff3a3a3a, SEPARATOR = 0xff1a1a1a;
    private static final Pattern HEADING = Pattern.compile("^\\s*#{1,4}\\s+(.*)$"),
            BULLET = Pattern.compile("^(\\s*)([-*•]|\\d{1,2}[.)])\\s+(.*)$");
    /** The theme's text-selection colour, the one the code editor and the text fields use. */
    private static final int SELECTION = 0xff2f4a6e;
    /** Where a run of text sits inside its item: sections are numbered in the order the item draws them. */
    private static final int SEC_PROCS = 1, SEC_ROWS = 2, SEC_NOTE = 1, SEC_NOTE_PROCS = 2, SEC_LIVE = 1, SEC_ASK = 1;
    /** The question card sits under the message list, so it sorts after every item in it. */
    private static final int ASK_ITEM = Integer.MAX_VALUE - 1;
    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withZone(ZONE),
            WEEKDAY = DateTimeFormatter.ofPattern("EEE").withZone(ZONE), SHORT_DATE = DateTimeFormatter.ofPattern("d MMM").withZone(ZONE),
            LONG_DATE = DateTimeFormatter.ofPattern("MMMM d").withZone(ZONE);

    private final GpuWorkspace app;

    /** Scroll state per thread. */
    private static final class View {
        float scroll, target;
        boolean follow = true;
    }

    private final Map<String, View> views = new HashMap<>();
    private final Map<Conversations.Message, Block> blocks = new HashMap<>();
    private final Set<Conversations.Message> expanded = new HashSet<>();
    /** Agent turns opened or closed by hand (else the Settings choice decides), the steps opened in each, laid-out steps. */
    private final Map<String, Boolean> runOpen = new HashMap<>();
    private final Map<String, Set<Integer>> openSteps = new HashMap<>();
    /** Selecting the chat's text: what is selected, and where every run of it was drawn. */
    private final ChatText sel;
    /** What the last frame laid out, so copying can read text that has scrolled out of view. */
    private List<Item> lastItems = List.of();
    private RunnerHost.Ask lastAsk;
    private float lastAskWidth;
    private int lastAskMax;
    private String[] pendingSelect;
    private final Map<String, Timeline> timelines = new HashMap<>();
    private final Set<String> loadTried = new HashSet<>();
    /** The visible part of the message list this frame, so long timelines only draw what shows. */
    private float viewTop, viewBottom;
    private float lastWidth, listScroll, listTarget;
    /** The list of chats is showing (no conversation open). */
    private boolean listShown = true;
    private double switchedAt = -1;

    ChatPanel(GpuWorkspace app) {
        this.app = app;
        sel = new ChatText((text, size, face) -> app.gpu.textWidth(text, size, face));
        app.conversations.filer = this::storePaste;
    }

    /** A paste too large to travel inside a message: it goes to the attachment store and rides along as a file. */
    private Attachments.Attachment storePaste(String text, String name) {
        Attachments store = app.attachments;
        if (store == null) return null;
        try {
            return store.save(text.getBytes(StandardCharsets.UTF_8), name);
        } catch (IOException e) {
            return null;
        }
    }

    /** Another project's chats loaded: back to the list, with no scroll positions or layouts kept from the old ones. */
    void reset() {
        views.clear();
        blocks.clear();
        expanded.clear();
        runOpen.clear();
        openSteps.clear();
        timelines.clear();
        loadTried.clear();
        sel.clear();
        lastItems = List.of();
        lastAsk = null;
        listShown = true;
        listScroll = listTarget = 0;
        if (app.ui != null && app.ui.focus != null && app.ui.focus.startsWith("composer")) app.ui.focus(null);
    }

    // ── Public API ────────────────────────────────────────────────────────

    void scroll(double dy) {
        String key = activeKey();
        if (key == null) {
            listTarget -= (float) dy * 40;
            return;
        }
        View view = view(key);
        view.target -= (float) dy * 48;
        view.follow = false;
    }

    /** The open conversation, or null while the list is showing. */
    String activeKey() {
        Conversations c = app.conversations;
        if (listShown || c.active == null || !valid(c.active)) return null;
        return c.active;
    }

    void open(String key) {
        key = key == null ? null : app.chatKey(key); // a one-agent team's chat is its agent's
        if (key == null || !valid(key)) return;
        app.conversations.activate(key);
        view(key).follow = true;
        sel.clear();
        if (listShown) switchedAt = app.ui.time;
        listShown = false;
    }

    /** Closes the conversation and shows the list. */
    void back() {
        sel.clear();
        if (!listShown) switchedAt = app.ui.time;
        listShown = true;
        app.conversations.active = null;
        if (app.ui.focus != null && app.ui.focus.startsWith("composer")) app.ui.focus(null);
    }

    void prefill(String key, String text) {
        open(key);
        TextInput draft = app.conversations.thread(key).draft;
        draft.set(draft.isBlank() ? text : draft.value() + "\n" + text);
        focusComposer();
    }

    /** Focuses the composer; from the list this opens the main bubble's chat first. */
    void focusComposer() {
        if (activeKey() == null) {
            var root = app.layout.root();
            if (root == null) return;
            open(Conversations.bubbleKey(root.id));
        }
        app.ui.focus("composer");
    }

    void send() {
        String key = activeKey();
        if (key == null) return;
        Conversations.Thread thread = app.conversations.thread(key);
        TextInput draft = thread.draft;
        if (draft.isBlank() && thread.pending.isEmpty() || app.execution == null) return;
        sel.clear();
        // Never refused while something runs: a busy agent gets the message as soon as its current turn ends.
        String text = thread.pastes.expand(draft.value().strip());
        // A free-text question waiting here takes the message as its answer, rather than starting another turn.
        RunnerHost.Ask question = openQuestion(key);
        if (question != null && question.options().isEmpty() && !text.isEmpty() && thread.pending.isEmpty() && thread.pastes.files(draft.value()).isEmpty()) {
            // Answer first, clear second: a question that closed while the message was being typed must not eat the text.
            String refused = app.execution.answerQuestion(question.id(), List.of(), text);
            if (refused != null) {
                if (app.overlays != null) app.overlays.toast(refused + " Send again to say it in the chat instead.", Overlays.WARN);
                return;
            }
            draft.set("");
            thread.pastes.clear();
            return;
        }
        // A paste stored as a file rides along, but only while its chip is still in the draft.
        List<Attachments.Attachment> files = new ArrayList<>(thread.pending);
        for (Attachments.Attachment a : thread.pastes.files(draft.value())) if (!files.contains(a)) files.add(a);
        draft.set("");
        thread.pastes.clear();
        thread.pending.clear();
        view(key).follow = true;
        app.sendChat(key, text, files);
    }

    // ── Thread helpers ────────────────────────────────────────────────────

    private View view(String key) { return views.computeIfAbsent(key, k -> new View()); }

    private boolean valid(String key) {
        String id = Conversations.targetId(key);
        return Conversations.isBubble(key) ? app.layout.byId(id) != null : app.agent(id) != null;
    }

    String title(String key) {
        String id = Conversations.targetId(key);
        if (Conversations.isBubble(key)) {
            var b = app.layout.byId(id);
            return b == null ? "Bubble" : b.name;
        }
        Team.Agent a = app.agent(id);
        return a == null ? "Agent" : a.name();
    }

    private String authorName(String author) {
        if (author.equals("user")) return "You";
        if (author.equals("system")) return "Pointbridge";
        if (author.startsWith("bubble:")) {
            var b = app.layout.byId(author.substring(7));
            return b == null ? "Another bubble" : b.name;
        }
        Team.Agent a = app.agent(author);
        return a == null ? "Removed agent" : a.name();
    }

    private static boolean busyStatus(String status) {
        return status != null && switch (status) { case "Working", "Thinking", "Discussing" -> true; default -> false; };
    }

    /** "Planner is typing…", "Planner and Motion are typing…" or null. */
    private String typingLine(Conversations.Thread thread, boolean group) {
        if (thread == null || thread.typing.isEmpty()) return null;
        List<String> names = new ArrayList<>();
        boolean working = false;
        for (String id : thread.typing) {
            Team.Agent a = app.agent(id);
            names.add(a == null ? "An agent" : a.name());
            if ("Working".equals(app.statuses.get(id))) working = true;
        }
        String verb = working ? "working" : "typing";
        if (!group) return verb + "…";
        return switch (names.size()) {
            case 1 -> names.getFirst() + " is " + verb + "…";
            case 2 -> names.get(0) + " and " + names.get(1) + " are " + verb + "…";
            default -> names.size() + " agents are " + verb + "…";
        };
    }

    /** One line of plain text from a message: no code fences, markdown markers or line breaks. */
    private static String oneLine(String text) {
        StringBuilder b = new StringBuilder();
        boolean code = false;
        for (String line : text.split("\n")) {
            if (line.strip().startsWith("```")) { code = !code; continue; }
            String clean = line.replace("**", "").replaceFirst("^\\s*(#{1,4}|[-*•])\\s+", "").strip();
            if (clean.isEmpty()) continue;
            if (!b.isEmpty()) b.append(' ');
            b.append(clean);
            if (b.length() > 240) break;
        }
        return b.toString().replaceAll("\\s+", " ");
    }

    private static String listTime(long at) {
        Instant instant = Instant.ofEpochMilli(at);
        long days = ChronoUnit.DAYS.between(LocalDate.ofInstant(instant, ZONE), LocalDate.now(ZONE));
        if (days <= 0) return CLOCK.format(instant);
        if (days < 7) return WEEKDAY.format(instant);
        return SHORT_DATE.format(instant);
    }

    private static String dayLabel(long at) {
        Instant instant = Instant.ofEpochMilli(at);
        long days = ChronoUnit.DAYS.between(LocalDate.ofInstant(instant, ZONE), LocalDate.now(ZONE));
        if (days <= 0) return "Today";
        if (days == 1) return "Yesterday";
        return LONG_DATE.format(instant);
    }

    private static long day(long at) { return LocalDate.ofInstant(Instant.ofEpochMilli(at), ZONE).toEpochDay(); }

    // ── Avatars ───────────────────────────────────────────────────────────

    /** An agent's profile picture: its provider logo on the panel's own background, no frame. */
    private void agentAvatar(Team.Agent a, float cx, float cy, float d) {
        // Centred exactly (no rounding), so the logo moves smoothly while the list scrolls or slides.
        float logo = d * .5f;
        if (a != null) app.icons.provider(a.provider(), a.model(), cx - logo / 2, cy - logo / 2, logo, 255);
        else app.icons.draw("ui/bot", cx - logo / 2, cy - logo / 2, logo, Ui.TEXT_3);
    }

    /** A group chat's picture: the bubble's members' logos (up to three) clustered in the avatar's space. */
    private void bubbleAvatar(BubbleLayout.Bubble b, float cx, float cy, float d) {
        List<Team.Agent> members = new ArrayList<>();
        if (b != null) for (String id : b.members) {
            Team.Agent a = app.agent(id);
            if (a != null && members.size() < 3) members.add(a);
        }
        switch (members.size()) {
            case 0 -> app.icons.draw("ui/users", cx - d * .22f, cy - d * .22f, d * .44f, Ui.TEXT_3);
            case 1 -> logoAt(members.get(0), cx, cy, d * .5f);
            case 2 -> {
                logoAt(members.get(0), cx - d * .19f, cy, d * .34f);
                logoAt(members.get(1), cx + d * .19f, cy, d * .34f);
            }
            default -> {
                logoAt(members.get(0), cx, cy - d * .17f, d * .3f);
                logoAt(members.get(1), cx - d * .18f, cy + d * .14f, d * .3f);
                logoAt(members.get(2), cx + d * .18f, cy + d * .14f, d * .3f);
            }
        }
    }

    private void logoAt(Team.Agent a, float cx, float cy, float size) {
        app.icons.provider(a.provider(), a.model(), cx - size / 2, cy - size / 2, size, 255);
    }

    /** Avatar for a thread key or a message author ("bubble:id" or an agent id). */
    private void avatarFor(String who, float cx, float cy, float d) {
        if (who.startsWith("bubble:")) bubbleAvatar(app.layout.byId(who.substring(7)), cx, cy, d);
        else agentAvatar(app.agent(who.startsWith("agent:") ? who.substring(6) : who), cx, cy, d);
    }

    // ── Draw ──────────────────────────────────────────────────────────────

    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        ui.panel(x, y, w, h, Ui.PANEL);
        // An I-beam only where there are words, so the rest of the panel still points as it did.
        ui.region("chat", x, y, w, h, sel.overText(ui.mx, ui.my) ? Ui.CURSOR_TEXT : Ui.CURSOR_ARROW, null);
        sel.frame();
        // The selection follows the pointer every frame, not only when it moves: a drag past the edge scrolls under it.
        if (sel.selecting() && ui.pressed != null && ui.pressed.startsWith("chat")) sel.drag(ui.mx, ui.my);
        if (Math.abs(w - lastWidth) > .5f) { blocks.clear(); lastWidth = w; }
        if (blocks.size() > 5000) blocks.clear();
        String key = activeKey();
        if (key == null) {
            // Nothing open, or the open agent or bubble was removed.
            listShown = true;
            app.conversations.active = null;
        }

        float enter = switchedAt < 0 ? 1 : Ui.easeOut(ui.progress(switchedAt, .18));
        gpu.clip(x, y, w, h);
        gpu.pushOpacity(enter);
        gpu.pushTransform();
        gpu.translate((1 - enter) * (listShown ? -12 : 12), 0);
        if (key == null) drawList(x, y, w, h);
        else drawConversation(key, x, y, w, h);
        gpu.popTransform();
        gpu.popOpacity();
        gpu.unclip();
        if (pendingSelect != null) {
            boolean found = pendingSelect.length == 1 ? sel.selectWord(pendingSelect[0]) : sel.select(pendingSelect[0], pendingSelect[1]);
            pendingSelect = null;
            if (!found) throw new IllegalStateException("smoke selection found no such text in the chat");
        }
    }

    // ── List ──────────────────────────────────────────────────────────────

    /** A group chat row (agent null) or one of its members. */
    private record Entry(String key, BubbleLayout.Bubble bubble, Team.Agent agent) {}

    /** Bubbles from the main bubble down (depth first), each followed by its members, lead first. */
    private List<Entry> entries() {
        BubbleLayout layout = app.layout;
        List<BubbleLayout.Bubble> order = new ArrayList<>();
        Set<BubbleLayout.Bubble> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var root = layout.root();
        if (root != null) walk(root, order, seen);
        for (var b : layout.bubbles) if (layout.parentOf(b) == null) walk(b, order, seen);
        for (var b : layout.bubbles) walk(b, order, seen);
        List<Entry> out = new ArrayList<>();
        for (var b : order) {
            // A team of one has no group chat: its agent's row is the team's chat.
            if (b.members.size() > 1) out.add(new Entry(Conversations.bubbleKey(b.id), b, null));
            for (String id : b.members) {
                Team.Agent a = app.agent(id);
                if (a != null) out.add(new Entry(Conversations.agentKey(id), b, a));
            }
        }
        return out;
    }

    private void walk(BubbleLayout.Bubble b, List<BubbleLayout.Bubble> order, Set<BubbleLayout.Bubble> seen) {
        if (!seen.add(b)) return;
        order.add(b);
        for (var child : app.layout.children(b)) walk(child, order, seen);
    }

    private void drawList(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        gpu.textMid("Chats", x + 14, y + LIST_HEADER / 2, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);

        List<Entry> entries = entries();
        float top = y + LIST_HEADER + 1, viewH = h - LIST_HEADER - 1;
        if (entries.isEmpty()) {
            pill("No chats yet", x + w / 2, top + viewH / 2 - 11);
            return;
        }
        float maxScroll = Math.max(0, entries.size() * ROW + 12 - viewH);
        listTarget = Ui.clamp(listTarget, 0, maxScroll);
        listScroll = Ui.clamp(listScroll + (listTarget - listScroll) * (ui.instant ? 1 : 1 - (float) Math.exp(-16 * ui.dt)), 0, maxScroll);
        if (Math.abs(listTarget - listScroll) > .01f) ui.animating = true; else listScroll = listTarget;

        gpu.clip(x, top, w, viewH);
        float ry = top + 6 - listScroll;
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (i > 0 && e.agent() == null && ry > top - ROW) {
                // A hairline where the next group chat starts, inset to the text like Telegram's separators.
                ui.hairline(x + PAD + LIST_AVATAR + 12, ry, x + w - PAD, SEPARATOR);
            }
            if (ry + ROW > top && ry < top + viewH) drawEntry(e, x, ry, w, top, viewH);
            ry += ROW;
        }
        gpu.unclip();
    }

    private void drawEntry(Entry e, float x, float ry, float w, float top, float viewH) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        boolean group = e.agent() == null;
        String id = "chat.row." + e.key();
        float visibleTop = Math.max(ry, top), visibleBottom = Math.min(ry + ROW, top + viewH);
        if (visibleBottom > visibleTop) ui.region(id, x + 6, visibleTop, w - 12, visibleBottom - visibleTop, Ui.CURSOR_HAND, () -> open(e.key()));
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        if (hoverT > .01f) Render2D.fillRound(gpu, x + 6, ry + 2, w - 12, ROW - 4, 10, Ui.alpha(ROW_HOVER, hoverT));

        float cy = ry + ROW / 2;
        float ax = x + PAD + LIST_AVATAR / 2;
        if (group) bubbleAvatar(e.bubble(), ax, cy, LIST_AVATAR);
        else agentAvatar(e.agent(), ax, cy, LIST_AVATAR);

        Conversations.Thread thread = app.conversations.threads.get(e.key());
        Conversations.Message last = thread == null || thread.messages.isEmpty() ? null : thread.messages.getLast();
        float tx = x + PAD + LIST_AVATAR + 12, right = x + w - PAD - 4;
        float nameY = cy - 9, previewY = cy + 10;

        String time = last == null ? null : listTime(last.at());
        float timeW = time == null ? 0 : gpu.textWidth(time, 11, GpuContext.REGULAR) + 8;
        if (time != null) gpu.textMid(time, right - timeW + 8, nameY, 11, Ui.TEXT_3, GpuContext.REGULAR);
        String name = group ? e.bubble().name : e.agent().name();
        gpu.textMid(gpu.ellipsize(name, right - timeW - tx, 13, GpuContext.MEDIUM), tx, nameY, 13, Ui.TEXT, GpuContext.MEDIUM);

        int unread = thread == null ? 0 : thread.unread;
        float badgeW = 0;
        if (unread > 0) {
            String count = unread > 99 ? "99+" : String.valueOf(unread);
            float bw = Math.max(18, gpu.textWidth(count, 10.5f, GpuContext.SEMIBOLD) + 11);
            Render2D.fillRound(gpu, right - bw, previewY - 9, bw, 18, 9, BADGE);
            gpu.textMid(count, right - bw + (bw - gpu.textWidth(count, 10.5f, GpuContext.SEMIBOLD)) / 2, previewY, 10.5f, Ui.TEXT, GpuContext.SEMIBOLD);
            badgeW = bw + 8;
        }

        // Second line: who is typing or working, else the last message, else who this is.
        float room = right - badgeW - tx;
        String typing = typingLine(thread, group);
        String status = group ? null : app.statuses.get(e.agent().id());
        if (typing != null) {
            gpu.textMid(gpu.ellipsize(typing, room, 12, GpuContext.REGULAR), tx, previewY, 12, Ui.TEXT_2, GpuContext.REGULAR);
        } else if (busyStatus(status)) {
            String doing = app.doing(e.agent().id());
            String line = doing == null || doing.isBlank() ? status.toLowerCase(Locale.ROOT) + "…" : oneLine(doing);
            gpu.textMid(gpu.ellipsize(line, room, 12, GpuContext.REGULAR), tx, previewY, 12, Ui.TEXT_2, GpuContext.REGULAR);
        } else if (last != null) {
            String prefix = last.author().equals("system") ? "" : last.author().equals("user") ? "You: "
                    : group || last.author().startsWith("bubble:") ? authorName(last.author()) + ": " : "";
            float px = tx;
            if (!prefix.isEmpty()) {
                String shownPrefix = gpu.ellipsize(prefix, room * .5f, 12, GpuContext.REGULAR);
                gpu.textMid(shownPrefix, px, previewY, 12, Ui.TEXT_2, GpuContext.REGULAR);
                px += gpu.textWidth(shownPrefix, 12, GpuContext.REGULAR);
            }
            String preview = oneLine(last.text());
            if (!last.attachments().isEmpty()) preview = preview.isEmpty() ? filesLabel(last.attachments()) : filesLabel(last.attachments()) + ", " + preview;
            gpu.textMid(gpu.ellipsize(preview, tx + room - px, 12, GpuContext.REGULAR), px, previewY, 12, Ui.TEXT_3, GpuContext.REGULAR);
        } else {
            String about;
            if (group) {
                int n = e.bubble().members.size();
                about = n + (n == 1 ? " member" : " members");
            } else {
                Team.Agent a = e.agent();
                about = a.role().isBlank() ? Icons.providerLabel(a.provider()) : oneLine(a.role());
            }
            gpu.textMid(gpu.ellipsize(about, room, 12, GpuContext.REGULAR), tx, previewY, 12, Ui.TEXT_3, GpuContext.REGULAR);
        }
    }

    // ── Conversation ──────────────────────────────────────────────────────

    private void drawConversation(String key, float x, float y, float w, float h) {
        Conversations.Thread thread = app.conversations.thread(key);
        thread.unread = 0;
        float composerH = composerHeight(thread, w - 24);
        float composerY = y + h - 12 - composerH;
        RunnerHost.Ask question = openQuestion(key);
        int askMax = question == null ? 0 : askLines(question, h);
        float askH = question == null ? 0 : questionHeight(question, w - 24, askMax);
        float askY = composerY - askH - 8;
        float top = y + HEADER + 1;
        drawMessages(key, thread, x, top, w, (askH > 0 ? askY : composerY) - 8 - top);
        drawHeader(key, thread, x, y, w);
        if (question != null) drawQuestion(question, x + 12, askY, w - 24, askH, askMax);
        else lastAsk = null;
        drawComposer(key, thread, x + 12, composerY, w - 24, composerH);
    }

    /** One row, the same height and title size as the Project and Live headers, with no bar or stroke. */
    private void drawHeader(String key, Conversations.Thread thread, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = Conversations.targetId(key);
        boolean group = Conversations.isBubble(key);
        float cy = y + HEADER / 2;
        ui.iconButton("chat.back", "chevron-left", x + 6, cy - 12, 24, 16, "All chats", this::back);
        avatarFor(key, x + 34 + HEADER_AVATAR / 2, cy, HEADER_AVATAR);

        float tx = x + 34 + HEADER_AVATAR + 8;
        float edit = x + w - 8 - 24;
        // A Claude session's own menus, as buttons: the conversations it can carry on, and the commands
        // the CLI has. Both do what typing them would — this is somewhere to click, not a second path.
        boolean session = !group && app.claudeMode() && app.session(id) != null;
        if (session) {
            float resume = edit - 56, commands = edit - 28;
            ui.iconButton("chat.header.resume", "history", resume, cy - 12, 24, 14,
                    "Continue a conversation this folder already has", () -> app.resumeMenu(id, resume, cy + 18));
            ui.iconButton("chat.header.commands", "square-terminal", commands, cy - 12, 24, 14,
                    "Claude Code's own commands", () -> commandMenu(id, commands, cy + 18));
            edit = edit;
        }
        Runnable onEdit = session ? () -> app.sessionMenu(id, x + w - 40, cy + 16)
                : group ? () -> renameBubble(id) : () -> app.overlays.agentEditor(id);
        ui.iconButton("chat.header.edit", session ? "settings" : "pencil", edit, cy - 12, 24, 13,
                session ? "Session: name, folder, model, effort" : group ? "Rename bubble" : "Agent settings\tE", onEdit);
        float room = edit - 8 - tx;
        String name = gpu.ellipsize(title(key), room * .6f, Ui.TITLE_SIZE, GpuContext.MEDIUM);
        gpu.textMid(name, tx, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);

        // Who is typing or working, else the member count or the agent's CLI, after the name.
        String subtitle = typingLine(thread, group);
        boolean live = subtitle != null;
        BubbleLayout.Bubble team = group ? null : app.teamOfChat(key);
        if (subtitle == null && team != null) {
            subtitle = "requests go to “" + team.name + "”";
        } else if (subtitle == null && group) {
            var b = app.layout.byId(id);
            int n = b == null ? 0 : b.members.size();
            subtitle = n + (n == 1 ? " member" : " members");
        } else if (subtitle == null) {
            Team.Agent a = app.agent(id);
            String status = app.statuses.get(id);
            if (busyStatus(status)) {
                subtitle = status.toLowerCase(Locale.ROOT) + "…";
                live = true;
            } else {
                subtitle = a == null ? "" : Icons.providerLabel(a.provider()) + (a.model().isBlank() ? "" : " " + a.model());
            }
        }
        float sx = tx + gpu.textWidth(name, Ui.TITLE_SIZE, GpuContext.MEDIUM) + 10;
        gpu.textMid(gpu.ellipsize(subtitle, tx + room - sx, 11.5f, GpuContext.REGULAR), sx, cy, 11.5f, live ? Ui.TEXT_2 : Ui.TEXT_3, GpuContext.REGULAR);
    }

    /**
     * The CLI's commands, over a session's chat. Each one is SENT AS A MESSAGE, exactly as typing it
     * would be: a native session forwards a line starting with {@code /} to Claude Code as the slash
     * command it is, so what runs is the CLI's own command and its answer comes back in the chat.
     */
    private void commandMenu(String id, float x, float y) {
        List<Overlays.Item> items = new ArrayList<>();
        for (String[] c : ClaudeSessions.COMMANDS) {
            String command = c[0], label = c[1];
            items.add(Overlays.Item.of("square-terminal", label + "\t" + command,
                    () -> app.execution.sendToAgent(id, command)));
        }
        app.overlays.menu(x, y, items);
    }

    private void renameBubble(String id) {
        var b = app.layout.byId(id);
        if (b == null) return;
        app.overlays.prompt("Rename bubble", "The name agents and chats use for this team.", b.name, "Rename", name -> {
            if (app.change(() -> b.name = name, null)) app.overlays.toast("Renamed to “" + name + "”", Overlays.OK);
        });
    }

    // ── Selecting text ────────────────────────────────────────────────────

    /** A press in the chat: starts a selection, extends one with Shift, or takes a word or a paragraph. */
    void press(int mods) { sel.press(app.ui.mx, app.ui.my, (mods & GLFW_MOD_SHIFT) != 0, app.ui.time); }

    void drag() { sel.drag(app.ui.mx, app.ui.my); }

    /** Lets go; true when the press ended in a selection, so the click under it doesn't also fire. */
    boolean release() { return sel.release(); }

    boolean hasSelection() { return sel.has(); }

    void clearSelection() { sel.clear(); }

    /** Copy and Escape, while the chat holds a selection. */
    boolean key(int code, int mods) {
        if (!sel.has()) return false;
        if ((mods & GLFW_MOD_CONTROL) != 0 && (mods & GLFW_MOD_SHIFT) == 0 && code == GLFW_KEY_C) { copySelection(); return true; }
        if (code == GLFW_KEY_ESCAPE) { sel.clear(); return true; }
        return false;
    }

    /** Right click in the chat: copy what's selected, or the whole message under the pointer. */
    void contextMenu() {
        if (activeKey() == null) return; // the list of chats has nothing to copy
        Ui ui = app.ui;
        ChatText.Spot at = sel.overText(ui.mx, ui.my) ? sel.spotAt(ui.mx, ui.my) : null;
        List<Overlays.Item> items = new ArrayList<>();
        items.add(Overlays.Item.of("copy", "Copy\tCtrl C", this::copySelection).disabledWhen(sel.has() ? null : "Select some text first"));
        items.add(Overlays.Item.of("message-square", "Copy this message", () -> copyItem(at == null ? -1 : at.item()))
                .disabledWhen(at == null ? "Right-click on a message" : null));
        app.overlays.menu(ui.mx, ui.my, items);
    }

    /** Puts the selection on the clipboard. With nothing selected the clipboard is left as it was. */
    void copySelection() { toClipboard(selectionText()); }

    private void copyItem(int ordinal) {
        if (ordinal < 0) return;
        List<ChatText.Frag> frags = new ArrayList<>();
        collect(ordinal, ordinal, frags);
        toClipboard(ChatText.join(frags, new ChatText.Spot(ordinal, Long.MIN_VALUE, 0), new ChatText.Spot(ordinal, Long.MAX_VALUE, Integer.MAX_VALUE)));
    }

    private void toClipboard(String text) {
        if (text == null || text.isEmpty() || app.ui.window == 0) return;
        glfwSetClipboardString(app.ui.window, text);
        app.overlays.toast("Copied " + (text.indexOf('\n') < 0 ? text.length() + " characters" : text.lines().count() + " lines"), Overlays.OK);
    }

    /** The selected text, as it would paste: line breaks kept, wrapped lines joined, messages a blank line apart. */
    String selectionText() {
        if (!sel.has()) return null;
        ChatText.Spot from = sel.start(), to = sel.end();
        List<ChatText.Frag> frags = new ArrayList<>();
        collect(from.item(), to.item(), frags);
        return ChatText.join(frags, from, to);
    }

    /** Every run of text in items {@code from}..{@code to}, read from the layout so culled and folded parts agree. */
    private void collect(int from, int to, List<ChatText.Frag> out) {
        for (int i = Math.max(0, from); i < lastItems.size() && i <= to; i++) fragments(lastItems.get(i), i, out);
        if (lastAsk != null && ASK_ITEM >= from && ASK_ITEM <= to) askFragments(lastAsk, out);
    }

    private void fragments(Item it, int ordinal, List<ChatText.Frag> out) {
        switch (it.kind()) {
            case SERVICE -> {
                String[] lines = it.label().split("\n");
                for (int i = 0; i < lines.length; i++) out.add(new ChatText.Frag(ordinal, ChatText.key(SEC_NOTE, 0, i, 1), lines[i], i == lines.length - 1));
                procFragments(it.procs(), ordinal, SEC_NOTE_PROCS, out);
            }
            case BUBBLE -> {
                procFragments(it.procs(), ordinal, SEC_PROCS, out);
                if (it.message().text().isBlank()) return;
                Block b = it.block();
                float limit = b.collapsible() && !expanded.contains(it.message()) ? b.collapsedHeight() : b.height();
                float ry = 0;
                List<Row> rows = b.rows();
                for (int i = 0; i < rows.size() && ry < limit - .5f; ry += rows.get(i).height(), i++) {
                    Row r = rows.get(i);
                    switch (r.style()) {
                        case BODY, HEADING, CODE, BLANK -> out.add(new ChatText.Frag(ordinal, ChatText.key(SEC_ROWS, 0, i, 1), r.text(), r.end()));
                        case BULLET -> {
                            if (r.marker() != null) out.add(new ChatText.Frag(ordinal, ChatText.key(SEC_ROWS, 0, i, 0), r.marker(), false));
                            out.add(new ChatText.Frag(ordinal, ChatText.key(SEC_ROWS, 0, i, 1), r.text(), r.end()));
                        }
                        default -> { }
                    }
                }
            }
            case LIVE -> liveFragments(it, ordinal, out);
            default -> { }
        }
    }

    private void procFragments(List<Proc> procs, int ordinal, int section, List<ChatText.Frag> out) {
        for (int p = 0; p < procs.size(); p++) {
            Proc proc = procs.get(p);
            if (proc.open() && proc.timeline() != null) timelineFragments(proc.timeline(), ordinal, section, p, out);
        }
    }

    private void timelineFragments(Timeline t, int ordinal, int section, int part, List<ChatText.Frag> out) {
        for (StepView v : t.steps()) {
            List<Line> lines = v.lines();
            for (int i = 0; i < lines.size(); i++) out.add(new ChatText.Frag(ordinal, ChatText.key(section, part, v.step().index, i), lines.get(i).text(), lines.get(i).end()));
        }
        if (t.note() != null) out.add(new ChatText.Frag(ordinal, ChatText.key(section, part, 0xffff, 1), t.note(), true));
    }

    private void liveFragments(Item it, int ordinal, List<ChatText.Frag> out) {
        AgentProcess.Run run = it.live();
        if (run == null) return;
        if (runOpen.getOrDefault(run.id, false)) {
            timelineFragments(timeline(activeKey(), run, it.w() - BX * 2, null), ordinal, SEC_LIVE, 0, out);
            return;
        }
        if (run.steps == null) return;
        for (int i = Math.max(0, run.steps.size() - RECENT); i < run.steps.size(); i++) {
            AgentProcess.Step s = run.steps.get(i);
            String look = s.look();
            String title = look.equals("think") || look.equals("message") ? oneLine(s.text != null ? s.text : s.title) : s.title;
            out.add(new ChatText.Frag(ordinal, ChatText.key(SEC_LIVE, 0, i, 1), title, true));
        }
    }

    private void askFragments(RunnerHost.Ask ask, List<ChatText.Frag> out) {
        List<int[]> lines = app.ui.layout(ask.question(), lastAskWidth, 12.5f);
        int shown = Math.min(lastAskMax, lines.size());
        for (int i = 0; i < shown; i++) {
            int[] span = lines.get(i);
            out.add(new ChatText.Frag(ASK_ITEM, ChatText.key(SEC_ASK, 0, i, 1), ask.question().substring(span[0], span[1]),
                    i == shown - 1 || endsLine(ask.question(), span)));
        }
    }

    /** Whether a laid-out span ends its source line (rather than being wrapped on). */
    private static boolean endsLine(String text, int[] span) { return span[1] >= text.length() || text.charAt(span[1]) == '\n'; }

    /** Where the word {@code needle} was drawn, for a smoke render that drags a selection over it. */
    float[] smokeSpot(String needle) { return sel.spotOf(needle); }

    /** How far the open conversation is scrolled (the smoke render). */
    float smokeScroll() {
        String key = activeKey();
        return key == null ? 0 : view(key).scroll;
    }

    /** Selects text for a smoke render; applied once the frame after it has drawn its runs. */
    void smokeSelect(String from, String to) { pendingSelect = new String[]{from, to}; }

    /** Selects the word {@code at} sits in, as a double click would (the smoke render). */
    void smokeSelectWord(String at) { pendingSelect = new String[]{at}; }

    // ── Message layout ────────────────────────────────────────────────────

    private enum Style { BODY, HEADING, BULLET, CODE_START, CODE, CODE_END, BLANK }

    private record Row(String text, Style style, float indent, String marker, boolean end) {
        /** A row that ends its source line: wrapped continuations say so themselves. */
        Row(String text, Style style, float indent, String marker) { this(text, style, indent, marker, true); }

        float height() {
            return switch (style) {
                case BODY, BULLET -> LINE;
                case HEADING -> LINE + 3;
                case CODE -> CODE_LINE;
                case CODE_START, CODE_END -> 7;
                case BLANK -> 8;
            };
        }
    }

    /**
     * Wrapped text; blocks longer than {@code collapseAt} rows show {@code keep} rows until expanded.
     * {@code lastWidth} is the width of the final text row, or -1 when it ends in code.
     */
    private record Block(float width, List<Row> rows, float height, float widest, float collapsedHeight, int collapseAt, int keep, float lastWidth) {
        boolean collapsible() { return rows.size() > collapseAt; }
    }

    private Block block(Conversations.Message m, float width) {
        Block cached = blocks.get(m);
        if (cached != null && Math.abs(cached.width() - width) < .5f) return cached;
        // Jobs and reports fold early; conversation stays readable unless it is very long.
        boolean job = m.kind() == Conversations.Kind.TASK || m.kind() == Conversations.Kind.REPORT;
        Block b = layout(m.text(), width, job ? 18 : 60, job ? 12 : 40);
        blocks.put(m, b);
        return b;
    }

    /** Wraps message text into rows: paragraphs, headings, list items and fenced code blocks. */
    private Block layout(String text, float width, int collapseAt, int keep) {
        GpuContext gpu = app.gpu;
        List<Row> rows = new ArrayList<>();
        boolean code = false;
        float widest = 0, lastWidth = 0;
        for (String raw : text.strip().split("\n", -1)) {
            String line = raw.replace("\t", "    ");
            if (line.strip().startsWith("```")) {
                rows.add(new Row("", code ? Style.CODE_END : Style.CODE_START, 0, null));
                code = !code;
                if (code) widest = width;
                lastWidth = -1;
                continue;
            }
            if (code) {
                List<String> codeParts = gpu.wrap(line, width - 20, CODE_SIZE, GpuContext.MONO);
                for (int i = 0; i < codeParts.size(); i++) rows.add(new Row(codeParts.get(i), Style.CODE, 0, null, i == codeParts.size() - 1));
                continue;
            }
            if (line.isBlank()) {
                if (!rows.isEmpty() && rows.getLast().style() != Style.BLANK) rows.add(new Row("", Style.BLANK, 0, null));
                continue;
            }
            String clean = line.replace("**", "");
            Matcher heading = HEADING.matcher(clean), bullet = BULLET.matcher(clean);
            if (heading.matches()) {
                List<String> parts = gpu.wrap(heading.group(1), width, SIZE, GpuContext.SEMIBOLD);
                for (int i = 0; i < parts.size(); i++) {
                    String part = parts.get(i);
                    rows.add(new Row(part, Style.HEADING, 0, null, i == parts.size() - 1));
                    lastWidth = gpu.textWidth(part, SIZE, GpuContext.SEMIBOLD);
                    widest = Math.max(widest, lastWidth);
                }
            } else if (bullet.matches()) {
                String marker = bullet.group(2).matches("[-*•]") ? "–" : bullet.group(2);
                float indent = Math.min(3, bullet.group(1).length() / 2) * 12 + gpu.textWidth(marker, SIZE, GpuContext.REGULAR) + 7;
                boolean first = true;
                List<String> parts = gpu.wrap(bullet.group(3), width - indent, SIZE, GpuContext.REGULAR);
                for (int i = 0; i < parts.size(); i++) {
                    String part = parts.get(i);
                    rows.add(new Row(part, Style.BULLET, indent, first ? marker : null, i == parts.size() - 1));
                    lastWidth = indent + gpu.textWidth(part, SIZE, GpuContext.REGULAR);
                    widest = Math.max(widest, lastWidth);
                    first = false;
                }
            } else {
                List<String> parts = gpu.wrap(clean, width, SIZE, GpuContext.REGULAR);
                for (int i = 0; i < parts.size(); i++) {
                    String part = parts.get(i);
                    rows.add(new Row(part, Style.BODY, 0, null, i == parts.size() - 1));
                    lastWidth = gpu.textWidth(part, SIZE, GpuContext.REGULAR);
                    widest = Math.max(widest, lastWidth);
                }
            }
        }
        if (code) rows.add(new Row("", Style.CODE_END, 0, null));
        while (!rows.isEmpty() && rows.getLast().style() == Style.BLANK) rows.removeLast();
        if (rows.isEmpty()) rows.add(new Row("", Style.BODY, 0, null));
        float height = 0, collapsed = 0;
        for (int i = 0; i < rows.size(); i++) {
            height += rows.get(i).height();
            if (i < keep) collapsed = height;
        }
        return new Block(width, rows, height, Math.min(width, widest), collapsed, collapseAt, keep, lastWidth);
    }

    /**
     * Draws one run of selectable text, with the selection's highlight behind the glyphs. {@code key} says where
     * the run sits in its item's content, so a spot in the text means the same thing from one frame to the next.
     */
    private void text(long key, String s, float x, float cy, float h, float size, int colour, int face, boolean end) {
        float[] band = sel.record(key, s, x, cy - h / 2, h, size, face, end);
        if (band != null) Render2D.fillRound(app.gpu, band[0], cy - h / 2 + 1, Math.max(2, band[1] - band[0]), h - 2, 3, SELECTION);
        app.gpu.textMid(s, x, cy, size, colour, face);
    }

    /** Draws rows up to {@code limit} tall. Code plates span from CODE_START to CODE_END. */
    private void drawRows(Block b, float x, float y, float width, float limit) {
        GpuContext gpu = app.gpu;
        float ry = y;
        List<Row> rows = b.rows();
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (ry - y >= limit - .5f) break;
            switch (r.style()) {
                case BODY -> text(ChatText.key(SEC_ROWS, 0, i, 1), r.text(), x, ry + LINE / 2, LINE, SIZE, Ui.TEXT, GpuContext.REGULAR, r.end());
                case HEADING -> text(ChatText.key(SEC_ROWS, 0, i, 1), r.text(), x, ry + (LINE + 3) / 2 + 1, LINE + 3, SIZE, Ui.TEXT, GpuContext.SEMIBOLD, r.end());
                case BULLET -> {
                    if (r.marker() != null) {
                        float mw = gpu.textWidth(r.marker(), SIZE, GpuContext.REGULAR);
                        text(ChatText.key(SEC_ROWS, 0, i, 0), r.marker(), x + r.indent() - mw - 7, ry + LINE / 2, LINE, SIZE,
                                r.marker().equals("–") ? Ui.TEXT_2 : Ui.TEXT, GpuContext.REGULAR, false);
                    }
                    text(ChatText.key(SEC_ROWS, 0, i, 1), r.text(), x + r.indent(), ry + LINE / 2, LINE, SIZE, Ui.TEXT, GpuContext.REGULAR, r.end());
                }
                case CODE_START -> {
                    float plate = 0;
                    for (int j = i; j < rows.size(); j++) {
                        plate += rows.get(j).height();
                        if (rows.get(j).style() == Style.CODE_END) break;
                    }
                    Render2D.fillRound(gpu, x, ry + 1, width, plate - 2, 6, CODE_PLATE);
                }
                case CODE -> text(ChatText.key(SEC_ROWS, 0, i, 1), r.text(), x + 10, ry + CODE_LINE / 2, CODE_LINE, CODE_SIZE, 0xffc8c8c8, GpuContext.MONO, r.end());
                default -> { }
            }
            ry += r.height();
        }
    }

    // ── Messages ──────────────────────────────────────────────────────────

    private enum Kind { DATE, SERVICE, BUBBLE, LIVE }

    /**
     * One laid-out item. Bubbles know their side, whether they start or end a run of messages from
     * the same author (name on the first, tail and avatar on the last), their header line, and
     * whether the time fits beside the last line of text or needs a line of its own.
     */
    private record Item(Kind kind, Conversations.Message message, String label, float y, float w, float h,
                        boolean out, boolean first, boolean last, String header, Block block, boolean timeInline, Media media,
                        List<Proc> procs, AgentProcess.Run live) {}

    private static boolean isService(Conversations.Message m) {
        return m.kind() == Conversations.Kind.SYSTEM || m.author().equals("system") && m.kind() == Conversations.Kind.TEXT;
    }

    private static boolean joins(Conversations.Message a, Conversations.Message b) {
        return a != null && b != null && !isService(a) && !isService(b) && a.author().equals(b.author())
                && day(a.at()) == day(b.at()) && Math.abs(b.at() - a.at()) < 5 * 60_000
                && a.kind() == Conversations.Kind.TEXT && b.kind() == Conversations.Kind.TEXT;
    }

    private void drawMessages(String key, Conversations.Thread thread, float x, float top, float w, float viewH) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        View view = view(key);
        List<Conversations.Message> messages = thread.messages;
        boolean groupChat = Conversations.isBubble(key);
        float inner = w - PAD * 2;
        float avatarSpace = groupChat ? AVATAR + 8 : 0;
        float inMax = Math.min(inner - avatarSpace - TAIL, inner * .86f), outMax = Math.min(inner - TAIL, inner * .8f);
        float timeW = gpu.textWidth("00:00", TIME_SIZE, GpuContext.REGULAR);

        List<Item> items = new ArrayList<>(messages.size() + 4);
        float cy = 10;
        long lastDay = Long.MIN_VALUE;
        for (int i = 0; i < messages.size(); i++) {
            Conversations.Message m = messages.get(i);
            Conversations.Message prev = i > 0 ? messages.get(i - 1) : null, next = i + 1 < messages.size() ? messages.get(i + 1) : null;
            if (day(m.at()) != lastDay) {
                lastDay = day(m.at());
                if (!items.isEmpty()) cy += 10;
                items.add(new Item(Kind.DATE, null, dayLabel(m.at()), cy, 0, 22, false, true, true, null, null, false, null, List.of(), null));
                cy += 22 + 10;
            }
            if (isService(m)) {
                List<String> lines = gpu.wrap(oneLine(m.text()), inner * .8f - 20, PILL_SIZE, GpuContext.REGULAR);
                float pw = 0;
                for (String l : lines) pw = Math.max(pw, gpu.textWidth(l, PILL_SIZE, GpuContext.REGULAR));
                float ph = lines.size() * 16 + 6;
                if (prev != null && day(prev.at()) == lastDay) cy += 8;
                List<Proc> procs = procs(key, m, serviceWidth(inner), null, true);
                if (!procs.isEmpty()) ph += 4 + procsHeight(procs);
                items.add(new Item(Kind.SERVICE, m, String.join("\n", lines), cy, pw + 20, ph, false, true, true, null, null, false, null, procs, null));
                cy += ph + 8;
                continue;
            }
            boolean out = m.author().equals("user");
            boolean first = !joins(prev, m), last = !joins(m, next);
            String header = switch (m.kind()) {
                case TASK -> "Job from " + authorName(m.author());
                case REPORT -> m.author().equals("system") ? "Report" : "Report from " + authorName(m.author());
                // A one-agent team's chat can hold other agents' messages (its merged group history), so name anyone
                // who isn't the chat's own agent.
                default -> !out && first && (groupChat || m.author().startsWith("bubble:") || !m.author().equals(Conversations.targetId(key))) ? authorName(m.author()) : null;
            };
            float max = out ? outMax : inMax;
            Block b = block(m, max - BX * 2);
            boolean hasText = !m.text().isBlank();
            Media media = media(m.attachments(), Math.min(max - BX * 2, MEDIA_MAX));
            boolean folded = b.collapsible() && !expanded.contains(m);
            float textH = !hasText ? 0 : folded ? b.collapsedHeight() : b.height();
            float content = hasText ? b.widest() : 0;
            if (media != null) content = Math.max(content, media.width());
            if (header != null) content = Math.max(content, Math.min(max - BX * 2, gpu.textWidth(header, 12, GpuContext.MEDIUM)));
            boolean inline = hasText && !b.collapsible() && b.lastWidth() >= 0 && b.lastWidth() + 10 + timeW <= max - BX * 2;
            float footer;
            if (b.collapsible()) {
                footer = 22;
                content = Math.max(content, gpu.textWidth("Show 000 more lines", 11.5f, GpuContext.MEDIUM) + 12 + timeW);
            } else if (inline) {
                footer = 0;
                content = Math.max(content, b.lastWidth() + 10 + timeW);
            } else {
                footer = 15;
                content = Math.max(content, timeW);
            }
            float mediaH = media == null ? 0 : media.height() + (hasText ? MEDIA_GAP : 0) + (header == null ? 2 : 0);
            // What the agent did, behind a disclosure above the text; an open one takes the bubble's full width.
            List<Proc> procs = procs(key, m, max - BX * 2, m.author(), false);
            float procH = procs.isEmpty() ? 0 : procsHeight(procs) + 2;
            for (Proc proc : procs) content = Math.max(content, proc.open() ? max - BX * 2 : Math.min(max - BX * 2, disclosureWidth(proc)));
            float bh = BY + (header == null ? 0 : NAME_LINE) + procH + mediaH + textH + footer + BY;
            if (!items.isEmpty() && items.getLast().kind() == Kind.BUBBLE) cy += first ? 10 : 3;
            items.add(new Item(Kind.BUBBLE, m, null, cy, Math.max(40, content + BX * 2), bh, out, first, last, header, b, inline, media, procs, null));
            cy += bh;
        }
        // Turns still running: a live row each, after the messages.
        if (app.processView != GpuWorkspace.PROCESS_HIDDEN && !messages.isEmpty()) {
            for (AgentProcess.Run run : app.processes.live(key, app::chatKey)) {
                // Named in group chats, and in a direct chat when someone else works there (a request routed from it).
                String header = groupChat || !run.agent.equals(Conversations.targetId(key)) ? authorName(run.agent) : null;
                boolean open = runOpen.getOrDefault(run.id, false);
                float body = open ? timeline(key, run, inMax - BX * 2, null).height() + 4 : Math.min(RECENT, run.steps == null ? 0 : run.steps.size()) * LIVE_ROW;
                float lh = BY + (header == null ? 0 : NAME_LINE) + LIVE_LINE + body + BY + 2;
                cy += items.isEmpty() ? 0 : 10;
                items.add(new Item(Kind.LIVE, null, null, cy, inMax, lh, false, true, true, header, null, false, null, List.of(), run));
                cy += lh;
            }
        }
        lastItems = items;
        float content = cy + 12;

        float maxScroll = Math.max(0, content - viewH);
        if (view.target >= maxScroll - 2) view.follow = true;
        // A message arriving while text is selected leaves the view where it is, so the highlight doesn't run away.
        if (view.follow && !sel.has()) view.target = maxScroll;
        view.target = Ui.clamp(view.target, 0, maxScroll);
        view.scroll = Ui.clamp(view.scroll, 0, Math.max(maxScroll, view.scroll));
        view.scroll += (view.target - view.scroll) * (ui.instant ? 1 : 1 - (float) Math.exp(-16 * ui.dt));
        if (Math.abs(view.target - view.scroll) > .01f) ui.animating = true; else view.scroll = view.target;
        // Dragging a selection past the top or bottom edge scrolls the conversation, as the code editor does.
        if (sel.selecting() && ui.pressed != null && ui.pressed.startsWith("chat")) {
            float speed = ui.my < top ? (ui.my - top) * 10 : ui.my > top + viewH ? (ui.my - top - viewH) * 10 : 0;
            if (speed != 0) {
                view.target = view.scroll = Ui.clamp(view.target + speed * (float) ui.dt, 0, maxScroll);
                ui.animating = true;
            }
        }

        if (messages.isEmpty()) {
            drawEmpty(key, x, top, w, viewH);
            return;
        }

        gpu.clip(x, top, w, viewH);
        viewTop = top;
        viewBottom = top + viewH;
        sel.clip(top, top + viewH);
        // Short conversations sit at the bottom, next to the composer, as in Telegram.
        float origin = top - view.scroll + Math.max(0, viewH - content);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float iy = origin + it.y();
            if (iy > top + viewH + 20 || iy + it.h() < top - 40) continue;
            double born = it.message() == null ? -1 : it.message().born();
            float appear = born < 0 ? 1 : Ui.easeOut(ui.progress(born, .24));
            gpu.pushOpacity(appear);
            gpu.pushTransform();
            gpu.translate(0, (1 - appear) * 8);
            sel.item(i);
            switch (it.kind()) {
                case DATE -> pill(it.label(), x + w / 2, iy);
                case SERVICE -> service(it, i, key, x + w / 2, iy, serviceWidth(inner));
                case BUBBLE -> drawBubble(it, i, key, x, iy, w, groupChat, timeW);
                case LIVE -> drawLive(it, key, x, iy, groupChat);
            }
            gpu.popTransform();
            gpu.popOpacity();
        }
        gpu.unclip();

        // Jump to the latest message when scrolled away from it.
        float away = maxScroll - view.scroll;
        float jumpT = ui.ease("chat.jump." + key, !view.follow && away > 60);
        if (jumpT > .01f) {
            float d = 36, jx = x + w - PAD - d, jy = top + viewH - d - 10 + (1 - jumpT) * 6;
            gpu.pushOpacity(jumpT);
            ui.region("chat.jump", jx, jy, d, d, Ui.CURSOR_HAND, () -> view.follow = true);
            float hoverT = ui.ease("hover.chat.jump", ui.hover("chat.jump"));
            ui.shadow(jx, jy, d, d, 10, 10, .3f);
            Render2D.fillRound(gpu, jx, jy, d, d, 10, Ui.mix(0xff2a2a2a, 0xff343434, hoverT));
            app.icons.draw("ui/chevron-down", jx + 10, jy + 10, 16, Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT));
            ui.tooltip("chat.jump", "Jump to latest");
            gpu.popOpacity();
        }
    }

    private void drawBubble(Item it, int index, String key, float x, float y, float w, boolean groupChat, float timeW) {
        GpuContext gpu = app.gpu;
        Conversations.Message m = it.message();
        boolean out = it.out();
        float bw = it.w(), bh = it.h();
        float bx = out ? x + w - PAD - TAIL - bw : x + PAD + (groupChat ? AVATAR + 8 : 0) + TAIL;
        // Light themes put the panel below the canvas, so an incoming bubble takes the canvas (the brightest surface) to stand out.
        int colour = out ? OUT : GpuContext.lightTheme() ? 0xff161616 : IN;
        float big = RADIUS, small = JOINED;
        // Corners on the tail side are small inside a run and square where the tail attaches.
        float tl = out ? big : it.first() ? big : small;
        float bl = out ? big : it.last() ? 0 : small;
        float tr = out ? (it.first() ? big : small) : big;
        float br = out ? (it.last() ? 0 : small) : big;
        Render2D.fillRoundEach(gpu, bx, y, bw, bh, tl, tr, bl, br, colour);
        if (it.last()) tail(out ? bx + bw : bx, y + bh, !out, colour);

        if (!out && it.last() && (groupChat || m.author().startsWith("bubble:")) && !m.author().equals("system")) {
            float ax = x + PAD + AVATAR / 2;
            if (groupChat) avatarFor(m.author(), ax, y + bh - AVATAR / 2, AVATAR);
        }

        float ty = y + BY;
        if (it.header() != null) {
            gpu.textMid(gpu.ellipsize(it.header(), bw - BX * 2, 12, GpuContext.MEDIUM), bx + BX, ty + NAME_LINE / 2 - 1, 12, Ui.TEXT_2, GpuContext.MEDIUM);
            ty += NAME_LINE;
        }
        if (!it.procs().isEmpty()) ty = drawProcs(it.procs(), "chat.proc." + index, key, bx + BX, ty, bw - BX * 2, false, SEC_PROCS) + 2;
        if (it.media() != null) {
            if (it.header() == null) ty += 2;
            drawMedia(it.media(), index, key, bx + BX, ty, out);
            ty += it.media().height() + (m.text().isBlank() ? 0 : MEDIA_GAP);
        }
        Block b = it.block();
        boolean folded = b.collapsible() && !expanded.contains(m);
        float limit = m.text().isBlank() ? 0 : folded ? b.collapsedHeight() : b.height();
        if (!m.text().isBlank()) drawRows(b, bx + BX, ty, bw - BX * 2, limit);

        String time = CLOCK.format(Instant.ofEpochMilli(m.at()));
        float tw = gpu.textWidth(time, TIME_SIZE, GpuContext.REGULAR);
        int timeColour = out ? 0xff8f8f8f : Ui.TEXT_3;
        float timeY = y + bh - BY - 7;
        gpu.textMid(time, bx + bw - BX - tw, timeY, TIME_SIZE, timeColour, GpuContext.REGULAR);
        if (b.collapsible()) {
            String id = "chat.more." + index;
            String label = folded ? "Show " + (b.rows().size() - b.keep()) + " more lines" : "Show less";
            float lw = gpu.textWidth(label, 11.5f, GpuContext.MEDIUM);
            float ly = ty + limit;
            app.ui.region(id, bx + BX - 4, ly, lw + 8, 22, Ui.CURSOR_HAND, () -> { if (!expanded.remove(m)) expanded.add(m); });
            float hoverT = app.ui.ease("hover." + id, app.ui.hover(id));
            gpu.textMid(label, bx + BX, ly + 11, 11.5f, Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT), GpuContext.MEDIUM);
        }
    }

    /**
     * Telegram's bubble tail: from the bubble's edge a little above the bottom, a curve sweeps out to
     * a point on the bottom line. Drawn as a fan from the square corner with the same coverage ramp as the bubble.
     */
    private void tail(float edgeX, float bottom, boolean left, int colour) {
        GpuContext gpu = app.gpu;
        float s = left ? -1 : 1;
        float ax = edgeX, ay = bottom - 12, kx = edgeX, ky = bottom, tipX = edgeX + s * TAIL, tipY = bottom;
        int n = 10;
        float[] px = new float[n + 1], py = new float[n + 1];
        for (int i = 0; i <= n; i++) {
            float t = i / (float) n, u = 1 - t;
            px[i] = u * u * ax + 2 * u * t * kx + t * t * tipX;
            py[i] = u * u * ay + 2 * u * t * ky + t * t * tipY;
        }
        // Curve normals (outward), so the solid part stops the coverage inset inside every edge, like the bubble it joins.
        float[] nxs = new float[n + 1], nys = new float[n + 1];
        for (int i = 0; i <= n; i++) {
            int a = Math.max(0, i - 1), b = Math.min(n, i + 1);
            float tx = px[b] - px[a], ty = py[b] - py[a], len = (float) Math.hypot(tx, ty);
            if (len < 1e-4f) { tx = s; ty = 0; len = 1; }
            tx /= len;
            ty /= len;
            nxs[i] = left ? -ty : ty;
            nys[i] = left ? tx : -tx;
        }
        float inset = Render2D.coverageInset(gpu.matrix), feather = Render2D.coverageRamp(gpu.matrix) - inset;
        Render2D.beginVertex(gpu);
        var fan = gpu.begin(GpuContext.TRIANGLE_FAN);
        fan.vertex(gpu.matrix, kx - s * .01f, ky - inset, 0).color(colour);
        for (int i = 0; i <= n; i++) fan.vertex(gpu.matrix, px[i] - nxs[i] * inset, py[i] - nys[i] * inset, 0).color(colour);
        fan.vertex(gpu.matrix, kx, ky - inset, 0).color(colour);
        gpu.submit(fan);

        int clear = colour & 0xffffff;
        var skirt = gpu.begin(GpuContext.TRIANGLE_STRIP);
        for (int i = 0; i <= n; i++) {
            skirt.vertex(gpu.matrix, px[i] - nxs[i] * inset, py[i] - nys[i] * inset, 0).color(colour);
            skirt.vertex(gpu.matrix, px[i] + nxs[i] * feather, py[i] + nys[i] * feather, 0).color(clear);
        }
        gpu.submit(skirt);
        var base = gpu.begin(GpuContext.TRIANGLE_STRIP);
        base.vertex(gpu.matrix, tipX, tipY - inset, 0).color(colour);
        base.vertex(gpu.matrix, tipX, tipY + feather, 0).color(clear);
        base.vertex(gpu.matrix, kx, ky - inset, 0).color(colour);
        base.vertex(gpu.matrix, kx, ky + feather, 0).color(clear);
        gpu.submit(base);
        Render2D.endVertex();
    }

    /** A centred pill (dates, empty states) with its top at {@code y}. */
    private void pill(String text, float cx, float y) {
        GpuContext gpu = app.gpu;
        float tw = gpu.textWidth(text, PILL_SIZE, GpuContext.MEDIUM), pw = tw + 20;
        Render2D.fillRound(gpu, cx - pw / 2, y, pw, 22, 11, PILL);
        gpu.textMid(text, cx - tw / 2, y + 11, PILL_SIZE, Ui.TEXT_2, GpuContext.MEDIUM);
    }

    /** Service message: hand-offs and delegation notes in a centred pill, with the turns behind them under it. */
    private void service(Item it, int index, String key, float cx, float y, float procWidth) {
        GpuContext gpu = app.gpu;
        String[] lines = it.label().split("\n");
        float pw = it.w(), ph = lines.length * 16 + 6;
        Render2D.fillRound(gpu, cx - pw / 2, y, pw, ph, lines.length == 1 ? ph / 2 : 11, PILL);
        float ly = y + 3;
        for (int i = 0; i < lines.length; i++) {
            float lw = gpu.textWidth(lines[i], PILL_SIZE, GpuContext.REGULAR);
            text(ChatText.key(SEC_NOTE, 0, i, 1), lines[i], cx - lw / 2, ly + 8, 16, PILL_SIZE, Ui.TEXT_2, GpuContext.REGULAR, i == lines.length - 1);
            ly += 16;
        }
        if (!it.procs().isEmpty()) drawProcs(it.procs(), "chat.sproc." + index, key, cx - procWidth / 2, y + ph + 4, procWidth, true, SEC_NOTE_PROCS);
    }

    private void drawEmpty(String key, float x, float top, float w, float h) {
        GpuContext gpu = app.gpu;
        Ui ui = app.ui;
        String name = title(key);
        String id = Conversations.targetId(key);
        // A Claude session with an empty chat is a session that has not been pointed at a conversation
        // yet. Offering it here is the whole difference between "no messages" and somewhere to start:
        // the CLI almost certainly HAS conversations for that folder, and one of them is probably the
        // one you meant to carry on.
        boolean session = !Conversations.isBubble(key) && app.claudeMode() && app.session(id) != null;
        String text;
        if (Conversations.isBubble(key)) {
            var b = app.layout.byId(Conversations.targetId(key));
            text = b != null && b == app.layout.root() ? "Requests you send here are split into jobs for the team." : "Jobs for " + name + " show up here.";
        } else if (session) {
            text = app.cliSessionOf(id) != null
                    ? "Carrying on the conversation it was pointed at — type to continue it."
                    : "Type to start a conversation with Claude Code here, or carry one on that this folder already has.";
        } else {
            text = "Messages here go straight to " + name + ".";
        }
        float cy = top + h / 2;
        pill(session && app.cliSessionOf(id) == null ? "Nothing carried on yet" : "No messages here yet", x + w / 2, cy - 22);
        List<String> lines = gpu.wrap(text, Math.min(w - PAD * 2, 280), 12, GpuContext.REGULAR);
        float ly = cy + 10;
        for (String line : lines) {
            gpu.textMid(line, x + (w - gpu.textWidth(line, 12, GpuContext.REGULAR)) / 2, ly + 8, 12, Ui.TEXT_3, GpuContext.REGULAR);
            ly += 17;
        }
        if (!session || app.cliSessionOf(id) != null) return;
        float bw = gpu.textWidth("Continue a conversation…", 12, GpuContext.MEDIUM) + 30, bx = x + (w - bw) / 2;
        final float by = ly + 14;
        ui.button("chat.empty.resume", "Continue a conversation…", bx, by, bw, 32, false, true,
                () -> app.resumeMenu(id, bx, by + 36));
    }

    // ── What agents did ───────────────────────────────────────────────────

    private static final float DISC = 22, STEP_LINE = 16, MONO_LINE = 15, OUTPUT_LINE = 14, STEP_GAP = 6, STEP_INDENT = 20, TOGGLE = 18,
            LIVE_LINE = 22, LIVE_ROW = 19, PLATE_PAD = 10;
    private static final int RECENT = 3;

    /** A turn under a message: whether its steps show, its label, its height here and its laid-out steps when open. */
    private record Proc(AgentProcess.Run run, boolean open, String label, String count, float height, Timeline timeline, boolean plate) {}

    private record Line(String text, int face, float size, int colour, float height, boolean end) {
        Line(String text, int face, float size, int colour, float height) { this(text, face, size, colour, height, true); }
    }

    /** One step laid out: its icon, its lines, and the toggle under them (more lines, output) when there is one. */
    private record StepView(AgentProcess.Step step, String icon, int iconColour, List<Line> lines, String toggle, float height) {}

    private record Timeline(float width, int rev, int openKey, boolean loaded, List<StepView> steps, String note, float height) {}

    private static float serviceWidth(float inner) { return Math.min(inner * .9f, 460) - PLATE_PAD * 2; }

    private static int errorColour() { return Ui.mix(Ui.RED, Ui.TEXT, .3f); }

    /** The turns a message holds, as they show in it ({@code plate}: open ones sit on their own plate, under a note). */
    private List<Proc> procs(String key, Conversations.Message m, float width, String author, boolean plate) {
        if (m.processes().isEmpty() || app.processView == GpuWorkspace.PROCESS_HIDDEN) return List.of();
        List<Proc> out = new ArrayList<>();
        for (AgentProcess.Run run : m.processes()) {
            if (run.running()) continue;
            boolean open = runOpen.getOrDefault(run.id, app.processView == GpuWorkspace.PROCESS_EXPANDED);
            Timeline t = open ? timeline(key, run, width, m.text()) : null;
            float h = DISC + (t == null ? 0 : plate ? t.height() + PLATE_PAD * 2 + 4 : t.height() + 8);
            out.add(new Proc(run, open, processLabel(run, author), stepsLabel(run), h, t, plate));
        }
        return out;
    }

    private static float procsHeight(List<Proc> procs) {
        float h = 0;
        for (Proc p : procs) h += p.height();
        return h;
    }

    private float disclosureWidth(Proc p) {
        GpuContext gpu = app.gpu;
        return 18 + gpu.textWidth(p.label(), 11.5f, GpuContext.MEDIUM) + 12 + gpu.textWidth(p.count(), 11.5f, GpuContext.REGULAR);
    }

    /** "Worked for 1m 12s", or "Planner worked for 40s" when the turn isn't the message author's. */
    private String processLabel(AgentProcess.Run run, String author) {
        String time = AgentProcess.duration(run.seconds(System.currentTimeMillis()));
        String verb = switch (run.status) {
            case FAILED -> "failed after ";
            case STOPPED -> "stopped after ";
            case HANDED_OFF -> "handed off after ";
            case INTERRUPTED -> "interrupted after ";
            default -> "worked for ";
        };
        if (author != null && author.equals(run.agent)) return Character.toUpperCase(verb.charAt(0)) + verb.substring(1) + time;
        return authorName(run.agent) + " " + verb + time;
    }

    private static String stepsLabel(AgentProcess.Run run) {
        int n = run.total();
        return n == 0 ? "no steps" : n + (n == 1 ? " step" : " steps");
    }

    /** Opens or closes a turn's steps by id (the smoke render). */
    void openProcess(String runId, boolean open) { runOpen.put(runId, open); }

    /** Opens one step of a turn (the smoke render). */
    void openStep(String runId, int step) { openSteps.computeIfAbsent(runId, k -> new HashSet<>()).add(step); }

    private void toggleRun(String key, AgentProcess.Run run, boolean open) {
        runOpen.put(run.id, !open);
        view(key).follow = false; // what you're reading stays where it is
    }

    private void toggleStep(String key, AgentProcess.Run run, int step) {
        Set<Integer> open = openSteps.computeIfAbsent(run.id, k -> new HashSet<>());
        if (!open.remove(step)) open.add(step);
        view(key).follow = false;
    }

    /** Draws a message's disclosures (and the steps of open ones); returns the y under them. */
    private float drawProcs(List<Proc> procs, String id, String key, float x, float y, float w, boolean centred, int section) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        for (int i = 0; i < procs.size(); i++) {
            Proc p = procs.get(i);
            String rid = id + "." + i;
            float cw = gpu.textWidth(p.count(), 11.5f, GpuContext.REGULAR);
            String label = gpu.ellipsize(p.label(), Math.max(40, w - 18 - 12 - cw), 11.5f, GpuContext.MEDIUM);
            float lw = gpu.textWidth(label, 11.5f, GpuContext.MEDIUM), full = 18 + lw + 12 + cw;
            float dx = centred ? x + (w - full) / 2 : x;
            ui.region(rid, dx - 4, y, full + 8, DISC, Ui.CURSOR_HAND, () -> toggleRun(key, p.run(), p.open()));
            ui.tooltip(rid, p.open() ? "Hide what " + authorName(p.run().agent) + " did" : "Show what " + authorName(p.run().agent) + " did");
            float hoverT = ui.ease("hover." + rid, ui.hover(rid));
            int colour = Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT);
            int labelColour = p.run().status == AgentProcess.Status.FAILED ? Ui.mix(errorColour(), colour, .35f) : colour;
            app.icons.draw(p.open() ? "ui/chevron-down" : "ui/chevron-right", dx, y + DISC / 2 - 6, 12, colour);
            gpu.textMid(label, dx + 18, y + DISC / 2, 11.5f, labelColour, GpuContext.MEDIUM);
            gpu.textMid(p.count(), dx + 18 + lw + 12, y + DISC / 2, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
            y += DISC;
            if (p.open() && p.timeline() != null) {
                if (p.plate()) {
                    Render2D.fillRound(gpu, x - PLATE_PAD, y + 2, w + PLATE_PAD * 2, p.timeline().height() + PLATE_PAD * 2, 11, PILL);
                    drawTimeline(rid, key, p.run(), p.timeline(), x, y + 2 + PLATE_PAD, w, section, i);
                    y += p.timeline().height() + PLATE_PAD * 2 + 4;
                } else {
                    drawTimeline(rid, key, p.run(), p.timeline(), x, y + 2, w, section, i);
                    y += p.timeline().height() + 8;
                }
            }
        }
        return y;
    }

    /**
     * A turn's steps laid out for {@code width}, cached until the turn, the opened steps or the width change. A last
     * message step saying what the message under it says ({@code echo}) is left out.
     */
    private Timeline timeline(String key, AgentProcess.Run run, float width, String echo) {
        Set<Integer> open = openSteps.getOrDefault(run.id, Set.of());
        int openKey = open.hashCode();
        Timeline cached = timelines.get(run.id);
        if (cached != null && cached.rev() == run.rev && cached.openKey() == openKey && cached.loaded() == run.loaded() && Math.abs(cached.width() - width) < .5f) return cached;
        if (!run.loaded() && loadTried.add(run.id)) app.loadProcessSteps(key, run);
        float textW = Math.max(40, width - STEP_INDENT);
        List<StepView> views = new ArrayList<>();
        float height = 0;
        int skip = run.loaded() && !run.steps.isEmpty() && echoes(run.steps.getLast(), echo) ? run.steps.size() - 1 : -1;
        if (run.loaded()) for (AgentProcess.Step step : run.steps) {
            if (step.index == skip) continue;
            StepView v = stepView(step, open.contains(step.index), textW);
            views.add(v);
            height += v.height();
        }
        String note = !run.loaded() ? "The steps of this turn are no longer kept."
                : run.dropped > 0 ? run.dropped + (run.dropped == 1 ? " more step wasn't kept." : " more steps weren't kept.")
                : run.steps.isEmpty() ? "No steps were recorded." : null;
        if (note != null) height += STEP_LINE + 2;
        if (timelines.size() > 300) timelines.clear();
        Timeline t = new Timeline(width, run.rev, openKey, run.loaded(), views, note, Math.max(0, height - (note == null && !views.isEmpty() ? STEP_GAP : 0)));
        timelines.put(run.id, t);
        return t;
    }

    /** Whether a message step is the start of {@code message} (the reply the turn ended with). */
    static boolean echoes(AgentProcess.Step step, String message) {
        if (message == null || !step.kind.equals("message")) return false;
        String a = normal(step.text != null ? step.text : step.title), b = normal(message);
        int n = Math.min(60, Math.min(a.length(), b.length())) - 1;
        return n >= 12 && a.regionMatches(0, b, 0, n);
    }

    private static String normal(String text) { return text.replace("**", "").replaceAll("\\s+", " ").strip(); }

    private static String icon(String look) {
        return switch (look) {
            case "think" -> "ui/sparkles";
            case "message" -> "ui/message-square";
            case "read" -> "ui/file-text";
            case "search" -> "ui/search";
            case "web" -> "ui/globe";
            case "edit" -> "ui/pencil";
            case "command" -> "ui/square-terminal";
            case "task" -> "ui/network";
            case "workflow" -> "ui/workflow";
            case "ask" -> "ui/messages-square";
            case "report" -> "ui/circle-check";
            case "handoff" -> "ui/refresh-cw";
            case "error" -> "ui/circle-alert";
            default -> "ui/activity";
        };
    }

    /** Lays out one step: thinking and messages as soft text, commands in mono with their output, errors in red, the rest as one line. */
    private StepView stepView(AgentProcess.Step s, boolean open, float w) {
        GpuContext gpu = app.gpu;
        String look = s.look();
        List<Line> lines = new ArrayList<>();
        String toggle = null;
        int error = errorColour();
        switch (look) {
            case "think", "message" -> toggle = clampInto(lines, paragraphs(s.text != null ? s.text : s.title, w, 11.5f, GpuContext.REGULAR,
                    look.equals("think") ? Ui.TEXT_3 : Ui.TEXT_2, STEP_LINE), open, 3);
            case "workflow" -> {
                // A workflow's phases and agents, replaced as it runs, in the same monospace block as a command's output.
                lines.add(new Line(gpu.ellipsize(s.title, w, 11.5f, GpuContext.REGULAR), GpuContext.REGULAR, 11.5f, Ui.TEXT_2, STEP_LINE));
                if (s.output != null) {
                    // Closed: just its totals (the last line); open: phases, agents and totals.
                    String[] all = s.output.split("\n");
                    if (open) lines.addAll(paragraphs(lastLines(s.output, 70), w, 10.5f, GpuContext.MONO, Ui.TEXT_3, OUTPUT_LINE));
                    else lines.add(new Line(gpu.ellipsize(all[all.length - 1], w, 10.5f, GpuContext.MONO), GpuContext.MONO, 10.5f, Ui.TEXT_3, OUTPUT_LINE));
                    toggle = open ? "Hide the workflow" : "Show the workflow";
                }
            }
            case "command" -> {
                List<Line> command = paragraphs(s.text != null ? s.text : s.title, w, 11, GpuContext.MONO, Ui.TEXT_2, MONO_LINE);
                if (s.output != null) {
                    lines.addAll(open || command.size() <= 2 ? command : command.subList(0, 2));
                    toggle = open ? "Hide output" : "Show output";
                } else {
                    toggle = clampInto(lines, command, open, 2);
                }
                if (s.exit != null && s.exit != 0 && !s.title.contains("(exit ")) lines.add(new Line("exit " + s.exit, GpuContext.MEDIUM, 10.5f, error, 15));
                if (open && s.output != null) {
                    lines.add(new Line("", GpuContext.REGULAR, 10.5f, Ui.TEXT_3, 3));
                    lines.addAll(paragraphs(lastLines(s.output, 60), w, 10.5f, GpuContext.MONO, Ui.TEXT_3, OUTPUT_LINE));
                }
            }
            case "error" -> toggle = clampInto(lines, paragraphs(s.text != null ? s.text : s.title, w, 11.5f, GpuContext.REGULAR, error, STEP_LINE), open, 4);
            case "task" -> {
                lines.add(new Line(gpu.ellipsize(s.title, w, 11.5f, GpuContext.REGULAR), GpuContext.REGULAR, 11.5f, Ui.TEXT_2, STEP_LINE));
                if (s.text != null) {
                    if (open) lines.addAll(paragraphs(s.text, w, 11.5f, GpuContext.REGULAR, Ui.TEXT_3, STEP_LINE));
                    toggle = open ? "Hide the brief" : "Show the brief";
                }
            }
            default -> {
                lines.add(new Line(gpu.ellipsize(s.title, w, 11.5f, GpuContext.REGULAR), GpuContext.REGULAR, 11.5f, Ui.TEXT_2, STEP_LINE));
                if (s.output != null) {
                    if (open) lines.addAll(paragraphs(lastLines(s.output, 40), w, 10.5f, GpuContext.MONO, Ui.TEXT_3, OUTPUT_LINE));
                    toggle = open ? "Hide results" : "Show results";
                }
            }
        }
        float height = STEP_GAP + (toggle == null ? 0 : TOGGLE);
        for (Line l : lines) height += l.height();
        int iconColour = look.equals("error") || s.failed ? error : Ui.TEXT_3;
        return new StepView(s, icon(look), iconColour, lines, toggle, height);
    }

    /** Adds {@code all} to {@code into}, only the first {@code keep} lines unless open; returns the toggle's label, or null. */
    private static String clampInto(List<Line> into, List<Line> all, boolean open, int keep) {
        if (all.size() <= keep) { into.addAll(all); return null; }
        into.addAll(open ? all : all.subList(0, keep));
        int more = all.size() - keep;
        return open ? "Show less" : "Show " + more + (more == 1 ? " more line" : " more lines");
    }

    /** Wrapped text: paragraphs keep their breaks, a blank line becomes a small gap, markdown bold markers go. */
    private List<Line> paragraphs(String text, float w, float size, int face, int colour, float lineH) {
        List<Line> out = new ArrayList<>();
        if (text == null) return out;
        for (String raw : text.strip().split("\n", -1)) {
            String line = raw.replace("\t", "    ").replace("**", "").stripTrailing();
            if (line.isBlank()) {
                if (!out.isEmpty() && !out.getLast().text().isEmpty()) out.add(new Line("", face, size, colour, 6));
                continue;
            }
            List<String> parts = app.gpu.wrap(line, w, size, face);
            for (int i = 0; i < parts.size(); i++) out.add(new Line(parts.get(i), face, size, colour, lineH, i == parts.size() - 1));
            if (out.size() > 400) break;
        }
        while (!out.isEmpty() && out.getLast().text().isEmpty()) out.removeLast();
        return out;
    }

    private static String lastLines(String text, int n) {
        String[] lines = text.stripTrailing().split("\n", -1);
        if (lines.length <= n) return text.stripTrailing();
        return "…\n" + String.join("\n", Arrays.copyOfRange(lines, lines.length - n, lines.length));
    }

    private void drawTimeline(String id, String key, AgentProcess.Run run, Timeline t, float x, float y, float w, int section, int part) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float sy = y;
        for (StepView v : t.steps()) {
            if (sy > viewBottom + 20) return;
            if (sy + v.height() < viewTop - 20) { sy += v.height(); continue; }
            AgentProcess.Step s = v.step();
            float first = v.lines().isEmpty() ? STEP_LINE : v.lines().getFirst().height();
            app.icons.draw(v.icon(), x, sy + first / 2 - 6.5f, 13, v.iconColour());
            String sid = id + ".s" + s.index;
            boolean file = s.path != null && !s.path.isBlank() && !s.kind.equals("think") && !s.kind.equals("message");
            float hoverT = 0;
            if (file) {
                ui.region(sid, x, sy, w, first, Ui.CURSOR_HAND, () -> app.live.openActivityPath(s.path));
                ui.tooltip(sid, "Open " + s.path);
                hoverT = ui.ease("hover." + sid, ui.hover(sid));
            }
            float ly = sy;
            for (int i = 0; i < v.lines().size(); i++) {
                Line l = v.lines().get(i);
                if (!l.text().isEmpty()) text(ChatText.key(section, part, s.index, i), l.text(), x + STEP_INDENT, ly + l.height() / 2, l.height(), l.size(),
                        i == 0 && file ? Ui.mix(l.colour(), Ui.TEXT, hoverT) : l.colour(), l.face(), l.end());
                ly += l.height();
            }
            if (v.toggle() != null) {
                String tid = sid + ".more";
                float tw = gpu.textWidth(v.toggle(), 11, GpuContext.MEDIUM);
                ui.region(tid, x + STEP_INDENT - 4, ly, tw + 8, TOGGLE, Ui.CURSOR_HAND, () -> toggleStep(key, run, s.index));
                float th = ui.ease("hover." + tid, ui.hover(tid));
                gpu.textMid(v.toggle(), x + STEP_INDENT, ly + TOGGLE / 2, 11, Ui.mix(Ui.TEXT_3, Ui.TEXT_2, th), GpuContext.MEDIUM);
            }
            sy += v.height();
        }
        if (t.note() != null) text(ChatText.key(section, part, 0xffff, 1), gpu.ellipsize(t.note(), w - STEP_INDENT, 11, GpuContext.REGULAR),
                x + STEP_INDENT, sy + STEP_LINE / 2, STEP_LINE, 11, Ui.TEXT_3, GpuContext.REGULAR, true);
    }

    /**
     * A turn still running: what the agent is doing now in a slow shimmer, how long it has worked, and its latest steps
     * (all of them once clicked open).
     */
    private void drawLive(Item it, String key, float x, float y, boolean groupChat) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        AgentProcess.Run run = it.live();
        float bx = x + PAD + (groupChat ? AVATAR + 8 : 0) + TAIL, bw = it.w(), bh = it.h();
        boolean open = runOpen.getOrDefault(run.id, false);
        String id = "chat.live." + run.id;
        ui.region(id, bx, y, bw, bh, Ui.CURSOR_HAND, () -> toggleRun(key, run, open));
        ui.tooltip(id, open ? "Show only the latest steps" : "Show every step so far");
        float hoverT = ui.ease("hover." + id, ui.hover(id));
        int plate = GpuContext.lightTheme() ? 0xff161616 : IN;
        Render2D.fillRound(gpu, bx, y, bw, bh, RADIUS, Ui.mix(plate, GpuContext.lightTheme() ? 0xff1c1c1c : 0xff262626, hoverT * .6f));
        if (groupChat) avatarFor(run.agent, x + PAD + AVATAR / 2, y + bh - AVATAR / 2, AVATAR);

        float ty = y + BY;
        if (it.header() != null) {
            gpu.textMid(gpu.ellipsize(it.header(), bw - BX * 2, 12, GpuContext.MEDIUM), bx + BX, ty + NAME_LINE / 2 - 1, 12, Ui.TEXT_2, GpuContext.MEDIUM);
            ty += NAME_LINE;
        }
        long seconds = run.seconds(System.currentTimeMillis());
        String elapsed = seconds / 60 + ":" + String.format(Locale.ROOT, "%02d", seconds % 60);
        float ew = gpu.textWidth(elapsed, TIME_SIZE, GpuContext.REGULAR);
        String doing = app.doing(run.agent);
        if (doing == null || doing.isBlank()) doing = run.label.isBlank() ? "Working" : run.label;
        shimmer(gpu.ellipsize(doing, bw - BX * 2 - ew - 12, 12.5f, GpuContext.REGULAR), bx + BX, ty + LIVE_LINE / 2, 12.5f);
        gpu.textMid(elapsed, bx + bw - BX - ew, ty + LIVE_LINE / 2, TIME_SIZE, Ui.TEXT_3, GpuContext.REGULAR);
        ty += LIVE_LINE;
        if (open) {
            drawTimeline(id, key, run, timeline(key, run, bw - BX * 2, null), bx + BX, ty + 2, bw - BX * 2, SEC_LIVE, 0);
        } else if (run.steps != null) {
            for (int i = Math.max(0, run.steps.size() - RECENT); i < run.steps.size(); i++) {
                AgentProcess.Step s = run.steps.get(i);
                String look = s.look();
                app.icons.draw(icon(look), bx + BX, ty + LIVE_ROW / 2 - 6, 12, look.equals("error") || s.failed ? errorColour() : Ui.TEXT_3);
                String title = look.equals("think") || look.equals("message") ? oneLine(s.text != null ? s.text : s.title) : s.title;
                text(ChatText.key(SEC_LIVE, 0, i, 1), gpu.ellipsize(title, bw - BX * 2 - 18, 11.5f, look.equals("command") ? GpuContext.MONO : GpuContext.REGULAR),
                        bx + BX + 18, ty + LIVE_ROW / 2, LIVE_ROW, look.equals("command") ? 11 : 11.5f, Ui.TEXT_3,
                        look.equals("command") ? GpuContext.MONO : GpuContext.REGULAR, true);
                ty += LIVE_ROW;
            }
        }
        // The shimmer and the clock need frames while this shows: a gentle rate, or once a second with reduced motion.
        ui.wake(ui.instant ? Math.floor(ui.time) + 1 : ui.time + 1 / 24.0);
    }

    /** Text with a soft highlight sweeping across it; plain with reduced motion. */
    private void shimmer(String text, float x, float cy, float size) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        if (ui.instant || text.isEmpty()) {
            gpu.textMid(text, x, cy, size, Ui.TEXT_2, GpuContext.REGULAR);
            return;
        }
        float width = gpu.textWidth(text, size, GpuContext.REGULAR), band = 70, period = 2.2f;
        float phase = (float) ((ui.time % period) / period) * (width + band * 2) - band;
        int i = 0;
        while (i < text.length()) {
            int next = text.offsetByCodePoints(i, 1);
            float left = gpu.textWidth(text.substring(0, i), size, GpuContext.REGULAR), right = gpu.textWidth(text.substring(0, next), size, GpuContext.REGULAR);
            float d = Math.abs((left + right) / 2 - phase) / band, k = Math.max(0, 1 - d);
            k = k * k * (3 - 2 * k);
            gpu.textMid(text.substring(i, next), x + left, cy, size, Ui.mix(Ui.TEXT_3, Ui.TEXT, .35f + .65f * k), GpuContext.REGULAR);
            i = next;
        }
    }

    // ── Attachments in messages ───────────────────────────────────────────

    private static final float MEDIA_MAX = 320, MEDIA_GAP = 6, MEDIA_RADIUS = 9, FILE_ROW = 42, CELL_GAP = 3;

    /** A picture or video tile, or a file row, placed in a message relative to the content's top-left corner. */
    private record Cell(Attachments.Attachment file, float x, float y, float w, float h, boolean row) {}

    private record Media(List<Cell> cells, float width, float height) {}

    /** "Photo", "2 photos", "Video", "report.pdf", "3 files". */
    static String filesLabel(List<Attachments.Attachment> files) {
        long pictures = files.stream().filter(Attachments.Attachment::image).count(), videos = files.stream().filter(Attachments.Attachment::video).count();
        if (files.size() == 1) return pictures == 1 ? "Photo" : videos == 1 ? "Video" : files.getFirst().name();
        if (pictures == files.size()) return files.size() + " photos";
        if (videos == files.size()) return files.size() + " videos";
        return files.size() + " files";
    }

    /**
     * Lays out a message's attachments within {@code maxW}: one picture or video at its own shape (height capped), two
     * or more as a two-column grid (an odd last one spans both), then other files as rows under them.
     */
    private Media media(List<Attachments.Attachment> files, float maxW) {
        if (files.isEmpty()) return null;
        List<Attachments.Attachment> visual = new ArrayList<>(), other = new ArrayList<>();
        for (Attachments.Attachment a : files) (a.image() || a.video() ? visual : other).add(a);
        List<Cell> cells = new ArrayList<>();
        float y = 0, width = 0;
        if (visual.size() == 1) {
            Attachments.Attachment a = visual.getFirst();
            float aspect = a.w() > 0 && a.h() > 0 ? a.w() / (float) a.h() : 16 / 10f;
            float w = maxW, h = Ui.clamp(w / aspect, 90, 300);
            if (h >= 300 && w / aspect > 300) w = Math.max(140, Math.min(maxW, 300 * aspect));
            cells.add(new Cell(a, 0, 0, w, h, false));
            y = h;
            width = w;
        } else if (visual.size() > 1) {
            float cw = (maxW - CELL_GAP) / 2, ch = Math.round(cw * .78f);
            for (int i = 0; i < visual.size(); i++) {
                boolean spanning = i == visual.size() - 1 && visual.size() % 2 == 1;
                float cx = spanning ? 0 : (i % 2) * (cw + CELL_GAP);
                cells.add(new Cell(visual.get(i), cx, y, spanning ? maxW : cw, ch, false));
                if (spanning || i % 2 == 1) y += ch + CELL_GAP;
            }
            y -= CELL_GAP;
            width = maxW;
        }
        for (Attachments.Attachment a : other) {
            if (y > 0) y += 4;
            float nameW = app.gpu.textWidth(a.name(), 12.5f, GpuContext.MEDIUM);
            float w = Math.min(maxW, Math.max(180, 34 + 10 + nameW + 8));
            cells.add(new Cell(a, 0, y, w, FILE_ROW - 4, true));
            y += FILE_ROW - 4;
            width = Math.max(width, w);
        }
        return new Media(cells, width, y);
    }

    private void drawMedia(Media media, int index, String key, float x, float y, boolean out) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        for (int i = 0; i < media.cells().size(); i++) {
            Cell c = media.cells().get(i);
            Attachments.Attachment a = c.file();
            float cx = x + c.x(), cy = y + c.y();
            String id = "chat.att." + index + "." + i;
            Runnable open = a.image() ? () -> app.viewer.open(a, key) : () -> app.openExternally(app.attachments.path(a));
            ui.region(id, cx, cy, c.w(), c.h(), Ui.CURSOR_HAND, open);
            float hoverT = ui.ease("hover." + id, ui.hover(id));
            if (c.row()) {
                if (hoverT > .01f) Render2D.fillRound(gpu, cx - 4, cy - 2, c.w() + 8, c.h() + 4, 8, Ui.alpha(out ? 0xff4a4a4a : 0xff2a2a2a, hoverT));
                Render2D.fillRound(gpu, cx, cy + 1, 34, 34, 8, out ? 0xff4a4a4a : 0xff2c2c2c);
                String icon = a.video() ? "ui/file-video" : a.type().startsWith("text/") || a.type().equals("application/json") ? "ui/file-text" : "ui/file";
                app.icons.draw(icon, cx + 9, cy + 10, 16, Ui.TEXT);
                float tx = cx + 34 + 10, room = c.w() - 44;
                gpu.textMid(gpu.ellipsize(a.name(), room, 12.5f, GpuContext.MEDIUM), tx, cy + 11, 12.5f, Ui.TEXT, GpuContext.MEDIUM);
                gpu.textMid(Attachments.size(a.size()), tx, cy + 27, 11, out ? 0xff9a9a9a : Ui.TEXT_3, GpuContext.REGULAR);
                ui.tooltip(id, "Open " + a.name());
                continue;
            }
            AttachmentImages.Image image = app.images.thumbnail(a, c.w(), c.h(), MEDIA_RADIUS);
            if (image != null) {
                gpu.image(image.texture(), cx, cy, c.w(), c.h(), 0xffffffff);
            } else {
                Render2D.fillRound(gpu, cx, cy, c.w(), c.h(), MEDIA_RADIUS, out ? 0xff4a4a4a : 0xff2a2a2a);
                app.icons.draw(a.video() ? "ui/file-video" : "ui/image", cx + c.w() / 2 - 11, cy + c.h() / 2 - 11, 22, Ui.TEXT_3);
            }
            if (hoverT > .01f) Render2D.fillRound(gpu, cx, cy, c.w(), c.h(), MEDIA_RADIUS, Ui.alpha(0xffffffff, .06f * hoverT));
            if (a.video()) {
                // A square play plate: the video opens in the system player.
                float p = 40, px = cx + (c.w() - p) / 2, py = cy + (c.h() - p) / 2;
                Palette.raw(true); // over the picture, so the same in every theme
                Render2D.fillRound(gpu, px, py, p, p, 10, Ui.alpha(0xff000000, .62f + .2f * hoverT));
                app.icons.draw("ui/play", px + 11, py + 11, 18, 0xfffefefe);
                Palette.raw(false);
                ui.tooltip(id, "Play " + a.name());
            } else {
                ui.tooltip(id, a.name() + "\tClick to view or mark up");
            }
        }
    }

    // ── Attaching from the composer ───────────────────────────────────────

    private static final float CHIP = 44, CHIP_GAP = 6;

    /** Height of the row(s) of files waiting in the composer (0 when none). */
    private float pendingHeight(Conversations.Thread thread, float w) {
        if (thread.pending.isEmpty()) return 0;
        return chipRows(thread, w) * (CHIP + CHIP_GAP) + 10;
    }

    private float chipWidth(Attachments.Attachment a) {
        if (a.image() || a.video()) return CHIP;
        return Math.min(190, 34 + app.gpu.textWidth(a.name(), 12, GpuContext.MEDIUM) + 30);
    }

    private int chipRows(Conversations.Thread thread, float w) {
        int rows = 1;
        float cx = 0, room = w - 20;
        for (Attachments.Attachment a : thread.pending) {
            float cw = chipWidth(a);
            if (cx > 0 && cx + cw > room) { rows++; cx = 0; }
            cx += cw + CHIP_GAP;
        }
        return rows;
    }

    /** Files waiting to be sent: picture tiles and file chips, each with a remove button. */
    private void drawPending(Conversations.Thread thread, float x, float y, float w) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float cx = x + 10, cy = y + 10, room = w - 20;
        for (int i = 0; i < thread.pending.size(); i++) {
            Attachments.Attachment a = thread.pending.get(i);
            float cw = chipWidth(a);
            if (cx > x + 10 && cx - x - 10 + cw > room) { cx = x + 10; cy += CHIP + CHIP_GAP; }
            String id = "chat.pending." + i;
            ui.region(id, cx, cy, cw, CHIP, Ui.CURSOR_HAND, a.image() ? () -> app.viewer.open(a, activeKey()) : () -> app.openExternally(app.attachments.path(a)));
            if (a.image() || a.video()) {
                AttachmentImages.Image image = app.images.thumbnail(a, CHIP, CHIP, 8);
                if (image != null) gpu.image(image.texture(), cx, cy, CHIP, CHIP, 0xffffffff);
                else {
                    Render2D.fillRound(gpu, cx, cy, CHIP, CHIP, 8, 0xff242424);
                    app.icons.draw(a.video() ? "ui/file-video" : "ui/image", cx + 13, cy + 13, 18, Ui.TEXT_3);
                }
            } else {
                Render2D.fillRound(gpu, cx, cy, cw, CHIP, 8, 0xff222222);
                app.icons.draw("ui/file", cx + 10, cy + CHIP / 2 - 8, 16, Ui.TEXT_2);
                gpu.textMid(gpu.ellipsize(a.name(), cw - 34 - 30, 12, GpuContext.MEDIUM), cx + 34, cy + CHIP / 2 - 7, 12, Ui.TEXT, GpuContext.MEDIUM);
                gpu.textMid(Attachments.size(a.size()), cx + 34, cy + CHIP / 2 + 9, 10.5f, Ui.TEXT_3, GpuContext.REGULAR);
            }
            ui.tooltip(id, a.name());
            // The remove button sits on the chip's top-right corner.
            String xid = "chat.pending.remove." + i;
            float bs = 18, bx = cx + cw - bs - 3, by = cy + 3;
            ui.region(xid, bx, by, bs, bs, Ui.CURSOR_HAND, () -> thread.pending.remove(a));
            float hoverT = ui.ease("hover." + xid, ui.hover(xid));
            Palette.raw(true); // sits on the tile's picture, so the same in every theme
            Render2D.fillRound(gpu, bx, by, bs, bs, 5, Ui.alpha(0xff000000, .7f + .2f * hoverT));
            app.icons.draw("ui/x", bx + 4, by + 4, 10, Ui.mix(0xffd0d0d0, 0xfffefefe, hoverT));
            Palette.raw(false);
            ui.tooltip(xid, "Remove");
            cx += cw + CHIP_GAP;
        }
    }

    /**
     * Hover and click targets over the folded pastes in the composer. The field draws the plates; these sit on top of it,
     * so pointing at one shows what it holds and clicking opens what can be done with it.
     */
    private void pasteChips(Conversations.Thread thread) {
        Ui ui = app.ui;
        String value = thread.draft.value();
        for (Pastes.Chunk chunk : thread.pastes.in(value)) {
            int[] span = thread.pastes.span(value, chunk.id());
            if (span == null) continue;
            List<float[]> rows = ui.rects("composer", span[0], span[1]);
            for (int i = 0; i < rows.size(); i++) {
                float[] r = rows.get(i);
                String id = "chat.paste." + chunk.id() + "." + i;
                ui.region(id, r[0] - 3, r[1], r[2] + 6, r[3], Ui.CURSOR_HAND, () -> pasteMenu(thread, chunk, r[0] - 3, r[1] + r[3] + 4));
                ui.tooltip(id, () -> pasteCard(chunk));
            }
        }
    }

    /** What can be done with a folded paste: show it in the message, copy it back out, or drop it. */
    private void pasteMenu(Conversations.Thread thread, Pastes.Chunk chunk, float x, float y) {
        List<Overlays.Item> items = new ArrayList<>();
        TextInput draft = thread.draft;
        if (!chunk.attached() && chunk.chars() <= Pastes.UNFOLD_CHARS)
            items.add(Overlays.Item.of("maximize", "Show it in the message", () -> {
                int[] span = thread.pastes.span(draft.value(), chunk.id());
                if (span == null) return;
                draft.replace(span[0], span[1], chunk.text());
                app.ui.focus("composer");
            }));
        items.add(Overlays.Item.of("copy", "Copy it", () -> {
            if (app.window != 0) glfwSetClipboardString(app.window, chunk.text());
        }));
        items.add(Overlays.Item.of("trash-2", "Remove", () -> {
            int[] span = thread.pastes.span(draft.value(), chunk.id());
            if (span != null) draft.replace(span[0], span[1], "");
            app.ui.focus("composer");
        }));
        app.overlays.menu(x, y, items);
    }

    /** The hover card for a folded paste: how big it is and how it starts. */
    private void pasteCard(Pastes.Chunk chunk) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float a = ui.tooltipAlpha();
        if (a <= 0) return;
        List<String> lines = Pastes.preview(chunk);
        String title = chunk.attached() ? "Pasted — sent as " + chunk.file().name() : "Pasted text";
        String meta = Pastes.meta(chunk);
        int rest = chunk.lines() - lines.size();
        String hint = rest > 0 ? String.format("%,d more lines — click the chip for what to do with it", rest) : "Click the chip for what to do with it";
        float pad = 11, maxW = Math.min(640, ui.w - 24), body = 11, lineH = 16;
        float width = Math.max(gpu.textWidth(title, 12, GpuContext.MEDIUM), gpu.textWidth(meta, 11, GpuContext.REGULAR));
        for (String l : lines) width = Math.max(width, gpu.textWidth(l, body, GpuContext.MONO));
        width = Ui.clamp(Math.max(width, gpu.textWidth(hint, 10.5f, GpuContext.REGULAR)) + pad * 2, 220, maxW);
        float height = pad + 16 + 16 + (lines.isEmpty() ? 0 : 8 + lines.size() * lineH) + 22 + pad - 2;
        float cx = Ui.clamp(ui.mx + 10, 8, ui.w - width - 8), cy = ui.my - height - 14;
        if (cy < 8) cy = Math.min(ui.my + 20, ui.h - height - 8);
        gpu.pushOpacity(a);
        gpu.pushTransform();
        gpu.translate(0, (1 - a) * 4);
        ui.shadow(cx, cy, width, height, 8, 14, .35f);
        Render2D.fillRound(gpu, cx, cy, width, height, 8, 0xff212121);
        float ty = cy + pad;
        gpu.textMid(gpu.ellipsize(title, width - pad * 2, 12, GpuContext.MEDIUM), cx + pad, ty + 8, 12, Ui.TEXT, GpuContext.MEDIUM);
        ty += 16;
        gpu.textMid(gpu.ellipsize(meta, width - pad * 2, 11, GpuContext.REGULAR), cx + pad, ty + 8, 11, Ui.TEXT_3, GpuContext.REGULAR);
        ty += 16;
        if (!lines.isEmpty()) {
            ty += 8;
            for (String l : lines) {
                gpu.textMid(gpu.ellipsize(l, width - pad * 2, body, GpuContext.MONO), cx + pad, ty + lineH / 2, body, Ui.TEXT_2, GpuContext.MONO);
                ty += lineH;
            }
        }
        ui.hairline(cx + pad, ty + 6, cx + width - pad, 0xff2a2a2a);
        gpu.textMid(hint, cx + pad, ty + 15, 10.5f, Ui.TEXT_3, GpuContext.REGULAR);
        gpu.popTransform();
        gpu.popOpacity();
    }

    private void attachMenu(String key, float x, float y) {
        List<Overlays.Item> items = List.of(
                Overlays.Item.of("file", "File…", () -> pickFiles(key)),
                Overlays.Item.of("monitor", "Screenshot of the screen", () -> screenshot(key)),
                Overlays.Item.of("globe", "Capture a web page…", () -> capturePage(key, false)),
                Overlays.Item.of("globe", "Capture a whole web page…", () -> capturePage(key, true)));
        app.overlays.menu(x, y, items);
    }

    /** Adds stored files to a chat's composer, keeping at most ten; on the UI thread. */
    void addPending(String key, List<Attachments.Attachment> files) {
        if (files.isEmpty()) return;
        Conversations.Thread thread = app.conversations.thread(key);
        int room = Attachments.MAX_PER_MESSAGE - thread.pending.size();
        for (Attachments.Attachment a : files) {
            if (thread.pending.contains(a)) continue;
            if (room-- <= 0) {
                app.overlays.toast("A message can carry " + Attachments.MAX_PER_MESSAGE + " files; the rest weren't added.", Overlays.WARN);
                break;
            }
            thread.pending.add(a);
        }
        if (key.equals(activeKey())) app.ui.focus("composer");
    }

    /** Copies files from disk into the store off the UI thread, then adds them to the composer of {@code key}. */
    void attachPaths(String key, List<Path> paths) {
        if (paths.isEmpty()) return;
        Thread.ofVirtual().name("pointbridge-attach").start(() -> {
            List<Attachments.Attachment> stored = new ArrayList<>();
            List<String> problems = new ArrayList<>();
            for (Path path : paths) {
                try {
                    stored.add(app.attachments.importFile(path));
                } catch (Attachments.TooLarge e) {
                    problems.add(path.getFileName() + " is " + e.getMessage());
                } catch (java.io.IOException e) {
                    problems.add(path.getFileName() + ": " + (e.getMessage() == null ? "couldn't be read" : e.getMessage()));
                }
            }
            app.post(() -> {
                addPending(key, stored);
                if (!problems.isEmpty()) app.overlays.toast("Not attached: " + String.join("; ", problems), Overlays.WARN);
            });
        });
    }

    /** Files dropped on the window go to the open chat (the main bubble's when the list is showing). */
    void dropFiles(List<Path> paths) {
        String key = activeKey();
        if (key == null) {
            focusComposer();
            key = activeKey();
        }
        if (key != null) attachPaths(key, paths);
    }

    private void pickFiles(String key) {
        Thread.ofVirtual().name("pointbridge-file-picker").start(() -> {
            List<Path> chosen = new ArrayList<>();
            try {
                Process p = new ProcessBuilder("zenity", "--file-selection", "--multiple", "--separator=\n", "--title=Attach files", "--filename=" + app.repo + "/")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (p.waitFor() == 0) for (String line : out.split("\n")) if (!line.isBlank()) chosen.add(Path.of(line.strip()));
            } catch (java.io.IOException e) {
                app.post(() -> app.overlays.toast("Attaching files needs zenity, or drop files onto the window.", Overlays.WARN));
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            attachPaths(key, chosen);
        });
    }

    private void screenshot(String key) {
        Thread.ofVirtual().name("pointbridge-screenshot").start(() -> {
            try {
                Thread.sleep(350); // let the menu fade out of the picture
                byte[] png = Capture.screen();
                Attachments.Attachment a = app.attachments.save(png, Capture.screenName());
                app.post(() -> addPending(key, List.of(a)));
            } catch (Capture.Failed e) {
                app.post(() -> app.overlays.toast(e.getMessage(), Overlays.ERROR));
            } catch (java.io.IOException e) {
                app.post(() -> app.overlays.toast("Couldn't store the screenshot: " + e.getMessage(), Overlays.ERROR));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void capturePage(String key, boolean full) {
        app.overlays.prompt(full ? "Capture a whole web page" : "Capture a web page",
                "Loaded in headless Chrome at 1440 × 900" + (full ? ", then captured from top to bottom." : ". Localhost works, so you can capture a dev server."),
                "", "Capture", "http://localhost:3000 or https://example.com", 4000, url -> {
                    String shown;
                    try {
                        shown = Capture.checkUrl(url);
                    } catch (Capture.Failed e) {
                        app.overlays.toast(e.getMessage(), Overlays.WARN);
                        return;
                    }
                    app.overlays.toast("Capturing " + shown + "…", Overlays.INFO);
                    Thread.ofVirtual().name("pointbridge-capture").start(() -> {
                        try {
                            byte[] png = Capture.page(shown, 1440, 900, full);
                            Attachments.Attachment a = app.attachments.save(png, Capture.pageName(shown));
                            app.post(() -> addPending(key, List.of(a)));
                        } catch (Capture.Failed e) {
                            app.post(() -> app.overlays.toast(e.getMessage(), Overlays.ERROR));
                        } catch (java.io.IOException e) {
                            app.post(() -> app.overlays.toast("Couldn't store the capture: " + e.getMessage(), Overlays.ERROR));
                        }
                    });
                });
    }

    /** Ctrl V in the composer with no text on the clipboard: attach the picture, or the files copied in a file manager. */
    void pasteImage() {
        String key = activeKey();
        if (key == null) return;
        Thread.ofVirtual().name("pointbridge-paste").start(() -> {
            byte[] types = Attachments.run(List.of("wl-paste", "--list-types"), 3, 64_000);
            if (types == null) return;
            String type = null;
            boolean files = false;
            for (String t : new String(types, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (t.strip().equals("image/png")) { type = "image/png"; break; }
                if (type == null && t.strip().startsWith("image/")) type = t.strip();
                if (t.strip().equals("text/uri-list")) files = true;
            }
            if (type == null && files) {
                byte[] list = Attachments.run(List.of("wl-paste", "--no-newline", "--type", "text/uri-list"), 3, 1_000_000);
                List<Path> paths = new ArrayList<>();
                if (list != null) for (String line : new String(list, java.nio.charset.StandardCharsets.UTF_8).split("\r?\n")) {
                    if (!line.startsWith("file://")) continue;
                    try { paths.add(Path.of(java.net.URI.create(line.strip()))); } catch (IllegalArgumentException ignored) { /* not a local file */ }
                }
                if (!paths.isEmpty()) attachPaths(key, paths);
                return;
            }
            if (type == null) return;
            byte[] image = Attachments.run(List.of("wl-paste", "--no-newline", "--type", type), 10, Attachments.MAX_BYTES);
            if (image == null || image.length == 0) return;
            try {
                Attachments.Attachment a = app.attachments.save(image, "Pasted image");
                app.post(() -> addPending(key, List.of(a)));
            } catch (java.io.IOException e) {
                app.post(() -> app.overlays.toast("Couldn't attach the pasted picture: " + e.getMessage(), Overlays.ERROR));
            }
        });
    }

    // ── A question for you ────────────────────────────────────────────────

    /**
     * The question an agent is putting to the user in this chat, or null: its own chat, or the chat its turn is working in
     * (an agent in a team job asks from the bubble's chat, which is where the user is watching).
     */
    RunnerHost.Ask openQuestion(String key) {
        List<RunnerHost.Ask> open = openQuestions(key);
        return open.isEmpty() ? null : open.get(0);
    }

    /** Every question open in this chat, oldest first: the card shows the first and says how many are behind it. */
    List<RunnerHost.Ask> openQuestions(String key) {
        if (app.asks.isEmpty()) return List.of();
        String chat = app.chatKey(key);
        List<RunnerHost.Ask> out = new ArrayList<>();
        for (RunnerHost.Ask ask : app.asks.values()) {
            if (!ask.forUser() || !ask.open()) continue;
            if (app.chatKey(Conversations.agentKey(ask.from())).equals(chat)) { out.add(ask); continue; }
            for (AgentProcess.Run run : app.processes.all())
                if (run.running() && run.agent.equals(ask.from()) && app.chatKey(run.key).equals(chat)) { out.add(ask); break; }
        }
        return out;
    }

    private static final float ASK_PAD = 12, ASK_OPTION = 28;

    /**
     * How many lines of the question the card shows. A plan (native Claude mode's ExitPlanMode) is there to be read before
     * it is approved, so it gets as many as fit in the top half of the chat rather than the four a short question needs.
     */
    private int askLines(RunnerHost.Ask ask, float h) {
        if (!HelpDesk.PLAN_HEADER.equals(ask.header())) return 4;
        return Math.max(4, Math.min(16, (int) ((h * .5f - 120) / 18)));
    }

    private float questionHeight(RunnerHost.Ask ask, float w, int max) {
        int lines = app.ui.layout(ask.question(), w - 2 * ASK_PAD, 12.5f).size();
        float text = Math.min(max, Math.max(1, lines)) * 18;
        float options = ask.options().isEmpty() ? 20 : optionRows(ask, w) * (ASK_OPTION + 6);
        return ASK_PAD + 16 + text + 6 + options + ASK_PAD;
    }

    private int optionRows(RunnerHost.Ask ask, float w) {
        int rows = 1;
        float cx = 0, room = w - 2 * ASK_PAD;
        for (RunnerHost.Ask.Option o : ask.options()) {
            float ow = optionWidth(o);
            if (cx > 0 && cx + ow > room) { rows++; cx = 0; }
            cx += ow + 6;
        }
        return rows;
    }

    private float optionWidth(RunnerHost.Ask.Option o) {
        return Math.min(240, app.gpu.textWidth(o.label(), 12, GpuContext.MEDIUM) + 34);
    }

    /** The card: who is asking, what they asked, and the answers they offered (keys 1-6 pick one). */
    private void drawQuestion(RunnerHost.Ask ask, float x, float y, float w, float h, int max) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        Render2D.fillRound(gpu, x, y, w, h, 12, 0xff1b1a16);
        Render2D.strokeRound(gpu, x, y, w, h, 12, 1, Ui.alpha(Ui.AMBER, .35f));
        Team.Agent from = app.agent(ask.from());
        int open = openQuestions(activeKey() == null ? "" : activeKey()).size();
        String who = (from == null ? "An agent" : from.name()) + " is asking you" + (open > 1 ? " (1 of " + open + ")" : "");
        float ty = y + ASK_PAD + 6;
        gpu.textMid(who, x + ASK_PAD, ty, 11.5f, Ui.AMBER, GpuContext.MEDIUM);
        if (ask.header() != null && !ask.header().isBlank()) {
            float hx = x + ASK_PAD + gpu.textWidth(who, 11.5f, GpuContext.MEDIUM) + 8;
            float hw = gpu.textWidth(ask.header(), 10.5f, GpuContext.MEDIUM) + 12;
            if (hx + hw < x + w - ASK_PAD) {
                Render2D.fillRound(gpu, hx, ty - 8, hw, 16, 8, 0xff2a2822);
                gpu.textMid(ask.header(), hx + 6, ty, 10.5f, Ui.TEXT_2, GpuContext.MEDIUM);
            }
        }
        // A way out: the agent is told nobody answered and carries on, rather than the chat staying captured.
        String skip = "chat.answer.skip." + ask.id();
        float sx = x + w - ASK_PAD - 14;
        ui.region(skip, sx - 4, ty - 12, 22, 22, Ui.CURSOR_HAND, () -> {
            if (app.execution != null) app.execution.stopQuestion(ask.id());
        });
        gpu.textMid("\u00d7", sx + 3, ty, 14, ui.hover(skip) ? Ui.TEXT : Ui.TEXT_3, GpuContext.REGULAR);
        ui.tooltip(skip, "Skip this question — the agent is told nobody answered and carries on");
        if (ask.deadlineAt() > 0) {
            long left = ask.deadlineAt() - System.currentTimeMillis();
            String when = left <= 0 ? "time is up" : left >= 60_000 ? (left / 60_000) + " min left" : (left / 1000) + "s left";
            float ww = gpu.textWidth(when, 10.5f, GpuContext.REGULAR);
            gpu.textMid(when, sx - 10 - ww, ty, 10.5f, Ui.TEXT_3, GpuContext.REGULAR);
            ui.wake(ui.time + 1);
        }
        float qy = ty + 18;
        List<int[]> lines = ui.layout(ask.question(), w - 2 * ASK_PAD, 12.5f);
        lastAsk = ask;
        lastAskWidth = w - 2 * ASK_PAD;
        lastAskMax = max;
        sel.item(ASK_ITEM);
        sel.clip(y, y + h);
        int shown = Math.min(max, lines.size());
        for (int i = 0; i < shown; i++) {
            int[] span = lines.get(i);
            String line = ask.question().substring(span[0], span[1]);
            if (i == max - 1 && lines.size() > max) line = gpu.ellipsize(line + " …", w - 2 * ASK_PAD, 12.5f, GpuContext.REGULAR);
            text(ChatText.key(SEC_ASK, 0, i, 1), line, x + ASK_PAD, qy + i * 18, 18, 12.5f, Ui.TEXT, GpuContext.REGULAR,
                    i == shown - 1 || endsLine(ask.question(), span));
        }
        float oy = qy + Math.min(max, Math.max(1, lines.size())) * 18 + 6;
        if (ask.options().isEmpty()) {
            gpu.textMid("Your next message here answers #" + ask.id() + ".", x + ASK_PAD, oy + 8, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
            return;
        }
        float ox = x + ASK_PAD;
        int n = 0;
        for (RunnerHost.Ask.Option option : ask.options()) {
            float ow = optionWidth(option);
            if (ox > x + ASK_PAD && ox + ow > x + w - ASK_PAD) { ox = x + ASK_PAD; oy += ASK_OPTION + 6; }
            String id = "chat.answer." + ask.id() + "." + n;
            String label = option.label();
            ui.region(id, ox, oy, ow, ASK_OPTION, Ui.CURSOR_HAND, () -> answer(ask.id(), label));
            float hoverT = ui.ease("hover." + id, ui.hover(id));
            Render2D.fillRound(gpu, ox, oy, ow, ASK_OPTION, 8, Ui.mix(0xff2b2a24, 0xff3a382e, hoverT));
            gpu.textMid(String.valueOf(n + 1), ox + 10, oy + ASK_OPTION / 2, 10.5f, Ui.TEXT_3, GpuContext.MONO);
            gpu.textMid(gpu.ellipsize(label, ow - 32, 12, GpuContext.MEDIUM), ox + 22, oy + ASK_OPTION / 2, 12, Ui.TEXT, GpuContext.MEDIUM);
            ox += ow + 6;
            n++;
        }
    }

    /** Answers the open question in the active chat with one of the options it offered (free text goes through send()). */
    void answer(int id, String label) {
        if (app.execution == null || label == null) return;
        String refused = app.execution.answerQuestion(id, List.of(label), null);
        if (refused != null && app.overlays != null) app.overlays.toast(refused, Overlays.WARN);
    }

    /** Number keys 1-6 answer the open question in this chat; returns whether one was. */
    boolean answerByNumber(int index) {
        String key = activeKey();
        RunnerHost.Ask ask = key == null ? null : openQuestion(key);
        if (ask == null || index < 0 || index >= ask.options().size()) return false;
        answer(ask.id(), ask.options().get(index).label());
        return true;
    }

    // ── Composer ──────────────────────────────────────────────────────────

    private float composerHeight(Conversations.Thread thread, float w) {
        float lineHeight = Math.round(SIZE * 1.45f);
        int lines = thread.draft.isBlank() ? 1 : app.ui.layout(thread.draft.value(), w - 26, SIZE).size();
        float field = Ui.clamp(lines * lineHeight + 24, 46, 190);
        return pendingHeight(thread, w) + field + 36;
    }

    /** How many slash commands the menu shows at once; the rest need more typing. */
    private static final int SLASH_ROWS = 7;

    /**
     * The CLI's own slash commands, over the composer, while a native agent's chat is being typed a command into: the same
     * list a terminal offers, from what that session reported. Clicking one writes it into the message; Pointbridge sends
     * it through untouched, and the CLI runs it (many, like /context, cost no tokens at all).
     */
    private void drawSlashMenu(String key, Conversations.Thread thread, float x, float y, float w) {
        if (Conversations.isBubble(key) || app.execution == null) return;
        String draft = thread.draft.value();
        if (!draft.startsWith("/") || draft.contains("\n") || draft.contains(" ")) return;
        Team.Agent agent = app.agent(Conversations.targetId(key));
        if (agent == null || !agent.nativeClaude()) return;
        AgentBackend.Harness harness = app.execution.harness(agent.id());
        if (harness == null || harness.commands().isEmpty()) return;
        String typed = draft.substring(1).toLowerCase(java.util.Locale.ROOT);
        List<AgentBackend.Command> matches = new ArrayList<>();
        for (AgentBackend.Command c : harness.commands()) if (c.name().toLowerCase(java.util.Locale.ROOT).startsWith(typed)) matches.add(c);
        if (matches.isEmpty()) return;
        int shown = Math.min(SLASH_ROWS, matches.size());
        float row = 26, pad = 6, height = shown * row + pad * 2 + (matches.size() > shown ? 16 : 0);
        float top = y - height - 8;
        GpuContext gpu = app.gpu;
        Render2D.fillRound(gpu, x, top, w, height, 12, 0xff1b1b1b);
        for (int i = 0; i < shown; i++) {
            AgentBackend.Command c = matches.get(i);
            float ry = top + pad + i * row;
            String id = "chat.slash." + c.name();
            app.ui.region(id, x + 4, ry, w - 8, row, Ui.CURSOR_HAND, () -> {
                thread.draft.set("/" + c.name() + " ");
                focusComposer();
            });
            float hoverT = app.ui.ease("hover." + id, app.ui.hover(id));
            if (hoverT > .01f) Render2D.fillRound(gpu, x + 4, ry, w - 8, row, 8, Ui.mix(0xff1b1b1b, 0xff262626, hoverT));
            gpu.textMid("/" + c.name(), x + 12, ry + row / 2, 12f, Ui.TEXT, GpuContext.REGULAR);
            float nameWidth = gpu.textWidth("/" + c.name(), 12f, GpuContext.REGULAR);
            String detail = c.hint() != null && !c.hint().isBlank() ? c.hint() : c.description();
            if (detail != null && !detail.isBlank())
                gpu.textMid(gpu.ellipsize(detail, w - nameWidth - 34, 11f, GpuContext.REGULAR), x + 20 + nameWidth, ry + row / 2, 11f, Ui.TEXT_3, GpuContext.REGULAR);
        }
        if (matches.size() > shown)
            gpu.textMid((matches.size() - shown) + " more — keep typing", x + 12, top + height - pad - 8, 11f, Ui.TEXT_4, GpuContext.REGULAR);
    }

    /** The composer box: the message field on top, a send (or stop) button in its bottom corner. */
    private void drawComposer(String key, Conversations.Thread thread, float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        String id = Conversations.targetId(key);
        boolean group = Conversations.isBubble(key);
        boolean focused = "composer".equals(ui.focus);
        float focusT = ui.ease("chat.composer.focus", focused);
        // No outline: the box is a slightly raised fill that lifts a step further while you type.
        Render2D.fillRound(gpu, x, y, w, h, 12, Ui.mix(0xff151515, 0xff191919, focusT));

        float chips = pendingHeight(thread, w);
        if (chips > 0) drawPending(thread, x, y, w);
        drawSlashMenu(key, thread, x, y, w);
        var root = app.layout.root();
        String placeholder = group && root != null && root.id.equals(id) ? "Do something (hopefully)..." : "Message " + title(key) + "…";
        ui.textField("composer", thread.draft, x, y + chips, w, h - 32 - chips, placeholder, SIZE, 13, 12, false);
        pasteChips(thread);

        float bs = 28, bx = x + w - bs - 8, by = y + h - bs - 8;
        ui.iconButton("chat.attach", "paperclip", x + 6, by, bs, 16, "Attach a file, a screenshot or a web page", () -> attachMenu(key, x + 6, by));
        // Claude Code's own Shift+Tab cycle, as a button that sticks: what this session may do without
        // asking. It goes on the command line the CLI is started with, in both views.
        ClaudeSessions.Session claudeSession = group || !app.claudeMode() ? null : app.session(id);
        if (claudeSession != null) {
            String mode = claudeSession.permission();
            String label = ClaudeSessions.permissionLabel(mode);
            float lw = gpu.textWidth(label, 10.5f, GpuContext.MEDIUM);
            float px = x + 6 + bs + 6, pw = lw + 26;
            boolean loose = ClaudeSessions.BYPASS.equals(mode);
            ui.region("chat.permission", px, by, pw, bs, Ui.CURSOR_HAND, () -> app.cycleSessionPermission(id));
            float hoverT = ui.ease("hover.chat.permission", ui.hover("chat.permission"));
            Render2D.fillRound(gpu, px, by, pw, bs, 8, Ui.mix(loose ? 0xff2a2320 : 0xff222222, loose ? 0xff352b26 : 0xff2c2c2c, hoverT));
            app.icons.draw(ClaudeSessions.PLAN.equals(mode) ? "ui/workflow" : loose ? "ui/lock-open" : "ui/lock",
                    px + 7, by + 7, 14, loose ? Ui.AMBER : Ui.TEXT_3);
            gpu.textMid(label, px + 7 + 14 + 4, by + bs / 2, 10.5f, loose ? Ui.AMBER : Ui.TEXT_2, GpuContext.MEDIUM);
            ui.tooltip("chat.permission", "What " + claudeSession.name() + " may do without asking — click to cycle\tShift Tab in the CLI");
        }
        // Stop sits beside Send while something works in this chat and interrupts it, like Esc in a CLI: the conversation is
        // kept, and sending stays possible (a message goes into the turn that's running, or waits for the agent's next one).
        // In a bubble or group chat it stops every turn working there and the plan waits; in an agent's own chat, where no job
        // of its own runs, it stops that agent's turn only and the job it works for carries on. Shift-click forces.
        String solo = app.execution == null ? null : app.execution.agentRunningIn(key);
        boolean jobHere = solo == null && app.execution != null && app.execution.chatBusy(key);
        if (jobHere || solo != null) {
            float sx = bx - bs - 6;
            ui.region("chat.stop", sx, by, bs, bs, Ui.CURSOR_HAND, () -> {
                boolean force = ui.shiftClick();
                if (jobHere) { if (force) app.execution.stopChat(key); else app.execution.interruptChat(key); }
                else if (force) app.execution.stopAgent(solo);
                else app.execution.interruptAgent(solo);
            });
            float hoverT = ui.ease("hover.chat.stop", ui.hover("chat.stop"));
            float pressT = ui.ease("press.chat.stop", ui.held("chat.stop") ? 1 : 0, 30);
            gpu.pushTransform();
            gpu.scaleAbout(sx + bs / 2, by + bs / 2, 1 - pressT * .08f);
            Render2D.fillRound(gpu, sx, by, bs, bs, 8, Ui.mix(0xff2e2e2e, 0xff383838, hoverT));
            Render2D.fillRound(gpu, sx + bs / 2 - 4.5f, by + bs / 2 - 4.5f, 9, 9, 2, Ui.TEXT);
            gpu.popTransform();
            ui.tooltip("chat.stop", jobHere
                    ? "Stop: the agents stop, keep their conversations, and the plan waits for you — Shift-click to force stop"
                    : "Stop " + title(key) + "'s turn — the rest of the job goes on. Shift-click to force stop");
        }
        {
            boolean enabled = !thread.draft.isBlank() || !thread.pending.isEmpty();
            ui.region("chat.send", bx, by, bs, bs, enabled ? Ui.CURSOR_HAND : Ui.CURSOR_ARROW, () -> {
                send();
                focusComposer();
            });
            float on = ui.ease("chat.send.on", enabled);
            float hoverT = ui.ease("hover.chat.send", enabled && ui.hover("chat.send"));
            float pressT = ui.ease("press.chat.send", ui.held("chat.send") && enabled ? 1 : 0, 30);
            gpu.pushTransform();
            gpu.scaleAbout(bx + bs / 2, by + bs / 2, 1 - pressT * .08f);
            Render2D.fillRound(gpu, bx, by, bs, bs, 8, Ui.mix(0xff222222, Ui.mix(0xffe6e6e6, 0xfffefefe, hoverT), on));
            app.icons.draw("ui/arrow-up", bx + 6.5f, by + 6.5f, 15, Ui.mix(Ui.TEXT_4, 0xff0a0a0a, on));
            gpu.popTransform();
            if (enabled) ui.tooltip("chat.send", "Send\tCtrl Enter");
        }
    }
}
