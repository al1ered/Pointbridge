import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Prompt text for every kind of turn, the tolerant TASK / END TASK plan parser and the router's answer parser. */
final class RunnerPrompts {
    static final int TRANSCRIPT = 12, MESSAGE_CLIP = 900;

    /** A job target offered to a bubble lead: "bubble:&lt;id&gt;" or "agent:&lt;id&gt;". */
    record Target(String key, String id, String name, boolean bubble) {}

    /** A job for {@code target}; {@code after} are earlier targets of the same plan whose jobs must finish first. */
    record Assignment(Target target, String job, List<Target> after) {
        Assignment {
            after = after == null ? List.of() : List.copyOf(after);
        }

        Assignment(Target target, String job) { this(target, job, List.of()); }
    }

    /** The router's choice: how hard the request is, who takes it and why. */
    record Route(String difficulty, Target target, String why) {
        static final List<String> DIFFICULTIES = List.of("trivial", "small", "medium", "large");

        boolean large() { return difficulty.equals("large"); }
    }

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
        return decide(c, bubble, self, job, from, history, meeting, targets, false);
    }

    /** {@code meetingOption}: the lead may ask for a meeting (a reply of just MEETING) before splitting the job. */
    static String decide(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, RunnerHost.Bubble from,
                         List<Line> history, List<Line> meeting, List<Target> targets, boolean meetingOption) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n").append(roster(c.team(), bubble, self)).append("\n\n").append(under(c.team(), bubble)).append("\n\n");
        if (!history.isEmpty()) p.append("Earlier in this chat:\n").append(transcript(history)).append("\n\n");
        p.append(serves(c.team(), bubble, from));
        p.append("Job for “").append(bubble.name()).append("” from ").append(origin(c.team(), bubble, from)).append(":\n").append(job.strip()).append("\n\n");
        if (!meeting.isEmpty()) p.append("Meeting transcript:\n").append(transcript(meeting)).append("\n\n");
        p.append("You lead “").append(bubble.name()).append("”. Decide who does what, quickly. Do not edit files or start the work yourself in this reply, "
                + "and don't investigate the code to decide: name the files you already know and let the assignee explore.\n\n");
        if (meetingOption) p.append("Only if the job is big and risky enough that the members should talk it through before you split it, reply with just the word MEETING instead of assignments.\n\n");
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
                - Give each job to the most specific target that can do it alone: a small job goes to one owner (you may assign yourself), and a bubble only gets work in its area that needs its team.
                - At most one job per target; skip targets that aren't needed. Split only into parts that edit different files.
                - Jobs run at the same time. When a job needs another job's result first, write AFTER and that target on its TASK line, e.g. `TASK agent:x AFTER bubble:y`: it starts when that job finishes and gets its summary. Only jobs listed earlier can be named.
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

    /** A job's text with the summaries of the jobs it waited for (AFTER), so it builds on them without re-discovering them. */
    static String withEarlier(String job, List<Line> earlier) {
        if (earlier == null || earlier.isEmpty()) return job;
        return job.strip() + "\n\nResults of the jobs this one waited for:\n" + transcript(earlier);
    }

    /**
     * Whether an agent's work and chat turns may run Claude Code workflows: a Claude agent on ultracode (those turns are never
     * capped, so the agent's own effort is the turn's).
     */
    static boolean workflows(Team.Agent a) { return "claude".equals(a.provider()) && "ultracode".equals(a.effort() == null ? "" : a.effort().strip()); }

    static String work(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, String assignedBy) { return work(c, bubble, self, job, assignedBy, ""); }

    /** {@code ask}: the {@link #askBlock} for this agent ("" when it has nobody to ask). */
    static String work(Context c, RunnerHost.Bubble bubble, Team.Agent self, String job, String assignedBy, String ask) {
        boolean asks = ask != null && !ask.isEmpty();
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n").append(roster(c.team(), bubble, self)).append("\n\n");
        if (asks) p.append(ask).append("\n\n");
        if (c.request() != null && !c.request().isBlank() && !c.request().strip().equals(job.strip()))
            p.append("The user's original request (context only):\n").append(clip(c.request().strip(), 1500)).append("\n\n");
        p.append(serves(c.team(), bubble, null));
        p.append("Your job, from ").append(assignedBy).append(":\n").append(job.strip()).append("\n\n");
        p.append("Rules:\n- Implement the job in the working folder and verify it (build, run tests or check the result) where practical.\n");
        if (workflows(self))
            p.append("- Stay within your job; keep changes focused. Do not commit or create branches. When the job is big enough to split, use Claude Code's Workflow tool; don't start Pointbridge agents yourself. Your turn stays open while a workflow runs: give your summary after its result arrives.")
                    .append(asks ? " Asking the teammates listed above is fine.\n" : "\n");
        else
            p.append(asks ? "- Stay within your job; keep changes focused. Do not commit, create branches or start other agents; asking the teammates listed above is fine.\n"
                    : "- Stay within your job; keep changes focused. Do not commit, create branches or start other agents.\n");
        p.append("- Finish with a summary of at most 6 lines: what changed (files), how you verified it, and anything left undone.");
        return p.toString();
    }

    /**
     * What an agent that may ask other bubbles is told (empty when it may ask nobody): who it can ask, how to run its ask
     * script, and the limits. {@code live} is the team as it is now; partners come from its communication connections.
     */
    static String askBlock(RunnerHost.Snapshot live, Team.Agent self, Path script) {
        List<Team.Agent> partners = HelpDesk.partners(live, self.id());
        if (script == null) return "";
        // Asking the person needs no connection: even an agent with no teammates to ask can put a question to them.
        if (partners.isEmpty()) return userAskBlock(self, script);
        StringBuilder b = new StringBuilder("You can ask teammates in connected bubbles for help while you work. They answer from a separate read-only turn: they can read the project but won't edit it or do your job.\n");
        for (Team.Agent a : partners) {
            RunnerHost.Bubble home = live.groupOf(a.id());
            boolean lead = home != null && a.id().equals(home.lead());
            b.append("- ").append(a.name()).append(" [agent:").append(a.id()).append("] — ").append(lead ? "lead of " : "").append("“").append(home == null ? "?" : home.name()).append("” · ")
                    .append(provider(a)).append(" · ").append(oneLine(a.role(), 120)).append('\n');
        }
        String example = partners.getFirst().name().matches("[A-Za-z0-9_.-]+") ? partners.getFirst().name() : "'" + partners.getFirst().name().replace("'", "'\\''") + "'";
        b.append("Ask: ").append(script).append(' ').append(example).append(" \"<one specific question, naming the files involved>\"\n");
        b.append("Long question: ").append(script).append(' ').append(example).append(" - <<'EOF'\n…\nEOF\n");
        b.append("It waits up to about 90 seconds; if the answer isn't ready it prints a number to use with ").append(script).append(" --wait <number>. Ask only when their knowledge really helps, at most ")
                .append(HelpDesk.PER_TURN).append(" questions per turn. ").append(script).append(" --list shows who is free.");
        if ("codex".equals(self.provider())) b.append("\nAllow the command up to 2 minutes (for example timeout_ms 120000).");
        b.append("\n\n").append(userAskBlock(self, script));
        return b.toString();
    }

    /** How to put a question to the person, which needs no connection and waits far longer than a teammate's answer. */
    static final String USER_ASK = "You can also ask the user, who answers on the PC or their phone:";

    private static String userAskBlock(Team.Agent self, Path script) {
        StringBuilder b = new StringBuilder(USER_ASK + "\n");
        b.append(script).append(" you \"<the decision, in one question>\" --options \"Keep both|Replace the old one\" --header \"Overwrite?\"\n");
        b.append(script).append(" you \"<question>\"   (no --options: they answer in their own words; --header is optional, ")
                .append(HelpDesk.HEADER_MAX).append(" characters)\n");
        long minutes = Math.max(1, HelpDesk.userAskMillis / 60_000);
        b.append("Ask only for a decision you genuinely can't make yourself, ")
                .append(HelpDesk.USER_PER_TURN == 1 ? "once per turn" : "at most " + HelpDesk.USER_PER_TURN + " per turn")
                .append(". It waits about ").append(minutes)
                .append(" minutes; if nobody answers you're told so and should carry on, saying what you assumed.");
        if ("codex".equals(self.provider())) b.append("\nAllow this command up to 25 minutes (for example timeout_ms 1500000).");
        return b.toString();
    }

    /** When a continuing chat's partners changed since its session was told: the new block, or that asking is over. */
    static String askChanged(String block) {
        if (block == null || block.isEmpty()) return "You can no longer ask other bubbles for help.";
        // Only the user is left to ask: say the teammates are gone, then how to reach the user.
        if (block.startsWith(USER_ASK)) return "You can no longer ask other bubbles for help.\n\n" + block;
        return block;
    }

    /** The turn in which {@code helper} answers {@code asker}'s question: read-only, short, from the asker's working folder. */
    static String consult(Context c, RunnerHost.Snapshot live, Team.Agent helper, Team.Agent asker, String askerJob, String recent, String question) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n");
        RunnerHost.Bubble helperBubble = live.groupOf(helper.id()), askerBubble = live.groupOf(asker.id());
        if (helperBubble != null) p.append(roster(live, helperBubble, helper)).append("\n\n");
        p.append(asker.name()).append(" (").append(provider(asker)).append(", in “").append(askerBubble == null ? "?" : askerBubble.name()).append("”, ")
                .append(oneLine(asker.role(), 160)).append(") is working on:\n").append(headline(askerJob, 300)).append("\n\n");
        if (recent != null && !recent.isBlank()) p.append("Your latest work in Pointbridge (context only):\n").append(clip(recent.strip(), 1500)).append("\n\n");
        p.append(asker.name()).append(" asks you:\n").append(question.strip()).append("\n\n");
        p.append("""
                Rules:
                - Answer the question only; don't do their job. You can read and search files; you can't edit files or run commands.
                - At most 200 words. Name files and symbols. If you aren't sure, say so rather than guess.
                - No preamble or headings; plain text.""");
        return p.toString();
    }

    static String chat(Context c, Team.Agent self, List<Line> history, String message) { return chat(c, self, history, message, false); }

    static String chat(Context c, Team.Agent self, List<Line> history, String message, boolean afterInterrupt) { return chat(c, self, history, message, afterInterrupt, ""); }

    /** {@code afterInterrupt}: the user interrupted the agent's previous turn in this chat. {@code ask}: its {@link #askBlock}, or "". */
    static String chat(Context c, Team.Agent self, List<Line> history, String message, boolean afterInterrupt, String ask) {
        boolean asks = ask != null && !ask.isEmpty();
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n");
        RunnerHost.Bubble bubble = c.team().groupOf(self.id());
        if (bubble != null) p.append(roster(c.team(), bubble, self)).append("\n\n");
        p.append("You are in a direct chat with the user.\n\n");
        if (asks) p.append(ask).append("\n\n");
        if (!history.isEmpty()) p.append("Recent conversation:\n").append(transcript(history)).append("\n\n");
        if (afterInterrupt) p.append(INTERRUPTED).append("\n\n");
        p.append(message.startsWith(MESSAGES) ? message.strip() : "New message from the user:\n" + message.strip()).append("\n\n");
        p.append("Rules:\n- Do what the user asks. You may read and edit files in the working folder and run commands to verify.\n");
        if (workflows(self))
            p.append("- Do not commit. You may use Claude Code's Workflow tool for substantial work; don't start Pointbridge agents yourself.").append(asks ? " Asking the teammates listed above is fine.\n" : "\n");
        else
            p.append(asks ? "- Do not commit or start other agents; asking the teammates listed above is fine.\n" : "- Do not commit or start other agents.\n");
        p.append("- Reply to the user concisely; if you changed files, say which.");
        return p.toString();
    }

    static final String MESSAGES = "New messages from the user, oldest first:";

    static final String INTERRUPTED = "The user interrupted your previous turn before it finished; anything you had not done yet was not done.";

    /** Told to an agent whose session was gone when its turn started, so it doesn't answer as if it remembered the thread. */
    static final String LOST_SESSION = "Your earlier session could not be continued, so you are starting fresh: everything you need is written out below, and nothing you remember from before is loaded.";

    /**
     * A direct chat's next message for a session that continues (the CLI already has the conversation and the rules): just
     * what's new, and whether the user interrupted the last turn.
     */
    static String chatContinued(String message, boolean afterInterrupt) {
        StringBuilder p = new StringBuilder();
        if (afterInterrupt) p.append(INTERRUPTED).append("\n\n");
        p.append(message.startsWith(MESSAGES) ? message.strip() : message.strip());
        return p.toString();
    }

    /** Several messages that waited for one turn, as one block (a single message stays as it is). */
    /**
     * A job for a native Claude agent: the task as written, with one line saying who asked, and nothing else. No role, no
     * rules and no report format — the session answers as it would to a person typing in a terminal.
     */
    static String handedOver(String task, String assignedBy) {
        String who = assignedBy == null || assignedBy.isBlank() ? null : assignedBy.strip();
        return (who == null ? "" : "From " + who + ":\n\n") + task.strip();
    }

    static String messages(List<String> texts) {
        if (texts.size() == 1) return texts.getFirst();
        StringBuilder b = new StringBuilder(MESSAGES);
        for (int i = 0; i < texts.size(); i++) b.append("\n\n").append(i + 1).append(". ").append(texts.get(i).strip());
        return b.toString();
    }

    // ── Routing ───────────────────────────────────────────────────────────

    /**
     * The router's turn: pick who takes the user's request from the names and roles alone. {@code options} describes every
     * target, one line each, keyed like plan targets; the answer is one line of JSON (see {@link #parseRoute}).
     */
    static String route(Context c, Team.Agent self, String options, List<Line> history, String request) {
        return route(c, self, options, history, request, null);
    }

    /** {@code previous}: who took the last request routed in this chat (an agent's name, or "the “X” team"), or null. */
    static String route(Context c, Team.Agent self, String options, List<Line> history, String request, String previous) {
        StringBuilder p = new StringBuilder();
        p.append(folders(c)).append("\n\n");
        p.append("You route requests for this team. You don't do the work and you don't read code or run anything: decide in a few seconds who "
                + "takes the request below, from what the names and roles say.\n\n");
        p.append("Who can take it:\n").append(options.strip()).append("\n\n");
        if (!history.isEmpty()) p.append("Earlier in this chat:\n").append(transcript(history)).append("\n\n");
        if (previous != null && !previous.isBlank())
            p.append("The last request in this chat went to ").append(previous.strip()).append(". A follow-up about that same work (a fix, a change, "
                    + "\"also …\", a question about what was done) goes to them again, even when someone else could do it; a new, unrelated request is chosen as usual.\n\n");
        p.append("Request from the user:\n").append(request.strip()).append("\n\n");
        p.append("""
                How to choose:
                - trivial, small or medium: one agent who can do it alone, even when it touches two areas. Pick the agent whose role fits best; a busy agent is fine when it fits clearly better (the request waits for it).
                - large: work that needs several people at once. Pick the team (bubble) whose area it is, or the main team for work across areas.
                Answer with only this JSON on one line and nothing else:
                {"difficulty":"trivial|small|medium|large","target":"<a name exactly as listed>","why":"<under 12 words>"}""");
        return p.toString();
    }

    static String routeRetry(String previous) {
        return "Your previous answer couldn't be used (not the JSON asked for, or a target that isn't listed). It was:\n"
                + clip(previous == null ? "" : previous.strip(), 600) + "\n\nAnswer again with only the JSON line.";
    }

    /** Reads the router's JSON answer (tolerating prose or a code fence around it); null when it isn't usable. */
    static Route parseRoute(String text, List<Target> targets) {
        if (text == null) return null;
        for (int start = text.indexOf('{'); start >= 0; start = text.indexOf('{', start + 1)) {
            int end = closing(text, start);
            if (end < 0) continue;
            Map<String, Object> answer = Json.object(text.substring(start, end + 1));
            if (answer == null) continue;
            String difficulty = Json.strOr(answer, "", "difficulty").strip().toLowerCase(Locale.ROOT);
            if (!Route.DIFFICULTIES.contains(difficulty)) continue;
            Target target = resolve(Json.str(answer, "target"), targets);
            if (target == null) continue;
            return new Route(difficulty, target, oneLine(Json.strOr(answer, "", "why"), 120));
        }
        return null;
    }

    /** The index of the brace closing the one at {@code open}, skipping strings; -1 when it never closes. */
    private static int closing(String text, int open) {
        int depth = 0;
        boolean string = false;
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (string) {
                if (ch == '\\') i++;
                else if (ch == '"') string = false;
            } else if (ch == '"') string = true;
            else if (ch == '{') depth++;
            else if (ch == '}' && --depth == 0) return i;
        }
        return -1;
    }

    /** A lead's reply asking for a meeting before it plans (just the word, maybe decorated). */
    static boolean asksForMeeting(String text) {
        return text != null && text.strip().replaceAll("[*_`#>.!\\s]", "").equalsIgnoreCase("MEETING");
    }

    /** Whether the user's request asks the team to talk it over first. */
    static boolean wantsDiscussion(String request) {
        return request != null && Pattern.compile("\\b(discuss\\w*|meeting|brainstorm\\w*|debate|talk (it|this) over|weigh in)\\b", Pattern.CASE_INSENSITIVE).matcher(request).find();
    }

    // ── Plan parsing ──────────────────────────────────────────────────────

    private static final Pattern START = Pattern.compile("^\\s*(?:[-*>#]+\\s*)?(?:\\*\\*|__|`)?\\s*TASK\\b\\s*[:：=\\-–—]?\\s*(.*?)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern END = Pattern.compile("^\\s*(?:[-*>#]+\\s*)?(?:\\*\\*|__|`)?\\s*END[\\s_-]*TASK\\b.*$", Pattern.CASE_INSENSITIVE);

    private static final Pattern AFTER = Pattern.compile("^(.*?)\\s+AFTER\\s*[:=]?\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern AFTER_LINE = Pattern.compile("^\\s*(?:[-*>]+\\s*)?(?:\\*\\*|__)?\\s*AFTER\\s*[:=]\\s*(.+?)\\s*(?:\\*\\*|__)?\\s*$", Pattern.CASE_INSENSITIVE);

    /**
     * Reads TASK &lt;target&gt; … END TASK blocks. Tolerates markdown decoration, case, names instead of
     * ids, missing END lines and prose around the blocks. TASK lines whose target isn't offered
     * are treated as ordinary text. Several jobs for one target are merged. A job waits for the
     * targets named after AFTER on its TASK line (or on an "AFTER: …" first line in its block);
     * only targets listed earlier count, so the order can't loop.
     */
    static List<Assignment> parsePlan(String text, List<Target> targets) {
        LinkedHashMap<Target, StringBuilder> jobs = new LinkedHashMap<>();
        Map<Target, LinkedHashSet<Target>> after = new HashMap<>();
        if (text == null) return List.of();
        Target current = null;
        boolean opening = false;
        StringBuilder body = new StringBuilder();
        for (String line : text.split("\\R", -1)) {
            if (current != null && END.matcher(line).matches()) {
                add(jobs, current, body);
                current = null;
                continue;
            }
            Matcher m = START.matcher(line);
            Target target = null;
            List<Target> deps = List.of();
            if (m.matches()) {
                Matcher a = AFTER.matcher(m.group(1));
                if (a.matches() && resolve(a.group(1), targets) != null) {
                    target = resolve(a.group(1), targets);
                    deps = resolveAll(a.group(2), targets);
                } else {
                    target = resolve(m.group(1), targets);
                }
            }
            if (target != null) {
                if (current != null) add(jobs, current, body);
                current = target;
                opening = true;
                body.setLength(0);
                after.computeIfAbsent(target, k -> new LinkedHashSet<>()).addAll(deps);
                continue;
            }
            if (current != null) {
                Matcher dep = opening ? AFTER_LINE.matcher(line) : null;
                if (dep != null && dep.matches()) {
                    after.computeIfAbsent(current, k -> new LinkedHashSet<>()).addAll(resolveAll(dep.group(1), targets));
                    continue;
                }
                if (!line.isBlank()) opening = false;
                body.append(line).append('\n');
            }
        }
        if (current != null) add(jobs, current, body);
        List<Assignment> out = new ArrayList<>();
        List<Target> earlier = new ArrayList<>();
        jobs.forEach((t, b) -> {
            List<Target> deps = new ArrayList<>();
            for (Target d : after.getOrDefault(t, new LinkedHashSet<>())) if (!d.equals(t) && earlier.contains(d)) deps.add(d);
            out.add(new Assignment(t, b.toString().strip(), deps));
            earlier.add(t);
        });
        return out;
    }

    /** Targets named in "a, b and c". */
    private static List<Target> resolveAll(String raw, List<Target> targets) {
        List<Target> out = new ArrayList<>();
        for (String part : raw.split("\\s*(?:,|;|&|\\band\\b)\\s*")) {
            Target t = resolve(part, targets);
            if (t != null && !out.contains(t)) out.add(t);
        }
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
