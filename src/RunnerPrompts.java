import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Prompt text for every kind of turn, and the tolerant TASK / END TASK plan parser. */
final class RunnerPrompts {
    static final int TRANSCRIPT = 12, MESSAGE_CLIP = 900;

    /** A job target offered to a bubble lead: "bubble:&lt;id&gt;" or "agent:&lt;id&gt;". */
    record Target(String key, String id, String name, boolean bubble) {}

    record Assignment(Target target, String job) {}

    /** One entry of a meeting or chat transcript, with a display name. */
    record Line(String author, String text) {}

    /** What every prompt in a job shares. */
    record Context(RunnerHost.Snapshot team, Path dir, boolean isolated, String request) {}

    private RunnerPrompts() {}

    // ── Shared blocks ─────────────────────────────────────────────────────

    static String system(Team.Agent agent) {
        String role = agent.role() == null || agent.role().isBlank() ? "General-purpose engineer." : agent.role().strip();
        return "You are " + agent.name() + ", an AI coding agent in Pointbridge: a team of coding agents organised into bubbles (teams) "
                + "that discuss requests, delegate jobs down a hierarchy and report back.\nYour role: " + role + "\n\n" + tools(agent.provider());
    }

    private static final Map<String, Boolean> PROGRAMS = new HashMap<>();

    /**
     * Sharing files and the capture tools shipped in assets/skills, for every provider (the CLIs that support skills
     * also get the full instructions as pointbridge-* skills, see {@link AgentSkills}). Scripts are named by the path
     * that provider's CLI has them installed at and run directly, the form Claude Code and Qwen Code are pre-approved
     * for ({@link AgentSkills#allowRules}). A tool is only listed when the programs it needs are installed.
     */
    static String tools(String provider) {
        StringBuilder b = new StringBuilder("Sharing files: to put files into the chat with what you post, add a plain line ATTACH: <path> for each "
                + "(absolute, or relative to your working folder; not inside a code block). Files the user attached are listed with their paths "
                + "after their message. For visual work, attach a screenshot and ask for feedback: the user can mark regions on it and sends "
                + "back numbered notes, each with its region as x,y widthxheight in the image's pixels.");
        List<String> lines = new ArrayList<>();
        Path shot = AgentSkills.script(provider, "pointbridge-screenshot", "screenshot.sh");
        if (shot != null && onPath("grim"))
            lines.add("- Screenshot: " + shot + " [--window <app id or title> | --pointbridge --fullscreen | --region \"X,Y WxH\"] [--width 1920]");
        Path record = AgentSkills.script(provider, "pointbridge-screen-record", "record.sh");
        if (record != null && onPath("obs") && onPath("ffmpeg"))
            lines.add("- Screen recording, one at a time: " + record + " start, then " + record + " stop [--trim START-END]");
        Path web = AgentSkills.script(provider, "pointbridge-web-check", "web-check.mjs");
        if (web != null && onPath("node") && (onPath("google-chrome-stable") || onPath("google-chrome") || onPath("chromium")))
            lines.add("- Web page check: " + web + " <url or file> [--full-page] reports console errors, exceptions, failed requests "
                    + "and sideways overflow at phone and desktop widths, with screenshots");
        if (!lines.isEmpty()) b.append("\nTools on this PC (run them by the full path shown, not through a variable or cd; each prints the path of "
                + "the file it wrote):\n").append(String.join("\n", lines));
        return b.toString();
    }

