import java.nio.file.*;
import java.util.*;
import org.joml.Matrix4f;

public class RendererTests {
    public static void main(String[] args)throws Exception{
        if(Math.abs(Render2D.featherWidth(new Matrix4f().scale(2))-.3f)>.0001f)throw new AssertionError("DBAA scale regression");
        if(Render2D.cornerSegments(0)!=1||Render2D.cornerSegments(10000)!=48)throw new AssertionError("Adaptive segment count");
        // Sub-pixel edges: a one-pixel coverage ramp keeping the old skirt's weight, box coverage for fills, quarter-pixel phases.
        if(Math.abs(Render2D.coverageRamp(new Matrix4f().scale(2))-.5f)>.0001f||Math.abs(Render2D.coverageInset(new Matrix4f().scale(2))-.1f)>.0001f)throw new AssertionError("Coverage ramp scale");
        if(Math.abs(Render2D.COVERAGE_RAMP/2-Render2D.COVERAGE_INSET-.3f)>.0001f)throw new AssertionError("Ramp must add the same 0.3 px beyond the edge as nilmod's 0.6 px skirt");
        float[] spans=new float[9];
        if(GpuContext.spans(10,14,spans)!=3||spans[2]!=1||spans[5]!=1||spans[8]!=1)throw new AssertionError("Edges on pixel boundaries are fully covered: "+Arrays.toString(spans));
        int n=GpuContext.spans(10.25f,13.5f,spans);float covered=0;for(int i=0;i<n;i++)covered+=(spans[i*3+1]-spans[i*3])*spans[i*3+2];
        if(n!=3||Math.abs(spans[2]-.75f)>1e-5f||Math.abs(spans[8]-.5f)>1e-5f||Math.abs(covered-3.25f)>1e-4f)throw new AssertionError("Fractional edges cover their fraction: "+Arrays.toString(spans));
        if(GpuContext.spans(7.2f,7.7f,spans)!=1||Math.abs(spans[2]-.5f)>1e-5f||spans[0]!=7)throw new AssertionError("A sliver inside one pixel");
        if(GpuContext.spans(5,5,spans)!=0)throw new AssertionError("Empty span");
        if(!Arrays.equals(GpuContext.phase(10.3f),new int[]{10,1})||!Arrays.equals(GpuContext.phase(10.9f),new int[]{11,0})||!Arrays.equals(GpuContext.phase(-0.26f),new int[]{-1,3}))throw new AssertionError("Quarter-pixel phases");
        if(Render2D.lerpColor(0xff000000,0xffffffff,.5f)!=0xff7f7f7f)throw new AssertionError("Gradient math");
        var team=Team.defaults();var layout=new BubbleLayout();layout.seed(team);var child=layout.groupOf("core");var parent=layout.groupOf("ui");
        Team.validate(BubbleLayout.connect(child,parent,team));
        try{BubbleLayout.connect(layout.groupOf("lead"),child,team);throw new AssertionError("Implicit root reassignment");}catch(IllegalArgumentException expected){}
        var connected=BubbleLayout.connect(child,parent,team);
        try{BubbleLayout.connect(parent,child,connected);throw new AssertionError("Cycle allowed");}catch(IllegalArgumentException expected){}
        layout.group("Together",Set.of("ui","core"));var bubble=layout.groupOf("ui");var shape=layout.outline(bubble);
        java.awt.geom.Path2D.Float path=new java.awt.geom.Path2D.Float();for(int i=0;i<shape.size();i++){var p=shape.get(i);if(i==0)path.moveTo(p.x,p.y);else path.lineTo(p.x,p.y);}path.closePath();for(String id:bubble.members)if(!path.contains(layout.positions.get(id)))throw new AssertionError("Bubble does not wrap member");
        Path dir=Files.createTempDirectory("pointbridge-renderer-");Path file=dir.resolve("bubbles.properties");try{layout.save(file);var loaded=new BubbleLayout();loaded.load(file,team);if(!loaded.groupOf("ui").name.equals("Together")||!loaded.groupOf("ui").members.equals(bubble.members))throw new AssertionError("Bubble persistence");}finally{Files.deleteIfExists(file);Files.delete(dir);}
        System.out.println("PASS: nilmod DBAA, coverage ramp and box-coverage spans, quarter-pixel phases, segment count, colour interpolation, bubble envelope, hierarchy cycles and persistence");
    }
}
