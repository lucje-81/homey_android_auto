package io.github.lucje81.homeyauto.car

import io.github.lucje81.homeyauto.data.Dashboard
import io.github.lucje81.homeyauto.data.DashboardRef
import io.github.lucje81.homeyauto.data.HomeyClient
import io.github.lucje81.homeyauto.data.HomeyException
import io.github.lucje81.homeyauto.data.Item
import io.github.lucje81.homeyauto.data.Parse
import io.github.lucje81.homeyauto.data.Server
import io.github.lucje81.homeyauto.data.ServerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.json.JSONObject
import kotlin.math.min

sealed interface CarState {
    data object Loading : CarState
    data object NoServers : CarState
    data class Problem(val message: String) : CarState
    data class Choose(val choices: List<Choice>, val problems: List<String>) : CarState
    data class Ready(val server: Server, val dashboard: Dashboard, val live: Boolean) : CarState
}

data class Choice(val server: Server, val dashboard: DashboardRef)

/**
 * The dashboard shown in the car, kept live: it is loaded once, then the server sends it again after every change
 * (Server-Sent Events). While the car is connected (started) a broken stream is opened again, waiting longer each time.
 * Everything runs on [scope], the car session's main thread.
 */
class LiveDashboard(private val store: ServerStore, private val scope: CoroutineScope) {

    private val mutableState = MutableStateFlow<CarState>(CarState.Loading)
    val state: StateFlow<CarState> = mutableState

    /** Every car dashboard of every linked Homey, as last asked. */
    var choices: List<Choice> = emptyList()
        private set

    val ready: CarState.Ready? get() = state.value as? CarState.Ready

    private var current: Choice? = null
    private var stream: EventSource? = null
    private var retry: Job? = null
    private var failures = 0
    private var started = false
    private var generation = 0 // callbacks of a stream that was closed since are ignored

    fun start() {
        started = true
        val choice = current
        if (choice == null) pickInitial() else open(choice)
    }

    fun stop() {
        started = false
        close()
    }

    /** "Try again": the same dashboard, or the first choice again. */
    fun reload() {
        val choice = current
        if (choice == null) pickInitial() else select(choice)
    }

    /** Loads the shown dashboard again, without showing "loading" (after a refused action). */
    fun refresh() {
        current?.let { open(it) }
    }

    fun select(choice: Choice) {
        close()
        current = choice
        store.lastServerId = choice.server.id
        store.lastDashboardId = choice.dashboard.id
        failures = 0
        mutableState.value = CarState.Loading
        open(choice)
    }

    /** Asks every linked Homey for its car dashboards; returns what went wrong, per Homey. */
    suspend fun refreshChoices(): List<String> {
        val servers = store.servers()
        val results = coroutineScope {
            servers.map { server -> async { server to runCatching { HomeyClient(server).dashboards() } } }.awaitAll()
        }
        choices = results.flatMap { (server, result) ->
            result.getOrNull().orEmpty().map { Choice(server, it) }
        }
        return results.mapNotNull { (_, result) -> result.exceptionOrNull()?.message }
    }

    private fun pickInitial() {
        val servers = store.servers()
        if (servers.isEmpty()) {
            mutableState.value = CarState.NoServers
            return
        }
        mutableState.value = CarState.Loading
        scope.launch {
            val problems = refreshChoices()
            val lastServer = servers.firstOrNull { it.id == store.lastServerId }
            val lastDashboard = store.lastDashboardId
            val remembered = choices.firstOrNull { it.server.id == lastServer?.id && it.dashboard.id == lastDashboard }
            // The last one's Homey didn't answer just now: try it anyway (it keeps trying), rather than ask.
            val unreachable = if (remembered == null && lastServer != null && lastDashboard != null && choices.none { it.server.id == lastServer.id }) {
                Choice(lastServer, DashboardRef(lastDashboard, ""))
            } else null
            when {
                remembered != null -> select(remembered)
                unreachable != null -> select(unreachable)
                choices.size == 1 -> select(choices[0])
                choices.isEmpty() -> mutableState.value = CarState.Problem(
                    problems.firstOrNull()
                        ?: "Er staan nog geen dashboards in de auto-app. Zet in het webdashboard \"Tonen in de auto-app\" aan (in het dashboardmenu).",
                )
                else -> mutableState.value = CarState.Choose(choices, problems)
            }
        }
    }

