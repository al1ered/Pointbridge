import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * QR codes for short text, such as the phone pairing link: byte mode, error correction level M,
 * versions 1–10 (up to 213 UTF-8 bytes). Follows ISO/IEC 18004: Reed–Solomon codewords split into
 * blocks and interleaved, function patterns, and the mask with the lowest penalty score.
 */
final class QrCode {
    static final int MIN_VERSION = 1, MAX_VERSION = 10;

    /** Error correction codewords per block and number of blocks at level M, by version. */
    private static final int[] ECC_PER_BLOCK = {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[] BLOCKS = {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5};
    /** Format information for level M is 00 in its two ECC bits. */
    private static final int FORMAT_M = 0;

    final int version, size, mask;
    private final boolean[][] modules;
    private final boolean[][] function;

    private QrCode(int version) {
        this.version = version;
        this.size = version * 4 + 17;
        this.modules = new boolean[size][size];
        this.function = new boolean[size][size];
        this.mask = 0;
    }

    private QrCode(QrCode built, int mask) {
        this.version = built.version;
        this.size = built.size;
        this.modules = built.modules;
        this.function = built.function;
        this.mask = mask;
    }

    /** True for a dark module; {@code x} is the column and {@code y} the row, both 0 … size − 1. */
    boolean dark(int x, int y) { return x >= 0 && y >= 0 && x < size && y < size && modules[y][x]; }

    static QrCode encode(String text) { return encode(text.getBytes(StandardCharsets.UTF_8), -1); }

    /** Encodes {@code data} in the smallest version that holds it; {@code forcedMask} 0–7 skips the penalty search (tests). */
    static QrCode encode(byte[] data, int forcedMask) {
        int version = MIN_VERSION;
        while (bitsNeeded(data.length, version) > dataCodewords(version) * 8) {
            if (++version > MAX_VERSION) throw new IllegalArgumentException("Too long for a QR code: " + data.length + " bytes");
        }
        // Mode, count, payload, terminator, then padding bytes up to the data capacity.
        int capacity = dataCodewords(version) * 8;
        BitBuffer bits = new BitBuffer();
        bits.append(0b0100, 4);
        bits.append(data.length, countBits(version));
        for (byte b : data) bits.append(b & 255, 8);
        bits.append(0, Math.min(4, capacity - bits.length));
        bits.append(0, (8 - bits.length % 8) % 8);
        for (int pad = 0xEC; bits.length < capacity; pad ^= 0xEC ^ 0x11) bits.append(pad, 8);
        byte[] codewords = new byte[capacity / 8];
        for (int i = 0; i < bits.length; i++) codewords[i >>> 3] |= (byte) (bits.get(i) << (7 - (i & 7)));

        QrCode qr = new QrCode(version);
        qr.drawFunctionPatterns();
        qr.drawCodewords(interleave(version, codewords));

        int best = forcedMask;
        if (best < 0) {
            long lowest = Long.MAX_VALUE;
            for (int m = 0; m < 8; m++) {
                qr.applyMask(m);
                qr.drawFormatBits(m);
                long penalty = qr.penalty();
                if (penalty < lowest) { lowest = penalty; best = m; }
                qr.applyMask(m); // XOR again to undo
            }
        }
        qr.applyMask(best);
        qr.drawFormatBits(best);
        return new QrCode(qr, best);
    }

    // ── Capacity ──────────────────────────────────────────────────────────

    static int countBits(int version) { return version <= 9 ? 8 : 16; }

    static int bitsNeeded(int bytes, int version) { return 4 + countBits(version) + bytes * 8; }

    /** Modules left for data and error correction once the function patterns are placed. */
    static int rawDataModules(int version) {
        int result = (16 * version + 128) * version + 64;
        if (version >= 2) {
            int align = version / 7 + 2;
            result -= (25 * align - 10) * align - 55;
            if (version >= 7) result -= 36;
        }
        return result;
    }

    static int dataCodewords(int version) {
        return rawDataModules(version) / 8 - ECC_PER_BLOCK[version] * BLOCKS[version];
    }

    // ── Error correction ──────────────────────────────────────────────────

    private static byte[] interleave(int version, byte[] data) {
        int blocks = BLOCKS[version], eccLen = ECC_PER_BLOCK[version];
        int raw = rawDataModules(version) / 8;
        int shortBlocks = blocks - raw % blocks, shortLen = raw / blocks;
        byte[] divisor = reedSolomonDivisor(eccLen);
        byte[][] parts = new byte[blocks][];
        byte[][] ecc = new byte[blocks][];
        for (int i = 0, offset = 0; i < blocks; i++) {
            int len = shortLen - eccLen + (i < shortBlocks ? 0 : 1);
            parts[i] = Arrays.copyOfRange(data, offset, offset + len);
            ecc[i] = reedSolomonRemainder(parts[i], divisor);
            offset += len;
        }
        byte[] out = new byte[raw];
        int k = 0;
        for (int i = 0; i < shortLen - eccLen + 1; i++)
            for (int j = 0; j < blocks; j++) if (i < parts[j].length) out[k++] = parts[j][i];
        for (int i = 0; i < eccLen; i++)
            for (int j = 0; j < blocks; j++) out[k++] = ecc[j][i];
        return out;
    }

    static byte[] reedSolomonDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = (byte) gfMultiply(result[j] & 255, root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = gfMultiply(root, 2);
        }
        return result;
    }

