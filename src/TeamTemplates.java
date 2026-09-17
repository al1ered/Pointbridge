import java.awt.geom.Point2D;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Saved team layouts that work in any project (REMOTE.md, Templates): every agent's settings and role, the bubbles with
 * their members, controllers and main bubble, and where everything sat. They live as JSON files in {@code templates/} at
 * the data folder's root, so every project sees the same ones. Applying one never reuses its keys: agents and bubbles get
 * fresh ids, and {@code {project}} in names and roles becomes the project's name.
 */
final class TeamTemplates {
    static final String FORMAT = "pointbridge-team-template", PLACEHOLDER = "{project}";
    static final int VERSION = 1, MAX_TEMPLATES = 100, MAX_NAME = 60;

    /** An agent in a template: {@code key} links it to its bubble; {@code x}/{@code y} are relative to the layout's centre. */
    record Agent(String key, String name, String provider, String model, String effort, String role, String args, float x, float y, boolean routes) {
        Agent(String key, String name, String provider, String model, String effort, String role, String args, float x, float y) { this(key, name, provider, model, effort, role, args, x, y, false); }
    }

    /** A bubble: members and controllers are keys within the template; {@code talk} the controllers it also communicates with. */
    record Bubble(String key, String name, List<String> members, List<String> parents, boolean main, float x, float y, List<String> talk) {
        Bubble {
            talk = talk == null ? List.of() : List.copyOf(talk);
        }

        Bubble(String key, String name, List<String> members, List<String> parents, boolean main, float x, float y) { this(key, name, members, parents, main, x, y, List.of()); }
    }

    /** {@code peers}: communication-only connections as pairs of bubble keys. */
    record Template(String id, String name, long created, String project, List<Agent> agents, List<Bubble> bubbles, List<List<String>> peers) {
        Template {
            peers = peers == null ? List.of() : peers.stream().map(List::copyOf).toList();
        }

        Template(String id, String name, long created, String project, List<Agent> agents, List<Bubble> bubbles) { this(id, name, created, project, agents, bubbles, List.of()); }
    }

    /** What applying produced, for the toast and the canvas. */
    record Applied(List<Team.Agent> agents, List<String> agentIds, List<String> bubbleIds, String mainBubble) {}

    enum Mode { REPLACE, ADD }

    private final Supplier<Path> folder;
    private Path loadedFrom;
    private List<Template> cache = List.of();

    /** {@code folder} is asked each time, so moving the data folder moves the templates with it. */
    TeamTemplates(Supplier<Path> folder) { this.folder = folder; }

    Path folder() { return folder.get(); }

    // ── Listing and files ─────────────────────────────────────────────────

    /** The templates, newest first. Read from disk when the folder changed or after {@link #reload}. */
    synchronized List<Template> list() {
        Path dir = folder();
        if (!Objects.equals(dir, loadedFrom)) {
            loadedFrom = dir;
            cache = readAll(dir);
        }
        return cache;
    }

    /** Forgets the cached list (the manager re-reads the folder when it opens, picking up copied-in files). */
    synchronized void reload() { loadedFrom = null; }

    synchronized Template byId(String id) {
        for (Template t : list()) if (t.id().equals(id)) return t;
        return null;
    }

    synchronized Template byName(String name) {
        String wanted = name.strip();
        for (Template t : list()) if (t.name().equalsIgnoreCase(wanted)) return t;
        return null;
    }

