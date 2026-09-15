public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("counts whole seconds", () -> {
            SecondCounter c = new SecondCounter();
            for (int i = 0; i < 39; i++) c.tick();
            Harness.expect("seconds after 39 ticks", 1, c.seconds);
            c.tick();
            Harness.expect("seconds after 40 ticks", 2, c.seconds);
        });
        Harness.finish();
    }
}
