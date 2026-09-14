import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Fans one H.264 capture out to every phone watching (REMOTE.md, Screen). Access units arrive whole (the capture
 * helper frames them); the relay keeps the latest SPS and PPS and the frames since the last IDR, so a phone that joins
 * mid-stream first gets SPS, PPS, that IDR and the frames after it, and decodes at once. Each viewer has a bounded
 * backlog: one that falls more than {@link #BACKLOG_UNITS} frames behind drops what it has queued and picks up again
 * at the next IDR instead of lagging further.
 */
final class ScreenRelay {
    /** About two seconds at 30 fps. */
    static final int BACKLOG_UNITS = 60;
    /** The frames kept since the last IDR, for phones that join: a capped GOP (the encoder sends an IDR every second). */
    static final int GOP_UNITS = 150, GOP_BYTES = 24 * 1024 * 1024;
    static final int NAL_SLICE = 1, NAL_IDR = 5, NAL_SEI = 6, NAL_SPS = 7, NAL_PPS = 8, NAL_AUD = 9;
    private static final byte[] START = {0, 0, 0, 1};
    private static final byte[] AUD = {0, 0, 0, 1, 9, (byte) 0xF0};

    /** One phone's queue of access units. */
    static final class Viewer {
        private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
        private boolean started, closed;
        /** Frames dropped because this viewer fell behind (for tests and the status line). */
        int skipped;

        /** The next access unit, waiting up to {@code timeoutMs}; null on timeout or once closed and drained. */
        synchronized byte[] take(long timeoutMs) throws InterruptedException {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (queue.isEmpty() && !closed) {
                long left = until - System.nanoTime();
                if (left <= 0) return null;
                TimeUnit.NANOSECONDS.timedWait(this, left);
            }
            return queue.pollFirst();
        }

        synchronized boolean closed() { return closed && queue.isEmpty(); }

        synchronized int queued() { return queue.size(); }

        synchronized boolean started() { return started; }

        private synchronized void offer(byte[] unit) { queue.addLast(unit); notifyAll(); }

        private synchronized void close() { closed = true; notifyAll(); }
    }

    private byte[] sps, pps;
    private final List<byte[]> gop = new ArrayList<>();
    private int gopBytes;
    private final List<Viewer> viewers = new CopyOnWriteArrayList<>();
    private long units;

    /** A new viewer, already holding the current GOP when there is one. */
    synchronized Viewer join() {
        Viewer v = new Viewer();
        if (sps != null && pps != null && !gop.isEmpty()) start(v);
        viewers.add(v);
        return v;
    }

    void leave(Viewer v) {
        viewers.remove(v);
        v.close();
    }

    /** Ends every viewer's stream (the capture stopped). Viewers drain what they have, then see null. */
    synchronized void closeAll() {
        for (Viewer v : viewers) v.close();
        viewers.clear();
        sps = pps = null;
        gop.clear();
        gopBytes = 0;
    }

    int viewers() { return viewers.size(); }

    /** Access units relayed so far. */
    synchronized long units() { return units; }

    /** Whether a phone joining now would get a picture straight away. */
    synchronized boolean hasPicture() { return sps != null && pps != null && !gop.isEmpty(); }

    /** Takes one whole access unit (Annex-B) from the capture and hands it to every viewer. */
    synchronized void accept(byte[] au) {
        List<int[]> nals = nals(au);
        if (nals.isEmpty()) return;
        boolean idr = false;
        for (int[] n : nals) {
            int type = au[n[0]] & 0x1f;
            if (type == NAL_SPS) sps = copy(au, n);
            else if (type == NAL_PPS) pps = copy(au, n);
            else if (type == NAL_IDR) idr = true;
        }
        byte[] unit = normalised(au, nals);
        units++;
        if (idr) { gop.clear(); gopBytes = 0; }
        if (idr || !gop.isEmpty()) {
            if (gop.size() >= GOP_UNITS || gopBytes + unit.length > GOP_BYTES) { gop.clear(); gopBytes = 0; } // no IDR for too long: wait for one
            else { gop.add(unit); gopBytes += unit.length; }
        }
        for (Viewer v : viewers) {
            synchronized (v) {
                if (v.closed) continue;
                if (!v.started) {
                    if (idr && sps != null && pps != null) { v.started = true; v.offer(withConfig(unit)); }
                } else if (v.queue.size() >= BACKLOG_UNITS) {
                    // Too far behind: drop the backlog and resume at the next IDR, which carries SPS and PPS again.
                    v.skipped += v.queue.size();
                    v.queue.clear();
                    v.started = false;
                    if (idr && sps != null && pps != null) { v.started = true; v.offer(withConfig(unit)); }
                } else v.offer(unit);
            }
        }
    }

    private void start(Viewer v) {
        v.started = true;
        v.offer(withConfig(gop.getFirst()));
        for (int i = 1; i < gop.size(); i++) v.offer(gop.get(i));
    }

    /** The unit with SPS and PPS right after its delimiter, unless it carries both already. */
    private byte[] withConfig(byte[] unit) {
        boolean hasSps = false, hasPps = false;
        for (int[] n : nals(unit)) {
            int type = unit[n[0]] & 0x1f;
            hasSps |= type == NAL_SPS;
            hasPps |= type == NAL_PPS;
        }
        if (hasSps && hasPps) return unit;
        ByteArrayOutputStream out = new ByteArrayOutputStream(unit.length + sps.length + pps.length + 8);
        out.writeBytes(AUD);
        out.writeBytes(START);
        out.writeBytes(sps);
        out.writeBytes(START);
        out.writeBytes(pps);
        List<int[]> nals = nals(unit);
        for (int[] n : nals) {
            int type = unit[n[0]] & 0x1f;
            if (type == NAL_AUD || type == NAL_SPS || type == NAL_PPS) continue;
            out.writeBytes(START);
            out.write(unit, n[0], n[1] - n[0]);
        }
        return out.toByteArray();
    }

    /** Four-byte start codes throughout and an access unit delimiter first, as REMOTE.md promises. */
    private static byte[] normalised(byte[] au, List<int[]> nals) {
        boolean audFirst = (au[nals.getFirst()[0]] & 0x1f) == NAL_AUD;
        boolean fourByte = true;
        for (int[] n : nals) if (n[0] < 4 || au[n[0] - 4] != 0) { fourByte = false; break; }
        if (audFirst && fourByte && nals.getFirst()[0] == 4) return au;
        ByteArrayOutputStream out = new ByteArrayOutputStream(au.length + 8);
        if (!audFirst) out.writeBytes(AUD);
        for (int[] n : nals) {
            out.writeBytes(START);
            out.write(au, n[0], n[1] - n[0]);
        }
        return out.toByteArray();
    }

    /**
     * The NAL units in an Annex-B buffer as {start, end} offsets of each payload (after its start code, before the
     * next one; trailing zero bytes belong to the next start code).
     */
    static List<int[]> nals(byte[] b) {
        List<int[]> out = new ArrayList<>();
        int n = b.length, start = -1;
        int i = 0;
        while (i + 2 < n) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                if (start >= 0) {
                    int end = i;
                    while (end > start && b[end - 1] == 0) end--;
                    if (end > start) out.add(new int[]{start, end});
                }
                start = i + 3;
                i += 3;
            } else i++;
        }
        if (start >= 0 && start < n) out.add(new int[]{start, n});
        return out;
    }

    private static byte[] copy(byte[] b, int[] range) {
        byte[] out = new byte[range[1] - range[0]];
        System.arraycopy(b, range[0], out, 0, out.length);
        return out;
    }
}
