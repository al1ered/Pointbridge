import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

final class AgentRunner {
    private volatile Process process;
    private volatile boolean cancelled;
    private final Consumer<String> log;
    private final BiConsumer<String,String> status;
    private BufferedWriter journal;
    AgentRunner(Consumer<String> log,BiConsumer<String,String> status){this.log=log;this.status=status;}
    private void emit(String text)throws IOException{log.accept(text);if(journal!=null){journal.write(text);journal.flush();}}
    void stop(){cancelled=true;terminate(process);}
    private static void terminate(Process p){
        if(p==null)return;
        var children=p.descendants().toList();children.forEach(ProcessHandle::destroy);p.destroy();
        Thread.ofPlatform().name("pointbridge-process-cleanup").start(()->{try{Thread.sleep(1500);}catch(InterruptedException e){Thread.currentThread().interrupt();}children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);if(p.isAlive())p.destroyForcibly();});
    }
    private String execute(List<String> command,Path cwd,String input,int seconds)throws Exception{
        if(cancelled)throw new IOException("Run stopped.");
        Process p=new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true).start();process=p;
        if(cancelled)terminate(p);
        var timer=Executors.newSingleThreadScheduledExecutor();
        var expired=new java.util.concurrent.atomic.AtomicBoolean();
        timer.schedule(()->{expired.set(true);terminate(p);},seconds,TimeUnit.SECONDS);
        StringBuilder output=new StringBuilder();
        try{
            try(Writer w=new OutputStreamWriter(p.getOutputStream(),StandardCharsets.UTF_8)){if(input!=null)w.write(input);}
            try(Reader r=new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8)){
                char[] buffer=new char[2048];int n;
                while((n=r.read(buffer))!=-1){String text=new String(buffer,0,n);emit(text);output.append(text);if(output.length()>2_000_000)throw new IOException("Output exceeded 2 MB.");}
            }
            int code=p.waitFor();
            if(cancelled)throw new IOException("Run stopped.");
            if(expired.get())throw new IOException("Agent timed out.");
            if(code!=0)throw new IOException(command.getFirst()+" exited with code "+code+". See activity log.");
            return output.toString();
        }finally{timer.shutdownNow();if(p.isAlive())terminate(p);process=null;}
    }
    static Map<String,String> parsePlan(String text,List<Team.Agent> children){
        Map<String,String> tasks=new LinkedHashMap<>();String current=null;StringBuilder body=new StringBuilder();
        for(String line:text.split("\\R")){
            if(line.startsWith("TASK ")){if(current!=null)throw new IllegalArgumentException("Nested assignment.");current=line.substring(5).trim();body.setLength(0);}
            else if(line.equals("END TASK")){if(current==null||body.toString().isBlank()||tasks.put(current,body.toString().trim())!=null)throw new IllegalArgumentException("Invalid or duplicate assignment.");current=null;}
            else if(current!=null)body.append(line).append('\n');
        }
        Set<String> expected=new HashSet<>();children.forEach(c->expected.add(c.id()));
        if(current!=null||!tasks.keySet().equals(expected))throw new IllegalArgumentException("Manager must assign exactly one task to each direct report.");
        return tasks;
    }
    Path run(List<Team.Agent> agents,String request,Path repository,Path storage)throws Exception{
        Team.validate(agents);if(request.isBlank())throw new IllegalArgumentException("Enter a project request.");
        Path repo=repository.toRealPath();String id=UUID.randomUUID().toString();
        Path runDir=storage.resolve("native-runs").resolve(id).toAbsolutePath();Files.createDirectories(runDir);
        try(BufferedWriter writer=Files.newBufferedWriter(runDir.resolve("activity.log"))){
            journal=writer;
            execute(List.of("git","rev-parse","--verify","HEAD"),repo,null,30);
            Path worktree=runDir.resolve("worktree");
            execute(List.of("git","worktree","add","-b","pointbridge/"+id,worktree.toString(),"HEAD"),repo,null,30);
            emit("\nWorktree: "+worktree+"\n");Files.writeString(runDir.resolve("request.txt"),request);Team.save(runDir.resolve("team.properties"),agents);
            visit(agents.stream().filter(a->a.parent().isEmpty()).findFirst().orElseThrow(),agents,request,request,worktree,runDir);
            execute(List.of("git","status","--short"),worktree,null,30);
            emit("\nComplete. Review the worktree before integrating changes.\n");return worktree;
        }finally{journal=null;}
    }
    private void visit(Team.Agent a,List<Team.Agent> agents,String request,String task,Path cwd,Path runDir)throws Exception{
        List<Team.Agent> children=agents.stream().filter(c->c.parent().equals(a.id())).toList();status.accept(a.id(),"Working");
        try{
            String instruction=children.isEmpty()?"Implement and verify the assignment. Do not launch agents or commit. Work only in this worktree.":"Do not edit files or launch agents. Assign exactly one task to EACH direct report using this format:\nTASK report-id\nSelf-contained assignment\nEND TASK\nDirect reports:\n"+children.stream().map(c->c.id()+": "+c.role()).reduce("",(x,y)->x+y+"\n");
            String prompt="Role: "+a.role()+"\n"+instruction+"\nProject request:\n"+request+"\nAssignment:\n"+task;
            Path answer=runDir.resolve(a.id()+"-answer.txt");List<String> cmd=new ArrayList<>();cmd.add(a.provider());
            if(a.provider().equals("codex"))Collections.addAll(cmd,"exec","--color","never","--sandbox",children.isEmpty()?"workspace-write":"read-only","--output-last-message",answer.toString());
            else{Collections.addAll(cmd,"-p","--output-format","text","--permission-mode","acceptEdits");if(!children.isEmpty())Collections.addAll(cmd,"--tools","");}
            if(!a.model().isBlank())Collections.addAll(cmd,"--model",a.model().trim());
            emit("\n── "+a.name()+" · "+a.provider()+" ──\n");String output=execute(cmd,cwd,prompt,1200);
            if(a.provider().equals("codex"))output=Files.readString(answer);else Files.writeString(answer,output);
            if(!children.isEmpty()){Map<String,String> tasks=parsePlan(output,children);status.accept(a.id(),"Delegated");for(Team.Agent child:children)visit(child,agents,request,tasks.get(child.id()),cwd,runDir);}
            status.accept(a.id(),"Done");
        }catch(Exception e){status.accept(a.id(),cancelled?"Stopped":"Failed");throw e;}
    }
}
