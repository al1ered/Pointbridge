import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Project picker and an expandable, scrollable file tree for the selected repository. */
final class ProjectPanel {
    private record Row(Path path, String name, boolean dir, int depth, Path parent) {}

    private static final float ROW = 23;
    private final GpuWorkspace app;
    private final Set<Path> expanded = new HashSet<>();
    private final Map<Path, Double> expandedAt = new HashMap<>();
    private List<Row> rows = List.of();
    private float scroll, target;
    private Path selectedFile;
    private String branch, error;
    private double lastRefresh;
    /** A row to scroll into view on the next draw (see reveal). */
    private Path revealing;

    ProjectPanel(GpuWorkspace app) { this.app = app; }

    /** Another project opened: a collapsed tree from the top. */
    void projectChanged() {
        expanded.clear();
        expandedAt.clear();
        selectedFile = null;
        scroll = target = 0;
        refresh();
    }

    void refresh() {
        Path root = Path.of(app.repo);
        List<Row> out = new ArrayList<>();
        error = null;
        try {
            list(root, 0, out);
        } catch (IOException e) {
            error = "Can't read this folder";
        }
        rows = out;
        branch = readBranch(root);
        lastRefresh = app.ui == null ? 0 : app.ui.time;
    }

    private void list(Path dir, int depth, List<Row> out) throws IOException {
        if (out.size() > 5000 || depth > 16) return;
        List<Path> entries;
        try (var stream = Files.list(dir)) {
            entries = stream.filter(p -> !p.getFileName().toString().startsWith(".") && !p.getFileName().toString().endsWith("~"))
                    .sorted(Comparator.<Path, Boolean>comparing(p -> !Files.isDirectory(p)).thenComparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        }
        for (Path p : entries) {
            boolean directory = Files.isDirectory(p);
            out.add(new Row(p, p.getFileName().toString(), directory, depth, dir));
            if (directory && expanded.contains(p)) {
                try { list(p, depth + 1, out); } catch (IOException ignored) { /* unreadable subfolder stays collapsed */ }
            }
        }
    }

    static String readBranch(Path root) {
        try {
            String head = Files.readString(root.resolve(".git/HEAD")).strip();
            if (head.startsWith("ref: refs/heads/")) return head.substring("ref: refs/heads/".length());
            return head.length() >= 7 ? head.substring(0, 7) : head;
        } catch (IOException e) {
            return null;
        }
    }

    void scroll(double dy) { target -= (float) dy * ROW * 2.5f; }

    /** Opens the folders down to {@code path} (a file or folder in the project, folders open too), selects its row and scrolls to it. */
    void reveal(Path path) {
        if (path == null) return;
        Path root = Path.of(app.repo).toAbsolutePath().normalize(), target = path.toAbsolutePath().normalize();
        if (!target.startsWith(root)) return;
        double now = app.ui == null ? 0 : app.ui.time;
        for (Path p = Files.isDirectory(target) ? target : target.getParent(); p != null && p.startsWith(root) && !p.equals(root); p = p.getParent())
            if (expanded.add(p)) expandedAt.put(p, now);
        selectedFile = target.equals(root) ? null : target;
        refresh();
        revealing = target;
    }

    private static String fileIcon(Row row, boolean open) {
        if (row.dir()) return open ? "ui/folder-open" : "ui/folder";
        String name = row.name().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1);
        return switch (ext) {
            case "java", "kt", "ts", "tsx", "js", "jsx", "py", "rs", "go", "c", "cpp", "h", "cs", "rb", "sh", "fish" -> "ui/file-code";
            case "md", "txt", "rst", "adoc" -> "ui/file-text";
            case "png", "jpg", "jpeg", "gif", "svg", "webp", "ico" -> "ui/image";
            case "json", "xml", "yml", "yaml", "toml", "properties", "iml", "gradle" -> "ui/braces";
            default -> "ui/file";
        };
    }

    void draw(float x, float y, float w, float h) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        if (ui.time - lastRefresh > 3 && app.pending.isEmpty()) refresh();
        ui.panel(x, y, w, h, Ui.PANEL);
        ui.region("tree", x, y, w, h, Ui.CURSOR_ARROW, null);

        // Header: project picker. Same row height, title position and size as the Live and Chat headers.
        float cy = y + Ui.HEADER / 2, tw = gpu.textWidth("Project", Ui.TITLE_SIZE, GpuContext.MEDIUM);
        float hx = x + 6, hy = cy - 12, hw = Math.min(w - 12, 8 + tw + 3 + 12 + 8), hh = 24;
        ui.region("tree.header", hx, hy, hw, hh, Ui.CURSOR_HAND, () -> app.projectMenu(hx, hy + hh + 4));
        float headerHover = ui.ease("hover.tree.header", ui.hover("tree.header"));
        if (headerHover > .01f) Render2D.fillRound(gpu, hx, hy, hw, hh, 7, Ui.alpha(0xff1c1c1c, headerHover));
        gpu.textMid("Project", x + 14, cy, Ui.TITLE_SIZE, Ui.TEXT, GpuContext.MEDIUM);
        app.icons.draw("ui/chevron-down", x + 14 + tw + 3, cy - 6 + headerHover * 1, 12, Ui.mix(Ui.TEXT_3, Ui.TEXT_2, headerHover));
        ui.tooltip("tree.header", "Switch project");

