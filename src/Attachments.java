import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.SecureRandom;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files in chats (REMOTE.md, Attachments). Each attachment is one file at {@code <root>/<id>/<name>}; its id is 12
 * random bytes in base64url and is checked against {@code [A-Za-z0-9_-]{1,64}} before any file is touched, so files
 * are only ever reached by id. Thumbnails are cached beside the file as hidden {@code .thumb-<size>.jpg} files.
 * Also reads the {@code ATTACH: <path>} lines agents use to share files. Thread-safe; nothing here needs the UI thread.
 */
final class Attachments {
    static final long MAX_BYTES = 64L * 1024 * 1024;
    static final int MAX_PER_MESSAGE = 10;
    static final long UNUSED_MILLIS = 24 * 3600_000L;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    /** Thumbnail sizes kept on disk; a request gets the largest one that isn't bigger than it asked for. */
    private static final int[] THUMB_SIZES = {64, 128, 256, 480, 720, 1080, 1600};

    /** kind is "image", "video" or "file"; w and h are pixels, 0 when unknown. */
    record Attachment(String id, String name, String type, String kind, long size, int w, int h) {
        boolean image() { return "image".equals(kind); }
        boolean video() { return "video".equals(kind); }
    }

    /** Text with its ATTACH lines removed and the files they named. */
    record Shared(String text, List<Attachment> files) {}

    /** An upload or file over the size limit. */
    static final class TooLarge extends IOException {
        TooLarge(long max) { super("larger than " + max / (1024 * 1024) + " MB"); }
    }

    final Path root;
    final long maxBytes;
    private final Map<String, Attachment> known = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    Attachments(Path root) { this(root, MAX_BYTES); }

    Attachments(Path root, long maxBytes) {
        this.root = root.toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
    }

    static boolean validId(String id) { return id != null && ID.matcher(id).matches(); }

    private String newId() {
        byte[] bytes = new byte[12];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // ── Adding files ──────────────────────────────────────────────────────

    /** Stores a stream as a new attachment named {@code name} (sanitised; an extension is added when the content shows its type). */
    Attachment save(InputStream in, String name) throws IOException { return save(in, name, null); }

    /** Like {@link #save(InputStream, String)}; {@code declaredType} (an upload's Content-Type) names the extension when neither the name nor the bytes do. */
    Attachment save(InputStream in, String name, String declaredType) throws IOException {
        String base = sanitize(name);
        String declared = declaredType == null ? "" : declaredType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (EXTENSIONS.get(extension(base)) == null) {
            for (var e : EXTENSIONS.entrySet()) {
                if (e.getValue().equals(declared) && !e.getKey().equals("jpeg") && !e.getKey().equals("htm") && !e.getKey().equals("m4v") && !e.getKey().equals("log")) {
                    base = base + "." + e.getKey();
                    break;
                }
            }
        }
        return store(in, base);
    }

    private Attachment store(InputStream in, String name) throws IOException {
        String id = newId();
        Path dir = root.resolve(id), part = dir.resolve(".upload.part");
        Files.createDirectories(dir);
        try {
            long total = 0;
            byte[] head = new byte[32];
            int headLength = 0;
            try (OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (headLength < head.length) {
                        int take = Math.min(n, head.length - headLength);
                        System.arraycopy(buffer, 0, head, headLength, take);
                        headLength += take;
                    }
                    total += n;
                    if (total > maxBytes) throw new TooLarge(maxBytes);
                    out.write(buffer, 0, n);
                }
            }
            String clean = withExtension(sanitize(name), typeOf("", Arrays.copyOf(head, headLength)));
            Files.move(part, dir.resolve(clean), StandardCopyOption.ATOMIC_MOVE);
            Attachment a = get(id);
            if (a == null) throw new IOException("the stored file disappeared");
            return a;
        } catch (IOException | RuntimeException e) {
            deleteTree(dir);
            throw e;
        }
    }

    Attachment save(byte[] bytes, String name) throws IOException { return save(new ByteArrayInputStream(bytes), name); }

