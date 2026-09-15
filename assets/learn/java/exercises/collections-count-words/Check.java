public class Check {
    public static void main(String[] args) throws Exception {
        Harness.check("counts words", () -> {
            Harness.expect("countWords([gg, ez, gg])", java.util.Map.of("gg", 2, "ez", 1), Main.countWords(java.util.List.of("gg", "ez", "gg")));
        });
        Harness.check("empty list", () -> {
            Harness.expect("countWords([])", java.util.Map.of(), Main.countWords(java.util.List.of()));
        });
        Harness.finish();
    }
}