        // Repository name and branch.
        Path root = Path.of(app.repo);
        String repoName = root.getFileName() == null ? app.repo : root.getFileName().toString();
        float ry = y + Ui.HEADER + 6;
        app.icons.draw("ui/folder-git-2", x + 13, ry + 1, 14, Ui.TEXT_2);
        gpu.textMid(gpu.ellipsize(repoName, w - 44, 12.5f, GpuContext.SEMIBOLD), x + 33, ry + 8, 12.5f, Ui.TEXT, GpuContext.SEMIBOLD);
        float listY = ry + 24;
        if (branch != null) {
            app.icons.draw("ui/git-branch", x + 14, ry + 19, 11, Ui.TEXT_3);
            gpu.textMid(gpu.ellipsize(branch, w - 44, 11, GpuContext.REGULAR), x + 33, ry + 24.5f, 11, Ui.TEXT_3, GpuContext.REGULAR);
            listY += 16;
        }
        listY += 4;

        float viewH = y + h - listY - 6;
        float maxScroll = Math.max(0, rows.size() * ROW - viewH);
        if (revealing != null) {
            int index = -1;
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).path().equals(revealing)) { index = i; break; }
            target = index < 0 ? 0 : index * ROW - viewH / 2 + ROW / 2;
            revealing = null;
        }
        target = Ui.clamp(target, 0, maxScroll);
        float k = ui.instant ? 1 : 1 - (float) Math.exp(-18 * ui.dt);
        scroll += (target - scroll) * k;
        if (Math.abs(target - scroll) > .01f) ui.animating = true; else scroll = target;

        gpu.clip(x + 2, listY, w - 4, viewH);
        if (error != null || rows.isEmpty()) {
            gpu.textMid(error != null ? error : "Empty folder", x + 14, listY + 14, 11.5f, Ui.TEXT_3, GpuContext.REGULAR);
        }
        int first = Math.max(0, (int) (scroll / ROW) - 1), last = Math.min(rows.size(), first + (int) (viewH / ROW) + 3);
        for (int i = first; i < last; i++) {
            Row row = rows.get(i);
            float rowY = listY - scroll + i * ROW;
            String id = "tree.row." + row.path();
            boolean open = row.dir() && expanded.contains(row.path());
            ui.region(id, x + 6, Math.max(rowY, listY), w - 12, Math.min(ROW - 2, rowY + ROW - 2 - Math.max(rowY, listY)), Ui.CURSOR_HAND, () -> {
                if (row.dir()) {
                    if (!expanded.remove(row.path())) { expanded.add(row.path()); expandedAt.put(row.path(), ui.time); }
                    refresh();
                } else {
                    selectedFile = row.path();
                    app.openFile(row.path(), 0);
                }
            });
            float hoverT = ui.ease("hover." + id, ui.hover(id));
            boolean selected = row.path().equals(selectedFile);
            double appearedAt = expandedAt.getOrDefault(row.parent(), -1.0);
            float appear = appearedAt < 0 ? 1 : Ui.easeOut(ui.progress(appearedAt + Math.min(.12, (i % 40) * .008), .2));
            gpu.pushOpacity(appear);
            if (selected || hoverT > .01f) Render2D.fillRound(gpu, x + 6, rowY + 1, w - 12, ROW - 2, 6, selected ? Ui.mix(0xff1d1d1d, 0xff222222, hoverT) : Ui.alpha(0xff191919, hoverT));
            float ix = x + 10 + row.depth() * 12 + (1 - appear) * -6;
            if (row.dir()) {
                float angle = ui.ease("tree.chevron." + row.path(), open ? 1 : 0, 22);
                gpu.pushTransform();
                gpu.rotateAbout(ix + 6, rowY + ROW / 2, angle * (float) Math.PI / 2);
                app.icons.draw("ui/chevron-right", ix, rowY + ROW / 2 - 6, 12, Ui.mix(Ui.TEXT_4, Ui.TEXT_2, hoverT));
                gpu.popTransform();
            }
            app.icons.draw(fileIcon(row, open), ix + 14, rowY + ROW / 2 - 7, 14, row.dir() ? Ui.mix(0xff8a8a8a, Ui.TEXT_2, hoverT) : Ui.mix(Ui.TEXT_3, Ui.TEXT_2, hoverT));
            String label = gpu.ellipsize(row.name(), x + w - 10 - (ix + 34), 11.5f, GpuContext.REGULAR);
            int colour = selected ? Ui.TEXT : row.dir() ? Ui.mix(0xffcfcfcf, Ui.TEXT, hoverT) : Ui.mix(Ui.TEXT_2, Ui.TEXT, hoverT);
            gpu.textMid(label, ix + 34, rowY + ROW / 2, 11.5f, colour, GpuContext.REGULAR);
            gpu.popOpacity();
        }
        gpu.unclip();

        // Edge fades and a scroll indicator that only appears while scrolling or hovering.
        if (maxScroll > 0) {
            float show = ui.ease("tree.scrollbar", ui.hoverPrefix("tree") || Math.abs(target - scroll) > .5f);
            float thumbH = Math.max(24, viewH * viewH / (rows.size() * ROW));
            float thumbY = listY + (viewH - thumbH) * (scroll / maxScroll);
            Render2D.fillRound(gpu, x + w - 6, thumbY, 3, thumbH, 1.5f, Ui.alpha(0xffffffff, .16f * show));
        }
    }
}
