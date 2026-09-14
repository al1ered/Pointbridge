import java.nio.file.Files;
import java.nio.file.Path;

/** Locates the bundled assets directory whether launched from the repo root, IntelliJ, or elsewhere. */
final class Assets {
    private static Path root;

    private Assets() {}

    static synchronized Path root() {
        if (root != null) return root;
        Path candidate = Path.of("assets").toAbsolutePath();
        if (!Files.isDirectory(candidate)) {
            try {
                // out/ (or out/production/pointbridge/) sits inside the project directory.
                Path classes = Path.of(Assets.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                for (Path p = classes; p != null; p = p.getParent()) {
                    if (Files.isDirectory(p.resolve("assets"))) { candidate = p.resolve("assets"); break; }
                }
            } catch (Exception ignored) {
                // Fall back to the working directory guess.
            }
        }
        root = candidate;
        return root;
    }

    static Path path(String first, String... more) {
        return root().resolve(Path.of(first, more));
    }
}
