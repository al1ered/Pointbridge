import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;

/** Plain native placeholder. Team and execution logic live outside this class. */
final class Workspace extends JFrame {
    private final Path storage=Path.of(".pointbridge").toAbsolutePath();
    private List<Team.Agent> agents;
    private final TeamCanvas canvas;
    private final JTextField name=new JTextField(),model=new JTextField(),repo=new JTextField(Path.of("").toAbsolutePath().toString());
    private final JTextArea role=new JTextArea(4,25),request=new JTextArea(4,50),activity=new JTextArea();
    private final JComboBox<String> provider=new JComboBox<>(new String[]{"codex","claude"});
    private final JComboBox<Team.Agent> parent=new JComboBox<>();
    private final JLabel state=new JLabel("Ready — native Java placeholder");
    private final JButton run=new JButton("Run project"),stop=new JButton("Stop"),apply=new JButton("Apply agent"),addAgent=new JButton("Add report"),remove=new JButton("Remove agent"),save=new JButton("Save team");
    private final Map<String,String> statuses=new HashMap<>();
    private String selected;
    private AgentRunner runner;
    private boolean busy;
    Workspace(){
        super("Pointbridge — Java workspace");
        try{agents=Team.load(storage.resolve("team.properties"));}catch(Exception e){agents=Team.defaults();SwingUtilities.invokeLater(()->error("Could not load saved team: "+e.getMessage()));}
        selected=agents.getFirst().id();
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);setSize(1180,800);setMinimumSize(new Dimension(820,580));setLocationByPlatform(true);
        if(Files.exists(Path.of("logo.png")))setIconImage(new ImageIcon("logo.png").getImage());
        JPanel top=new JPanel(new BorderLayout(8,8));top.setBorder(BorderFactory.createCompoundBorder(Theme.bottomDivider(),BorderFactory.createEmptyBorder(10,10,10,10)));top.add(new JLabel("Pointbridge | Placeholder UI — Figma design to follow"));top.add(save,BorderLayout.EAST);add(top,BorderLayout.NORTH);
        canvas=new TeamCanvas(storage.resolve("canvas.properties"),statuses,id->{selected=id;loadEditor();},this::addAt,this::assignManager);
        JPanel teamPanel=new JPanel(new BorderLayout());teamPanel.setBorder(BorderFactory.createTitledBorder("Team canvas — right-click to add · Shift-click / drag to select"));
        teamPanel.add(new JScrollPane(canvas));JPanel buttons=new JPanel();buttons.add(addAgent);buttons.add(remove);teamPanel.add(buttons,BorderLayout.SOUTH);
        JPanel editor=new JPanel();editor.setLayout(new BoxLayout(editor,BoxLayout.Y_AXIS));editor.setBorder(BorderFactory.createTitledBorder("Selected agent"));
        field(editor,"Name",name);field(editor,"CLI provider",provider);field(editor,"Model ID (blank = CLI default)",model);field(editor,"Reports to",parent);role.setLineWrap(true);field(editor,"Role",new JScrollPane(role));editor.add(apply);
        JSplitPane teamSplit=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,teamPanel,editor);teamSplit.setResizeWeight(.55);
        activity.setEditable(false);activity.setFont(new Font(Font.MONOSPACED,Font.PLAIN,12));JScrollPane logs=new JScrollPane(activity);logs.setBorder(BorderFactory.createTitledBorder("Live CLI output / results"));JSplitPane center=new JSplitPane(JSplitPane.VERTICAL_SPLIT,teamSplit,logs);center.setResizeWeight(.55);add(center);
        JPanel bottom=new JPanel(new BorderLayout(6,6));bottom.setBorder(BorderFactory.createEmptyBorder(8,10,10,10));JPanel folder=new JPanel(new BorderLayout(6,6));folder.add(new JLabel("Git project"),BorderLayout.WEST);folder.add(repo);JButton browse=new JButton("Browse…");folder.add(browse,BorderLayout.EAST);bottom.add(folder,BorderLayout.NORTH);
        request.setLineWrap(true);request.setWrapStyleWord(true);JScrollPane prompt=new JScrollPane(request);prompt.setBorder(BorderFactory.createTitledBorder("Request — runs from latest commit in a separate worktree"));bottom.add(prompt);JPanel controls=new JPanel(new BorderLayout());controls.add(state);JPanel actions=new JPanel();actions.add(stop);actions.add(run);controls.add(actions,BorderLayout.EAST);bottom.add(controls,BorderLayout.SOUTH);add(bottom,BorderLayout.SOUTH);stop.setEnabled(false);
        browse.addActionListener(e->{JFileChooser c=new JFileChooser(repo.getText());c.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);if(c.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)repo.setText(c.getSelectedFile().getAbsolutePath());});
        apply.addActionListener(e->applyEditor());
        save.addActionListener(e->{if(applyEditor())try{Team.save(storage.resolve("team.properties"),agents);canvas.save();state.setText("Team and canvas saved");}catch(Exception ex){error(ex.getMessage());}});
        addAgent.addActionListener(e->{if(!applyEditor())return;if(agents.size()>=30){error("Maximum 30 agents.");return;}var a=new Team.Agent(UUID.randomUUID().toString(),"New agent","codex","","Describe the role.",selected);agents.add(a);selected=a.id();refresh();});
        remove.addActionListener(e->{if(agents.size()==1||agents.stream().anyMatch(a->a.parent().equals(selected))){error("Reassign direct reports first.");return;}agents.removeIf(a->a.id().equals(selected));selected=agents.getFirst().id();refresh();});
        run.addActionListener(e->start());stop.addActionListener(e->{if(runner!=null){runner.stop();state.setText("Stopping…");stop.setEnabled(false);}});
        addWindowListener(new WindowAdapter(){@Override public void windowClosing(WindowEvent e){if(busy){if(JOptionPane.showConfirmDialog(Workspace.this,"Stop the agents and close?","Close",JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;runner.stop();}dispose();}});refresh();try{canvas.load();}catch(Exception e){state.setText(e.getMessage());}
    }
    private static void field(JPanel p,String label,JComponent input){p.add(new JLabel(label));input.setMaximumSize(new Dimension(Integer.MAX_VALUE,input instanceof JScrollPane?110:32));p.add(input);p.add(Box.createVerticalStrut(8));}
    private void error(String message){JOptionPane.showMessageDialog(this,message,"Pointbridge",JOptionPane.ERROR_MESSAGE);}
    private void loadEditor(){Team.Agent a=agents.stream().filter(x->x.id().equals(selected)).findFirst().orElseThrow();name.setText(a.name());model.setText(a.model());role.setText(a.role());provider.setSelectedItem(a.provider());parent.removeAllItems();parent.addItem(new Team.Agent("","Head of management","codex","","",""));for(Team.Agent c:agents)if(!c.id().equals(selected))parent.addItem(c);for(int i=0;i<parent.getItemCount();i++)if(parent.getItemAt(i).id().equals(a.parent()))parent.setSelectedIndex(i);}
    private boolean applyEditor(){if(busy)return false;List<Team.Agent> next=new ArrayList<>(agents);Team.Agent manager=(Team.Agent)parent.getSelectedItem();for(int i=0;i<next.size();i++)if(next.get(i).id().equals(selected))next.set(i,new Team.Agent(selected,name.getText().trim(),(String)provider.getSelectedItem(),model.getText(),role.getText(),manager==null?"":manager.id()));try{Team.validate(next);agents=next;refresh();return true;}catch(Exception e){error(e.getMessage());return false;}}
    private void refresh(){canvas.update(agents);loadEditor();}
    private void addAt(Point point){
        if(!applyEditor())return;
        if(agents.size()>=30){error("Maximum 30 agents.");return;}
        var a=new Team.Agent(UUID.randomUUID().toString(),"New agent","codex","","Describe the role.",selected);
        agents.add(a);selected=a.id();refresh();canvas.place(a.id(),point);
    }
    private void assignManager(String manager,Set<String> reports){
        if(!applyEditor())return;
        try{agents=Team.assignManager(agents,manager,reports);selected=manager;refresh();}
        catch(IllegalArgumentException e){error(e.getMessage()+" Select all agents to change the head of management.");}
    }
    private void setBusy(boolean v){busy=v;canvas.setLocked(v);for(JComponent c:List.of(run,apply,addAgent,remove,save,name,model,role,provider,parent,repo,request))c.setEnabled(!v);stop.setEnabled(v);}
    private void append(String text){SwingUtilities.invokeLater(()->{activity.append(text);if(activity.getDocument().getLength()>150000)try{activity.getDocument().remove(0,50000);}catch(Exception ignored){}activity.setCaretPosition(activity.getDocument().getLength());});}
    private void start(){
        if(!applyEditor())return;if(request.getText().isBlank()){error("Enter a project request.");return;}List<Team.Agent> snapshot=List.copyOf(agents);String prompt=request.getText();Path folder;
        try{folder=Path.of(repo.getText());}catch(Exception e){error(e.getMessage());return;}statuses.clear();activity.setText("");setBusy(true);state.setText("Running team…");
        runner=new AgentRunner(this::append,(id,s)->SwingUtilities.invokeLater(()->{statuses.put(id,s);canvas.repaint();}));
        new SwingWorker<Path,Void>(){protected Path doInBackground()throws Exception{return runner.run(snapshot,prompt,folder,storage);}protected void done(){setBusy(false);try{Path result=get();state.setText("Complete");append("\nResult: "+result+"\n");}catch(Exception e){Throwable c=e.getCause()==null?e:e.getCause();state.setText("Run ended: "+c.getMessage());append("\n"+c.getMessage()+"\n");}}}.execute();
    }
}
