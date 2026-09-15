package dev.pointbridge.remote.net

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class Unauthorized : IOException("This phone's pairing was reset on the PC.")

class HttpError(val code: Int, message: String) : IOException(message)

/** Blocking HTTP calls to one host. Call from Dispatchers.IO. */
class Http(val base: String, private val token: String) {

    fun open(path: String, method: String = "GET", connectTimeout: Int = 4000, readTimeout: Int = 15000): HttpURLConnection {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeout
        conn.readTimeout = readTimeout
        conn.useCaches = false
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept-Encoding", "identity")
        return conn
    }

    fun get(path: String, readTimeout: Int = 15000): JSONObject {
        val conn = open(path, readTimeout = readTimeout)
        try {
            return JSONObject(body(conn))
        } finally {
            conn.disconnect()
        }
    }

    fun post(path: String, json: JSONObject, readTimeout: Int = 15000): JSONObject {
        val conn = open(path, "POST", readTimeout = readTimeout)
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(json.toString().toByteArray()) }
            return JSONObject(body(conn))
        } finally {
            conn.disconnect()
        }
    }

    fun bytes(path: String): ByteArray {
        val conn = open(path, readTimeout = 30000)
        try {
            check(conn)
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * POSTs [length] raw bytes from [input] (see REMOTE.md, Attachments), calling [progress] with the bytes sent so
     * far. Streams in fixed-length mode so a large video never sits in memory.
     */
    fun upload(path: String, input: java.io.InputStream, length: Long, type: String, name: String, progress: (Long) -> Unit): JSONObject {
        val conn = open(path, "POST", readTimeout = 120000)
        try {
            conn.doOutput = true
            if (length >= 0) conn.setFixedLengthStreamingMode(length) else conn.setChunkedStreamingMode(64 * 1024)
            conn.setRequestProperty("Content-Type", type)
            conn.setRequestProperty("X-Filename", URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
            conn.outputStream.use { out ->
                val buffer = ByteArray(64 * 1024)
                var sent = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    sent += n
                    progress(sent)
                }
            }
            if (conn.responseCode == 413) throw HttpError(413, "That file is over the PC's 64 MB limit.")
            return JSONObject(body(conn))
        } finally {
            conn.disconnect()
        }
    }

    /** Streams [path] into [into], replacing it only once the whole body arrived. */
    fun download(path: String, into: java.io.File) {
        val conn = open(path, readTimeout = 60000)
        try {
            check(conn)
            val part = java.io.File(into.parentFile, into.name + ".part")
            conn.inputStream.use { input -> part.outputStream().use { input.copyTo(it, 64 * 1024) } }
            if (!part.renameTo(into)) { part.delete(); throw java.io.IOException("Couldn't save " + into.name) }
        } finally {
            conn.disconnect()
        }
    }

    private fun body(conn: HttpURLConnection): String {
        val code = conn.responseCode
        if (code == 401) throw Unauthorized()
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { it.readBytes().decodeToString() }.orEmpty()
        if (code in 200..299 || (code == 400 && text.startsWith("{"))) return text
        val error = runCatching { JSONObject(text).optString("error") }.getOrNull()
        throw HttpError(code, error?.takeIf { it.isNotBlank() } ?: "The PC answered $code")
    }

    fun check(conn: HttpURLConnection) {
        val code = conn.responseCode
        if (code == 401) throw Unauthorized()
        if (code !in 200..299) throw HttpError(code, "The PC answered $code")
    }

    companion object {
        fun q(value: String): String = URLEncoder.encode(value, "UTF-8")
    }
}
