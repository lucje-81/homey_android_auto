package io.github.lucje81.homeyauto.media

import io.github.lucje81.homeyauto.data.Control
import io.github.lucje81.homeyauto.data.Dashboard
import io.github.lucje81.homeyauto.data.DashboardRef
import io.github.lucje81.homeyauto.data.Item
import io.github.lucje81.homeyauto.data.Server

// The dashboards as a media library, as Android Auto shows one: the top level are tabs (dashboards, or a dashboard's
// columns), folders hold "tracks". A track is something to do (switch, set, start) or to read; tapping it does it.
//
// Ids, separated by "|":
//   dash|server|dashboard              a dashboard (folder)
//   col|server|dashboard|column        a column (folder)
//   dev|server|dashboard|item          a device with more than one control (folder)
//   act|server|dashboard|item|kind|capability|value
//       kind: toggle, set (value), step (+1/-1), button, flow, mood, info (just shows its value)
//   msg|text                           a message (nothing to do)

data class Target(val server: Server, val dashboard: DashboardRef)

/** One entry of the library, before it becomes an Android MediaItem. */
data class Node(
    val id: String,
    val title: String,
    val subtitle: String?,
    val icon: String,
    val browsable: Boolean,
    val group: String? = null,
)

object Ids {
    const val ROOT = "root"
    private const val SEP = "|"

    fun dash(s: String, d: String) = listOf("dash", s, d).joinToString(SEP)
    fun col(s: String, d: String, column: Int) = listOf("col", s, d, column.toString()).joinToString(SEP)
    fun dev(s: String, d: String, key: String) = listOf("dev", s, d, key).joinToString(SEP)
    fun act(s: String, d: String, key: String, kind: String, capability: String = "", value: String = "") =
        listOf("act", s, d, key, kind, capability, value).joinToString(SEP)
    fun msg(text: String) = "msg$SEP$text"

    fun parts(id: String): List<String> = id.split(SEP)
}

object MediaTree {
    private const val MAX_TABS = 4

    fun message(title: String, subtitle: String? = null) = Node(Ids.msg(title), title, subtitle, "device", browsable = false)

    /** The top level: the dashboards (several), or the only dashboard's columns. */
    fun root(targets: List<Target>, only: Dashboard?): List<Node> {
        if (targets.isEmpty()) {
            return listOf(message("Geen auto-dashboards", "Koppel een Homey in de app op je gsm en zet \"Tonen in de auto-app\" aan."))
        }
        if (targets.size == 1 && only != null) {
            val s = targets[0].server.id
            val columns = only.columns.mapIndexed { index, column ->
                Node(Ids.col(s, only.id, index), column.title.ifBlank { "Kolom ${index + 1}" }, null, firstIcon(column.sections.flatMap { it.items }), browsable = true)
            }
            return columns.ifEmpty { listOf(message("${only.name} is leeg", hiddenText(only))) }.take(MAX_TABS)
        }
        return targets.map { target ->
            val several = targets.map { it.server.id }.distinct().size > 1
            Node(
                Ids.dash(target.server.id, target.dashboard.id),
                target.dashboard.name.ifBlank { "Dashboard" },
                if (several) target.server.name else null,
                "dashboard",
                browsable = true,
            )
        }
    }

    /** A dashboard: its only column's items, or its columns as folders. */
    fun dashboard(server: Server, dashboard: Dashboard): List<Node> {
        if (dashboard.columns.size == 1) return column(server, dashboard, 0)
        if (dashboard.columns.isEmpty()) return listOf(message("${dashboard.name} is leeg", hiddenText(dashboard)))
        return dashboard.columns.mapIndexed { index, column ->
            Node(Ids.col(server.id, dashboard.id, index), column.title.ifBlank { "Kolom ${index + 1}" }, null, firstIcon(column.sections.flatMap { it.items }), browsable = true)
        }
    }

    /** A column: its items, under the widgets' titles. */
    fun column(server: Server, dashboard: Dashboard, index: Int): List<Node> {
        val column = dashboard.columns.getOrNull(index) ?: return listOf(message("Deze kolom bestaat niet meer"))
        return column.sections.flatMap { section ->
            section.items.map { item(server.id, dashboard.id, item = it).copy(group = section.title?.takeIf { title -> title.isNotBlank() }) }
        }.ifEmpty { listOf(message("Leeg")) }
    }

