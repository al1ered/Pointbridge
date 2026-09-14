import java.nio.file.*;
import java.util.*;

/**
 * The symbol index and the completion engine on small synthetic sources: declarations per language, receiver types
 * through locals, fields, calls, this/super and class names, visibility, imports, JDK members, matching and ranking.
 */
public class CompletionTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        matching();
        chains();
        accepting();
        javaParsing();
        kotlinParsing();
        otherLanguages();
        Path root = Files.createTempDirectory("pointbridge-completion-");
        try {
            project(root);
            SymbolIndex index = new SymbolIndex(root);
            index.refresh();
            Completion.JdkIndex.buildNow();
            javaCompletion(index, root);
            kotlinCompletion(index, root);
            refresh(index, root);
            sourceRoots(root);
        } finally {
            Attachments.deleteTree(root);
        }
        System.out.println("CompletionTests passed");
    }

    static void matching() {
        check(Completion.matchScore("get", "getName") == 60, "same-case prefix");
        check(Completion.matchScore("GET", "getName") == 40, "any-case prefix");
        check(Completion.matchScore("gN", "getName") == 15, "camel humps");
        check(Completion.matchScore("gna", "getName") == 15, "lower-case humps");
        check(Completion.matchScore("sN", "set_name") == 15, "humps after underscore");
        check(Completion.matchScore("xyz", "getName") < 0, "no match");
        check(Completion.matchScore("", "anything") == 0, "empty prefix matches");
        check(Completion.simple("java.util.List<String>[]").equals("List"), "simple type name");
        check(Completion.offsetOf("ab\ncd\nef", 1, 1) == 4, "line/col to offset");
        check(Completion.offsetOf("ab\ncd", 1, 99) == 5, "col clamped to line end");
    }

    /** Import placement and the editor's accept step (one undo step, caret inside the call, import above). */
    static void accepting() {
        List<String> java = List.of("package demo;", "", "import java.util.List;", "", "class A {", "  void f() { Pla }", "}");
        check(Completion.importEdit(Syntax.Lang.JAVA, java, "demo.game.Player").equals(new Completion.ImportEdit(3, "import demo.game.Player;")), "after the last import");
        check(Completion.importEdit(Syntax.Lang.JAVA, java, "java.util.List") == null, "already imported");
        check(Completion.importEdit(Syntax.Lang.JAVA, List.of("package demo;", "class A {}"), "x.Y").equals(new Completion.ImportEdit(1, "\nimport x.Y;")), "after the package line");
        check(Completion.importEdit(Syntax.Lang.KOTLIN, List.of("fun main() {}"), "x.Y").equals(new Completion.ImportEdit(0, "import x.Y")), "Kotlin at the top, no semicolon");

        CodeDocument doc = CodeDocument.of(String.join("\n", java));
        doc.setCaret(5, "  void f() { Pla".length(), false);
        Completion.ImportEdit imp = Completion.importEdit(Syntax.Lang.JAVA, doc.snapshot(), "demo.game.Player");
        doc.complete(3, "Player", -1, imp.text(), imp.line());
        check(doc.line(3).equals("import demo.game.Player;") && doc.line(6).equals("  void f() { Player }"), "import and name inserted: " + doc.snapshot());
        check(doc.line == 6 && doc.col == "  void f() { Player".length(), "caret after the name");
        doc.undo();
        check(doc.snapshot().equals(java), "one undo step restores everything: " + doc.snapshot());

        CodeDocument call = CodeDocument.of("x.tel");
        call.setCaret(0, 5, false);
        call.complete(3, "teleport()", 9, null, -1);
        check(call.line(0).equals("x.teleport()") && call.col == 11, "caret inside the parentheses: " + call.col);
    }

    static void chains() {
        check(Completion.chain("foo.bar().baz").equals(List.of("foo", "bar()", "baz")), "chain with a call: " + Completion.chain("foo.bar().baz"));
        check(Completion.chain("  x = list.get(i, (j)).inner").equals(List.of("list", "get()", "inner")), "call arguments dropped");
        check(Completion.chain("a?.b!!.c").equals(List.of("a", "b", "c")), "Kotlin safe calls: " + Completion.chain("a?.b!!.c"));
        check(Completion.chain("(Foo) bar").equals(List.of("bar")), "a cast ends the chain");
        check(Completion.chain("arr[0]").isEmpty(), "an index isn't a receiver");
    }

    static SymbolIndex.Symbol find(List<SymbolIndex.Symbol> list, String name) {
        return list.stream().filter(s -> s.name().equals(name)).findFirst().orElse(null);
    }

    static void javaParsing() {
        String src = """
                package com.example;
                import java.util.List;
                import java.util.concurrent.*;
                @Deprecated
                public abstract class Shape<T extends Comparable<T>> extends Base implements Drawable, java.io.Serializable {
                    public static final int SIDES = 4;
                    protected double width, height = 2;
                    private final List<String> tags = List.of("a", "b");
                    // void notAMethod() {}
                    /* int alsoNot; */
                    String label = "class Fake { void nope() {} }";
                    public Shape(double w) { this.width = w; }
                    public abstract double area();
                    @Override public <R> R map(java.util.function.Function<Shape<T>, R> f, int times) throws Exception { int local = 3; return null; }
                    static Shape<?> unit() { return null; }
                    private record Point(int x, int y) {}
                    enum Kind { ROUND, SQUARE("s"), OTHER; Kind() {} Kind(String s) {} String code() { return ""; } }
                    Runnable r = new Runnable() { public void run() {} };
                    int afterAnonymous;
                }
                interface Drawable { void draw(); }
                """;
        SymbolIndex.Parsed p = SymbolIndex.parse(SymbolIndex.Family.JAVA, Path.of("Shape.java"), src);
        check("com.example".equals(p.pkg()), "package");
        check(p.imports().equals(List.of("java.util.List", "java.util.concurrent.*")), "imports: " + p.imports());
        SymbolIndex.Symbol shape = find(p.symbols(), "Shape");
        check(shape != null && shape.kind() == SymbolIndex.Kind.CLASS && shape.supers().equals(List.of("Base", "Drawable", "Serializable")), "class with supers: " + shape);
        check(find(p.symbols(), "SIDES").kind() == SymbolIndex.Kind.CONSTANT, "static final constant");
        check(find(p.symbols(), "width") != null && find(p.symbols(), "height") != null && "double".equals(find(p.symbols(), "height").type()), "multiple declarators");
        check(find(p.symbols(), "tags").isPrivate() && "List<String>".equals(find(p.symbols(), "tags").type()), "private generic field");
        check(find(p.symbols(), "notAMethod") == null && find(p.symbols(), "alsoNot") == null && find(p.symbols(), "Fake") == null, "comments and strings skipped");
        check(find(p.symbols(), "area").kind() == SymbolIndex.Kind.METHOD && "double".equals(find(p.symbols(), "area").type()), "abstract method");
        SymbolIndex.Symbol map = find(p.symbols(), "map");
        check(map != null && "R".equals(map.type()) && map.params().startsWith("(java.util.function.Function<Shape<T>, R> f, int times"), "generic method: " + map);
        check(find(p.symbols(), "unit").isStatic(), "static method");
        check(p.symbols().stream().noneMatch(s -> s.name().equals("Shape") && s.kind() == SymbolIndex.Kind.METHOD), "constructors aren't methods");
        SymbolIndex.Symbol point = find(p.symbols(), "Point");
        check(point != null && point.kind() == SymbolIndex.Kind.CLASS && "Shape".equals(point.container()), "nested record: " + point);
        check(p.symbols().stream().anyMatch(s -> s.name().equals("x") && s.kind() == SymbolIndex.Kind.METHOD && "Point".equals(s.container())), "record accessor");
        check(find(p.symbols(), "ROUND").kind() == SymbolIndex.Kind.CONSTANT && find(p.symbols(), "SQUARE") != null && find(p.symbols(), "OTHER") != null, "enum constants");
        check("Kind".equals(find(p.symbols(), "code").container()), "enum method");
        check(find(p.symbols(), "run") == null || !"Shape".equals(find(p.symbols(), "run").container()), "anonymous class members aren't the outer type's");
        check(find(p.symbols(), "afterAnonymous") != null && "Shape".equals(find(p.symbols(), "afterAnonymous").container()), "fields after an anonymous class");
        check(find(p.symbols(), "draw") != null && "Drawable".equals(find(p.symbols(), "draw").container()), "interface method");
        check(p.locals().stream().anyMatch(l -> l.name().equals("local") && "int".equals(l.type())), "local variable");
        check(p.locals().stream().anyMatch(l -> l.name().equals("times") && "int".equals(l.type())), "parameter");
        check(p.types().stream().anyMatch(r -> r.name().equals("Shape")), "type body range");

        // Half-typed code still parses what's there.
        SymbolIndex.Parsed broken = SymbolIndex.parse(SymbolIndex.Family.JAVA, Path.of("B.java"), "class B {\n  int ready;\n  void go() {\n    foo.\n");
        check(find(broken.symbols(), "ready") != null && find(broken.symbols(), "go") != null, "unclosed class");
        check(broken.types().getFirst().end() == "class B {\n  int ready;\n  void go() {\n    foo.\n".length(), "unclosed range runs to the end");
        // A name being typed on its own line isn't glued onto the next member's type.
        SymbolIndex.Parsed typing = SymbolIndex.parse(SymbolIndex.Family.JAVA, Path.of("P.java"),
                "class P {\n  P(String n) {}\n  getH\n  public int getHealth() { return 1; }\n  getN\n  private static String name = \"\";\n  getX\n  public P(int x) {}\n}\n");
        check("int".equals(find(typing.symbols(), "getHealth").type()), "method type after an unfinished line: " + find(typing.symbols(), "getHealth"));
        SymbolIndex.Symbol typedName = find(typing.symbols(), "name");
        check(typedName != null && "String".equals(typedName.type()) && typedName.isStatic() && typedName.isPrivate(), "field after an unfinished line: " + typedName);
        check(typing.symbols().stream().noneMatch(s -> s.name().equals("P") && s.kind() == SymbolIndex.Kind.METHOD), "constructor after an unfinished line");
    }

    static void kotlinParsing() {
        String src = """
                package com.example.util

                import com.example.game.Player as P

                const val VERSION = "1.0"
                private val cache = HashMap<String, Int>()
                fun shout(text: String): String = text.uppercase()
                fun String.twice(): String = this + this

                data class Greeting(val message: String, var count: Int = 0, note: String) : Base(), Comparable<Greeting> {
                    val loud: String get() = message
                    private fun secret() {}
                    fun repeat(times: Int): List<String> { val result = mutableListOf<String>(); return result }
                    companion object { fun of(p: P) = Greeting(p.name, 0, "") }
                }
                enum class Color { RED, GREEN }
                object Registry { val players = mutableListOf<String>() }
                class NoBody(val id: Long)
                interface Named { val name: String }
                """;
        SymbolIndex.Parsed p = SymbolIndex.parse(SymbolIndex.Family.KOTLIN, Path.of("Text.kt"), src);
        check("com.example.util".equals(p.pkg()), "kotlin package");
        check(find(p.symbols(), "VERSION").kind() == SymbolIndex.Kind.CONSTANT, "const val");
        check(find(p.symbols(), "cache").isPrivate(), "private top-level property");
        check(find(p.symbols(), "shout").kind() == SymbolIndex.Kind.FUNCTION && "String".equals(find(p.symbols(), "shout").type()), "top-level function");
        check(find(p.symbols(), "twice") != null, "extension function");
        SymbolIndex.Symbol greeting = find(p.symbols(), "Greeting");
        check(greeting != null && greeting.supers().equals(List.of("Base", "Comparable")), "data class supers: " + greeting);
        check("Greeting".equals(find(p.symbols(), "message").container()) && "Int".equals(find(p.symbols(), "count").type()), "constructor properties");
        check(find(p.symbols(), "note") == null, "plain constructor parameters aren't properties");
        check("String".equals(find(p.symbols(), "loud").type()), "property with a getter keeps its type");
        check(find(p.symbols(), "secret").isPrivate(), "private member function");
        check(find(p.symbols(), "Companion") != null && "Companion".equals(find(p.symbols(), "of").container()), "companion object");
        check(find(p.symbols(), "Color").kind() == SymbolIndex.Kind.ENUM, "enum class");
        check(find(p.symbols(), "Registry") != null && "Registry".equals(find(p.symbols(), "players").container()), "object");
        check(find(p.symbols(), "NoBody") != null && "NoBody".equals(find(p.symbols(), "id").container()), "class without a body");
        check(find(p.symbols(), "Named").kind() == SymbolIndex.Kind.INTERFACE, "interface");
        check(p.locals().stream().anyMatch(l -> l.name().equals("result")), "local val");
        check(p.locals().stream().anyMatch(l -> l.name().equals("times") && "Int".equals(l.type())), "function parameter");
    }

    static void otherLanguages() {
        SymbolIndex.Parsed ts = SymbolIndex.parse(SymbolIndex.Family.JS, Path.of("cart.ts"), """
                export class Cart extends Base {
                  items: string[] = [];
                  static empty(): Cart { return new Cart(); }
                  async add(item: string, qty = 1): Promise<void> {}
                }
                export function total(cart: Cart): number { return 0; }
                const format = (n) => `${n}`;
                let count = 0;
                interface Line { sku: string }
                type Id = string;
                """);
        check(find(ts.symbols(), "Cart").supers().equals(List.of("Base")), "ts class");
        check("Cart".equals(find(ts.symbols(), "add").container()) && find(ts.symbols(), "empty").isStatic(), "ts methods");
        check(find(ts.symbols(), "items").kind() == SymbolIndex.Kind.FIELD, "ts field");
        check(find(ts.symbols(), "total").kind() == SymbolIndex.Kind.FUNCTION && find(ts.symbols(), "format").kind() == SymbolIndex.Kind.FUNCTION, "functions and arrows");
        check(find(ts.symbols(), "count").kind() == SymbolIndex.Kind.VARIABLE, "top-level variable");
        check(find(ts.symbols(), "Line") != null && find(ts.symbols(), "Id") != null, "interface and type alias");

        SymbolIndex.Parsed py = SymbolIndex.parse(SymbolIndex.Family.PYTHON, Path.of("bank.py"), """
                import os
                from collections import OrderedDict as OD
                RATE = 0.1

                class Account(models.Model):
                    kind = "basic"
                    def __init__(self, owner, balance: int = 0):
                        self.owner = owner
                        self.balance: int = balance
                        '''
                        def not_real(self): pass
                        '''

                    def deposit(self, amount) -> int:
                        total = amount
                        return total

                def open_account(name):
                    acct = Account(name)
                    return acct
                """);
        check(find(py.symbols(), "Account").supers().equals(List.of("Model")), "python class supers");
        check("Account".equals(find(py.symbols(), "deposit").container()) && "int".equals(find(py.symbols(), "deposit").type()), "python method");
        check("(amount)".equals(find(py.symbols(), "deposit").params()), "self left out of parameters: " + find(py.symbols(), "deposit").params());
        check(find(py.symbols(), "owner") != null && "int".equals(find(py.symbols(), "balance").type()), "self fields");
        check(find(py.symbols(), "not_real") == null, "docstrings skipped");
        check(find(py.symbols(), "open_account").kind() == SymbolIndex.Kind.FUNCTION && find(py.symbols(), "RATE").kind() == SymbolIndex.Kind.CONSTANT, "module level");
        check(py.locals().stream().anyMatch(l -> l.name().equals("acct") && "Account".equals(l.type())), "local from a constructor call");
        check(py.imports().contains("os") && py.imports().contains("collections.OrderedDict"), "python imports: " + py.imports());
    }

    static void project(Path root) throws Exception {
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'demo'\n");
        Path java = Files.createDirectories(root.resolve("src/main/java/com/example/game"));
        Files.writeString(java.resolve("Entity.java"), """
                package com.example.game;
                public abstract class Entity {
                    protected double x;
                    public void teleport(double x, double y) {}
                    public Entity target() { return this; }
                }
                """);
        Files.writeString(java.resolve("Player.java"), """
                package com.example.game;
                import java.util.List;
                public class Player extends Entity {
                    public static final int MAX = 20;
                    private int secret;
                    private List<String> tags;
                    public String getName() { return ""; }
                    public Inventory inventory() { return null; }
                    public static Player create(String name) { return null; }
                    void useSecret() { this.secret++; }
                }
                """);
        Files.writeString(java.resolve("Inventory.java"), """
                package com.example.game;
                public record Inventory(int size) { public boolean isFull() { return false; } }
                """);
        Path kotlin = Files.createDirectories(root.resolve("src/main/kotlin/com/example/util"));
        Files.writeString(kotlin.resolve("Text.kt"), """
                package com.example.util
                fun shout(text: String): String = text
                data class Greeting(val message: String) { fun repeat(times: Int): String = message }
                """);
        // Outside the source folders: never indexed.
        Files.createDirectories(root.resolve("backups/old"));
        Files.writeString(root.resolve("backups/old/Ghost.java"), "package x; public class Ghost {}\n");
        Files.writeString(root.resolve("Loose.java"), "public class Loose {}\n");
    }

    static List<String> labels(Completion.Result r) { return r.items().stream().map(Completion.Item::label).toList(); }

    static Completion.Result at(SymbolIndex index, Path file, String textWithBar) {
        int bar = textWithBar.indexOf('|');
        String text = textWithBar.substring(0, bar) + textWithBar.substring(bar + 1);
        String before = text.substring(0, bar);
        int line = (int) before.chars().filter(ch -> ch == '\n').count();
        int col = bar - (before.lastIndexOf('\n') + 1);
        return Completion.complete(index, Syntax.detect(file.getFileName().toString()), file, text, line, col);
    }

    static void javaCompletion(SymbolIndex index, Path root) {
        Path game = root.resolve("src/main/java/com/example/game/Game.java");
        Path hud = root.resolve("src/main/java/com/example/ui/Hud.java");

        List<String> onParam = labels(at(index, game, "package com.example.game;\nclass Game { void t(Player p) { p.| } }"));
        check(onParam.containsAll(List.of("getName()", "inventory()", "teleport(double x, double y)", "x")), "own and inherited members: " + onParam);
        check(!onParam.contains("secret") && !onParam.contains("tags"), "private members hidden outside: " + onParam);
        check(onParam.indexOf("getName()") < onParam.indexOf("create(String name)") || !onParam.contains("create(String name)"), "statics rank after instance members");

        List<String> onCall = labels(at(index, game, "package com.example.game;\nclass Game { void t(Player p) { p.inventory().| } }"));
        check(onCall.contains("isFull()") && onCall.contains("size()"), "through a call's return type: " + onCall);

        List<String> onLocal = labels(at(index, game, "package com.example.game;\nclass Game { void t() { Player other = Player.create(\"x\");\n other.getN| } }"));
        check(onLocal.getFirst().equals("getName()"), "local variable's type, prefix: " + onLocal);

        List<String> onClass = labels(at(index, game, "package com.example.game;\nclass Game { void t() { Player.| } }"));
        check(onClass.contains("create(String name)") && onClass.contains("MAX") && !onClass.contains("getName()"), "statics on a class name: " + onClass);

        List<String> onThis = labels(at(index, root.resolve("src/main/java/com/example/game/Player.java"),
                "package com.example.game;\npublic class Player extends Entity {\n private int secret;\n void f() { this.| }\n}"));
        check(onThis.contains("secret") && onThis.contains("teleport(double x, double y)"), "this: own privates and inherited: " + onThis);

        Completion.Result imp = at(index, hud, "package com.example.ui;\nclass Hud { void d() { Pla| } }");
        Completion.Item player = imp.items().stream().filter(i -> i.label().equals("Player")).findFirst().orElse(null);
        check(player != null && "com.example.game.Player".equals(player.importName()), "import suggested for another package: " + imp.items());
        Completion.Result imported = at(index, hud, "package com.example.ui;\nimport com.example.game.Player;\nclass Hud { void d() { Pla| } }");
        check(imported.items().stream().filter(i -> i.label().equals("Player")).allMatch(i -> i.importName() == null), "no import when already imported");

        List<String> jdk = labels(at(index, game, "class Game { void t(String s) { s.subs| } }"));
        check(jdk.contains("substring(int)") && jdk.contains("substring(int, int)"), "JDK members: " + jdk);
        Completion.Result list = at(index, game, "import java.util.*;\nclass Game { void t() { List<String> names = new ArrayList<>(); names.ad| } }");
        check(labels(list).contains("add(Object)"), "JDK interface members through a generic local: " + labels(list));
        Completion.Result jdkType = at(index, hud, "class Hud { void d() { ArrayL| } }");
        check(jdkType.items().stream().anyMatch(i -> i.label().equals("ArrayList") && "java.util.ArrayList".equals(i.importName())), "JDK class with its import: " + jdkType.items());

        Completion.Result call = at(index, game, "package com.example.game;\nclass Game { void t(Player p) { p.telep| } }");
        Completion.Item teleport = call.items().getFirst();
        check(teleport.insert().equals("teleport()") && teleport.caret() == 9, "call insert and caret: " + teleport);
        Completion.Item parenFollows = at(index, game, "package com.example.game;\nclass Game { void t(Player p) { p.telep|(1, 2) } }").items().getFirst();
        check(parenFollows.insert().equals("teleport") && parenFollows.caret() == -1, "no parentheses when one follows");

        List<String> keywords = labels(at(index, game, "class Game { void t() { ret| } }"));
        check(keywords.contains("return"), "keywords: " + keywords);
        List<String> words = labels(at(index, game, "class Game { void t() { // wobbleCount\n wob| } }"));
        check(words.contains("wobbleCount"), "words from the text: " + words);
        check(!labels(at(index, game, "class Game { void t() { zzq| } }")).contains("zzq"), "the word being typed isn't suggested");

        List<String> unknown = labels(at(index, game, "class Game { void t() { mc.player.tick(); mc.getWindow().x(); mc.| } }"));
        check(unknown.contains("player") && unknown.contains("getWindow()"), "members the file uses on an unknown receiver: " + unknown);

        check(labels(at(index, game, "class Game { void t() { Gho| } }")).stream().noneMatch(l -> l.equals("Ghost")), "backups aren't indexed");
    }

    static void kotlinCompletion(SymbolIndex index, Path root) {
        Path main = root.resolve("src/main/kotlin/com/example/util/Main.kt");
        List<String> onVal = labels(at(index, main, "package com.example.util\nfun main() {\n val g = Greeting(\"hi\")\n g.| \n}"));
        check(onVal.contains("message") && onVal.contains("repeat(times: Int)"), "Kotlin val from a constructor call: " + onVal);
        List<String> top = labels(at(index, main, "package com.example.util\nfun main() { sho| }"));
        check(top.getFirst().equals("shout(text: String)"), "top-level function: " + top);
        // Kotlin sees Java classes too.
        List<String> javaFromKotlin = labels(at(index, main, "package com.example.util\nimport com.example.game.Player\nfun f(p: Player) { p.getN| }"));
        check(javaFromKotlin.contains("getName()"), "Java members from Kotlin: " + javaFromKotlin);
    }

    static void refresh(SymbolIndex index, Path root) throws Exception {
        Path extra = root.resolve("src/main/java/com/example/game/Extra.java");
        Files.writeString(extra, "package com.example.game;\npublic class Extra { public void shiny() {} }\n");
        index.fileChanged(extra);
        check(index.view().group(SymbolIndex.Group.JVM).typesByName().containsKey("Extra"), "fileChanged adds a new file");
        Files.delete(extra);
        index.refresh();
        check(!index.view().group(SymbolIndex.Group.JVM).typesByName().containsKey("Extra"), "refresh drops deleted files");
        // The unsaved buffer wins over the indexed copy of the same file.
        Path player = root.resolve("src/main/java/com/example/game/Player.java");
        List<String> buffer = labels(at(index, root.resolve("src/main/java/com/example/game/Game.java"), "package com.example.game;\nclass Game { void t(Player p) { p.bran| } }"));
        check(!buffer.contains("brandNew()"), "not there before");
        String edited = Files.readString(player).replace("void useSecret()", "public void brandNew() {}\n    void useSecret()");
        Completion.Result inPlayer = Completion.complete(index, Syntax.Lang.JAVA, player, edited + "\nclass Probe { void t(Player p) { p.bran }}", edited.split("\n", -1).length, "class Probe { void t(Player p) { p.bran".length());
        check(labels(inPlayer).contains("brandNew()"), "unsaved declarations are used: " + labels(inPlayer));
    }

    static void sourceRoots(Path root) {
        List<Path> roots = SymbolIndex.sourceRoots(root);
        check(roots.contains(root.resolve("src")) && roots.stream().noneMatch(p -> p.endsWith("backups")), "gradle source roots: " + roots);
        check(SymbolIndex.skipDir("node_modules") && SymbolIndex.skipDir(".git") && !SymbolIndex.skipDir("main"), "skipped folders");
    }
}
