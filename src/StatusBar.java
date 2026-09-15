import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * The status bar along the bottom of the window. In the Code view: breadcrumbs from the project through the open file's
 * folders to the declarations around the caret, then the caret position, line endings, encoding, indentation and a lock
 * that stops edits to the file. In the Team view: the project and its branch, then what the team and the build are doing.
 * Flat text on the window's ground; spacing, not glyphs, separates the parts.
 */
final class StatusBar {
    static final float HEIGHT = 26;
    private static final float SIZE = 11.5f, ICON = 13, CHEVRON = 16, GAP = 18, MAX_TEXT = 1_000_000;

    /** A breadcrumb: an optional icon, its label, what a click does (null: nothing) and its tooltip. */
    record Crumb(String id, String icon, String label, Runnable click, String tip) {}

    /** A declaration the caret can be inside: a type or a function, the [start, end) offsets it spans and where its name is. */
    record Scope(String name, SymbolIndex.Kind kind, int start, int end, int nameOffset) {
        boolean isType() { return kind == SymbolIndex.Kind.CLASS || kind == SymbolIndex.Kind.INTERFACE || kind == SymbolIndex.Kind.ENUM; }
    }

    /** The scopes of one version of a file, with its line start offsets. */
    record Outline(long uid, int version, List<Scope> scopes, int[] lineStarts) {
        int offset(int line, int col) {
            if (lineStarts.length == 0) return 0;
            int l = Math.max(0, Math.min(lineStarts.length - 1, line));
            return lineStarts[l] + Math.max(0, col);
        }

        /** Line and column of an offset. */
        int[] position(int offset) {
            int i = Arrays.binarySearch(lineStarts, offset);
            int line = i >= 0 ? i : Math.max(0, -i - 2);
            return new int[]{line, offset - lineStarts[line]};
        }
    }

    private final GpuWorkspace app;
    private volatile Outline outline;
    private boolean parsing;
    /** Parse on the drawing thread (the smoke render, which doesn't run posted tasks). */
    boolean synchronous;
    private String branch;
    private Path branchFor;
    private double branchReadAt = -10;

    StatusBar(GpuWorkspace app) { this.app = app; }

    // ── Labels (tests use these) ──────────────────────────────────────────

    /** "4 spaces", "2 spaces" or "Tab" for a document's indent unit. */
    static String indentLabel(String unit) {
        if (unit == null || unit.equals("\t")) return "Tab";
        return unit.length() + (unit.length() == 1 ? " space" : " spaces");
    }

    static String eolLabel(String lineEnding) { return "\r\n".equals(lineEnding) ? "CRLF" : "LF"; }

    /** "UTF-8", "UTF-8 BOM", or "ISO-8859-1" for a file that wasn't UTF-8 (shown as Latin-1). */
    static String encodingLabel(boolean bom, String notice) {
        if (notice != null && notice.startsWith("Not UTF-8")) return "ISO-8859-1";
        return bom ? "UTF-8 BOM" : "UTF-8";
    }

    /** "12:5", or with a selection "12:5 (38 chars)" and across lines "12:5 (38 chars, 2 lines)". Line and column are 1-based. */
    static String positionLabel(int line, int column, int chars, int lines) {
        String at = line + ":" + column;
        if (chars <= 0) return at;
        return at + " (" + chars + (chars == 1 ? " char" : " chars") + (lines > 1 ? ", " + lines + " lines" : "") + ")";
    }

    /**
     * How many breadcrumbs to leave out at the start so the rest fit in {@code room}: crumbs are {@code widths} wide with
     * {@code chevron} between them, and a cut adds {@code ellipsis} in front. The last crumb always stays.
     */
    static int firstShown(float[] widths, float chevron, float ellipsis, float room) {
        float total = 0;
        for (int i = 0; i < widths.length; i++) total += widths[i] + (i > 0 ? chevron : 0);
        int first = 0;
        while (first < widths.length - 1 && total + (first > 0 ? ellipsis + chevron : 0) > room) {
            total -= widths[first] + chevron;
            first++;
        }
        return first;
    }

