import java.awt.geom.Point2D;
import java.util.*;

/**
 * Copied agents as clipboard text: a header line, then one JSON object per agent with its settings and its offset
 * from the copied group's centre, so a paste keeps the arrangement. Plain text, so it pastes into another
 * Pointbridge (another project) too. Ids, reporting lines and chats are never copied.
 */
final class AgentClipboard {
    static final String HEADER = "pointbridge-agents 1";

    /** A pasted agent's settings (id and parent blank) and where it sat relative to the group's centre. */
    record Copied(Team.Agent agent, float dx, float dy) {}

    private AgentClipboard() {}

    static String encode(List<Team.Agent> agents, Map<String, Point2D.Float> positions) {
        float cx = 0, cy = 0;
        int placed = 0;
        for (Team.Agent a : agents) {
            Point2D.Float p = positions.get(a.id());
            if (p != null) { cx += p.x; cy += p.y; placed++; }
        }
        if (placed > 0) { cx /= placed; cy /= placed; }
        StringBuilder out = new StringBuilder(HEADER);
        for (Team.Agent a : agents) {
            Point2D.Float p = positions.get(a.id());
            float dx = p == null ? 0 : p.x - cx, dy = p == null ? 0 : p.y - cy;
            out.append('\n').append("{\"name\":").append(Conversations.quote(a.name()))
                    .append(",\"provider\":").append(Conversations.quote(a.provider()))
                    .append(",\"model\":").append(Conversations.quote(a.model()))
                    .append(",\"effort\":").append(Conversations.quote(a.effort()))
                    .append(",\"args\":").append(Conversations.quote(a.args()))
                    .append(",\"role\":").append(Conversations.quote(a.role()))
                    .append(",\"dx\":").append(Math.round(dx * 10) / 10f)
                    .append(",\"dy\":").append(Math.round(dy * 10) / 10f).append('}');
        }
        return out.toString();
    }

    /** The agents in clipboard text, or null when it isn't a copy of agents. Unknown providers and efforts fall back to defaults. */
    static List<Copied> decode(String text) {
        if (text == null) return null;
        String body = text.replace("\r\n", "\n").strip();
        if (!body.startsWith(HEADER)) return null;
        List<Copied> out = new ArrayList<>();
        for (String line : body.split("\n")) {
            Map<String, Object> o = Json.object(line);
            if (o == null) continue;
            String name = Json.strOr(o, "", "name").strip();
            if (name.isEmpty()) continue;
            String provider = Json.strOr(o, "claude", "provider");
            if (!Providers.known(provider)) provider = "claude";
            String effort = Json.strOr(o, "", "effort");
            if (!Providers.byId(provider).hasEffort(effort)) effort = "";
            Double dx = Json.num(o, "dx"), dy = Json.num(o, "dy");
            Team.Agent agent = new Team.Agent("", name.length() > 80 ? name.substring(0, 80) : name, provider,
                    Json.strOr(o, "", "model"), Json.strOr(o, "", "role"), "", effort, Json.strOr(o, "", "args"));
            out.add(new Copied(agent, dx == null ? 0 : dx.floatValue(), dy == null ? 0 : dy.floatValue()));
        }
        return out.isEmpty() ? null : out;
    }

    /**
     * {@code name}, or the next free "name 2", "name 3"… when it is taken (case-insensitively); a copy of "Planner 2"
     * becomes "Planner 3", not "Planner 2 2". Adds the result to {@code taken}.
     */
    static String uniqueName(String name, Set<String> taken) {
        String candidate = name;
        if (taken.contains(candidate.toLowerCase(Locale.ROOT))) {
            java.util.regex.Matcher numbered = java.util.regex.Pattern.compile("^(.*\\S) (\\d{1,4})$").matcher(name);
            String base = numbered.matches() ? numbered.group(1) : name;
            int n = numbered.matches() ? Integer.parseInt(numbered.group(2)) + 1 : 2;
            do candidate = base + " " + n++; while (taken.contains(candidate.toLowerCase(Locale.ROOT)));
        }
        taken.add(candidate.toLowerCase(Locale.ROOT));
        return candidate;
    }
}
