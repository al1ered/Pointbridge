import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.lwjgl.glfw.GLFW.*;

/**
 * The menu bar and the status bar without a window: the menu model (mnemonics, shortcuts and who handles them), keyboard
 * paths through menus, the editor keys the Code and Edit rows press, the lock, and the status bar's labels, declarations
 * around the caret, breadcrumb cutting and new-file paths.
 */
public class ChromeTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        model();
        shortcuts();
        navigation();
        labels();
        scopes();
        crumbs();
        newFiles();
        editor();
        System.out.println("ChromeTests passed");
        System.exit(0); // the code view's file watcher and git threads don't hold the test open
    }

    static List<MenuBar.Row> allRows() {
        List<MenuBar.Row> rows = new ArrayList<>();
        for (MenuBar.Menu m : MenuBar.MENUS) rows.addAll(m.rows());
        return rows;
    }

    static MenuBar.Row row(String id) {
        return allRows().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(() -> new AssertionError("no row " + id));
    }

    /** Every title and row has a letter, unique among its neighbours; ids are unique; submenus carry no shortcut. */
    static void model() {
        Set<Character> titles = new HashSet<>();
        for (MenuBar.Menu m : MenuBar.MENUS) {
            char t = Overlays.mnemonic(m.title());
            check(t != 0 && titles.add(t), "title mnemonic missing or repeated: " + m.title());
            Set<Character> letters = new HashSet<>();
            for (MenuBar.Row r : m.rows()) {
                if (r.separator()) continue;
                char c = Overlays.mnemonic(r.label());
                check(c != 0, "row without a mnemonic: " + r.label());
                check(letters.add(c), "mnemonic " + c + " repeated in " + m.title() + ": " + r.label());
                check(!r.submenu() || r.shortcut() == null, "a submenu row has a shortcut: " + r.label());
                check((r.shortcut() == null) == (r.via() == MenuBar.Via.NONE), "shortcut and handler disagree: " + r.label());
            }
            check(!m.rows().getFirst().separator() && !m.rows().getLast().separator(), "a menu starts or ends with a separator: " + m.title());
        }
        Set<String> ids = new HashSet<>();
        for (MenuBar.Row r : allRows()) if (!r.separator()) check(ids.add(r.id()), "repeated id " + r.id());
        check(MenuBar.menuForMnemonic('F') == 0 && MenuBar.menuForMnemonic('H') == MenuBar.MENUS.size() - 1 && MenuBar.menuForMnemonic('Q') < 0, "titles by letter");
        check(row("save-template").via() == MenuBar.Via.NONE && row("templates>").submenu(), "the Team menu saves and lists layout templates");
    }

    /** Shortcuts parse; the menu bar's own ones map back to their rows and nobody else's are claimed by it. */
    static void shortcuts() {
        for (MenuBar.Row r : allRows()) {
            if (r.shortcut() == null) continue;
            MenuBar.Shortcut s = MenuBar.Shortcut.parse(r.shortcut());
            String command = MenuBar.command(s.key(), s.mods());
            if (r.via() == MenuBar.Via.BAR) check(r.id().equals(command), r.shortcut() + " should run " + r.id() + ", runs " + command);
            else check(command == null, r.shortcut() + " belongs to the " + r.via() + " handler but the menu bar takes it as " + command);
        }
        MenuBar.Shortcut k = MenuBar.Shortcut.parse("Ctrl+Shift+K");
        check(k.key() == GLFW_KEY_K && k.mods() == (GLFW_MOD_CONTROL | GLFW_MOD_SHIFT), "Ctrl+Shift+K");
        check(MenuBar.Shortcut.parse("Ctrl+-").key() == GLFW_KEY_MINUS && MenuBar.Shortcut.parse("Ctrl+=").key() == GLFW_KEY_EQUAL, "Ctrl+- and Ctrl+=");
        check(MenuBar.Shortcut.parse("?").key() == GLFW_KEY_SLASH && MenuBar.Shortcut.parse("?").mods() == GLFW_MOD_SHIFT, "? is Shift+/");
        check(MenuBar.Shortcut.parse("Alt+F12").key() == GLFW_KEY_F12 && MenuBar.Shortcut.parse("Ctrl+PgDn").key() == GLFW_KEY_PAGE_DOWN, "F12 and PgDn");
        check("settings".equals(MenuBar.command(GLFW_KEY_S, GLFW_MOD_CONTROL | GLFW_MOD_ALT)), "Ctrl+Alt+S opens Settings");
        check("settings".equals(MenuBar.command(GLFW_KEY_S, GLFW_MOD_CONTROL | GLFW_MOD_ALT | GLFW_MOD_NUM_LOCK)), "Num Lock doesn't change a shortcut");
        check("terminal".equals(MenuBar.command(GLFW_KEY_F12, GLFW_MOD_ALT)), "Alt+F12 toggles the terminal");
        check(MenuBar.command(GLFW_KEY_S, GLFW_MOD_CONTROL) == null && MenuBar.command(GLFW_KEY_F12, 0) == null, "Ctrl+S and a bare F12 stay with the workspace");
        try {
            MenuBar.Shortcut.parse("Hyper+Q");
            check(false, "an unknown modifier should be refused");
        } catch (IllegalArgumentException expected) {
            // refused
        }
    }

    /** The keyboard in a menu skips separators and disabled rows and wraps; letters pick rows; '&' marks and escapes. */
    static void navigation() {
        List<Overlays.Item> items = List.of(
                Overlays.Item.of(null, "&Alpha", () -> { }),
                Overlays.Item.divider(),
                Overlays.Item.of(null, "&Beta", () -> { }).disabledWhen("not now"),
                Overlays.Item.sub(null, "&Charlie", List::of),
                Overlays.Item.of(null, "&Delta\tCtrl+D", () -> { }));
        check(Overlays.nextRow(items, -1, 1) == 0 && Overlays.nextRow(items, -1, -1) == 4, "first and last rows");
        check(Overlays.nextRow(items, 0, 1) == 3, "down skips the separator and the disabled row");
        check(Overlays.nextRow(items, 3, -1) == 0, "up skips them too");
        check(Overlays.nextRow(items, 4, 1) == 0 && Overlays.nextRow(items, 0, -1) == 4, "wraps both ways");
        check(Overlays.nextRow(List.of(Overlays.Item.divider()), -1, 1) == -1, "nothing to land on");
        check(Overlays.mnemonicRow(items, 'D') == 4 && Overlays.mnemonicRow(items, 'C') == 3, "letters pick rows (the shortcut isn't part of the label)");
        check(Overlays.mnemonicRow(items, 'B') == -1, "a disabled row's letter does nothing");
        check(Overlays.plainLabel("Save A&ll").equals("Save All") && Overlays.mnemonicIndex("Save A&ll") == 6, "a marked letter mid-label");
        check(Overlays.plainLabel("R&&D").equals("R&D") && Overlays.mnemonicIndex("R&&D") == -1, "&& is a literal ampersand");
        check(Overlays.mnemonic("&File") == 'F' && Overlays.mnemonic("Plain") == 0, "mnemonic letters");
        check(items.get(3).submenu() != null && items.get(3).actionable() && !items.get(2).actionable() && !items.get(1).actionable(), "submenu rows are actionable, disabled and separators aren't");
    }

    static void labels() throws Exception {
        check(StatusBar.positionLabel(12, 5, 0, 0).equals("12:5"), "caret only");
        check(StatusBar.positionLabel(12, 5, 38, 1).equals("12:5 (38 chars)"), "selection on one line");
        check(StatusBar.positionLabel(12, 5, 38, 2).equals("12:5 (38 chars, 2 lines)"), "selection across lines");
        check(StatusBar.positionLabel(1, 1, 1, 1).equals("1:1 (1 char)"), "one character");

        Path dir = Files.createTempDirectory("pointbridge-chrome-");
        try {
            Path tabs = dir.resolve("Tabs.java");
            byte[] bom = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};
            byte[] body = "class T {\r\n\tint a;\r\n\tvoid f() {\r\n\t\treturn;\r\n\t}\r\n}\r\n".getBytes(StandardCharsets.UTF_8);
            byte[] all = new byte[bom.length + body.length];
            System.arraycopy(bom, 0, all, 0, bom.length);
            System.arraycopy(body, 0, all, bom.length, body.length);
            Files.write(tabs, all);
            CodeDocument t = CodeDocument.open(tabs);
            check(StatusBar.indentLabel(t.indentUnit).equals("Tab") && StatusBar.eolLabel(t.lineEnding).equals("CRLF") && StatusBar.encodingLabel(t.bom, t.notice).equals("UTF-8 BOM"),
                    "tabs, CRLF and a BOM: " + StatusBar.indentLabel(t.indentUnit) + " " + StatusBar.eolLabel(t.lineEnding) + " " + StatusBar.encodingLabel(t.bom, t.notice));

            Path two = dir.resolve("two.yaml");
            Files.writeString(two, "a:\n  b:\n    c: 1\n  d:\n    e: 2\n");
            CodeDocument y = CodeDocument.open(two);
            check(StatusBar.indentLabel(y.indentUnit).equals("2 spaces") && StatusBar.eolLabel(y.lineEnding).equals("LF") && StatusBar.encodingLabel(y.bom, y.notice).equals("UTF-8"), "two spaces, LF, UTF-8");

            Path four = dir.resolve("Four.java");
            Files.writeString(four, "class F {\n    void g() {\n        h();\n    }\n}\n");
            check(StatusBar.indentLabel(CodeDocument.open(four).indentUnit).equals("4 spaces"), "four spaces");

            Path latin = dir.resolve("latin.txt");
            Files.write(latin, new byte[]{'c', 'a', 'f', (byte) 0xe9, '\n'});
            CodeDocument l = CodeDocument.open(latin);
            check(StatusBar.encodingLabel(l.bom, l.notice).equals("ISO-8859-1"), "not UTF-8: " + l.notice);
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    static List<String> names(List<StatusBar.Scope> scopes) { return scopes.stream().map(StatusBar.Scope::name).toList(); }

    static void scopes() {
        String java = """
                package p;

                class Outer {
                    int field;

                    void run(int x) {
                        if (x > 0) { go("}"); } // a } in a comment
                        char c = '{';
                    }

                    abstract void later();

                    static class Inner {
                        String name() { return "{"; }
                    }
                }
                """;
        List<StatusBar.Scope> js = StatusBar.scopes(SymbolIndex.Family.JAVA, java);
        check(names(StatusBar.around(js, java.indexOf("go("))).equals(List.of("Outer", "run")), "inside a method: " + names(StatusBar.around(js, java.indexOf("go("))));
        check(names(StatusBar.around(js, java.indexOf("char c"))).equals(List.of("Outer", "run")), "braces in strings and comments don't end the method");
        check(names(StatusBar.around(js, java.indexOf("int field"))).equals(List.of("Outer")), "a field is in the class only");
        check(names(StatusBar.around(js, java.indexOf("return \"{\""))).equals(List.of("Inner", "name")), "nested class method: " + names(StatusBar.around(js, java.indexOf("return \"{\""))));
        check(names(StatusBar.around(js, java.indexOf("later"))).equals(List.of("Outer", "later")), "an abstract method's own line");
        check(names(StatusBar.around(js, java.indexOf("static class"))).equals(List.of("Outer")), "between members");
        check(StatusBar.around(js, java.indexOf("package")).isEmpty(), "outside every declaration");
        StatusBar.Scope outer = js.stream().filter(s -> s.name().equals("Outer")).findFirst().orElseThrow();
        check(java.startsWith("Outer", outer.nameOffset()) && outer.isType(), "a type's name offset");

        String kotlin = """
                class K {
                    fun a() = 1
                    fun b(): Int {
                        return 2
                    }
                }
                """;
        List<StatusBar.Scope> ks = StatusBar.scopes(SymbolIndex.Family.KOTLIN, kotlin);
        check(names(StatusBar.around(ks, kotlin.indexOf("return 2"))).equals(List.of("K", "b")), "Kotlin block body: " + names(StatusBar.around(ks, kotlin.indexOf("return 2"))));
        check(names(StatusBar.around(ks, kotlin.indexOf("= 1"))).equals(List.of("K", "a")), "Kotlin expression body");

        String python = """
                class P:
                    def m(self):
                        x = 1

                        return x

                def top():
                    pass
                """;
        List<StatusBar.Scope> ps = StatusBar.scopes(SymbolIndex.Family.PYTHON, python);
        check(names(StatusBar.around(ps, python.indexOf("return x"))).equals(List.of("P", "m")), "Python method across a blank line: " + names(StatusBar.around(ps, python.indexOf("return x"))));
        check(names(StatusBar.around(ps, python.indexOf("pass"))).equals(List.of("top")), "Python top-level function: " + names(StatusBar.around(ps, python.indexOf("pass"))));

        int[] starts = StatusBar.lineStarts("ab\ncd\n\nef");
        check(Arrays.equals(starts, new int[]{0, 3, 6, 7}), "line starts");
        StatusBar.Outline o = new StatusBar.Outline(1, 1, List.of(), starts);
        check(o.offset(1, 1) == 4 && Arrays.equals(o.position(4), new int[]{1, 1}) && Arrays.equals(o.position(7), new int[]{3, 0}), "offsets and positions");
    }

    static void crumbs() {
        float[] w = {50, 30, 30, 60};
        check(StatusBar.firstShown(w, 16, 10, 218) == 0, "everything fits");
        check(StatusBar.firstShown(w, 16, 10, 217) == 1, "one too many: the first goes");
        check(StatusBar.firstShown(w, 16, 10, 100) == 3, "the ellipsis counts too");
        check(StatusBar.firstShown(w, 16, 10, 10) == 3, "the last crumb always stays");
    }

    static void newFiles() {
        check(MenuBar.newFileProblem("src/Main.java") == null && MenuBar.newFileProblem(".gitignore") == null, "plain paths");
        for (String bad : new String[]{"", "   ", "../x.java", "src/../../x", "/etc/hosts", "~/x", "C:\\x", "src/", "a//b"})
            check(MenuBar.newFileProblem(bad) != null, "should refuse " + bad);
    }

    /** The keys the Code and Edit rows press do what the rows say, and the lock refuses edits until it's opened again. */
    static void editor() throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-chrome-editor-");
        try {
            Path file = dir.resolve("A.java");
            Files.writeString(file, "class A {\n    int a;\n    int b;\n}\n");
            GpuWorkspace app = new GpuWorkspace(true);
            app.overlays = new Overlays(app);
            app.code = new CodeView(app);
            MenuBar bar = new MenuBar(app);
            app.center = GpuWorkspace.Center.CODE;
            app.code.open(file, 2);
            String original = app.code.activeText();

            press(app, "comment");
            check(app.code.activeText().contains("// int a;") || app.code.activeText().contains("//int a;"), "Comment Line: " + app.code.activeText());
            press(app, "undo");
            check(app.code.activeText().equals(original), "Undo");
            press(app, "redo");
            check(!app.code.activeText().equals(original), "Redo");
            press(app, "undo");
            press(app, "duplicate");
            check(app.code.activeText().split("\n", -1).length == original.split("\n", -1).length + 1, "Duplicate Lines");
            press(app, "delete-lines");
            check(app.code.activeText().equals(original), "Delete Lines: " + app.code.activeText());
            app.code.goTo(1, 4);
            press(app, "move-down");
            check(app.code.activeText().indexOf("int b") < app.code.activeText().indexOf("int a"), "Move Line Down");
            press(app, "move-up");
            check(app.code.activeText().equals(original), "Move Line Up");
            press(app, "select-all");
            CodeView.Status all = app.code.status();
            // The empty line after the final newline has nothing selected on it, so it isn't counted.
            check(all.selectedLines() == 4 && all.selectedChars() == original.length(), "Select All: " + all);

            check(bar.disabled("duplicate") == null && bar.disabled("next-tab") != null, "rows apply to one open file");
            app.code.toggleLock();
            check(app.code.status().locked() && app.code.whyReadOnly() != null && app.code.whyReadOnly().contains("locked"), "locked");
            check(app.code.whyReadOnly().equals(bar.disabled("duplicate")), "a locked file's edit rows say why");
            press(app, "select-all");
            app.code.key(GLFW_KEY_BACKSPACE, 0);
            check(app.code.activeText().equals(original), "a locked file refuses edits");
            app.code.toggleLock();
            app.code.key(GLFW_KEY_BACKSPACE, 0);
            check(app.code.activeText().isEmpty(), "unlocked again");
            check(bar.disabled("stop-build") != null && bar.disabled("data-folder") != null, "nothing building; a smoke workspace keeps no data");
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    /** What a menu row does for the code editor: its shortcut, pressed into the editor. */
    static void press(GpuWorkspace app, String id) {
        MenuBar.Row r = row(id);
        check(r.via() == MenuBar.Via.CODE, id + " isn't an editor row");
        MenuBar.Shortcut s = MenuBar.Shortcut.parse(r.shortcut());
        check(app.code.key(s.key(), s.mods()), r.shortcut() + " wasn't handled by the editor");
    }
}