    private fun open(choice: Choice) {
        close()
        val gen = ++generation
        scope.launch {
            val client = HomeyClient(choice.server)
            try {
                val dashboard = client.dashboard(choice.dashboard.id)
                if (gen != generation) return@launch
                mutableState.value = CarState.Ready(choice.server, dashboard, live = false)
            } catch (error: HomeyException) {
                if (gen != generation) return@launch
                // Keep showing what we have; only without anything say what is wrong.
                if (state.value !is CarState.Ready) mutableState.value = CarState.Problem(error.message ?: "Mislukt")
                scheduleRetry(gen)
                return@launch
            }
            if (started) stream = client.events(choice.dashboard.id, listener(gen))
        }
    }

    private fun listener(gen: Int) = object : EventSourceListener() {
        override fun onOpen(eventSource: EventSource, response: Response) {
            scope.launch {
                if (gen != generation) return@launch
                failures = 0
                markLive(true)
            }
        }

        override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
            scope.launch {
                if (gen != generation) return@launch
                when (type) {
                    "dashboard" -> {
                        val dashboard = runCatching { Parse.dashboard(JSONObject(data)) }.getOrNull() ?: return@launch
                        val choice = current ?: return@launch
                        mutableState.value = CarState.Ready(choice.server, dashboard, live = true)
                    }
                    "gone" -> {
                        store.lastDashboardId = null
                        current = null
                        close()
                        mutableState.value = CarState.Problem("Dit dashboard staat niet meer in de auto-app.")
                    }
                }
            }
        }

        override fun onClosed(eventSource: EventSource) {
            scope.launch {
                if (gen != generation) return@launch
                markLive(false)
                scheduleRetry(gen)
            }
        }

        override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
            val code = response?.code
            scope.launch {
                if (gen != generation) return@launch
                markLive(false)
                when (code) {
                    401 -> mutableState.value = CarState.Problem("Deze gsm is niet meer gekoppeld. Koppel hem opnieuw via Instellingen in het webdashboard.")
                    404 -> mutableState.value = CarState.Problem("Dit dashboard staat niet meer in de auto-app.")
                    else -> scheduleRetry(gen)
                }
            }
        }
    }

    private fun scheduleRetry(gen: Int) {
        if (!started) return
        retry?.cancel()
        val wait = min(30_000L, 2_000L shl min(failures, 4))
        failures += 1
        retry = scope.launch {
            delay(wait)
            val choice = current
            if (gen == generation && started && choice != null) open(choice)
        }
    }

    private fun markLive(live: Boolean) {
        val ready = state.value as? CarState.Ready ?: return
        if (ready.live != live) mutableState.value = ready.copy(live = live)
    }

    private fun close() {
        generation += 1
        retry?.cancel()
        retry = null
        stream?.cancel()
        stream = null
    }

    /** Work that must finish even when the screen that started it closes (an action, a delayed send). */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    /** Sends an action to the chosen Homey. */
    suspend fun act(body: JSONObject) {
        val choice = current ?: throw HomeyException("Kies eerst een dashboard.")
        HomeyClient(choice.server).action(body)
    }

    /** Shows a change at once; the server's next update confirms (or corrects) it. */
    fun change(key: String, transform: (Item) -> Item) {
        val ready = ready ?: return
        mutableState.value = ready.copy(dashboard = ready.dashboard.withItem(key, transform))
    }

    /** For the tests: a state without a server. */
    internal fun showForTest(state: CarState, choices: List<Choice>) {
        this.choices = choices
        this.current = (state as? CarState.Ready)?.let { Choice(it.server, DashboardRef(it.dashboard.id, it.dashboard.name)) }
        mutableState.value = state
    }
}
