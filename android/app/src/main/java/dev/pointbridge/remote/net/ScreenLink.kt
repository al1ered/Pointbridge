package dev.pointbridge.remote.net

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Splits an H.264 Annex-B byte stream into NAL units and groups them into access units (one per frame).
 * A new access unit starts at a delimiter, at parameter sets or SEI after a slice, or at a slice whose first
 * macroblock is 0 after another slice, so streams without delimiters split too.
 */
class AnnexB(private val onUnit: (AccessUnit) -> Unit) {
    class AccessUnit(val nals: List<ByteArray>) {
        val types: List<Int> get() = nals.map { it.firstOrNull()?.toInt()?.and(0x1f) ?: 0 }
        val idr: Boolean get() = 5 in types
        /** The unit as Annex-B bytes, each NAL behind a 4-byte start code. */
        fun bytes(): ByteArray {
            val out = ByteArrayOutputStream(nals.sumOf { it.size + 4 })
            for (n in nals) { out.write(START); out.write(n) }
            return out.toByteArray()
        }
    }

    private var buffer = ByteArray(1 shl 20)
    private var length = 0
    private val current = ArrayList<ByteArray>()
    private var sawSlice = false

    fun feed(data: ByteArray, count: Int = data.size) {
        if (length + count > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, length + count))
        System.arraycopy(data, 0, buffer, length, count)
        length += count
        var start = startCode(0) ?: run { if (length > 4) keepTail(4); return }
        while (true) {
            val next = startCode(start.second) ?: break
            nal(buffer.copyOfRange(start.second, next.first))
            start = next
        }
        // Keep the unfinished NAL (from its start code) for the next chunk.
        keepTail(length - start.first)
    }

    /** Emits whatever is buffered as the last unit (end of stream). */
    fun finish() {
        startCode(0)?.let { if (length > it.second) nal(buffer.copyOfRange(it.second, length)) }
        length = 0
        flushUnit()
    }

    private fun keepTail(tail: Int) {
        System.arraycopy(buffer, length - tail, buffer, 0, tail)
        length = tail
    }

    /** The next start code at or after [from]: (index of its first byte, index after it). */
    private fun startCode(from: Int): Pair<Int, Int>? {
        var i = from
        while (i + 2 < length) {
            if (buffer[i + 2].toInt() > 1) { i += 3; continue }
            if (buffer[i].toInt() == 0 && buffer[i + 1].toInt() == 0 && buffer[i + 2].toInt() == 1) {
                val begin = if (i > 0 && buffer[i - 1].toInt() == 0) i - 1 else i
                return begin to i + 3
            }
            i++
        }
        return null
    }

    private fun nal(nal: ByteArray) {
        // Trailing zero bytes belong to the next start code.
        var end = nal.size
        while (end > 0 && nal[end - 1].toInt() == 0) end--
        if (end == 0) return
        val unit = if (end == nal.size) nal else nal.copyOf(end)
        val type = unit[0].toInt() and 0x1f
        val slice = type == 1 || type == 5
        val boundary = when {
            type == 9 -> true
            (type == 7 || type == 8 || type == 6) && sawSlice -> true
            slice && sawSlice && unit.size > 1 && (unit[1].toInt() and 0x80) != 0 -> true
            else -> false
        }
        if (boundary) flushUnit()
        current += unit
        if (slice) sawSlice = true
    }

    private fun flushUnit() {
        if (current.isNotEmpty()) onUnit(AccessUnit(current.toList()))
        current.clear()
        sawSlice = false
    }

    companion object {
        private val START = byteArrayOf(0, 0, 0, 1)
    }
}

/** What the viewer shows in its corner, refreshed about once a second. */
data class ScreenStats(val megabits: Float, val fps: Int, val decodeMs: Int)

/**
 * The PC's screen: reads `/v1/screen/stream` and decodes it onto [surface] as frames arrive, favouring the newest
 * frame over smoothness. Reconnects until [stop].
 */
