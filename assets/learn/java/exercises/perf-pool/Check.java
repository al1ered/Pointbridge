public class Check {
    static final class Buffer {
        final StringBuilder text = new StringBuilder();
    }

    public static void main(String[] args) {
        Harness.check("reuses objects", () -> {
            Pool<Buffer> pool = new Pool<>(Buffer::new, b -> b.text.setLength(0), 4);
            Buffer first = pool.borrow();
            pool.release(first);
            Buffer again = pool.borrow();
            Harness.expectTrue("borrow() after release should return the same object", again == first);
            Harness.expect("created()", 1, pool.created());
        });
        Harness.check("creates when empty", () -> {
            Pool<Buffer> pool = new Pool<>(Buffer::new, b -> b.text.setLength(0), 4);
            Buffer a = pool.borrow(), b = pool.borrow();
            Harness.expectTrue("two borrows without release should give different objects", a != b);
            Harness.expect("created() after two borrows", 2, pool.created());
            Harness.expect("kept() while both are out", 0, pool.kept());
        });
        Harness.check("resets on release", () -> {
            Pool<Buffer> pool = new Pool<>(Buffer::new, b -> b.text.setLength(0), 4);
            Buffer b = pool.borrow();
            b.text.append("leftover");
            pool.release(b);
            Harness.expect("text of the reused buffer", "", pool.borrow().text.toString());
        });
        Harness.check("bounded", () -> {
            Pool<Buffer> pool = new Pool<>(Buffer::new, b -> b.text.setLength(0), 2);
            Buffer a = pool.borrow(), b = pool.borrow(), c = pool.borrow();
            pool.release(a);
            pool.release(b);
            pool.release(c);
            Harness.expect("kept() after releasing 3 into a pool of 2", 2, pool.kept());
        });
        Harness.finish();
    }
}
