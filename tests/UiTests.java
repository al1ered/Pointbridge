public class UiTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) {
        // Text editing: insertion, selection replacement, word deletion and limits.
        var in = new TextInput("hello world", 20, false);
        check(in.caret == 11 && !in.hasSelection(), "caret starts at end");
        in.backspace(true);
        check(in.value().equals("hello "), "ctrl+backspace deletes a word: " + in.value());
        in.selectAll();
        in.insert("pointbridge");
        check(in.value().equals("pointbridge") && in.caret == 11, "typing replaces the selection");
        in.left(false, false);
        in.left(true, true);
        check(in.selected().equals("pointbridg"), "shift+ctrl+left selects a word: " + in.selected());
        in.insert("x\ny");
        check(in.value().equals("x ye"), "single-line fields flatten newlines: " + in.value());
        in.set("");
        in.insert("0123456789012345678901234");
        check(in.length() == 20, "limit enforced");

        // Multiline navigation keeps the column where possible.
        var ml = new TextInput("abcd\nef\nghij", 100, true);
        ml.place(3, false);
        ml.vertical(1, false);
        check(ml.caret == 7, "down clamps to shorter line: " + ml.caret);
        ml.vertical(1, false);
        check(ml.caret == 10, "down keeps column 2: " + ml.caret);
        ml.home(false);
        check(ml.caret == 8, "home goes to line start: " + ml.caret);
        ml.end(true);
        check(ml.selected().equals("ghij"), "shift+end selects to line end");
        ml.vertical(-1, false);
        check(ml.caret == 7, "up from end of line clamps: " + ml.caret);

        // Surrogate pairs are one caret step.
        var emoji = new TextInput("a😀b", 10, false);
        emoji.left(false, false);
        emoji.backspace(false);
        check(emoji.value().equals("ab"), "backspace removes a whole emoji: " + emoji.value());

        // Scaling: logical-coordinate platforms ignore the content scale, pixel platforms use it.
        check(Ui.windowScale(true, 1.7f, 1) == 1, "Wayland fractional scale stays 1 window unit per UI unit");
        check(Ui.windowScale(true, 2f, 1.25f) == 1.25f, "user zoom applies on Wayland");
        check(Ui.windowScale(false, 2f, 1) == 2, "X11 HiDPI uses the content scale");
        check(Ui.windowScale(false, .5f, 1) == 1, "content scale never shrinks below 1");
        check(Ui.windowScale(false, 3f, 2f) == 4, "scale is clamped");

        check(Palette.map(0x80161616) == 0x80161616, "Pointbridge Dark leaves colours alone");
        Palette.apply(Palette.byId("dracula"));
        check(Palette.map(0xff161616) == 0xff282a36, "canvas grey becomes the theme's editor background");
        check(Palette.map(0x40ededed) == 0x40f8f8f2, "text grey becomes the theme's foreground, alpha kept");
        check(Palette.map(0xff000000) == 0xff191a21 && Palette.map(0xff0e0e0e) == 0xff21222c, "window and panel greys");
        check(Palette.map(0xffc0a3dc) == 0xffff79c6, "syntax keyword colour");
        check(Palette.map(0xff4ade80) == 0xff50fa7b, "status green");
        check(Palette.map(0xffd97757) == 0xffd97757, "unrelated colours pass through");
        Palette.raw(true);
        check(Palette.map(0xff161616) == 0xff161616, "raw colours are drawn as given");
        Palette.raw(false);
        Palette.apply(Palette.byId("light-plus"));
        check((Palette.map(0xff6f6f6f) & 0xff) > (Palette.map(0xffa1a1a1) & 0xff), "light themes invert the text ramp");
        check(Palette.byId("no-such-theme") == Palette.THEMES.getFirst(), "unknown ids fall back to Pointbridge Dark");
        Palette.apply(Palette.THEMES.getFirst());

        // A 10×10 logo drawn inside 6 px of padding on each side.
        var square = new java.awt.image.BufferedImage(22, 22, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 3; y < 7; y++) for (int x = 3; x < 7; x++) square.setRGB(6 + x, 6 + y, 0xffffffff);
        var ring = Icons.outlineImage(square, 6, 2, 1.5f);
        check(ring.getWidth() == 22 && ring.getHeight() == 22, "the ring keeps the padded canvas size");
        check((ring.getRGB(6 + 5, 6 + 5) >>> 24) == 0, "the outline leaves the logo itself clear");
        check((ring.getRGB(6 + 7, 6 + 5) >>> 24) < 40, "and the gap next to it");
        check((ring.getRGB(6 + 9, 6 + 5) >>> 24) > 200, "ring sits gap + width/2 outside the silhouette");
        check((ring.getRGB(6 + 12, 6 + 5) >>> 24) == 0, "nothing past the ring");
        check((ring.getRGB(6 + 9, 6 + 9) >>> 24) < (ring.getRGB(6 + 9, 6 + 5) >>> 24), "corners follow the shape's distance, not a box");

        System.out.println("PASS: text editing, selection, multiline navigation, surrogates, display scaling, themes and logo outlines");
    }
}
