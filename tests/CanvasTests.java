import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.List;

public class CanvasTests {
    public static void main(String[] args)throws Exception{
        var team=Team.defaults();
        var changed=Team.assignManager(team,"ui",Set.of("lead","core"));
        if(!changed.stream().filter(a->a.id().equals("ui")).findFirst().orElseThrow().parent().isEmpty())throw new AssertionError("Head promotion failed");
        Team.validate(changed);
        try{Team.assignManager(team,"ui",Set.of("lead"));throw new AssertionError("Cycle allowed");}catch(IllegalArgumentException expected){}
        var nested=Team.assignManager(team,"ui",Set.of("core"));
        if(!nested.get(2).parent().equals("ui"))throw new AssertionError("Reporting line not updated");
        Path dir=Files.createTempDirectory("pointbridge-canvas-");Path file=dir.resolve("canvas.properties");
        try{
            SwingUtilities.invokeAndWait(()->{
                Theme.install();
                var canvas=new TeamCanvas(file,new HashMap<>(),id->{},point->{},(id,reports)->{});
                canvas.update(team);canvas.place("ui",new Point(510,310));canvas.setSize(900,600);
                try{canvas.save();var reloaded=new TeamCanvas(file,new HashMap<>(),id->{},point->{},(id,reports)->{});reloaded.update(team);reloaded.load();reloaded.save();Properties saved=new Properties();try(var reader=Files.newBufferedReader(file)){saved.load(reader);}if(!"510,310".equals(saved.getProperty("pos.ui")))throw new AssertionError("Position lost on reload");}catch(Exception e){throw new RuntimeException(e);}
                BufferedImage image=new BufferedImage(900,600,BufferedImage.TYPE_INT_RGB);var g=image.createGraphics();canvas.paint(g);g.dispose();
                Set<Integer> colors=new HashSet<>();for(int y=0;y<600;y+=3)for(int x=0;x<900;x+=3)colors.add(image.getRGB(x,y));if(colors.size()<20)throw new AssertionError("Canvas did not paint nodes");
            });
        }finally{Files.deleteIfExists(file);Files.delete(dir);}
        sharedBubbles();
        connections();
        agentClipboard();
        System.out.println("PASS: manager promotion, cycle rejection, reporting changes, canvas persistence and painting, shared bubbles (controllers, loops, reporting lines, old and new saves), connection modes (hierarchy, both, talk; edits, loops, promotion, dissolving, grouping, saves, toasts), agent clipboard (round trip, arrangement, fallbacks, numbered names)");
    }

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    /** Copied agents survive the clipboard with their settings and arrangement; junk and unknown values fall back safely. */
    static void agentClipboard() {
        var positions = new HashMap<String, java.awt.geom.Point2D.Float>();
        positions.put("a", new java.awt.geom.Point2D.Float(100, 50));
        positions.put("b", new java.awt.geom.Point2D.Float(140, 90));
        List<Team.Agent> picked = List.of(
                new Team.Agent("a", "Fetcher \"one\"", "opencode", "opencode/big-pickle", "Reads files\nand reports back.", "lead", "high", "--dir 'my files'"),
                new Team.Agent("b", "Reviewer", "claude", "opus", "", "lead", "max", "--dangerously-skip-permissions"));
        String text = AgentClipboard.encode(picked, positions);
        check(text.startsWith(AgentClipboard.HEADER), "clipboard header");
        var back = AgentClipboard.decode(text.replace("\n", "\r\n"));
        check(back != null && back.size() == 2, "decode count");
        var one = back.get(0).agent();
        check(one.name().equals("Fetcher \"one\"") && one.provider().equals("opencode") && one.model().equals("opencode/big-pickle")
                && one.role().equals("Reads files\nand reports back.") && one.effort().equals("high") && one.args().equals("--dir 'my files'"), "settings survive: " + one);
        check(one.id().isEmpty() && one.parent().isEmpty(), "ids and reporting lines aren't copied");
        check(back.get(0).dx() == -20 && back.get(0).dy() == -20 && back.get(1).dx() == 20 && back.get(1).dy() == 20, "arrangement kept around the centre");
        check(AgentClipboard.decode("just some text") == null && AgentClipboard.decode(null) == null && AgentClipboard.decode(AgentClipboard.HEADER) == null, "non-agent text rejected");
        var odd = AgentClipboard.decode(AgentClipboard.HEADER + "\n{\"name\":\"X\",\"provider\":\"skynet\",\"effort\":\"ludicrous\"}\n{\"name\":\"\"}\nnot json");
        check(odd != null && odd.size() == 1 && odd.get(0).agent().provider().equals("claude") && odd.get(0).agent().effort().isEmpty(), "unknown provider/effort fall back, blank names skipped");
        Set<String> taken = new HashSet<>(List.of("planner", "planner 2", "motion"));
        check(AgentClipboard.uniqueName("Planner", taken).equals("Planner 3"), "Planner → Planner 3");
        check(AgentClipboard.uniqueName("Planner 2", taken).equals("Planner 4"), "Planner 2 → Planner 4");
        check(AgentClipboard.uniqueName("Motion", taken).equals("Motion 2"), "Motion → Motion 2");
        check(AgentClipboard.uniqueName("Fresh", taken).equals("Fresh"), "free names kept");
    }