class ScreenStream(
    private val remote: Remote,
    private val surface: Surface,
    /** The stream request's query (`quality=medium&fps=30`), or null for the PC's default. */
    private val query: String?,
    private val onSize: (Int, Int) -> Unit,
    private val onStats: (ScreenStats) -> Unit,
    private val onState: (playing: Boolean, error: String?) -> Unit,
) {
    private val running = AtomicBoolean(true)
    @Volatile private var connection: java.net.HttpURLConnection? = null
    private val thread = Thread(::run, "screen-stream").apply { isDaemon = true }

    fun start() = thread.start()

    fun stop() {
        running.set(false)
        runCatching { connection?.disconnect() }
        thread.interrupt()
    }

    /** Waits up to [ms] for a stopped stream's thread to finish. */
    fun join(ms: Long) {
        if (thread.isAlive) runCatching { thread.join(ms) }
    }

    private fun run() {
        var attempt = 0
        while (running.get()) {
            try {
                session()
                attempt = 0
            } catch (e: Exception) {
                if (!running.get()) break
                onState(false, if (e is HttpError || e is Unauthorized) e.message else Remote.describe(e))
                attempt++
            }
            if (!running.get()) break
            try { Thread.sleep(listOf(500L, 1000L, 2000L, 4000L)[minOf(attempt, 3)]) } catch (_: InterruptedException) { break }
        }
    }

    private fun session() {
        val http = remote.connection() ?: throw java.io.IOException("Not paired")
        val conn = http.open("/v1/screen/stream" + (if (query != null) "?$query" else ""), connectTimeout = 5000, readTimeout = 10000)
        connection = conn
        var codec: MediaCodec? = null
        var drain: Thread? = null
        try {
            val code = conn.responseCode
            if (code == 401) throw Unauthorized()
            if (code != 200) {
                val text = conn.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
                val error = runCatching { JSONObject(text).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                throw HttpError(code, error ?: if (code == 403) "Screen sharing is off on the PC." else "The PC answered $code")
            }
            val width = conn.getHeaderField("X-Screen-Width")?.toIntOrNull() ?: 1920
            val height = conn.getHeaderField("X-Screen-Height")?.toIntOrNull() ?: 1080
            // The PC says what it sends; an older one sends its default.
            val max = conn.getHeaderField("X-Stream-Max")?.toIntOrNull() ?: 1920
            val scale = minOf(1f, max / maxOf(width, height).toFloat())
            var waitingForIdr = true
            var bytes = 0L
            var frames = 0
            var decodeNanos = 0L
            var windowStart = System.nanoTime()
            val pending = java.util.concurrent.ConcurrentHashMap<Long, Long>()
            val rendered = java.util.concurrent.atomic.AtomicInteger()
            val decodeTotal = java.util.concurrent.atomic.AtomicLong()

            val splitter = AnnexB { unit ->
                val c = codec
                if (c == null) {
                    // Configure from the first unit that carries parameter sets and a keyframe.
                    val sps = unit.nals.firstOrNull { (it[0].toInt() and 0x1f) == 7 }
                    val pps = unit.nals.firstOrNull { (it[0].toInt() and 0x1f) == 8 }
                    if (sps == null || pps == null || !unit.idr) return@AnnexB
                    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, (width * scale).toInt().coerceAtLeast(16), (height * scale).toInt().coerceAtLeast(16))
                    format.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + sps))
                    format.setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + pps))
                    if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    format.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    val created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    created.configure(format, surface, null, 0)
                    created.start()
                    codec = created
                    drain = Thread({ drainLoop(created, pending, rendered, decodeTotal) }, "screen-decode").apply { isDaemon = true; start() }
                    onState(true, null)
                }
                val decoder = codec ?: return@AnnexB
                if (waitingForIdr && !unit.idr) return@AnnexB
                val index = decoder.dequeueInputBuffer(20_000)
                if (index < 0) {
                    // The decoder is behind: drop frames until the next keyframe rather than lag further.
                    waitingForIdr = true
                    return@AnnexB
                }
                waitingForIdr = false
                val data = unit.bytes()
                val input = decoder.getInputBuffer(index) ?: return@AnnexB
                input.clear()
                input.put(data, 0, minOf(data.size, input.remaining()))
                val pts = System.nanoTime() / 1000
                pending[pts] = System.nanoTime()
                decoder.queueInputBuffer(index, 0, minOf(data.size, input.capacity()), pts, if (unit.idr) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            }

            val stream = conn.inputStream
            val chunk = ByteArray(64 * 1024)
            while (running.get()) {
                val n = stream.read(chunk)
                if (n < 0) break
                bytes += n
                splitter.feed(chunk, n)
                val now = System.nanoTime()
                if (now - windowStart >= 1_000_000_000L) {
                    val seconds = (now - windowStart) / 1e9f
                    frames = rendered.getAndSet(0)
                    decodeNanos = decodeTotal.getAndSet(0)
                    onStats(ScreenStats(bytes * 8 / 1_000_000f / seconds, (frames / seconds).toInt(), if (frames > 0) (decodeNanos / frames / 1_000_000).toInt() else 0))
                    bytes = 0
                    windowStart = now
                }
                onSizeFrom(codec)
            }
            throw java.io.IOException("The PC ended the stream")
        } finally {
            connection = null
            runCatching { conn.disconnect() }
            drain?.interrupt()
            codec?.let { c -> runCatching { c.stop() }; runCatching { c.release() } }
        }
    }

    @Volatile private var lastSize = 0L

    private fun onSizeFrom(codec: MediaCodec?) {
        val format = runCatching { codec?.outputFormat }.getOrNull() ?: return
        val w = if (format.containsKey("crop-right")) format.getInteger("crop-right") - format.getInteger("crop-left") + 1 else format.getInteger(MediaFormat.KEY_WIDTH)
        val h = if (format.containsKey("crop-bottom")) format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1 else format.getInteger(MediaFormat.KEY_HEIGHT)
        val key = w.toLong() shl 32 or h.toLong()
        if (key != lastSize && w > 0 && h > 0) {
            lastSize = key
            onSize(w, h)
        }
    }

    private fun drainLoop(codec: MediaCodec, pending: MutableMap<Long, Long>, rendered: java.util.concurrent.atomic.AtomicInteger, decodeTotal: java.util.concurrent.atomic.AtomicLong) {
        val info = MediaCodec.BufferInfo()
        while (running.get() && !Thread.currentThread().isInterrupted) {
            val index = try { codec.dequeueOutputBuffer(info, 10_000) } catch (_: IllegalStateException) { return }
            if (index >= 0) {
                runCatching { codec.releaseOutputBuffer(index, true) }
                pending.remove(info.presentationTimeUs)?.let { decodeTotal.addAndGet(System.nanoTime() - it) }
                rendered.incrementAndGet()
                if (pending.size > 120) pending.clear()
            }
        }
    }
}

