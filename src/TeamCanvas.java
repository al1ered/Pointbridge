import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.function.*;

/** Java2D canvas: coordinates are logical pixels, independent of monitor scale. */
final class TeamCanvas extends JPanel {
    private static final int W=190,H=88;
    private List<Team.Agent> agents=List.of();
    private final Map<String,Point> positions=new HashMap<>();
    private final LinkedHashSet<String> selection=new LinkedHashSet<>();
    private final List<Bubble> groups=new ArrayList<>();
    private final Map<String,String> statuses;
    private final Consumer<String> select;
    private final Consumer<Point> add;
    private final BiConsumer<String,Set<String>> manage;
    private final Path file;
    private Point anchor;
    private Rectangle marquee;
    private Map<String,Point> drag;
    private Set<String> initialSelection=Set.of();
    private boolean locked;
    private static final class Bubble {
        String name; final Set<String> members;
        Bubble(String name,Set<String> members){this.name=name;this.members=new LinkedHashSet<>(members);}
    }
    TeamCanvas(Path file,Map<String,String> statuses,Consumer<String> select,Consumer<Point> add,BiConsumer<String,Set<String>> manage){
        this.file=file;this.statuses=statuses;this.select=select;this.add=add;this.manage=manage;
        setBackground(new Color(0x111318));setPreferredSize(new Dimension(1500,1000));setFocusable(true);
        setToolTipText("Right-click: add / group / manage. Shift-click or drag empty space: select. Drag a bubble title to move the group.");
        MouseAdapter mouse=new MouseAdapter(){
            public void mousePressed(MouseEvent e){
                requestFocusInWindow();if(e.isPopupTrigger()){popup(e);return;}if(!SwingUtilities.isLeftMouseButton(e))return;
                anchor=e.getPoint();String hit=hit(anchor);
                if(hit!=null){if(e.isShiftDown()){if(!selection.remove(hit))selection.add(hit);}else if(!selection.contains(hit)){selection.clear();selection.add(hit);}select.accept(hit);}
                else {Bubble group=groupAt(anchor);if(group!=null&&anchor.y<bounds(group).y+30){selection.clear();selection.addAll(group.members);}else {initialSelection=e.isShiftDown()?Set.copyOf(selection):Set.of();selection.clear();selection.addAll(initialSelection);marquee=new Rectangle(anchor);}}
                if(marquee==null&&!locked){drag=new HashMap<>();for(String id:selection)drag.put(id,new Point(positions.get(id)));}repaint();
            }
            public void mouseDragged(MouseEvent e){if(anchor==null)return;if(marquee!=null){marquee=new Rectangle(Math.min(anchor.x,e.getX()),Math.min(anchor.y,e.getY()),Math.abs(anchor.x-e.getX()),Math.abs(anchor.y-e.getY()));selection.clear();selection.addAll(initialSelection);for(var a:agents)if(marquee.intersects(node(a.id())))selection.add(a.id());}
                else if(drag!=null){int dx=e.getX()-anchor.x,dy=e.getY()-anchor.y;for(Point p:drag.values()){dx=Math.max(dx,24-p.x);dy=Math.max(dy,54-p.y);}for(var entry:drag.entrySet())positions.put(entry.getKey(),new Point(entry.getValue().x+dx,entry.getValue().y+dy));}repaint();}
            public void mouseReleased(MouseEvent e){if(e.isPopupTrigger()){popup(e);return;}anchor=null;marquee=null;if(drag!=null){drag=null;resizeCanvas();}repaint();}
        };addMouseListener(mouse);addMouseMotionListener(mouse);
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("control A"),"all");getActionMap().put("all",new AbstractAction(){public void actionPerformed(ActionEvent e){selection.clear();agents.forEach(a->selection.add(a.id()));repaint();}});
    }
    void setLocked(boolean value){locked=value;}
    void update(List<Team.Agent> values){agents=List.copyOf(values);Set<String> ids=new HashSet<>();agents.forEach(a->ids.add(a.id()));positions.keySet().retainAll(ids);selection.retainAll(ids);for(Bubble b:groups)b.members.retainAll(ids);groups.removeIf(b->b.members.isEmpty());
        int i=0;for(var a:agents){positions.putIfAbsent(a.id(),new Point(50+(i%3)*240,70+(i/3)*170));i++;}resizeCanvas();repaint();}
    void place(String id,Point point){positions.put(id,new Point(Math.max(24,point.x),Math.max(54,point.y)));selection.clear();selection.add(id);resizeCanvas();repaint();}
    private void resizeCanvas(){int x=900,y=600;for(Point p:positions.values()){x=Math.max(x,p.x+W+100);y=Math.max(y,p.y+H+100);}setPreferredSize(new Dimension(x,y));revalidate();}
    private Rectangle node(String id){Point p=positions.get(id);return new Rectangle(p.x,p.y,W,H);}
    private String hit(Point p){for(int i=agents.size()-1;i>=0;i--)if(node(agents.get(i).id()).contains(p))return agents.get(i).id();return null;}
    private Rectangle bounds(Bubble b){Rectangle r=null;for(String id:b.members)if(positions.containsKey(id)){if(r==null)r=node(id);else r.add(node(id));}if(r==null)return new Rectangle();r.setBounds(r.x-18,r.y-42,r.width+36,r.height+60);return r;}
    private Bubble groupAt(Point p){for(int i=groups.size()-1;i>=0;i--)if(bounds(groups.get(i)).contains(p))return groups.get(i);return null;}
    private void item(JPopupMenu menu,String title,Runnable action,boolean enabled){JMenuItem item=new JMenuItem(title);item.setEnabled(enabled);item.addActionListener(e->action.run());menu.add(item);}
    private void popup(MouseEvent e){String target=hit(e.getPoint());if(target!=null){if(!selection.contains(target)){selection.clear();selection.add(target);}select.accept(target);}Bubble bubble=groupAt(e.getPoint());JPopupMenu menu=new JPopupMenu();
        item(menu,"Add agent here",()->add.accept(e.getPoint()),!locked);
        item(menu,"Group selected agents…",()->{String title=JOptionPane.showInputDialog(this,"Group name:","New team");if(title==null||title.isBlank())return;for(Bubble b:groups)b.members.removeAll(selection);groups.removeIf(b->b.members.isEmpty());groups.add(new Bubble(title.trim(),selection));repaint();},!locked&&selection.size()>1);
        if(target!=null){menu.addSeparator();Set<String> reports=new LinkedHashSet<>(selection);reports.remove(target);
            item(menu,"Make manager of selected agents",()->manage.accept(target,reports),!locked&&!reports.isEmpty());
            if(bubble!=null){Set<String> members=new LinkedHashSet<>(bubble.members);members.remove(target);item(menu,"Make manager of this group",()->manage.accept(target,members),!locked&&!members.isEmpty());}
            item(menu,"Make head of all agents",()->{Set<String> all=new HashSet<>();agents.forEach(a->all.add(a.id()));all.remove(target);manage.accept(target,all);},!locked);
        }
        if(bubble!=null){menu.addSeparator();item(menu,"Rename group…",()->{String title=JOptionPane.showInputDialog(this,"Group name:",bubble.name);if(title!=null&&!title.isBlank()){bubble.name=title.trim();repaint();}},!locked);item(menu,"Ungroup (keep agents)",()->{groups.remove(bubble);repaint();},!locked);}
        menu.show(this,e.getX(),e.getY());repaint();
    }
    @Override protected void paintComponent(Graphics original){super.paintComponent(original);Graphics2D g=(Graphics2D)original.create();try{
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        Rectangle clip=g.getClipBounds();g.setColor(new Color(0x262a32));for(int x=Math.max(0,clip.x/24*24);x<clip.x+clip.width;x+=24)for(int y=Math.max(0,clip.y/24*24);y<clip.y+clip.height;y+=24)g.fillOval(x,y,2,2);
        g.setFont(getFont().deriveFont(Font.BOLD,13f));
        for(Bubble b:groups){Rectangle r=bounds(b);g.setColor(new Color(85,105,160,28));g.fillRoundRect(r.x,r.y,r.width,r.height,36,36);g.setColor(new Color(0x4b5b7d));g.drawRoundRect(r.x,r.y,r.width,r.height,36,36);g.setColor(new Color(0xb8c7e4));g.drawString(shorten(b.name,36)+" · "+b.members.size(),r.x+18,r.y+24);}
        for(var a:agents)if(!a.parent().isEmpty()&&positions.containsKey(a.parent())){Rectangle p=node(a.parent()),c=node(a.id());double sx=p.getCenterX(),sy=p.getMaxY(),tx=c.getCenterX(),ty=c.y;g.setColor(new Color(0x758ba6));g.setStroke(new BasicStroke(1.5f));g.draw(new CubicCurve2D.Double(sx,sy,sx,sy+45,tx,ty-45,tx,ty));g.fill(new Polygon(new int[]{(int)tx-4,(int)tx+4,(int)tx},new int[]{(int)ty-7,(int)ty-7,(int)ty},3));}
        for(var a:agents){Rectangle r=node(a.id());boolean active=selection.contains(a.id());g.setColor(new Color(0x202630));g.fillRoundRect(r.x,r.y,W,H,24,24);g.setColor(active?new Color(0xabcbe8):new Color(0x48515e));g.setStroke(new BasicStroke(active?2f:1f));g.drawRoundRect(r.x,r.y,W,H,24,24);g.setColor(a.provider().equals("claude")?new Color(0xd99e7b):new Color(0xa4c3e4));g.fillOval(r.x+14,r.y+14,8,8);g.setFont(getFont().deriveFont(11f));g.drawString(a.provider()+" · "+statuses.getOrDefault(a.id(),"Idle"),r.x+30,r.y+22);g.setColor(new Color(0xf0f2f6));g.setFont(getFont().deriveFont(Font.BOLD,14f));g.drawString(shorten(a.name(),23),r.x+14,r.y+46);g.setFont(getFont().deriveFont(11f));g.setColor(new Color(0xa7b0bf));long count=agents.stream().filter(c->c.parent().equals(a.id())).count();g.drawString(a.parent().isEmpty()?"Head of management":count>0?"Manager · "+count+" reports":"Agent",r.x+14,r.y+69);}
        if(marquee!=null){g.setColor(new Color(140,190,240,35));g.fill(marquee);g.setColor(new Color(0xabcbe8));g.draw(marquee);}
    }finally{g.dispose();}}
    private static String shorten(String text,int max){return text.length()>max?text.substring(0,max-1)+"…":text;}
    void save()throws IOException{Properties p=new Properties();positions.forEach((id,point)->p.setProperty("pos."+id,point.x+","+point.y));p.setProperty("groups",""+groups.size());for(int i=0;i<groups.size();i++){p.setProperty("group."+i+".name",groups.get(i).name);p.setProperty("group."+i+".members",String.join(",",groups.get(i).members));}Files.createDirectories(file.getParent());Path temp=Files.createTempFile(file.getParent(),"canvas-",".tmp");try{try(Writer w=Files.newBufferedWriter(temp)){p.store(w,"Pointbridge node canvas");}try{Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}catch(AtomicMoveNotSupportedException e){Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);}}finally{Files.deleteIfExists(temp);}}
    void load()throws IOException{if(!Files.exists(file))return;Properties p=new Properties();try(Reader r=Files.newBufferedReader(file)){p.load(r);}try{for(var a:agents){String value=p.getProperty("pos."+a.id());if(value!=null){String[] xy=value.split(",");positions.put(a.id(),new Point(Math.max(24,Math.min(20000,Integer.parseInt(xy[0]))),Math.max(54,Math.min(20000,Integer.parseInt(xy[1])))));}}int n=Integer.parseInt(p.getProperty("groups","0"));if(n<0||n>30)throw new IllegalArgumentException();groups.clear();for(int i=0;i<n;i++)groups.add(new Bubble(p.getProperty("group."+i+".name","Team"),new LinkedHashSet<>(Arrays.asList(p.getProperty("group."+i+".members","").split(",")))));update(agents);}catch(RuntimeException e){throw new IOException("Invalid saved canvas layout",e);}}
}
