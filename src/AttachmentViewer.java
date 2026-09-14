import java.nio.file.Path;
import java.util.*;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The full-window image viewer, opened from a picture in a chat. <b>Mark up</b> turns it into the feedback tool: drag
 * across the picture to box what should change, write a note for each numbered box, and <b>Send feedback</b> posts a
 * copy with the boxes drawn in and the notes with their regions to the chat the picture came from (see {@link Feedback}).
 */
final class AttachmentViewer {
    private static final float TOP = 56, PAD = 20, SIDE = 336, NOTE_ROW = 70, TAG = 20;

    /** A box in the picture's pixels and its note. */
    private record Draft(float[] box, TextInput note) {}

    private final GpuWorkspace app;
    private Attachments.Attachment current;
    private String chatKey;
    private boolean markup, sending;
    private final List<Draft> marks = new ArrayList<>();
    private final TextInput message = new TextInput("", 4000, true);
    private double openedAt;
    /** Where the picture was drawn last frame: x, y and UI units per picture pixel. */
    private float imageX, imageY, imageScale = 1;
    private float[] drawing;
    private float notesScroll, notesTarget;

    AttachmentViewer(GpuWorkspace app) { this.app = app; }

    boolean isOpen() { return current != null; }

    boolean marking() { return current != null && markup; }

    /** Opens a picture from the chat {@code key}. */
    void open(Attachments.Attachment attachment, String key) {
        if (attachment == null || !attachment.image()) return;
        current = attachment;
        chatKey = key;
        markup = false;
        sending = false;
        marks.clear();
        message.set("");
        notesScroll = notesTarget = 0;
        openedAt = app.ui.time;
        app.ui.focus(null);
        Sounds.window(true);
    }

    void close() {
        if (current == null) return;
        current = null;
        drawing = null;
        marks.clear();
        app.ui.focus(null);
        Sounds.window(false);
    }

    void startMarkup() {
        if (current == null) return;
        markup = true;
        app.ui.focus(null);
    }

    /** The boxes so far in picture pixels {x, y, w, h} (smoke checks). */
    List<float[]> boxes() {
        List<float[]> out = new ArrayList<>();
        for (Draft d : marks) out.add(d.box().clone());
        return out;
    }

    /** Adds a box (picture pixels) with a note; used by the smoke render. */
    void addMark(float x, float y, float w, float h, String note) {
        marks.add(new Draft(new float[]{x, y, w, h}, new TextInput(note, Feedback.MAX_NOTE, true)));
    }

    private int imageWidth(AttachmentImages.Image texture) { return current.w() > 0 ? current.w() : texture == null ? 1 : texture.width(); }
    private int imageHeight(AttachmentImages.Image texture) { return current.h() > 0 ? current.h() : texture == null ? 1 : texture.height(); }

    // ── Drawing ───────────────────────────────────────────────────────────

