import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * Which GPU draws the desktop. On a hybrid laptop the default is the integrated one (the compositor's, and cheap now that
 * idle frames stop); "nvidia" renders on the discrete GPU through PRIME offload instead, for high frame-rate caps. The
 * choice lives in ui.properties as {@code gpu=nvidia}; it applies at start, so Pointbridge relaunches itself once with the
 * offload environment when the choice is set and the process wasn't started that way.
 */
final class GpuChoice {
    static final String NVIDIA = "nvidia", INTEGRATED = "integrated";
    private static final String CHILD = "POINTBRIDGE_GPU_CHILD";
    private static final List<Path> NVIDIA_VENDOR = List.of(
            Path.of("/usr/share/glvnd/egl_vendor.d/10_nvidia.json"), Path.of("/etc/glvnd/egl_vendor.d/10_nvidia.json"));

    private GpuChoice() {}

    /** The NVIDIA EGL vendor file when the proprietary driver is installed, else empty (the option isn't offered). */
    static Optional<Path> nvidiaVendor() {
        if (!Files.isDirectory(Path.of("/proc/driver/nvidia"))) return Optional.empty();
        return NVIDIA_VENDOR.stream().filter(Files::isRegularFile).findFirst();
    }

    /** The environment that makes GLFW's EGL (Wayland) or GLX (X11) context render on the NVIDIA GPU. */
    /** The variables {@link #offloadEnvironment} sets that make a process render on NVIDIA (helpers that must not render there remove them). */
    static final List<String> OFFLOAD_VARIABLES = List.of("__NV_PRIME_RENDER_OFFLOAD", "__EGL_VENDOR_LIBRARY_FILENAMES", "__GLX_VENDOR_LIBRARY_NAME", "__VK_LAYER_NV_optimus");

    static Map<String, String> offloadEnvironment(Path vendor) {
        Map<String, String> env = new HashMap<>();
        env.put("__NV_PRIME_RENDER_OFFLOAD", "1");
        env.put("__EGL_VENDOR_LIBRARY_FILENAMES", vendor.toString());
        env.put("__GLX_VENDOR_LIBRARY_NAME", "nvidia");
        env.put("__VK_LAYER_NV_optimus", "NVIDIA_only");
        env.put(CHILD, "1");
        return env;
    }

    /** The saved choice: {@link #NVIDIA} or {@link #INTEGRATED}. */
    static String saved(Map<String, String> env) {
        Path file = ProjectStore.resolveRoot(env).resolve("ui.properties");
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        } catch (Exception e) {
            return INTEGRATED;
        }
        return NVIDIA.equals(p.getProperty("gpu")) ? NVIDIA : INTEGRATED;
    }

    /**
     * Relaunches this JVM on the NVIDIA GPU when that's the saved choice and it's available, then exits with the child's
     * status. Returns normally (without relaunching) otherwise: integrated chosen, already relaunched, a demo or smoke
     * render, or when the command line can't be recovered.
     */
    static void relaunchIfChosen(String[] args) {
        Map<String, String> env = System.getenv();
        if (env.containsKey(CHILD) || env.containsKey("POINTBRIDGE_DEMO") || List.of(args).contains("--gpu-smoke")) return;
        if (!NVIDIA.equals(saved(env))) return;
        Optional<Path> vendor = nvidiaVendor();
        Optional<String> java = ProcessHandle.current().info().command();
        Optional<String[]> jvmArgs = ProcessHandle.current().info().arguments();
        if (vendor.isEmpty() || java.isEmpty() || jvmArgs.isEmpty()) return;
        List<String> command = new ArrayList<>();
        command.add(java.get());
        command.addAll(List.of(jvmArgs.get()));
        try {
            ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
            builder.environment().putAll(offloadEnvironment(vendor.get()));
            Process child = builder.start();
            // Closing the window ends the child; stopping this process stops the child too.
            Runtime.getRuntime().addShutdownHook(new Thread(child::destroy));
            System.exit(child.waitFor());
        } catch (Exception e) {
            System.err.println("Pointbridge: couldn't start on the NVIDIA GPU, using the integrated one: " + e.getMessage());
        }
    }
}
