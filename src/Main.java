public class Main {
    public static void main(String[] args) throws Exception {
        GpuChoice.relaunchIfChosen(args);
        Theme.configureRendering();
        if (java.util.Arrays.asList(args).contains("--swing")) {
            javax.swing.SwingUtilities.invokeAndWait(Theme::install);
            javax.swing.SwingUtilities.invokeLater(() -> new Workspace().setVisible(true));
        } else {
            new GpuWorkspace(java.util.Arrays.asList(args).contains("--gpu-smoke")).run();
            // Closing a fallback Swing dialog leaves AWT's auto-shutdown to finish;
            // do not force-exit while process cleanup is terminating an agent.
        }
    }
}
