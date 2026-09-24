import java.io.*;
import java.nio.file.*;
import java.util.*;

final class Team {
    /**
     * An agent. {@code model} and {@code effort} are blank for the CLI's defaults; {@code args} is extra command-line
     * arguments for this agent's CLI, written shell-style (see {@link CliAgent#splitArgs}). {@code routes}: as the main
     * bubble's lead, it hands each request to whoever fits instead of planning it (see TeamRunner).
     */
    record Agent(String id, String name, String provider, String model, String role, String parent, String effort, String args, boolean routes, boolean nativeMode, String dir) {
        Agent {
            effort = effort == null ? "" : effort;
            args = args == null ? "" : args;
            dir = dir == null ? "" : dir;
        }

        Agent(String id, String name, String provider, String model, String role, String parent, String effort, String args, boolean routes, boolean nativeMode) { this(id, name, provider, model, role, parent, effort, args, routes, nativeMode, ""); }

        Agent(String id, String name, String provider, String model, String role, String parent, String effort, String args, boolean routes) { this(id, name, provider, model, role, parent, effort, args, routes, false); }

        Agent(String id, String name, String provider, String model, String role, String parent, String effort, String args) { this(id, name, provider, model, role, parent, effort, args, false, false); }

        Agent(String id, String name, String provider, String model, String role, String parent) { this(id, name, provider, model, role, parent, "", "", false, false); }

        Agent withParent(String newParent) { return new Agent(id, name, provider, model, role, newParent, effort, args, routes, nativeMode, dir); }

        Agent withRoutes(boolean on) { return new Agent(id, name, provider, model, role, parent, effort, args, on, nativeMode, dir); }

        /** Native Claude mode: this agent's chat is a plain Claude Code session (its own memory, skills, slash commands). */
        Agent withNative(boolean on) { return new Agent(id, name, provider, model, role, parent, effort, args, routes, on, dir); }

        /** The folder this agent works in ("" for the project's own folder; Claude mode binds a session to any folder). */
        Agent withDir(String folder) { return new Agent(id, name, provider, model, role, parent, effort, args, routes, nativeMode, folder); }

        /** Where this agent's turns run: its own folder when it has one, else {@code project}. */
        java.nio.file.Path workDir(java.nio.file.Path project) {
            return dir.isBlank() ? project : java.nio.file.Path.of(dir);
        }

        /** Native mode only means anything for Claude Code; other CLIs ignore the flag. */
        boolean nativeClaude() { return nativeMode && "claude".equals(provider); }

        @Override public String toString() { return name; }
    }
    static List<Agent> defaults() {
        return new ArrayList<>(List.of(
            new Agent("lead", "Project lead", "codex", "", "Plan and coordinate the project.", ""),
            new Agent("ui", "UI team", "claude", "", "Implement the interface.", "lead"),
            new Agent("core", "Core team", "codex", "", "Implement and verify the internals.", "lead")));
    }
    static void validate(List<Agent> agents) {
        if (agents.isEmpty() || agents.size() > 30) throw new IllegalArgumentException("Use 1–30 agents.");
        Map<String, Agent> map = new HashMap<>();
        for (Agent a : agents) {
            if (!a.id().matches("[a-zA-Z0-9-]+") || a.name().isBlank() || !Providers.known(a.provider())) throw new IllegalArgumentException("Invalid agent.");
            if (!a.effort().matches("[a-z]*")) throw new IllegalArgumentException("Invalid effort for " + a.name() + ".");
            try {
                CliAgent.splitArgs(a.args());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Extra arguments for " + a.name() + ": " + e.getMessage());
            }
            if (map.put(a.id(), a) != null) throw new IllegalArgumentException("Duplicate ID.");
        }
        if (agents.stream().filter(a -> a.parent().isEmpty()).count() != 1) throw new IllegalArgumentException("Choose exactly one head of management.");
        for (Agent a : agents) {
            Set<String> seen = new HashSet<>();
            while (a != null) {
                if (!seen.add(a.id())) throw new IllegalArgumentException("Reporting lines cannot contain cycles.");
                if (a.parent().isEmpty()) break;
                a = map.get(a.parent());
                if (a == null) throw new IllegalArgumentException("Missing manager.");
            }
        }
    }
    static List<Agent> assignManager(List<Agent> agents, String manager, Set<String> reports) {
        validate(agents);
        Set<String> ids=new HashSet<>();agents.forEach(a->ids.add(a.id()));
        if(!ids.contains(manager)||!ids.containsAll(reports)||reports.contains(manager))throw new IllegalArgumentException("Invalid manager selection.");
        boolean all=reports.size()==agents.size()-1;
        List<Agent> result=new ArrayList<>();
        for(Agent a:agents)result.add(a.withParent(all&&a.id().equals(manager)?"":reports.contains(a.id())?manager:a.parent()));
        validate(result);return result;
    }
    static void save(Path path, List<Agent> agents) throws IOException {
        validate(agents); Properties p = new Properties(); p.setProperty("count", "" + agents.size());
        for (int i=0; i<agents.size(); i++) {
            Agent a=agents.get(i); String[] v={a.id(),a.name(),a.provider(),a.model(),a.role(),a.parent(),a.effort(),a.args(),Boolean.toString(a.routes()),Boolean.toString(a.nativeMode()),a.dir()};
            for(int j=0;j<v.length;j++) p.setProperty(i+"."+j,v[j]);
        }
        Files.createDirectories(path.getParent());
        Path temp=Files.createTempFile(path.getParent(),"team-",".tmp");
        try {
            try(Writer w=Files.newBufferedWriter(temp)){p.store(w,"Pointbridge team");}
            try {Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException e){Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING);}
        } finally {Files.deleteIfExists(temp);}
    }
    static List<Agent> load(Path path) throws IOException {
        if(!Files.exists(path))return defaults();
        Properties p=new Properties();try(Reader r=Files.newBufferedReader(path)){p.load(r);}
        int count=Integer.parseInt(p.getProperty("count"));
        if(count<1||count>30)throw new IOException("Invalid team size.");
        List<Agent> result=new ArrayList<>();
        // Effort (6), extra arguments (7), routing (8), native mode (9) and the working folder (10) were added later; older files simply lack them.
        for(int i=0;i<count;i++)result.add(new Agent(p.getProperty(i+".0",""),p.getProperty(i+".1",""),p.getProperty(i+".2",""),p.getProperty(i+".3",""),p.getProperty(i+".4",""),p.getProperty(i+".5",""),p.getProperty(i+".6",""),p.getProperty(i+".7",""),Boolean.parseBoolean(p.getProperty(i+".8","false")),Boolean.parseBoolean(p.getProperty(i+".9","false")),p.getProperty(i+".10","")));
        validate(result);return result;
    }
}
