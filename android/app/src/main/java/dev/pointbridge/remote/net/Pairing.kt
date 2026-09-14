package dev.pointbridge.remote.net

import android.content.Context
import android.net.Uri

/** Where the paired PC is and the token it issued, from the QR code in Pointbridge's Connect phone dialog. */
data class Pairing(val hosts: List<String>, val port: Int, val token: String, val name: String) {
    fun base(host: String): String = "http://" + (if (':' in host && !host.startsWith("[")) "[$host]" else host) + ":" + port

    fun uri(): String = "pointbridge://pair?host=" + hosts.joinToString(",") + "&port=" + port + "&token=" + token + "&name=" + Uri.encode(name)

    companion object {
        const val DEFAULT_PORT = 47821

        /** Parses `pointbridge://pair?host=…&port=…&token=…&name=…`; null when it isn't one. */
        fun parse(text: String?): Pairing? {
            if (text == null) return null
            val uri = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "pointbridge" || uri.host != "pair") return null
            val hosts = uri.getQueryParameter("host")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val token = uri.getQueryParameter("token")?.trim().orEmpty()
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: DEFAULT_PORT
            if (hosts.isEmpty() || token.isEmpty() || port !in 1..65535) return null
            return Pairing(hosts, port, token, uri.getQueryParameter("name")?.takeIf { it.isNotBlank() } ?: hosts.first())
        }

        fun load(context: Context): Pairing? = parse(prefs(context).getString("pairing", null))

        fun save(context: Context, pairing: Pairing?) {
            prefs(context).edit().apply { if (pairing == null) remove("pairing") else putString("pairing", pairing.uri()) }.apply()
        }

        private fun prefs(context: Context) = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)
    }
}
