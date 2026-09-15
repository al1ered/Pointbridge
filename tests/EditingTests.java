import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/**
 * Editing from the phone (REMOTE.md, Editing): hashes and line endings in /v1/file, saving with conflict checks,
 * force and atomic writes, creating files, the path rules, and /v1/complete end to end.
 */
public class EditingTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        fileEdits();
        atomicity();
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            Path root = Files.createTempDirectory("pointbridge-editing-");
            try {
                rig.ui(() -> { rig.app.repo = root.toString(); return null; });
                reads(rig, root);
                saves(rig, root);
                creates(rig, root);
                completes(rig, root);
                learnCompletes(rig);
                inlineCompletes(rig, root);
            } finally {
                Attachments.deleteTree(root);
            }
        }
        System.out.println("EditingTests passed");
    }

    static void fileEdits() {
        check(FileEdits.lineEnding("a\r\nb\r\nc\n").equals("\r\n"), "mostly CRLF");
        check(FileEdits.lineEnding("a\nb\r\nc\n").equals("\n"), "mostly LF");
        check(FileEdits.lineEnding("no breaks").equals("\n"), "no breaks default to LF");
        check(FileEdits.sha256("abc".getBytes(StandardCharsets.UTF_8)).equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), "sha-256 of abc");
        byte[] withBom = FileEdits.encode("x", true);
        check(withBom.length == 4 && FileEdits.hasBom(withBom), "BOM kept");
        check(!FileEdits.hasBom(FileEdits.encode("x", false)), "no BOM added");
    }

    /** A write that fails before the move leaves the old file whole and no temporary file behind. */
    static void atomicity() throws IOException {
        Path dir = Files.createTempDirectory("pointbridge-atomic-");
        try {
            Path file = dir.resolve("Keep.java");
            Files.writeString(file, "old content\n");
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-x---"));
            try {
                FileEdits.writeAtomically(file, "new content\n".getBytes(StandardCharsets.UTF_8), temp -> { throw new IOException("disk full"); });
                check(false, "the failing write throws");
            } catch (IOException expected) {
                check(expected.getMessage().equals("disk full"), "the failure surfaces");
            }
            check(Files.readString(file).equals("old content\n"), "old content survives a failed write");
            try (var list = Files.list(dir)) { check(list.count() == 1, "no temporary file left behind"); }
            FileEdits.writeAtomically(file, "new content\n".getBytes(StandardCharsets.UTF_8));
            check(Files.readString(file).equals("new content\n"), "a good write replaces the content");
            check(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)).equals("rwxr-x---"), "permissions kept");
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    static void reads(RemoteTests.Rig rig, Path root) throws Exception {
        Files.writeString(root.resolve("Crlf.java"), "class A {\r\n}\r\n");
        Map<String, Object> f = rig.json(rig.get("/v1/file?path=Crlf.java"));
        check("\r\n".equals(f.get("eol")), "eol is CRLF: " + f.get("eol"));
        check(Boolean.TRUE.equals(f.get("finalNewline")) && Boolean.TRUE.equals(f.get("editable")), "final newline and editable");
        check(FileEdits.sha256(Files.readAllBytes(root.resolve("Crlf.java"))).equals(f.get("hash")), "hash of the bytes");
        @SuppressWarnings("unchecked") List<Object> lines = (List<Object>) f.get("lines");
        check(String.join("\r\n", lines.stream().map(String::valueOf).toList()).equals("class A {\r\n}\r\n"), "lines joined with eol rebuild the text");
        Files.write(root.resolve("blob.bin"), new byte[]{1, 0, 2});
        Map<String, Object> bin = rig.json(rig.get("/v1/file?path=blob.bin"));
        check(Boolean.FALSE.equals(bin.get("editable")) && bin.get("hash") != null, "binary: not editable, still hashed");
    }

    static void saves(RemoteTests.Rig rig, Path root) throws Exception {
        Path file = root.resolve("Crlf.java");
        String hash = FileEdits.sha256(Files.readAllBytes(file));
        // A save with the current hash writes exactly the text (CRLF round trip).
        Map<String, Object> ok = rig.json(rig.post("/v1/file/save", "{\"path\":\"Crlf.java\",\"text\":" + Conversations.quote("class A {\r\n  int x;\r\n}\r\n") + ",\"hash\":\"" + hash + "\"}"));
        check(Boolean.TRUE.equals(ok.get("ok")), "save answers ok: " + ok);
        check(Files.readString(file).equals("class A {\r\n  int x;\r\n}\r\n"), "CRLF text written exactly");
        String saved = String.valueOf(Json.str(ok, "data", "hash"));
        check(saved.equals(FileEdits.sha256(Files.readAllBytes(file))), "answered hash matches the file");

        // The stale hash conflicts and changes nothing.
        Map<String, Object> conflict = rig.json(rig.post("/v1/file/save", "{\"path\":\"Crlf.java\",\"text\":\"lost\",\"hash\":\"" + hash + "\"}"));
        check(Boolean.FALSE.equals(conflict.get("ok")) && Boolean.TRUE.equals(Json.at(conflict, "data", "conflict")), "stale hash conflicts: " + conflict);
        check(saved.equals(Json.str(conflict, "data", "hash")), "conflict reports the current hash");
        check(Files.readString(file).contains("int x;"), "conflict leaves the file");

        // force overwrites.
        Map<String, Object> forced = rig.json(rig.post("/v1/file/save", "{\"path\":\"Crlf.java\",\"text\":\"forced\\n\",\"force\":true}"));
        check(Boolean.TRUE.equals(forced.get("ok")) && Files.readString(file).equals("forced\n"), "force overwrites");

        // A byte order mark survives a save.
        Path bom = root.resolve("bom.txt");
        Files.write(bom, FileEdits.encode("hello\n", true));
        rig.json(rig.post("/v1/file/save", "{\"path\":\"bom.txt\",\"text\":\"bye\\n\",\"hash\":\"" + FileEdits.sha256(Files.readAllBytes(bom)) + "\"}"));
        check(FileEdits.hasBom(Files.readAllBytes(bom)) && Files.readString(bom).endsWith("bye\n"), "BOM kept on save");

        // Path rules: no traversal, no hidden folders, no absolute paths, no missing files.
        check(rig.post("/v1/file/save", "{\"path\":\"../escape.txt\",\"text\":\"x\",\"force\":true}").statusCode() == 403, "traversal refused");
        check(rig.post("/v1/file/save", "{\"path\":\".pointbridge/remote.properties\",\"text\":\"x\",\"force\":true}").statusCode() == 403, "hidden refused");
        check(rig.post("/v1/file/save", "{\"path\":\"/etc/hosts\",\"text\":\"x\",\"force\":true}").statusCode() == 403, "absolute refused");
        check(rig.post("/v1/file/save", "{\"path\":\"missing.txt\",\"text\":\"x\",\"force\":true}").statusCode() == 404, "missing file is 404");
        check(rig.post("/v1/file/save", "{\"path\":\"Crlf.java\",\"text\":\"x\"}").statusCode() == 400, "hash required without force");
        Path elsewhere = Files.createTempDirectory("pointbridge-elsewhere-");
        elsewhere.toFile().deleteOnExit();
        Files.createSymbolicLink(root.resolve("outside"), elsewhere);
        check(rig.post("/v1/file/save", "{\"path\":\"outside/x.txt\",\"text\":\"x\",\"force\":true}").statusCode() >= 403, "symlinked folder outside refused");

        // Binary files are refused.
        Map<String, Object> binary = rig.json(rig.post("/v1/file/save", "{\"path\":\"blob.bin\",\"text\":\"x\",\"force\":true}"));
        check(Boolean.FALSE.equals(binary.get("ok")), "binary save refused");
    }

    static void creates(RemoteTests.Rig rig, Path root) throws Exception {
        Map<String, Object> made = rig.json(rig.post("/v1/file/create", "{\"path\":\"src/main/java/demo/New.java\",\"text\":\"package demo;\\n\"}"));
        check(Boolean.TRUE.equals(made.get("ok")), "create ok: " + made);
        Path file = root.resolve("src/main/java/demo/New.java");
        check(Files.readString(file).equals("package demo;\n"), "created with its folders");
        check(FileEdits.sha256(Files.readAllBytes(file)).equals(Json.str(made, "data", "hash")), "create answers the hash");
        Map<String, Object> again = rig.json(rig.post("/v1/file/create", "{\"path\":\"src/main/java/demo/New.java\"}"));
        check(Boolean.FALSE.equals(again.get("ok")), "existing file refused");
        check(rig.post("/v1/file/create", "{\"path\":\"../evil.txt\"}").statusCode() == 403, "create traversal refused");
        check(rig.post("/v1/file/create", "{\"path\":\"a/.hidden/x\"}").statusCode() == 403, "create hidden refused");
        check(rig.post("/v1/file/create", "{\"path\":\"outside/new.txt\"}").statusCode() == 403, "create through an outside symlink refused");
        check(rig.post("/v1/file/create", "{\"path\":\"Crlf.java/child.txt\"}").statusCode() == 400, "create under a file refused");
    }

    static void completes(RemoteTests.Rig rig, Path root) throws Exception {
        Files.createDirectories(root.resolve("src/main/java/demo"));
        Files.writeString(root.resolve("build.gradle"), "plugins { id 'java' }\n");
        Files.writeString(root.resolve("src/main/java/demo/Player.java"), """
                package demo;
                public class Player {
                    private int secret;
                    public String getName() { return ""; }
                    public void heal(int amount) {}
                }
                """);
        SymbolIndex.projectChanged(root);
        SymbolIndex.forProject(root).refresh();
        String text = "package demo;\nclass Game {\n  void tick(Player p) {\n    p.\n  }\n}\n";
        Map<String, Object> r = rig.json(rig.post("/v1/complete", "{\"path\":\"src/main/java/demo/Game.java\",\"text\":" + Conversations.quote(text) + ",\"line\":3,\"col\":6}"));
        check(Boolean.TRUE.equals(r.get("ok")), "complete ok: " + r);
        List<Object> items = Json.list(r, "data", "items");
        List<String> labels = items.stream().map(o -> Json.str(o, "label")).toList();
        check(labels.contains("getName()") && labels.contains("heal(int amount)"), "members of the parameter's type: " + labels);
        check(!labels.contains("secret"), "private field hidden outside its class: " + labels);
        Object heal = items.stream().filter(o -> "heal(int amount)".equals(Json.str(o, "label"))).findFirst().orElseThrow();
        check("heal()".equals(Json.str(heal, "insert")) && Json.num(heal, "caret") == 5, "call inserts with the caret inside: " + heal);
        // Templates come flattened with their defaults; a postfix one says how much before the caret it replaces.
        String loop = "package demo;\nclass Game {\n  void tick(Player p) {\n    fori\n  }\n}\n";
        Map<String, Object> live = rig.json(rig.post("/v1/complete", "{\"path\":\"src/main/java/demo/Game.java\",\"text\":" + Conversations.quote(loop) + ",\"line\":3,\"col\":8}"));
        Object fori = Json.list(live, "data", "items").stream().filter(o -> "fori".equals(Json.str(o, "label")) && "template".equals(Json.str(o, "kind"))).findFirst().orElse(null);
        check(fori != null && Json.str(fori, "insert").startsWith("for (int i = 0; i < ; i++) {\n") && Json.num(fori, "replace") == 4 && Json.num(fori, "caret") != null, "live template item: " + fori);
        String chain = "package demo;\nclass Game {\n  void tick(Player p) {\n    p.getName().var\n  }\n}\n";
        Map<String, Object> postfix = rig.json(rig.post("/v1/complete", "{\"path\":\"src/main/java/demo/Game.java\",\"text\":" + Conversations.quote(chain) + ",\"line\":3,\"col\":19}"));
        Object var = Json.list(postfix, "data", "items").stream().filter(o -> "var".equals(Json.str(o, "label")) && "template".equals(Json.str(o, "kind"))).findFirst().orElse(null);
        check(var != null && Json.str(var, "insert").equals("String name = p.getName();") && Json.num(var, "replace") == "p.getName().var".length(), "postfix item replaces the expression: " + var);
        check(Json.list(r, "data", "items").stream().filter(o -> !"template".equals(Json.str(o, "kind"))).allMatch(o -> Json.at(o, "replace") == null), "ordinary items carry no replace");
        check(rig.post("/v1/complete", "{\"path\":\"../x.java\",\"text\":\"\",\"line\":0,\"col\":0}").statusCode() == 403, "complete path rules");
        check(rig.post("/v1/complete", "{\"path\":\"A.java\",\"text\":\"\",\"line\":0,\"col\":0,\"lang\":\"cobol\"}").statusCode() == 400, "unknown lang");
    }

    /** A learn exercise completes against its own files and the JDK only: nothing from the open project leaks in. */
    static void learnCompletes(RemoteTests.Rig rig) throws Exception {
        Completion.JdkIndex.buildNow();
        String helper = "public class Helper {\n    static int twice(int x) { return x * 2; }\n    static String shout(String s) { return s.toUpperCase(); }\n}\n";
        String main = "public class Main {\n    public static void main(String[] args) {\n        Helper.\n    }\n}\n";
        String files = "[{\"name\":\"Main.java\",\"code\":" + Conversations.quote(main) + "},{\"name\":\"Helper.java\",\"code\":" + Conversations.quote(helper) + "}]";
        Map<String, Object> members = rig.json(rig.post("/v1/complete", "{\"context\":\"learn\",\"path\":\"Main.java\",\"files\":" + files + ",\"text\":" + Conversations.quote(main) + ",\"line\":2,\"col\":15}"));
        List<String> labels = Json.list(members, "data", "items").stream().map(o -> Json.str(o, "label")).toList();
        check(labels.stream().anyMatch(l -> l.startsWith("twice")) && labels.stream().anyMatch(l -> l.startsWith("shout")), "the exercise's other file: " + labels);
        String typing = "public class Main {\n    public static void main(String[] args) {\n        Pla\n    }\n}\n";
        Map<String, Object> learn = rig.json(rig.post("/v1/complete", "{\"context\":\"learn\",\"path\":\"Main.java\",\"text\":" + Conversations.quote(typing) + ",\"line\":2,\"col\":11}"));
        check(Json.list(learn, "data", "items").stream().noneMatch(o -> "Player".equals(Json.str(o, "label"))), "no project types in an exercise: " + learn);
        Map<String, Object> project = rig.json(rig.post("/v1/complete", "{\"path\":\"src/main/java/demo/Game.java\",\"text\":" + Conversations.quote(typing) + ",\"line\":2,\"col\":11}"));
        check(Json.list(project, "data", "items").stream().anyMatch(o -> "Player".equals(Json.str(o, "label"))), "the same text in the project does see them");
        String jdk = "public class Main {\n    public static void main(String[] args) {\n        StringBu\n    }\n}\n";
        Map<String, Object> jdkItems = rig.json(rig.post("/v1/complete", "{\"context\":\"learn\",\"path\":\"Main.java\",\"text\":" + Conversations.quote(jdk) + ",\"line\":2,\"col\":16}"));
        check(Json.list(jdkItems, "data", "items").stream().anyMatch(o -> "StringBuilder".equals(Json.str(o, "label"))), "JDK classes in an exercise: " + jdkItems);
        String sout = "public class Main {\n    public static void main(String[] args) {\n        sout\n    }\n}\n";
        Map<String, Object> templates = rig.json(rig.post("/v1/complete", "{\"context\":\"learn\",\"path\":\"Main.java\",\"text\":" + Conversations.quote(sout) + ",\"line\":2,\"col\":12}"));
        check(Json.list(templates, "data", "items").stream().anyMatch(o -> "sout".equals(Json.str(o, "label")) && "template".equals(Json.str(o, "kind"))), "templates in an exercise");
        check(rig.post("/v1/complete", "{\"context\":\"learn\",\"path\":\"../Main.java\",\"text\":\"\",\"line\":0,\"col\":0}").statusCode() == 400, "a learn path is a bare file name");
    }

    /** /v1/complete/inline: the model's answer shaped like the desktop's, the PC's switch respected, and a phone that gives up stops the model. */
    static void inlineCompletes(RemoteTests.Rig rig, Path root) throws Exception {
        java.util.concurrent.atomic.AtomicInteger cancels = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<InlineCompletion.Request> asked = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicLong delay = new java.util.concurrent.atomic.AtomicLong(300);
        rig.server.inlineTransport = (request, partial, done, failed) -> {
            asked.set(request);
            InlineCompletion.Call call = new InlineCompletion.Call();
            long until = System.currentTimeMillis() + delay.get();
            Thread.ofVirtual().start(() -> {
                while (System.currentTimeMillis() < until) {
                    if (call.cancelled()) { cancels.incrementAndGet(); return; }
                    try { Thread.sleep(20); } catch (InterruptedException ignored) { return; }
                }
                if (!call.cancelled()) done.accept("return a + b;\n    }\n}");
            });
            return call;
        };
        String text = "public class Main {\n    static int add(int a, int b) {\n        \n    }\n}\n";
        String body = "{\"context\":\"learn\",\"path\":\"Main.java\",\"text\":" + Conversations.quote(text) + ",\"line\":2,\"col\":8}";
        var answer = rig.post("/v1/complete/inline", body);
        Map<String, Object> r = rig.json(answer);
        check(answer.statusCode() == 200 && Boolean.TRUE.equals(r.get("ok")), "inline ok: " + answer.body());
        check("return a + b;".equals(Json.str(r, "data", "text")), "shaped to the block, closers cut: " + r);
        check(asked.get() != null && asked.get().prefix().contains("static int add(int a, int b)") && asked.get().prefix().contains("Path: Main.java"), "the request carries the code and the file name");
        // A phone that gives up: the connection closes, the next keep-alive write fails and the model is stopped.
        delay.set(5000);
        int before = cancels.get();
        java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
        var pending = client.sendAsync(java.net.http.HttpRequest.newBuilder(java.net.URI.create(rig.base + "/v1/complete/inline"))
                .header("Authorization", "Bearer " + RemoteTests.TOKEN).POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        Thread.sleep(400);
        pending.cancel(true);
        client.shutdownNow();
        long until = System.currentTimeMillis() + 3000;
        while (cancels.get() == before && System.currentTimeMillis() < until) Thread.sleep(50);
        check(cancels.get() > before, "a closed connection cancels the model's stream");
        rig.ui(() -> { rig.app.aiCompletion = false; return null; });
        Map<String, Object> off = rig.json(rig.post("/v1/complete/inline", body));
        check(Boolean.FALSE.equals(off.get("ok")) && Json.str(off, "error").contains("off"), "the PC's switch is respected: " + off);
        rig.ui(() -> { rig.app.aiCompletion = true; return null; });
        rig.server.inlineTransport = null;
    }
}
