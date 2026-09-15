import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.*;

/**
 * Files in chats: the attachment store (ids, names, types, sizes, thumbnails, the size cap, clean-up), saved chats with
 * and without attachments, ATTACH lines in agent replies and jobs, the marked-up feedback picture and text, the files
 * agents are told about and the CLI flags that let them read them, and the phone API's upload, download (with ranges),
 * thumbnail, send and feedback endpoints on loopback.
 */
public class AttachmentTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        store();
        conversations();
        attachLines();
        feedback();
        prompts();
        commandLines();
        runner();
        remote();
        System.out.println("PASS: attachment ids, names, types, sizes, thumbnails, size cap and clean-up, saved chats old and new, ATTACH lines, feedback text and picture, agent prompts and CLI read access, runner files in and out, phone upload/download/ranges/thumbnails/send/feedback");
    }

    static byte[] png(int w, int h, Color colour) throws Exception {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(colour);
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    // ── Store ─────────────────────────────────────────────────────────────

    static void store() throws Exception {
        Path root = Files.createTempDirectory("pointbridge-store-");
        Attachments store = new Attachments(root);
        for (String bad : new String[]{null, "", "..", "../x", "a/b", ".hidden", "a b", "x".repeat(65), "é"})
            check(!Attachments.validId(bad) && store.get(bad) == null && store.file(bad) == null, "id refused: " + bad);
        check(Attachments.validId("abc_DEF-123") && Attachments.validId("x".repeat(64)), "valid ids");

        Attachments.Attachment shot = store.save(png(320, 200, Color.RED), "../../etc/Screen shot");
        check(Attachments.validId(shot.id()) && shot.id().length() == 16, "12 random bytes as base64url: " + shot.id());
        check(shot.name().equals("Screen shot.png") && shot.type().equals("image/png") && shot.kind().equals("image"), "path stripped, extension from the bytes: " + shot);
        check(shot.w() == 320 && shot.h() == 200 && shot.size() == Files.size(store.path(shot)), "size and dimensions: " + shot);
        check(store.path(shot).equals(root.resolve(shot.id()).resolve("Screen shot.png")), "stored at <root>/<id>/<name>");
        check(store.get(shot.id()).equals(shot), "read back");

        check(Attachments.sanitize(".env").equals("env") && Attachments.sanitize("a:b*c?.txt").equals("a_b_c_.txt") && Attachments.sanitize("  ").equals("file"), "names sanitised");
        check(Attachments.sanitize("x".repeat(200) + ".png").length() == 120 && Attachments.sanitize("x".repeat(200) + ".png").endsWith(".png"), "long names keep their extension");
        check(store.save(new java.io.ByteArrayInputStream("hello".getBytes()), "notes", "text/plain; charset=utf-8").name().equals("notes.txt"), "declared type names the extension");
        Attachments.Attachment log = store.save("line one\n".getBytes(), "run.log");
        check(log.kind().equals("file") && log.type().equals("text/plain") && log.w() == 0, "a log is a file: " + log);
        check(Attachments.typeOf("clip.mov", new byte[]{0, 0, 0, 20, 'f', 't', 'y', 'p', 'q', 't', ' ', ' '}).equals("video/quicktime"), "QuickTime by its brand");
        check(Attachments.typeOf("x", new byte[]{0x1a, 0x45, (byte) 0xdf, (byte) 0xa3}).equals("video/webm") && Attachments.kindOf("video/webm").equals("video"), "WebM");
        check(Attachments.kindOf("image/heic").equals("file"), "HEIC isn't shown inline");
        byte[] vp8x = new byte[30];
        System.arraycopy("RIFF".getBytes(), 0, vp8x, 0, 4);
        System.arraycopy("WEBPVP8X".getBytes(), 0, vp8x, 8, 8);
        vp8x[24] = (byte) 0x7f; vp8x[25] = 0x02; // width - 1 = 639
        vp8x[27] = (byte) 0xdf; vp8x[28] = 0x01; // height - 1 = 479
        check(Arrays.equals(Attachments.webpSize(vp8x), new int[]{640, 480}), "WebP size from its header: " + Arrays.toString(Attachments.webpSize(vp8x)));

        byte[] thumb = store.thumbnail(shot.id(), 100);
        check(thumb != null && (thumb[0] & 255) == 0xff && (thumb[1] & 255) == 0xd8, "thumbnails are JPEG");
        BufferedImage decoded = ImageIO.read(new java.io.ByteArrayInputStream(thumb));
        check(Math.max(decoded.getWidth(), decoded.getHeight()) <= 100 && decoded.getWidth() == 64, "at most the size asked for (64 bucket): " + decoded.getWidth());
        check(Files.exists(root.resolve(shot.id()).resolve(".thumb-64.jpg")) && store.file(shot.id()).getFileName().toString().equals("Screen shot.png"), "cached beside the file, never served as it");
        check(store.thumbnail(log.id(), 480) == null, "no thumbnail for a log");
        check(Attachments.thumbnailSizeFor(500) == 720 && Attachments.thumbnailSizeFor(5000) == 1600, "texture sizes round up");

        Attachments small = new Attachments(root, 1000);
        try {
            small.save(new byte[1001], "big.bin");
            check(false, "over the cap must throw");
        } catch (Attachments.TooLarge expected) {
            // refused
        }
        try (var dirs = Files.list(root)) {
            check(dirs.noneMatch(d -> { try (var f = Files.list(d)) { return f.anyMatch(x -> x.getFileName().toString().equals("big.bin") || x.getFileName().toString().endsWith(".part")); } catch (Exception e) { return false; } }), "a refused upload leaves nothing behind");
        }

        Path link = root.resolve("linkedlinkedlink1");
        Files.createDirectories(link);
        Files.createSymbolicLink(link.resolve("passwd"), Path.of("/etc/passwd"));
        check(store.get("linkedlinkedlink1") == null, "a symlink in the store is never served");

        // Clean-up: unused and old goes, used or recent stays, anything that isn't an attachment folder is left alone.
        Attachments.Attachment old = store.save("old".getBytes(), "old.txt"), kept = store.save("kept".getBytes(), "kept.txt"), fresh = store.save("new".getBytes(), "new.txt");
        FileTime twoDaysAgo = FileTime.fromMillis(System.currentTimeMillis() - 2 * 86_400_000L);
        for (Attachments.Attachment a : List.of(old, kept)) Files.setLastModifiedTime(root.resolve(a.id()), twoDaysAgo);
        Files.createDirectories(root.resolve(".cache"));
        Files.setLastModifiedTime(root.resolve(".cache"), twoDaysAgo);
        int removed = store.cleanup(Set.of(kept.id()));
        check(removed >= 1 && store.get(old.id()) == null && store.get(kept.id()) != null && store.get(fresh.id()) != null && Files.isDirectory(root.resolve(".cache")), "clean-up: " + removed);
        Attachments.deleteTree(root);
    }

    // ── Saved chats ───────────────────────────────────────────────────────

    static void conversations() throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-chats-");
        Files.writeString(dir.resolve("agent_ui.jsonl"), "{\"author\":\"user\",\"kind\":\"TEXT\",\"at\":1700000000000,\"text\":\"from before attachments\"}\n");
        Conversations old = new Conversations();
        old.load(dir);
        var m = old.thread("agent:ui").messages;
        check(m.size() == 1 && m.getFirst().text().equals("from before attachments") && m.getFirst().attachments().isEmpty(), "an old line loads with no attachments");

        Conversations c = new Conversations();
        var a = new Attachments.Attachment("AbCdEfGhIjKlMnOp", "shot 1.png", "image/png", "image", 1234, 1920, 1080);
        var b = new Attachments.Attachment("QrStUvWxYz012345", "run.log", "text/plain", "file", 55, 0, 0);
        c.post("bubble:b1", "user", "", Conversations.Kind.TEXT, 0, List.of(a, b));
        c.post("bubble:b1", "ui", "kind \"attachments\": not a field", Conversations.Kind.REPORT, 0);
        c.save(dir);
        Conversations back = new Conversations();
        back.load(dir);
        var msgs = back.thread("bubble:b1").messages;
        check(msgs.size() == 2 && msgs.get(0).attachments().equals(List.of(a, b)) && msgs.get(0).text().isEmpty(), "attachments round-trip: " + msgs);
        check(msgs.get(1).attachments().isEmpty() && msgs.get(1).text().equals("kind \"attachments\": not a field"), "text mentioning attachments is just text");
        Files.writeString(dir.resolve("agent_qa.jsonl"), "{\"author\":\"user\",\"kind\":\"TEXT\",\"at\":1,\"text\":\"x\",\"attachments\":[{\"id\":\"../../etc\",\"name\":\"passwd\"},{\"id\":\"okokokokokokokok\",\"name\":\"../a.png\",\"type\":\"image/png\"}]}\n");
        Conversations hostile = new Conversations();
        hostile.load(dir);
        var loaded = hostile.thread("agent:qa").messages.getFirst().attachments();
        check(loaded.size() == 1 && loaded.getFirst().id().equals("okokokokokokokok") && loaded.getFirst().name().equals("a.png") && loaded.getFirst().kind().equals("image"), "bad ids and names in a saved line are dropped or cleaned: " + loaded);
        Attachments.deleteTree(dir);
    }

    // ── ATTACH lines ──────────────────────────────────────────────────────

    static void attachLines() throws Exception {
        Path root = Files.createTempDirectory("pointbridge-attach-"), work = Files.createTempDirectory("pointbridge-work-");
        Attachments store = new Attachments(root.resolve("attachments"));
        Files.write(work.resolve("shot.png"), png(40, 30, Color.BLUE));
        Files.createDirectories(work.resolve("out"));
        Files.writeString(work.resolve("out/report.txt"), "done");

        String plain = "Nothing to attach here.";
        check(store.extract(plain, work).text() == plain && store.extract(plain, work).files().isEmpty(), "text without ATTACH is untouched");
        check(store.extract("Attach: shot.png", work).files().isEmpty(), "only the upper-case keyword counts");

        Attachments.Shared shared = store.extract("""
                Done. Screenshot and report:
                ATTACH: shot.png
                - `ATTACH: out/report.txt`
                **ATTACH:** %s
                ATTACH: missing.png
                ```
                ATTACH: shot.png
                ```""".formatted(work.resolve("shot.png")), work);
        check(shared.files().size() == 2, "relative, bulleted with backticks, bold absolute (same file once): " + shared.files());
        check(shared.files().get(0).name().equals("shot.png") && shared.files().get(1).name().equals("report.txt"), "in order: " + shared.files());
        check(shared.text().startsWith("Done. Screenshot and report:\n```\nATTACH: shot.png\n```"), "ATTACH lines removed, code blocks kept: " + shared.text());
        check(shared.text().endsWith("Couldn't attach missing.png: no such file."), "a missing file becomes a note: " + shared.text());

        Attachments.Shared again = store.extract("ATTACH: " + store.path(shared.files().getFirst()), work);
        check(again.files().equals(List.of(shared.files().getFirst())), "a path inside the store is the same attachment, not a copy");
        try (var dirs = Files.list(store.root)) { check(dirs.count() == 2, "nothing stored twice"); }

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            Files.writeString(work.resolve("f" + i + ".txt"), "file " + i);
            many.append("ATTACH: f").append(i).append(".txt\n");
        }
        Attachments.Shared capped = store.extract(many.toString(), work);
        check(capped.files().size() == 10 && capped.text().contains("Couldn't attach f10.txt: at most 10 files per message."), "at most ten per message: " + capped.text());
        check(store.extract("ATTACH: out", work).text().contains("it's a folder"), "folders refused");
        Attachments.deleteTree(root);
        Attachments.deleteTree(work);
    }

    // ── Feedback ──────────────────────────────────────────────────────────

    static void feedback() throws Exception {
        List<Feedback.Mark> marks = List.of(new Feedback.Mark(10, 20, 300, 40, "Header too tall\nmake it one row"), new Feedback.Mark(0, 500, 390, 60, " "));
        String text = Feedback.text("  Please fix these  ", "checkout.png", marks);
        check(text.startsWith("Please fix these\n\nFeedback on checkout.png ("), "message first: " + text);
        check(text.contains("\n1. 10,20 300x40: Header too tall make it one row") && text.endsWith("\n2. 0,500 390x60: (no note)"), "one line per mark with its region: " + text);

        check(Feedback.clamp(new Feedback.Mark(-20, -10, 50, 40, "a"), 100, 100).equals(new Feedback.Mark(0, 0, 30, 30, "a")), "clamped to the image");
        check(Feedback.clamp(new Feedback.Mark(90, 90, -30, -20, "b"), 100, 100).equals(new Feedback.Mark(60, 70, 30, 20, "b")), "negative sizes normalised");
        check(Feedback.clamp(new Feedback.Mark(150, 10, 20, 20, "c"), 100, 100) == null, "a mark off the image is dropped");

        // Tags stay inside the picture wherever the box is, including tiny pictures.
        for (int[] size : new int[][]{{1920, 1080}, {390, 844}, {12, 9}}) {
            int w = size[0], h = size[1];
            for (Feedback.Mark m : List.of(new Feedback.Mark(0, 0, w, h, ""), new Feedback.Mark(w - 1, h - 1, 1, 1, ""), new Feedback.Mark(w / 2, 0, 5, 5, ""))) {
                int[] tag = Feedback.tag(m, w, h);
                check(tag[0] >= 0 && tag[1] >= 0 && tag[0] + tag[2] <= w && tag[1] + tag[2] <= h, "tag inside " + w + "x" + h + " for " + m + ": " + Arrays.toString(tag));
            }
        }
        BufferedImage source = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        BufferedImage marked = Feedback.render(source, List.of(new Feedback.Mark(100, 100, 200, 100, "x")));
        int stroke = Feedback.stroke(400, 300);
        check((marked.getRGB(100 + stroke / 2, 150) & 0xffffff) == (Feedback.COLOUR & 0xffffff), "box edge drawn in the feedback colour");
        check((marked.getRGB(200, 150) & 0xffffff) == 0 && (source.getRGB(100 + stroke / 2, 150) & 0xffffff) == 0, "inside the box and the original are untouched");
        int[] tag = Feedback.tag(new Feedback.Mark(100, 100, 200, 100, "x"), 400, 300);
        check(tag[1] + tag[2] == 100, "the tag sits just above the box");

        Path root = Files.createTempDirectory("pointbridge-feedback-");
        Attachments store = new Attachments(root);
        Attachments.Attachment picture = store.save(png(400, 300, Color.WHITE), "page.png");
        Feedback.Marked done = Feedback.markUp(store, picture, List.of(new Feedback.Mark(-5, 250, 100, 100, "footer")));
        check(done.image().name().equals("page-feedback.png") && done.image().w() == 400 && done.image().h() == 300, "stored copy: " + done.image());
        check(done.marks().equals(List.of(new Feedback.Mark(0, 250, 95, 50, "footer"))), "marks as drawn: " + done.marks());
        try {
            Feedback.markUp(store, store.save("x".getBytes(), "a.txt"), List.of(new Feedback.Mark(0, 0, 1, 1, "")));
            check(false, "a text file can't be marked up");
        } catch (java.io.IOException expected) {
            // refused
        }
        Attachments.deleteTree(root);
    }

    // ── What agents are told ──────────────────────────────────────────────

    static void prompts() throws Exception {
        Path root = Files.createTempDirectory("pointbridge-prompts-");
        Attachments store = new Attachments(root);
        Attachments.Attachment shot = store.save(png(64, 48, Color.GREEN), "shot.png");
        String with = RunnerPrompts.withFiles("Look at this", List.of(shot), store);
        check(with.equals("Look at this\n\nAttached file:\n- " + store.path(shot) + " (image/png, 64×48, " + Attachments.size(shot.size()) + ")"), "file lines: " + with);
        check(RunnerPrompts.withFiles("", List.of(shot, shot), store).startsWith("Attached files:\n- "), "files alone");
        check(RunnerPrompts.withFiles(" plain ", List.of(), store).equals("plain"), "no files, no block");
        String transcript = RunnerPrompts.transcript(List.of(new RunnerPrompts.Line("User", RunnerPrompts.withFiles("x".repeat(3000), List.of(shot), store))));
        check(transcript.contains("…\n\nAttached file:\n- " + store.path(shot)), "clipping a long message keeps its files: " + transcript.substring(Math.max(0, transcript.length() - 200)));
        Attachments.deleteTree(root);
    }

    static void commandLines() {
        Path dir = Path.of("/tmp/project"), store = Path.of("/tmp/project/.pointbridge/attachments");
        List<Path> images = List.of(store.resolve("a/shot.png"), store.resolve("b/odd,name.png"));
        Team.Agent claude = new Team.Agent("a", "A", "claude", "", "R", ""), codex = new Team.Agent("b", "B", "codex", "", "R", ""),
                opencode = new Team.Agent("c", "C", "opencode", "", "R", ""), qwen = new Team.Agent("d", "D", "qwen", "", "R", "");
        List<String> cl = CliAgent.claudeCommand(new AgentBackend.Turn(claude, AgentBackend.Purpose.WORK, "S", "P", dir, true, store, images));
        int addDir = cl.indexOf("--add-dir");
        check(addDir > 0 && cl.get(addDir + 1).equals(store.toString()) && cl.indexOf("--permission-mode") > addDir, "claude may read the store: " + cl);
        check(!CliAgent.claudeCommand(new AgentBackend.Turn(claude, AgentBackend.Purpose.WORK, "S", "P", dir, true)).contains("--add-dir"), "no store, no flag");
        List<String> cx = CliAgent.codexCommand(new AgentBackend.Turn(codex, AgentBackend.Purpose.CHAT, "S", "P", dir, true, store, images), Path.of("/tmp/last.txt"));
        check(cx.contains("--image=" + images.get(0)) && cx.stream().noneMatch(s -> s.contains("odd,name")), "codex gets images, not ones its comma splitting would break: " + cx);
        var ocTurn = new AgentBackend.Turn(opencode, AgentBackend.Purpose.WORK, "S", "P", dir, true, store, images);
        check(CliAgent.opencodeCommand(ocTurn).contains("--file=" + images.get(1)), "opencode attaches images");
        String ocWork = CliAgent.environment(ocTurn).get("OPENCODE_CONFIG_CONTENT");
        check(ocWork != null && Json.object(ocWork) != null && ocWork.contains("\"external_directory\":{\"" + store + "/*\":\"allow\"}") && !ocWork.contains("deny"), "opencode may read the store: " + ocWork);
        String ocRead = CliAgent.environment(new AgentBackend.Turn(opencode, AgentBackend.Purpose.DISCUSS, "S", "P", dir, false, store, List.of())).get("OPENCODE_CONFIG_CONTENT");
        check(Json.object(ocRead) != null && ocRead.contains("\"edit\":\"deny\"") && ocRead.contains("external_directory"), "read-only turns keep their denials: " + ocRead);
        check(CliAgent.qwenCommand(new AgentBackend.Turn(qwen, AgentBackend.Purpose.WORK, "S", "P", dir, true, store, images)).contains("--include-directories=" + store), "qwen includes the store");
    }

    // ── Runner ────────────────────────────────────────────────────────────

    /** A runner host with an attachment store that records messages with their files. */
    static final class FileHost implements RunnerHost {
        final Conversations conversations = new Conversations();
        final Attachments store;
        Snapshot snapshot;

        FileHost(Attachments store) { this.store = store; }

        @Override public Snapshot snapshot() { return snapshot; }
        @Override public synchronized List<Conversations.Message> recent(String key, int count) {
            var all = conversations.thread(key).messages;
            return List.copyOf(all.subList(Math.max(0, all.size() - count), all.size()));
        }
        @Override public synchronized void message(String key, String author, String text, Conversations.Kind kind) { conversations.post(key, author, text, kind, 0); }
        @Override public synchronized void message(String key, String author, String text, Conversations.Kind kind, List<Attachments.Attachment> files) { conversations.post(key, author, text, kind, 0, files); }
        @Override public Attachments attachments() { return store; }
        @Override public void typing(String key, String agentId, boolean on) { }
        @Override public void state(String agentId, String status, String doing) { }
        @Override public void clearStates() { }
        @Override public void activity(String agentId, String kind, String detail, String path) { }
        @Override public void output(String agentId, String chunk) { }
        @Override public void running(boolean running, String status) { }
        @Override public void runFolder(Path dir, boolean isolated) { }
        synchronized List<Conversations.Message> thread(String key) { return List.copyOf(conversations.thread(key).messages); }
    }

    static void runner() throws Exception {
        Path project = Files.createTempDirectory("pointbridge-files-run-");
        Attachments store = new Attachments(project.resolve(".pointbridge/attachments"));
        FileHost host = new FileHost(store);
        host.snapshot = RunnerTests.team(project, 0, false, "claude");
        Attachments.Attachment photo = store.save(png(100, 60, Color.ORANGE), "phone.png");
        Files.write(project.resolve("after.png"), png(100, 60, Color.CYAN));

        RunnerTests.FakeBackend chat = new RunnerTests.FakeBackend(t -> "Fixed it.\nATTACH: after.png");
        TeamRunner runner = new TeamRunner(host, chat);
        runner.sendToAgent("ui", "  ", List.of(photo));
        check(runner.awaitIdle(10_000), "chat finished");
        AgentBackend.Turn turn = chat.turns.getFirst();
        check(turn.prompt().contains("Attached file:\n- " + store.path(photo)), "the agent sees the file's path: " + turn.prompt());
        check(turn.images().equals(List.of(store.path(photo))) && store.root.equals(turn.readDir()), "images and the store go to the CLI: " + turn.images() + " " + turn.readDir());
        var thread = host.thread("agent:ui");
        check(thread.size() == 2 && thread.get(0).attachments().equals(List.of(photo)) && thread.get(0).text().isEmpty(), "a message of just a file is posted: " + thread);
        check(thread.get(1).text().equals("Fixed it.") && thread.get(1).attachments().size() == 1 && thread.get(1).attachments().getFirst().name().equals("after.png"), "the reply's ATTACH line became an attachment: " + thread.get(1));

        // A team run: a job's block carries a file down, the worker's file goes up in its report and the bubble's report.
        FileHost team = new FileHost(store);
        team.snapshot = RunnerTests.team(project, 0, false, "claude");
        RunnerTests.FakeBackend backend = new RunnerTests.FakeBackend(t -> switch (t.purpose()) {
            case DECIDE -> t.agent().id().equals("lead") ? "TASK bubble:b2\nMatch the photo.\nATTACH: " + store.path(photo) + "\nEND TASK" : "TASK agent:ui-dev\nDo it.\nATTACH: " + store.path(photo) + "\nEND TASK";
            case WORK -> "Done.\nATTACH: after.png";
            case REPORT -> t.agent().id().equals("ui") ? "UI matched it.\nATTACH: " + t.prompt().lines().filter(l -> l.startsWith("- ") && l.contains("after.png")).findFirst().orElse("- none").substring(2).replaceAll(" \\(image/png.*$", "") : "All done.";
            default -> "?";
        });
        TeamRunner teamRunner = new TeamRunner(team, backend);
        teamRunner.sendToBubble("b1", "Make it look like this", List.of(photo));
        check(teamRunner.awaitIdle(10_000), "team run finished");
        var uiChat = team.thread("bubble:b2");
        var job = uiChat.stream().filter(m -> m.kind() == Conversations.Kind.TASK).findFirst().orElseThrow();
        check(job.text().equals("Match the photo.") && job.attachments().equals(List.of(photo)), "the job carries the photo: " + job);
        var work = uiChat.stream().filter(m -> m.author().equals("ui-dev") && m.kind() == Conversations.Kind.REPORT).findFirst().orElseThrow();
        check(work.attachments().size() == 1 && work.attachments().getFirst().name().equals("after.png"), "the worker's report has its file: " + work);
        AgentBackend.Turn workTurn = backend.turns.stream().filter(t -> t.purpose() == AgentBackend.Purpose.WORK).findFirst().orElseThrow();
        check(workTurn.prompt().contains(store.path(photo).toString()) && workTurn.images().equals(List.of(store.path(photo))), "the worker is given the job's file");
        var up = team.thread("bubble:b1").stream().filter(m -> m.author().equals("bubble:b2")).findFirst().orElseThrow();
        check(up.text().equals("Done.") && up.attachments().equals(work.attachments()), "a one-job bubble passes its worker's report and file up as they are (no copy): " + up);
        Attachments.deleteTree(project);
    }

    // ── Phone API ─────────────────────────────────────────────────────────

    static HttpResponse<byte[]> raw(RemoteTests.Rig rig, HttpRequest.Builder request) throws Exception {
        return RemoteTests.HTTP.send(request.header("Authorization", "Bearer " + RemoteTests.TOKEN).timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    static void remote() throws Exception {
        check(Arrays.equals(RemoteServer.byteRange("bytes=0-99", 1000), new long[]{0, 99}) && Arrays.equals(RemoteServer.byteRange("bytes=900-", 1000), new long[]{900, 999})
                && Arrays.equals(RemoteServer.byteRange("bytes=-100", 1000), new long[]{900, 999}) && Arrays.equals(RemoteServer.byteRange("bytes=990-5000", 1000), new long[]{990, 999}), "ranges");
        check(RemoteServer.byteRange("bytes=1000-", 1000) == null && RemoteServer.byteRange("bytes=5-2", 1000) == null && RemoteServer.byteRange("items=0-1", 1000) == null
                && RemoteServer.byteRange("bytes=0-1,4-5", 1000) == null, "unservable ranges");
        check(RemoteServer.percentDecode("Screen%20shot%20%E2%9C%93+1.png").equals("Screen shot ✓+1.png") && RemoteServer.percentEncode("a b✓.png").equals("a%20b%E2%9C%93.png"), "names over HTTP");

        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            byte[] picture = png(640, 400, Color.MAGENTA);
            var upload = raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachments")).header("Content-Type", "image/png")
                    .header("X-Filename", "Checkout%20%E2%9C%93").POST(HttpRequest.BodyPublishers.ofByteArray(picture)));
            check(upload.statusCode() == 200, "upload: " + upload.statusCode() + " " + new String(upload.body()));
            Map<String, Object> reply = Json.object(new String(upload.body(), StandardCharsets.UTF_8));
            String id = Json.str(reply, "data", "id");
            check(Json.bool(reply, "ok") && Attachments.validId(id) && "Checkout ✓.png".equals(Json.str(reply, "data", "name")) && "image".equals(Json.str(reply, "data", "kind"))
                    && Json.num(reply, "data", "w") == 640 && Json.num(reply, "data", "h") == 400 && Json.num(reply, "data", "size") == picture.length, "upload answer: " + reply);

            var whole = raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment?id=" + id)).GET());
            check(whole.statusCode() == 200 && Arrays.equals(whole.body(), picture) && whole.headers().firstValue("Content-Type").orElse("").equals("image/png")
                    && whole.headers().firstValue("Content-Disposition").orElse("").equals("inline; filename*=UTF-8''Checkout%20%E2%9C%93.png"), "download: " + whole.headers().map());
            var part = raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment?id=" + id)).header("Range", "bytes=8-15").GET());
            check(part.statusCode() == 206 && Arrays.equals(part.body(), Arrays.copyOfRange(picture, 8, 16)) && part.headers().firstValue("Content-Range").orElse("").equals("bytes 8-15/" + picture.length), "range: " + part.statusCode());
            check(raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment?id=" + id)).header("Range", "bytes=" + picture.length + "-").GET()).statusCode() == 416, "unsatisfiable range");
            for (String bad : new String[]{"..%2F..%2Fetc", "nope", ""})
                check(raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment?id=" + bad)).GET()).statusCode() == 404, "unknown id 404: " + bad);
            check(RemoteTests.HTTP.send(HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment?id=" + id)).header("Authorization", "Bearer wrong").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode() == 401, "downloads need the token");
            check(rig.get("/v1/raw?path=.pointbridge/attachments/" + id).statusCode() == 403, "the store is never reachable by path");

            var thumb = raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment/thumb?id=" + id + "&size=300")).GET());
            BufferedImage small = ImageIO.read(new java.io.ByteArrayInputStream(thumb.body()));
            check(thumb.statusCode() == 200 && thumb.headers().firstValue("Content-Type").orElse("").equals("image/jpeg") && small.getWidth() == 256 && small.getHeight() == 160, "thumbnail: " + thumb.statusCode());

            var text = raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachments")).header("X-Filename", "notes").header("Content-Type", "text/plain")
                    .POST(HttpRequest.BodyPublishers.ofString("hello")));
            String textId = Json.str(Json.object(new String(text.body(), StandardCharsets.UTF_8)), "data", "id");
            check("notes.txt".equals(Json.str(Json.object(new String(text.body(), StandardCharsets.UTF_8)), "data", "name")), "declared type names the upload");
            check(raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachment/thumb?id=" + textId)).GET()).statusCode() == 404, "no thumbnail for text");

            // Sending: files alone are a message; unknown ids and empty messages are refused.
            var sent = rig.json(rig.post("/v1/chat/send", "{\"key\":\"agent:ui\",\"attachments\":[\"" + id + "\",\"" + textId + "\"]}"));
            check(Json.bool(sent, "ok") && rig.sent.getLast().equals("agent:ui="), "files-only send: " + sent + " " + rig.sent);
            check(rig.post("/v1/chat/send", "{\"key\":\"agent:ui\",\"text\":\"x\",\"attachments\":[\"missingmissing00\"]}").statusCode() == 400, "unknown attachment refused");
            check(rig.post("/v1/chat/send", "{\"key\":\"agent:ui\",\"text\":\"  \",\"attachments\":[]}").statusCode() == 400, "empty message refused");

            // Messages and the snapshot carry attachments.
            Attachments.Attachment stored = rig.app.attachments.get(id);
            rig.ui(() -> rig.app.postMessage("agent:ui", "ui", "Here it is", Conversations.Kind.TEXT, List.of(stored)));
            Map<String, Object> history = rig.json(rig.get("/v1/chat?key=agent:ui"));
            List<Object> messages = Json.list(history, "messages");
            Object last = messages.getLast();
            check(id.equals(Json.str(last, "attachments", 0, "id")) && "image/png".equals(Json.str(last, "attachments", 0, "type")), "chat messages list attachments: " + last);
            check(Json.at(messages.getFirst(), "attachments") == null, "attachments are left out when a message has none");
            Map<String, Object> state = rig.json(rig.get("/v1/state"));
            boolean inLast = false;
            for (Object row : Json.list(state, "chats")) if ("agent:ui".equals(Json.str(row, "key"))) inLast = id.equals(Json.str(row, "last", "attachments", 0, "id"));
            check(inLast, "the snapshot's last message carries attachments");

            // Feedback: the marked copy is stored and sent with the notes.
            int before = rig.sent.size();
            var fb = rig.json(rig.post("/v1/feedback", "{\"key\":\"agent:ui\",\"attachment\":\"" + id + "\",\"text\":\"Tighten this\",\"marks\":[{\"x\":10,\"y\":20,\"w\":100,\"h\":50,\"note\":\"Too loose\"},{\"x\":600,\"y\":380,\"w\":200,\"h\":200,\"note\":\"Edge\"}]}"));
            String markedId = Json.str(fb, "data", "id");
            check(Json.bool(fb, "ok") && Attachments.validId(markedId) && !markedId.equals(id) && "Checkout ✓-feedback.png".equals(Json.str(fb, "data", "name")), "feedback answer: " + fb);
            String note = rig.sent.get(before);
            check(note.startsWith("agent:ui=Tighten this\n\nFeedback on Checkout ✓.png") && note.contains("\n1. 10,20 100x50: Too loose") && note.contains("\n2. 600,380 40x20: Edge"), "feedback text, clamped: " + note);
            check(rig.post("/v1/feedback", "{\"key\":\"agent:ui\",\"attachment\":\"" + textId + "\",\"marks\":[{\"x\":0,\"y\":0,\"w\":1,\"h\":1}]}").statusCode() == 400, "feedback on a text file refused");
            check(rig.post("/v1/feedback", "{\"key\":\"agent:ui\",\"attachment\":\"" + id + "\",\"marks\":[]}").statusCode() == 400, "feedback needs marks");
            check(rig.post("/v1/capture", "{\"url\":\"file:///etc/passwd\"}").body().contains("Only http and https"), "local files can't be captured");

            // The size cap answers 413.
            Attachments real = rig.app.attachments;
            rig.app.attachments = new Attachments(Files.createTempDirectory("pointbridge-cap-"), 1000);
            var big = raw(rig, HttpRequest.newBuilder(URI.create(rig.base + "/v1/attachments")).POST(HttpRequest.BodyPublishers.ofByteArray(new byte[5000])));
            check(big.statusCode() == 413, "over the cap: " + big.statusCode());
            Attachments.deleteTree(rig.app.attachments.root);
            rig.app.attachments = real;
        }
    }
}
