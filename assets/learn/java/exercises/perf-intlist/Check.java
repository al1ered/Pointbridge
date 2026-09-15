public class Check {
    public static void main(String[] args) {
        Harness.check("add and get", () -> {
            IntList l = new IntList();
            l.add(5);
            l.add(-9);
            Harness.expect("size()", 2, l.size());
            Harness.expect("get(0)", 5, l.get(0));
            Harness.expect("get(1)", -9, l.get(1));
        });
        Harness.check("grows", () -> {
            IntList l = new IntList(0);
            for (int i = 0; i < 10_000; i++) l.add(i * 3);
            Harness.expect("size() after 10,000 adds", 10_000, l.size());
            Harness.expect("get(9999)", 29_997, l.get(9999));
        });
        Harness.check("bounds", () -> {
            IntList l = new IntList(20);
            l.add(1);
            Harness.expectThrows("get(1) with one element", IndexOutOfBoundsException.class, () -> l.get(1));
            Harness.expectThrows("get(-1)", IndexOutOfBoundsException.class, () -> l.get(-1));
        });
        Harness.check("sum and array", () -> {
            IntList l = new IntList(2);
            for (int v : new int[]{7, 8, 9}) l.add(v);
            Harness.expect("sum()", 24L, l.sum());
            Harness.expect("toArray()", new int[]{7, 8, 9}, l.toArray());
        });
        Harness.check("no boxing", () -> {
            IntList warm = new IntList(300_000);
            for (int i = 0; i < 100_000; i++) warm.add(1000 + i);
            IntList l = new IntList(300_000);
            long bytes = Harness.allocated(() -> {
                for (int i = 0; i < 200_000; i++) l.add(1000 + i);
            });
            Harness.expectTrue("adding 200,000 values with room allocated " + bytes + " bytes; an int[] allocates nothing (boxing would be megabytes)", bytes >= 0 && bytes < 100_000);
        });
        Harness.finish();
    }
}