    // ── Declarations around the caret ─────────────────────────────────────

    /** Types and functions declared in {@code text}, with the ranges their bodies span. */
    static List<Scope> scopes(SymbolIndex.Family family, String text) {
        SymbolIndex.Parsed parsed = SymbolIndex.parse(family, null, text);
        List<Scope> out = new ArrayList<>();
        for (SymbolIndex.Range r : parsed.types()) {
            // The type's name sits before its body: the nearest declaration of that name ahead of the range.
            SymbolIndex.Symbol decl = null;
            for (SymbolIndex.Symbol s : parsed.symbols()) {
                boolean type = s.kind() == SymbolIndex.Kind.CLASS || s.kind() == SymbolIndex.Kind.INTERFACE || s.kind() == SymbolIndex.Kind.ENUM;
                if (type && s.name().equals(r.name()) && s.offset() <= r.start() && (decl == null || s.offset() > decl.offset())) decl = s;
            }
            int start = decl == null ? r.start() : decl.offset();
            int name = text.indexOf(r.name(), start); // the declaration starts at its keyword; the caret goes to the name
            if (name < 0 || name > r.start()) name = start;
            out.add(new Scope(r.name(), decl == null ? SymbolIndex.Kind.CLASS : decl.kind(), start, Math.max(r.end(), start + 1), name));
        }
        for (SymbolIndex.Symbol s : parsed.symbols()) {
            if (s.kind() != SymbolIndex.Kind.METHOD && s.kind() != SymbolIndex.Kind.FUNCTION) continue;
            int end;
            if (family == SymbolIndex.Family.PYTHON) end = indentedEnd(text, s.offset());
            else {
                // Record accessors and other synthesized members don't sit at their name.
                if (!text.startsWith(s.name(), s.offset())) continue;
                end = bodyEnd(text, s.offset() + s.name().length());
            }
            out.add(new Scope(s.name(), s.kind(), s.offset(), Math.max(end, s.offset() + 1), s.offset()));
        }
        return out;
    }

    /** The innermost type and the innermost function around {@code offset}, outer first (either may be missing). */
    static List<Scope> around(List<Scope> scopes, int offset) {
        Scope type = null, function = null;
        for (Scope s : scopes) {
            if (offset < s.start() || offset >= s.end()) continue;
            if (s.isType()) { if (type == null || s.end() - s.start() < type.end() - type.start()) type = s; }
            else if (function == null || s.end() - s.start() < function.end() - function.start()) function = s;
        }
        List<Scope> out = new ArrayList<>();
        if (type != null) out.add(type);
        if (function != null) out.add(function);
        out.sort(Comparator.comparingInt(Scope::start));
        return out;
    }

    /**
     * Where the body of a function whose name ends at {@code from} ends: past the brace matching the first '{' outside
     * parentheses. Without a body before a ';' or '}' (an abstract method, an expression body) it ends with the line.
     */
    static int bodyEnd(String text, int from) {
        int n = text.length(), depth = 0;
        for (int i = skip(text, from); i < n; i = skip(text, i + 1)) {
            char c = text.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth = Math.max(0, depth - 1);
            else if (depth == 0 && c == '{') return matching(text, i);
            else if (depth == 0 && (c == ';' || c == '}' || (c == '=' && expressionBody(text, i)))) return lineEnd(text, i);
        }
        return n;
    }

    /** A lone '=' (not ==, !=, <=, >= or =>) after a function's parameters: Kotlin's `fun f() = …`. */
    private static boolean expressionBody(String text, int i) {
        char before = i > 0 ? text.charAt(i - 1) : ' ', after = i + 1 < text.length() ? text.charAt(i + 1) : ' ';
        return after != '=' && after != '>' && before != '=' && before != '!' && before != '<' && before != '>';
    }

