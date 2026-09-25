import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * Per-project workspaces: the data folder layout, migration from the old .pointbridge, the project index and its
 * discovery, switching (isolation, refusals, restored history) and the phone's /v1/project/open. No window needed:
 * workspaces are created with the smoke flag and an explicit data folder, so saving works and nothing renders.
 */
public class ProjectsTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    static final List<Path> cleanup = new ArrayList<>();

    static Path temp(String prefix) throws Exception {
        Path dir = Files.createTempDirectory(prefix);
        cleanup.add(dir);
        return dir;
    }

    public static void main(String[] args) throws Exception {
        try {
            storeLayout();
            migration();
            realFolderCopy();
            index();
            switching();
            refusals();
            remote();
            moveDataFolder();
            System.out.println("ProjectsTests passed");
        } finally {
            for (Path p : cleanup) Attachments.deleteTree(p);
        }
    }

    static void storeLayout() throws Exception {
        Path project = Path.of("/home/someone/Projects/nil mod");
        String id = ProjectStore.id(project);
        check(id.matches("[0-9a-f]{12}"), "ids are 12 hex digits: " + id);
        check(id.equals(ProjectStore.id(Path.of("/home/someone/Projects/./nil mod"))), "ids ignore path spelling");
        check(!id.equals(ProjectStore.id(Path.of("/home/someone/Projects/nilmod"))), "different folders, different ids");
        check(ProjectStore.folderName(project).equals("nil_mod-" + id.substring(0, 8)), "workspace folders are the safe name plus the id: " + ProjectStore.folderName(project));
        check(ProjectStore.folderName(Path.of("/tmp/.hidden")).startsWith("project.hidden-"), "a hidden name doesn't make a hidden workspace");

        Map<String, String> env = new HashMap<>(Map.of("HOME", "/home/someone"));
        check(ProjectStore.resolveRoot(env).equals(Path.of("/home/someone/.local/share/pointbridge/projects")), "default data folder");
        env.put("XDG_DATA_HOME", "/data");
        check(ProjectStore.resolveRoot(env).equals(Path.of("/data/pointbridge/projects")), "XDG_DATA_HOME is honoured");
        Path config = temp("pb-config-");
        env.put("XDG_CONFIG_HOME", config.toString());
        ProjectStore.rememberRoot(env, Path.of("/mnt/big/pointbridge"));
        check(ProjectStore.resolveRoot(env).equals(Path.of("/mnt/big/pointbridge")), "the chosen folder is remembered");
        env.put("POINTBRIDGE_DATA", "/forced");
        check(ProjectStore.resolveRoot(env).equals(Path.of("/forced")), "POINTBRIDGE_DATA wins");

        ProjectStore store = new ProjectStore(temp("pb-store-"));
        Path a = temp("pb-project-");
        check(!store.hasWorkspace(a), "no workspace before the first open");
        Path ws = store.ensureWorkspace(a);
        check(store.hasWorkspace(a) && ws.getParent().equals(store.root), "workspaces sit directly in the data folder");
        Properties info = new Properties();
        try (var r = Files.newBufferedReader(ws.resolve("project.properties"))) { info.load(r); }
        check(a.toAbsolutePath().normalize().toString().equals(info.getProperty("path")), "a workspace records its project folder");
        check(!Files.exists(a.resolve(".pointbridge")) && Files.list(a).findAny().isEmpty(), "nothing is written inside the project");
    }

    /** Writes an old-layout folder: a team, bubbles, chats, an attachment, pairing, settings and a run worktree. */
    static Path oldLayout(Path launch) throws Exception {
        Path legacy = Files.createDirectories(launch.resolve(".pointbridge"));
        List<Team.Agent> team = new ArrayList<>(Team.defaults());
        team.add(new Team.Agent("tester", "Tester", "claude", "", "Tests things.", "lead"));
        Team.save(legacy.resolve("team.properties"), team);
        BubbleLayout layout = new BubbleLayout();
        layout.seed(team);
        layout.save(legacy.resolve("bubbles.properties"));
        Conversations chats = new Conversations();
        chats.post(Conversations.agentKey("lead"), "user", "hello from the old layout", Conversations.Kind.TEXT, 0);
        chats.save(legacy.resolve("chats"));
        Files.createDirectories(legacy.resolve("attachments/abc123"));
        Files.write(legacy.resolve("attachments/abc123/shot.png"), new byte[]{1, 2, 3, 4});
        Path remote = legacy.resolve("remote.properties");
        Files.writeString(remote, "enabled=true\ntoken=old-token-xyz\nport=47821\n");
        Files.setPosixFilePermissions(remote, PosixFilePermissions.fromString("rw-------"));
        Files.writeString(legacy.resolve("ui.properties"), "theme=dracula\nsounds=quiet\n");
        Files.createDirectories(legacy.resolve("runs/20260101-000000-abcd/worktree"));
        Files.writeString(legacy.resolve("runs/20260101-000000-abcd/worktree/.git"), "gitdir: /elsewhere\n");
        return legacy;
    }

    static Map<String, byte[]> snapshot(Path dir) throws Exception {
        Map<String, byte[]> out = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) out.put(dir.relativize(p).toString(), Files.readAllBytes(p));
        }
        return out;
    }

    static boolean same(Map<String, byte[]> a, Map<String, byte[]> b) {
        if (!a.keySet().equals(b.keySet())) return false;
        for (String k : a.keySet()) if (!Arrays.equals(a.get(k), b.get(k))) return false;
        return true;
    }

    static void migration() throws Exception {
        Path launch = temp("pb-launch-");
        Path legacy = oldLayout(launch);
        Map<String, byte[]> before = snapshot(legacy);
        ProjectStore store = new ProjectStore(temp("pb-data-").resolve("projects"));

        ProjectStore.Migration m = store.migrate(legacy, launch);
        check(m.changed() && m.note() != null, "the first start migrates");
        Path ws = store.workspace(launch);
        check(Files.readString(store.remoteFile()).contains("old-token-xyz"), "pairing moves to the data folder root, token intact");
        check(PosixFilePermissions.toString(Files.getPosixFilePermissions(store.remoteFile())).equals("rw-------"), "pairing stays owner-only");
        check(Files.readString(store.settingsFile()).contains("dracula"), "interface settings move to the root");
        check(Team.load(ws.resolve("team.properties")).stream().anyMatch(a -> a.id().equals("tester")), "the team moves into the project's workspace");
        check(Files.exists(ws.resolve("bubbles.properties")), "bubbles move into the workspace");
        Conversations loaded = new Conversations();
        loaded.load(ws.resolve("chats"));
        check(loaded.thread(Conversations.agentKey("lead")).messages.getFirst().text().equals("hello from the old layout"), "chats move into the workspace");
        check(Arrays.equals(Files.readAllBytes(ws.resolve("attachments/abc123/shot.png")), new byte[]{1, 2, 3, 4}), "attachments move byte for byte");
        check(!Files.exists(ws.resolve("runs")), "old run worktrees are not copied");
        check(!Files.exists(ws.resolve("remote.properties")) && !Files.exists(ws.resolve("ui.properties")), "global files don't land in a workspace");

        Map<String, byte[]> after = snapshot(legacy);
        after.remove(ProjectStore.NOTE);
        check(same(before, after), "the old folder is left exactly as it was");
        check(Files.readString(legacy.resolve(ProjectStore.NOTE)).contains(ws.toString()), "the old folder says where its data went");

        check(!store.migrate(legacy, launch).changed(), "a second start doesn't migrate again");

        // An older Pointbridge kept running and saved after the migration: its newer team is carried over once more.
        long later = System.currentTimeMillis() + 60_000;
        List<Team.Agent> team = new ArrayList<>(Team.load(legacy.resolve("team.properties")));
        team.add(new Team.Agent("late", "Late agent", "codex", "", "", "lead"));
        Team.save(legacy.resolve("team.properties"), team);
        Files.setLastModifiedTime(legacy.resolve("team.properties"), FileTime.fromMillis(later));
        ProjectStore.Migration resync = store.migrate(legacy, launch);
        check(resync.changed() && resync.copied().contains("team.properties"), "newer old data re-syncs while the copies are untouched");
        check(Team.load(ws.resolve("team.properties")).stream().anyMatch(a -> a.id().equals("late")), "the re-synced team is the newer one");

        // Once the new workspace has been used, old writes never overwrite it.
        Files.writeString(ws.resolve("chats/marker.txt"), "used");
        Files.setLastModifiedTime(ws.resolve("chats/marker.txt"), FileTime.fromMillis(later + 120_000));
        Files.setLastModifiedTime(legacy.resolve("team.properties"), FileTime.fromMillis(later + 240_000));
        check(!store.migrate(legacy, launch).changed(), "a used workspace is never overwritten by the old folder");
        check(Team.load(ws.resolve("team.properties")).stream().anyMatch(a -> a.id().equals("late")), "the used workspace keeps its team");

        ProjectStore empty = new ProjectStore(temp("pb-data-"));
        check(!empty.migrate(temp("pb-nothing-").resolve(".pointbridge"), launch).changed(), "no old folder, nothing to do");
    }

    /** Migration on a copy of this checkout's real .pointbridge (never the folder itself). */
    static void realFolderCopy() throws Exception {
        Path real = Path.of(".pointbridge").toAbsolutePath().normalize();
        if (!Files.isDirectory(real)) {
            System.out.println("  (no .pointbridge here; real-folder migration skipped)");
            return;
        }
        Map<String, byte[]> original = snapshot(real);
        Path launch = temp("pb-realcopy-");
        Path copy = launch.resolve(".pointbridge");
        try (Stream<Path> walk = Files.walk(real)) {
            for (Path p : walk.toList()) {
                Path target = copy.resolve(real.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(target);
                else Files.copy(p, target, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        ProjectStore store = new ProjectStore(temp("pb-realdata-"));
        store.migrate(copy, launch);
        Path ws = store.workspace(launch);
        if (Files.exists(copy.resolve("team.properties"))) {
            List<Team.Agent> want = Team.load(copy.resolve("team.properties")), got = Team.load(ws.resolve("team.properties"));
            check(want.equals(got), "the real team survives migration");
        }
        if (Files.exists(copy.resolve("remote.properties"))) {
            Properties a = new Properties(), b = new Properties();
            try (var r = Files.newBufferedReader(copy.resolve("remote.properties"))) { a.load(r); }
            try (var r = Files.newBufferedReader(store.remoteFile())) { b.load(r); }
            check(Objects.equals(a.getProperty("token"), b.getProperty("token")) && Objects.equals(a.getProperty("port"), b.getProperty("port")),
                    "the real pairing token and port survive migration");
        }
        check(same(original, snapshot(real)), "the real .pointbridge was not touched");
    }

    static void index() throws Exception {
        Path home = temp("pb-home-");
        Path alpha = home.resolve("Projects/alpha");
        Files.createDirectories(alpha.resolve(".git"));
        Path beta = Files.createDirectories(home.resolve("Projects/beta"));
        Files.writeString(beta.resolve("build.gradle"), "plugins {}\n");
        Files.createDirectories(home.resolve("Projects/gamma"));
        Files.createDirectories(home.resolve("Projects/.secret/.git"));
        Path delta = Files.createDirectories(home.resolve("IdeaProjects/delta"));
        Files.writeString(delta.resolve("pom.xml"), "<project/>\n");

        List<Path> found = Projects.discover(home);
        check(found.equals(List.of(alpha, beta, delta)), "discovery finds projects directly under the roots, skipping plain and hidden folders: " + found);
        check("gradle".equals(Projects.tool(beta)) && "maven".equals(Projects.tool(delta)) && Projects.tool(alpha) == null, "build tools are detected");

        Path file = home.resolve("data/projects.json");
        Projects projects = new Projects(file, home);
        projects.setDiscovered(found);
        projects.opened(delta, 1_000);
        projects.opened(beta, 2_000);
        List<Projects.Entry> entries = projects.entries(alpha);
        check(entries.stream().map(Projects.Entry::path).toList().equals(List.of(alpha, beta, delta)), "current first, then by last opened: " + entries);
        check(entries.getFirst().id() != null && entries.get(1).id() != null, "the open project and opened ones have ids");
        Projects.Entry deltaEntry = entries.get(2);
        check(deltaEntry.opened() == 1_000 && deltaEntry.id().equals(ProjectStore.id(delta)), "ids are ProjectStore ids");
        check(projects.entries(beta).stream().filter(e -> e.path().equals(alpha)).findFirst().orElseThrow().id() == null, "a found folder never opened has no id");
        check(projects.lastOpened().equals(beta), "the last opened project");

        projects.remove(delta);
        check(!projects.contains(delta) && projects.entries(beta).stream().noneMatch(e -> e.path().equals(delta)), "removed projects leave the list");
        projects.setDiscovered(Projects.discover(home));
        check(!projects.contains(delta), "discovery doesn't bring a removed project back");

        Projects reloaded = new Projects(file, home);
        reloaded.setDiscovered(Projects.discover(home));
        check(reloaded.contains(beta) && !reloaded.contains(delta) && reloaded.lastOpened().equals(beta), "the index persists opens and removals");
        reloaded.opened(delta, 3_000);
        check(reloaded.contains(delta) && reloaded.lastOpened().equals(delta), "opening a removed project puts it back");

        check(reloaded.allowed(home.resolve("Projects/gamma").toString()) != null, "any folder in the home folder may be opened");
        check(reloaded.allowed(home.resolve("Projects/.secret").toString()) == null, "hidden folders may not");
        check(reloaded.allowed("/") == null && reloaded.allowed(home.toString()) == null, "folders outside the home folder, or home itself, may not");
        check(reloaded.allowed(home.resolve("missing").toString()) == null, "missing folders may not");
    }

    static GpuWorkspace workspace(ProjectStore store, Path project) {
        GpuWorkspace app = new GpuWorkspace(true, store, project);
        app.overlays = new Overlays(app);
        return app;
    }

    static void switching() throws Exception {
        ProjectStore store = new ProjectStore(temp("pb-switch-data-"));
        Path a = temp("pb-a-"), b = temp("pb-b-");
        GpuWorkspace app = workspace(store, a);
        check(app.projectPath().equals(a) && app.storage.equals(store.workspace(a)), "the workspace belongs to the opened project");
        check(app.agents.equals(Team.defaults()), "a new project starts with the default team");
        String tester = app.addAgent(null, "Tester", "claude", "", "", "", "");
        check(tester != null, "an agent can be added");
        app.postMessage(Conversations.agentKey("lead"), "user", "only in A", Conversations.Kind.TEXT);
        app.activity.add(new GpuWorkspace.Activity("lead", "edit", "Edited A.java", "A.java", System.currentTimeMillis(), 0));
        List<Path> changed = new ArrayList<>();
        app.projectListeners.add(changed::add);

        // Terminals belong to Pointbridge, not to a project: nothing about switching may close one.
        app.terminals.shellOverride = TerminalSessionTests.SHELL;
        Terminals.Session shell = app.terminals.open(Terminals.DESKTOP, 80, 24, a, "sleep 100");

        check(app.openProject(b) == null, "switching to B works");
        check(app.terminals.get(shell.id) != null && shell.running(), "the terminal is still open in B");
        check(app.projectPath().equals(b) && app.storage.equals(store.workspace(b)), "B's workspace is in use");
        check(changed.equals(List.of(b)), "project listeners hear about the switch");
        check(app.agent(tester) == null && app.agents.equals(Team.defaults()), "A's team isn't in B");
        check(app.conversations.threads.values().stream().allMatch(t -> t.messages.isEmpty()), "A's chats aren't in B");
        check(app.activity.isEmpty(), "A's Live activity isn't in B");
        check(Files.exists(store.workspace(a).resolve("team.properties")), "switching saved A's team");
        app.postMessage(Conversations.agentKey("lead"), "user", "only in B", Conversations.Kind.TEXT);

        check(app.openProject(a) == null, "switching back works");
        check(app.agent(tester) != null, "A's team is back");
        List<Conversations.Message> leadChat = app.conversations.thread(Conversations.agentKey("lead")).messages;
        check(leadChat.size() == 1 && leadChat.getFirst().text().equals("only in A"), "A's chats are back, without B's");
        check(app.activity.size() == 1 && app.activity.getFirst().detail().equals("Edited A.java"), "A's Live activity is restored for the session");
        check(app.openProject(a) == null && app.projectPath().equals(a), "opening the open project is a no-op");
        check(app.openProject(a.resolve("missing")) != null, "a missing folder is refused");
        check(app.terminals.get(shell.id) != null && shell.running(), "and the terminal survived every switch");
        app.terminals.closeAll();
        check(!shell.running(), "closing a terminal is the only thing that ends its shell");

        // A fresh start on the same data folder reads each project's own saved state.
        GpuWorkspace again = workspace(store, b);
        check(again.agents.equals(Team.defaults()) && again.conversations.thread(Conversations.agentKey("lead")).messages.getFirst().text().equals("only in B"), "B reloads as saved");
        GpuWorkspace fromA = workspace(store, a);
        check(fromA.agent(tester) != null, "A reloads as saved");
    }

    static void refusals() throws Exception {
        ProjectStore store = new ProjectStore(temp("pb-refuse-data-"));
        Path a = temp("pb-ra-"), b = temp("pb-rb-");
        GpuWorkspace app = workspace(store, a);
        app.busy = true;
        String refused = app.openProject(b);
        check(refused != null && refused.contains("team run") && app.projectPath().equals(a), "no switching during a team run");
        app.busy = false;
        String started = app.builds.runCommand("sleep 5", null, "test");
        if (started == null && app.builds.busy()) {
            refused = app.openProject(b);
            check(refused != null && refused.contains("build") && app.projectPath().equals(a), "no switching while a build runs");
            app.builds.stop();
            long until = System.currentTimeMillis() + 5000;
            while (app.builds.busy() && System.currentTimeMillis() < until) {
                app.pending.forEach(Runnable::run);
                app.pending.clear();
                Thread.sleep(20);
            }
        } else {
            System.out.println("  (couldn't start a test build: " + started + "; build refusal skipped)");
        }
    }

    static void remote() throws Exception {
        ProjectStore store = new ProjectStore(temp("pb-remote-data-"));
        Path a = temp("pb-phone-a-"), b = temp("pb-phone-b-");
        GpuWorkspace app = workspace(store, a);
        app.execution = new Execution() {
            public boolean busy() { return false; }
            public void sendToBubble(String bubbleId, String text) { }
            public void sendToAgent(String agentId, String text) { }
            public void stop() { }
        };
        app.projects.opened(b, 1);
        String token = "projects-test-token";
        RemoteServer server = new RemoteServer(app, null, new RemoteServer.Options(false, true, false, token, 0, null, null));
        app.remote = server;
        AtomicBoolean running = new AtomicBoolean(true);
        Thread ui = Thread.ofPlatform().daemon().start(() -> {
            while (running.get()) {
                Runnable task;
                while ((task = app.pending.poll()) != null) task.run();
                server.tick();
                try { Thread.sleep(3); } catch (InterruptedException e) { return; }
            }
        });
        try {
            server.setEnabled(true);
            server.start();
            long until = System.currentTimeMillis() + 5000;
            while (server.boundPort() <= 0 && System.currentTimeMillis() < until) Thread.sleep(10);
            String base = "http://127.0.0.1:" + server.boundPort();
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

            Map<String, Object> state = Json.object(http.send(HttpRequest.newBuilder(URI.create(base + "/v1/state")).header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString()).body());
            check(ProjectStore.id(a).equals(Json.str(state, "project", "id")), "the snapshot names the open project's id");
            List<Object> list = Json.list(state, "projects");
            check(!list.isEmpty() && Boolean.TRUE.equals(((Map<?, ?>) list.getFirst()).get("current")) && a.toString().equals(Json.str(list.getFirst(), "path")), "projects lists the open one first");
            check(list.stream().anyMatch(o -> b.toString().equals(Json.str(o, "path")) && ProjectStore.id(b).equals(Json.str(o, "id"))), "projects includes the other one with its id");

            // Follow the event stream while the phone switches projects: a fresh state with the new id arrives.
            HttpResponse<java.io.InputStream> events = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/events")).header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofInputStream());
            BufferedReader reader = new BufferedReader(new InputStreamReader(events.body(), StandardCharsets.UTF_8));
            BlockingQueue<String> states = new LinkedBlockingQueue<>();
            Thread.ofVirtual().start(() -> {
                try {
                    String line, event = "";
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("event: ")) event = line.substring(7);
                        else if (line.startsWith("data: ") && event.equals("state")) states.add(line.substring(6));
                    }
                } catch (Exception ignored) {
                }
            });
            check(states.poll(5, TimeUnit.SECONDS) != null, "the stream starts with a state");

            String answer = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/project/open")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"path\":" + Conversations.quote(b.toString()) + "}")).build(), HttpResponse.BodyHandlers.ofString()).body();
            check(Boolean.TRUE.equals(Json.object(answer).get("ok")), "/v1/project/open opens an indexed project: " + answer);
            String next = null;
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                String s = states.poll(200, TimeUnit.MILLISECONDS);
                if (s != null && ProjectStore.id(b).equals(Json.str(Json.object(s), "project", "id"))) { next = s; break; }
            }
            check(next != null, "phones get a fresh state with the new project id");
            check(app.projectPath().equals(b), "the desktop switched");

            String outside = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/project/open")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"/\"}")).build(), HttpResponse.BodyHandlers.ofString()).body();
            check(Boolean.FALSE.equals(Json.object(outside).get("ok")) && app.projectPath().equals(b), "folders outside the index and home folder are refused: " + outside);

            app.busy = true;
            String busy = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/project/open")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"path\":" + Conversations.quote(a.toString()) + "}")).build(), HttpResponse.BodyHandlers.ofString()).body();
            check(Boolean.FALSE.equals(Json.object(busy).get("ok")) && Json.str(Json.object(busy), "error").contains("team run"), "the phone gets the refusal during a run: " + busy);
            app.busy = false;
            int missing = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/project/open")).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
            check(missing == 400, "a request without a path is malformed");
        } finally {
            running.set(false);
            server.close();
            ui.join(2000);
        }
    }

    static void moveDataFolder() throws Exception {
        // The whole data folder moves under a running workspace: the team and chats come along and stay in use.
        Path oldRoot = temp("pb-live-move-").resolve("data"), project = temp("pb-live-project-"), config = temp("pb-live-config-");
        GpuWorkspace app = workspace(new ProjectStore(oldRoot), project);
        String kept = app.addAgent(null, "Kept", "codex", "", "", "", "");
        app.postMessage(Conversations.agentKey("lead"), "user", "survives the move", Conversations.Kind.TEXT);
        Path newRoot = temp("pb-live-target-").resolve("moved");
        Map<String, String> env = Map.of("HOME", System.getProperty("user.home"), "XDG_CONFIG_HOME", config.toString());
        check(app.changeDataFolder(newRoot, env) == null, "the data folder moves");
        check(app.dataFolder().equals(newRoot) && app.storage.startsWith(newRoot), "the workspace now lives in the new folder");
        check(!Files.exists(oldRoot), "the old data folder is gone");
        check(Team.load(app.storage.resolve("team.properties")).stream().anyMatch(a -> a.id().equals(kept)), "the saved team moved");
        check(app.agent(kept) != null && app.conversations.thread(Conversations.agentKey("lead")).messages.getFirst().text().equals("survives the move"), "the open team and chats stay");
        check(ProjectStore.resolveRoot(env).equals(newRoot), "the new folder is remembered");
        app.busy = true;
        check(app.changeDataFolder(temp("pb-live-busy-").resolve("x"), env) != null && app.dataFolder().equals(newRoot), "no moving during a run");
        app.busy = false;

        Path from = temp("pb-move-from-"), to = temp("pb-move-to-").resolve("data");
        Files.createDirectories(from.resolve("proj-12345678/chats"));
        Files.writeString(from.resolve("projects.json"), "{\"opened\":[]}");
        Files.writeString(from.resolve("proj-12345678/chats/agent_lead.jsonl"), "{}\n");
        Map<String, byte[]> before = snapshot(from);
        ProjectStore.move(from, to);
        check(same(before, snapshot(to)), "moving copies everything byte for byte");
        check(!Files.exists(from), "and removes the old folder once verified");
        Path other = temp("pb-move-other-");
        Files.writeString(other.resolve("projects.json"), "{}");
        boolean refused = false;
        try { ProjectStore.move(to, other); } catch (java.io.IOException e) { refused = true; }
        check(refused && Files.exists(to.resolve("projects.json")), "a folder that already holds data is never overwritten");
        refused = false;
        try { ProjectStore.move(to, to.resolve("inside")); } catch (java.io.IOException e) { refused = true; }
        check(refused, "moving into itself is refused");
    }
}
