import java.util.List;

public class Check {
    public static void main(String[] args) {
        Harness.check("add and get", () -> {
            CountingList l = new CountingList();
            l.add("sword");
            l.add("bow");
            Harness.expect("size()", 2, l.size());
            Harness.expect("get(0)", "sword", l.get(0));
            Harness.expect("get(1)", "bow", l.get(1));
        });
        Harness.check("addAll counts each item once", () -> {
            CountingList l = new CountingList();
            l.add("a");
            l.addAll(List.of("b", "c", "d"));
            Harness.expect("size() after add + addAll of 3", 4, l.size());
            Harness.expect("addedCount() after add + addAll of 3", 4, l.addedCount());
            Harness.expect("get(3)", "d", l.get(3));
        });
        Harness.check("remove keeps the history", () -> {
            CountingList l = new CountingList();
            l.addAll(List.of("x", "y", "x"));
            Harness.expect("remove(\"x\")", true, l.remove("x"));
            Harness.expect("remove(\"z\")", false, l.remove("z"));
            Harness.expect("size() after removing one", 2, l.size());
            Harness.expect("addedCount() after removing", 3, l.addedCount());
        });
        Harness.finish();
    }
}
