import java.util.HashSet;
import java.util.Set;

public class Check {
    public static void main(String[] args) {
        Harness.check("equal positions", () -> {
            BlockPos a = new BlockPos(1, 64, -3), b = new BlockPos(1, 64, -3);
            Harness.expect("a.equals(b)", true, a.equals(b));
            Harness.expect("b.equals(a)", true, b.equals(a));
            Harness.expect("a.hashCode() == b.hashCode()", true, a.hashCode() == b.hashCode());
        });
        Harness.check("different positions", () -> {
            BlockPos a = new BlockPos(1, 64, -3);
            Harness.expect("equals with a different x", false, a.equals(new BlockPos(2, 64, -3)));
            Harness.expect("equals with a different y", false, a.equals(new BlockPos(1, 63, -3)));
            Harness.expect("equals with a different z", false, a.equals(new BlockPos(1, 64, 3)));
        });
        Harness.check("null and other types", () -> {
            BlockPos a = new BlockPos(0, 0, 0);
            Harness.expect("a.equals(null)", false, a.equals(null));
            Harness.expect("a.equals(\"BlockPos(0, 0, 0)\")", false, a.equals("BlockPos(0, 0, 0)"));
        });
        Harness.check("works in a HashSet", () -> {
            Set<BlockPos> set = new HashSet<>();
            set.add(new BlockPos(5, 5, 5));
            set.add(new BlockPos(5, 5, 5));
            set.add(new BlockPos(5, 6, 5));
            Harness.expect("size of a set with a duplicate added", 2, set.size());
            Harness.expect("set.contains(new BlockPos(5, 5, 5))", true, set.contains(new BlockPos(5, 5, 5)));
        });
        Harness.check("toString", () -> Harness.expect("new BlockPos(1, 64, -3).toString()", "BlockPos(1, 64, -3)", new BlockPos(1, 64, -3).toString()));
        Harness.finish();
    }
}