    /** Just past the '}' matching the '{' at {@code open}, or the end of the text when it isn't closed. */
    static int matching(String text, int open) {
        int n = text.length(), depth = 0;
        for (int i = open; i < n; i = skip(text, i + 1)) {
            char c = text.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i + 1;
        }
        return n;
    }

    /** From {@code i}, past any comments and string or character literals starting there: the next index that is code. */
    private static int skip(String text, int i) {
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            char next = i + 1 < n ? text.charAt(i + 1) : 0;
            if (c == '/' && next == '/') { i = lineEnd(text, i); continue; }
            if (c == '/' && next == '*') { int e = text.indexOf("*/", i + 2); i = e < 0 ? n : e + 2; continue; }
            if (c == '"' && text.startsWith("\"\"\"", i)) { int e = text.indexOf("\"\"\"", i + 3); i = e < 0 ? n : e + 3; continue; }
            if (c == '"' || c == '\'' || c == '`') {
                int j = i + 1;
                while (j < n && text.charAt(j) != c && (c == '`' || text.charAt(j) != '\n')) j += text.charAt(j) == '\\' ? 2 : 1;
                i = Math.min(n, j + 1);
                continue;
            }
            return i;
        }
        return n;
    }

    private static int lineEnd(String text, int i) {
        int e = text.indexOf('\n', i);
        return e < 0 ? text.length() : e;
    }

    /** A Python block that starts on the line at {@code lineStart}: it runs while later lines are indented deeper. */
    static int indentedEnd(String text, int lineStart) {
        int n = text.length(), indent = indentOf(text, lineStart), i = lineEnd(text, lineStart) + 1;
        while (i < n) {
            int e = lineEnd(text, i);
            String line = text.substring(i, e);
            if (!line.isBlank() && !line.strip().startsWith("#") && indentOf(text, i) <= indent) return i;
            i = e + 1;
        }
        return n;
    }

    private static int indentOf(String text, int lineStart) {
        int i = lineStart;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return i - lineStart;
    }

    /** Offsets where each line of {@code text} starts. */
    static int[] lineStarts(String text) {
        int count = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') count++;
        int[] starts = new int[count];
        for (int i = 0, l = 1; i < text.length(); i++) if (text.charAt(i) == '\n') starts[l++] = i + 1;
        return starts;
    }

    /** Keeps the outline of the open file current: parses a new version in the background once the last parse is done. */
    private Outline outlineFor(CodeView.Status s) {
        Outline current = outline;
        boolean fresh = current != null && current.uid() == s.uid() && current.version() == s.version();
        SymbolIndex.Family family = SymbolIndex.family(s.path().getFileName().toString());
        if (fresh || parsing || family == null) return current != null && current.uid() == s.uid() ? current : null;
        String text = app.code.activeText();
        if (text == null || text.length() > MAX_TEXT) return null;
        long uid = s.uid();
        int version = s.version();
        if (synchronous) {
            outline = new Outline(uid, version, scopes(family, text), lineStarts(text));
            return outline;
        }
        parsing = true;
        Thread.ofVirtual().start(() -> {
            Outline built = null;
            try {
                built = new Outline(uid, version, scopes(family, text), lineStarts(text));
            } catch (RuntimeException ignored) {
                // Half-typed code the scanner can't follow: no declarations for this version.
            }
            Outline result = built;
            app.post(() -> {
                parsing = false;
                if (result != null) outline = result;
            });
        });
        return current != null && current.uid() == uid ? current : null;
    }

    // ── Drawing ───────────────────────────────────────────────────────────

    /** Draws the bar in {@code x..x+w} from {@code y} down to the window's bottom edge. */
    void draw(float x, float y, float w) {
        Ui ui = app.ui;
        float cy = y + HEIGHT / 2;
        ui.region("status", x, y, w, HEIGHT, Ui.CURSOR_ARROW, null);
        CodeView.Status s = app.center == GpuWorkspace.Center.CODE && app.code != null ? app.code.status() : null;
        List<Crumb> crumbs = new ArrayList<>();
        float right = x + w;
        if (s != null) {
            right = drawCodeInfo(s, right, cy);
            codeCrumbs(s, crumbs);
        } else {
            right = drawTeamInfo(right, cy);
            projectCrumbs(crumbs);
        }
        drawCrumbs(crumbs, x, cy, right - GAP - x);
    }

    private void projectCrumbs(List<Crumb> crumbs) {
        Path root = app.projectPath();
        String name = root.getFileName() == null ? root.toString() : root.getFileName().toString();
        if (!root.equals(branchFor) || app.ui.time - branchReadAt > 3) {
            branch = ProjectPanel.readBranch(root);
            branchFor = root;
            branchReadAt = app.ui.time;
        }
        crumbs.add(new Crumb("status.project", branch != null ? "folder-git-2" : "folder", name, this::projectMenu, "Switch project\t" + Overlays.shortPath(root)));
        if (branch != null) crumbs.add(new Crumb("status.branch", "git-branch", branch, null, "Current branch"));
    }

    private void projectMenu() {
        Ui.Hit hit = app.ui.hit("status.project");
        app.projectMenu(hit == null ? app.ui.mx : hit.x(), hit == null ? app.ui.my : hit.y());
    }

    private void codeCrumbs(CodeView.Status s, List<Crumb> crumbs) {
        Path root = s.root();
        List<String> segments = s.segments();
        if (s.worktree()) crumbs.add(new Crumb("status.worktree", "git-branch", "Worktree", null, "This file lives in the team run's worktree\t" + Overlays.shortPath(root)));
        else if (root != null) {
            String name = root.getFileName() == null ? root.toString() : root.getFileName().toString();
            crumbs.add(new Crumb("status.project", "folder-git-2", name, this::projectMenu, "Switch project\t" + Overlays.shortPath(root)));
        }
        Path folder = root;
        for (int i = 0; i < segments.size() - 1; i++) {
            String segment = segments.get(i);
            if (folder != null) folder = folder.resolve(segment);
            Path reveal = folder;
            boolean inProject = reveal != null && !s.worktree();
            crumbs.add(new Crumb("status.folder." + i, null, segment.isEmpty() ? "/" : segment, inProject ? () -> app.project.reveal(reveal) : null,
                    inProject ? "Show in the project tree" : null));
        }
        crumbs.add(new Crumb("status.file", CodeView.fileIcon(s.path().getFileName().toString()).substring(3), s.path().getFileName().toString(),
                app.code::focusEditor, s.path().toString()));
        Outline o = outlineFor(s);
        if (o == null) return;
        for (Scope scope : around(o.scopes(), o.offset(s.line(), s.col()))) {
            int[] at = o.position(scope.nameOffset());
            String icon = scope.isType() ? "box" : "square-function";
            crumbs.add(new Crumb("status.scope." + scope.start(), icon, scope.name(), () -> app.code.goTo(at[0], at[1]), "Go to the declaration"));
        }
    }

    /** The caret position, line endings, encoding, indentation and lock, right-aligned at {@code right}. Returns where they start. */
    private float drawCodeInfo(CodeView.Status s, float right, float cy) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        // The lock: a file that can only be read (binary, too large, not UTF-8) shows locked with the reason.
        String lockId = "status.lock";
        boolean locked = s.locked() || s.readOnly();
        float size = 22, lx = right - size;
        Runnable toggle = s.readOnly() ? null : app.code::toggleLock;
        ui.region(lockId, lx, cy - size / 2, size, size, toggle == null ? Ui.CURSOR_ARROW : Ui.CURSOR_HAND, toggle);
        float hoverT = ui.ease("hover." + lockId, toggle != null && ui.hover(lockId));
        if (hoverT > .01f) Render2D.fillRound(gpu, lx, cy - size / 2, size, size, 6, Ui.alpha(0xff1c1c1c, hoverT));
        app.icons.draw(locked ? "ui/lock" : "ui/lock-open", lx + (size - ICON) / 2, cy - ICON / 2, ICON, Ui.mix(locked ? Ui.TEXT_2 : Ui.TEXT_3, Ui.TEXT, hoverT));
        ui.tooltip(lockId, s.readOnly() ? (s.notice() != null ? s.notice() : "This file is read-only")
                : s.locked() ? "Locked: edits are refused\tclick to unlock" : "Lock the file against edits\tfor this session");
        right = lx - GAP + 6;

        right = aiInfo(right, cy);
        right = info("status.indent", indentLabel(s.indentUnit()), right, cy, null, "Indentation, detected from the file");
        right = info("status.encoding", encodingLabel(s.bom(), s.notice()), right, cy, null, s.bom() ? "UTF-8 with a byte order mark" : "File encoding");
        right = info("status.eol", eolLabel(s.lineEnding()), right, cy, null, "\r\n".equals(s.lineEnding()) ? "Line endings: Windows (CRLF)" : "Line endings: Unix (LF)");
        String position = positionLabel(s.line() + 1, s.visualCol() + 1, s.selectedChars(), s.selectedLines());
        right = info("status.position", position, right, cy, app.code::goToLine, "Go to line\tCtrl+G");
        return buildInfo(right, cy);
    }

    /** "AI": inline completion on, off, working or unreachable; a click turns it on or off. */
    private float aiInfo(float right, float cy) {
        String state = app.code.suggestionState();
        int colour = switch (state) {
            case "working" -> Ui.TEXT_2;
            case "on" -> Ui.TEXT_3;
            case "offline" -> Ui.mix(Ui.AMBER, Ui.TEXT_3, .45f);
            default -> Ui.TEXT_4;
        };
        String model = InlineCompletion.label(app.aiModel);
        String tip = switch (state) {
            case "off" -> "AI completion is off\tclick to turn on";
            case "offline" -> "AI completion: Ollama isn't answering at " + InlineCompletion.base() + "\tclick to turn off";
            case "working" -> "AI completion: " + model + " is thinking\tclick to turn off";
            default -> "AI completion: " + model + ", Tab accepts\tclick to turn off";
        };
        return info("status.ai", "AI", right, cy, () -> app.setAiCompletion(!app.aiCompletion), tip, colour);
    }

    /** What the team run and the build are doing, right-aligned. */
    private float drawTeamInfo(float right, float cy) {
        String run = app.busy ? app.status + "  " + LivePanel.clock((long) Math.max(0, app.ui.time - app.runStarted)) : app.status;
        if (app.busy) app.ui.wake(app.ui.time + 1);
        right = info("status.run", run, right, cy, null, app.busy ? "The team is working" : "Team run");
        return buildInfo(right, cy);
    }

    private float buildInfo(float right, float cy) {
        BuildRunner builds = app.builds;
        if (builds == null) return right;
        Runnable show = () -> app.menuBar.run("build-output");
        if (builds.busy()) {
            BuildRunner.Run running = builds.running();
            long seconds = Math.max(0, (System.currentTimeMillis() - running.startedAt()) / 1000);
            app.ui.wake(app.ui.time + 1);
            return info("status.build", "Building “" + running.config().name() + "”  " + LivePanel.clock(seconds), right, cy, show, "Show the build output");
        }
        BuildRunner.Result last = builds.last();
        if (last != null && !last.ok() && !last.stopped())
            return info("status.build", "“" + last.name() + "” failed", right, cy, show, "Show the build output", Ui.mix(Ui.AMBER, Ui.TEXT_3, .45f));
        return right;
    }

    private float info(String id, String text, float right, float cy, Runnable click, String tip) {
        return info(id, text, right, cy, click, tip, Ui.TEXT_3);
    }

    /** A right-aligned text item ending at {@code right}; clickable ones get a hover plate. Returns the right edge for the next. */
    private float info(String id, String text, float right, float cy, Runnable click, String tip, int colour) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        float tw = gpu.textWidth(text, SIZE, GpuContext.REGULAR), pad = 6;
        float x = right - tw;
        ui.region(id, x - pad, cy - 9, tw + pad * 2, 18, click == null ? Ui.CURSOR_ARROW : Ui.CURSOR_HAND, click);
        float hoverT = ui.ease("hover." + id, click != null && ui.hover(id));
        if (hoverT > .01f) Render2D.fillRound(gpu, x - pad, cy - 9, tw + pad * 2, 18, 5, Ui.alpha(0xff1c1c1c, hoverT));
        gpu.textMid(text, x, cy, SIZE, Ui.mix(colour, Ui.TEXT, hoverT), GpuContext.REGULAR);
        if (tip != null) ui.tooltip(id, tip);
        return x - GAP;
    }

    private void drawCrumbs(List<Crumb> crumbs, float x, float cy, float room) {
        Ui ui = app.ui;
        GpuContext gpu = app.gpu;
        if (crumbs.isEmpty() || room < 40) return;
        float[] widths = new float[crumbs.size()];
        for (int i = 0; i < widths.length; i++) widths[i] = crumbWidth(crumbs.get(i), i == widths.length - 1);
        float ellipsis = gpu.textWidth("…", SIZE, GpuContext.REGULAR);
        int first = firstShown(widths, CHEVRON, ellipsis, room);
        float cx = x;
        if (first > 0) {
            gpu.textMid("…", cx, cy, SIZE, Ui.TEXT_3, GpuContext.REGULAR);
            cx += ellipsis;
        }
        for (int i = first; i < crumbs.size(); i++) {
            Crumb c = crumbs.get(i);
            if (i > first || first > 0) {
                app.icons.draw("ui/chevron-right", cx + (CHEVRON - 11) / 2, cy - 5.5f, 11, Ui.TEXT_4);
                cx += CHEVRON;
            }
            boolean last = i == crumbs.size() - 1;
            float cw = Math.min(widths[i], x + room - cx);
            if (cw <= 12) break;
            ui.region(c.id(), cx - 4, cy - 9, cw + 8, 18, c.click() == null ? Ui.CURSOR_ARROW : Ui.CURSOR_HAND, c.click());
            float hoverT = ui.ease("hover." + c.id(), c.click() != null && ui.hover(c.id()));
            if (hoverT > .01f) Render2D.fillRound(gpu, cx - 4, cy - 9, cw + 8, 18, 5, Ui.alpha(0xff1c1c1c, hoverT));
            int colour = Ui.mix(last ? Ui.TEXT_2 : Ui.TEXT_3, Ui.TEXT, hoverT);
            float tx = cx;
            if (c.icon() != null) {
                app.icons.draw("ui/" + c.icon(), cx, cy - ICON / 2, ICON, Ui.mix(Ui.TEXT_3, Ui.TEXT_2, Math.max(hoverT, last ? 1 : 0)));
                tx += ICON + 5;
            }
            gpu.textMid(gpu.ellipsize(c.label(), cx + cw - tx, SIZE, GpuContext.REGULAR), tx, cy, SIZE, colour, GpuContext.REGULAR);
            if (c.tip() != null) ui.tooltip(c.id(), c.tip());
            cx += cw;
        }
    }

    private float crumbWidth(Crumb c, boolean last) {
        float w = app.gpu.textWidth(c.label(), SIZE, GpuContext.REGULAR) + (c.icon() == null ? 0 : ICON + 5);
        return last ? w : Math.min(w, 220);
    }
}