    private static List<Template> readAll(Path dir) {
        List<Template> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".json")).sorted().toList()) {
                try {
                    String id = file.getFileName().toString().replaceFirst("\\.json$", "");
                    if (!validId(id)) continue;
                    Template t = decode(id, Files.readString(file, StandardCharsets.UTF_8));
                    if (t != null) out.add(t);
                } catch (IOException | RuntimeException e) {
                    System.err.println("Pointbridge: skipped the template " + file + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("Pointbridge: couldn't read templates in " + dir + ": " + e.getMessage());
        }
        out.sort(Comparator.comparingLong(Template::created).reversed().thenComparing(Template::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    static boolean validId(String id) { return id != null && id.matches("[a-z0-9-]{1,40}"); }

    /** Why {@code name} can't name a template, or null. */
    static String nameProblem(String name) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) return "Give the template a name.";
        if (n.length() > MAX_NAME) return "Template names are at most " + MAX_NAME + " characters.";
        return null;
    }

    /**
     * Saves {@code t} under its id, replacing that file. A new name that another template already has is refused, as is
     * a 101st template.
     */
    synchronized Template write(Template t) throws IOException {
        String problem = nameProblem(t.name());
        if (problem != null) throw new IOException(problem);
        Template same = byName(t.name());
        if (same != null && !same.id().equals(t.id())) throw new IOException("A template named “" + same.name() + "” already exists.");
        if (byId(t.id()) == null && list().size() >= MAX_TEMPLATES) throw new IOException("Keep at most " + MAX_TEMPLATES + " templates: delete one first.");
        Path dir = folder();
        Files.createDirectories(dir);
        ProjectStore.writeAtomically(dir.resolve(t.id() + ".json"), encode(t).getBytes(StandardCharsets.UTF_8));
        reload();
        return byId(t.id());
    }

    synchronized Template rename(String id, String name) throws IOException {
        Template t = byId(id);
        if (t == null) throw new IOException("That template no longer exists.");
        return write(new Template(t.id(), name.strip(), t.created(), t.project(), t.agents(), t.bubbles(), t.peers()));
    }

    synchronized void delete(String id) throws IOException {
        if (byId(id) == null) throw new IOException("That template no longer exists.");
        Files.deleteIfExists(folder().resolve(id + ".json"));
        reload();
    }

    static String newId() { return UUID.randomUUID().toString().replace("-", "").substring(0, 12); }

    // ── Capturing a team ──────────────────────────────────────────────────

    /** How many names and roles mention {@code project} as a word (what the placeholder option would change). */
    static int mentions(List<Team.Agent> agents, BubbleLayout layout, String project) {
        if (project == null || project.isBlank()) return 0;
        Pattern word = projectWord(project);
        int n = 0;
        for (Team.Agent a : agents) {
            if (word.matcher(a.name()).find()) n++;
            if (word.matcher(a.role()).find()) n++;
        }
        for (BubbleLayout.Bubble b : layout.bubbles) if (word.matcher(b.name).find()) n++;
        return n;
    }

    private static Pattern projectWord(String project) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(project.strip()) + "(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /**
     * A template of the team as it is now. With {@code placeholders}, {@code project} in names and roles (as a whole
     * word, any case) becomes {@code {project}}. Positions are kept relative to the team's centre.
     */
    static Template capture(String id, String name, long created, List<Team.Agent> agents, BubbleLayout layout, String project, boolean placeholders) {
        Pattern word = placeholders && project != null && !project.isBlank() ? projectWord(project) : null;
        java.util.function.UnaryOperator<String> generic = s -> word == null ? s : word.matcher(s).replaceAll(Matcher.quoteReplacement(PLACEHOLDER));
        float cx = 0, cy = 0;
        int placed = 0;
        for (Team.Agent a : agents) {
            Point2D.Float p = layout.positions.get(a.id());
            if (p != null) { cx += p.x; cy += p.y; placed++; }
        }
        if (placed > 0) { cx /= placed; cy /= placed; }
        Map<String, String> keys = new HashMap<>();
        List<Agent> outAgents = new ArrayList<>();
        for (Team.Agent a : agents) {
            String key = "a" + (outAgents.size() + 1);
            keys.put(a.id(), key);
            Point2D.Float p = layout.positions.get(a.id());
            outAgents.add(new Agent(key, generic.apply(a.name()), a.provider(), a.model(), a.effort(), generic.apply(a.role()), a.args(),
                    p == null ? 0 : round(p.x - cx), p == null ? 0 : round(p.y - cy), a.routes()));
        }
        BubbleLayout.Bubble root = layout.root();
        Map<String, String> bubbleKeys = new HashMap<>();
        for (BubbleLayout.Bubble b : layout.bubbles) bubbleKeys.put(b.id, "b" + (bubbleKeys.size() + 1));
        List<Bubble> outBubbles = new ArrayList<>();
        for (BubbleLayout.Bubble b : layout.bubbles) {
            List<String> members = new ArrayList<>();
            for (String m : b.members) if (keys.containsKey(m)) members.add(keys.get(m));
            if (members.isEmpty()) continue;
            List<String> parents = new ArrayList<>(), talk = new ArrayList<>();
            for (String p : b.parents) if (bubbleKeys.containsKey(p)) {
                parents.add(bubbleKeys.get(p));
                if (b.talk.contains(p)) talk.add(bubbleKeys.get(p));
            }
            Point2D.Float anchor = layout.anchor(b);
            outBubbles.add(new Bubble(bubbleKeys.get(b.id), generic.apply(b.name), members, b == root ? List.of() : parents, b == root,
                    round(anchor.x - cx), round(anchor.y - cy), b == root ? List.of() : talk));
        }
        Set<String> kept = new HashSet<>();
        for (Bubble b : outBubbles) kept.add(b.key());
        List<List<String>> peers = new ArrayList<>();
        for (String pair : layout.peers) {
            int bar = pair.indexOf('|');
            if (bar <= 0) continue;
            String x = bubbleKeys.get(pair.substring(0, bar)), y = bubbleKeys.get(pair.substring(bar + 1));
            if (x != null && y != null && kept.contains(x) && kept.contains(y)) peers.add(List.of(x, y));
        }
        return new Template(id, name.strip(), created, project, outAgents, outBubbles, peers);
    }

    private static float round(float v) { return Math.round(v * 10) / 10f; }

    // ── Applying ──────────────────────────────────────────────────────────

    /**
     * Applies {@code t} to a copy of the team and returns the new agents, leaving {@code layout} and {@code agents}
     * untouched until {@link #install}: REPLACE makes the template the whole team, centred at {@code at}; ADD places its
     * bubbles right of the existing ones with its main bubble under the team's main bubble, renaming agents and bubbles
     * whose names are taken. Throws IllegalArgumentException (the toast) when the result isn't a valid team.
     */
    static Applied apply(Template t, Mode mode, List<Team.Agent> agents, BubbleLayout layout, BubbleLayout into, String project, Point2D.Float at) {
        if (t.agents().isEmpty()) throw new IllegalArgumentException("“" + t.name() + "” has no agents.");
        int total = (mode == Mode.ADD ? agents.size() : 0) + t.agents().size();
        if (total > 30) throw new IllegalArgumentException(mode == Mode.ADD
                ? "Teams are limited to 30 agents; “" + t.name() + "” has " + t.agents().size() + " and there's room for " + Math.max(0, 30 - agents.size()) + " more."
                : "Teams are limited to 30 agents; “" + t.name() + "” has " + t.agents().size() + ".");
        String projectName = project == null ? "" : project;
        java.util.function.UnaryOperator<String> fill = s -> s.replace(PLACEHOLDER, projectName);

        into.clear();
        List<Team.Agent> result = new ArrayList<>();
        Set<String> takenAgents = new HashSet<>(), takenBubbles = new HashSet<>();
        String previousRoot = null;
        float ox = at.x, oy = at.y;
        if (mode == Mode.ADD) {
            copy(layout, into);
            result.addAll(agents);
            agents.forEach(a -> takenAgents.add(a.name().toLowerCase(Locale.ROOT)));
            layout.bubbles.forEach(b -> takenBubbles.add(b.name.toLowerCase(Locale.ROOT)));
            BubbleLayout.Bubble root = into.root();
            previousRoot = root == null ? null : root.id;
            // Beside the team: the template's left edge a gap right of the rightmost agent or bubble, centred on the team's height.
            float maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (Point2D.Float p : layout.positions.values()) { maxX = Math.max(maxX, p.x); minY = Math.min(minY, p.y); maxY = Math.max(maxY, p.y); }
            for (BubbleLayout.Bubble b : layout.bubbles) { Point2D.Float a = layout.anchor(b); maxX = Math.max(maxX, a.x); }
            float tMinX = Float.MAX_VALUE;
            for (Agent a : t.agents()) tMinX = Math.min(tMinX, a.x());
            for (Bubble b : t.bubbles()) tMinX = Math.min(tMinX, b.x());
            if (maxX == -Float.MAX_VALUE) { ox = at.x; oy = at.y; }
            else { ox = maxX + 260 - tMinX; oy = (minY + maxY) / 2; }
        }

        Map<String, String> agentIds = new LinkedHashMap<>();
        for (Agent a : t.agents()) {
            if (agentIds.containsKey(a.key())) continue;
            String id = UUID.randomUUID().toString();
            agentIds.put(a.key(), id);
            String provider = Providers.known(a.provider()) ? a.provider() : "claude";
            String effort = Providers.byId(provider).hasEffort(a.effort()) ? a.effort() : "";
            String name = fill.apply(a.name()).strip();
            if (name.isEmpty()) name = "Agent";
            if (name.length() > 80) name = name.substring(0, 80);
            if (mode == Mode.ADD) name = AgentClipboard.uniqueName(name, takenAgents);
            String args = a.args();
            try { CliAgent.splitArgs(args); } catch (IllegalArgumentException e) { args = ""; }
            result.add(new Team.Agent(id, name, provider, a.model(), fill.apply(a.role()), "", effort, args, a.routes()));
            into.positions.put(id, new Point2D.Float(ox + a.x(), oy + a.y()));
        }

        Map<String, String> bubbleIds = new LinkedHashMap<>();
        for (Bubble b : t.bubbles()) bubbleIds.putIfAbsent(b.key(), UUID.randomUUID().toString());
        Set<String> claimed = new HashSet<>();
        String templateMain = null;
        List<String> newBubbles = new ArrayList<>();
        for (Bubble b : t.bubbles()) {
            String id = bubbleIds.get(b.key());
            if (newBubbles.contains(id)) continue;
            List<String> members = new ArrayList<>();
            for (String m : b.members()) {
                String agent = agentIds.get(m);
                if (agent != null && claimed.add(agent)) members.add(agent);
            }
            if (members.isEmpty()) continue;
            String name = fill.apply(b.name()).strip();
            if (name.isEmpty()) name = "Team";
            if (mode == Mode.ADD) name = AgentClipboard.uniqueName(name, takenBubbles);
            BubbleLayout.Bubble created = new BubbleLayout.Bubble(id, name, members);
            for (String p : b.parents()) if (bubbleIds.containsKey(p) && !p.equals(b.key())) created.parents.add(bubbleIds.get(p));
            for (String p : b.talk()) if (bubbleIds.containsKey(p) && !p.equals(b.key())) created.talk.add(bubbleIds.get(p));
            created.x = ox + b.x();
            created.y = oy + b.y();
            into.bubbles.add(created);
            newBubbles.add(id);
            if (b.main() && templateMain == null) templateMain = id;
        }
        // Agents no bubble claimed (a hand-edited or older file) each get a bubble of their own.
        for (Agent a : t.agents()) {
            String agent = agentIds.get(a.key());
            if (claimed.contains(agent)) continue;
            claimed.add(agent);
            BubbleLayout.Bubble alone = new BubbleLayout.Bubble(UUID.randomUUID().toString(), fill.apply(a.name()), List.of(agent));
            Point2D.Float p = into.positions.get(agent);
            alone.x = p.x;
            alone.y = p.y;
            into.bubbles.add(alone);
            newBubbles.add(alone.id);
        }
        if (templateMain == null) {
            // No main bubble marked: the first one nobody controls.
            for (String id : newBubbles) {
                BubbleLayout.Bubble b = into.byId(id);
                if (b != null && b.parents.stream().noneMatch(bubbleIds::containsValue)) { templateMain = id; break; }
            }
            if (templateMain == null && !newBubbles.isEmpty()) templateMain = newBubbles.getFirst();
        }
        // Keep the graph a DAG under one main bubble: the template's main bubble has no controllers of its own.
        BubbleLayout.Bubble mainBubble = into.byId(templateMain);
        mainBubble.parents.clear();
        mainBubble.talk.clear(); // under the current main bubble (ADD) it hangs by hierarchy only
        for (List<String> pair : t.peers()) {
            String x = pair.size() == 2 ? bubbleIds.get(pair.get(0)) : null, y = pair.size() == 2 ? bubbleIds.get(pair.get(1)) : null;
            if (x != null && y != null && !x.equals(y) && newBubbles.contains(x) && newBubbles.contains(y)) into.peers.add(BubbleLayout.pair(x, y));
        }
        if (mode == Mode.REPLACE || previousRoot == null) into.rootId = templateMain;
        else {
            mainBubble.parents.add(previousRoot);
            into.rootId = previousRoot;
        }
        // Template bubbles nobody controls hang under the template's main bubble, as unattached bubbles do under the main one.
        for (String id : newBubbles) {
            BubbleLayout.Bubble b = into.byId(id);
            if (b != mainBubble && b.parents.isEmpty()) b.parents.add(templateMain);
        }
        into.markHierarchyLoaded();
        into.reconcile(result);
        List<Team.Agent> synced = into.syncAgents(result);
        Team.validate(synced);
        return new Applied(synced, List.copyOf(agentIds.values()), newBubbles, templateMain);
    }

    /** Makes {@code target} hold exactly what {@code source} holds (deep copy of bubbles and positions). */
    static void copy(BubbleLayout source, BubbleLayout target) {
        target.clear();
        source.positions.forEach((id, p) -> target.positions.put(id, new Point2D.Float(p.x, p.y)));
        for (BubbleLayout.Bubble b : source.bubbles) {
            BubbleLayout.Bubble c = new BubbleLayout.Bubble(b.id, b.name, b.members);
            c.parents.addAll(b.parents);
            c.talk.addAll(b.talk);
            c.x = b.x;
            c.y = b.y;
            target.bubbles.add(c);
        }
        target.peers.addAll(source.peers);
        target.rootId = source.rootId;
        target.markHierarchyLoaded();
    }

    // ── JSON ──────────────────────────────────────────────────────────────

    static String encode(Template t) {
        RemoteServer.JsonOut out = new RemoteServer.JsonOut().begin();
        out.key("format").value(FORMAT).key("version").value(VERSION).key("name").value(t.name()).key("created").value(t.created())
                .key("project").value(t.project());
        out.key("agents").beginArray();
        for (Agent a : t.agents())
            out.begin().key("key").value(a.key()).key("name").value(a.name()).key("provider").value(a.provider()).key("model").value(a.model())
                    .key("effort").value(a.effort()).key("role").value(a.role()).key("args").value(a.args())
                    .key("x").value(a.x()).key("y").value(a.y()).key("routes").value(a.routes()).end();
        out.endArray().key("bubbles").beginArray();
        for (Bubble b : t.bubbles()) {
            out.begin().key("key").value(b.key()).key("name").value(b.name()).key("main").value(b.main()).key("members").beginArray();
            for (String m : b.members()) out.value(m);
            out.endArray().key("parents").beginArray();
            for (String p : b.parents()) out.value(p);
            out.endArray();
            if (!b.talk().isEmpty()) {
                out.key("talk").beginArray();
                for (String p : b.talk()) out.value(p);
                out.endArray();
            }
            out.key("x").value(b.x()).key("y").value(b.y()).end();
        }
        out.endArray();
        if (!t.peers().isEmpty()) {
            out.key("peers").beginArray();
            for (List<String> pair : t.peers()) out.beginArray().value(pair.get(0)).value(pair.get(1)).endArray();
            out.endArray();
        }
        return out.end().toString() + "\n";
    }

    /**
     * Reads a template file. Tolerant, so files from other versions load: missing fields take defaults, an agent key
     * falls back to its position in the list, a single {@code parent} stands for {@code parents}, agents may carry a
     * {@code parent} agent key instead of bubbles (each then gets a bubble under its manager's), unknown fields are
     * ignored. Returns null when it isn't a template at all.
     */
    static Template decode(String id, String text) {
        Map<String, Object> o = Json.object(text);
        if (o == null) return null;
        String format = Json.str(o, "format");
        if (format != null && !format.equals(FORMAT)) return null;
        if (!(Json.at(o, "agents") instanceof List<?>)) return null;
        List<Object> rawAgents = Json.list(o, "agents");
        String name = Json.strOr(o, "Template", "name").strip();
        if (name.isEmpty()) name = "Template";
        if (name.length() > MAX_NAME) name = name.substring(0, MAX_NAME);
        Double created = Json.num(o, "created");
        List<Agent> agents = new ArrayList<>();
        Map<String, String> agentParents = new LinkedHashMap<>();
        for (Object item : rawAgents) {
            if (!(item instanceof Map<?, ?>)) continue;
            String agentName = Json.strOr(item, "", "name").strip();
            if (agentName.isEmpty()) continue;
            String key = Json.strOr(item, "a" + (agents.size() + 1), "key");
            Double x = Json.num(item, "x"), y = Json.num(item, "y");
            agents.add(new Agent(key, agentName, Json.strOr(item, "claude", "provider"), Json.strOr(item, "", "model"), Json.strOr(item, "", "effort"),
                    Json.strOr(item, "", "role"), Json.strOr(item, "", "args"), x == null ? 0 : x.floatValue(), y == null ? 0 : y.floatValue(), Json.bool(item, "routes")));
            String parent = Json.str(item, "parent");
            if (parent != null && !parent.isBlank()) agentParents.put(key, parent);
            if (agents.size() == 30) break;
        }
        List<Bubble> bubbles = new ArrayList<>();
        for (Object item : Json.at(o, "bubbles") instanceof List<?> ? Json.list(o, "bubbles") : List.of()) {
            if (!(item instanceof Map<?, ?>)) continue;
            List<String> members = strings(Json.list(item, "members"));
            if (members.isEmpty()) continue;
            List<String> parents = strings(Json.list(item, "parents"));
            String single = Json.str(item, "parent");
            if (parents.isEmpty() && single != null && !single.isBlank()) parents = List.of(single);
            Double x = Json.num(item, "x"), y = Json.num(item, "y");
            List<String> talk = new ArrayList<>(strings(Json.list(item, "talk")));
            talk.retainAll(parents);
            bubbles.add(new Bubble(Json.strOr(item, "b" + (bubbles.size() + 1), "key"), Json.strOr(item, "Team", "name"), members, parents,
                    Json.bool(item, "main"), x == null ? Float.NaN : x.floatValue(), y == null ? Float.NaN : y.floatValue(), talk));
        }
        List<List<String>> peers = new ArrayList<>();
        for (Object item : Json.list(o, "peers")) {
            List<String> pair = item instanceof List<?> ? strings(Json.list(item)) : List.of();
            if (pair.size() == 2 && peers.size() < BubbleLayout.MAX_PEERS) peers.add(pair);
        }
        if (bubbles.isEmpty() && !agentParents.isEmpty()) bubbles = bubblesFromReportingLines(agents, agentParents);
        List<Bubble> placed = new ArrayList<>();
        for (Bubble b : bubbles) {
            if (!Float.isNaN(b.x()) && !Float.isNaN(b.y())) { placed.add(b); continue; }
            float sx = 0, sy = 0;
            int n = 0;
            for (Agent a : agents) if (b.members().contains(a.key())) { sx += a.x(); sy += a.y(); n++; }
            placed.add(new Bubble(b.key(), b.name(), b.members(), b.parents(), b.main(), n == 0 ? 0 : sx / n, n == 0 ? 0 : sy / n, b.talk()));
        }
        return new Template(id, name, created == null ? 0 : created.longValue(), Json.str(o, "project"), agents, placed, peers);
    }

    /** An agents-only file: one bubble per agent, each under its manager's bubble; the agent without a manager leads the main one. */
    private static List<Bubble> bubblesFromReportingLines(List<Agent> agents, Map<String, String> parents) {
        List<Bubble> out = new ArrayList<>();
        for (Agent a : agents) {
            String parent = parents.get(a.key());
            out.add(new Bubble("b-" + a.key(), a.name(), List.of(a.key()), parent == null ? List.of() : List.of("b-" + parent), parent == null && out.stream().noneMatch(Bubble::main),
                    a.x(), a.y()));
        }
        return out;
    }

    private static List<String> strings(List<Object> list) {
        List<String> out = new ArrayList<>();
        if (list != null) for (Object v : list) if (v instanceof String s && !s.isBlank() && !out.contains(s)) out.add(s);
        return out;
    }

    /** "12 agents in 6 bubbles" */
    static String summary(int agents, int bubbles) {
        return agents + (agents == 1 ? " agent" : " agents") + " in " + bubbles + (bubbles == 1 ? " bubble" : " bubbles");
    }

    /** Whether {@code agents} is still the team a new project starts with (nothing arranged yet). */
    static boolean isStarterTeam(List<Team.Agent> agents) {
        List<Team.Agent> starter = Team.defaults();
        if (agents.size() != starter.size()) return false;
        for (int i = 0; i < starter.size(); i++) {
            Team.Agent a = agents.get(i), s = starter.get(i);
            if (!a.id().equals(s.id()) || !a.name().equals(s.name()) || !a.role().equals(s.role()) || !a.provider().equals(s.provider())) return false;
        }
        return true;
    }
}
