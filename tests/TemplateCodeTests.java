import com.sun.net.httpserver.HttpServer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Live and postfix templates (expansion, defaults from the code around the caret, tab stops and mirrors, postfix
 * expression ranges, user templates, the popup's ranking) and inline AI completion (request shaping, trimming the
 * model's answer, the controller's debounce, cancellation and accepting, and the Ollama transport against a fake
 * server).
 */
public class TemplateCodeTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        liveTemplates();
        postfixTemplates();
        expressionRanges();
        ranking();
        documentEdits();
        userTemplates();
        shaping();
        requests();
        controller();
        transport();
        System.out.println("PASS: live templates and defaults, postfix templates and expression ranges, ranking, expansion and mirrored edits with undo, user templates, "
                + "suggestion shaping, requests with context, the completion controller (debounce, cancel, accept), and the Ollama transport with a fake server");
    }

    // ── Templates ─────────────────────────────────────────────────────────

    /** Completion at the '|' in {@code source}. */
    static Completion.Result at(String source) {
        int cursor = source.indexOf('|');
        String text = source.replace("|", "");
        String before = text.substring(0, cursor);
        int line = (int) before.chars().filter(c -> c == '\n').count();
        int col = cursor - (before.lastIndexOf('\n') + 1);
        Syntax.Lang lang = source.contains("fun ") ? Syntax.Lang.KOTLIN : Syntax.Lang.JAVA;
        return Completion.complete(null, lang, Path.of(lang == Syntax.Lang.KOTLIN ? "A.kt" : "A.java"), text, line, col);
    }

    static Completion.Item template(Completion.Result r, String key) {
        return r.items().stream().filter(i -> i.expansion() != null && i.label().equals(key)).findFirst().orElse(null);
    }

    static void liveTemplates() {
        String method = "class A {\n    void run(int count, String name) {\n        int[] values = new int[3];\n        %s|\n    }\n}\n";
        Completion.Item sout = template(at(method.formatted("sout")), "sout");
        check(sout != null && sout.insert().equals("System.out.println();") && sout.caret() == "System.out.println(".length() && sout.replace() == 4, "sout: " + sout);
        check(sout.expansion().stops().isEmpty(), "sout has no stops, only the end");

        Completion.Item fori = template(at(method.formatted("fori")), "fori");
        check(fori.insert().equals("for (int i = 0; i < values.length; i++) {\n            \n        }"), "fori with the nearest array and the line's indent: " + fori.insert());
        CodeTemplates.Stop index = fori.expansion().stops().getFirst();
        check(index.name().equals("INDEX") && index.ranges().size() == 3, "INDEX is mirrored three times: " + index);
        check(fori.insert().substring(index.ranges().getFirst()[0], index.ranges().getFirst()[1]).equals("i"), "first INDEX range covers i");
        check(fori.expansion().stops().get(1).name().equals("LIMIT"), "LIMIT is the second stop");

        String listMethod = "class A {\n    void run() {\n        List<String> players = new ArrayList<>();\n        %s|\n    }\n}\n";
        Completion.Item iter = template(at(listMethod.formatted("iter")), "iter");
        check(iter.insert().startsWith("for (String player : players) {"), "iter: element type and singular name from the list: " + iter.insert());
        check(iter.expansion().stops().stream().map(CodeTemplates.Stop::name).toList().equals(List.of("ITERABLE", "TYPE", "VAR")), "iter stops in definition order");
        Completion.Item itli = template(at(listMethod.formatted("itli")), "itli");
        check(itli.insert().contains("String player = players.get(i);"), "itli: " + itli.insert());
        Completion.Item itar = template(at(method.formatted("itar")), "itar");
        check(itar.insert().contains("int value = values[i];"), "itar: " + itar.insert());

        Completion.Item soutp = template(at(method.formatted("soutp")), "soutp");
        check(soutp.insert().equals("System.out.println(\"count = \" + count + \", name = \" + name);"), "soutp lists the parameters: " + soutp.insert());
        Completion.Item soutm = template(at(method.formatted("soutm")), "soutm");
        check(soutm.insert().equals("System.out.println(\"A.run\");") && soutm.expansion().stops().isEmpty(), "soutm: " + soutm.insert());
        Completion.Item soutv = template(at("class A {\n    void run() {\n        String s = \"x\";\n        soutv|\n    }\n}\n"), "soutv");
        check(soutv.insert().equals("System.out.println(\"s = \" + s);") && soutv.expansion().stops().getFirst().ranges().size() == 2, "soutv mirrors the variable: " + soutv.insert());

        Completion.Item psvm = template(at("class A {\n\tpsvm|\n}\n"), "psvm");
        check(psvm.insert().equals("public static void main(String[] args) {\n\t\t\n\t}"), "psvm keeps tab indentation: " + psvm.insert().replace("\t", "\\t"));
        check(template(at("class A {\n    void run() {\n        ifn|\n    }\n}\n"), "ifn").insert().startsWith("if ( == null) {"), "ifn without a variable leaves an empty stop");
        check(template(at("class A {\n    // sout|\n}\n"), "sout") == null, "no templates in a comment");
        check(template(at("class A {\n    String s = \"sout|\";\n}\n"), "sout") == null, "no templates in a string");

        Completion.Item kmain = template(at("fun x() {}\nmain|\n"), "main");
        check(kmain.insert().equals("fun main(args: Array<String>) {\n    \n}"), "Kotlin main: " + kmain.insert());
        Completion.Item kiter = template(at("fun run() {\n    val items = listOf(1)\n    iter|\n}\n"), "iter");
        check(kiter.insert().startsWith("for (item in items) {"), "Kotlin iter: " + kiter.insert());
        Completion.Item ksoutv = template(at("fun run() {\n    val n = 1\n    soutv|\n}\n"), "soutv");
        check(ksoutv.insert().equals("println(\"n = ${n}\")"), "Kotlin soutv with a literal dollar: " + ksoutv.insert());
    }

    static void postfixTemplates() {
        String body = "class A {\n    void run(boolean ok) {\n        List<String> players = new ArrayList<>();\n        %s|\n    }\n}\n";
        Completion.Item var = template(at(body.formatted("mc.player.getHealth().var")), "var");
        check(var.insert().equals("var health = mc.player.getHealth();") && var.replace() == "mc.player.getHealth().var".length(), "var on a getter: " + var);
        check(var.expansion().stops().stream().map(CodeTemplates.Stop::name).toList().equals(List.of("TYPE", "NAME")), "var stops: type then name");
        Completion.Item typed = template(at(body.formatted("players.var")), "var");
        check(typed.insert().equals("List<String> playersCopy = players;"), "var keeps a local's declared type and avoids its name: " + typed.insert());
        Completion.Item forEach = template(at(body.formatted("players.for")), "for");
        check(forEach.insert().startsWith("for (String player : players) {"), "for over a list: " + forEach.insert());
        Completion.Item fori = template(at(body.formatted("players.fori")), "fori");
        check(fori.insert().startsWith("for (int i = 0; i < players.size(); i++) {"), "fori over a list uses size(): " + fori.insert());
        Completion.Item countLoop = template(at(body.formatted("10.fori")), "fori");
        check(countLoop != null && countLoop.insert().startsWith("for (int i = 0; i < 10; i++)"), "fori on a number: " + countLoop);
        check(template(at(body.formatted("10.")), "if") == null, "no postfix list after a bare number");
        Completion.Item not = template(at(body.formatted("ok.not")), "not");
        check(not.insert().equals("!ok"), "not: " + not.insert());
        Completion.Item elseBranch = template(at(body.formatted("players.isEmpty().else")), "else");
        check(elseBranch.insert().startsWith("if (!players.isEmpty()) {"), "else negates a call: " + elseBranch.insert());
        Completion.Item ifn = template(at(body.formatted("players.null")), "null");
        check(ifn.insert().startsWith("if (players == null) {"), "null: " + ifn.insert());
        Completion.Item opt = template(at(body.formatted("players.opt")), "opt");
        check(opt.insert().equals("Optional.ofNullable(players)") && "java.util.Optional".equals(opt.importName()), "opt adds its import: " + opt);
        Completion.Item soutv = template(at(body.formatted("\"a\\\"b\".soutv")), "soutv");
        check(soutv.insert().equals("System.out.println(\"\\\"a\\\\\\\"b\\\" = \" + \"a\\\"b\");"), "soutv escapes the expression: " + soutv.insert());
        Completion.Item par = template(at(body.formatted("a + b.par")), "par");
        check(par.insert().equals("(b)") && par.replace() == "b.par".length(), "par takes the operand, not the whole sum: " + par.insert());
        Completion.Item newCall = template(at(body.formatted("ArrayList.new")), "new");
        check(newCall.insert().equals("new ArrayList()") && newCall.caret() == "new ArrayList(".length(), "new: " + newCall.insert());
        Completion.Item tryCatch = template(at(body.formatted("run().try")), "try");
        check(tryCatch.insert().startsWith("try {\n            run();\n        } catch (Exception e) {"), "try: " + tryCatch.insert());

        List<String> everything = at(body.formatted("players.")).items().stream().filter(i -> i.expansion() != null).map(Completion.Item::label).toList();
        check(everything.containsAll(List.of("var", "if", "for", "sout", "return")), "after a dot every postfix template is offered: " + everything);
        Completion.Item kvar = template(at("fun run() {\n    val items = listOf(1)\n    items.first().var|\n}\n"), "var");
        check(kvar.insert().equals("val first = items.first()"), "Kotlin var: " + kvar.insert());
        Completion.Item kfor = template(at("fun run() {\n    val players = listOf(1)\n    players.for|\n}\n"), "for");
        check(kfor.insert().startsWith("for (player in players) {"), "Kotlin for: " + kfor.insert());
    }

    static void expressionRanges() {
        record Case(String text, String expr) {}
        for (Case c : List.of(
                new Case("x = foo.bar(a, \"b.c\").baz.", "foo.bar(a, \"b.c\").baz"),
                new Case("return list.get(i)[2].", "list.get(i)[2]"),
                new Case("var x = new ArrayList<>().", "new ArrayList<>()"),
                new Case("call(map.keySet().", "map.keySet()"),
                new Case("val a = b?.c!!.d.", "b?.c!!.d"),
                new Case("if (\"text\".", "\"text\""),
                new Case("x = (a + b).", "(a + b)"),
                new Case("String::valueOf.", "String::valueOf"))) {
            int dot = c.text().length() - 1;
            int start = CodeTemplates.expressionStart(c.text(), dot);
            check(start >= 0 && c.text().substring(start, dot).equals(c.expr()), "expression before the dot in \"" + c.text() + "\": " + (start < 0 ? "none" : c.text().substring(start, dot)));
        }
        check(CodeTemplates.expressionStart("return.", 6) < 0, "a keyword isn't an expression");
        check(CodeTemplates.expressionStart("  .", 2) < 0, "nothing before the dot");
        check(CodeTemplates.lastName("getPlayerList()").equals("playerList") && CodeTemplates.lastName("new HashMap<String, Integer>()").equals("hashMap"), "names from calls and constructors");
        check(CodeTemplates.singular("entries").equals("entry") && CodeTemplates.singular("boxes").equals("box") && CodeTemplates.singular("players").equals("player"), "singulars");
        check(CodeTemplates.elementType("List<? extends Entity>").equals("Entity") && CodeTemplates.elementType("Map<A, B>").equals("var") && CodeTemplates.elementType("int[]").equals("int"), "element types");
        check(CodeTemplates.indentUnitOf("a\n\tb\n\tc\n").equals("\t") && CodeTemplates.indentUnitOf("a\n  b\n    c\n").equals("  "), "indent units");
    }

    static void ranking() {
        Completion.Result r = at("class A {\n    void run() {\n        sout|\n    }\n}\n");
        check(r.items().getFirst().label().equals("sout") && r.items().getFirst().expansion() != null, "an exact abbreviation comes first: " + r.items().getFirst());
        Completion.Result partial = at("class A {\n    void run() {\n        so|\n    }\n}\n");
        check(partial.items().stream().anyMatch(i -> i.label().equals("soutv") && i.expansion() != null), "abbreviations starting with what's typed are offered");
        check(at("class A {\n    void run() {\n        s|\n    }\n}\n").items().stream().noneMatch(i -> i.expansion() != null), "one letter offers no templates");
    }

    static void documentEdits() {
        CodeDocument doc = CodeDocument.of("class A {\n    void run() {\n        fori\n    }\n}");
        doc.setCaret(2, "        fori".length(), false);
        Completion.Item fori = template(at("class A {\n    void run() {\n        fori|\n    }\n}"), "fori");
        int[] start = doc.expand(fori.replace(), fori.insert(), null, -1);
        check(start[0] == 2 && start[1] == 8, "expansion starts where the abbreviation began: " + Arrays.toString(start));
        check(doc.line(2).equals("        for (int i = 0; i < ; i++) {") && doc.lineCount() == 7, "expanded text: " + doc.snapshot());
        // Type "idx" over the first INDEX, then mirror it into the other two as the editor does.
        int[] first = fori.expansion().stops().getFirst().ranges().getFirst();
        int col = 8 + first[0];
        doc.select(2, col, 2, col + 1);
        doc.type("idx");
        check(doc.line(2).equals("        for (int idx = 0; i < ; i++) {"), "typed over the stop: " + doc.line(2));
        int mirrorCol = doc.line(2).indexOf("i <");
        doc.mirror(2, mirrorCol, 1, "idx");
        int thirdCol = doc.line(2).indexOf("i++");
        doc.mirror(2, thirdCol, 1, "idx");
        check(doc.line(2).equals("        for (int idx = 0; idx < ; idx++) {"), "mirrors follow: " + doc.line(2));
        check(doc.line == 2 && doc.col == col + 3, "the caret stays after what was typed: " + doc.col);
        doc.undo();
        check(doc.line(2).equals("        for (int i = 0; i < ; i++) {"), "one undo takes back the typing and its mirrors: " + doc.line(2));
        doc.undo();
        check(doc.line(2).equals("        fori") && doc.lineCount() == 5, "the next undo takes back the expansion: " + doc.snapshot());

        CodeDocument withImport = CodeDocument.of("package p;\n\nclass A {\n    void run() {\n        x.opt\n    }\n}");
        withImport.setCaret(4, "        x.opt".length(), false);
        Completion.Item opt = template(at("package p;\n\nclass A {\n    void run() {\n        x.opt|\n    }\n}"), "opt");
        Completion.ImportEdit imp = Completion.importEdit(Syntax.Lang.JAVA, withImport.snapshot(), opt.importName());
        int[] at = withImport.expand(opt.replace(), opt.insert(), imp.text(), imp.line());
        check(withImport.snapshot().contains("import java.util.Optional;") && at[0] == 5 + (int) imp.text().chars().filter(c -> c == '\n').count(), "an import shifts the expansion down: " + withImport.snapshot());
        check(withImport.line(at[0]).equals("        Optional.ofNullable(x)"), "postfix replaced the expression: " + withImport.line(at[0]));
    }

    static void userTemplates() throws Exception {
        List<CodeTemplates.Template> parsed = CodeTemplates.parseUser("""
                [{"lang":"java","key":"logd","description":"Debug log","body":"LOG.debug(\\"$MSG$\\");$END$","variables":{"MSG":"here"}},
                 {"lang":"kotlin","key":"bad key","body":"x"},
                 {"key":"twice","postfix":true,"body":"$EXPR$ * 2"}]
                """);
        check(parsed.size() == 2 && parsed.getFirst().key().equals("logd") && parsed.get(1).postfix() && parsed.get(1).vars().containsKey("EXPR"), "user templates parse, bad keys skipped: " + parsed);
        Path dir = Files.createTempDirectory("pointbridge-templates-");
        try {
            Path file = dir.resolve("templates-code.json");
            Files.writeString(file, "[{\"key\":\"logd\",\"description\":\"Debug log\",\"body\":\"LOG.debug(\\\"$MSG$\\\");$END$\",\"variables\":{\"MSG\":\"here\"}}]");
            CodeTemplates.useUserFile(file);
            Completion.Item logd = template(at("class A {\n    void run() {\n        logd|\n    }\n}\n"), "logd");
            check(logd != null && logd.insert().equals("LOG.debug(\"here\");") && logd.detail().equals("Debug log"), "a user template is offered: " + logd);
            Files.writeString(file, "not json");
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
            check(template(at("class A {\n    void run() {\n        logd|\n    }\n}\n"), "logd") == null && template(at("class A {\n    void run() {\n        sout|\n    }\n}\n"), "sout") != null,
                    "a broken file is ignored and the built-ins stay");
        } finally {
            CodeTemplates.useUserFile(null);
            Attachments.deleteTree(dir);
        }
    }

    // ── Inline completion ─────────────────────────────────────────────────

    static void shaping() {
        check(InlineCompletion.shape("foo();<|endoftext|>junk", 4, "    ", "", List.of()).equals("foo();"), "special tokens cut the answer");
        check(InlineCompletion.shape("a();\nb();\nc();\nd();\ne();", 2, "", "", List.of()).equals("a();\nb();"), "at most maxLines lines");
        check(InlineCompletion.shape("\nb();\nc();", 1, "x();", "", List.of()).equals("\nb();"), "an answer starting on the next line keeps that line");
        check(InlineCompletion.shape("amount, true)", 4, "heal(", ")", List.of()).equals("amount, true"), "the line's closing bracket isn't repeated");
        check(InlineCompletion.shape("amount);\nmore();", 4, "heal(", ");", List.of()).equals("amount"), "mid-line answers stay on one line without the closers");
        check(InlineCompletion.shape("x", 4, "a", " + b", List.of()).isEmpty(), "no suggestion when the line continues with code");
        check(InlineCompletion.shape("return x;\n    }\n}\nextra", 4, "        ", "", List.of("    }", "}")).equals("return x;"), "stops before closing the enclosing block");
        check(InlineCompletion.shape("if (a) {\n    b();\n}", 4, "    ", "", List.of()).equals("if (a) {\n    b();\n}"), "a block it opens itself may close");
        check(InlineCompletion.shape("   \n  ", 4, "", "", List.of()).isEmpty(), "whitespace shows nothing");
        check(InlineCompletion.shape("\nrun();\nstop();", 4, "go();", "", List.of("run();", "stop();")).isEmpty(), "repeating the lines below shows nothing");
        check(InlineCompletion.shape("xy", 4, "", "", List.of()).isEmpty(), "control characters show nothing");
        check(InlineCompletion.shape("String s = \"}\";", 4, "", "", List.of()).equals("String s = \"}\";"), "braces in strings don't count");
        check(InlineCompletion.enough("a\nb\n", 2, false) && !InlineCompletion.enough("a\nb", 2, false) && InlineCompletion.enough("x)", 4, false) && InlineCompletion.enough("ab\n", 4, true),
                "enough: lines, a closed block, one line mid-line");
        check(InlineCompletion.nextWord("  foo.bar()").equals("  foo") && InlineCompletion.nextWord(".bar()").equals(".") && InlineCompletion.nextWord("\n    next").equals("\n    "), "next word");
        check(InlineCompletion.codeModels("{\"models\":[{\"name\":\"llama3:8b\"},{\"name\":\"qwen2.5-coder:7b-base\"},{\"name\":\"qwen2.5-coder:3b-base\"}]}")
                .equals(List.of("qwen2.5-coder:3b-base", "qwen2.5-coder:7b-base")), "code models, default first");
        check(InlineCompletion.label("qwen2.5-coder:7b-base").equals("Qwen 2.5 Coder 7B") && InlineCompletion.label("codestral:22b").equals("codestral:22b"), "model labels");
        check(InlineCompletion.shortLabel("qwen2.5-coder:3b-base").equals("Coder 3B") && InlineCompletion.shortLabel("codestral:22b").equals("codestral"), "short model labels");
    }

    static void requests() {
        StringBuilder big = new StringBuilder("package demo;\nimport demo.game.Player;\n\nclass Game {\n");
        for (int i = 0; i < 400; i++) big.append("    int field").append(i).append(" = ").append(i).append(";\n");
        big.append("    void tick(Player p) {\n        p.\n    }\n}\n");
        String text = big.toString();
        int cursor = text.indexOf("p.\n") + 2;
        SymbolIndex.Symbol playerType = new SymbolIndex.Symbol("Player", SymbolIndex.Kind.CLASS, null, "demo.game", null, null, List.of(), false, null, 0);
        SymbolIndex.Symbol heal = new SymbolIndex.Symbol("heal", SymbolIndex.Kind.METHOD, "Player", "demo.game", "(int amount)", "void", List.of(), false, null, 0);
        SymbolIndex.Symbol secret = new SymbolIndex.Symbol("secret", SymbolIndex.Kind.FIELD, "Player", "demo.game", null, "int", List.of(), false, null, 0, true);
        SymbolIndex.GroupView group = new SymbolIndex.GroupView(List.of(playerType), Map.of("Player", List.of(playerType)), Map.of("Player", List.of(heal, secret)), List.of(), List.of(heal, secret));
        InlineCompletion.Request r = InlineCompletion.request("m", 4, Syntax.Lang.JAVA, "src/demo/Game.java", text, cursor, group);
        check(r.prefix().startsWith("// Path: src/demo/Game.java\npackage demo;\nimport demo.game.Player;\n"), "header: path and the imports cut off by the window: " + r.prefix().substring(0, 90));
        check(r.prefix().contains("// Player: void heal(int amount)\n") && !r.prefix().contains("secret"), "related declarations without private members");
        check(r.prefix().endsWith("        p.") && r.suffix().startsWith("\n    }"), "prefix ends and suffix starts at the caret");
        check(r.prefix().length() < InlineCompletion.PREFIX_CHARS + 400 && r.lineBefore().equals("        p.") && r.lineSuffix().isEmpty() && r.nextLines().getFirst().equals("    }"), "windows and the caret's line");
        Map<String, Object> body = InlineCompletion.body(r);
        check(body.get("suffix").equals(r.suffix()) && Boolean.TRUE.equals(body.get("stream")) && "10m".equals(body.get("keep_alive")), "fill-in-the-middle, streamed, kept loaded 10 minutes");
        check(Json.str(Json.parse(Json.write(body)), "model").equals("m"), "the body serializes");
        check(InlineCompletion.relative(Path.of("/p"), Path.of("/p/src/A.java")).equals("src/A.java") && InlineCompletion.relative(Path.of("/p"), Path.of("/q/B.java")).equals("B.java"), "relative paths");
    }

    /** A transport that records requests and lets the test answer them. */
    static final class FakeTransport implements InlineCompletion.Transport {
        final List<InlineCompletion.Request> requests = new ArrayList<>();
        final List<InlineCompletion.Call> calls = new ArrayList<>();
        final List<java.util.function.Consumer<String>> done = new ArrayList<>(), partial = new ArrayList<>();

        public InlineCompletion.Call start(InlineCompletion.Request request, java.util.function.Consumer<String> p, java.util.function.Consumer<String> d, java.util.function.Consumer<String> failed) {
            requests.add(request);
            InlineCompletion.Call call = new InlineCompletion.Call();
            calls.add(call);
            partial.add(p);
            done.add(d);
            return call;
        }
    }

    static void controller() {
        FakeTransport fake = new FakeTransport();
        int[] changes = {0};
        InlineCompletion.Controller c = new InlineCompletion.Controller(fake, Runnable::run, () -> changes[0]++);
        InlineCompletion.Request request = new InlineCompletion.Request("m", "p", "", 4, "    ", "", List.of());
        InlineCompletion.Anchor a1 = new InlineCompletion.Anchor(1, 5, 3, 4);
        c.edited(a1, 10.0, true);
        check(c.tick(a1, 10.1, true, () -> request) == 10.0 + InlineCompletion.DEBOUNCE && fake.requests.isEmpty(), "nothing is sent before the pause");
        InlineCompletion.Anchor a2 = new InlineCompletion.Anchor(1, 6, 3, 5);
        c.edited(a2, 10.15, true);
        check(c.tick(a2, 10.3, true, () -> request) > 10.3 && fake.requests.isEmpty(), "typing again restarts the pause");
        check(c.tick(a2, 10.36, true, () -> request) == -1 && fake.requests.size() == 1 && c.working(), "sent once the pause passed");
        fake.partial.getFirst().accept("foo(");
        check(c.suggestion() == null, "a partial line isn't shown");
        fake.partial.getFirst().accept("foo();\nbar");
        check(c.suggestion() != null && c.suggestion().text().equals("foo();"), "a complete first line shows while the rest streams");
        fake.done.getFirst().accept("foo();\nbar();");
        check(c.suggestion().text().equals("foo();\nbar();") && !c.working() && changes[0] >= 2, "the finished answer replaces it");

        // A keystroke while an answer streams cancels it; its late answer is ignored.
        InlineCompletion.Anchor a3 = new InlineCompletion.Anchor(1, 7, 3, 6);
        c.edited(a3, 11.0, true);
        c.tick(a3, 11.3, true, () -> request);
        InlineCompletion.Call inFlight = fake.calls.getLast();
        c.edited(new InlineCompletion.Anchor(1, 8, 3, 7), 11.35, true);
        check(inFlight.cancelled() && c.suggestion() == null, "an edit cancels the request and hides the suggestion");
        fake.done.getLast().accept("late();");
        check(c.suggestion() == null, "a cancelled answer never shows");

        // The caret moving (or the editor losing focus) hides it and asks nothing.
        InlineCompletion.Anchor a4 = new InlineCompletion.Anchor(1, 8, 3, 7);
        c.tick(a4, 11.6, true, () -> request);
        fake.done.getLast().accept("x = 1;");
        check(c.suggestion() != null, "shown at its anchor");
        c.tick(new InlineCompletion.Anchor(1, 8, 4, 0), 11.7, true, () -> request);
        check(c.suggestion() == null, "a caret move hides it");
        c.edited(a4, 12.0, true);
        int before = fake.requests.size();
        c.tick(a4, 12.3, false, () -> request);
        check(fake.requests.size() == before && !c.due(), "not sent while not allowed (unfocused, popup open)");

        // Accepting.
        c.show(new InlineCompletion.Suggestion(a4, "player.heal(4);"));
        String word = c.acceptWord(w -> new InlineCompletion.Anchor(1, 9, 3, 7 + w.length()));
        check(word.equals("player") && c.suggestion().text().equals(".heal(4);") && c.suggestion().at().col() == 13, "a word at a time, the rest stays at the new caret");
        check(c.acceptAll().equals(".heal(4);") && c.suggestion() == null, "Tab takes the rest");
        check(c.acceptAll() == null, "nothing left to accept");
    }

    /** The Ollama transport against a local stand-in: request body, streaming, stopping early, cancelling. */
    static void transport() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> received = new AtomicReference<>();
        AtomicBoolean clientGone = new AtomicBoolean();
        CountDownLatch slowStarted = new CountDownLatch(1);
        server.createContext("/api/generate", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.set(body);
            ex.getResponseHeaders().set("Content-Type", "application/x-ndjson");
            ex.sendResponseHeaders(200, 0);
            boolean slow = body.contains("\"slow\"");
            try (OutputStream out = ex.getResponseBody()) {
                String[] pieces = {"int ", "a = 1;\n", "int b = 2;\n", "int c = 3;\n", "int d = 4;\n", "int e = 5;\n"};
                for (int i = 0; i < (slow ? 200 : pieces.length); i++) {
                    String piece = slow ? "x" : pieces[i];
                    out.write(("{\"response\":" + Conversations.quote(piece) + ",\"done\":false}\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    if (slow) { slowStarted.countDown(); Thread.sleep(50); }
                }
                out.write("{\"response\":\"\",\"done\":true}\n".getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                clientGone.set(true);
            }
        });
        server.createContext("/api/tags", ex -> {
            byte[] b = "{\"models\":[{\"name\":\"qwen2.5-coder:3b-base\"},{\"name\":\"nomic-embed-text\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            InlineCompletion.Transport t = InlineCompletion.ollama(base);
            List<String> partials = new CopyOnWriteArrayList<>();
            AtomicReference<String> finished = new AtomicReference<>();
            CountDownLatch doneLatch = new CountDownLatch(1);
            InlineCompletion.Request request = new InlineCompletion.Request("qwen2.5-coder:3b-base", "class A {\n    ", "\n}", 2, "    ", "", List.of());
            t.start(request, partials::add, text -> { finished.set(text); doneLatch.countDown(); }, err -> { finished.set("ERROR " + err); doneLatch.countDown(); });
            check(doneLatch.await(10, TimeUnit.SECONDS), "the answer finishes");
            Object sent = Json.parse(received.get());
            check("class A {\n    ".equals(Json.str(sent, "prompt")) && "\n}".equals(Json.str(sent, "suffix")) && Json.bool(sent, "stream"), "prompt and suffix sent for fill in the middle: " + received.get());
            check(finished.get().equals("int a = 1;\nint b = 2;\n"), "reading stops once there are enough lines: " + finished.get());
            check(!partials.isEmpty(), "partial answers arrive while streaming");

            CountDownLatch never = new CountDownLatch(1);
            InlineCompletion.Call call = t.start(new InlineCompletion.Request("slow", "p", "", 4, "", "", List.of()), s -> { }, s -> never.countDown(), e -> never.countDown());
            check(slowStarted.await(5, TimeUnit.SECONDS), "the slow answer started");
            call.cancel();
            long deadline = System.currentTimeMillis() + 5000;
            while (!clientGone.get() && System.currentTimeMillis() < deadline) Thread.sleep(20);
            check(clientGone.get(), "cancelling closes the stream, so the server stops generating");
            check(!never.await(300, TimeUnit.MILLISECONDS), "a cancelled call reports nothing");

            CountDownLatch checked = new CountDownLatch(1);
            InlineCompletion.refresh(1e9, 0, base, checked::countDown);
            check(checked.await(5, TimeUnit.SECONDS) && InlineCompletion.reachable() && InlineCompletion.models().equals(List.of("qwen2.5-coder:3b-base")), "models from /api/tags: " + InlineCompletion.models());
            CountDownLatch offline = new CountDownLatch(1);
            InlineCompletion.refresh(2e9, 0, "http://127.0.0.1:1", offline::countDown);
            check(offline.await(5, TimeUnit.SECONDS) && !InlineCompletion.reachable() && InlineCompletion.models().isEmpty(), "an unreachable server clears the models");
        } finally {
            server.stop(0);
        }
    }
}
