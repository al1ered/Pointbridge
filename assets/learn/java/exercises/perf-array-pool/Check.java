public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("new buffers", () -> {
            Harness.expect("new BufferPool().take().length", 16, new BufferPool().take().length);
        });
        Harness.check("reuses returned buffers", () -> {
            BufferPool pool = new BufferPool();
            int[] first = pool.take();
            pool.give(first);
            Harness.expectTrue("take() after give(buffer) should return that same buffer", pool.take() == first);
        });
        Harness.finish();
    }
}