    static byte[] reedSolomonRemainder(byte[] data, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (byte b : data) {
            int factor = (b ^ result[0]) & 255;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) result[i] ^= (byte) gfMultiply(divisor[i] & 255, factor);
        }
        return result;
    }

    /** Multiplication in GF(2⁸) modulo x⁸ + x⁴ + x³ + x² + 1. */
    static int gfMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z & 255;
    }

    // ── Function patterns ─────────────────────────────────────────────────

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        finder(3, 3);
        finder(size - 4, 3);
        finder(3, size - 4);
        int[] align = alignmentPositions(version);
        for (int i = 0; i < align.length; i++)
            for (int j = 0; j < align.length; j++) {
                boolean corner = (i == 0 && j == 0) || (i == 0 && j == align.length - 1) || (i == align.length - 1 && j == 0);
                if (!corner) alignment(align[i], align[j]);
            }
        drawFormatBits(0); // reserves the format areas; rewritten once the mask is chosen
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            int bits = version << 12 | rem;
            for (int i = 0; i < 18; i++) {
                boolean bit = ((bits >>> i) & 1) != 0;
                int a = size - 11 + i % 3, b = i / 3;
                set(a, b, bit);
                set(b, a, bit);
            }
        }
    }

    static int[] alignmentPositions(int version) {
        if (version == 1) return new int[0];
        int count = version / 7 + 2;
        int step = (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2;
        int[] result = new int[count];
        result[0] = 6;
        for (int i = count - 1, pos = version * 4 + 17 - 7; i >= 1; i--, pos -= step) result[i] = pos;
        return result;
    }

    private void finder(int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++)
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy)), x = cx + dx, y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) set(x, y, dist != 2 && dist != 4);
            }
    }

    private void alignment(int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++)
            for (int dx = -2; dx <= 2; dx++) set(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
    }

    private void drawFormatBits(int mask) {
        int data = FORMAT_M << 3 | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(8, i, bit(bits, i));
        set(8, 7, bit(bits, 6));
        set(8, 8, bit(bits, 7));
        set(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) set(14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) set(size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) set(8, size - 15 + i, bit(bits, i));
        set(8, size - 8, true); // the dark module
    }

    private static boolean bit(int value, int index) { return ((value >>> index) & 1) != 0; }

    private void set(int x, int y, boolean dark) {
        modules[y][x] = dark;
        function[y][x] = true;
    }

    // ── Data and masks ────────────────────────────────────────────────────

    private void drawCodewords(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5; // skip the vertical timing column
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!function[y][x] && i < data.length * 8) {
                        modules[y][x] = ((data[i >>> 3] >>> (7 - (i & 7))) & 1) != 0;
                        i++;
                    }
                }
            }
        }
    }

    private void applyMask(int mask) {
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++) {
                boolean invert = switch (mask) {
                    case 0 -> (x + y) % 2 == 0;
                    case 1 -> y % 2 == 0;
                    case 2 -> x % 3 == 0;
                    case 3 -> (x + y) % 3 == 0;
                    case 4 -> (x / 3 + y / 2) % 2 == 0;
                    case 5 -> x * y % 2 + x * y % 3 == 0;
                    case 6 -> (x * y % 2 + x * y % 3) % 2 == 0;
                    default -> ((x + y) % 2 + x * y % 3) % 2 == 0;
                };
                if (invert && !function[y][x]) modules[y][x] = !modules[y][x];
            }
    }

    /** The standard penalty: long runs, 2×2 blocks, finder-like patterns and dark/light imbalance. */
    long penalty() {
        long score = 0;
        for (int line = 0; line < size; line++) {
            score += linePenalty(line, true) + linePenalty(line, false);
        }
        int dark = 0;
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++) {
                if (modules[y][x]) dark++;
                if (x + 1 < size && y + 1 < size) {
                    boolean c = modules[y][x];
                    if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) score += 3;
                }
            }
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        return score + Math.max(0, k) * 10L;
    }

    private long linePenalty(int line, boolean row) {
        long score = 0;
        int run = 0;
        boolean previous = false;
        for (int i = 0; i < size; i++) {
            boolean c = row ? modules[line][i] : modules[i][line];
            if (i > 0 && c == previous) {
                run++;
                if (run == 5) score += 3;
                else if (run > 5) score++;
            } else {
                run = 1;
                previous = c;
            }
        }
        // 1:1:3:1:1 finder look-alikes with four light modules on either side (outside the symbol counts as light).
        for (int i = -4; i + 7 <= size + 4; i++) {
            if (at(line, i, row) && !at(line, i + 1, row) && at(line, i + 2, row) && at(line, i + 3, row) && at(line, i + 4, row)
                    && !at(line, i + 5, row) && at(line, i + 6, row)) {
                boolean lightBefore = true, lightAfter = true;
                for (int j = 1; j <= 4; j++) {
                    if (at(line, i - j, row)) lightBefore = false;
                    if (at(line, i + 6 + j, row)) lightAfter = false;
                }
                if (lightBefore) score += 40;
                if (lightAfter) score += 40;
            }
        }
        return score;
    }

    private boolean at(int line, int i, boolean row) {
        if (i < 0 || i >= size) return false;
        return row ? modules[line][i] : modules[i][line];
    }

    private static final class BitBuffer {
        private byte[] bits = new byte[256];
        int length;

        void append(int value, int count) {
            for (int i = count - 1; i >= 0; i--) {
                if (length == bits.length) bits = Arrays.copyOf(bits, bits.length * 2);
                bits[length++] = (byte) ((value >>> i) & 1);
            }
        }

        int get(int index) { return bits[index]; }
    }
}
