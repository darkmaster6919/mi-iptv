package cl.darkmaster.iptv

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Cliente mínimo de Xtream Codes. Todas las llamadas son de red: usar fuera del hilo principal. */
class XtreamClient(server: String, private val user: String, private val pass: String) {

    data class Category(val id: String, val name: String)
    data class Channel(val id: String, val name: String, val categoryId: String)

    private val base: String = normalize(server)

    /** Valida usuario y clave. Devuelve la extensión de transmisión a usar ("m3u8" o "ts"). */
    fun login(): String {
        val info = JSONObject(call(null)).optJSONObject("user_info")
            ?: throw IllegalStateException("Respuesta inválida del servidor")
        if (info.optString("auth") != "1") throw IllegalStateException("Usuario o clave incorrectos")
        val status = info.optString("status")
        if (status.isNotEmpty() && !status.equals("Active", ignoreCase = true)) {
            throw IllegalStateException("Cuenta no activa ($status)")
        }
        val formats = info.optJSONArray("allowed_output_formats")
        if (formats != null) {
            for (i in 0 until formats.length()) {
                if (formats.optString(i).equals("m3u8", ignoreCase = true)) return "m3u8"
            }
        }
        return "ts"
    }

    fun categories(): List<Category> {
        val arr = JSONArray(call("get_live_categories"))
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Category(o.optString("category_id"), o.optString("category_name"))
        }
    }

    fun channels(): List<Channel> {
        val arr = JSONArray(call("get_live_streams"))
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("stream_id")
            if (id.isEmpty()) null else Channel(id, o.optString("name"), o.optString("category_id"))
        }
    }

    fun streamUrl(channel: Channel, ext: String): String =
        "$base/live/${Uri.encode(user)}/${Uri.encode(pass)}/${channel.id}.$ext"

    private fun call(action: String?): String {
        val query = StringBuilder("$base/player_api.php?username=${Uri.encode(user)}&password=${Uri.encode(pass)}")
        if (action != null) query.append("&action=").append(action)
        val conn = URL(query.toString()).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        try {
            // El mensaje no incluye el enlace, para no exponer usuario ni clave.
            if (conn.responseCode != 200) throw IllegalStateException("El servidor respondió ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun normalize(server: String): String {
        var s = server.trim().trimEnd('/')
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        return s
    }
}