    static String rejects(Runnable change) {
        try { change.run(); } catch (IllegalArgumentException e) { return e.getMessage(); }
        throw new AssertionError("change was allowed");
    }

    static List<Team.Agent> linkAgents() {
        return new ArrayList<>(List.of(
                new Team.Agent("lead", "Lead", "claude", "", "", ""), new Team.Agent("ui", "UI", "claude", "", "", "lead"),
                new Team.Agent("be", "Backend dev", "codex", "", "", "lead"), new Team.Agent("re", "Render dev", "claude", "", "", "lead"),
                new Team.Agent("se", "Searcher", "opencode", "", "", "lead"), new Team.Agent("se2", "Searcher 2", "opencode", "", "", "lead")));
    }

    /** Lead (main) controls Ui and Backend; Backend controls Render; Search takes jobs from Backend and Render. */
    static BubbleLayout linkLayout(List<Team.Agent> agents) {
        BubbleLayout layout = new BubbleLayout();
        var lead = new BubbleLayout.Bubble("b1", "Lead", List.of("lead"));
        var ui = new BubbleLayout.Bubble("b2", "Ui", List.of("ui"));
        var backend = new BubbleLayout.Bubble("b3", "Backend", List.of("be"));
        var render = new BubbleLayout.Bubble("b4", "Render", List.of("re"));
        var search = new BubbleLayout.Bubble("b5", "Search", List.of("se", "se2"));
        ui.parents.add("b1");
        backend.parents.add("b1");
        render.parents.add("b3");
        search.parents.addAll(List.of("b3", "b4"));
        layout.bubbles.addAll(List.of(lead, ui, backend, render, search));
        layout.rootId = "b1";
        for (int i = 0; i < agents.size(); i++) layout.positions.put(agents.get(i).id(), new java.awt.geom.Point2D.Float(i * 60, i * 40));
        layout.reconcile(agents);
        return layout;
    }

    /** What hierarchy says about every pair, for checking communication never changes it. */
    static String hierarchy(BubbleLayout layout, List<Team.Agent> agents) {
        StringBuilder b = new StringBuilder();
        for (var x : layout.bubbles) {
            b.append(x.id).append(" parents=").append(x.parents).append(" children=").append(layout.children(x).stream().map(c -> c.id).toList()).append('\n');
            for (var y : layout.bubbles) b.append(layout.isAncestor(x, y)).append(layout.whyNotParent(x, y)).append(';');
            b.append('\n');
        }
        return b + layout.syncAgents(agents).toString();
    }

