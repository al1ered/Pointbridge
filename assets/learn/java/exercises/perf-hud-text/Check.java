public class Check {
    public static void main(String[] args) {
        Harness.check("text", () -> Harness.expect("fpsText(144)", "FPS: 144", new HudText().fpsText(144)));
        Harness.check("reuses the string", () -> {
            HudText h = new HudText();
            String first = h.fpsText(60);
            Harness.expectTrue("fpsText(60) twice should return the same String object", first == h.fpsText(60));
        });
        Harness.check("rebuilds on change", () -> {
            HudText h = new HudText();
            h.fpsText(60);
            Harness.expect("fpsText(59) after fpsText(60)", "FPS: 59", h.fpsText(59));
            Harness.expect("fpsText(60) again", "FPS: 60", h.fpsText(60));
        });
        Harness.check("no allocation when unchanged", () -> {
            HudText h = new HudText();
            int[] sum = {0};
            for (int i = 0; i < 20_000; i++) sum[0] += h.fpsText(1234).length();
            long bytes = Harness.allocated(() -> {
                for (int i = 0; i < 200_000; i++) sum[0] += h.fpsText(1234).length();
            });
            Harness.expectTrue("200,000 calls with the same value allocated " + bytes + " bytes; a cached string allocates nothing", bytes >= 0 && bytes < 50_000);
        });
        Harness.finish();
    }
}
