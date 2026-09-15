public class Check {
    public static void main(String[] args) {
        Harness.check("valid stacks", () -> {
            ItemStack s = new ItemStack("diamond", 3);
            Harness.expect("item()", "diamond", s.item());
            Harness.expect("count()", 3, s.count());
            Harness.expect("new ItemStack(\"dirt\", 64).count()", 64, new ItemStack("dirt", 64).count());
        });
        Harness.check("rejects bad counts", () -> {
            Harness.expectThrows("new ItemStack(\"dirt\", 0)", IllegalArgumentException.class, () -> new ItemStack("dirt", 0));
            Harness.expectThrows("new ItemStack(\"dirt\", 65)", IllegalArgumentException.class, () -> new ItemStack("dirt", 65));
        });
        Harness.check("add returns the overflow", () -> {
            ItemStack s = new ItemStack("dirt", 60);
            Harness.expect("add(10) on 60", 6, s.add(10));
            Harness.expect("count() after add(10)", 64, s.count());
            ItemStack t = new ItemStack("dirt", 1);
            Harness.expect("add(5) on 1", 0, t.add(5));
            Harness.expect("count() after add(5)", 6, t.count());
            Harness.expectThrows("add(-1)", IllegalArgumentException.class, () -> t.add(-1));
        });
        Harness.check("take is all or nothing", () -> {
            ItemStack s = new ItemStack("arrow", 10);
            Harness.expect("take(4) on 10", true, s.take(4));
            Harness.expect("count() after take(4)", 6, s.count());
            Harness.expect("take(7) on 6", false, s.take(7));
            Harness.expect("count() after a failed take", 6, s.count());
        });
        Harness.finish();
    }
}
