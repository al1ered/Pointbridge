import java.nio.file.*;
import java.util.*;

public class NativeTests {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static void rejects(Runnable r){try{r.run();}catch(IllegalArgumentException e){return;}throw new AssertionError("Expected rejection");}
    public static void main(String[] args)throws Exception{
        var team=Team.defaults();Team.validate(team);
        rejects(()->Team.validate(List.of(team.get(1))));
        rejects(()->Team.validate(List.of(team.get(0),team.get(0))));
        rejects(()->Team.validate(List.of(team.get(0),new Team.Agent("x","X","codex","","","y"),new Team.Agent("y","Y","codex","","","x"))));
        var children=team.subList(1,3);
        check(AgentRunner.parsePlan("TASK ui\nBuild UI\nEND TASK\nTASK core\nBuild core\nEND TASK",children).size()==2);
        rejects(()->AgentRunner.parsePlan("TASK ui\nBuild UI\nEND TASK",children));
        rejects(()->AgentRunner.parsePlan("TASK ui\nOne\nEND TASK\nTASK ui\nTwo\nEND TASK",children));
        Path dir=Files.createTempDirectory("pointbridge-test-");Path file=dir.resolve("team.properties");
        try{Team.save(file,team);check(Team.load(file).equals(team));
            // Effort and extra arguments round-trip; files written before they existed load with both blank.
            var tuned=new ArrayList<>(team);tuned.set(1,new Team.Agent("ui","UI team","opencode","opencode/big-pickle","Implement the interface.","lead","high","--auto --title 'UI work'"));
            tuned.add(new Team.Agent("qa","QA","qwen","qwen3.6-plus","Test.","lead","","--max-session-turns 20"));
            tuned.set(0,tuned.get(0).withRoutes(true));
            Team.save(file,tuned);check(Team.load(file).equals(tuned)&&Team.load(file).get(0).routes()&&!Team.load(file).get(1).routes());
            Files.writeString(file,"count=2\n0.0=lead\n0.1=Lead\n0.2=codex\n0.3=\n0.4=Plan.\n0.5=\n1.0=ui\n1.1=UI\n1.2=claude\n1.3=opus\n1.4=Build.\n1.5=lead\n");
            var old=Team.load(file);check(old.size()==2&&old.get(1).model().equals("opus")&&old.get(1).effort().isEmpty()&&old.get(1).args().isEmpty()&&!old.get(0).routes());
        }finally{Files.deleteIfExists(file);Files.delete(dir);}
        rejects(()->Team.validate(List.of(new Team.Agent("x","X","gpt","","",""))));
        rejects(()->Team.validate(List.of(new Team.Agent("x","X","claude","","","","high","--name 'unclosed"))));
        rejects(()->Team.validate(List.of(new Team.Agent("x","X","claude","","","","HIGH!",""))));
        {String out="anthropic/claude-x\nopencode/big-pickle\nopencode/mimo-v2.5-free\nopencode/nemotron-3.5-lightning-free\n  opencode/nemotron-3-ultra-free  \nnvidia/nvidia/nemotron-3-nano\nnot a model\n";
         var ids=Providers.parseOpencodeModels(out);check(ids.equals(List.of("opencode/big-pickle","opencode/mimo-v2.5-free","opencode/nemotron-3.5-lightning-free","opencode/nemotron-3-ultra-free")));
         check(Providers.modelLabel("opencode/nemotron-3.5-lightning-free").equals("Nemotron 3.5 Lightning Free"));
         var before=Providers.byId("opencode").models();Providers.setOpencodeModels(ids);var merged=Providers.byId("opencode").models();
         check(merged.subList(0,3).equals(before)&&merged.get(1).value().equals("opencode/big-pickle")&&merged.size()==5&&merged.get(3).label().equals("Nemotron 3.5 Lightning Free")&&merged.get(4).value().equals("opencode/nemotron-3-ultra-free"));
         check(Providers.byId("claude").models().size()==5);
         Providers.setOpencodeModels(List.of());check(Providers.byId("opencode").models().equals(before));}
        for(var p:Providers.ALL){check(p.efforts().getFirst().value().isEmpty()&&p.models().getFirst().value().isEmpty()&&p.hasEffort("")&&Icons.provider(p.id(),"").equals("providers/"+p.icon()));Team.validate(List.of(new Team.Agent("x","X",p.id(),"","","")));}
        check(Providers.byId("claude").hasEffort("xhigh")&&Providers.byId("claude").hasEffort("ultracode")&&!Providers.byId("codex").hasEffort("ultracode")&&!Providers.byId("qwen").hasEffort("high")&&Providers.byId("opencode").hasEffort("max"));
        System.out.println("PASS: hierarchy validation, plan routing, duplicate/missing assignments, team persistence with effort and extra arguments (old files load), providers");
    }
}
