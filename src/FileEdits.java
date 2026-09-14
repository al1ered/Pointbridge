import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Saving project files from the phone (REMOTE.md, Editing): content hashes for conflict checks, what a file's line
 * endings are, and atomic writes that keep the file's permissions.
 */
final class FileEdits {
    /** Files over this are neither hashed for saving nor written. */
    static final int MAX_BYTES = 4_000_000;
    private static final byte[] BOM = {(byte) 0xef, (byte) 0xbb, (byte) 0xbf};

    /** Runs between writing the temporary file and moving it over the target; tests make it throw. */
    interface BeforeMove { void run(Path temp) throws IOException; }

    private FileEdits() {}

    static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    /** The SHA-256 of a file's bytes, streamed. */
    static String sha256(Path file) throws IOException {
        MessageDigest digest = digest();
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(file)) {
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "\r\n" when more lines end with CRLF than with a bare LF, else "\n". */
    static String lineEnding(String text) {
        int crlf = 0, lf = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != '\n') continue;
            if (i > 0 && text.charAt(i - 1) == '\r') crlf++; else lf++;
        }
        return crlf > lf ? "\r\n" : "\n";
    }

    static boolean hasBom(byte[] bytes) {
        return bytes.length >= 3 && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2];
    }

    /** The bytes to write for {@code text}: UTF-8, behind a byte order mark when the file had one. */
    static byte[] encode(String text, boolean bom) {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        if (!bom) return body;
        byte[] out = new byte[body.length + 3];
        System.arraycopy(BOM, 0, out, 0, 3);
        System.arraycopy(body, 0, out, 3, body.length);
        return out;
    }

    static void writeAtomically(Path file, byte[] bytes) throws IOException { writeAtomically(file, bytes, null); }

    /**
     * Writes {@code bytes} to a temporary file beside {@code file}, copies the old file's permissions onto it and moves it
     * into place, so the file is either the old content or the new, never half written. A symbolic link is written
     * through to its target. The temporary file is removed when anything fails.
     */
    static void writeAtomically(Path file, byte[] bytes, BeforeMove beforeMove) throws IOException {
        Path target = Files.isSymbolicLink(file) ? file.toRealPath() : file;
        Path dir = target.toAbsolutePath().getParent();
        Path temp = dir.resolve("." + target.getFileName() + ".pointbridge-" + Long.toHexString(System.nanoTime()) + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            if (Files.exists(target)) {
                try { Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target)); } catch (UnsupportedOperationException | IOException ignored) { }
            }
            if (beforeMove != null) beforeMove.run(temp);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