    /** Connection modes: a pair of bubbles has one connection, Hierarchy, Hierarchy + communication or Communication, set explicitly. */
    static void connections() throws Exception {
        var agents = linkAgents();
        // 1. BOTH is a controller link with the talk flag; both sides are talk partners.
        BubbleLayout l = linkLayout(agents);
        var lead = l.byId("b1"); var ui = l.byId("b2"); var backend = l.byId("b3"); var render = l.byId("b4"); var search = l.byId("b5");
        l.setConnection(lead, ui, BubbleLayout.Link.BOTH);
        check(ui.parents.equals(List.of("b1")) && ui.talk.equals(Set.of("b1")) && l.connection(lead, ui).mode() == BubbleLayout.Link.BOTH
                && l.connection(ui, lead).controller() == lead, "BOTH: " + ui.parents + " " + ui.talk);
        check(l.talkPartners(lead).equals(List.of(ui)) && l.talkPartners(ui).equals(List.of(lead)) && l.talkPartners(backend).isEmpty(), "talk partners both ways, HIERARCHY gives none");

        // 2. TALK between a bubble and its own ancestor changes nothing about the hierarchy.
        String before = hierarchy(l, agents);
        l.setConnection(render, lead, BubbleLayout.Link.TALK);
        check(l.peers.equals(Set.of(BubbleLayout.pair("b1", "b4"))) && l.connection(lead, render).mode() == BubbleLayout.Link.TALK && l.connection(lead, render).a() == lead, "a peer pair in layout order: " + l.peers);
        check(hierarchy(l, agents).equals(before), "communication never touches the hierarchy");
        check(l.talkPartners(render).equals(List.of(lead)) && l.talkPartners(lead).equals(List.of(ui, render)), "controllers, controlled, then peers: " + l.talkPartners(lead));
        check(l.all().size() == 6 && l.all().getLast().mode() == BubbleLayout.Link.TALK, "every connection once: " + l.all());
        check(l.connections(backend).stream().map(c -> c.other(backend).id).toList().equals(List.of("b1", "b4", "b5")), "a bubble's connections in order");
        check(rejects(() -> l.setConnection(ui, ui, BubbleLayout.Link.TALK)).equals("A bubble can't connect to itself.") && l.whyNotTalk(ui, lead) == null, "talk to itself refused");

        // 3. Switching modes: TALK drops the controller link, BOTH brings it back with a direction; a loop refusal keeps the old one.
        l.setConnection(backend, render, BubbleLayout.Link.TALK);
        check(render.parents.isEmpty() && l.connection(backend, render).mode() == BubbleLayout.Link.TALK, "HIERARCHY → TALK: " + render.parents);
        l.setConnection(backend, render, BubbleLayout.Link.BOTH);
        check(render.parents.equals(List.of("b3")) && render.talk.equals(Set.of("b3")) && !l.peers.contains(BubbleLayout.pair("b3", "b4")), "TALK → BOTH keeps the direction asked for");
        check(rejects(() -> l.setConnection(search, backend, BubbleLayout.Link.HIERARCHY)).contains("loop") && search.parents.equals(List.of("b3", "b4"))
                && l.connection(backend, search).controller() == backend, "a refused reversal leaves the old connection: " + search.parents);
        check(rejects(() -> l.setConnection(ui, lead, BubbleLayout.Link.BOTH)).startsWith("The main bubble takes requests from you") && ui.talk.contains("b1"), "the main bubble can't be controlled");
        l.setConnection(backend, search, BubbleLayout.Link.BOTH);
        check(search.parents.equals(List.of("b3", "b4")) && search.talk.equals(Set.of("b3")), "a controller keeps its place when its mode changes: " + search.parents);
        l.setConnection(render, search, null);
        check(search.parents.equals(List.of("b3")), "null removes a connection");

        // 4. Replacing controllers: kept ones keep their communication.
        BubbleLayout l4 = linkLayout(agents);
        l4.setConnection(l4.byId("b1"), l4.byId("b2"), BubbleLayout.Link.BOTH);
        l4.setParents(l4.byId("b2"), List.of(l4.byId("b1"), l4.byId("b3")));
        check(l4.byId("b2").talk.equals(Set.of("b1")), "a kept controller keeps its talk flag");
        String message = l4.controllersMessage(l4.byId("b2"), List.of(l4.byId("b3")), l4.byId("b2").talk);
        l4.setParents(l4.byId("b2"), List.of(l4.byId("b3")));
        check(l4.byId("b2").talk.isEmpty() && message.equals("“Backend” now has power over “Ui”, and they can no longer ask each other for help"), "a removed one's goes: " + message);

        // 5. Dissolving a bubble: its children inherit its controllers without talk; its peers and talk entries go.
        BubbleLayout l5 = linkLayout(agents);
        l5.setConnection(l5.byId("b1"), l5.byId("b3"), BubbleLayout.Link.BOTH);
        l5.setConnection(l5.byId("b3"), l5.byId("b4"), BubbleLayout.Link.BOTH);
        l5.setConnection(l5.byId("b3"), l5.byId("b2"), BubbleLayout.Link.TALK);
        l5.moveAgent("be", l5.byId("b2"));
        check(l5.byId("b3") == null && l5.byId("b4").parents.equals(List.of("b1")) && l5.byId("b4").talk.isEmpty() && l5.peers.isEmpty(), "dissolved: " + l5.byId("b4").parents + " " + l5.byId("b4").talk + " " + l5.peers);

        // 6. Grouping every member of a bubble renames its talk and peers.
        BubbleLayout l6 = linkLayout(agents);
        l6.setConnection(l6.byId("b1"), l6.byId("b3"), BubbleLayout.Link.BOTH);
        l6.setConnection(l6.byId("b3"), l6.byId("b4"), BubbleLayout.Link.BOTH);
        l6.setConnection(l6.byId("b3"), l6.byId("b2"), BubbleLayout.Link.TALK);
        var replaced = l6.group("Servers", Set.of("be"));
        check(replaced.parents.equals(List.of("b1")) && replaced.talk.equals(Set.of("b1")) && l6.byId("b4").parents.equals(List.of(replaced.id))
                && l6.byId("b4").talk.equals(Set.of(replaced.id)) && l6.peers.equals(Set.of(BubbleLayout.pair(replaced.id, "b2"))), "renamed: " + replaced.talk + " " + l6.byId("b4").talk + " " + l6.peers);
        var sub = l6.group("Sub", Set.of("lead"));
        check(sub.talk.isEmpty() && sub.parents.isEmpty() && l6.root() == sub && replaced.talk.equals(Set.of(sub.id)), "a new main bubble has no talk; its child's flag follows the rename");

        // 7. Promotion: the old main's BOTH link turns around with its communication; a peer pair with the new main becomes BOTH.
        BubbleLayout l7 = linkLayout(agents);
        var m7 = l7.byId("b1"); var b7 = l7.byId("b3"); var r7 = l7.byId("b4"); var s7 = l7.byId("b5");
        l7.setConnection(m7, b7, BubbleLayout.Link.BOTH);
        l7.setConnection(r7, s7, BubbleLayout.Link.BOTH);
        l7.setConnection(s7, l7.byId("b2"), BubbleLayout.Link.TALK);
        String rootToast = l7.rootMessage(s7);
        l7.setRoot(s7);
        check(l7.root() == s7 && s7.parents.isEmpty() && s7.talk.isEmpty() && m7.parents.equals(List.of("b5")) && m7.talk.isEmpty(), "promoted S: " + m7.parents + " " + m7.talk);
        check(rootToast.equals("“Search” is now the main bubble; “Render” can no longer ask it for help"), "the toast names who lost communication: " + rootToast);
        BubbleLayout l7b = linkLayout(agents);
        l7b.setConnection(l7b.byId("b1"), l7b.byId("b2"), BubbleLayout.Link.BOTH);
        l7b.setRoot(l7b.byId("b2"));
        check(l7b.byId("b1").parents.equals(List.of("b2")) && l7b.byId("b1").talk.equals(Set.of("b2")), "old main → B BOTH becomes B → old main with talk");
        BubbleLayout l7c = linkLayout(agents);
        l7c.setConnection(l7c.byId("b1"), l7c.byId("b4"), BubbleLayout.Link.TALK);
        l7c.setRoot(l7c.byId("b4"));
        check(l7c.byId("b1").parents.equals(List.of("b4")) && l7c.byId("b1").talk.equals(Set.of("b4")) && l7c.peers.isEmpty(), "a peer pair with the new main becomes BOTH: " + l7c.peers);

        // 8, 9. Saves: talk and peers round-trip; a layout without communication saves exactly the 0.9.8 keys; hand-edits are repaired.
        Path dir = Files.createTempDirectory("pointbridge-links-");
        Path file = dir.resolve("bubbles.properties");
        try {
            BubbleLayout plain = linkLayout(agents);
            plain.save(file);
            Properties saved = new Properties();
            try (var r = Files.newBufferedReader(file)) { saved.load(r); }
            Set<String> keys = new TreeSet<>();
            for (Object k : saved.keySet()) keys.add(((String) k).replaceFirst("^\\d+\\.", "N.").replaceFirst("^pos\\..*", "pos"));
            check(keys.equals(new TreeSet<>(Set.of("pos", "count", "root", "N.id", "N.name", "N.members", "N.parents", "N.parent", "N.anchor"))), "no communication keys when there is none: " + keys);
            BubbleLayout old = new BubbleLayout();
            old.load(file, agents);
            check(old.peers.isEmpty() && old.bubbles.stream().allMatch(b -> b.talk.isEmpty()), "a 0.9.8 save loads with no communication");

            BubbleLayout linked = linkLayout(agents);
            linked.setConnection(linked.byId("b3"), linked.byId("b5"), BubbleLayout.Link.BOTH);
            linked.setConnection(linked.byId("b2"), linked.byId("b4"), BubbleLayout.Link.TALK);
            linked.save(file);
            saved = new Properties();
            try (var r = Files.newBufferedReader(file)) { saved.load(r); }
            int si = linked.bubbles.indexOf(linked.byId("b5"));
            check("b3".equals(saved.getProperty(si + ".talk")) && "b2|b4".equals(saved.getProperty("peers")), "saved: " + saved);
            BubbleLayout back = new BubbleLayout();
            back.load(file, agents);
            check(back.byId("b5").talk.equals(Set.of("b3")) && back.peers.equals(Set.of("b2|b4")), "round trip");

            saved.setProperty(linked.bubbles.indexOf(linked.byId("b2")) + ".talk", "b3");      // not a controller of Ui
            saved.setProperty("peers", "b4|b2,b9|b1,b3|b3,b1|b3");                          // reversed, unknown, self, hierarchy-linked
            try (var w = Files.newBufferedWriter(file)) { saved.store(w, null); }
            BubbleLayout edited = new BubbleLayout();
            edited.load(file, agents);
            check(edited.byId("b2").talk.isEmpty() && edited.peers.equals(Set.of("b2|b4")) && edited.byId("b3").talk.equals(Set.of("b1")), "hand-edits repaired: " + edited.peers + " " + edited.byId("b3").talk);
            StringBuilder many = new StringBuilder();
            for (int i = 0; i < 2001; i++) many.append(i == 0 ? "" : ",").append("b2|b4");
            saved.setProperty("peers", many.toString());
            try (var w = Files.newBufferedWriter(file)) { saved.store(w, null); }
            BubbleLayout flooded = new BubbleLayout();
            flooded.load(file, agents);
            check(flooded.peers.isEmpty(), "more than 2000 peers are ignored");
        } finally {
            Files.deleteIfExists(file);
            Files.delete(dir);
        }

        // 10. The dialog's Save: all of a bubble's connections at once, refused as a whole, controller order from the list.
        BubbleLayout l10 = linkLayout(agents);
        var s10 = l10.byId("b5");
        l10.applyConnections(s10, List.of(new BubbleLayout.Edge("b4", BubbleLayout.Link.BOTH, true), new BubbleLayout.Edge("b3", BubbleLayout.Link.HIERARCHY, true),
                new BubbleLayout.Edge("b2", BubbleLayout.Link.TALK, false)));
        check(s10.parents.equals(List.of("b4", "b3")) && s10.talk.equals(Set.of("b4")) && l10.peers.equals(Set.of("b2|b5")), "applied in order: " + s10.parents);
        List<BubbleLayout.Connection> was = l10.connections(s10);
        String refused = rejects(() -> l10.applyConnections(s10, List.of(new BubbleLayout.Edge("b3", BubbleLayout.Link.HIERARCHY, true), new BubbleLayout.Edge("b3x", BubbleLayout.Link.TALK, false))));
        check(refused.equals("That bubble no longer exists."), "unknown bubble: " + refused);
        refused = rejects(() -> l10.applyConnections(l10.byId("b4"), List.of(new BubbleLayout.Edge("b5", BubbleLayout.Link.HIERARCHY, false), new BubbleLayout.Edge("b5", BubbleLayout.Link.TALK, false))));
        check(refused.contains("twice"), "a bubble listed twice: " + refused);
        refused = rejects(() -> l10.applyConnections(l10.byId("b2"), List.of(new BubbleLayout.Edge("b3", BubbleLayout.Link.HIERARCHY, true), new BubbleLayout.Edge("b5", BubbleLayout.Link.HIERARCHY, true), new BubbleLayout.Edge("b4", BubbleLayout.Link.HIERARCHY, false))));
        check(refused.contains("loop") && l10.connections(s10).equals(was) && l10.byId("b2").parents.equals(List.of("b1")), "two edges that loop together are refused as a whole: " + refused);
        l10.applyConnections(l10.byId("b3"), List.of(new BubbleLayout.Edge("b1", BubbleLayout.Link.HIERARCHY, true), new BubbleLayout.Edge("b5", BubbleLayout.Link.BOTH, false)));
        check(l10.byId("b4").parents.isEmpty() && s10.parents.equals(List.of("b4", "b3")) && s10.talk.equals(Set.of("b4", "b3")), "a left-out bubble is disconnected; a controlled one keeps its place: " + s10.parents);

        // 11. Toasts.
        var X = new BubbleLayout.Bubble("x", "Lead", List.of()); var Y = new BubbleLayout.Bubble("y", "Ui", List.of());
        BubbleLayout.Link H = BubbleLayout.Link.HIERARCHY, B = BubbleLayout.Link.BOTH, T = BubbleLayout.Link.TALK;
        String[][] toasts = {
                {null, "H", "“Lead” now has power over “Ui”"},
                {null, "B", "“Lead” now has power over “Ui”, and their agents can ask each other for help"},
                {null, "T", "“Lead” and “Ui” can now ask each other for help"},
                {"H", "B", "“Lead” and “Ui” can now also ask each other for help"},
                {"B", "H", "“Lead” and “Ui” can no longer ask each other for help; “Lead” still has power over “Ui”"},
                {"H", "T", "“Lead” no longer has power over “Ui”; they can ask each other for help"},
                {"B", "T", "“Lead” no longer has power over “Ui”; they can ask each other for help"},
                {"T", "H", "“Lead” now has power over “Ui”, and they no longer ask each other for help"},
                {"T", "B", "“Lead” now has power over “Ui”; they can still ask each other for help"},
                {"H", null, "“Ui” no longer reports to “Lead”"},
                {"B", null, "“Ui” no longer reports to “Lead”, and they can no longer ask each other for help"},
                {"T", null, "“Lead” and “Ui” can no longer ask each other for help"},
                {"H", "H", null}};
        Map<String, BubbleLayout.Link> modes = Map.of("H", H, "B", B, "T", T);
        for (String[] t : toasts) {
            String got = BubbleLayout.connectionMessage(X, Y, t[0] == null ? null : modes.get(t[0]), t[1] == null ? null : modes.get(t[1]));
            check(Objects.equals(got, t[2]), t[0] + " → " + t[1] + ": " + got);
        }
        check(BubbleLayout.connectionMessage(new BubbleLayout.Connection(X, Y, X, Y, H), new BubbleLayout.Connection(Y, X, Y, X, H)).equals("“Ui” now has power over “Lead”"), "reversal");
        BubbleLayout l11 = linkLayout(agents);
        var s11 = l11.byId("b5");
        var c11 = l11.connections(s11);
        l11.applyConnections(s11, List.of(new BubbleLayout.Edge("b3", BubbleLayout.Link.BOTH, true), new BubbleLayout.Edge("b2", BubbleLayout.Link.TALK, false), new BubbleLayout.Edge("b1", BubbleLayout.Link.HIERARCHY, true)));
        String several = BubbleLayout.connectionsMessage(s11, c11, l11.connections(s11));
        check(several.equals("Updated “Search”'s connections: “Backend” and “Search” can now also ask each other for help; “Lead” now has power over “Search”; and 2 more"), "several changes: " + several);
        check(BubbleLayout.connectionsMessage(s11, l11.connections(s11), l11.connections(s11)) == null, "no change: no toast");
        var c11b = l11.connections(s11);
        l11.applyConnections(s11, List.of(new BubbleLayout.Edge("b1", BubbleLayout.Link.HIERARCHY, true), new BubbleLayout.Edge("b3", BubbleLayout.Link.BOTH, true), new BubbleLayout.Edge("b2", BubbleLayout.Link.TALK, false)));
        check(BubbleLayout.connectionsMessage(s11, c11b, l11.connections(s11)).equals("“Search” now takes jobs from “Lead” and “Backend”"), "only the order: " + BubbleLayout.connectionsMessage(s11, c11b, l11.connections(s11)));
        check(BubbleLayout.controllersMessage(Y, List.of(X)).equals("“Lead” now has power over “Ui”") && BubbleLayout.controllersMessage(Y, List.of()).equals("“Ui” no longer reports to a bubble"), "controllersMessage unchanged");

        // 12. Breaking a hand-made loop never touches peers.
        BubbleLayout l12 = linkLayout(agents);
        l12.setConnection(l12.byId("b2"), l12.byId("b4"), BubbleLayout.Link.TALK);
        l12.setConnection(l12.byId("b3"), l12.byId("b5"), BubbleLayout.Link.BOTH);
        l12.byId("b3").parents.add("b5"); // a hand-made loop: Search → Backend → Search
        l12.reconcile(agents);
        for (var b : l12.bubbles) {
            check(b.parents.containsAll(b.talk), "talk stays within parents: " + b.name);
            for (var p : l12.parentsOf(b)) check(!l12.isAncestor(b, p), "no loops: " + b.name);
        }
        check(l12.byId("b5").parents.isEmpty() && l12.byId("b5").talk.isEmpty() && l12.peers.equals(Set.of("b2|b4")), "the dropped link's talk flag goes, peers stay: " + l12.byId("b5").parents + " " + l12.peers);
    }

