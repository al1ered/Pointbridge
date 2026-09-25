import java.util.List;

/**
 * The composer's paste wrapper: when a paste folds into a chip, how the chip behaves as one character under the caret,
 * backspace, delete, selection and undo, and what the message actually says when it goes out.
 */
public class PasteTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static void eq(String got, String want, String what) {
        if (!want.equals(got)) throw new AssertionError(what + ": wanted [" + want + "] but got [" + got + "]");
    }

    /** A thread with its draft and its paste registry wired the way the chat panel gets them. */
    static Conversations.Thread thread() { return new Conversations().thread("agent:t"); }

    /** {@code lines} lines of code with a tab in each, the kind of thing that gets pasted. */
    static String code(int lines) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < lines; i++) b.append("\tint x").append(i).append(" = ").append(i).append(";\n");
        return b.toString();
    }

    public static void main(String[] args) {
        thresholds();
        chipInTheDraft();
        oneCharacter();
        selection();
        undo();
        severalChips();
        shownAndRemoved();
        exactOnSend();
        hugePasteGoesAsAFile();
        limits();
        System.out.println("PASS: paste folding, atomic chips, undo, several pastes, expansion and the raised limits");
    }

    /** Short pastes go straight in; long ones fold, by lines or by characters, whichever comes first. */
    static void thresholds() {
        check(!Pastes.folds("one line"), "a short line doesn't fold");
        check(!Pastes.folds("a\nb\nc\nd\ne"), "five lines don't fold");
        check(Pastes.folds("a\nb\nc\nd\ne\nf"), "six lines fold");
        check(Pastes.folds("x".repeat(Pastes.FOLD_CHARS)), "600 characters fold");
        check(!Pastes.folds("x".repeat(Pastes.FOLD_CHARS - 1)), "599 characters on one line don't");

        Conversations.Thread t = thread();
        t.draft.paste("still short");
        eq(t.draft.value(), "still short", "a short paste is just text");
        check(t.pastes.isEmpty(), "nothing was folded");
    }

    /** A long paste leaves a placeholder, and typing carries on before and after it. */
    static void chipInTheDraft() {
        Conversations.Thread t = thread();
        t.draft.set("look at ");
        t.draft.paste(code(412));
        eq(t.draft.value(), "look at [#1 pasted 412 lines]", "the chip says how many lines");
        t.draft.insert(" and fix it");
        eq(t.draft.value(), "look at [#1 pasted 412 lines] and fix it", "typing carries on after the chip");
        check(t.draft.atoms().size() == 1, "the field sees one placeholder");

        // One very long line is counted in characters instead.
        Conversations.Thread c = thread();
        c.draft.paste("x".repeat(1820));
        eq(c.draft.value(), "[#1 pasted 1,820 characters]", "a single long line is counted in characters");
    }

    /** The caret never lands inside a chip, and backspace or delete takes the whole thing. */
    static void oneCharacter() {
        Conversations.Thread t = thread();
        t.draft.set("a ");
        t.draft.paste(code(20));
        t.draft.insert(" b");
        String value = t.draft.value();
        int start = value.indexOf('['), end = value.indexOf(']') + 1;

        // Clicking in the middle goes to the nearer end.
        t.draft.place(start + 2, false);
        check(t.draft.caret == start, "a click near the left edge goes to the start");
        t.draft.place(end - 2, false);
        check(t.draft.caret == end, "a click near the right edge goes to the end");

        // Arrows step over it.
        t.draft.place(end, false);
        t.draft.left(false, false);
        check(t.draft.caret == start, "left steps over the whole chip");
        t.draft.right(false, false);
        check(t.draft.caret == end, "right steps back over it");

        // Backspace from its right edge removes all of it, and nothing else.
        t.draft.place(end, false);
        t.draft.backspace(false);
        eq(t.draft.value(), "a  b", "backspace takes the whole chip");

        // Delete from its left edge does the same.
        Conversations.Thread d = thread();
        d.draft.set("a ");
        d.draft.paste(code(20));
        d.draft.insert(" b");
        d.draft.place(d.draft.value().indexOf('['), false);
        d.draft.delete(false);
        eq(d.draft.value(), "a  b", "delete takes the whole chip");

        // Ctrl-Backspace doesn't eat into the middle of one either.
        Conversations.Thread w = thread();
        w.draft.paste(code(20));
        w.draft.place(w.draft.length(), false);
        w.draft.backspace(true);
        eq(w.draft.value(), "", "word-backspace takes the whole chip, not its last word");
    }

    /** Selecting across a chip covers all of it, and typing over that selection takes it whole. */
    static void selection() {
        Conversations.Thread t = thread();
        t.draft.set("before ");
        t.draft.paste(code(20));
        t.draft.insert(" after");
        String value = t.draft.value();
        int start = value.indexOf('['), end = value.indexOf(']') + 1;

        t.draft.place(start - 2, false);
        t.draft.place(start + 3, true); // dragged only a little way into the chip
        check(t.draft.selectionEnd() == end, "dragging into a chip covers all of it");
        check(t.draft.selectionStart() == start - 2, "the other end of the drag stays put");

        t.draft.insert("X");
        eq(t.draft.value(), "beforX after", "typing over a part-selected chip replaces the whole chip");
    }

    /** Undo comes back a step at a time: a paste is one step, and so is losing a chip. */
    static void undo() {
        Conversations.Thread t = thread();
        t.draft.set("see ");
        t.draft.paste(code(412));
        String withChip = t.draft.value();

        t.draft.undo();
        eq(t.draft.value(), "see ", "one undo takes the whole paste back out");
        t.draft.redo();
        eq(t.draft.value(), withChip, "redo puts it back");

        t.draft.place(t.draft.length(), false);
        t.draft.backspace(false);
        eq(t.draft.value(), "see ", "backspace took the chip");
        t.draft.undo();
        eq(t.draft.value(), withChip, "one undo restores the whole chip");
        check(t.pastes.expand(t.draft.value()).endsWith(code(412)), "and it still holds its text");

        // A run of typing collapses into one step, so undo isn't character by character.
        Conversations.Thread typed = thread();
        for (char c : "hello".toCharArray()) typed.draft.insert(String.valueOf(c));
        typed.draft.undo();
        eq(typed.draft.value(), "", "a run of typing undoes in one press");
    }

    /** Several pastes each get their own chip, and each is removed on its own. */
    static void severalChips() {
        Conversations.Thread t = thread();
        t.draft.paste(code(10));
        t.draft.insert(" then ");
        t.draft.paste(code(20));
        eq(t.draft.value(), "[#1 pasted 10 lines] then [#2 pasted 20 lines]", "two chips, numbered in order");
        check(t.draft.atoms().size() == 2, "the field sees both");
        check(t.pastes.in(t.draft.value()).size() == 2, "both are still held");

        t.draft.place(t.draft.length(), false);
        t.draft.backspace(false);
        eq(t.draft.value(), "[#1 pasted 10 lines] then ", "the second chip went on its own");
        eq(t.pastes.expand(t.draft.value()), code(10) + " then ", "the first still expands");
    }

    /** A chip can be opened out into the field, or dropped, from its menu. */
    static void shownAndRemoved() {
        Conversations.Thread t = thread();
        t.draft.set("here: ");
        t.draft.paste(code(10));
        int[] span = t.pastes.span(t.draft.value(), 1);
        check(span != null, "the chip is findable by id");
        t.draft.replace(span[0], span[1], t.pastes.chunk(1).text());
        check(t.draft.value().startsWith("here:     int x0 = 0;"), "showing it puts the text in the field (tabs become spaces there)");
        check(t.draft.atoms().isEmpty(), "and there is no chip left");
        t.draft.undo();
        eq(t.draft.value(), "here: [#1 pasted 10 lines]", "one undo folds it back up");
        eq(t.pastes.expand(t.draft.value()), "here: " + code(10), "and the folded chip still carries its text");

        Conversations.Thread r = thread();
        r.draft.set("x ");
        r.draft.paste(code(10));
        int[] at = r.pastes.span(r.draft.value(), 1);
        r.draft.replace(at[0], at[1], "");
        eq(r.draft.value(), "x ", "removing a chip leaves the rest of the draft");
        eq(r.pastes.expand(r.draft.value()), "x ", "and its text goes out of the message with it");
        r.draft.undo();
        eq(r.pastes.expand(r.draft.value()), "x " + code(10), "one undo brings the chip and its text back");
    }

    /** What goes out is the text as it was pasted, tabs and all, in the place the chip sat. */
    static void exactOnSend() {
        String pasted = code(50) + "\t\tif (x) {\n\t\t\treturn;\n\t\t}\n";
        Conversations.Thread t = thread();
        t.draft.set("fix this: ");
        t.draft.paste(pasted);
        t.draft.insert("\nthanks");
        eq(t.pastes.expand(t.draft.value()), "fix this: " + pasted + "\nthanks", "the paste goes back in byte for byte");
        check(t.pastes.expand(t.draft.value()).contains("\t\t\treturn;"), "tabs survive — nothing is reformatted");

        // A paste that is the whole message keeps its own first tab and last newline: the draft is stripped, not the text.
        Conversations.Thread alone = thread();
        alone.draft.paste(pasted);
        eq(alone.pastes.expand(alone.draft.value().strip()), pasted, "a message that is nothing but a paste is the paste");

        // Two pastes come back in their own places, in order.
        Conversations.Thread two = thread();
        two.draft.paste(code(10));
        two.draft.insert(" and ");
        two.draft.paste(code(20));
        eq(two.pastes.expand(two.draft.value()), code(10) + " and " + code(20), "both go back where they were");

        // Line endings are the only thing normalised.
        Conversations.Thread crlf = thread();
        crlf.draft.paste("a\r\nb\r\nc\r\nd\r\ne\r\nf\r\n");
        eq(crlf.pastes.expand(crlf.draft.value()), "a\nb\nc\nd\ne\nf\n", "CRLF becomes LF and nothing else changes");
    }

    /** A paste too big to travel inside a message goes as a file, and the chip says so. */
    static void hugePasteGoesAsAFile() {
        Conversations conversations = new Conversations();
        String[] stored = {null, null};
        conversations.filer = (text, name) -> {
            stored[0] = text;
            stored[1] = name;
            return new Attachments.Attachment("abc123", name, "text/plain", "file", text.length(), 0, 0);
        };
        Conversations.Thread t = conversations.thread("agent:t");
        String huge = "y".repeat(Pastes.FILE_CHARS + 1);
        t.draft.set("read this: ");
        t.draft.paste(huge);

        eq(t.draft.value(), "read this: [#1 pasted 400,001 characters as paste-1.txt]", "the chip names the file");
        eq(stored[1], "paste-1.txt", "the file is named after the paste");
        eq(stored[0], huge, "the file holds the paste as it was");
        eq(t.pastes.expand(t.draft.value()), "read this: (pasted 400,001 characters as paste-1.txt)", "the message points at the file instead of repeating it");
        check(t.pastes.files(t.draft.value()).size() == 1, "the file rides along with the message");

        // Take the chip out and the file doesn't go either.
        t.draft.place(t.draft.length(), false);
        t.draft.backspace(false);
        check(t.pastes.files(t.draft.value()).isEmpty(), "a removed chip takes its file with it");
    }

    /** The ceilings a big paste used to hit. */
    static void limits() {
        check(thread().draft.limit() >= 200_000, "the composer holds far more than it used to");
        check(RemoteServer.MESSAGE_CHARS >= 1_000_000, "/v1/chat/send takes a pasted chunk of code");
        check(Pastes.FILE_CHARS <= RemoteServer.MESSAGE_CHARS, "anything sent inline fits through the endpoint");

        // Nothing is quietly cut: a paste is held whole however long it is.
        Conversations.Thread t = thread();
        String big = code(30_000);
        t.draft.paste(big);
        eq(t.pastes.expand(t.draft.value()), big, "a 30,000-line paste comes back whole");

        // Ids don't come back, so a placeholder left behind can't pick up another paste's text.
        Conversations.Thread ids = thread();
        ids.draft.paste(code(10));
        String first = ids.draft.value();
        ids.draft.set("");
        ids.pastes.clear();
        ids.draft.paste(code(20));
        check(!ids.draft.value().equals(first), "the next paste gets a new number");
        List<Pastes.Chunk> held = ids.pastes.in(first);
        check(held.isEmpty(), "and the old placeholder holds nothing");
    }
}