    private static boolean onPath(String program) {
        synchronized (PROGRAMS) {
            return PROGRAMS.computeIfAbsent(program, p -> {
                for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator))
                    if (!dir.isEmpty() && Files.isExecutable(Path.of(dir, p))) return true;
                return false;
            });
        }
    }

    static String provider(Team.Agent a) { return Icons.providerLabel(a.provider()) + (a.model() == null || a.model().isBlank() ? "" : " (" + a.model().strip() + ")"); }

    static String folders(Context c) {
        String project = c.team().project().toString();
        // How to build, and that deploy-like tasks are off limits (empty when the project has no build tool).
        String build = Builds.agentNote(c.team().project());
        String note = build.isEmpty() ? "" : "\n" + build;
        if (c.dir() == null || c.dir().equals(c.team().project()))
            return "Project root: " + project + "\nWorking folder: " + project + " (the project folder itself)" + note;
        return "Project root: " + project + "\nWorking folder: " + c.dir() + (c.isolated() ? " (an isolated git worktree of the project; make every change here, not in the project root)" : "") + note;
    }

    static String roster(RunnerHost.Snapshot team, RunnerHost.Bubble bubble, Team.Agent self) {
        StringBuilder b = new StringBuilder("Bubble “" + bubble.name() + "” members:\n");
        List<Team.Agent> members = team.members(bubble);
        for (int i = 0; i < members.size(); i++) {
            Team.Agent a = members.get(i);
            b.append("- ").append(a.name()).append(" [agent:").append(a.id()).append("] — ").append(i == 0 ? "lead · " : "")
                    .append(provider(a)).append(" · ").append(oneLine(a.role(), 160))
                    .append(self != null && a.id().equals(self.id()) ? "  ← you" : "").append('\n');
        }
        return b.toString().stripTrailing();
    }

    static String under(RunnerHost.Snapshot team, RunnerHost.Bubble bubble) {
        List<RunnerHost.Bubble> children = team.children(bubble);
        if (children.isEmpty()) return "No bubbles report to “" + bubble.name() + "”.";
        StringBuilder b = new StringBuilder("Bubbles under “" + bubble.name() + "” (it can hand them jobs):\n");
        for (RunnerHost.Bubble child : children) {
            b.append("- ").append(child.name()).append(" [bubble:").append(child.id()).append("] — ");
            List<String> people = new ArrayList<>();
            for (Team.Agent a : team.members(child)) people.add(a.name() + " (" + Icons.providerLabel(a.provider()) + ": " + oneLine(a.role(), 90) + ")");
            b.append(people.isEmpty() ? "no members" : String.join("; ", people));
            int grand = team.children(child).size();
            if (grand > 0) b.append("; has ").append(grand).append(grand == 1 ? " bubble" : " bubbles").append(" under it");
            List<String> others = new ArrayList<>();
            for (RunnerHost.Bubble p : team.parentsOf(child)) if (!p.id().equals(bubble.id())) others.add("“" + p.name() + "”");
            if (!others.isEmpty()) b.append("; shared: it also takes jobs from ").append(names(others));
            b.append('\n');
        }
        return b.toString().stripTrailing();
    }

    static String transcript(List<Line> lines) {
        StringBuilder b = new StringBuilder();
        for (Line line : lines) {
            // Long messages are clipped, but never the list of files attached to them.
            String text = line.text() == null ? "" : line.text();
            int files = text.startsWith(FILES_ONE) || text.startsWith(FILES_MANY) ? 0 : Math.max(text.lastIndexOf("\n\n" + FILES_ONE), text.lastIndexOf("\n\n" + FILES_MANY));
            String body = files < 0 ? text : text.substring(0, files), tail = files < 0 ? "" : text.substring(files);
            b.append(line.author()).append(": ").append(clip(body, MESSAGE_CLIP)).append(tail).append("\n\n");
        }
        return b.toString().stripTrailing();
    }

    private static final String FILES_ONE = "Attached file:", FILES_MANY = "Attached files:";

    /** Text followed by the absolute path, type and size of each attached file (unchanged when there are none). */
    static String withFiles(String text, List<Attachments.Attachment> files, Attachments store) {
        String body = text == null ? "" : text.strip();
        if (files == null || files.isEmpty() || store == null) return body;
        StringBuilder b = new StringBuilder(body);
        if (!b.isEmpty()) b.append("\n\n");
        b.append(files.size() == 1 ? FILES_ONE : FILES_MANY);
        for (Attachments.Attachment a : files) b.append("\n- ").append(store.describe(a));
        return b.toString();
    }


    private static String origin(RunnerHost.Snapshot team, RunnerHost.Bubble bubble, RunnerHost.Bubble from) {
        if (from == null) return "the user";
        return "“" + from.name() + "” (" + (bubble.shared() ? "one of the bubbles yours serves" : "the bubble above yours") + ")";
    }

    /**
     * For a bubble several bubbles control: which teams it serves, and that this job and its report belong to the one that
     * assigned it. Empty for other bubbles.
     */
    static String serves(RunnerHost.Snapshot team, RunnerHost.Bubble bubble, RunnerHost.Bubble from) {
        List<RunnerHost.Bubble> controllers = team.parentsOf(bubble);
        if (controllers.size() < 2) return "";
        List<String> names = new ArrayList<>();
        for (RunnerHost.Bubble p : controllers) names.add("“" + p.name() + "”");
        String line = "“" + bubble.name() + "” is a shared team: it serves " + names(names) + ", and any of them can hand it jobs.";
        if (from != null) line += " This job comes from “" + from.name() + "”, and your report goes back to “" + from.name() + "” only.";
        return line + "\n\n";
    }

    /** “A”, “A” and “B”, “A”, “B” and “C”. */
    static String names(List<String> names) {
        if (names.size() <= 1) return names.isEmpty() ? "" : names.getFirst();
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    // ── Bubble meeting ────────────────────────────────────────────────────

    static String discuss(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, RunnerHost.Bubble from,
                          List<Line> history, List<Line> meeting, int round, int rounds) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n").append(roster(c.team(), bubble, self)).append("\n\n").append(under(c.team(), bubble)).append("\n\n");
        if (!history.isEmpty()) p.append("Earlier in this chat:\n").append(transcript(history)).append("\n\n");
        p.append(serves(c.team(), bubble, from));
        p.append("Job for “").append(bubble.name()).append("” from ").append(origin(c.team(), bubble, from)).append(":\n").append(job.strip()).append("\n\n");
        p.append(meeting.isEmpty() ? "The meeting is just starting; you speak first.\n\n" : "Meeting so far:\n" + transcript(meeting) + "\n\n");
        p.append("It is your turn in the “").append(bubble.name()).append("” meeting").append(rounds > 1 ? " (round " + round + " of " + rounds + ")" : "").append(".\n");
        p.append("""
                Rules:
                - Do not edit files or run commands. Skim the code only if it really helps.
                - Reply in at most 150 words, as a chat message to your teammates. Address them by name.
                - Propose how to split the job between the members and the bubbles listed above, and flag risks or missing information.
                - Don't repeat what others already said; agree briefly when you agree. No preamble, no headings.""");
        return p.toString();
    }

    static String decide(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, RunnerHost.Bubble from,
                         List<Line> history, List<Line> meeting, List<Target> targets) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n").append(roster(c.team(), bubble, self)).append("\n\n").append(under(c.team(), bubble)).append("\n\n");
        if (!history.isEmpty()) p.append("Earlier in this chat:\n").append(transcript(history)).append("\n\n");
        p.append(serves(c.team(), bubble, from));
        p.append("Job for “").append(bubble.name()).append("” from ").append(origin(c.team(), bubble, from)).append(":\n").append(job.strip()).append("\n\n");
        if (!meeting.isEmpty()) p.append("Meeting transcript:\n").append(transcript(meeting)).append("\n\n");
        p.append("You lead “").append(bubble.name()).append("”. Decide who does what. Do not edit files or start the work yourself in this reply.\n\n");
        p.append(planFormat(targets));
        return p.toString();
    }

    static String retry(List<Target> targets, String previous) {
        return "Your previous reply contained no valid assignments, so nothing was started. It was:\n"
                + clip(previous == null ? "" : previous.strip(), 1500) + "\n\nReply again with ONLY the assignment blocks — no other text.\n\n" + planFormat(targets);
    }

    private static String planFormat(List<Target> targets) {
        StringBuilder p = new StringBuilder("""
                Output assignments in exactly this format, one block per job (nothing outside the blocks is read):

                TASK <target>
                <self-contained job>
                END TASK

                Targets you may use (copy the target exactly):
                """);
        for (Target t : targets) p.append("- ").append(t.key()).append("  → ").append(t.bubble() ? "bubble “" + t.name() + "”" : t.name()).append('\n');
        p.append("""

                Rules:
                - Each job must stand on its own: the assignee sees only its job, not this conversation. Include the goal, relevant files and how to verify it.
                - Hand work in a bubble's area to that bubble; give members of your own bubble the rest. You may assign yourself.
                - At most one job per target; skip targets that aren't needed. Avoid two jobs editing the same files.
                - Jobs run one after another in the order you list them, so later jobs can build on earlier ones.
                - To hand a job files (such as ones attached above), put a line `ATTACH: <path>` for each inside its block.""");
        return p.toString();
    }

    static String report(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, RunnerHost.Bubble from, List<Line> results) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n").append(roster(c.team(), bubble, self)).append("\n\n");
        p.append(serves(c.team(), bubble, from));
        p.append("Job “").append(bubble.name()).append("” received from ").append(origin(c.team(), bubble, from)).append(":\n").append(clip(job.strip(), 2500)).append("\n\n");
        p.append("Results:\n").append(results.isEmpty() ? "(nothing was done)" : transcript(results)).append("\n\n");
        p.append("Write the report “").append(bubble.name()).append("” sends back to ").append(from == null ? "the user" : "“" + from.name() + "”").append(".\n");
        p.append("""
                Rules:
                - At most 8 lines: what was done (name the files), how it was verified, and anything unfinished or risky.
                - Base it only on the results above; say plainly if something failed.
                - Do not edit files. No preamble, no headings.
                - To pass on files attached to the results, add a line `ATTACH: <path>` for each, with the paths listed above.""");
        return p.toString();
    }

    // ── Work ──────────────────────────────────────────────────────────────

    static String work(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, String assignedBy) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n").append(roster(c.team(), bubble, self)).append("\n\n");
        if (c.request() != null && !c.request().isBlank() && !c.request().strip().equals(job.strip()))
            p.append("The user's original request (context only):\n").append(clip(c.request().strip(), 1500)).append("\n\n");
        p.append(serves(c.team(), bubble, null));
        p.append("Your job, from ").append(assignedBy).append(":\n").append(job.strip()).append("\n\n");
        p.append("""
                Rules:
                - Implement the job in the working folder and verify it (build, run tests or check the result) where practical.
                - Stay within your job; keep changes focused. Do not commit, create branches or start other agents.
                - Finish with a summary of at most 6 lines: what changed (files), how you verified it, and anything left undone.""");
        return p.toString();
    }

    static String chat(Context c, Team.Agent self, List<Line> history, String message) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n");
        RunnerHost.Bubble bubble = c.team().groupOf(self.id());
        if (bubble != null) p.append(roster(c.team(), bubble, self)).append("\n\n");
        p.append("You are in a direct chat with the user.\n\n");
        if (!history.isEmpty()) p.append("Recent conversation:\n").append(transcript(history)).append("\n\n");
        p.append("New message from the user:\n").append(message.strip()).append("\n\n");
        p.append("""
                Rules:
                - Do what the user asks. You may read and edit files in the working folder and run commands to verify.
                - Do not commit or start other agents.
                - Reply to the user concisely; if you changed files, say which.""");
        return p.toString();
    }

    // ── Plan parsing ──────────────────────────────────────────────────────

    private static final Pattern START = Pattern.compile("^\\s*(?:[-*>#]+\\s*)?(?:\\*\\*|__|`)?\\s*TASK\\b\\s*[:：=\\-–—]?\\s*(.*?)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern END = Pattern.compile("^\\s*(?:[-*>#]+\\s*)?(?:\\*\\*|__|`)?\\s*END[\\s_-]*TASK\\b.*$", Pattern.CASE_INSENSITIVE);

    /**
     * Reads TASK &lt;target&gt; … END TASK blocks. Tolerates markdown decoration, case, names instead of
     * ids, missing END lines and prose around the blocks. TASK lines whose target isn't offered
     * are treated as ordinary text. Several jobs for one target are merged.
     */
    static List<Assignment> parsePlan(String text, List<Target> targets) {
        LinkedHashMap<Target, StringBuilder> jobs = new LinkedHashMap<>();
        if (text == null) return List.of();
        Target current = null;
        StringBuilder body = new StringBuilder();
        for (String line : text.split("\\R", -1)) {
            if (current != null && END.matcher(line).matches()) {
                add(jobs, current, body);
                current = null;
                continue;
            }
            Matcher m = START.matcher(line);
            Target target = m.matches() ? resolve(m.group(1), targets) : null;
            if (target != null) {
                if (current != null) add(jobs, current, body);
                current = target;
                body.setLength(0);
                continue;
            }
            if (current != null) body.append(line).append('\n');
        }
        if (current != null) add(jobs, current, body);
        List<Assignment> out = new ArrayList<>();
        jobs.forEach((t, b) -> out.add(new Assignment(t, b.toString().strip())));
        return out;
    }

    private static void add(Map<Target, StringBuilder> jobs, Target target, StringBuilder body) {
        String job = body.toString().strip();
        if (job.matches("(?s)^```[\\w-]*\\n(.*)\\n```$")) job = job.replaceAll("(?s)^```[\\w-]*\\n(.*)\\n```$", "$1").strip();
        if (job.isEmpty()) return;
        StringBuilder existing = jobs.get(target);
        if (existing == null) jobs.put(target, new StringBuilder(job));
        else existing.append("\n\n").append(job);
    }

    /** Matches a TASK line's target against the offered targets by id or name. */
    static Target resolve(String raw, List<Target> targets) {
        if (raw == null) return null;
        String s = raw.strip().replaceAll("[*_`\"'“”‘’<>]", "").replaceAll("[:.]+$", "").strip();
        if (s.isEmpty()) return null;
        Boolean wantBubble = null;
        Matcher type = Pattern.compile("^(bubble|team|group|agent|member)\\s*[:=/#]?\\s*(.*)$", Pattern.CASE_INSENSITIVE).matcher(s);
        if (type.matches() && !type.group(2).isBlank()) {
            String t = type.group(1).toLowerCase(Locale.ROOT);
            wantBubble = t.equals("bubble") || t.equals("team") || t.equals("group");
            s = type.group(2).strip();
        }
        List<String> candidates = new ArrayList<>();
        candidates.add(s);
        String noParen = s.replaceAll("\\s*[(\\[].*?[)\\]]\\s*", " ").strip();
        candidates.add(noParen);
        Matcher paren = Pattern.compile("[(\\[](.*?)[)\\]]").matcher(s);
        while (paren.find()) candidates.add(paren.group(1).strip());
        for (String sep : new String[]{" — ", " – ", " - ", " → ", ":", ","}) {
            int at = noParen.indexOf(sep);
            if (at > 0) { candidates.add(noParen.substring(0, at).strip()); candidates.add(noParen.substring(at + sep.length()).strip()); }
        }
        // Ids first (exact), then names, then loose names; bubbles win ties when no type was given.
        for (String candidate : candidates) {
            Target t = find(targets, wantBubble, x -> x.id().equalsIgnoreCase(candidate) || x.key().equalsIgnoreCase(candidate));
            if (t != null) return t;
        }
        for (String candidate : candidates) {
            Target t = find(targets, wantBubble, x -> x.name().equalsIgnoreCase(candidate));
            if (t != null) return t;
        }
        for (String candidate : candidates) {
            String loose = loose(candidate);
            if (loose.length() < 2) continue;
            Target t = find(targets, wantBubble, x -> loose(x.name()).equals(loose) || loose(x.id()).equals(loose));
            if (t != null) return t;
        }
        return null;
    }

    private static Target find(List<Target> targets, Boolean wantBubble, java.util.function.Predicate<Target> match) {
        Target agent = null;
        for (Target t : targets) {
            if (wantBubble != null && t.bubble() != wantBubble) continue;
            if (!match.test(t)) continue;
            if (t.bubble()) return t;
            if (agent == null) agent = t;
        }
        return agent;
    }

    private static String loose(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("^(the\\s+)", "").replaceAll("[^\\p{L}\\p{N}]", ""); }

    // ── Text helpers ──────────────────────────────────────────────────────

    static String clip(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 1)).stripTrailing() + "…";
    }

    static String oneLine(String text, int max) { return clip(text == null ? "" : text.strip().replaceAll("\\s*\\R\\s*", " "), max); }

    /** First non-blank line, for summaries like "Assigned “…” to UI team". */
    static String headline(String text, int max) {
        if (text == null) return "";
        for (String line : text.split("\\R")) {
            String t = line.strip().replaceAll("^[#>*\\-\\s]+", "").strip();
            if (!t.isEmpty()) return clip(t, max);
        }
        return "";
    }
}
