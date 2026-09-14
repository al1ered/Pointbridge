import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Agent skills: installing and updating them in the CLIs' skill folders, and the skills shipped in assets/skills. */
public class SkillsTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("pointbridge-skills-tests");
        try {
            installAndUpdate(temp.resolve("install"));
            foreignFolders(temp.resolve("foreign"));
            targets(temp.resolve("home"));
            shipped(temp.resolve("shipped"));
            allowRules(temp.resolve("rules"));
            commandLines(temp.resolve("commands"));
            prompts();
        } finally {
            AgentSkills.deleteTree(temp);
        }
        System.out.println("PASS: skill install, update, removal, foreign folders, CLI targets, shipped skills, script permission rules, Claude and Qwen command lines and the tools prompt");
    }

    static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    static void skill(Path source, String name, String body) throws IOException {
        write(source.resolve(name).resolve("SKILL.md"), "---\nname: " + name + "\ndescription: Test skill.\n---\n" + body);
    }

    static void installAndUpdate(Path root) throws IOException {
        Path source = root.resolve("source"), skills = root.resolve("home/.claude/skills");
        skill(source, "pointbridge-alpha", "Run {{SKILL_DIR}}/scripts/run.sh\n");
        write(source.resolve("pointbridge-alpha/scripts/run.sh"), "#!/bin/sh\necho alpha\n");
        Files.setPosixFilePermissions(source.resolve("pointbridge-alpha/scripts/run.sh"), PosixFilePermissions.fromString("rwxr-xr-x"));
        write(source.resolve("pointbridge-alpha/SKILL.md~"), "editor backup");
        skill(source, "pointbridge-beta", "Beta.\n");
        skill(source, "other-skill", "Not ours to ship.\n");
        write(source.resolve("pointbridge-notaskill/readme.txt"), "no SKILL.md");

        AgentSkills.Report first = AgentSkills.install(source, skills);
        check(first.installed().equals(List.of("pointbridge-alpha", "pointbridge-beta")), "installs the shipped pointbridge-* skills: " + first);
        check(first.updated().isEmpty() && first.removed().isEmpty() && first.leftAlone().isEmpty(), "nothing else on a first install: " + first);
        Path alpha = skills.resolve("pointbridge-alpha");
        check(Files.readString(alpha.resolve("SKILL.md")).contains("Run " + alpha.toAbsolutePath() + "/scripts/run.sh"), "the skill folder token is filled in");
        check(Files.isExecutable(alpha.resolve("scripts/run.sh")), "scripts stay executable");
        check(!Files.exists(alpha.resolve("SKILL.md~")), "editor backups are not installed");
        check(!Files.exists(skills.resolve("other-skill")) && !Files.exists(skills.resolve("pointbridge-notaskill")), "only pointbridge-* folders with a SKILL.md");
        check(AgentSkills.hash(source.resolve("pointbridge-alpha")).equals(AgentSkills.installedHash(alpha)), "the marker records the shipped hash");

        check(!AgentSkills.install(source, skills).changed(), "a second install changes nothing");

        write(skills.resolve(".pointbridge-beta.staging-1234/SKILL.md"), "half-copied");
        write(source.resolve("pointbridge-alpha/scripts/run.sh"), "#!/bin/sh\necho alpha 2\n");
        AgentSkills.Report update = AgentSkills.install(source, skills);
        check(update.updated().equals(List.of("pointbridge-alpha")) && update.installed().isEmpty(), "a changed skill is replaced, the others kept: " + update);
        check(Files.readString(alpha.resolve("scripts/run.sh")).contains("alpha 2"), "the new content is in place");
        check(!Files.exists(skills.resolve(".pointbridge-beta.staging-1234")), "staging folders left by an interrupted install are cleared");
        try (Stream<Path> left = Files.list(skills)) {
            check(left.noneMatch(p -> p.getFileName().toString().contains(".staging-")), "no staging folders remain after an update");
        }

        String before = AgentSkills.hash(source.resolve("pointbridge-alpha"));
        Files.setPosixFilePermissions(source.resolve("pointbridge-alpha/scripts/run.sh"), PosixFilePermissions.fromString("rw-r--r--"));
        check(!before.equals(AgentSkills.hash(source.resolve("pointbridge-alpha"))), "the executable bit is part of the hash");
        check(AgentSkills.install(source, skills).updated().equals(List.of("pointbridge-alpha")), "a permission change updates the skill");
        check(!Files.isExecutable(alpha.resolve("scripts/run.sh")), "and the installed script follows it");

        // A skill no longer shipped goes away; so does a file deleted from a shipped skill.
        write(source.resolve("pointbridge-beta/extra.md"), "extra");
        AgentSkills.install(source, skills);
        check(Files.exists(skills.resolve("pointbridge-beta/extra.md")), "new files arrive with the update");
        Files.delete(source.resolve("pointbridge-beta/extra.md"));
        AgentSkills.install(source, skills);
        check(!Files.exists(skills.resolve("pointbridge-beta/extra.md")), "files dropped from a skill are dropped when installed");
        AgentSkills.deleteTree(source.resolve("pointbridge-beta"));
        AgentSkills.Report removal = AgentSkills.install(source, skills);
        check(removal.removed().equals(List.of("pointbridge-beta")) && !Files.exists(skills.resolve("pointbridge-beta")), "skills no longer shipped are removed: " + removal);
    }

    static void foreignFolders(Path root) throws IOException {
        Path source = root.resolve("source"), skills = root.resolve("skills");
        skill(source, "pointbridge-alpha", "Shipped.\n");
        skill(source, "pointbridge-beta", "Shipped.\n");
        skill(source, "pointbridge-gamma", "Shipped.\n");
        // The user's own folder under a shipped name, one whose marker they deleted, and one they don't ship with us.
        write(skills.resolve("pointbridge-alpha/SKILL.md"), "mine");
        write(skills.resolve("pointbridge-mine/SKILL.md"), "mine too");
        write(skills.resolve("unrelated/SKILL.md"), "someone else's");
        Path elsewhere = root.resolve("elsewhere");
        write(elsewhere.resolve("SKILL.md"), "linked");
        write(elsewhere.resolve(AgentSkills.MARKER), "0000\n");
        Files.createSymbolicLink(skills.resolve("pointbridge-beta"), elsewhere);
        Files.createSymbolicLink(skills.resolve("pointbridge-stale-link"), elsewhere);

        AgentSkills.Report report = AgentSkills.install(source, skills);
        check(report.leftAlone().equals(List.of("pointbridge-alpha", "pointbridge-beta")), "folders without a marker and symbolic links are left alone: " + report);
        check(report.installed().equals(List.of("pointbridge-gamma")) && report.removed().isEmpty(), "only the free name is installed: " + report);
        check(Files.readString(skills.resolve("pointbridge-alpha/SKILL.md")).equals("mine"), "the user's folder is untouched");
        check(Files.exists(skills.resolve("pointbridge-mine/SKILL.md")) && Files.exists(skills.resolve("unrelated/SKILL.md")), "unmanaged folders are never removed");
        check(Files.readString(elsewhere.resolve("SKILL.md")).equals("linked") && Files.isSymbolicLink(skills.resolve("pointbridge-stale-link")), "links are not followed or removed");

        // Deleting the marker keeps an installed skill as the user's own.
        Path gamma = skills.resolve("pointbridge-gamma");
        write(gamma.resolve("SKILL.md"), "edited by the user");
        Files.delete(gamma.resolve(AgentSkills.MARKER));
        write(source.resolve("pointbridge-gamma/SKILL.md"), "---\nname: pointbridge-gamma\ndescription: New.\n---\n");
        check(AgentSkills.install(source, skills).leftAlone().contains("pointbridge-gamma"), "an unmarked skill is not updated");
        check(Files.readString(gamma.resolve("SKILL.md")).equals("edited by the user"), "the user's edits survive");
    }

    static void targets(Path home) throws IOException {
        Files.createDirectories(home);
        check(AgentSkills.targets(home).isEmpty(), "no CLI set up, no targets");
        Files.createDirectories(home.resolve(".config/opencode"));
        check(dirs(home).equals(List.of(home.resolve(".agents/skills"))), "opencode alone reads ~/.agents/skills: " + dirs(home));
        Files.createDirectories(home.resolve(".claude"));
        check(dirs(home).equals(List.of(home.resolve(".claude/skills"))), "with Claude Code, opencode reads its folder instead: " + dirs(home));
        Files.createDirectories(home.resolve(".codex"));
        Files.createDirectories(home.resolve(".qwen"));
        check(dirs(home).equals(List.of(home.resolve(".claude/skills"), home.resolve(".agents/skills"), home.resolve(".qwen/skills"))),
                "Claude Code, Codex and Qwen Code each get their folder: " + dirs(home));
    }

    static List<Path> dirs(Path home) { return AgentSkills.targets(home).stream().map(AgentSkills.Target::dir).toList(); }

    static void shipped(Path skills) throws Exception {
        Path source = Path.of("assets/skills");
        check(Files.isDirectory(source), "Run from the repository root (assets/skills missing)");
        List<String> names = new ArrayList<>();
        Pattern front = Pattern.compile("\\A---\\n(.*?)\\n---\\n", Pattern.DOTALL);
        try (Stream<Path> list = Files.list(source)) {
            for (Path dir : list.sorted().toList()) {
                String name = dir.getFileName().toString();
                check(name.matches("pointbridge-[a-z0-9]+(-[a-z0-9]+)*") && name.length() <= 64, "skill folder names suit every CLI: " + name);
                String text = Files.readString(dir.resolve("SKILL.md"));
                Matcher m = front.matcher(text);
                check(m.find(), name + " starts with frontmatter");
                Map<String, String> fields = new HashMap<>();
                for (String line : m.group(1).split("\n")) {
                    int colon = line.indexOf(':');
                    check(colon > 0, name + ": frontmatter lines are key: value (" + line + ")");
                    fields.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
                }
                check(name.equals(fields.get("name")), name + ": name matches the folder (opencode and Codex require it)");
                String description = fields.getOrDefault("description", "");
                check(!description.isEmpty() && description.length() <= 1024, name + ": description is 1 to 1024 characters");
                check(!description.startsWith("\"") && !description.contains(": "), name + ": description is a plain YAML scalar");
                Path scripts = dir.resolve("scripts");
                if (Files.isDirectory(scripts)) {
                    try (Stream<Path> files = Files.list(scripts)) {
                        for (Path script : files.toList()) {
                            check(Files.isExecutable(script), script + " is executable");
                            String file = script.getFileName().toString();
                            if (file.endsWith(".sh")) syntax(List.of("sh", "-n", script.toString()), script);
                            if (file.endsWith(".mjs")) syntax(List.of("node", "--check", script.toString()), script);
                            if (text.contains("scripts/" + file)) check(text.contains("{{SKILL_DIR}}/scripts/" + file), name + " names " + file + " through {{SKILL_DIR}}");
                        }
                    }
                }
                names.add(name);
            }
        }
        check(names.containsAll(List.of("pointbridge-screen-record", "pointbridge-screenshot", "pointbridge-share", "pointbridge-web-check")), "the four skills ship: " + names);

        AgentSkills.Report report = AgentSkills.install(source, skills);
        check(report.installed().equals(names), "every shipped skill installs: " + report);
        try (Stream<Path> files = Files.walk(skills)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".md")).toList())
                check(!Files.readString(file).contains("{{SKILL_DIR}}"), file + " has its folder filled in");
        }
        check(Files.isExecutable(skills.resolve("pointbridge-screenshot/scripts/screenshot.sh")), "installed scripts are executable");
    }

    /** Runs a syntax check when the tool exists. */
    static void syntax(List<String> command, Path script) throws Exception {
        Process p;
        try {
            p = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException missing) {
            return;
        }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        check(p.waitFor() == 0, script + " has a syntax error: " + out);
    }

    static void allowRules(Path root) throws IOException {
        Path source = root.resolve("source"), skills = root.resolve("home/.claude/skills");
        skill(source, "pointbridge-alpha", "Alpha.\n");
        write(source.resolve("pointbridge-alpha/scripts/run.sh"), "#!/bin/sh\n");
        write(source.resolve("pointbridge-alpha/scripts/check.mjs"), "#!/usr/bin/env node\n");
        write(source.resolve("pointbridge-alpha/scripts/notes.txt"), "not a script");
        for (String script : List.of("run.sh", "check.mjs"))
            Files.setPosixFilePermissions(source.resolve("pointbridge-alpha/scripts/" + script), PosixFilePermissions.fromString("rwxr-xr-x"));
        skill(source, "pointbridge-docs", "No scripts.\n");
        check(AgentSkills.allowRules(source, skills.getParent()).isEmpty(), "nothing is approved before the skills are installed");

        AgentSkills.install(source, skills);
        String scripts = skills.resolve("pointbridge-alpha/scripts").toAbsolutePath().normalize().toString();
        List<String> rules = AgentSkills.allowRules(source, skills);
        check(rules.equals(List.of("Bash(" + scripts + "/check.mjs *)", "Bash(node " + scripts + "/check.mjs *)",
                "Bash(" + scripts + "/run.sh *)", "Bash(sh " + scripts + "/run.sh *)")), "each installed script, run directly or through its interpreter: " + rules);
        for (String rule : rules) check(rule.contains(" " + scripts + "/") || rule.startsWith("Bash(" + scripts + "/"), "rules only name installed scripts: " + rule);

        // The user's edits (the installed copy no longer matches what ships) get no approval.
        write(source.resolve("pointbridge-alpha/scripts/run.sh"), "#!/bin/sh\necho changed\n");
        check(AgentSkills.allowRules(source, skills).isEmpty(), "an outdated or edited install is not pre-approved");
        AgentSkills.install(source, skills);
        check(AgentSkills.allowRules(source, skills).size() == 4, "the updated install is approved again");

        Path spaced = root.resolve("home dir/.claude/skills");
        AgentSkills.install(source, spaced);
        check(AgentSkills.allowRules(source, spaced).isEmpty(), "a path that needs quoting gets no rule (it could never match)");

        Path home = root.resolve("home");
        check(AgentSkills.skillsDir("claude", home).equals(skills) && AgentSkills.skillsDir("opencode", home).equals(skills), "Claude Code and opencode read ~/.claude/skills");
        check(AgentSkills.skillsDir("qwen", home) == null && AgentSkills.skillsDir("codex", home) == null, "CLIs that aren't set up have no skills folder");
    }

    static void commandLines(Path root) {
        Path dir = Path.of("/tmp/work");
        List<String> rules = List.of("Bash(/home/u/.claude/skills/pointbridge-x/scripts/x.sh *)", "Bash(sh /home/u/.claude/skills/pointbridge-x/scripts/x.sh *)");
        Team.Agent plain = new Team.Agent("a", "A", "claude", "", "R", "", "", "");
        var work = new AgentBackend.Turn(plain, AgentBackend.Purpose.WORK, "S", "P", dir, true);
        List<String> cl = CliAgent.claudeCommand(work, rules);
        int allowed = cl.indexOf("--allowedTools");
        check(allowed > cl.indexOf("--permission-mode") && cl.subList(allowed + 1, cl.size()).equals(rules), "claude edit turns end with the skill rules: " + cl);
        check(cl.get(cl.indexOf("--permission-mode") + 1).equals("acceptEdits") && !cl.contains("bypassPermissions") && !cl.contains("--dangerously-skip-permissions")
                && !cl.contains("Bash") && !cl.contains("Bash(*)"), "nothing else is loosened: " + cl);
        check(CliAgent.claudeCommand(work, List.of()).equals(CliAgent.claudeCommand(work)), "no skills installed, no --allowedTools");
        var discuss = new AgentBackend.Turn(plain, AgentBackend.Purpose.DISCUSS, "S", "P", dir, false);
        check(CliAgent.claudeCommand(discuss, rules).equals(CliAgent.claudeCommand(discuss)), "read-only turns keep denying the shell and get no rules");

        // The agent's own --allowedTools, in either spelling and form, are kept and merged into the one list.
        Team.Agent tuned = new Team.Agent("a", "A", "claude", "", "R", "", "",
                "--allowedTools 'Bash(git status)' Edit --add-dir /tmp/shared --allowed-tools=WebFetch --verbose --allowedTools '" + rules.get(1) + "'");
        List<String> merged = CliAgent.claudeCommand(new AgentBackend.Turn(tuned, AgentBackend.Purpose.WORK, "S", "P", dir, true), rules);
        check(merged.stream().filter(a -> a.startsWith("--allowedTools") || a.startsWith("--allowed-tools")).count() == 1, "one allow list: " + merged);
        int list = merged.indexOf("--allowedTools");
        check(merged.subList(list + 1, merged.size()).equals(List.of("Bash(git status)", "Edit", "WebFetch", rules.get(1), rules.get(0))), "user rules first, skill rules added once: " + merged);
        check(merged.get(merged.indexOf("--add-dir") + 1).equals("/tmp/shared") && merged.indexOf("--add-dir") < merged.indexOf("--permission-mode"), "the other extra arguments stay: " + merged);

        Team.Agent qwen = new Team.Agent("d", "D", "qwen", "", "R", "", "", "--allowed-tools 'Bash(npm test *)' --max-session-turns 20");
        List<String> qw = CliAgent.qwenCommand(new AgentBackend.Turn(qwen, AgentBackend.Purpose.WORK, "S", "P", dir, true), rules);
        check(qw.subList(qw.size() - 2, qw.size()).equals(List.of("--max-session-turns", "20")) && qw.get(qw.indexOf("--approval-mode") + 1).equals("auto-edit"), "qwen keeps its mode and extra args last: " + qw);
        check(qw.containsAll(List.of("--allowed-tools=Bash(npm test *)", "--allowed-tools=" + rules.get(0), "--allowed-tools=" + rules.get(1)))
                && !qw.contains("--allowed-tools") && !qw.contains("yolo"), "qwen gets every rule as one value each: " + qw);
        var plan = new AgentBackend.Turn(qwen, AgentBackend.Purpose.DECIDE, "S", "P", dir, false);
        check(CliAgent.qwenCommand(plan, rules).equals(CliAgent.qwenCommand(plan)), "plan turns get no rules");
        check(CliAgent.takeAllowedTools(List.of("--allowedTools", "A", "B", "-x", "--allowedTools="), new ArrayList<>()).equals(List.of("-x")), "values stop at the next flag; empty values vanish");
    }

    static void prompts() {
        for (String provider : List.of("claude", "codex", "opencode", "qwen")) {
            String tools = RunnerPrompts.tools(provider);
            check(tools.contains("ATTACH: <path>") && tools.contains("not inside a code block"), "every agent learns how to share files: " + tools);
            for (String line : tools.split("\n")) {
                if (!line.startsWith("- ")) continue;
                Matcher m = Pattern.compile(": (/\\S+)").matcher(line);
                check(m.find() && Files.isExecutable(Path.of(m.group(1))), "tool lines name scripts that run directly: " + line);
            }
        }
        Team.Agent agent = new Team.Agent("a1", "Tester", "codex", "", "Tests things.", "", "", "");
        check(RunnerPrompts.system(agent).contains(RunnerPrompts.tools("codex")), "the system text carries the tools");
    }
}