    /** Stores an image as PNG. */
    Attachment saveImage(BufferedImage image, String name) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        String base = sanitize(name);
        if (!base.toLowerCase(Locale.ROOT).endsWith(".png")) base = base + ".png";
        return save(out.toByteArray(), base);
    }

    /**
     * Attaches a file on disk: a copy, or the attachment itself when the file already is one (an agent passing on a path
     * it was given), so nothing is stored twice.
     */
    Attachment importFile(Path source) throws IOException {
        Path file = source.toAbsolutePath().normalize();
        if (!Files.exists(file)) throw new NoSuchFileException(file.toString(), null, "no such file");
        if (Files.isDirectory(file)) throw new IOException("it's a folder");
        Attachment existing = existing(file);
        if (existing != null) return existing;
        if (!Files.isRegularFile(file)) throw new IOException("not a regular file");
        if (Files.size(file) > maxBytes) throw new TooLarge(maxBytes);
        try (InputStream in = Files.newInputStream(file)) {
            return save(in, file.getFileName().toString());
        }
    }

    /** The attachment a path inside the store belongs to, or null. */
    private Attachment existing(Path file) {
        try {
            Path real = file.toRealPath(), realRoot = Files.isDirectory(root) ? root.toRealPath() : null;
            if (realRoot == null || !real.startsWith(realRoot) || realRoot.relativize(real).getNameCount() != 2) return null;
            Attachment a = get(realRoot.relativize(real).getName(0).toString());
            return a != null && a.name().equals(real.getFileName().toString()) ? a : null;
        } catch (IOException e) {
            return null;
        }
    }

    // ── Reading ───────────────────────────────────────────────────────────

    /** The attachment with this id, or null when the id is malformed or unknown. */
    Attachment get(String id) {
        if (!validId(id)) return null;
        Attachment cached = known.get(id);
        if (cached != null) {
            if (Files.isRegularFile(root.resolve(id).resolve(cached.name()), LinkOption.NOFOLLOW_LINKS)) return cached;
            known.remove(id);
        }
        Path file = file(id);
        if (file == null) return null;
        try {
            long size = Files.size(file);
            byte[] head;
            try (InputStream in = Files.newInputStream(file)) { head = in.readNBytes(32); }
            String name = file.getFileName().toString();
            String type = typeOf(name, head);
            String kind = kindOf(type);
            int[] dims = kind.equals("image") ? imageSize(file) : kind.equals("video") ? videoSize(file) : new int[]{0, 0};
            Attachment a = new Attachment(id, name, type, kind, size, dims[0], dims[1]);
            known.put(id, a);
            return a;
        } catch (IOException e) {
            return null;
        }
    }

    /** The stored file for an id: the one visible regular file in its folder (never a link), or null. */
    Path file(String id) {
        if (!validId(id)) return null;
        Path dir = root.resolve(id);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return null;
        try (var files = Files.list(dir)) {
            return files.filter(f -> !f.getFileName().toString().startsWith("."))
                    .filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /** Where an attachment's file is (for agents). */
    Path path(Attachment a) { return root.resolve(a.id()).resolve(a.name()); }

    /** The smallest cached thumbnail size that is at least {@code px} (1600 at most). */
    static int thumbnailSizeFor(int px) {
        for (int s : THUMB_SIZES) if (s >= px) return s;
        return THUMB_SIZES[THUMB_SIZES.length - 1];
    }

    /**
     * A JPEG thumbnail whose longer side is at most {@code requested} pixels (64 to 1600), for images and (with ffmpeg)
     * videos; null when there is none. Cached on disk.
     */
    byte[] thumbnail(String id, int requested) {
        Attachment a = get(id);
        if (a == null || !(a.image() || a.video())) return null;
        int want = Math.max(64, Math.min(1600, requested)), size = THUMB_SIZES[0];
        for (int s : THUMB_SIZES) if (s <= want) size = s;
        Path cache = root.resolve(id).resolve(".thumb-" + size + ".jpg");
        try {
            if (Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) return Files.readAllBytes(cache);
            BufferedImage source = a.image() ? readImage(path(a), size) : videoFrame(path(a), size);
            if (source == null) return null;
            byte[] jpeg = jpeg(fit(source, size), .86f);
            Path part = root.resolve(id).resolve(".thumb-" + size + "-" + newId() + ".part"); // two requests at once each write their own
            Files.write(part, jpeg);
            Files.move(part, cache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return jpeg;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Decodes an attachment's image scaled to fit {@code maxSide} (never enlarged), or null. */
    BufferedImage image(Attachment a, int maxSide) {
        if (a == null) return null;
        try {
            BufferedImage image = a.image() ? readImage(path(a), maxSide) : a.video() ? videoFrame(path(a), maxSide) : null;
            return image == null ? null : fit(image, maxSide);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Deletes attachments no message uses ({@code used} ids) whose folders are older than a day. Returns how many. */
    int cleanup(Set<String> used) { return cleanup(used, System.currentTimeMillis() - UNUSED_MILLIS); }

    int cleanup(Set<String> used, long olderThan) {
        if (!Files.isDirectory(root)) return 0;
        int removed = 0;
        try (var dirs = Files.list(root)) {
            for (Path dir : dirs.toList()) {
                String id = dir.getFileName().toString();
                if (!validId(id) || used.contains(id) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                FileTime modified = Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS);
                if (modified.toMillis() >= olderThan) continue;
                deleteTree(dir);
                known.remove(id);
                removed++;
            }
        } catch (IOException ignored) {
            // an unreadable store just keeps its files
        }
        return removed;
    }

    // ── Names and types ───────────────────────────────────────────────────

    /** A safe file name: the last path segment, no control or reserved characters, no leading dots, at most 120 characters. */
    static String sanitize(String name) {
        String s = name == null ? "" : name;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> b.appendCodePoint(c < 0x20 || c == 0x7f || ":*?\"<>|".indexOf(c) >= 0 ? '_' : c));
        s = b.toString().strip().replaceAll("^\\.+", "").replaceAll("[. ]+$", "");
        if (s.length() > 120) {
            int dot = s.lastIndexOf('.');
            String ext = dot > 0 && s.length() - dot <= 10 ? s.substring(dot) : "";
            s = s.substring(0, 120 - ext.length()).strip() + ext;
        }
        return s.isEmpty() ? "file" : s;
    }

    private static final Map<String, String> EXTENSIONS = Map.ofEntries(
            Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"), Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"), Map.entry("mp4", "video/mp4"), Map.entry("m4v", "video/mp4"), Map.entry("webm", "video/webm"),
            Map.entry("mov", "video/quicktime"), Map.entry("mkv", "video/x-matroska"), Map.entry("pdf", "application/pdf"),
            Map.entry("txt", "text/plain"), Map.entry("log", "text/plain"), Map.entry("md", "text/markdown"), Map.entry("csv", "text/csv"),
            Map.entry("json", "application/json"), Map.entry("html", "text/html"), Map.entry("htm", "text/html"), Map.entry("svg", "image/svg+xml"),
            Map.entry("zip", "application/zip"), Map.entry("gz", "application/gzip"), Map.entry("mp3", "audio/mpeg"), Map.entry("ogg", "audio/ogg"),
            Map.entry("wav", "audio/wav"));

    /** The MIME type from the first bytes when they are recognisable, else from the extension, else application/octet-stream. */
    static String typeOf(String name, byte[] head) {
        String sniffed = sniff(head);
        if (sniffed != null) {
            // The extension tells QuickTime from MP4 and WebM from Matroska where the bytes are ambiguous.
            String ext = EXTENSIONS.get(extension(name));
            if (ext != null && kindOf(ext).equals(kindOf(sniffed)) && !kindOf(ext).equals("file")) return ext;
            return sniffed;
        }
        return EXTENSIONS.getOrDefault(extension(name), "application/octet-stream");
    }

    private static String sniff(byte[] b) {
        if (b == null) return null;
        if (starts(b, 0, 0x89, 'P', 'N', 'G')) return "image/png";
        if (starts(b, 0, 0xff, 0xd8, 0xff)) return "image/jpeg";
        if (starts(b, 0, 'G', 'I', 'F', '8')) return "image/gif";
        if (starts(b, 0, 'R', 'I', 'F', 'F') && starts(b, 8, 'W', 'E', 'B', 'P')) return "image/webp";
        if (starts(b, 4, 'f', 't', 'y', 'p')) {
            if (starts(b, 8, 'a', 'v', 'i', 'f')) return "image/avif";
            if (starts(b, 8, 'h', 'e', 'i') || starts(b, 8, 'm', 'i', 'f', '1') || starts(b, 8, 'm', 's', 'f', '1')) return "image/heic";
            return starts(b, 8, 'q', 't') ? "video/quicktime" : "video/mp4";
        }
        if (starts(b, 0, 0x1a, 0x45, 0xdf, 0xa3)) return "video/webm";
        if (starts(b, 0, '%', 'P', 'D', 'F')) return "application/pdf";
        return null;
    }

    private static boolean starts(byte[] b, int at, int... expected) {
        if (b.length < at + expected.length) return false;
        for (int i = 0; i < expected.length; i++) if ((b[at + i] & 255) != expected[i]) return false;
        return true;
    }

    static String kindOf(String type) {
        return switch (type) {
            case "image/png", "image/jpeg", "image/gif", "image/webp" -> "image";
            case "video/mp4", "video/webm", "video/quicktime", "video/x-matroska" -> "video";
            default -> "file";
        };
    }

    private static String extension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** Adds the usual extension for a sniffed media type when the name has none that fits. */
    private static String withExtension(String name, String type) {
        String ext = switch (type) {
            case "image/png" -> "png";
            case "image/jpeg" -> "jpg";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            case "video/mp4" -> "mp4";
            case "video/webm" -> "webm";
            case "video/quicktime" -> "mov";
            case "application/pdf" -> "pdf";
            default -> null;
        };
        if (ext == null) return name;
        String current = EXTENSIONS.get(extension(name));
        return current != null && kindOf(current).equals(kindOf(type)) && (!kindOf(type).equals("file") || current.equals(type)) ? name : name + "." + ext;
    }

    /** "412 KB", "3.4 MB". */
    static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return Math.max(1, Math.round(bytes / 1024.0)) + " KB";
        double mb = bytes / (1024.0 * 1024);
        return (mb < 10 ? String.format(Locale.ROOT, "%.1f", mb) : String.valueOf(Math.round(mb))) + " MB";
    }

    /** One line about a file for agents: "/abs/path (image/png, 1920×1080, 412 KB)". */
    String describe(Attachment a) {
        return path(a) + " (" + a.type() + (a.w() > 0 && a.h() > 0 ? ", " + a.w() + "×" + a.h() : "") + ", " + size(a.size()) + ")";
    }

    // ── ATTACH lines ──────────────────────────────────────────────────────

    private static final Pattern ATTACH = Pattern.compile("^\\s*(?:[-*+>]\\s+|\\d{1,2}[.)]\\s+)?(?:\\*\\*|__)?`?ATTACH(?:\\*\\*|__)?\\s*:\\s*(?:\\*\\*|__)?\\s*(.*?)\\s*$");

    /**
     * Takes {@code ATTACH: <path>} lines out of text an agent posted and attaches each file (paths absolute, {@code ~/…}
     * or relative to {@code workDir}). Tolerates list markers, bold and backticks; lines inside code fences are left
     * alone. A file that can't be attached becomes a note at the end of the text instead.
     */
    Shared extract(String text, Path workDir) {
        if (text == null) return new Shared("", List.of());
        if (!text.contains("ATTACH")) return new Shared(text, List.of());
        StringBuilder kept = new StringBuilder();
        List<Attachment> files = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Map<Path, Attachment> seen = new HashMap<>();
        boolean code = false, changed = false;
        for (String line : text.split("\\R", -1)) {
            if (line.strip().startsWith("```")) code = !code;
            Matcher m = code ? null : ATTACH.matcher(line);
            if (m == null || !m.matches()) {
                kept.append(line).append('\n');
                continue;
            }
            changed = true;
            String raw = cleanPath(m.group(1));
            if (raw.isEmpty()) continue;
            if (files.size() >= MAX_PER_MESSAGE) {
                notes.add("Couldn't attach " + raw + ": at most " + MAX_PER_MESSAGE + " files per message.");
                continue;
            }
            try {
                Path source = resolve(raw, workDir);
                Path real = Files.exists(source) ? source.toRealPath() : source;
                // The same file named twice (relative and absolute, say) is attached once.
                Attachment a = seen.containsKey(real) ? seen.get(real) : importFile(source);
                seen.put(real, a);
                if (!files.contains(a)) files.add(a);
            } catch (TooLarge e) {
                notes.add("Couldn't attach " + raw + ": it's " + e.getMessage() + ".");
            } catch (NoSuchFileException e) {
                notes.add("Couldn't attach " + raw + ": no such file.");
            } catch (IOException | InvalidPathException e) {
                notes.add("Couldn't attach " + raw + ": " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + ".");
            }
        }
        if (!changed) return new Shared(text, List.of());
        String out = kept.toString().replaceAll("\\s+$", "");
        if (!notes.isEmpty()) out = (out.isEmpty() ? "" : out + "\n\n") + String.join("\n", notes);
        return new Shared(out, List.copyOf(files));
    }

    private static String cleanPath(String raw) {
        String s = raw.strip();
        boolean again = true;
        while (again && !s.isEmpty()) {
            again = false;
            for (String wrap : new String[]{"**", "__", "`", "\"", "'"}) {
                if (s.endsWith(wrap)) { s = s.substring(0, s.length() - wrap.length()).strip(); again = true; }
                if (s.startsWith(wrap)) { s = s.substring(wrap.length()).strip(); again = true; }
            }
            if (s.startsWith("<") && s.endsWith(">")) { s = s.substring(1, s.length() - 1).strip(); again = true; }
        }
        if (s.startsWith("file://")) s = s.substring(7);
        return s;
    }

    private static Path resolve(String raw, Path workDir) {
        if (raw.equals("~") || raw.startsWith("~/")) return Path.of(System.getProperty("user.home")).resolve(raw.length() > 2 ? raw.substring(2) : "").normalize();
        Path p = Path.of(raw);
        if (p.isAbsolute() || workDir == null) return p.toAbsolutePath().normalize();
        return workDir.resolve(p).normalize();
    }

    // ── Images ────────────────────────────────────────────────────────────

    /** Width and height from the image header, without decoding (WebP read by hand; ImageIO has no WebP reader). */
    static int[] imageSize(Path file) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? Collections.emptyIterator() : ImageIO.getImageReaders(in);
            if (readers.hasNext()) {
                ImageReader reader = readers.next();
                try {
                    reader.setInput(in);
                    return new int[]{reader.getWidth(0), reader.getHeight(0)};
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // fall through to WebP
        }
        try (InputStream in = Files.newInputStream(file)) {
            int[] webp = webpSize(in.readNBytes(30));
            if (webp != null) return webp;
        } catch (IOException ignored) {
            // unknown size
        }
        return new int[]{0, 0};
    }

    static int[] webpSize(byte[] b) {
        if (b.length < 30 || !starts(b, 0, 'R', 'I', 'F', 'F') || !starts(b, 8, 'W', 'E', 'B', 'P')) return null;
        if (starts(b, 12, 'V', 'P', '8', ' ')) return new int[]{((b[26] & 255) | (b[27] & 255) << 8) & 0x3fff, ((b[28] & 255) | (b[29] & 255) << 8) & 0x3fff};
        if (starts(b, 12, 'V', 'P', '8', 'L')) {
            int b0 = b[21] & 255, b1 = b[22] & 255, b2 = b[23] & 255, b3 = b[24] & 255;
            return new int[]{1 + (((b1 & 0x3f) << 8) | b0), 1 + (((b3 & 0xf) << 10) | (b2 << 2) | ((b1 & 0xc0) >> 6))};
        }
        if (starts(b, 12, 'V', 'P', '8', 'X'))
            return new int[]{1 + ((b[24] & 255) | (b[25] & 255) << 8 | (b[26] & 255) << 16), 1 + ((b[27] & 255) | (b[28] & 255) << 8 | (b[29] & 255) << 16)};
        return null;
    }

    private static int[] videoSize(Path file) {
        byte[] out = run(List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=s=x:p=0", file.toString()), 8, 1000);
        if (out != null) {
            Matcher m = Pattern.compile("(\\d+)x(\\d+)").matcher(new String(out, StandardCharsets.UTF_8));
            if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        }
        return new int[]{0, 0};
    }

    /**
     * Decodes an image, subsampling very large ones while reading so the result is never much bigger than {@code maxSide}.
     * Formats ImageIO can't read (WebP) are decoded with ffmpeg when it is installed.
     */
    static BufferedImage readImage(Path file, int maxSide) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? Collections.emptyIterator() : ImageIO.getImageReaders(in);
            if (readers.hasNext()) {
                ImageReader reader = readers.next();
                try {
                    reader.setInput(in);
                    int w = reader.getWidth(0), h = reader.getHeight(0);
                    ImageReadParam param = reader.getDefaultReadParam();
                    int step = Math.max(1, Math.max(w, h) / Math.max(1, maxSide * 2));
                    if (step > 1) param.setSourceSubsampling(step, step, 0, 0);
                    return reader.read(0, param);
                } finally {
                    reader.dispose();
                }
            }
        }
        byte[] png = run(List.of("ffmpeg", "-loglevel", "error", "-i", file.toString(), "-frames:v", "1",
                "-vf", "scale='min(" + maxSide + ",iw)':'min(" + maxSide + ",ih)':force_original_aspect_ratio=decrease", "-f", "image2pipe", "-c:v", "png", "pipe:1"), 20, 64L << 20);
        return png == null ? null : ImageIO.read(new ByteArrayInputStream(png));
    }

    private static BufferedImage videoFrame(Path file, int maxSide) throws IOException {
        byte[] png = run(List.of("ffmpeg", "-loglevel", "error", "-i", file.toString(), "-frames:v", "1",
                "-vf", "scale='min(" + maxSide + ",iw)':'min(" + maxSide + ",ih)':force_original_aspect_ratio=decrease", "-f", "image2pipe", "-c:v", "png", "pipe:1"), 20, 64L << 20);
        return png == null ? null : ImageIO.read(new ByteArrayInputStream(png));
    }

    /** Scales to fit {@code maxSide} (never up) in halving steps, so large screenshots stay sharp. */
    static BufferedImage fit(BufferedImage image, int maxSide) {
        int w = image.getWidth(), h = image.getHeight();
        double scale = Math.min(1, maxSide / (double) Math.max(w, h));
        int tw = Math.max(1, (int) Math.round(w * scale)), th = Math.max(1, (int) Math.round(h * scale));
        BufferedImage current = image;
        if (image.getType() != BufferedImage.TYPE_INT_ARGB) {
            current = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = current.createGraphics();
            g.drawImage(image, 0, 0, null);
            g.dispose();
        }
        if (tw == w && th == h) return current;
        int cw = w, ch = h;
        do {
            cw = Math.max(tw, cw / 2);
            ch = Math.max(th, ch / 2);
            BufferedImage next = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = next.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(current, 0, 0, cw, ch, null);
            g.dispose();
            current = next;
        } while (cw != tw || ch != th);
        return current;
    }

    /** JPEG bytes; transparency is flattened onto the chat's dark grey. */
    static byte[] jpeg(BufferedImage image, float quality) throws IOException {
        BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        g.setColor(new Color(0x161616));
        g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
        g.drawImage(image, 0, 0, null);
        g.dispose();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(rgb, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /** Runs a tool and returns its standard output, or null when it is missing, fails, times out or prints too much. */
    static byte[] run(List<String> command, long timeoutSeconds, long maxOutput) {
        Process p;
        try {
            p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return null;
        }
        Thread watchdog = Thread.ofVirtual().start(() -> {
            try {
                if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException ignored) {
                // finished first
            }
        });
        try {
            p.getOutputStream().close();
            byte[] out;
            try (InputStream in = p.getInputStream()) { out = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxOutput + 1)); }
            if (out.length > maxOutput) { p.destroyForcibly(); return null; }
            return p.waitFor() == 0 ? out : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            return null;
        } finally {
            watchdog.interrupt();
        }
    }

    static void deleteTree(Path dir) {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // best effort
        }
    }
}
