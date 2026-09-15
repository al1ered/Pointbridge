public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("adds lines", () -> {
            ChatLog log = new ChatLog();
            log.add("hi");
            log.add("gg");
            Harness.expect("snapshot() after adding hi and gg", java.util.List.of("hi", "gg"), log.snapshot());
        });
        Harness.check("safe with many threads", () -> {
            ChatLog log = new ChatLog();
            Thread[] threads = new Thread[4];
            for (int t = 0; t < threads.length; t++) {
                threads[t] = new Thread(() -> { for (int i = 0; i < 2000; i++) log.add("line"); });
                threads[t].start();
            }
            for (Thread t : threads) t.join();
            Harness.expect("lines after 4 threads added 2,000 each", 8000, log.snapshot().size());
        });
        Harness.finish();
    }
}
