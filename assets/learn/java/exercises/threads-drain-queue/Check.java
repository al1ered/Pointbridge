public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("runs every task in order", () -> {
            java.util.List<String> ran = new java.util.ArrayList<>();
            java.util.Queue<Runnable> tasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
            tasks.add(() -> ran.add("first"));
            tasks.add(() -> ran.add("second"));
            Main.runQueued(tasks);
            Harness.expect("tasks that ran", java.util.List.of("first", "second"), ran);
            Harness.expect("tasks left in the queue", 0, tasks.size());
        });
        Harness.finish();
    }
}
