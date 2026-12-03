package io.github.lucje81.homeyauto.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** A message to show as it is (the server's own, in Dutch, or ours). */
class HomeyException(message: String) : Exception(message)

/** Talks to the web dashboard's /app/v1 API with this phone's key. */
class HomeyClient(private val server: Server) {

    companion object {
        private val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        // The server sends a ping every 25 seconds; without one for 70, the stream is dead and is opened again.
        private val streams: OkHttpClient = http.newBuilder().readTimeout(70, TimeUnit.SECONDS).build()

        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun request(path: String): Request.Builder = Request.Builder()
        .url(server.url.trimEnd('/') + path)
        .header("Authorization", "Bearer ${server.token}")

    suspend fun dashboards(): List<DashboardRef> = Parse.dashboards(send(request("/app/v1/info").get().build()))

    suspend fun dashboard(id: String): Dashboard = Parse.dashboard(send(request("/app/v1/dashboard/${encode(id)}").get().build()))

    suspend fun action(body: JSONObject) {
        send(request("/app/v1/action").post(body.toString().toRequestBody(JSON_TYPE)).build())
    }

    fun events(dashboardId: String, listener: EventSourceListener): EventSource =
        EventSources.createFactory(streams).newEventSource(
            request("/app/v1/events/${encode(dashboardId)}").header("Accept", "text/event-stream").build(),
            listener,
        )

    private suspend fun send(request: Request): JSONObject = withContext(Dispatchers.IO) {
        try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrNull()
                if (!response.isSuccessful) {
                    val message = json?.optString("error")?.takeIf { it.isNotBlank() }
                    throw HomeyException(message ?: "${server.name}: fout ${response.code}")
                }
                json ?: JSONObject()
            }
        } catch (error: IOException) {
            throw HomeyException("${server.name} is niet bereikbaar.")
        } catch (error: IllegalArgumentException) {
            throw HomeyException("Ongeldig adres voor ${server.name}.")
        }
    }
}
