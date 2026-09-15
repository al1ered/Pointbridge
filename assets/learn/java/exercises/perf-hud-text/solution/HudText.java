public class HudText {
    private int lastFps = Integer.MIN_VALUE;
    private String lastText = "";

    String fpsText(int fps) {
        if (fps != lastFps) {
            lastFps = fps;
            lastText = "FPS: " + fps;
        }
        return lastText;
    }
}
