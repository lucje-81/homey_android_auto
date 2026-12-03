package io.github.lucje81.homeyauto.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat.MediaItem
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.content.ContextCompat
import androidx.media.MediaBrowserServiceCompat
import io.github.lucje81.homeyauto.R
import io.github.lucje81.homeyauto.data.Control
import io.github.lucje81.homeyauto.data.Dashboard
import io.github.lucje81.homeyauto.data.HomeyClient
import io.github.lucje81.homeyauto.data.HomeyException
import io.github.lucje81.homeyauto.data.Item
import io.github.lucje81.homeyauto.data.Parse
import io.github.lucje81.homeyauto.data.Server
import io.github.lucje81.homeyauto.data.ServerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.json.JSONObject
import java.util.Locale

/**
 * Homey as a media app for Android Auto. Android Auto browses the library (MediaTree) and "plays" a track to do what
 * it stands for. The dashboards shown stay live (Server-Sent Events): after every change Android Auto is told to
 * draw them again. Feedback goes to the "now playing" bar: the last action and its result.
 */
class HomeyMediaService : MediaBrowserServiceCompat() {
    private val scope: CoroutineScope = MainScope()
    private lateinit var session: MediaSessionCompat
    private lateinit var store: ServerStore

    private var targets: List<Target> = emptyList()
    private val dashboards = mutableMapOf<String, Dashboard>() // "server|dashboard"
    private val streams = mutableMapOf<String, EventSource>()
    private val shown = mutableMapOf<String, MutableSet<String>>() // "server|dashboard" → folders drawn from it
    private val icons = mutableMapOf<String, Bitmap>()

    /** What the − and + (and on/off) on the "now playing" screen act on: the last device tapped. */
    private var current: Pair<String, String>? = null // dashboard key, item key
    private var confirm: Pair<String, Long>? = null // the track to tap again, until when

    override fun onCreate() {
        super.onCreate()
        store = ServerStore(this)
        session = MediaSessionCompat(this, "HomeyAuto").apply {
            setCallback(callback)
            isActive = true
        }
        sessionToken = session.sessionToken
        show("Homey", "Kies een apparaat")
    }

    override fun onDestroy() {
        streams.values.forEach { it.cancel() }
        streams.clear()
        session.release()
        scope.cancel()
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        val extras = Bundle().apply {
            putBoolean(CONTENT_STYLE_SUPPORTED, true)
            putInt(CONTENT_STYLE_BROWSABLE, CONTENT_STYLE_LIST)
            putInt(CONTENT_STYLE_PLAYABLE, CONTENT_STYLE_LIST)
        }
        return BrowserRoot(Ids.ROOT, extras)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        result.detach()
        scope.launch {
            val nodes = try {
                children(parentId)
            } catch (error: HomeyException) {
                listOf(MediaTree.message(error.message ?: "Mislukt", "Probeer het zo meteen opnieuw."))
            }
            result.sendResult(nodes.map(::mediaItem).toMutableList())
        }
    }

    private suspend fun children(parentId: String): List<Node> {
        if (parentId == Ids.ROOT) {
            targets = loadTargets()
            val only = if (targets.size == 1) dashboard(targets[0].server, targets[0].dashboard.id, parentId) else null
            return MediaTree.root(targets, only)
        }
        val parts = Ids.parts(parentId)
        val server = server(parts.getOrNull(1)) ?: return listOf(MediaTree.message("Deze Homey is niet meer gekoppeld"))
        val dashboardId = parts.getOrNull(2) ?: return emptyList()
        val dashboard = dashboard(server, dashboardId, parentId)
        return when (parts[0]) {
            "dash" -> MediaTree.dashboard(server, dashboard)
            "col" -> MediaTree.column(server, dashboard, parts.getOrNull(3)?.toIntOrNull() ?: 0)
            "dev" -> dashboard.item(parts.getOrNull(3) ?: "")?.let { MediaTree.device(server.id, dashboard.id, it) }
                ?: listOf(MediaTree.message("Dit staat niet meer op het dashboard"))
            else -> emptyList()
        }
    }

    private suspend fun loadTargets(): List<Target> {
        val servers = store.servers()
        val results = coroutineScope {
            servers.map { server -> async { server to runCatching { HomeyClient(server).dashboards() } } }.awaitAll()
        }
        val found = results.flatMap { (server, result) -> result.getOrNull().orEmpty().map { Target(server, it) } }
        if (found.isEmpty()) {
            val problem = results.firstNotNullOfOrNull { it.second.exceptionOrNull()?.message }
            if (problem != null) throw HomeyException(problem)
        }
        return found
    }

    private fun server(id: String?): Server? = store.servers().firstOrNull { it.id == id }

    private fun key(serverId: String, dashboardId: String) = "$serverId|$dashboardId"