/**
 * Mouse and keyboard events for the PC, sent as newline JSON over one long POST to `/v1/screen/input` that
 * stays open, reopening it when it drops. Events queued while it reconnects are sent after.
 */
class ScreenInput(private val remote: Remote, private val onError: (String?) -> Unit) {
    private val queue = LinkedBlockingQueue<String>()
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    @Volatile private var connection: java.net.HttpURLConnection? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread(::run, "screen-input").apply { isDaemon = true; start() }
    }

    fun send(event: JSONObject) {
        // Stick updates supersede each other; don't let a backlog of them build while reconnecting.
        if (event.optString("t") == "stick" && queue.size > 20) return
        queue.offer(event.toString())
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        queue.offer(JSONObject().put("t", "release").toString())
        queue.offer(END)
    }

    private fun run() {
        var attempt = 0
        while (running.get() || queue.isNotEmpty()) {
            val first = queue.poll(1, TimeUnit.SECONDS) ?: continue
            if (first == END) break
            val http = remote.connection() ?: continue
            try {
                val conn = http.open("/v1/screen/input", "POST", connectTimeout = 5000, readTimeout = 10000)
                connection = conn
                conn.doOutput = true
                conn.setChunkedStreamingMode(0)
                conn.setRequestProperty("Content-Type", "application/x-ndjson")
                var ended = false
                conn.outputStream.use { out ->
                    var line: String? = first
                    while (line != null) {
                        if (line == END) { ended = true; break }
                        out.write((line + "\n").toByteArray())
                        out.flush()
                        // Close an idle request after a while; the next event opens a new one.
                        line = queue.poll(15, TimeUnit.SECONDS)
                    }
                }
                val code = conn.responseCode
                if (code == 403) onError("Control is off on the PC.") else if (code == 503) onError("The PC can't take mouse and keyboard input.") else onError(null)
                runCatching { conn.inputStream.close() }
                conn.disconnect()
                attempt = 0
                if (ended) break
            } catch (e: Exception) {
                onError(Remote.describe(e))
                attempt++
                try { Thread.sleep(listOf(250L, 500L, 1000L, 2000L)[minOf(attempt, 3)]) } catch (_: InterruptedException) { break }
            } finally {
                connection = null
            }
        }
    }

    companion object {
        private const val END = " end"
    }
}