    void draw() {
        if (current == null) return;
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float t = Ui.easeOut(ui.progress(openedAt, .18));
        ui.blocker("viewer.backdrop", markup ? null : this::close);
        gpu.pushOpacity(t);
        gpu.fill(0, 0, ui.w, ui.h, Ui.alpha(0xff000000, .88f));

        AttachmentImages.Image texture = app.images.full(current);
        int pw = imageWidth(texture), ph = imageHeight(texture);
        float areaX = PAD, areaY = TOP, areaW = ui.w - PAD * 2 - (markup ? SIDE + PAD : 0), areaH = ui.h - TOP - PAD;
        // Fit the window; small pictures (a phone screenshot) grow to at most twice their size.
        imageScale = Math.min(2, Math.min(areaW / pw, areaH / ph));
        float iw = pw * imageScale, ih = ph * imageScale;
        imageX = areaX + (areaW - iw) / 2;
        imageY = areaY + (areaH - ih) / 2;

        drawHeader(ui.w);
        gpu.pushTransform();
        gpu.translate(0, (1 - t) * 10);
        if (texture != null) gpu.image(texture.texture(), imageX, imageY, iw, ih, 0xffffffff);
        else {
            Render2D.fillRound(gpu, imageX, imageY, iw, ih, 8, 0xff161616);
            String label = "Loading picture…";
            gpu.textMid(label, imageX + (iw - gpu.textWidth(label, 12, GpuContext.REGULAR)) / 2, imageY + ih / 2, 12, Ui.TEXT_3, GpuContext.REGULAR);
        }
        if (!markup) ui.region("viewer.picture", imageX, imageY, iw, ih, Ui.CURSOR_ARROW, null); // clicking the picture itself doesn't close it
        if (markup) {
            ui.region("viewer.image", imageX, imageY, iw, ih, Ui.CURSOR_HAND, null, this::beginMark);
            for (int i = 0; i < marks.size(); i++) drawBox(marks.get(i).box(), i + 1, false);
            if (drawing != null) drawBox(drawing, marks.size() + 1, true);
            if (marks.isEmpty() && drawing == null) {
                String hint = "Drag across the picture to box something that should change";
                float hw = gpu.textWidth(hint, 12, GpuContext.MEDIUM) + 24;
                float hx = imageX + (iw - hw) / 2, hy = imageY + ih - 46;
                Render2D.fillRound(gpu, hx, hy, hw, 30, 8, Ui.alpha(0xff000000, .72f));
                gpu.textMid(hint, hx + 12, hy + 15, 12, Ui.TEXT, GpuContext.MEDIUM);
            }
        }
        gpu.popTransform();
        if (markup) drawNotes(ui.w - PAD - SIDE, TOP, SIDE, ui.h - TOP - PAD);
        gpu.popOpacity();
    }

    private void drawHeader(float width) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float cy = TOP / 2;
        String title = markup ? "Mark up " + current.name() : current.name();
        String detail = (current.w() > 0 ? current.w() + " × " + current.h() + "   " : "") + Attachments.size(current.size());
        float right = width - PAD - 28;
        ui.iconButton("viewer.close", "x", right, cy - 14, 28, 16, markup ? "Cancel\tEsc" : "Close\tEsc", markup ? this::cancelMarkup : this::close);
        if (!markup) {
            float bw = 96;
            right -= bw + 10;
            ui.button("viewer.markup", "Mark up", right, cy - 15, bw, 30, false, true, this::startMarkup);
            ui.tooltip("viewer.markup", "Box what should change and send notes to the chat");
            right -= 74 + 8;
            ui.button("viewer.open", "Open", right, cy - 15, 74, 30, false, true, () -> app.openExternally(app.attachments.path(current)));
        }
        String shown = gpu.ellipsize(title, Math.max(60, right - PAD - 20 - gpu.textWidth(detail, 11.5f, GpuContext.REGULAR)), 13, GpuContext.MEDIUM);
        gpu.textMid(shown, PAD, cy, 13, Ui.TEXT, GpuContext.MEDIUM);
        gpu.textMid(detail, PAD + gpu.textWidth(shown, 13, GpuContext.MEDIUM) + 12, cy, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
    }

    /** A box on the picture in the feedback colour with its numbered square tag, as {@link Feedback#render} draws it. */
    private void drawBox(float[] box, int number, boolean live) {
        GpuContext gpu = app.gpu;
        float x = imageX + Math.min(box[0], box[0] + box[2]) * imageScale, y = imageY + Math.min(box[1], box[1] + box[3]) * imageScale;
        float w = Math.abs(box[2]) * imageScale, h = Math.abs(box[3]) * imageScale;
        if (w < 1 || h < 1) return;
        Render2D.strokeRound(gpu, x, y, w, h, 2, 2, Ui.alpha(0xff000000, .35f));
        Render2D.strokeRound(gpu, x + .5f, y + .5f, w - 1, h - 1, 2, 1.75f, live ? Ui.alpha(Feedback.COLOUR, .8f) : Feedback.COLOUR);
        tag(number, x, y - TAG >= imageY ? y - TAG : y);
    }

    private void tag(int number, float x, float y) {
        GpuContext gpu = app.gpu;
        Palette.raw(true); // the feedback colour is the same in every theme, like the picture it ends up on
        Render2D.fillRound(gpu, x, y, TAG, TAG, 3, Feedback.COLOUR);
        String label = String.valueOf(number);
        gpu.textMid(label, x + (TAG - gpu.textWidth(label, 11.5f, GpuContext.SEMIBOLD)) / 2, y + TAG / 2, 11.5f, 0xffffffff, GpuContext.SEMIBOLD);
        Palette.raw(false);
    }

