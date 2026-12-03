package io.github.lucje81.homeyauto.data

import org.json.JSONArray
import org.json.JSONObject

// What the Homey web dashboard (car-app.js in Homey_external_dash) sends for the car: a dashboard as columns of sections
// of items. Texts arrive ready to show (in Dutch); the app only lays them out.

/** A linked Homey: the address of its web dashboard and this phone's key for it. */
data class Server(val id: String, val name: String, val url: String, val token: String)

data class DashboardRef(val id: String, val name: String)

/** A switch on the row itself. [confirmOff]: ask this first before switching off (unlocking a door). */
data class QuickToggle(val capability: String, val value: Boolean, val confirmOff: String?)

data class Option(val id: String, val title: String)

/**
 * One control on a device's own screen.
 * kind: toggle, button, percent (0–1), stepper (a number with − and +), enum (a choice), value (read only).
 */
data class Control(
    val kind: String,
    val capability: String,
    val title: String,
    val boolValue: Boolean?,
    val numberValue: Double?,
    val stringValue: String?,
    val text: String?,
    val min: Double?,
    val max: Double?,
    val step: Double?,
    val units: String?,
    val decimals: Int,
    val options: List<Option>,
    val confirmOff: String?,
    val confirm: Map<String, String>,
)

/**
 * A row. type: device (one device or a group of lights), value (a reading), flow, mood, variable (yes/no).
 * A device with [controls] gets a screen of its own; one with only a [toggle] is switched on its row.
 */
data class Item(
    val type: String,
    val key: String,
    val name: String,
    val subtitle: String?,
    val status: String?,
    val icon: String,
    val available: Boolean,
    val deviceIds: List<String>,
    val id: String?,
    val toggle: QuickToggle?,
    val controls: List<Control>,
)

data class Section(val title: String?, val items: List<Item>)

data class Column(val title: String, val sections: List<Section>)

data class Dashboard(val id: String, val name: String, val columns: List<Column>, val hidden: List<String>) {
    val items: Sequence<Item> get() = columns.asSequence().flatMap { it.sections.asSequence() }.flatMap { it.items.asSequence() }

    fun item(key: String): Item? = items.firstOrNull { it.key == key }

    /** A copy with one item changed (shown at once, before Homey confirms it). */
    fun withItem(key: String, change: (Item) -> Item): Dashboard = copy(
        columns = columns.map { column ->
            column.copy(sections = column.sections.map { section ->
                section.copy(items = section.items.map { if (it.key == key) change(it) else it })
            })
        },
    )
}

object Parse {
    private fun JSONObject.str(name: String): String? = if (has(name) && !isNull(name)) opt(name)?.toString() else null
    private fun JSONObject.num(name: String): Double? = if (has(name) && !isNull(name)) (opt(name) as? Number)?.toDouble() else null

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { if (isNull(it)) null else opt(it)?.toString() }

    fun dashboards(json: JSONObject): List<DashboardRef> =
        json.optJSONArray("dashboards").objects().map { DashboardRef(it.optString("id"), it.str("name") ?: "Dashboard") }

    fun dashboard(json: JSONObject): Dashboard = Dashboard(
        id = json.optString("id"),
        name = json.str("name") ?: "Dashboard",
        columns = json.optJSONArray("columns").objects().map(::column),
        hidden = json.optJSONArray("hidden").strings(),
    )

    private fun column(json: JSONObject) = Column(
        title = json.str("title") ?: "",
        sections = json.optJSONArray("sections").objects().map(::section).filter { it.items.isNotEmpty() },
    )

    private fun section(json: JSONObject) = Section(json.str("title"), json.optJSONArray("items").objects().map(::item))

    private fun item(json: JSONObject) = Item(
        type = json.str("type") ?: "value",
        key = json.str("key") ?: "",
        name = json.str("name") ?: "",
        subtitle = json.str("subtitle"),
        status = json.str("status"),
        icon = json.str("icon") ?: "device",
        available = json.optBoolean("available", true),
        deviceIds = json.optJSONArray("deviceIds").strings(),
        id = json.str("id"),
        toggle = json.optJSONObject("toggle")?.let {
            QuickToggle(it.str("capability") ?: "onoff", it.optBoolean("value", false), it.str("confirmOff"))
        },
        controls = json.optJSONArray("controls").objects().map(::control),
    )

    private fun control(json: JSONObject): Control {
        val raw = if (json.isNull("value")) null else json.opt("value")
        val confirm = json.optJSONObject("confirm")
        return Control(
            kind = json.str("kind") ?: "value",
            capability = json.str("capability") ?: "",
            title = json.str("title") ?: "",
            boolValue = raw as? Boolean,
            numberValue = (raw as? Number)?.toDouble(),
            stringValue = raw as? String,
            text = json.str("text"),
            min = json.num("min"),
            max = json.num("max"),
            step = json.num("step"),
            units = json.str("units"),
            decimals = json.optInt("decimals", 1),
            options = json.optJSONArray("options").objects().map { Option(it.optString("id"), it.str("title") ?: it.optString("id")) },
            confirmOff = json.str("confirmOff"),
            confirm = confirm?.keys()?.asSequence()?.associateWith { confirm.optString(it) } ?: emptyMap(),
        )
    }
}
