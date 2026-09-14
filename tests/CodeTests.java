import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.*;

public class CodeTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static void same(Object actual, Object expected, String what) {
        if (!Objects.equals(actual, expected)) throw new AssertionError(what + "\n  expected: " + show(expected) + "\n  actual:   " + show(actual));
    }

    static String show(Object o) { return o == null ? "null" : o.toString().replace("\n", "⏎").replace("\t", "→"); }

    static void caret(CodeDocument doc, int line, int col, String what) {
        if (doc.line != line || doc.col != col) throw new AssertionError(what + ": caret at " + doc.line + ":" + doc.col + ", expected " + line + ":" + col);
    }

    public static void main(String[] args) throws Exception {
        editing();
        selection();
        indentation();
        pairs();
        undo();
        lineCommands();
        references();
        disk();
        CodeSyntaxTests.run();
        diff();
        System.out.println("PASS: code editing, selection, indentation, pairing, undo coalescing, line commands, disk round-trips, reload, syntax and diff markers");
    }

    static void editing() {
        var doc = CodeDocument.of("hello world");
        doc.setCaret(0, 11, false);
        doc.backspace(true);
        same(doc.text(), "hello ", "ctrl+backspace deletes a word");
        doc.insert("there\nand\r\nmore");
        same(doc.text(), "hello there\nand\nmore", "multi-line paste normalizes line endings");
        caret(doc, 2, 4, "caret after multi-line paste");
        doc.setCaret(1, 0, false);
        doc.backspace(false);
        same(doc.text(), "hello thereand\nmore", "backspace at column 0 joins lines");
        caret(doc, 0, 11, "caret at join point");
        doc.setCaret(0, 14, false);
        doc.delete(false);
        same(doc.text(), "hello thereandmore", "delete at line end joins the next line");
        doc.setCaret(0, 6, false);
        doc.delete(true);
        same(doc.text(), "hello ", "ctrl+delete removes the next word");

        var emoji = CodeDocument.of("a😀b");
        emoji.setCaret(0, 3, false);
        emoji.backspace(false);
        same(emoji.text(), "ab", "backspace removes a whole surrogate pair");
        var pair = CodeDocument.of("a😀b");
        pair.setCaret(0, 2, false);
        same(pair.col, 1, "caret never lands inside a surrogate pair");

        var nl = CodeDocument.of("    int x = 1;");
        nl.setCaret(0, 14, false);
        nl.newline();
        same(nl.text(), "    int x = 1;\n    ", "newline keeps indentation");
        nl.newline();
        same(nl.text(), "    int x = 1;\n\n    ", "enter on a blank indented line clears it");
        caret(nl, 2, 4, "caret stays indented");

        var brace = CodeDocument.of("void run() {}");
        brace.setCaret(0, 12, false);
        brace.newline();
        same(brace.text(), "void run() {\n    \n}", "enter between braces opens an indented block");
        caret(brace, 1, 4, "caret inside the new block");

        var colon = CodeDocument.of("def f():");
        colon.setCaret(0, 8, false);
        colon.newline();
        same(colon.text(), "def f():\n    ", "enter after ':' indents");
        colon.indentAfterColon = false;
        colon.setCaret(1, 4, false);
        colon.type("x:");
        colon.newline();
        same(colon.line(2), "    ", "prose mode does not indent after ':'");

        var split = CodeDocument.of("foo   bar");
        split.setCaret(0, 4, false);
        split.newline();
        same(split.text(), "foo\nbar", "enter trims whitespace around the split");

        var tabs = CodeDocument.of("a\tb");
        same(CodeDocument.visualColumn(tabs.line(0), 2), 4, "tab expands to the next stop");
        same(CodeDocument.columnAt(tabs.line(0), 3.9f), 2, "visual column maps back past a tab");
        same(CodeDocument.columnAt(tabs.line(0), 1.4f), 1, "positions inside a tab snap to its nearest edge");

        var readOnly = CodeDocument.of("keep");
        readOnly.readOnly = true;
        readOnly.type("x");
        readOnly.insert("y");
        readOnly.backspace(false);
        same(readOnly.text(), "keep", "read-only documents ignore edits");
    }

    static void selection() {
        var doc = CodeDocument.of("alpha beta.gamma\n  second line\nthird");
        doc.setCaret(0, 0, false);
        doc.right(true, true);
        same(doc.selectedText(), "alpha", "shift+ctrl+right selects a word");
        doc.right(true, true);
        same(doc.selectedText(), "alpha beta", "word moves skip whitespace");
        doc.right(true, true);
        same(doc.selectedText(), "alpha beta.", "punctuation is its own word");
        doc.right(false, false);
        caret(doc, 0, 11, "right collapses to the selection end");
        doc.selectWord(0, 13);
        same(doc.selectedText(), "gamma", "double-click selects the word");
        doc.setCaret(1, 9, false);
        doc.home(false);
        caret(doc, 1, 2, "smart home goes to the first non-blank");
        doc.home(false);
        caret(doc, 1, 0, "second home goes to column 0");
        doc.end(true);
        same(doc.selectedText(), "  second line", "shift+end extends to line end");
        doc.setCaret(0, 14, false);
        doc.vertical(1, false);
        caret(doc, 1, 13, "down clamps to a shorter line");
        doc.vertical(1, false);
        caret(doc, 2, 5, "down clamps again");
        doc.vertical(-2, false);
        caret(doc, 0, 14, "up restores the preferred column");
        doc.vertical(-5, true);
        caret(doc, 0, 0, "moving above the first line goes to its start");
        doc.selectAll();
        same(doc.selectedText(), doc.text(), "select all");
        doc.documentEnd(false);
        caret(doc, 2, 5, "ctrl+end");
        doc.left(false, true);
        caret(doc, 2, 0, "ctrl+left to word start");
        doc.left(false, false);
        caret(doc, 1, 13, "left at column 0 wraps to the previous line");
        doc.select(0, 6, 1, 2);
        doc.type("X");
        same(doc.text(), "alpha Xsecond line\nthird", "typing replaces a multi-line selection");
    }

    static void indentation() throws Exception {
        var doc = CodeDocument.of("a\n\nb\nc");
        doc.setCaret(0, 1, false);
        doc.tab();
        same(doc.line(0), "a   ", "tab inserts spaces to the next tab stop");
        doc.select(0, 0, 3, 0);
        doc.tab();
        same(doc.text(), "    a   \n\n    b\nc", "tab indents selected lines, skipping blank lines and a line the selection only touches");
        check(doc.startCol() == 0 && doc.startLine() == 0 && doc.endLine() == 3 && doc.endCol() == 0, "selection keeps whole lines after indent");
        doc.shiftTab();
        same(doc.text(), "a   \n\nb\nc", "shift+tab outdents");
        doc.setCaret(0, 0, false);
        doc.shiftTab();
        same(doc.line(0), "a   ", "outdenting an unindented line is a no-op");

        var odd = CodeDocument.of("      x");
        odd.setCaret(0, 7, false);
        odd.shiftTab();
        same(odd.line(0), "    x", "outdent snaps to the previous tab stop");
        caret(odd, 0, 5, "caret shifts with outdent");
        odd.setCaret(0, 4, false);
        odd.backspace(false);
        same(odd.line(0), "x", "backspace in indentation removes one level");

        var tabbed = CodeDocument.open(write("tabs.go", "func main() {\n\tfmt.Println()\n\tif x {\n\t\treturn\n\t}\n}\n"));
        same(tabbed.indentUnit, "\t", "tab-indented files indent with tabs");
        tabbed.setCaret(1, 0, false);
        tabbed.tab();
        same(tabbed.line(1), "\t\tfmt.Println()", "tab key inserts a tab in tab-indented files");
        var two = CodeDocument.open(write("two.json", "{\n  \"a\": {\n    \"b\": 1\n  },\n  \"c\": 2\n}\n"));
        same(two.indentUnit, "  ", "two-space files are detected");
        var plain = CodeDocument.of("x");
        same(plain.indentUnit, "    ", "default indent is four spaces");

        var electric = CodeDocument.of("if (x) {\n        ");
        electric.setCaret(1, 8, false);
        electric.type("}");
        same(electric.line(1), "    }", "typing '}' on a blank line outdents it");
    }

    static void pairs() {
        var doc = CodeDocument.of("");
        doc.type("(");
        same(doc.text(), "()", "open paren auto-closes");
        caret(doc, 0, 1, "caret between the pair");
        doc.type("a");
        doc.type(")");
        same(doc.text(), "(a)", "typing the closer overtypes it");
        caret(doc, 0, 3, "caret after overtyped closer");
        doc.type("\"");
        same(doc.text(), "(a)\"\"", "quote auto-closes after punctuation");
        doc.backspace(false);
        same(doc.text(), "(a)", "backspace inside an empty pair removes both");
        var word = CodeDocument.of("don");
        word.setCaret(0, 3, false);
        word.type("'");
        same(word.text(), "don'", "apostrophe after a letter does not pair");
        var before = CodeDocument.of("x");
        before.setCaret(0, 0, false);
        before.type("(");
        same(before.text(), "(x", "no pairing directly before a word");
        var wrap = CodeDocument.of("value");
        wrap.selectAll();
        wrap.type("[");
        same(wrap.text(), "[value]", "brackets wrap a selection");
        same(wrap.selectedText(), "value", "wrapped text stays selected");
    }

    static void undo() {
        long[] now = {1000};
        var doc = CodeDocument.of("");
        doc.clock = () -> now[0];
        for (char c : "hello world".toCharArray()) { doc.type(String.valueOf(c)); now[0] += 50; }
        same(doc.text(), "hello world", "typed text");
        check(doc.dirty(), "typing marks the document dirty");
        doc.undo();
        same(doc.text(), "hello", "undo removes the last typed word");
        doc.undo();
        same(doc.text(), "", "undo removes the first word");
        check(!doc.dirty(), "undoing to the loaded state is clean");
        doc.redo();
        doc.redo();
        same(doc.text(), "hello world", "redo restores both steps");
        caret(doc, 0, 11, "redo restores the caret");

        doc.type("!");
        now[0] += 5000;
        doc.type("?");
        doc.undo();
        same(doc.text(), "hello world!", "a pause breaks coalescing");
        doc.setCaret(0, 0, false);
        doc.type(">");
        now[0] += 10;
        doc.setCaret(0, 12, false);
        doc.type("<");
        doc.undo();
        same(doc.text(), ">hello world!", "moving the caret breaks coalescing");
        doc.redo();

        now[0] += 5000;
        doc.backspace(false);
        doc.backspace(false);
        doc.backspace(false);
        same(doc.text(), ">hello wor!", "three backspaces");
        doc.undo();
        same(doc.text(), ">hello world<!", "backspaces coalesce into one step");
        doc.type("x");
        check(!doc.canRedo(), "a new edit clears redo");

        var multi = CodeDocument.of("a\nb\nc");
        multi.selectAll();
        multi.tab();
        multi.undo();
        same(multi.text(), "a\nb\nc", "indenting several lines undoes in one step");
        check(multi.hasSelection() && multi.selectedText().equals("a\nb\nc"), "undo restores the selection");
        multi.redo();
        same(multi.text(), "    a\n    b\n    c", "redo re-indents");
    }

    static void lineCommands() {
        var doc = CodeDocument.of("one\n  two\nthree");
        doc.setCaret(0, 1, false);
        doc.moveLines(1);
        same(doc.text(), "  two\none\nthree", "alt+down moves the line");
        caret(doc, 1, 1, "caret follows the moved line");
        doc.moveLines(-1);
        same(doc.text(), "one\n  two\nthree", "alt+up moves it back");
        doc.select(0, 0, 1, 3);
        doc.toggleComment("//");
        same(doc.text(), "// one\n//   two\nthree", "comment at the shared indentation");
        doc.toggleComment("//");
        same(doc.text(), "one\n  two\nthree", "toggling again uncomments");
        doc.setCaret(2, 2, false);
        doc.duplicateLines();
        same(doc.text(), "one\n  two\nthree\nthree", "duplicate line");
        caret(doc, 3, 2, "caret on the duplicate");
        doc.deleteLines();
        same(doc.text(), "one\n  two\nthree", "delete line");
        doc.setCaret(1, 0, false);
        doc.insertLinesAbove("zero\n");
        same(doc.text(), "one\nzero\n  two\nthree", "line paste goes above the caret line");
        caret(doc, 2, 0, "caret stays on its line");
    }

    static void references() {
        var doc = CodeDocument.of("class A {\n    void run() {\n        go();\n    }\n}");
        doc.setCaret(2, 3, false);
        same(doc.referenceCode(50), "go();", "no selection hands over the caret line, dedented");
        doc.select(1, 2, 4, 0);
        same(doc.referenceCode(50), "void run() {\n    go();\n}", "multi-line selections become whole dedented lines, ignoring a trailing column-0 line");
        doc.select(2, 8, 2, 10);
        same(doc.referenceCode(50), "go", "a selection inside one line is exact");
        doc.select(0, 0, 4, 1);
        check(doc.referenceCode(2).endsWith("… (3 more lines)"), "long selections are capped");
        same(CodeDocument.askMessage("src/A.java:2-4", "java", "void run() {}"), "In `src/A.java:2-4`:\n```java\nvoid run() {}\n```\n", "ask message format");
    }

    static void diff() throws Exception {
        var base = List.of("a", "b", "c", "d", "e");
        var markers = CodeDiff.compute(base, List.of("a", "B", "c", "new", "d"));
        same(markers.at(1), CodeDiff.MODIFIED, "changed line is modified");
        same(markers.at(3), CodeDiff.ADDED, "inserted line is added");
        check(markers.at(0) == CodeDiff.NONE && markers.at(2) == CodeDiff.NONE && markers.at(4) == CodeDiff.NONE, "unchanged lines have no marker");
        check(markers.deletedAbove(5), "removed last line marks a deletion at the end");
        var deletion = CodeDiff.compute(base, List.of("a", "d", "e"));
        check(deletion.deletedAbove(1) && deletion.any() && deletion.at(1) == CodeDiff.NONE, "removed middle lines mark a deletion above the next line");
        check(!CodeDiff.compute(base, base).any(), "identical text has no markers");
        List<String> big = new ArrayList<>(), edited = new ArrayList<>();
        for (int i = 0; i < 20000; i++) { big.add("line " + i); edited.add(i % 5000 == 7 ? "changed " + i : "line " + i); }
        long start = System.nanoTime();
        var bigMarkers = CodeDiff.compute(big, edited);
        check(bigMarkers.at(7) == CodeDiff.MODIFIED && bigMarkers.at(15007) == CodeDiff.MODIFIED && bigMarkers.at(8) == CodeDiff.NONE, "large diff markers");
        check(System.nanoTime() - start < 500_000_000L, "large diff is fast");

        Path repo = Files.createTempDirectory("pointbridge-git-");
        try {
            if (git(repo, "init", "-q") && git(repo, "-c", "user.email=t@t", "-c", "user.name=t", "commit", "-q", "--allow-empty", "-m", "init")) {
                Files.createDirectories(repo.resolve("src"));
                Path file = repo.resolve("src/Main.java");
                Files.writeString(file, "one\ntwo\nthree\n");
                git(repo, "add", "src/Main.java");
                Files.writeString(file, "one\n2\nthree\nfour\n");
                List<String> gitBase = CodeDiff.gitBase(file);
                same(gitBase, List.of("one", "two", "three", ""), "index version of a tracked file");
                var doc = CodeDocument.open(file);
                var live = CodeDiff.compute(gitBase, doc.snapshot());
                check(live.at(1) == CodeDiff.MODIFIED && live.at(3) == CodeDiff.ADDED, "markers against the index");
                check(CodeDiff.gitBase(repo.resolve("untracked.txt")) == null, "untracked files have no base");
            }
        } finally {
            try (var files = Files.walk(repo)) { files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
    }

    static boolean git(Path repo, String... args) {
        try {
            List<String> command = new ArrayList<>(List.of("git", "-C", repo.toString()));
            command.addAll(List.of(args));
            return new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    static Path dir;

    static Path write(String name, String content) {
        try {
            if (dir == null) dir = Files.createTempDirectory("pointbridge-code-");
            Path file = dir.resolve(name);
            Files.writeString(file, content, StandardCharsets.UTF_8);
            return file;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static void disk() throws Exception {
        try {
            Path crlf = write("crlf.txt", "first\r\nsecond\r\n");
            var doc = CodeDocument.open(crlf);
            same(doc.lineEnding, "\r\n", "CRLF detected");
            check(doc.hasTrailingNewline(), "trailing newline remembered");
            same(doc.lineCount(), 3, "trailing newline is an empty last line");
            doc.setCaret(0, 5, false);
            doc.type("!");
            doc.save();
            same(Files.readString(crlf), "first!\r\nsecond\r\n", "save keeps CRLF and the trailing newline");
            check(!doc.dirty(), "save marks clean");
            doc.undo();
            check(doc.dirty(), "undo past the save is dirty");
            doc.redo();
            check(!doc.dirty(), "redo back to the saved state is clean");

            Path bare = write("bare.txt", "no newline at end");
            var noEnd = CodeDocument.open(bare);
            noEnd.documentEnd(false);
            noEnd.type(".");
            noEnd.save();
            same(Files.readString(bare), "no newline at end.", "save keeps a missing trailing newline");

            Path bomFile = dir.resolve("bom.txt");
            Files.write(bomFile, new byte[]{(byte) 0xef, (byte) 0xbb, (byte) 0xbf, 'h', 'i', '\n'});
            var bom = CodeDocument.open(bomFile);
            same(bom.line(0), "hi", "BOM is not part of the text");
            bom.setCaret(0, 2, false);
            bom.type("!");
            bom.save();
            byte[] saved = Files.readAllBytes(bomFile);
            check(saved.length == 7 && (saved[0] & 255) == 0xef && saved[5] == '!', "save keeps the BOM");

            Path script = write("run.sh", "echo hi\n");
            try {
                Files.setPosixFilePermissions(script, EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
                var sh = CodeDocument.open(script);
                sh.type("#");
                sh.save();
                check(Files.getPosixFilePermissions(script).contains(PosixFilePermission.OWNER_EXECUTE), "atomic save keeps the executable bit");
            } catch (UnsupportedOperationException ignored) { }
            try (var files = Files.list(dir)) {
                check(files.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")), "no temp files are left behind");
            }

            Path binary = dir.resolve("image.bin");
            Files.write(binary, new byte[]{'P', 'N', 'G', 0, 1, 2});
            var bin = CodeDocument.open(binary);
            check(bin.readOnly && bin.notice.startsWith("Binary"), "binary files open read-only with a notice");
            try { bin.save(); throw new AssertionError("saving a binary file must fail"); } catch (java.io.IOException expected) { }

            Path latin = dir.resolve("latin.txt");
            Files.write(latin, new byte[]{'c', 'a', 'f', (byte) 0xe9});
            var lat = CodeDocument.open(latin);
            check(lat.readOnly && lat.line(0).equals("café"), "invalid UTF-8 is shown as Latin-1 read-only");

            StringBuilder big = new StringBuilder();
            while (big.length() <= CodeDocument.MAX_BYTES + 100) big.append("0123456789012345678901234567890123456789\n");
            Path large = write("large.txt", big.toString());
            var huge = CodeDocument.open(large);
            check(huge.readOnly && huge.notice.startsWith("Large file") && huge.lineCount() < 60000, "oversized files are truncated read-only");

            // External change while clean: reload only the changed lines, keep the caret, stay clean and undoable.
            Path watched = write("watched.java", "class A {\n    int a;\n    int b;\n}\n");
            var live = CodeDocument.open(watched);
            live.setCaret(3, 1, false);
            check(!live.changedOnDisk(), "freshly opened file matches disk");
            Files.writeString(watched, "class A {\n    int a;\n    int inserted;\n    int b2;\n    int c;\n}\n");
            Files.setLastModifiedTime(watched, FileTime.fromMillis(System.currentTimeMillis() + 5000));
            check(live.changedOnDisk(), "external change detected");
            int[] range = live.reload(CodeDocument.read(watched));
            same(live.text(), "class A {\n    int a;\n    int inserted;\n    int b2;\n    int c;\n}\n", "reload applies the new text");
            check(range != null && range[0] == 2 && range[1] == 5, "reload reports the changed lines: " + Arrays.toString(range));
            caret(live, 5, 1, "caret below the change shifts with it");
            check(!live.dirty() && !live.changedOnDisk(), "reloaded document is clean and in sync");
            live.undo();
            same(live.text(), "class A {\n    int a;\n    int b;\n}\n", "reload is undoable");
            check(live.dirty(), "undoing a reload is an unsaved change");
            live.redo();
            check(live.reload(CodeDocument.read(watched)) == null, "identical content reports no change");

            Files.writeString(watched, "class A {}\n");
            Files.setLastModifiedTime(watched, FileTime.fromMillis(System.currentTimeMillis() + 9000));
            live.reload(CodeDocument.read(watched));
            same(live.text(), "class A {}\n", "reload that removes most lines");
            Files.writeString(watched, "class A {}\nclass B {}\nclass C {}");
            live.reload(CodeDocument.read(watched));
            same(live.text(), "class A {}\nclass B {}\nclass C {}", "reload that appends at the end");
            Files.writeString(watched, "x");
            live.reload(CodeDocument.read(watched));
            same(live.text(), "x", "reload that replaces everything");

            var gone = CodeDocument.open(dir.resolve("missing.txt"));
            check(gone.missing && gone.lineCount() == 1, "missing files open empty");
        } finally {
            if (dir != null) try (var files = Files.walk(dir)) { files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
    }
}
