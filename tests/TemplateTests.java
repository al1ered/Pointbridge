import java.awt.geom.Point2D;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Team layout templates (REMOTE.md, Templates): capturing a team, the JSON round trip, {project} placeholders, replacing
 * and adding (controllers, the main bubble, fresh ids, taken names, the 30-agent limit), files from other versions, the
 * template folder, the refusal during a run, and the phone's endpoints.
 */
public class TemplateTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        roundTrip();
        placeholders();
        replacing();
        adding();
        communication();
        olderFiles();
        folder();
        try (RemoteTests.Rig rig = new RemoteTests.Rig()) {
            workspace(rig);
            endpoints(rig);
        }
        System.out.println("TemplateTests passed");
        System.exit(0);
    }

    // ── A team to capture ─────────────────────────────────────────────────

    /** Lead (main) over UI and Core; Utils is controlled by both UI and Core (a shared team). */
    static List<Team.Agent> team(BubbleLayout layout) {
        List<Team.Agent> agents = new ArrayList<>(List.of(
                new Team.Agent("lead", "Nilmod lead", "claude", "opus", "Plans nilmod's work.", "", "max", "--dangerously-skip-permissions", true),
                new Team.Agent("planner", "Planner", "codex", "gpt-5.6-sol", "Challenges plans.", "lead", "high", ""),
                new Team.Agent("ui", "UI lead", "claude", "", "Owns the NILMOD interface.", "lead"),
                new Team.Agent("ui-dev", "UI engineer", "codex", "", "Builds panels.", "ui"),
                new Team.Agent("core", "Core lead", "codex", "", "Owns the runtime; not nilmodder.", "lead"),
                new Team.Agent("util", "Fetcher", "opencode", "opencode/big-pickle", "Searches files for others.", "core", "medium", "")));
        float[][] at = {{-14, 0}, {14, 0}, {-190, 150}, {-150, 150}, {170, 160}, {10, 320}};
        for (int i = 0; i < agents.size(); i++) layout.positions.put(agents.get(i).id(), new Point2D.Float(at[i][0], at[i][1]));
        var lead = new BubbleLayout.Bubble("b-lead", "Lead", List.of("lead", "planner"));
        var ui = new BubbleLayout.Bubble("b-ui", "UI team", List.of("ui", "ui-dev"));
        var core = new BubbleLayout.Bubble("b-core", "Nilmod core", List.of("core"));
        var util = new BubbleLayout.Bubble("b-util", "Utils", List.of("util"));
        lead.x = 0; lead.y = 0;
        ui.x = -170; ui.y = 150; ui.parents.add("b-lead");
        core.x = 170; core.y = 160; core.parents.add("b-lead");
        util.x = 10; util.y = 320; util.parents.addAll(List.of("b-ui", "b-core"));
        layout.bubbles.addAll(List.of(lead, ui, core, util));
        layout.rootId = "b-lead";
        layout.reconcile(agents);
        return layout.syncAgents(agents);
    }

    static TeamTemplates.Agent agentNamed(TeamTemplates.Template t, String name) {
        return t.agents().stream().filter(a -> a.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError("no agent " + name));
    }

    static TeamTemplates.Bubble bubbleNamed(TeamTemplates.Template t, String name) {
        return t.bubbles().stream().filter(b -> b.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError("no bubble " + name));
    }

    static BubbleLayout.Bubble bubbleNamed(BubbleLayout layout, String name) {
        return layout.bubbles.stream().filter(b -> b.name.equals(name)).findFirst().orElseThrow(() -> new AssertionError("no bubble " + name));
    }

    static Team.Agent agentNamed(List<Team.Agent> agents, String name) {
        return agents.stream().filter(a -> a.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError("no agent " + name));
    }

    // ── Model ─────────────────────────────────────────────────────────────

    static void roundTrip() {
        BubbleLayout layout = new BubbleLayout();
        List<Team.Agent> agents = team(layout);
        TeamTemplates.Template t = TeamTemplates.capture("abc123", "  Nilmod team ", 1_700_000_000_000L, agents, layout, "nilmod", false);
        check(t.name().equals("Nilmod team") && t.agents().size() == 6 && t.bubbles().size() == 4, "captured everything: " + t);
        TeamTemplates.Template back = TeamTemplates.decode("abc123", TeamTemplates.encode(t));
        check(back != null && back.equals(t), "JSON round trip keeps every field:\n" + t + "\n" + back);
        TeamTemplates.Agent lead = agentNamed(back, "Nilmod lead");
        check(lead.provider().equals("claude") && lead.model().equals("opus") && lead.effort().equals("max") && lead.args().equals("--dangerously-skip-permissions")
                && lead.role().equals("Plans nilmod's work.") && lead.routes() && !agentNamed(back, "Planner").routes(), "agent settings, routing included: " + lead);
        float cx = 0, cy = 0;
        for (TeamTemplates.Agent a : back.agents()) { cx += a.x(); cy += a.y(); }
        check(Math.abs(cx) < .5f && Math.abs(cy) < .5f, "positions are relative to the team's centre");
        check(bubbleNamed(back, "Lead").main() && bubbleNamed(back, "Lead").parents().isEmpty(), "the main bubble is marked");
        TeamTemplates.Bubble util = bubbleNamed(back, "Utils");
        check(util.parents().equals(List.of(bubbleNamed(back, "UI team").key(), bubbleNamed(back, "Nilmod core").key())), "a shared bubble keeps both controllers in order: " + util);
        check(bubbleNamed(back, "UI team").members().equals(List.of(agentNamed(back, "UI lead").key(), agentNamed(back, "UI engineer").key())), "members in order (the lead first)");
        String json = TeamTemplates.encode(t);
        check(json.contains("\"format\":\"pointbridge-team-template\"") && json.contains("\"version\":1"), "the file says what it is");
        check(!json.contains("\"lead\"") && !json.contains("b-lead"), "no ids from the project leak into the file: " + json);
    }

    static void placeholders() {
        BubbleLayout layout = new BubbleLayout();
        List<Team.Agent> agents = team(layout);
        check(TeamTemplates.mentions(agents, layout, "nilmod") == 4, "mentions count names, roles and bubble names: " + TeamTemplates.mentions(agents, layout, "nilmod"));
        TeamTemplates.Template t = TeamTemplates.capture("p1", "Generic", 1, agents, layout, "nilmod", true);
        check(agentNamed(t, "{project} lead").role().equals("Plans {project}'s work."), "a name and a role become generic");
        check(agentNamed(t, "UI lead").role().equals("Owns the {project} interface."), "any case, as a word");
        check(agentNamed(t, "Core lead").role().equals("Owns the runtime; not nilmodder."), "only whole words");
        check(bubbleNamed(t, "{project} core") != null, "bubble names too");

        BubbleLayout into = new BubbleLayout();
        TeamTemplates.Applied applied = TeamTemplates.apply(t, TeamTemplates.Mode.REPLACE, List.of(), new BubbleLayout(), into, "pointbridge", new Point2D.Float(0, 0));
        check(agentNamed(applied.agents(), "pointbridge lead").role().equals("Plans pointbridge's work."), "applying fills in the project's name");
        check(bubbleNamed(into, "pointbridge core") != null, "in bubble names too");

        TeamTemplates.Template literal = TeamTemplates.capture("p2", "Literal", 1, agents, layout, "nilmod", false);
        check(agentNamed(literal, "Nilmod lead") != null, "without the option names stay word for word");
    }

    static void replacing() {
        BubbleLayout source = new BubbleLayout();
        TeamTemplates.Template t = TeamTemplates.capture("r1", "Six", 1, team(source), source, "nilmod", false);

        BubbleLayout current = new BubbleLayout();
        List<Team.Agent> before = Team.defaults();
        current.seed(before);
        before = current.syncAgents(before);
        BubbleLayout into = new BubbleLayout();
        TeamTemplates.Applied a = TeamTemplates.apply(t, TeamTemplates.Mode.REPLACE, before, current, into, "other", new Point2D.Float(500, -40));
        check(a.agents().size() == 6 && into.bubbles.size() == 4, "the template is the whole team: " + a.agents().size() + " agents, " + into.bubbles.size() + " bubbles");
        check(current.bubbles.size() == 3 && before.size() == 3, "the current team isn't touched until it's installed");
        Team.validate(a.agents());
        Set<String> ids = new HashSet<>();
        a.agents().forEach(x -> ids.add(x.id()));
        check(Collections.disjoint(ids, Set.of("lead", "planner", "ui", "ui-dev", "core", "util", "a1", "a2")), "fresh agent ids");
        BubbleLayout.Bubble main = into.root();
        check(main.name.equals("Lead") && main.parents.isEmpty() && a.mainBubble().equals(main.id), "the template's main bubble is the main bubble");
        BubbleLayout.Bubble util = bubbleNamed(into, "Utils");
        check(util.parents.equals(List.of(bubbleNamed(into, "UI team").id, bubbleNamed(into, "Nilmod core").id)), "a shared team keeps both controllers: " + util.parents);
        check(bubbleNamed(into, "UI team").parents.equals(List.of(main.id)), "controllers point at the new bubbles");
        Team.Agent uiLead = agentNamed(a.agents(), "UI lead"), uiDev = agentNamed(a.agents(), "UI engineer"), head = agentNamed(a.agents(), "Nilmod lead");
        check(uiDev.parent().equals(uiLead.id()) && uiLead.parent().equals(head.id()) && head.parent().isEmpty(), "reporting lines follow the bubbles");
        check(agentNamed(a.agents(), "Fetcher").effort().equals("medium") && agentNamed(a.agents(), "Planner").model().equals("gpt-5.6-sol") && head.routes() && !uiLead.routes(), "settings carried over, routing included");
        float cx = 0, cy = 0;
        for (Team.Agent x : a.agents()) { cx += into.positions.get(x.id()).x; cy += into.positions.get(x.id()).y; }
        check(Math.abs(cx / 6 - 500) < 1 && Math.abs(cy / 6 + 40) < 1, "centred where asked");

        TeamTemplates.Applied again = TeamTemplates.apply(t, TeamTemplates.Mode.REPLACE, before, current, new BubbleLayout(), "other", new Point2D.Float(0, 0));
        Set<String> second = new HashSet<>();
        again.agents().forEach(x -> second.add(x.id()));
        check(Collections.disjoint(ids, second) && !again.mainBubble().equals(a.mainBubble()), "every apply makes new ids");

        TeamTemplates.copy(into, current);
        check(current.bubbles.size() == 4 && current.root().name.equals("Lead") && current.positions.size() == 6, "installing copies the result");
        List<Team.Agent> installed = new ArrayList<>(a.agents());
        current.reconcile(installed);
        check(bubbleNamed(current, "Utils").parents.size() == 2 && current.syncAgents(installed).equals(a.agents()), "reconciling an installed copy changes nothing");
    }

    static void adding() {
        BubbleLayout source = new BubbleLayout();
        List<Team.Agent> sourceAgents = team(source);
        TeamTemplates.Template t = TeamTemplates.capture("d1", "Six", 1, sourceAgents, source, "nilmod", false);

        BubbleLayout current = new BubbleLayout();
        List<Team.Agent> agents = team(current);
        BubbleLayout into = new BubbleLayout();
        TeamTemplates.Applied a = TeamTemplates.apply(t, TeamTemplates.Mode.ADD, agents, current, into, "nilmod", new Point2D.Float(0, 0));
        check(a.agents().size() == 12 && into.bubbles.size() == 8 && a.agentIds().size() == 6 && a.bubbleIds().size() == 4, "added beside the team");
        check(into.rootId.equals("b-lead"), "the team keeps its main bubble");
        BubbleLayout.Bubble added = into.byId(a.mainBubble());
        check(added.parents.equals(List.of("b-lead")), "the template's main bubble goes under the main bubble: " + added.parents);
        check(added.name.equals("Lead 2") && into.byId("b-lead").name.equals("Lead"), "a taken bubble name gets a number");
        check(agentNamed(a.agents(), "Planner 2") != null && agentNamed(a.agents(), "Planner").id().equals("planner"), "a taken agent name gets a number; the old agent keeps its own");
        float oldMax = -Float.MAX_VALUE, newMin = Float.MAX_VALUE;
        for (Team.Agent x : agents) oldMax = Math.max(oldMax, current.positions.get(x.id()).x);
        for (String id : a.agentIds()) newMin = Math.min(newMin, into.positions.get(id).x);
        check(newMin > oldMax + 100, "placed right of the existing agents: " + oldMax + " → " + newMin);
        Team.validate(a.agents());
        check(agentNamed(a.agents(), "Nilmod lead").parent().isEmpty() && agentNamed(a.agents(), "Lead 2".equals(added.name) ? "Nilmod lead 2" : "?").parent().equals("lead"),
                "the added lead reports to the team's head");

        List<Team.Agent> big = new ArrayList<>();
        BubbleLayout bigLayout = new BubbleLayout();
        for (int i = 0; i < 26; i++) big.add(new Team.Agent("x" + i, "Agent " + i, "claude", "", "", i == 0 ? "" : "x0"));
        bigLayout.seed(big);
        big = bigLayout.syncAgents(big);
        try {
            TeamTemplates.apply(t, TeamTemplates.Mode.ADD, big, bigLayout, new BubbleLayout(), "p", new Point2D.Float(0, 0));
            check(false, "31+ agents should be refused");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("30 agents") && e.getMessage().contains("room for 4"), "the limit says how much room is left: " + e.getMessage());
        }
    }

    /** Communication through templates: talk flags and peers are captured by key, survive the JSON, and apply to fresh ids. */
    static void communication() {
        BubbleLayout source = new BubbleLayout();
        List<Team.Agent> agents = team(source);
        source.setConnection(source.byId("b-lead"), source.byId("b-ui"), BubbleLayout.Link.BOTH);
        source.setConnection(source.byId("b-ui"), source.byId("b-core"), BubbleLayout.Link.TALK);
        source.setConnection(source.byId("b-core"), source.byId("b-util"), BubbleLayout.Link.BOTH);
        TeamTemplates.Template t = TeamTemplates.capture("c1", "Talking", 1, agents, source, "nilmod", false);
        String json = TeamTemplates.encode(t);
        TeamTemplates.Template back = TeamTemplates.decode("c1", json);
        TeamTemplates.Bubble ui = bubbleNamed(back, "UI team"), util = bubbleNamed(back, "Utils"), core = bubbleNamed(back, "Nilmod core");
        check(ui.talk().equals(List.of(bubbleNamed(back, "Lead").key())) && util.talk().equals(List.of(core.key())) && bubbleNamed(back, "Lead").talk().isEmpty(), "talk by key: " + json);
        check(back.peers().size() == 1 && new HashSet<>(back.peers().getFirst()).equals(Set.of(ui.key(), core.key())), "peers by key: " + back.peers());
        check(TeamTemplates.encode(TeamTemplates.capture("c2", "Plain", 1, team(new BubbleLayout()), plainLayout(), "nilmod", false)).indexOf("talk") < 0
                && !json.contains("\"talk\":[]"), "no talk or peers fields without communication");

        BubbleLayout into = new BubbleLayout();
        BubbleLayout current = new BubbleLayout();
        List<Team.Agent> starter = Team.defaults();
        current.seed(starter);
        TeamTemplates.Applied a = TeamTemplates.apply(back, TeamTemplates.Mode.REPLACE, current.syncAgents(starter), current, into, "x", new Point2D.Float(0, 0));
        BubbleLayout.Bubble lead = bubbleNamed(into, "Lead"), ui2 = bubbleNamed(into, "UI team"), core2 = bubbleNamed(into, "Nilmod core"), util2 = bubbleNamed(into, "Utils");
        check(a.mainBubble().equals(lead.id) && ui2.talk.equals(Set.of(lead.id)) && util2.talk.equals(Set.of(core2.id)), "talk remapped to fresh ids");
        check(into.peers.equals(Set.of(BubbleLayout.pair(ui2.id, core2.id))) && into.connection(ui2, core2).mode() == BubbleLayout.Link.TALK, "peers remapped: " + into.peers);
        BubbleLayout copied = new BubbleLayout();
        TeamTemplates.copy(into, copied);
        check(copied.peers.equals(into.peers) && bubbleNamed(copied, "Utils").talk.equals(util2.talk), "copy keeps communication");

        BubbleLayout added = new BubbleLayout();
        BubbleLayout existing = new BubbleLayout();
        List<Team.Agent> mine = team(existing);
        TeamTemplates.Applied more = TeamTemplates.apply(back, TeamTemplates.Mode.ADD, mine, existing, added, "nilmod", new Point2D.Float(0, 0));
        BubbleLayout.Bubble addedMain = added.byId(more.mainBubble());
        check(addedMain.parents.equals(List.of("b-lead")) && addedMain.talk.isEmpty(), "an added template's main hangs under the root by hierarchy only: " + addedMain.talk);

        String old = json.replaceAll(",\"talk\":\\[[^\\]]*\\]", "").replaceAll(",\"peers\":\\[.*\\]\\}", "}");
        TeamTemplates.Template plain = TeamTemplates.decode("c3", old);
        check(plain != null && plain.peers().isEmpty() && plain.bubbles().stream().allMatch(b -> b.talk().isEmpty()), "templates without the fields load: " + old);
    }

    static BubbleLayout plainLayout() {
        BubbleLayout layout = new BubbleLayout();
        team(layout);
        return layout;
    }

    /** Files from other (older or hand-written) versions still load and apply. */
    static void olderFiles() {
        String minimal = """
                {"name":"Tiny","agents":[
                  {"name":"Boss","provider":"claude","role":"Runs it"},
                  {"name":"Helper","provider":"someday-cli","effort":"ludicrous","parent":"a1","args":"--x 'unclosed"},
                  {"role":"nameless agents are skipped"}
                ],"extra":{"ignored":true}}""";
        TeamTemplates.Template t = TeamTemplates.decode("old1", minimal);
        check(t != null && t.agents().size() == 2 && t.agents().get(0).key().equals("a1") && t.created() == 0, "defaults for missing fields: " + t);
        check(t.bubbles().size() == 2 && t.bubbles().stream().filter(TeamTemplates.Bubble::main).count() == 1, "reporting lines become bubbles: " + t.bubbles());
        BubbleLayout into = new BubbleLayout();
        TeamTemplates.Applied a = TeamTemplates.apply(t, TeamTemplates.Mode.REPLACE, List.of(), new BubbleLayout(), into, "p", new Point2D.Float(0, 0));
        Team.Agent helper = agentNamed(a.agents(), "Helper"), boss = agentNamed(a.agents(), "Boss");
        check(helper.provider().equals("claude") && helper.effort().isEmpty() && helper.args().isEmpty(), "unknown providers, efforts and broken arguments fall back: " + helper);
        check(helper.parent().equals(boss.id()) && into.root().members.contains(boss.id()), "the manager's bubble is the main one");

        String singleParent = """
                {"format":"pointbridge-team-template","version":1,"name":"Two","agents":[
                  {"key":"k1","name":"A"},{"key":"k2","name":"B"},{"key":"k3","name":"Loose"}],
                 "bubbles":[{"key":"t1","name":"Top","members":["k1"]},{"key":"t2","name":"Below","members":["k2","k1"],"parent":"t1"}]}""";
        TeamTemplates.Template two = TeamTemplates.decode("old2", singleParent);
        check(two.bubbles().get(1).parents().equals(List.of("t1")), "a single parent reads as the controllers");
        BubbleLayout layout2 = new BubbleLayout();
        TeamTemplates.Applied b = TeamTemplates.apply(two, TeamTemplates.Mode.REPLACE, List.of(), new BubbleLayout(), layout2, "p", new Point2D.Float(0, 0));
        check(b.agents().size() == 3 && layout2.bubbles.size() == 3, "an agent in two bubbles stays in the first; one in none gets its own: " + layout2.bubbles);
        check(layout2.root().name.equals("Top"), "without a main flag, the first bubble nobody controls is main");
        check(bubbleNamed(layout2, "Loose").parents.equals(List.of(layout2.root().id)), "a bubble nobody controls hangs under the main one");

        check(TeamTemplates.decode("x", "{\"format\":\"something-else\",\"agents\":[]}") == null, "another format isn't a template");
        check(TeamTemplates.decode("x", "not json") == null && TeamTemplates.decode("x", "{\"name\":\"no agents\"}") == null, "junk isn't a template");
        try {
            TeamTemplates.apply(TeamTemplates.decode("x", "{\"name\":\"Empty\",\"agents\":[]}"), TeamTemplates.Mode.REPLACE, List.of(), new BubbleLayout(), new BubbleLayout(), "p", new Point2D.Float(0, 0));
            check(false, "an empty template should be refused");
        } catch (IllegalArgumentException expected) {
            // refused
        }
    }

    static void folder() throws Exception {
        Path dir = Files.createTempDirectory("pointbridge-templates-");
        Path[] where = {dir.resolve("templates")};
        try {
            TeamTemplates store = new TeamTemplates(() -> where[0]);
            check(store.list().isEmpty(), "no folder yet: no templates");
            BubbleLayout layout = new BubbleLayout();
            List<Team.Agent> agents = team(layout);
            TeamTemplates.Template first = store.write(TeamTemplates.capture("first1", "First", 100, agents, layout, "nilmod", true));
            TeamTemplates.Template second = store.write(TeamTemplates.capture("second2", "Second", 200, agents, layout, "nilmod", true));
            check(Files.isRegularFile(where[0].resolve("first1.json")) && store.list().equals(List.of(second, first)), "saved as files, newest first");
            try {
                store.write(TeamTemplates.capture("third3", "first", 300, agents, layout, "nilmod", true));
                check(false, "a name that's taken (any case) should be refused");
            } catch (java.io.IOException e) {
                check(e.getMessage().contains("already exists"), e.getMessage());
            }
            store.write(TeamTemplates.capture("first1", "First", 100, agents.subList(0, 1), layout, "nilmod", true));
            check(store.byId("first1").agents().size() == 1 && store.list().size() == 2, "the same id replaces its file");
            store.rename("first1", "  Renamed ");
            check(store.byId("first1").name().equals("Renamed") && store.byName("renamed") != null, "renamed");
            try {
                store.rename("first1", "SECOND");
                check(false, "renaming onto another template's name should be refused");
            } catch (java.io.IOException expected) {
                // refused
            }
            Files.writeString(where[0].resolve("broken.json"), "{oops", StandardCharsets.UTF_8);
            Files.writeString(where[0].resolve("Bad Name.json"), TeamTemplates.encode(second), StandardCharsets.UTF_8);
            Files.writeString(where[0].resolve("notes.txt"), "hello", StandardCharsets.UTF_8);
            store.reload();
            check(store.list().size() == 2, "broken files, bad names and other files are skipped: " + store.list().size());
            store.delete("second2");
            check(store.byId("second2") == null && !Files.exists(where[0].resolve("second2.json")), "deleted");
            where[0] = dir.resolve("moved");
            check(store.list().isEmpty(), "a moved data folder is read afresh");
        } finally {
            Attachments.deleteTree(dir);
        }
    }

    // ── Workspace and phone ───────────────────────────────────────────────

    static void workspace(RemoteTests.Rig rig) throws Exception {
        GpuWorkspace app = rig.app;
        int before = rig.ui(() -> app.agents.size());
        String project = rig.ui(app::projectName);
        TeamTemplates.Template saved = rig.ui(() -> app.saveTemplate("Demo team", true, false));
        check(saved != null && saved.agents().size() == before && Files.isRegularFile(app.templates.folder().resolve(saved.id() + ".json")), "saved from the workspace into its template folder");
        check(!app.templates.folder().startsWith(Path.of(System.getProperty("user.home"), ".local/share/pointbridge")), "demos never write the real data folder: " + app.templates.folder());
        check(rig.ui(() -> app.saveTemplate("demo TEAM", true, false)).id().equals(saved.id()), "a taken name returns that template without saving");

        rig.ui(() -> { app.busy = true; return null; });
        check(rig.ui(() -> app.applyTemplate(saved.id(), TeamTemplates.Mode.REPLACE)) == null && rig.ui(() -> app.agents.size()) == before, "replacing the team is refused while something runs");
        rig.ui(() -> { app.busy = false; app.unsaved = false; return null; });

        TeamTemplates.Applied added = rig.ui(() -> app.applyTemplate(saved.id(), TeamTemplates.Mode.ADD));
        check(added != null && rig.ui(() -> app.agents.size()) == before * 2 && rig.ui(() -> app.unsaved), "added, and the team is unsaved like any edit");
        check(rig.ui(() -> app.selection.containsAll(added.agentIds())), "the added agents are selected");
        String key = rig.ui(() -> Conversations.agentKey(app.agents.getFirst().id()));
        TeamTemplates.Applied replaced = rig.ui(() -> app.applyTemplate(saved.id(), TeamTemplates.Mode.REPLACE));
        check(replaced != null && rig.ui(() -> app.agents.size()) == before && rig.ui(() -> app.layout.root().id).equals(replaced.mainBubble()), "replaced the whole team");
        check(rig.ui(() -> app.agent(Conversations.targetId(key))) == null, "the old agents are gone");
        check(project != null && !project.isBlank(), "the project has a name for placeholders");
    }

    static void endpoints(RemoteTests.Rig rig) throws Exception {
        var snapshot = rig.json(rig.get("/v1/state"));
        List<Object> listed = Json.list(snapshot, "templates");
        check(listed != null && listed.size() == 1 && "Demo team".equals(Json.str(listed.getFirst(), "name")) && Json.num(listed.getFirst(), "agents") != null
                && Json.num(listed.getFirst(), "bubbles") != null && Json.num(listed.getFirst(), "created") != null, "the snapshot lists templates with counts: " + listed);

        var saved = rig.json(rig.post("/v1/template/save", "{\"name\":\"From phone\"}"));
        check(Boolean.TRUE.equals(saved.get("ok")) && "From phone".equals(Json.str(saved, "data", "name")) && Json.str(saved, "message").contains("Saved template"), "save: " + saved);
        String id = Json.str(saved, "data", "id");
        var taken = rig.json(rig.post("/v1/template/save", "{\"name\":\"from PHONE\"}"));
        check(Boolean.FALSE.equals(taken.get("ok")) && Json.bool(taken, "data", "exists") && id.equals(Json.str(taken, "data", "id")), "a taken name answers exists: " + taken);
        var overwritten = rig.json(rig.post("/v1/template/save", "{\"name\":\"From phone\",\"overwrite\":true,\"placeholders\":false}"));
        check(Boolean.TRUE.equals(overwritten.get("ok")) && id.equals(Json.str(overwritten, "data", "id")), "overwrite keeps the id: " + overwritten);

        int before = rig.ui(() -> rig.app.agents.size());
        var added = rig.json(rig.post("/v1/template/apply", "{\"id\":\"" + id + "\",\"mode\":\"add\"}"));
        check(Boolean.TRUE.equals(added.get("ok")) && Json.list(added, "data", "agents").size() == before && Json.str(added, "data", "main") != null, "apply add: " + added);
        check(rig.ui(() -> rig.app.agents.size()) == before * 2, "the team grew");
        var replaced = rig.json(rig.post("/v1/template/apply", "{\"id\":\"" + id + "\",\"mode\":\"replace\"}"));
        check(Boolean.TRUE.equals(replaced.get("ok")) && rig.ui(() -> rig.app.agents.size()) == before, "apply replace: " + replaced);
        check(rig.post("/v1/template/apply", "{\"id\":\"" + id + "\",\"mode\":\"merge\"}").statusCode() == 400, "an unknown mode is a bad request");
        var missing = rig.json(rig.post("/v1/template/apply", "{\"id\":\"nope\",\"mode\":\"add\"}"));
        check(Boolean.FALSE.equals(missing.get("ok")) && Json.str(missing, "error").contains("no longer exists"), "an unknown template is refused: " + missing);
        rig.ui(() -> { rig.app.busy = true; return null; });
        var busy = rig.json(rig.post("/v1/template/apply", "{\"id\":\"" + id + "\",\"mode\":\"replace\"}"));
        check(Boolean.FALSE.equals(busy.get("ok")) && Json.str(busy, "error").contains("nothing is running"), "replace refused while something runs: " + busy);
        rig.ui(() -> { rig.app.busy = false; return null; });

        var renamed = rig.json(rig.post("/v1/template/rename", "{\"id\":\"" + id + "\",\"name\":\"Phone layout\"}"));
        check(Boolean.TRUE.equals(renamed.get("ok")) && rig.ui(() -> rig.app.templates.byId(id).name()).equals("Phone layout"), "rename: " + renamed);
        var clash = rig.json(rig.post("/v1/template/rename", "{\"id\":\"" + id + "\",\"name\":\"demo team\"}"));
        check(Boolean.FALSE.equals(clash.get("ok")) && Json.str(clash, "error").contains("already exists"), "rename onto a taken name: " + clash);
        check(rig.post("/v1/template/save", "{\"name\":\"   \"}").statusCode() == 400, "a blank name is a bad request");

        var deleted = rig.json(rig.post("/v1/template/delete", "{\"id\":\"" + id + "\"}"));
        check(Boolean.TRUE.equals(deleted.get("ok")) && rig.ui(() -> rig.app.templates.byId(id)) == null, "delete: " + deleted);
        var again = rig.json(rig.post("/v1/template/delete", "{\"id\":\"" + id + "\"}"));
        check(Boolean.FALSE.equals(again.get("ok")), "deleting twice is refused");
        HttpResponse<String> state = rig.get("/v1/state");
        check(Json.list(rig.json(state), "templates").size() == 1, "the snapshot follows");
    }
}
