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
        agentClipboard();
        System.out.println("PASS: manager promotion, cycle rejection, reporting changes, canvas persistence and painting, shared bubbles (controllers, loops, reporting lines, old and new saves), agent clipboard (round trip, arrangement, fallbacks, numbered names)");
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
