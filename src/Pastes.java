import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Long pastes folded into a short placeholder in a chat's composer, the way a terminal does it: the draft shows
 * {@code [#1 pasted 412 lines]} and the message that goes out carries the text itself, in that place, exactly as it was
 * pasted. Pure logic, so it is unit-testable without a window; one of these per chat thread, and a chunk lives only as
 * long as the draft that mentions it.
 */
final class Pastes {
    /** A paste is folded once it is this many lines, or this many characters, whichever comes first. */
    static final int FOLD_LINES = 6, FOLD_CHARS = 600;
    /** Beyond this the text goes as a file beside the message instead of inside it. */
    static final int FILE_CHARS = 400_000;
    /** A paste bigger than this can't be unfolded back into the field: wrapping it every frame would crawl. */
    static final int UNFOLD_CHARS = 20_000;
    /** What a chunk's hover card shows. */
    static final int PREVIEW_LINES = 8, PREVIEW_COLUMNS = 160;

    /** A placeholder: never spans a line, so line starts and ends can't land inside one. */
    private static final Pattern TOKEN = Pattern.compile("\\[#(\\d+) pasted [^\\[\\]\\n]{1,80}]");

    /** Stores a paste too large to travel inside a message; returns the stored file, or null when it can't be stored. */
    interface Filer {
        Attachments.Attachment store(String text, String name);
    }

    /** One folded paste. {@code file} is set when the text went beside the message rather than in it. */
    record Chunk(int id, String text, int lines, Attachments.Attachment file) {
        boolean attached() { return file != null; }

        int chars() { return text.length(); }
    }

    private final Map<Integer, Chunk> chunks = new LinkedHashMap<>();
    /** Ids never come back: a token typed by hand, or left over from a folded paste, can't pick up another's text. */
    private int next = 1;
    Filer filer;

    /** Whether a pasted string is long enough to fold. */
    static boolean folds(String text) {
        return text != null && (text.length() >= FOLD_CHARS || lines(text) >= FOLD_LINES);
    }

    static int lines(String text) {
        if (text == null || text.isEmpty()) return 0;
        // A trailing newline ends the last line rather than starting another: 412 copied lines read as 412.
        int count = 1, end = text.length() - (text.charAt(text.length() - 1) == '\n' ? 1 : 0);
        for (int i = 0; i < end; i++) if (text.charAt(i) == '\n') count++;
        return count;
    }

    /**
     * The clipboard on its way into a composer: a short paste goes in as it is, a long one is kept here and only its
     * placeholder goes in. Line endings are normalised, and nothing else is: tabs and spacing survive to the agent.
     */
    String take(String clipboard) {
        if (clipboard == null || clipboard.isEmpty()) return "";
        String text = clipboard.replace("\r\n", "\n").replace('\r', '\n');
        if (!folds(text)) return text;
        Attachments.Attachment file = text.length() > FILE_CHARS && filer != null ? filer.store(text, "paste-" + next + ".txt") : null;
        return fold(text, file);
    }

    /** Folds {@code text} and returns the placeholder to put in the draft. */
    String fold(String text, Attachments.Attachment file) {
        Chunk chunk = new Chunk(next++, text, lines(text), file);
        chunks.put(chunk.id(), chunk);
        return token(chunk);
    }

    String fold(String text) { return fold(text, null); }

    static String token(Chunk chunk) { return "[#" + chunk.id() + " pasted " + label(chunk) + "]"; }

    /** "412 lines", "1,820 characters", or "5,120 lines as paste-3.txt" for one that went as a file. */
    static String label(Chunk chunk) {
        String size = chunk.lines() > 1 ? count(chunk.lines()) + " lines"
                : count(chunk.chars()) + (chunk.chars() == 1 ? " character" : " characters");
        return chunk.attached() ? size + " as " + chunk.file().name() : size;
    }

    private static String count(int n) { return String.format("%,d", n); }

    Chunk chunk(int id) { return chunks.get(id); }

    boolean isEmpty() { return chunks.isEmpty(); }

    /** The chunks the draft still mentions, in the order they appear in it. */
    List<Chunk> in(String draft) {
        List<Chunk> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(draft == null ? "" : draft);
        while (m.find()) {
            Chunk chunk = chunks.get(Integer.parseInt(m.group(1)));
            if (chunk != null && !out.contains(chunk)) out.add(chunk);
        }
        return out;
    }

    /** Where the placeholders sit in {@code draft}: the field treats each as one character. */
    List<int[]> spans(String draft) {
        List<int[]> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(draft == null ? "" : draft);
        while (m.find()) if (chunks.containsKey(Integer.parseInt(m.group(1)))) out.add(new int[]{m.start(), m.end()});
        return out;
    }

    /** Where one chunk's placeholder sits in {@code draft}, or null when the draft no longer has it. */
    int[] span(String draft, int id) {
        Matcher m = TOKEN.matcher(draft == null ? "" : draft);
        while (m.find()) if (Integer.parseInt(m.group(1)) == id) return new int[]{m.start(), m.end()};
        return null;
    }

    /** The draft with every placeholder replaced by its text: what the message actually says. */
    String expand(String draft) {
        if (draft == null || draft.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        Matcher m = TOKEN.matcher(draft);
        int at = 0;
        while (m.find()) {
            Chunk chunk = chunks.get(Integer.parseInt(m.group(1)));
            if (chunk == null) continue;
            out.append(draft, at, m.start());
            // A paste that went as a file is named, not repeated: the agent opens the file.
            out.append(chunk.attached() ? "(pasted " + label(chunk) + ")" : chunk.text());
            at = m.end();
        }
        return out.append(draft, at, draft.length()).toString();
    }

    /**
     * The files of the pastes the draft still mentions, to go with the message. Nothing is kept anywhere else, so a chip
     * the user deleted takes its file with it.
     */
    List<Attachments.Attachment> files(String draft) {
        List<Attachments.Attachment> out = new ArrayList<>();
        for (Chunk c : in(draft)) if (c.attached()) out.add(c.file());
        return out;
    }

    /** Forgets everything (the message went out). Ids carry on where they left off. */
    void clear() { chunks.clear(); }

    /** Takes over another thread's folded pastes, when its draft moves to this thread (a bubble folding to one member). */
    void adopt(Pastes other) {
        if (other == null || other == this) return;
        chunks.putAll(other.chunks);
        next = Math.max(next, other.next);
    }

    /** First lines of a chunk for its hover card, cut so the card stays small. */
    static List<String> preview(Chunk chunk) {
        List<String> out = new ArrayList<>();
        String[] rows = chunk.text().split("\n", PREVIEW_LINES + 1);
        for (int i = 0; i < Math.min(rows.length, PREVIEW_LINES); i++) {
            String row = rows[i].replace("\t", "    ");
            out.add(row.length() > PREVIEW_COLUMNS ? row.substring(0, PREVIEW_COLUMNS - 1) + "…" : row);
        }
        return out;
    }

    /** "412 lines · 18.0 kB", the line under a chunk's name on its hover card. */
    static String meta(Chunk chunk) {
        return count(chunk.lines()) + (chunk.lines() == 1 ? " line · " : " lines · ") + count(chunk.chars()) + " characters";
    }
}
