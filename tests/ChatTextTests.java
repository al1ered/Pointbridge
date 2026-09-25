import java.util.ArrayList;
import java.util.List;

/**
 * Selecting the chat's text: where a point lands in a run, what a double and a triple click take, how a
 * selection reads once it crosses runs and messages, and what comes out on the clipboard — message text,
 * a bullet list, a folded code block and a step's command output together.
 */
public class ChatTextTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    /** A stand-in for the renderer: every character is 6 units wide at size 12, and scales with the size. */
    static final ChatText.Measure FIXED = (text, size, face) -> text == null ? 0 : text.length() * size / 2;

    static final float LINE = 19;

    /** Lays out {@code texts} as one item's runs, one under the other, and returns the model holding them. */
    static ChatText lay(int item, float top, String... texts) {
        ChatText sel = new ChatText(FIXED);
        sel.frame();
        sel.item(item);
        for (int i = 0; i < texts.length; i++) sel.record(ChatText.key(2, 0, i, 1), texts[i], 100, top + i * LINE, LINE, 12, 0, texts[i].endsWith("|"));
        sel.frame(); // what was recorded becomes what points are tested against
        return sel;
    }

    public static void main(String[] args) {
        points();
        words();
        paragraphs();
        clicks();
        acrossMessages();
        copied();
        System.out.println("PASS: chat hit-testing, word and paragraph selection, cross-message ranges and copied text");
    }

    /** A point turns into a character: inside a run, past both ends, and above and below everything. */
    static void points() {
        ChatText sel = lay(3, 50, "Hello there|", "second line|");
        check(sel.spotAt(100, 55).equals(new ChatText.Spot(3, ChatText.key(2, 0, 0, 1), 0)), "the left edge is character 0");
        // Six units a character: the middle of "Hello" is 5 characters in.
        check(sel.spotAt(130, 55).ch() == 5, "30 units in is character 5, not " + sel.spotAt(130, 55).ch());
        check(sel.spotAt(128, 55).ch() == 5, "a point nearer the boundary after snaps to it");
        check(sel.spotAt(600, 55).ch() == "Hello there|".length(), "past the right edge is the end of the run");
        check(sel.spotAt(20, 55).ch() == 0, "left of the run is its start");
        ChatText.Spot below = sel.spotAt(300, 500);
        check(below.run() == ChatText.key(2, 0, 1, 1) && below.ch() == "second line|".length(), "below everything is the end of the last run");
        ChatText.Spot above = sel.spotAt(300, 0);
        check(above.run() == ChatText.key(2, 0, 0, 1) && above.ch() == 0, "above everything is the start of the first run");
        // The second line is 19 units under the first.
        check(sel.spotAt(112, 50 + LINE + 5).run() == ChatText.key(2, 0, 1, 1), "a point on the second line lands on it");
    }

    /** A double click takes the word under it, and stops at the punctuation around it. */
    static void words() {
        ChatText sel = lay(1, 0, "Edited src/ChatPanel.java. Done|");
        sel.press(100 + 6 * 3, 9, false, 1.0);
        sel.press(100 + 6 * 3, 9, false, 1.1); // the same spot again, inside the double-click window
        check(sel.has(), "a double click selects");
        check(sel.start().ch() == 0 && sel.end().ch() == 6, "\"Edited\" is taken whole: " + sel.start().ch() + ".." + sel.end().ch());
        sel.clear();
        sel.press(100 + 6 * 10, 9, false, 2.0);
        sel.press(100 + 6 * 10, 9, false, 2.1);
        check(sel.start().ch() == 7 && sel.end().ch() == 25, "a path is one word, without the full stop after it: "
                + "Edited src/ChatPanel.java. Done|".substring(sel.start().ch(), sel.end().ch()));
    }

    /** A triple click takes the whole paragraph — the wrapped runs between two line breaks. */
    static void paragraphs() {
        // Three wrapped runs, then one that ends the line, then a paragraph of its own.
        ChatText sel = lay(1, 0, "one two", "three four", "five six|", "a second paragraph|");
        sel.press(120, 9 + LINE, false, 1.0);
        sel.press(120, 9 + LINE, false, 1.1);
        sel.press(120, 9 + LINE, false, 1.2);
        check(sel.start().run() == ChatText.key(2, 0, 0, 1) && sel.start().ch() == 0, "the paragraph starts at the first wrapped run");
        check(sel.end().run() == ChatText.key(2, 0, 2, 1) && sel.end().ch() == "five six|".length(), "and ends where the line does");
        sel.clear();
        sel.press(120, 9 + LINE * 3, false, 2.0);
        sel.press(120, 9 + LINE * 3, false, 2.1);
        sel.press(120, 9 + LINE * 3, false, 2.2);
        check(sel.start().run() == ChatText.key(2, 0, 3, 1), "the next paragraph is its own");
    }

    /** A plain click clears, a drag keeps, and Shift extends what is there. */
    static void clicks() {
        ChatText sel = lay(1, 0, "Hello there|");
        sel.press(100, 9, false, 1.0);
        sel.drag(100 + 6 * 5, 9);
        check(sel.has(), "a drag selects");
        check(sel.release(), "a drag swallows the click under it");
        check(sel.has(), "and the selection stays after letting go");
        sel.press(100 + 6 * 11, 9, true, 2.0); // Shift-click extends
        check(sel.end().ch() == 11, "Shift extends to the click: " + sel.end().ch());
        sel.release();
        sel.press(100 + 6 * 2, 9, false, 3.0);
        check(!sel.release(), "a plain click doesn't swallow the click under it");
        check(!sel.has(), "and clears the selection");
    }

    /** A selection that runs from one message into the next keeps both ends and everything between. */
    static void acrossMessages() {
        ChatText sel = new ChatText(FIXED);
        sel.frame();
        sel.item(4);
        sel.record(ChatText.key(2, 0, 0, 1), "first message|", 100, 0, LINE, 12, 0, true);
        sel.item(5);
        sel.record(ChatText.key(2, 0, 0, 1), "second message|", 100, LINE, LINE, 12, 0, true);
        sel.frame();
        sel.press(100 + 6 * 6, 9, false, 1.0);
        sel.drag(100 + 6 * 6, 9 + LINE);
        check(sel.start().item() == 4 && sel.end().item() == 5, "the selection spans two messages");
        List<ChatText.Frag> frags = List.of(
                new ChatText.Frag(4, ChatText.key(2, 0, 0, 1), "first message", true),
                new ChatText.Frag(5, ChatText.key(2, 0, 0, 1), "second message", true));
        check(ChatText.join(frags, sel.start(), sel.end()).equals("message\n\nsecond"),
                "both ends are cut and the messages stay a blank line apart: " + ChatText.join(frags, sel.start(), sel.end()));
    }

    /** What lands on the clipboard: wrapped lines joined, hard breaks kept, bullets and step output together. */
    static void copied() {
        List<ChatText.Frag> f = new ArrayList<>();
        // A message: a heading, a wrapped paragraph, a blank line, a bullet, and a line of code.
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 0, 1), "What changed", true));
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 1, 1), "The selection model now records", false));
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 2, 1), "every run it draws.", true));
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 3, 1), "", true));
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 4, 0), "–", false));
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 4, 1), "one bullet", true));
        f.add(new ChatText.Frag(2, ChatText.key(2, 0, 5, 1), "gpu.textWidth(text)", true));
        // The next message's turn: a command and two lines of its output.
        f.add(new ChatText.Frag(3, ChatText.key(1, 0, 0, 0), "./run.sh --gpu-smoke", true));
        f.add(new ChatText.Frag(3, ChatText.key(1, 0, 0, 1), "wrote out/gpu-smoke.png", true));
        f.add(new ChatText.Frag(3, ChatText.key(1, 0, 0, 2), "GPU smoke PASS", true));
        f.add(new ChatText.Frag(3, ChatText.key(2, 0, 0, 1), "Smoke is green.", true));

        String all = ChatText.join(f, new ChatText.Spot(2, 0, 0), new ChatText.Spot(3, Long.MAX_VALUE, 99));
        check(all.equals("What changed\nThe selection model now records every run it draws.\n\n– one bullet\ngpu.textWidth(text)"
                + "\n\n./run.sh --gpu-smoke\nwrote out/gpu-smoke.png\nGPU smoke PASS\n\nSmoke is green."), "the whole range reads as it looks:\n" + all);

        // Half a message into the middle of a step's output.
        String part = ChatText.join(f, new ChatText.Spot(2, ChatText.key(2, 0, 1, 1), 4), new ChatText.Spot(3, ChatText.key(1, 0, 0, 1), 5));
        check(part.equals("selection model now records every run it draws.\n\n– one bullet\ngpu.textWidth(text)\n\n./run.sh --gpu-smoke\nwrote"),
                "a part range starts and ends mid-line:\n" + part);

        // A range inside one step's output only.
        String output = ChatText.join(f, new ChatText.Spot(3, ChatText.key(1, 0, 0, 1), 0), new ChatText.Spot(3, ChatText.key(1, 0, 0, 2), 14));
        check(output.equals("wrote out/gpu-smoke.png\nGPU smoke PASS"), "output alone comes out clean: " + output);
    }
}