    private void drawNotes(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        ui.region("viewer.notes", x, y, w, h, Ui.CURSOR_ARROW, null);
        Render2D.fillRound(gpu, x, y, w, h, 10, 0xff141414);
        float pad = 14, footer = 14 + 72 + 12 + 32 + 14;
        gpu.textMid("Notes", x + pad, y + 22, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);
        String count = marks.isEmpty() ? "none yet" : marks.size() + (marks.size() == 1 ? " box" : " boxes");
        gpu.textMid(count, x + w - pad - gpu.textWidth(count, 11.5f, GpuContext.REGULAR), y + 22, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);

        float listY = y + 44, listH = h - 44 - footer;
        float maxScroll = Math.max(0, marks.size() * NOTE_ROW - listH);
        notesTarget = Ui.clamp(notesTarget, 0, maxScroll);
        notesScroll = ui.ease("viewer.notes.scroll", notesTarget, 18);
        if (marks.isEmpty()) {
            float ly = listY + 6;
            for (String line : gpu.wrap("Drag across the picture to add a box, then say what should change there. Each box gets a number the agent sees on the picture and in your notes.", w - pad * 2, 12, GpuContext.REGULAR)) {
                gpu.textMid(line, x + pad, ly + 8, 12, Ui.TEXT_3, GpuContext.REGULAR);
                ly += 18;
            }
        }
        gpu.clip(x, listY, w, listH);
        int remove = -1;
        for (int i = 0; i < marks.size(); i++) {
            float ry = listY + i * NOTE_ROW - notesScroll;
            if (ry + NOTE_ROW < listY || ry > listY + listH) continue;
            tag(i + 1, x + pad, ry + 8);
            ui.textField("viewer.note." + i, marks.get(i).note(), x + pad + TAG + 10, ry, w - pad * 2 - TAG - 10 - 32, NOTE_ROW - 12, "What should change here?", 12.5f, 10, 7, true);
            int index = i;
            ui.iconButton("viewer.remove." + i, "trash-2", x + w - pad - 26, ry + 5, 26, 14, "Remove box " + (i + 1), () -> removeMark(index));
        }
        gpu.unclip();

        float fy = y + h - footer + 14;
        ui.textField("viewer.message", message, x + pad, fy, w - pad * 2, 72, "Message with the feedback (optional)", 12.5f, 10, 8, true);
        fy += 72 + 12;
        boolean enabled = !marks.isEmpty() && !sending;
        float sendW = 128;
        ui.button("viewer.send", sending ? "Sending…" : "Send feedback", x + w - pad - sendW, fy, sendW, 32, true, enabled, this::sendFeedback);
        if (enabled) ui.tooltip("viewer.send", "Send feedback\tCtrl Enter");
        ui.button("viewer.cancel", "Cancel", x + w - pad - sendW - 8 - 80, fy, 80, 32, false, true, this::cancelMarkup);
        String to = app.chat == null || chatKey == null ? "" : "To " + app.chat.title(chatKey);
        gpu.textMid(gpu.ellipsize(to, w - pad * 2 - sendW - 96, 11.5f, GpuContext.REGULAR), x + pad, fy + 16, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
    }

    private void removeMark(int index) {
        if (index < 0 || index >= marks.size()) return;
        marks.remove(index);
        app.ui.focus(null);
    }

    private void cancelMarkup() {
        markup = false;
        marks.clear();
        drawing = null;
        app.ui.focus(null);
    }

    // ── Input ─────────────────────────────────────────────────────────────

    private float[] toImage(float mx, float my) {
        AttachmentImages.Image texture = app.images.cachedFull(current);
        float px = Ui.clamp((mx - imageX) / imageScale, 0, imageWidth(texture)), py = Ui.clamp((my - imageY) / imageScale, 0, imageHeight(texture));
        return new float[]{px, py};
    }

    private void beginMark() {
        if (!markup || marks.size() >= Feedback.MAX_MARKS) return;
        float[] p = toImage(app.ui.mx, app.ui.my);
        drawing = new float[]{p[0], p[1], 0, 0};
        app.ui.focus(null);
    }

    /** Mouse moved with the button held on the picture. */
    void drag() {
        if (drawing == null) return;
        float[] p = toImage(app.ui.mx, app.ui.my);
        drawing[2] = p[0] - drawing[0];
        drawing[3] = p[1] - drawing[1];
    }

    /** Mouse released: a box big enough on screen becomes a mark and its note field takes focus. */
    void release() {
        if (drawing == null) return;
        float[] box = drawing;
        drawing = null;
        if (Math.abs(box[2]) * imageScale < 6 || Math.abs(box[3]) * imageScale < 6) return;
        float x = Math.min(box[0], box[0] + box[2]), y = Math.min(box[1], box[1] + box[3]);
        marks.add(new Draft(new float[]{x, y, Math.abs(box[2]), Math.abs(box[3])}, new TextInput("", Feedback.MAX_NOTE, true)));
        int index = marks.size() - 1;
        notesTarget = Math.max(0, marks.size() * NOTE_ROW - 200);
        app.ui.bind("viewer.note." + index, marks.get(index).note());
        app.ui.focus("viewer.note." + index);
    }

    void scroll(double dy) { notesTarget -= (float) dy * NOTE_ROW; }

    /** Every key while the viewer is open: Escape backs out, Tab moves between notes, Ctrl Enter sends. */
    void key(int key, int mods) {
        Ui ui = app.ui;
        boolean ctrl = (mods & GLFW_MOD_CONTROL) != 0, shift = (mods & GLFW_MOD_SHIFT) != 0;
        if (key == GLFW_KEY_ESCAPE) {
            if (ui.focus != null && ui.focus.startsWith("viewer.")) ui.focus(null);
            else if (markup) cancelMarkup();
            else close();
            return;
        }
        if (!markup) return;
        if (ctrl && (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER)) { sendFeedback(); return; }
        if (key == GLFW_KEY_TAB) {
            List<String> fields = new ArrayList<>();
            for (int i = 0; i < marks.size(); i++) fields.add("viewer.note." + i);
            fields.add("viewer.message");
            int at = fields.indexOf(ui.focus);
            ui.focus(fields.get(at < 0 ? 0 : Math.floorMod(at + (shift ? -1 : 1), fields.size())));
            return;
        }
        if (ui.focus != null && ui.focus.startsWith("viewer.")) ui.key(key, mods);
    }

    // ── Sending ───────────────────────────────────────────────────────────

    void sendFeedback() {
        if (current == null || marks.isEmpty() || sending) return;
        if (app.execution == null || app.execution.busy()) {
            app.overlays.toast("A run is in progress. Stop it or wait for it to finish.", Overlays.INFO);
            return;
        }
        List<Feedback.Mark> list = new ArrayList<>();
        for (Draft d : marks) {
            float[] b = d.box();
            list.add(new Feedback.Mark(Math.round(b[0]), Math.round(b[1]), Math.max(1, Math.round(b[2])), Math.max(1, Math.round(b[3])), d.note().value()));
        }
        Attachments.Attachment source = current;
        String key = chatKey, text = message.value();
        sending = true;
        Runnable work = () -> {
            try {
                Feedback.Marked marked = Feedback.markUp(app.attachments, source, list);
                app.post(() -> {
                    sending = false;
                    if (app.execution != null && app.execution.busy()) {
                        app.overlays.toast("A run started meanwhile. Send the feedback when it finishes.", Overlays.WARN);
                        return;
                    }
                    app.sendChat(key, Feedback.text(text, source.name(), marked.marks()), List.of(marked.image()));
                    if (current == source) close();
                    app.chat.open(key);
                    app.overlays.toast("Feedback sent to " + app.chat.title(key), Overlays.OK);
                });
            } catch (Exception e) {
                app.post(() -> {
                    sending = false;
                    app.overlays.toast("Couldn't send the feedback: " + e.getMessage(), Overlays.ERROR);
                });
            }
        };
        if (app.images.synchronous) {
            work.run();
            Runnable task;
            while ((task = app.pending.poll()) != null) task.run();
        } else {
            Thread.ofVirtual().name("pointbridge-feedback").start(work);
        }
    }

    /** The picture being viewed (smoke checks). */
    Attachments.Attachment current() { return current; }

    Path currentPath() { return current == null ? null : app.attachments.path(current); }
}