    /** The dashboard, loaded once and then kept live; [folder] is redrawn when it changes. */
    private suspend fun dashboard(server: Server, dashboardId: String, folder: String): Dashboard {
        val key = key(server.id, dashboardId)
        shown.getOrPut(key) { mutableSetOf() }.add(folder)
        dashboards[key]?.let { return it }
        val dashboard = HomeyClient(server).dashboard(dashboardId)
        dashboards[key] = dashboard
        follow(server, dashboardId)
        return dashboard
    }

    private fun follow(server: Server, dashboardId: String) {
        val key = key(server.id, dashboardId)
        if (streams.containsKey(key)) return
        streams[key] = HomeyClient(server).events(dashboardId, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                scope.launch {
                    when (type) {
                        "dashboard" -> {
                            dashboards[key] = runCatching { Parse.dashboard(JSONObject(data)) }.getOrNull() ?: return@launch
                            shown[key]?.forEach { notifyChildrenChanged(it) }
                        }
                        "gone" -> {
                            dashboards.remove(key)
                            streams.remove(key)?.cancel()
                            notifyChildrenChanged(Ids.ROOT)
                        }
                    }
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) = again()
            override fun onClosed(eventSource: EventSource) = again()

            private fun again() {
                scope.launch {
                    streams.remove(key)
                    delay(5_000)
                    if (dashboards.containsKey(key)) follow(server, dashboardId)
                }
            }
        })
    }

    // ----- Taps --------------------------------------------------------------------------------------------------

    private val callback = object : MediaSessionCompat.Callback() {
        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            if (mediaId != null) scope.launch { tap(mediaId) }
        }

        override fun onCustomAction(action: String?, extras: Bundle?) {
            val (dashboardKey, itemKey) = current ?: return
            val (serverId, dashboardId) = dashboardKey.split("|").let { it[0] to it.getOrElse(1) { "" } }
            val item = dashboards[dashboardKey]?.item(itemKey) ?: return
            val id = when (action) {
                ACTION_MINUS -> stepper(item)?.let { Ids.act(serverId, dashboardId, itemKey, "step", it.capability, "-1") }
                ACTION_PLUS -> stepper(item)?.let { Ids.act(serverId, dashboardId, itemKey, "step", it.capability, "1") }
                ACTION_TOGGLE -> toggleCapability(item)?.let { Ids.act(serverId, dashboardId, itemKey, "toggle", it) }
                else -> null
            } ?: return
            scope.launch { tap(id) }
        }
    }

    private suspend fun tap(mediaId: String) {
        val parts = Ids.parts(mediaId)
        if (parts[0] != "act") return
        val server = server(parts.getOrNull(1)) ?: return
        val dashboardKey = key(server.id, parts[2])
        val item = dashboards[dashboardKey]?.item(parts[3]) ?: return show("Homey", "Dit staat niet meer op het dashboard", problem = true)
        val kind = parts[4]
        val capability = parts.getOrElse(5) { "" }
        val value = parts.getOrElse(6) { "" }
        current = dashboardKey to item.key

        if (kind == "info") return show(item.name, item.status ?: item.controls.firstOrNull { it.capability == capability }?.text ?: "")

        val control = item.controls.firstOrNull { it.capability == capability }
        val bodies: List<JSONObject>
        val done: String
        when (kind) {
            "flow" -> {
                bodies = listOf(JSONObject().put("type", "flow").put("id", item.id))
                done = "gestart"
            }
            "mood" -> {
                bodies = listOf(JSONObject().put("type", "mood").put("id", item.id))
                done = "ingesteld"
            }
            "toggle" -> {
                val now = item.toggle?.takeIf { it.capability == capability }?.value ?: (control?.boolValue == true)
                val next = !now
                val question = if (!next) (item.toggle?.confirmOff ?: control?.confirmOff) else null
                if (question != null && !confirmed(mediaId, question)) return
                bodies = if (item.type == "variable") {
                    listOf(JSONObject().put("type", "variable").put("id", item.id).put("value", next))
                } else capability(item, capability, next)
                done = MediaTree.state(capability, next)
            }
            "button" -> {
                bodies = capability(item, capability, true)
                done = "ingedrukt"
            }
            "set" -> {
                val question = control?.confirm?.get(value)
                if (question != null && !confirmed(mediaId, question)) return
                val number = value.toDoubleOrNull()
                val send: Any = if (control?.kind == "percent" && number != null) number else value
                bodies = capability(item, capability, send)
                done = control?.options?.firstOrNull { it.id == value }?.title ?: number?.let { "${Math.round(it * 100)} %" } ?: value
            }
            "step" -> {
                control ?: return
                val step = control.step?.takeIf { it > 0 } ?: 0.5
                var next = Math.round(((control.numberValue ?: control.min ?: 0.0) + (value.toIntOrNull() ?: 1) * step) / step) * step
                control.min?.let { next = maxOf(it, next) }
                control.max?.let { next = minOf(it, next) }
                bodies = capability(item, capability, next)
                done = format(next, control)
                // Show the new value at once; the server's update follows.
                dashboards[dashboardKey] = dashboards[dashboardKey]!!.withItem(item.key) { current ->
                    current.copy(controls = current.controls.map { if (it.capability == capability) it.copy(numberValue = next, text = done) else it })
                }
            }
            else -> return
        }
        try {
            for (body in bodies) HomeyClient(server).action(body)
            show(item.name, done, item)
        } catch (error: HomeyException) {
            show(item.name, error.message ?: "Mislukt", item, problem = true)
        }
    }

    private fun capability(item: Item, capability: String, value: Any): List<JSONObject> = item.deviceIds.map { deviceId ->
        JSONObject().put("type", "capability").put("deviceId", deviceId).put("capability", capability).put("value", value)
    }

    /** Unlocking or switching the alarm off: the same track a second time within 6 seconds. */
    private fun confirmed(mediaId: String, question: String): Boolean {
        val pending = confirm
        if (pending != null && pending.first == mediaId && pending.second > System.currentTimeMillis()) {
            confirm = null
            return true
        }
        confirm = mediaId to System.currentTimeMillis() + 6_000
        show(question.removeSuffix("?"), "Tik nog eens om te bevestigen", problem = true)
        return false
    }

    private fun stepper(item: Item): Control? = item.controls.firstOrNull { it.kind == "stepper" }

    private fun toggleCapability(item: Item): String? = item.toggle?.capability ?: item.controls.firstOrNull { it.kind == "toggle" }?.capability

    private fun format(value: Double, control: Control): String {
        val number = String.format(Locale.forLanguageTag("nl-BE"), "%.${control.decimals.coerceIn(0, 2)}f", value)
        return control.units?.let { "$number $it" } ?: number
    }

    // ----- What Android Auto shows -------------------------------------------------------------------------------

    /** The "now playing" bar: the last action and its result, with − and + or on/off for that device. */
    private fun show(title: String, subtitle: String, item: Item? = null, problem: Boolean = false) {
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, icon(item?.icon ?: "device"))
                .build(),
        )
        val state = PlaybackStateCompat.Builder()
            .setState(PlaybackStateCompat.STATE_PAUSED, 0, 0f)
            .setActions(PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID)
        if (item != null && stepper(item) != null) {
            state.addCustomAction(PlaybackStateCompat.CustomAction.Builder(ACTION_MINUS, "Lager", R.drawable.ic_minus).build())
            state.addCustomAction(PlaybackStateCompat.CustomAction.Builder(ACTION_PLUS, "Hoger", R.drawable.ic_plus).build())
        }
        if (item != null && toggleCapability(item) != null) {
            state.addCustomAction(PlaybackStateCompat.CustomAction.Builder(ACTION_TOGGLE, "Aan/uit", R.drawable.ic_power).build())
        }
        if (problem) state.setErrorMessage(PlaybackStateCompat.ERROR_CODE_ACTION_ABORTED, "$title: $subtitle")
        session.setPlaybackState(state.build())
    }

    private fun mediaItem(node: Node): MediaItem {
        val extras = Bundle()
        node.group?.let { extras.putString(GROUP_TITLE, it) }
        val description = MediaDescriptionCompat.Builder()
            .setMediaId(node.id)
            .setTitle(node.title.ifBlank { " " })
            .setSubtitle(node.subtitle)
            .setIconBitmap(icon(node.icon))
            .setExtras(extras)
            .build()
        val flags = if (node.browsable) MediaItem.FLAG_BROWSABLE else MediaItem.FLAG_PLAYABLE
        return MediaItem(description, flags)
    }

    private fun icon(name: String): Bitmap = icons.getOrPut(name) {
        val drawable = ContextCompat.getDrawable(this, iconRes(name))!!
        val size = 96
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
        }
    }

    private fun iconRes(name: String): Int = when (name) {
        "light" -> R.drawable.ic_light
        "socket", "button" -> R.drawable.ic_power
        "thermostat", "heater", "airconditioning" -> R.drawable.ic_thermostat
        "garage" -> R.drawable.ic_garage
        "lock" -> R.drawable.ic_lock
        "alarm" -> R.drawable.ic_shield
        "blinds", "curtain", "sunshade", "windowcoverings" -> R.drawable.ic_blinds
        "sensor" -> R.drawable.ic_sensor
        "flow" -> R.drawable.ic_play
        "mood" -> R.drawable.ic_star
        "variable" -> R.drawable.ic_variable
        "car", "evcharger" -> R.drawable.ic_car
        "dashboard" -> R.drawable.ic_dashboard
        else -> R.drawable.ic_device
    }

    private companion object {
        const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST = 1
        const val GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"

        const val ACTION_MINUS = "homey.minus"
        const val ACTION_PLUS = "homey.plus"
        const val ACTION_TOGGLE = "homey.toggle"
    }
}
