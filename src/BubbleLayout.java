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
 *
 * <p>Every pair of bubbles has at most one connection, in one of three modes: <em>Hierarchy</em> (one controls the
 * other: it's in {@link Bubble#parents}), <em>Hierarchy + communication</em> (the controller is also in the child's
 * {@link Bubble#talk}: the agents on both sides may ask each other for help) or <em>Communication</em> (the pair is in
 * {@link #peers}: no control at all, just a two-way help channel). Only hierarchy counts for loops; communication may join
 * any two bubbles and never changes plans, reporting lines or who hands jobs to whom. Nothing changes mode by itself.
 */
final class BubbleLayout {
    static final class Bubble {
        final String id;
        String name;
        final LinkedHashSet<String> members = new LinkedHashSet<>();
        /** Ids of the bubbles with power over this one, in order (the first is its primary parent); empty for the main bubble and unattached bubbles. */
        final List<String> parents = new ArrayList<>();
        /** Ids of controllers in {@link #parents} whose connection also communicates (Hierarchy + communication); always a subset of parents. */
        final LinkedHashSet<String> talk = new LinkedHashSet<>();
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

    /** A connection's mode: control only, control and communication, or communication only. */
    enum Link { HIERARCHY, BOTH, TALK }

    /**
     * One connection. For HIERARCHY and BOTH {@code controller} has power over {@code child} ({@code a} is the controller,
     * {@code b} the child); for TALK both are null and {@code a}, {@code b} come in layout order.
     */
    record Connection(Bubble controller, Bubble child, Bubble a, Bubble b, Link mode) {
        /** The bubble at the other end from {@code from}. */
        Bubble other(Bubble from) { return a == from ? b : a; }
    }

    /**
     * A connection of one bubble as the Connections dialog and {@code /v1/bubble/connections} give it: the other bubble's
     * id, the mode, and for HIERARCHY/BOTH whether the other bubble controls this one (ignored for TALK).
     */
    record Edge(String other, Link mode, boolean otherControls) {}

    /** Most communication-only pairs a saved layout may list (more are ignored as damaged). */
    static final int MAX_PEERS = 2000;

    final Map<String, Point2D.Float> positions = new LinkedHashMap<>();
    final List<Bubble> bubbles = new ArrayList<>();
    /** Communication-only connections: unordered pairs of bubble ids as "a|b" with a < b. Never also linked through parents. */
    final Set<String> peers = new LinkedHashSet<>();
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

    // ── Connections ───────────────────────────────────────────────────────

    /** The key of an unordered pair in {@link #peers}. */
    static String pair(String x, String y) { return x.compareTo(y) < 0 ? x + "|" + y : y + "|" + x; }

    /** The connection between two bubbles, or null when they aren't connected. */
    Connection connection(Bubble x, Bubble y) {
        if (x == null || y == null || x == y) return null;
        if (y.parents.contains(x.id)) return new Connection(x, y, x, y, y.talk.contains(x.id) ? Link.BOTH : Link.HIERARCHY);
        if (x.parents.contains(y.id)) return new Connection(y, x, y, x, x.talk.contains(y.id) ? Link.BOTH : Link.HIERARCHY);
        if (peers.contains(pair(x.id, y.id))) {
            boolean xFirst = bubbles.indexOf(x) <= bubbles.indexOf(y);
            return new Connection(null, null, xFirst ? x : y, xFirst ? y : x, Link.TALK);
        }
        return null;
    }

    /** {@code b}'s connections: its controllers (in order), then the bubbles it controls, then its communication-only ones (layout order). */
    List<Connection> connections(Bubble b) {
        List<Connection> out = new ArrayList<>();
        if (b == null) return out;
        for (Bubble p : parentsOf(b)) if (p != b) out.add(connection(p, b));
        for (Bubble child : children(b)) out.add(connection(b, child));
        for (Bubble other : bubbles) if (other != b && peers.contains(pair(b.id, other.id))) out.add(connection(b, other));
        return out;
    }

    /** Every connection once: each controller link (bubbles in layout order), then each communication-only pair. */
    List<Connection> all() {
        List<Connection> out = new ArrayList<>();
        for (Bubble b : bubbles) for (Bubble p : parentsOf(b)) if (p != b) out.add(connection(p, b));
        for (String p : peers) {
            int bar = p.indexOf('|');
            Bubble x = bar < 0 ? null : byId(p.substring(0, bar)), y = bar < 0 ? null : byId(p.substring(bar + 1));
            Connection c = connection(x, y);
            if (c != null && c.mode() == Link.TALK) out.add(c);
        }
        return out;
    }

    /** Bubbles whose agents may ask {@code b}'s for help (and be asked): its BOTH and TALK connections, in {@link #connections} order. */
    List<Bubble> talkPartners(Bubble b) {
        List<Bubble> out = new ArrayList<>();
        for (Connection c : connections(b)) if (c.mode() != Link.HIERARCHY) out.add(c.other(b));
        return out;
    }

    /** Why two bubbles can't talk (the desktop's wording), or null: any two different existing bubbles can. */
    String whyNotTalk(Bubble x, Bubble y) {
        if (x == null || y == null || !bubbles.contains(x) || !bubbles.contains(y)) return "That bubble no longer exists.";
        if (x == y) return "A bubble can't connect to itself.";
        return null;
    }

    /** Every bubble's controllers and talk flags, and the peers, to put back when an edit is refused. */
    private record Saved(Map<Bubble, List<String>> parents, Map<Bubble, List<String>> talk, List<String> peers) {}

    private Saved saved() {
        Map<Bubble, List<String>> parents = new IdentityHashMap<>(), talk = new IdentityHashMap<>();
        for (Bubble b : bubbles) { parents.put(b, List.copyOf(b.parents)); talk.put(b, List.copyOf(b.talk)); }
        return new Saved(parents, talk, List.copyOf(peers));
    }

    private void restore(Saved saved) {
        for (Bubble b : bubbles) {
            b.parents.clear();
            b.parents.addAll(saved.parents().getOrDefault(b, List.of()));
            b.talk.clear();
            b.talk.addAll(saved.talk().getOrDefault(b, List.of()));
        }
        peers.clear();
        peers.addAll(saved.peers());
    }

    /** Removes whatever connects two bubbles (a controller link either way with its talk flag, or their peer pair). */
    private void disconnect(Bubble x, Bubble y) {
        y.parents.remove(x.id);
        y.talk.remove(x.id);
        x.parents.remove(y.id);
        x.talk.remove(y.id);
        peers.remove(pair(x.id, y.id));
    }

    /**
     * Sets the one connection between {@code x} and {@code y}, replacing whatever connected them: HIERARCHY and BOTH make
     * {@code x} control {@code y} (keeping {@code x}'s place among {@code y}'s controllers when it already was one, else
     * last), TALK makes them communicate only, null removes the connection. A refusal (loop, the main bubble, itself) throws
     * with the desktop's wording and changes nothing.
     */
    void setConnection(Bubble x, Bubble y, Link mode) {
        String why = whyNotTalk(x, y);
        if (why != null) throw new IllegalArgumentException(why);
        Saved before = saved();
        int at = y.parents.indexOf(x.id);
        disconnect(x, y);
        if (mode == null) return;
        if (mode == Link.TALK) {
            peers.add(pair(x.id, y.id));
            return;
        }
        why = whyNotParent(y, x);
        if (why != null) {
            restore(before);
            throw new IllegalArgumentException(why);
        }
        if (at >= 0) y.parents.add(Math.min(at, y.parents.size()), x.id); else y.parents.add(x.id);
        if (mode == Link.BOTH) y.talk.add(x.id);
    }

    /**
     * Makes {@code edges} the complete set of {@code b}'s connections (the Connections dialog's Save): bubbles left out are
     * disconnected from it. Edges whose other bubble controls {@code b} become its controllers in list order (the first
     * its main controller); for the others {@code b} joins their controllers, keeping its place where it was one. Checked
     * in order, so two edges that would loop together are refused too; a refusal throws and changes nothing.
     */
    void applyConnections(Bubble b, List<Edge> edges) {
        if (b == null || !bubbles.contains(b)) throw new IllegalArgumentException("That bubble no longer exists.");
        Saved before = saved();
        try {
            Map<String, Integer> places = new HashMap<>();
            for (Bubble o : bubbles) if (o.parents.contains(b.id)) places.put(o.id, o.parents.indexOf(b.id));
            b.parents.clear();
            b.talk.clear();
            for (Bubble o : bubbles) { o.parents.remove(b.id); o.talk.remove(b.id); }
            peers.removeIf(p -> p.startsWith(b.id + "|") || p.endsWith("|" + b.id));
            Set<String> seen = new HashSet<>();
            for (Edge e : edges) {
                Bubble other = e == null ? null : byId(e.other());
                if (other == null || e.mode() == null) throw new IllegalArgumentException("That bubble no longer exists.");
                if (other == b) throw new IllegalArgumentException("A bubble can't connect to itself.");
                if (!seen.add(other.id)) throw new IllegalArgumentException("“" + other.name + "” is listed twice.");
                if (e.mode() == Link.TALK) {
                    peers.add(pair(b.id, other.id));
                } else if (e.otherControls()) {
                    String why = whyNotParent(b, other);
                    if (why != null) throw new IllegalArgumentException(why);
                    b.parents.add(other.id);
                    if (e.mode() == Link.BOTH) b.talk.add(other.id);
                } else {
                    String why = whyNotParent(other, b);
                    if (why != null) throw new IllegalArgumentException(why);
                    Integer at = places.get(other.id);
                    if (at != null) other.parents.add(Math.min(at, other.parents.size()), b.id); else other.parents.add(b.id);
                    if (e.mode() == Link.BOTH) other.talk.add(b.id);
                }
            }
        } catch (RuntimeException e) {
            restore(before);
            throw e;
        }
    }

    /**
     * Keeps connections consistent (end of {@link #reconcile}): talk flags only on existing controllers, peers only between
     * two different existing bubbles, and a peer pair that is also hierarchy-linked (a hand-edited file, or a promotion)
     * becomes that link with communication.
     */
    private void enforceConnections() {
        for (Bubble b : bubbles) b.talk.removeIf(id -> !b.parents.contains(id));
        List<String> kept = new ArrayList<>();
        for (String p : peers) {
            int bar = p.indexOf('|');
            if (bar < 0 || p.indexOf('|', bar + 1) >= 0) continue;
            Bubble x = byId(p.substring(0, bar)), y = byId(p.substring(bar + 1));
            if (x == null || y == null || x == y) continue;
            if (y.parents.contains(x.id)) { y.talk.add(x.id); continue; }
            if (x.parents.contains(y.id)) { x.talk.add(y.id); continue; }
            String key = pair(x.id, y.id);
            if (!kept.contains(key)) kept.add(key);
        }
        peers.clear();
        peers.addAll(kept);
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
        enforceConnections();
    }

    private void removeEmpty() {
        for (var b : List.copyOf(bubbles)) {
            if (!b.members.isEmpty()) continue;
            // Its children now answer to its own controllers, in its place in their list (without its communication).
            for (var child : bubbles) {
                int at = child.parents.indexOf(b.id);
                if (at < 0) continue;
                List<String> spliced = new ArrayList<>(child.parents.subList(0, at));
                spliced.addAll(b.parents);
                spliced.addAll(child.parents.subList(at + 1, child.parents.size()));
                spliced.remove(child.id);
                child.parents(spliced);
            }
            for (var other : bubbles) other.talk.remove(b.id);
            peers.removeIf(p -> p.startsWith(b.id + "|") || p.endsWith("|" + b.id));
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
        // A dropped controller's communication goes with its link; peers are never touched here.
        for (var b : bubbles) b.talk.retainAll(b.parents);
    }

    /** Forgets every bubble and position (before another project's team loads). */
    void clear() {
        positions.clear();
        bubbles.clear();
        peers.clear();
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
            else created.parents.add(previous.id); // a sub-team of the main bubble: hierarchy only
            // A bubble it replaces keeps its communication.
            if (replaces) for (String id : previous.talk) if (created.parents.contains(id)) created.talk.add(id);
        }
        for (var b : bubbles) b.members.removeAll(ids);
        bubbles.add(created);
        if (replaces) {
            for (var child : bubbles) {
                int at = child.parents.indexOf(previous.id);
                if (child != created && at >= 0) {
                    List<String> renamed = new ArrayList<>(child.parents);
                    renamed.set(at, created.id);
                    child.parents(renamed);
                    if (child.talk.remove(previous.id)) child.talk.add(created.id);
                }
            }
            for (String p : List.copyOf(peers)) {
                int bar = p.indexOf('|');
                if (bar < 0) continue;
                String x = p.substring(0, bar), y = p.substring(bar + 1);
                if (!x.equals(previous.id) && !y.equals(previous.id)) continue;
                peers.remove(p);
                String other = x.equals(previous.id) ? y : x;
                if (!other.equals(created.id)) peers.add(pair(created.id, other));
            }
        }
        removeEmpty();
        if (wasRoot) { rootId = created.id; created.parents.clear(); created.talk.clear(); }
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
        // Kept controllers keep their communication; a removed one's connection goes entirely. Peers stay.
        child.talk.retainAll(child.parents);
    }

    /** The toast for a bubble's new controllers, shared by the desktop and the phone. */
    static String controllersMessage(Bubble child, List<Bubble> parents) {
        if (parents.isEmpty()) return "“" + child.name + "” no longer reports to a bubble";
        if (parents.size() == 1) return "“" + parents.getFirst().name + "” now has power over “" + child.name + "”";
        List<String> names = new ArrayList<>();
        for (Bubble p : parents) names.add("“" + p.name + "”");
        return "“" + child.name + "” now takes jobs from " + RunnerPrompts.names(names);
    }

    /**
     * {@link #controllersMessage}, saying too which removed controllers could ask {@code child}'s agents for help and no
     * longer can ({@code before} is the child's talk flags before the change), and — when it keeps no controller at all —
     * that its Communication connections are not part of what went.
     */
    String controllersMessage(Bubble child, List<Bubble> parents, Collection<String> before) {
        List<String> lost = new ArrayList<>();
        for (String id : before) {
            Bubble p = byId(id);
            if (p != null && !parents.contains(p)) lost.add("“" + p.name + "”");
        }
        String message = controllersMessage(child, parents);
        if (!lost.isEmpty())
            message += lost.size() == 1 ? ", and they can no longer ask each other for help"
                    : "; " + RunnerPrompts.names(lost) + " can no longer ask it for help";
        if (parents.isEmpty() && connections(child).stream().anyMatch(c -> c.mode() == Link.TALK))
            message += "; its Communication connections stay";
        return message;
    }

    /** The toast for one connection's change ({@code before}/{@code after}: null when unconnected), or null when nothing changed. */
    static String connectionMessage(Connection before, Connection after) {
        if (before == null && after == null) return null;
        if (after == null) {
            String x = q(before.a()), y = q(before.b());
            return switch (before.mode()) {
                case HIERARCHY -> y + " no longer reports to " + x;
                case BOTH -> y + " no longer reports to " + x + ", and they can no longer ask each other for help";
                case TALK -> x + " and " + y + " can no longer ask each other for help";
            };
        }
        String x = q(after.a()), y = q(after.b());
        if (before == null) return switch (after.mode()) {
            case HIERARCHY -> x + " now has power over " + y;
            case BOTH -> x + " now has power over " + y + ", and their agents can ask each other for help";
            case TALK -> x + " and " + y + " can now ask each other for help";
        };
        if (before.mode() == after.mode() && (after.mode() == Link.TALK || before.controller() == after.controller())) return null;
        if (before.mode() != Link.TALK && after.mode() != Link.TALK && before.controller() != after.controller()) {
            String turned = x + " now has power over " + y;
            if (before.mode() == after.mode()) return turned;
            return turned + (after.mode() == Link.BOTH ? ", and they can now also ask each other for help" : ", and they can no longer ask each other for help");
        }
        return switch (before.mode()) {
            case HIERARCHY -> after.mode() == Link.BOTH ? x + " and " + y + " can now also ask each other for help"
                    : q(before.a()) + " no longer has power over " + q(before.b()) + "; they can ask each other for help";
            case BOTH -> after.mode() == Link.HIERARCHY ? x + " and " + y + " can no longer ask each other for help; " + x + " still has power over " + y
                    : q(before.a()) + " no longer has power over " + q(before.b()) + "; they can ask each other for help";
            case TALK -> after.mode() == Link.HIERARCHY ? x + " now has power over " + y + ", and they no longer ask each other for help"
                    : x + " now has power over " + y + "; they can still ask each other for help";
        };
    }

    /** The same for a connection given by its ends: for HIERARCHY and BOTH {@code x} is the controller. */
    static String connectionMessage(Bubble x, Bubble y, Link before, Link after) {
        return connectionMessage(before == null ? null : link(x, y, before), after == null ? null : link(x, y, after));
    }

    private static Connection link(Bubble x, Bubble y, Link mode) {
        return mode == Link.TALK ? new Connection(null, null, x, y, mode) : new Connection(x, y, x, y, mode);
    }

    private static String q(Bubble b) { return "“" + b.name + "”"; }

    /**
     * The Connections dialog's toast: nothing when nothing changed, one change's toast, or "Updated “B”'s connections: "
     * with the first two changes. {@code before} and {@code after} are {@link #connections} of {@code b}.
     */
    static String connectionsMessage(Bubble b, List<Connection> before, List<Connection> after) {
        List<Bubble> others = new ArrayList<>();
        for (Connection c : after) if (!others.contains(c.other(b))) others.add(c.other(b));
        for (Connection c : before) if (!others.contains(c.other(b))) others.add(c.other(b));
        List<String> changes = new ArrayList<>();
        for (Bubble other : others) {
            String message = connectionMessage(find(before, b, other), find(after, b, other));
            if (message != null) changes.add(message);
        }
        if (changes.isEmpty()) {
            // Only the controllers' order changed (another main controller).
            List<Bubble> was = new ArrayList<>(), now = new ArrayList<>();
            for (Connection c : before) if (c.child() == b) was.add(c.controller());
            for (Connection c : after) if (c.child() == b) now.add(c.controller());
            return was.equals(now) ? null : controllersMessage(b, now);
        }
        if (changes.size() == 1) return changes.getFirst();
        return "Updated “" + b.name + "”'s connections: " + String.join("; ", changes.subList(0, 2)) + (changes.size() > 2 ? "; and " + (changes.size() - 2) + " more" : "");
    }

    private static Connection find(List<Connection> list, Bubble b, Bubble other) {
        for (Connection c : list) if (c.other(b) == other) return c;
        return null;
    }

    /** The toast for promoting {@code b} (before the change): who could ask it for help and no longer can. */
    String rootMessage(Bubble b) {
        Bubble old = root();
        List<String> lost = new ArrayList<>();
        for (String id : b.talk) {
            Bubble p = byId(id);
            if (p != null && p != old) lost.add("“" + p.name + "”");
        }
        String base = "“" + b.name + "” is now the main bubble";
        return lost.isEmpty() ? base : base + "; " + RunnerPrompts.names(lost) + " can no longer ask it for help";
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
        // The old main bubble's link to b turns around; communication it had stays on the reversed link.
        boolean talked = old != null && b.talk.contains(old.id);
        rootId = b.id;
        b.parents.clear();
        b.talk.clear();
        if (old != null) {
            old.parents(List.of(b.id));
            old.talk.clear();
            if (talked) old.talk.add(b.id);
        }
        breakCycles();
        enforceConnections(); // a Communication pair of the two becomes Hierarchy + communication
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
            List<String> talk = new ArrayList<>();
            for (String id : b.parents) if (b.talk.contains(id)) talk.add(id);
            if (!talk.isEmpty()) p.setProperty(i + ".talk", String.join(",", talk));
            anchor(b);
            p.setProperty(i + ".anchor", b.x + "," + b.y);
        }
        // Older builds ignore (and drop when they save) communication; a layout without any saves as they did.
        if (!peers.isEmpty()) p.setProperty("peers", String.join(",", peers));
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
                for (String id : p.getProperty(i + ".talk", "").split(",")) if (!id.isBlank()) b.talk.add(id.strip());
                String anchor = p.getProperty(i + ".anchor");
                if (anchor != null) {
                    String[] xy = anchor.split(",");
                    float x = Float.parseFloat(xy[0]), y = Float.parseFloat(xy[1]);
                    if (Float.isFinite(x) && Float.isFinite(y)) { b.x = x; b.y = y; }
                }
                bubbles.add(b);
            }
            peers.clear();
            String[] pairs = p.getProperty("peers", "").split(",");
            if (pairs.length <= MAX_PEERS) for (String pair : pairs) {
                int bar = pair.indexOf('|');
                if (bar <= 0 || bar == pair.length() - 1) continue;
                peers.add(pair(pair.substring(0, bar).strip(), pair.substring(bar + 1).strip()));
            }
            rootId = p.getProperty("root", "");
            hierarchyLoaded = hasHierarchy;
            reconcile(agents);
        } catch (RuntimeException e) {
            throw new IOException("Invalid bubble layout", e);
        }
    }
}