    fun item(s: String, d: String, item: Item): Node {
        val status = item.status?.takeIf { it.isNotBlank() }
        val toggle = item.toggle
        return when {
            item.type == "flow" -> Node(Ids.act(s, d, item.key, "flow"), item.name, if (item.available) "Flow · tik om te starten" else "Flow · kan niet gestart worden", "flow", false)
            item.type == "mood" -> Node(Ids.act(s, d, item.key, "mood"), item.name, listOfNotNull(status, "tik om in te stellen").joinToString(" · "), "mood", false)
            item.controls.isNotEmpty() -> Node(Ids.dev(s, d, item.key), item.name, status, item.icon, true)
            toggle != null -> Node(
                Ids.act(s, d, item.key, "toggle", toggle.capability),
                item.name,
                listOfNotNull(status, hint(toggle.capability, toggle.value)).joinToString(" · "),
                item.icon,
                false,
            )
            else -> Node(Ids.act(s, d, item.key, "info"), item.name, listOfNotNull(status, item.subtitle).joinToString(" · ").ifBlank { null }, item.icon, false)
        }
    }

    /** A device's own folder: per control a few tracks, grouped under the control's name. */
    fun device(s: String, d: String, item: Item): List<Node> = item.controls.flatMap { control -> control(s, d, item, control) }
        .ifEmpty { listOf(message(item.name, item.status)) }

    private fun control(s: String, d: String, item: Item, control: Control): List<Node> {
        val title = control.title.ifBlank { item.name }
        val now = control.text?.takeIf { it.isNotBlank() }
        val icon = item.icon
        return when (control.kind) {
            "toggle" -> listOf(
                Node(Ids.act(s, d, item.key, "toggle", control.capability), title, listOfNotNull(now, hint(control.capability, control.boolValue == true)).joinToString(" · "), icon, false, title),
            )
            "button" -> listOf(Node(Ids.act(s, d, item.key, "button", control.capability), title, "Tik om in te drukken", icon, false, title))
            "percent" -> percentSteps(control.capability).map { (value, label) ->
                val current = control.numberValue?.let { kotlin.math.abs(it - value) < 0.02 } == true
                Node(Ids.act(s, d, item.key, "set", control.capability, value.toString()), label, if (current) "✓ nu" else now?.let { "nu $it" }, icon, false, title)
            }
            "stepper" -> listOf(
                Node(Ids.act(s, d, item.key, "step", control.capability, "1"), "$title hoger", now?.let { "nu $it" }, icon, false, title),
                Node(Ids.act(s, d, item.key, "step", control.capability, "-1"), "$title lager", now?.let { "nu $it" }, icon, false, title),
            )
            "enum" -> control.options.map { option ->
                val current = option.id == control.stringValue || option.id == control.numberValue?.toString()
                Node(Ids.act(s, d, item.key, "set", control.capability, option.id), option.title.ifBlank { option.id }, if (current) "✓ nu" else null, icon, false, title)
            }
            else -> listOf(Node(Ids.act(s, d, item.key, "info", control.capability), title, now, icon, false, "Waarden"))
        }
    }

    fun percentSteps(capability: String): List<Pair<Double, String>> = if (capability.startsWith("windowcoverings")) {
        listOf(1.0 to "Open (100 %)", 0.75 to "75 %", 0.5 to "50 %", 0.25 to "25 %", 0.0 to "Dicht (0 %)")
    } else {
        listOf(1.0 to "100 %", 0.75 to "75 %", 0.5 to "50 %", 0.25 to "25 %", 0.1 to "10 %")
    }

    /** What a tap will do, for a yes/no. */
    fun hint(capability: String, value: Boolean): String = when (capability.substringBefore('.')) {
        "onoff" -> if (value) "tik om uit te zetten" else "tik om aan te zetten"
        "garagedoor_closed" -> if (value) "tik om te openen" else "tik om te sluiten"
        "locked" -> if (value) "tik om te ontgrendelen" else "tik om te vergrendelen"
        else -> if (value) "tik voor nee" else "tik voor ja"
    }

    /** A yes/no in words, after it was switched. */
    fun state(capability: String, value: Boolean): String = when (capability.substringBefore('.')) {
        "onoff" -> if (value) "aan" else "uit"
        "garagedoor_closed" -> if (value) "dicht" else "open"
        "locked" -> if (value) "vergrendeld" else "ontgrendeld"
        else -> if (value) "ja" else "nee"
    }

    private fun firstIcon(items: List<Item>) = items.firstOrNull()?.icon ?: "device"

    private fun hiddenText(dashboard: Dashboard) =
        if (dashboard.hidden.isNotEmpty()) "De auto kan ${dashboard.hidden.joinToString()} niet tonen." else null
}