    /** A utility bubble two teams control: the graph stays acyclic, reporting lines follow the first controller, saves keep the list. */
    static void sharedBubbles() throws Exception {
        List<Team.Agent> agents = new ArrayList<>(List.of(
                new Team.Agent("lead", "Lead", "claude", "", "", ""),
                new Team.Agent("ui", "UI", "claude", "", "", "lead"),
                new Team.Agent("core", "Core", "codex", "", "", "lead"),
                new Team.Agent("fetch", "Fetcher", "codex", "", "", "lead"),
                new Team.Agent("fetch2", "Fetcher 2", "claude", "", "", "lead")));
        BubbleLayout layout = new BubbleLayout();
        var main = new BubbleLayout.Bubble("b1", "Main", List.of("lead"));
        var ui = new BubbleLayout.Bubble("b2", "UI team", List.of("ui"));
        var core = new BubbleLayout.Bubble("b3", "Core team", List.of("core"));
        var utility = new BubbleLayout.Bubble("b4", "Utility", List.of("fetch", "fetch2"));
        ui.parents.add("b1");
        core.parents.add("b1");
        utility.parents.add("b2");
        layout.bubbles.addAll(List.of(main, ui, core, utility));
        layout.rootId = "b1";
        for (int i = 0; i < agents.size(); i++) layout.positions.put(agents.get(i).id(), new java.awt.geom.Point2D.Float(i * 60, i * 40));
        layout.reconcile(agents);

        layout.addParent(utility, core);
        check(utility.parents.equals(List.of("b2", "b3")) && utility.parent().equals("b2"), "a second controller is added after the first: " + utility.parents);
        layout.addParent(utility, core);
        check(utility.parents.size() == 2, "adding an existing controller does nothing");
        check(layout.children(ui).contains(utility) && layout.children(core).contains(utility), "both controllers list the shared bubble");
        check(layout.parentOf(utility) == ui && layout.parentsOf(utility).equals(List.of(ui, core)), "primary and all controllers");
        check(layout.isAncestor(main, utility) && layout.isAncestor(core, utility) && !layout.isAncestor(utility, core), "ancestry follows every path");

        check(rejects(() -> layout.addParent(core, utility)).contains("loop"), "a loop through the second controller is rejected");
        check(rejects(() -> layout.setParents(utility, List.of(ui, utility))).contains("itself"), "a bubble can't control itself");
        check(rejects(() -> layout.setParents(main, List.of(ui))).contains("main bubble"), "the main bubble has no controllers");
        check(utility.parents.equals(List.of("b2", "b3")), "a rejected change leaves the list as it was");
        check(layout.whyNotParent(core, utility) != null && layout.whyNotParent(utility, main) == null, "whyNotParent explains the chooser's disabled rows");

        List<Team.Agent> synced = layout.syncAgents(agents);
        Team.validate(synced);
        check(synced.stream().filter(a -> a.id().equals("fetch")).findFirst().orElseThrow().parent().equals("ui"), "the shared lead reports to its first controller's lead");
        check(synced.stream().filter(a -> a.id().equals("fetch2")).findFirst().orElseThrow().parent().equals("fetch"), "teammates report to their lead");

        // Saves keep the list; an older save with one parent still loads.
        Path dir = Files.createTempDirectory("pointbridge-shared-");
        Path file = dir.resolve("bubbles.properties");
        try {
            layout.save(file);
            Properties saved = new Properties();
            try (var r = Files.newBufferedReader(file)) { saved.load(r); }
            int index = layout.bubbles.indexOf(utility);
            check("b2,b3".equals(saved.getProperty(index + ".parents")) && "b2".equals(saved.getProperty(index + ".parent")), "saved as a list plus the primary for older readers");
            BubbleLayout loaded = new BubbleLayout();
            loaded.load(file, agents);
            check(loaded.byId("b4").parents.equals(List.of("b2", "b3")), "controllers reload in order: " + loaded.byId("b4").parents);
            saved.remove(index + ".parents");
            try (var w = Files.newBufferedWriter(file)) { saved.store(w, null); }
            BubbleLayout old = new BubbleLayout();
            old.load(file, agents);
            check(old.byId("b4").parents.equals(List.of("b2")) && old.byId("b2").parents.equals(List.of("b1")), "a single-parent save loads as a one-item list");
            // A saved loop (edited by hand) is broken on load; the main bubble loses any controllers.
            saved.setProperty(layout.bubbles.indexOf(ui) + ".parents", "b1,b4");
            saved.setProperty(layout.bubbles.indexOf(main) + ".parents", "b3");
            try (var w = Files.newBufferedWriter(file)) { saved.store(w, null); }
            BubbleLayout looped = new BubbleLayout();
            looped.load(file, agents);
            check(looped.byId("b1").parents.isEmpty(), "the main bubble has no controllers after loading");
            for (var b : looped.bubbles) for (var p : looped.parentsOf(b)) check(!looped.isAncestor(b, p), "no loops after loading: " + b.name + " → " + p.name);
        } finally {
            Files.deleteIfExists(file);
            Files.delete(dir);
        }

        // Dissolving a controller hands its place to its own controllers; replacing a bubble renames the link.
        layout.moveAgent("core", ui);
        check(layout.byId("b3") == null && utility.parents.equals(List.of("b2", "b1")), "an emptied controller is replaced by its controllers, without duplicates: " + utility.parents);
        var replaced = layout.group("Interface", Set.of("ui", "core"));
        check(utility.parents.getFirst().equals(replaced.id), "grouping every member of a controller keeps the link: " + utility.parents);
        layout.setRoot(utility);
        check(utility.parents.isEmpty() && layout.root() == utility && !layout.byId("b1").parents.isEmpty(), "a promoted shared bubble drops its controllers");
        for (var b : layout.bubbles) for (var p : layout.parentsOf(b)) check(!layout.isAncestor(b, p), "still acyclic after promotion");
        check(BubbleLayout.controllersMessage(utility, List.of(ui, main)).equals("“Utility” now takes jobs from “UI team” and “Main”"), "toast wording: " + BubbleLayout.controllersMessage(utility, List.of(ui, main)));
    }
}
