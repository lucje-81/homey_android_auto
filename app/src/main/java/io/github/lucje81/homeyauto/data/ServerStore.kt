package io.github.lucje81.homeyauto.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The linked Homeys and the last dashboard shown, kept in this app's private storage on the phone. */
class ServerStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("homey_auto", Context.MODE_PRIVATE)

    fun servers(): List<Server> = runCatching {
        val array = JSONArray(prefs.getString(KEY_SERVERS, "[]"))
        (0 until array.length()).map { index ->
            val json = array.getJSONObject(index)
            Server(json.getString("id"), json.getString("name"), json.getString("url"), json.getString("token"))
        }
    }.getOrDefault(emptyList())

    private fun save(servers: List<Server>) {
        val array = JSONArray()
        for (server in servers) {
            array.put(JSONObject().put("id", server.id).put("name", server.name).put("url", server.url).put("token", server.token))
        }
        prefs.edit().putString(KEY_SERVERS, array.toString()).apply()
    }

    /** Adds a Homey; one with the same address is replaced (linked again). */
    fun add(name: String, url: String, token: String): Server {
        val cleanUrl = url.trim().trimEnd('/')
        val existing = servers()
        val previous = existing.firstOrNull { it.url.equals(cleanUrl, ignoreCase = true) }
        val server = Server(previous?.id ?: UUID.randomUUID().toString(), name.trim().ifEmpty { "Homey" }, cleanUrl, token.trim())
        save(existing.filter { it.id != server.id } + server)
        return server
    }

    fun remove(id: String) {
        save(servers().filter { it.id != id })
        if (lastServerId == id) lastServerId = null
    }

    var lastServerId: String?
        get() = prefs.getString(KEY_LAST_SERVER, null)
        set(value) = prefs.edit().putString(KEY_LAST_SERVER, value).apply()

    var lastDashboardId: String?
        get() = prefs.getString(KEY_LAST_DASHBOARD, null)
        set(value) = prefs.edit().putString(KEY_LAST_DASHBOARD, value).apply()

    private companion object {
        const val KEY_SERVERS = "servers"
        const val KEY_LAST_SERVER = "last_server"
        const val KEY_LAST_DASHBOARD = "last_dashboard"
    }
}
