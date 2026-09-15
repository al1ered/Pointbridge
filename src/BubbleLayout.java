import java.awt.geom.Point2D;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Bubbles (teams) and their hierarchy. Every agent lives in exactly one bubble. Bubbles form a
 * directed acyclic graph under one main bubble that receives the user's requests: a bubble can be
 * controlled by several bubbles (a shared utility team serving two others), each of which may hand
 * it jobs. Agent-level reporting lines ({@link Team.Agent#parent()}) are derived from each bubble's
 * primary (first) controller by {@link #syncAgents}, so they stay a single-headed tree and older code
 * and saved teams stay valid.
 */
final class BubbleLayout {
    static final class Bubble {
        final String id;
        String name;
        final LinkedHashSet<String> members = new LinkedHashSet<>();
        /** Ids of the bubbles with power over this one, in order (the first is its primary parent); empty for the main bubble and unattached bubbles. */
        final List<String> parents = new ArrayList<>();
        /** Anchor the members float around, in world units. NaN until placed. */
        float x = Float.NaN, y = Float.NaN;

        Bubble(String id, String name, Collection<String> members) {
            this.id = id;
            this.name = name;
            this.members.addAll(members);
        }

        /** The primary parent's id, or "". */
        String parent() { return parents.isEmpty() ? "" : parents.getFirst(); }

        /** Replaces the controllers (duplicates dropped, order kept). */
        void parents(Collection<String> ids) {
            List<String> unique = List.copyOf(new LinkedHashSet<>(ids));
            parents.clear();
            parents.addAll(unique);
        }

        @Override public String toString() { return name; }
    }

    final Map<String, Point2D.Float> positions = new LinkedHashMap<>();
    final List<Bubble> bubbles = new ArrayList<>();
    /** Id of the main bubble; resolved lazily when missing. */
    String rootId = "";
    private boolean hierarchyLoaded;

    // ── Queries ───────────────────────────────────────────────────────────

    Bubble byId(String id) {
        for (Bubble b : bubbles) if (b.id.equals(id)) return b;
        return null;
    }

    Bubble groupOf(String agent) {
        return bubbles.stream().filter(b -> b.members.contains(agent)).findFirst().orElse(null);
    }

    Bubble root() {
        Bubble root = byId(rootId);
        if (root == null && !bubbles.isEmpty()) {
            root = bubbles.stream().filter(b -> b.parents.isEmpty()).findFirst().orElse(bubbles.getFirst());
            rootId = root.id;
        }
        return root;
    }

    /** The primary parent (the first controller that exists), or null. */
    Bubble parentOf(Bubble b) {
        if (b == null) return null;
        for (String id : b.parents) {
            Bubble p = byId(id);
            if (p != null) return p;
        }
        return null;
    }

    /** Every controller that exists, in order. */
    List<Bubble> parentsOf(Bubble b) {
        List<Bubble> out = new ArrayList<>();
        if (b != null) for (String id : b.parents) {
            Bubble p = byId(id);
            if (p != null) out.add(p);
        }
        return out;
    }

    /** Bubbles {@code parent} has power over (shared ones included). */
    List<Bubble> children(Bubble parent) {
        return bubbles.stream().filter(b -> b != parent && b.parents.contains(parent.id)).toList();
    }

    /** True when {@code ancestor} is {@code b} or above it through any chain of controllers. */
    boolean isAncestor(Bubble ancestor, Bubble b) {
        if (ancestor == null || b == null) return false;
        Set<String> seen = new HashSet<>();
        Deque<Bubble> todo = new ArrayDeque<>(List.of(b));
        while (!todo.isEmpty()) {
            Bubble cur = todo.pop();
            if (cur == ancestor) return true;
            if (!seen.add(cur.id)) continue;
            todo.addAll(parentsOf(cur));
        }
        return false;
    }

    /** Why {@code candidate} can't control {@code child} (the desktop's wording), or null when it can. */
    String whyNotParent(Bubble child, Bubble candidate) {
        if (child == null || candidate == null) return "That bubble no longer exists.";
        if (candidate == child) return "A bubble cannot report to itself.";
        Bubble main = root();
        if (main != null && child.id.equals(main.id)) return "The main bubble takes requests from you. Make another bubble main first.";
        if (isAncestor(child, candidate)) return "That would create a loop: “" + candidate.name + "” already reports to “" + child.name + "”.";
        return null;
    }

    /** The agent that speaks for a bubble (its first member). */
    String lead(Bubble b) { return b.members.isEmpty() ? null : b.members.iterator().next(); }

    Point2D.Float anchor(Bubble b) {
        if (Float.isNaN(b.x) || Float.isNaN(b.y)) {
            float sx = 0, sy = 0;
            int n = 0;
            for (String id : b.members) {
                var p = positions.get(id);
                if (p != null) { sx += p.x; sy += p.y; n++; }
            }
            b.x = n == 0 ? 0 : sx / n;
            b.y = n == 0 ? 0 : sy / n;
        }
        return new Point2D.Float(b.x, b.y);
    }

    // ── Edits ─────────────────────────────────────────────────────────────

    void reconcile(List<Team.Agent> agents) {
        Set<String> ids = new HashSet<>();
        int i = 0;
        for (var a : agents) {
            ids.add(a.id());
            positions.putIfAbsent(a.id(), new Point2D.Float(290 + (i % 2) * 170, 160 + i * 95));
            i++;
        }
        positions.keySet().retainAll(ids);
        Set<String> claimed = new HashSet<>();
        for (var b : bubbles) b.members.removeIf(id -> !ids.contains(id) || !claimed.add(id));
        removeEmpty();
        // Every agent belongs to a bubble.
        List<Bubble> wrapped = new ArrayList<>();
        for (var a : agents) {
            if (claimed.contains(a.id())) continue;
            var p = positions.get(a.id());
            Bubble wrap = new Bubble(UUID.randomUUID().toString(), a.name(), List.of(a.id()));
            wrap.x = p.x;
            wrap.y = p.y;
            bubbles.add(wrap);
            wrapped.add(wrap);
            claimed.add(a.id());
        }
        if (!hierarchyLoaded) {
            deriveHierarchy(agents);
            hierarchyLoaded = true;
        }
        Bubble main = root();
        for (var wrap : wrapped) if (wrap.parents.isEmpty() && wrap != main) wrap.parents.add(main.id);
        for (var b : bubbles) {
            b.parents.removeIf(id -> byId(id) == null || id.equals(b.id));
            b.parents(b.parents);
            anchor(b);
        }
        breakCycles();
        root();
    }

    private void removeEmpty() {
        for (var b : List.copyOf(bubbles)) {
            if (!b.members.isEmpty()) continue;
            // Its children now answer to its own controllers, in its place in their list.
            for (var child : bubbles) {
                int at = child.parents.indexOf(b.id);
                if (at < 0) continue;
                List<String> spliced = new ArrayList<>(child.parents.subList(0, at));
                spliced.addAll(b.parents);
                spliced.addAll(child.parents.subList(at + 1, child.parents.size()));
                spliced.remove(child.id);
                child.parents(spliced);
            }
            bubbles.remove(b);
            if (b.id.equals(rootId)) rootId = "";
        }
    }

    /** Older saves only had agent reporting lines; infer bubble parents from them once. */
    private void deriveHierarchy(List<Team.Agent> agents) {
        Map<String, Team.Agent> byId = new HashMap<>();
        agents.forEach(a -> byId.put(a.id(), a));
        for (var b : bubbles) {
            if (!b.parents.isEmpty()) continue;
            for (String member : b.members) {
                Team.Agent a = byId.get(member);
                if (a == null || a.parent().isEmpty()) continue;
                Bubble up = groupOf(a.parent());
                if (up != null && up != b) { b.parents.add(up.id); break; }
            }
        }
        Team.Agent head = agents.stream().filter(a -> a.parent().isEmpty()).findFirst().orElse(null);
        Bubble headBubble = head == null ? null : groupOf(head.id());
        if (headBubble != null && (rootId.isEmpty() || byId(rootId) == null)) {
            rootId = headBubble.id;
            headBubble.parents.clear();
        }
    }

    /** Keeps the graph acyclic: controllers are re-added in order, skipping any that would close a loop; the main bubble has none. */
    private void breakCycles() {
        Bubble root = byId(rootId);
        Map<Bubble, List<String>> wanted = new LinkedHashMap<>();
        for (var b : bubbles) {
            wanted.put(b, b == root ? List.of() : List.copyOf(new LinkedHashSet<>(b.parents)));
            b.parents.clear();
        }
        wanted.forEach((b, ids) -> {
            for (String id : ids) {
                Bubble p = byId(id);
                if (p != null && p != b && !isAncestor(b, p)) b.parents.add(id);
            }
        });
    }

    /** Forgets every bubble and position (before another project's team loads). */
    void clear() {
        positions.clear();
        bubbles.clear();
        rootId = "";
        hierarchyLoaded = false;
    }

    void seed(List<Team.Agent> agents) {
        reconcile(agents);
    }

    /** The bubbles' controllers are already set (a copy or a template), so reconciling mustn't infer them from reporting lines. */
    void markHierarchyLoaded() { hierarchyLoaded = true; }

    /**
     * Groups agents into a new bubble. Taking every member of a bubble replaces it (keeping its place
     * in the tree); taking part of the main bubble creates a sub-team; otherwise a sibling team.
     */
    Bubble group(String name, Set<String> ids) {
        if (ids.isEmpty() || !positions.keySet().containsAll(ids)) throw new IllegalArgumentException("Select agents first.");
        Bubble main = root();
        Bubble previous = groupOf(ids.iterator().next());
        boolean replaces = previous != null && ids.containsAll(previous.members);
        boolean wasRoot = replaces && main != null && previous == main;
        Bubble created = new Bubble(UUID.randomUUID().toString(), name, ids);
        float sx = 0, sy = 0;
        for (String id : ids) { sx += positions.get(id).x; sy += positions.get(id).y; }
        created.x = sx / ids.size();
        created.y = sy / ids.size();
        if (previous != null) {
            if (replaces || previous != main) created.parents(previous.parents);
            else created.parents.add(previous.id);
        }
        for (var b : bubbles) b.members.removeAll(ids);
        bubbles.add(created);
        if (replaces) for (var child : bubbles) {
            int at = child.parents.indexOf(previous.id);
            if (child != created && at >= 0) {
                List<String> renamed = new ArrayList<>(child.parents);
                renamed.set(at, created.id);
                child.parents(renamed);
            }
        }
        removeEmpty();
        if (wasRoot) { rootId = created.id; created.parents.clear(); }
        created.parents.removeIf(id -> byId(id) == null);
        breakCycles();
        root();
        return created;
    }

    Bubble newBubble(String name, Collection<String> members, float x, float y, String parent) {
        for (var b : bubbles) b.members.removeAll(members);
        Bubble created = new Bubble(UUID.randomUUID().toString(), name, members);
        created.x = x;
        created.y = y;
        if (parent != null && !parent.isEmpty()) created.parents.add(parent);
        bubbles.add(created);
        removeEmpty();
        created.parents.removeIf(id -> byId(id) == null);
        breakCycles();
        root();
        return created;
    }

    /** Moves an agent into another bubble (empty bubbles dissolve and hand their children up). */
    void moveAgent(String agentId, Bubble target) {
        Bubble from = groupOf(agentId);
        if (from == target || target == null) return;
        if (from != null) from.members.remove(agentId);
        target.members.add(agentId);
        removeEmpty();
        breakCycles();
        root();
    }

    /** Makes {@code parent} the only controller of {@code child} (null detaches it from all); rejects loops and parents for the main bubble. */
    void setParent(Bubble child, Bubble parent) {
        setParents(child, parent == null ? List.of() : List.of(parent));
    }

    /** Replaces {@code child}'s controllers, in order; rejects the whole change if any would make a loop, is itself, or targets the main bubble. */
    void setParents(Bubble child, List<Bubble> parents) {
        if (child == null) return;
        List<String> ids = new ArrayList<>();
        for (Bubble p : parents) {
            String why = whyNotParent(child, p);
            if (why != null) throw new IllegalArgumentException(why);
            ids.add(p.id);
        }
        child.parents(ids);
    }

    /** The toast for a bubble's new controllers, shared by the desktop and the phone. */
    static String controllersMessage(Bubble child, List<Bubble> parents) {
        if (parents.isEmpty()) return "“" + child.name + "” no longer reports to a bubble";
        if (parents.size() == 1) return "“" + parents.getFirst().name + "” now has power over “" + child.name + "”";
        List<String> names = new ArrayList<>();
        for (Bubble p : parents) names.add("“" + p.name + "”");
        return "“" + child.name + "” now takes jobs from " + RunnerPrompts.names(names);
    }

    /** Adds {@code parent} as another controller of {@code child} (a no-op when it already is one). */
    void addParent(Bubble child, Bubble parent) {
        if (child == null || parent == null || child.parents.contains(parent.id)) return;
        String why = whyNotParent(child, parent);
        if (why != null) throw new IllegalArgumentException(why);
        child.parents.add(parent.id);
    }

    /** Promotes a bubble to main; the previous main bubble now reports to it. */
    void setRoot(Bubble b) {
        Bubble old = root();
        if (b == null || b == old) return;
        rootId = b.id;
        b.parents.clear();
        if (old != null) old.parents(List.of(b.id));
        breakCycles();
    }

    void setLead(Bubble b, String agentId) {
        if (!b.members.contains(agentId)) return;
        List<String> rest = new ArrayList<>(b.members);
        rest.remove(agentId);
        b.members.clear();
        b.members.add(agentId);
        b.members.addAll(rest);
    }

    /**
     * Agent reporting lines derived from the bubble graph: a bubble's lead reports to the lead of its
     * primary parent bubble (unattached bubbles hang under the main bubble), and teammates report to
     * their lead. Other controllers don't add reporting lines, so this stays a single-headed tree.
     */
    List<Team.Agent> syncAgents(List<Team.Agent> agents) {
        Bubble root = root();
        String head = root == null ? null : lead(root);
        List<Team.Agent> out = new ArrayList<>();
        for (Team.Agent a : agents) {
            Bubble b = groupOf(a.id());
            String parent;
            if (b == null || a.id().equals(head)) parent = a.id().equals(head) || head == null ? "" : head;
            else if (!a.id().equals(lead(b))) parent = lead(b);
            else {
                Bubble up = parentOf(b);
                parent = up == null ? (head == null ? "" : head) : lead(up);
            }
            out.add(a.withParent(parent));
        }
        return out;
    }

    // ── Legacy agent-level helpers (kept for existing callers and tests) ──

    static String leader(Bubble group, List<Team.Agent> agents) {
        return agents.stream().filter(a -> group.members.contains(a.id()) && !group.members.contains(a.parent())).map(Team.Agent::id).findFirst().orElse(group.members.iterator().next());
    }

    static List<Team.Agent> connect(Bubble child, Bubble parent, List<Team.Agent> agents) {
        if (child == parent) throw new IllegalArgumentException("A bubble cannot report to itself.");
        String manager = leader(parent, agents);
        Set<String> roots = new LinkedHashSet<>();
        for (var a : agents) if (child.members.contains(a.id()) && !child.members.contains(a.parent())) roots.add(a.id());
        // Do not implicitly re-root or flatten the team when connecting bubbles.
        if (agents.stream().anyMatch(a -> roots.contains(a.id()) && a.parent().isEmpty()))
            throw new IllegalArgumentException("This bubble contains the head of management. Promote the destination's manager first.");
        return Team.assignManager(agents, manager, roots);
    }

    /** Rounded convex envelope sampled from equal-radius discs around each member. */
    List<Point2D.Float> outline(Bubble bubble) {
        List<Point2D.Float> points = new ArrayList<>();
        for (String id : bubble.members) {
            var c = positions.get(id);
            if (c == null) continue;
            for (int i = 0; i < 32; i++) {
                double a = i * Math.PI / 16;
                points.add(new Point2D.Float(c.x + 32 * (float) Math.cos(a), c.y + 32 * (float) Math.sin(a)));
            }
        }
        points.sort(Comparator.<Point2D.Float>comparingDouble(p -> p.x).thenComparingDouble(p -> p.y));
        List<Point2D.Float> hull = new ArrayList<>();
        for (var p : points) {
            while (hull.size() > 1 && cross(hull.get(hull.size() - 2), hull.getLast(), p) <= 0) hull.removeLast();
            hull.add(p);
        }
        int lower = hull.size();
        for (int i = points.size() - 2; i >= 0; i--) {
            var p = points.get(i);
            while (hull.size() > lower && cross(hull.get(hull.size() - 2), hull.getLast(), p) <= 0) hull.removeLast();
            hull.add(p);
        }
        if (hull.size() > 1) hull.removeLast();
        return hull;
    }

    private static float cross(Point2D.Float a, Point2D.Float b, Point2D.Float c) {
        return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
    }

    // ── Persistence ───────────────────────────────────────────────────────

    /** Import the earlier Swing canvas once without changing or deleting its file. */
    void importLegacy(Path path, List<Team.Agent> agents) throws IOException {
        if (!Files.exists(path)) { seed(agents); return; }
        Properties p = new Properties();
        try (var r = Files.newBufferedReader(path)) { p.load(r); }
        reconcileMembersOnly(agents);
        try {
            for (var a : agents) {
                String raw = p.getProperty("pos." + a.id());
                if (raw != null) {
                    String[] xy = raw.split(",");
                    float x = Float.parseFloat(xy[0]), y = Float.parseFloat(xy[1]);
                    if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException();
                    positions.put(a.id(), new Point2D.Float(x, y));
                }
            }
            int count = Integer.parseInt(p.getProperty("groups", "0"));
            if (count < 0 || count > 30) throw new IllegalArgumentException();
            for (int i = 0; i < count; i++)
                bubbles.add(new Bubble(UUID.randomUUID().toString(), p.getProperty("group." + i + ".name", "Team"), Arrays.asList(p.getProperty("group." + i + ".members", "").split(","))));
            reconcile(agents);
        } catch (RuntimeException e) {
            throw new IOException("Invalid legacy canvas", e);
        }
    }

    private void reconcileMembersOnly(List<Team.Agent> agents) {
        int i = 0;
        for (var a : agents) { positions.putIfAbsent(a.id(), new Point2D.Float(290 + (i % 2) * 170, 160 + i * 95)); i++; }
    }

    void save(Path path) throws IOException {
        Properties p = new Properties();
        positions.forEach((id, v) -> p.setProperty("pos." + id, v.x + "," + v.y));
        p.setProperty("count", "" + bubbles.size());
        p.setProperty("root", root() == null ? "" : root().id);
        for (int i = 0; i < bubbles.size(); i++) {
            var b = bubbles.get(i);
            p.setProperty(i + ".id", b.id);
            p.setProperty(i + ".name", b.name);
            p.setProperty(i + ".members", String.join(",", b.members));
            p.setProperty(i + ".parents", String.join(",", b.parents));
            p.setProperty(i + ".parent", b.parent()); // for versions that read a single parent
            anchor(b);
            p.setProperty(i + ".anchor", b.x + "," + b.y);
        }
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), "bubbles-", ".tmp");
        try {
            try (var w = Files.newBufferedWriter(tmp)) { p.store(w, "Pointbridge bubbles"); }
            try { Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING); }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    void load(Path path, List<Team.Agent> agents) throws IOException {
        if (!Files.exists(path)) { importLegacy(path.resolveSibling("canvas.properties"), agents); return; }
        Properties p = new Properties();
        try (var r = Files.newBufferedReader(path)) { p.load(r); }
        try {
            int count = Integer.parseInt(p.getProperty("count", "0"));
            if (count < 0 || count > 60) throw new IllegalArgumentException();
            positions.clear();
            for (var a : agents) {
                String[] xy = p.getProperty("pos." + a.id(), "250,160").split(",");
                float x = Float.parseFloat(xy[0]), y = Float.parseFloat(xy[1]);
                if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException();
                positions.put(a.id(), new Point2D.Float(x, y));
            }
            bubbles.clear();
            boolean hasHierarchy = p.getProperty("root") != null;
            for (int i = 0; i < count; i++) {
                Bubble b = new Bubble(p.getProperty(i + ".id", UUID.randomUUID().toString()), p.getProperty(i + ".name", "Team"), Arrays.asList(p.getProperty(i + ".members", "").split(",")));
                // Saves before shared bubbles have only ".parent".
                String parents = p.getProperty(i + ".parents", p.getProperty(i + ".parent", ""));
                for (String id : parents.split(",")) if (!id.isBlank()) b.parents.add(id.strip());
                String anchor = p.getProperty(i + ".anchor");
                if (anchor != null) {
                    String[] xy = anchor.split(",");
                    float x = Float.parseFloat(xy[0]), y = Float.parseFloat(xy[1]);
                    if (Float.isFinite(x) && Float.isFinite(y)) { b.x = x; b.y = y; }
                }
                bubbles.add(b);
            }
            rootId = p.getProperty("root", "");
            hierarchyLoaded = hasHierarchy;
            reconcile(agents);
        } catch (RuntimeException e) {
            throw new IOException("Invalid bubble layout", e);
        }
    }
}
