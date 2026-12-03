package io.github.lucje81.homeyauto.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Toggle
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.lucje81.homeyauto.R
import io.github.lucje81.homeyauto.data.HomeyException
import io.github.lucje81.homeyauto.data.Item
import io.github.lucje81.homeyauto.data.Section
import kotlinx.coroutines.launch
import org.json.JSONObject

// Shared by the screens: icons, how many rows the car allows, rows for items, and sending actions.

/** Draws the screen again whenever the dashboard changes, while it is visible. */
fun Screen.follow(live: LiveDashboard) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            live.state.collect { invalidate() }
        }
    }
}

/** The sections as item keys, so a screen showing them later finds the current items. */
fun List<Section>.keys(): List<Pair<String?, List<String>>> = map { section -> section.title to section.items.map { it.key } }

object CarUi {
    fun icon(context: CarContext, res: Int, tint: CarColor? = null): CarIcon {
        val builder = CarIcon.Builder(IconCompat.createWithResource(context, res))
        if (tint != null) builder.setTint(tint)
        return builder.build()
    }

    fun iconRes(name: String): Int = when (name) {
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
        else -> R.drawable.ic_device
    }

    /** The car's Car App API level (what it can show); 1 until the car has said. */
    fun apiLevel(context: CarContext): Int = runCatching { context.carAppApiLevel }.getOrDefault(CarAppApiLevels.LEVEL_1)

    /** How many rows a list may have here (the car decides; fewer while driving). */
    fun listLimit(context: CarContext): Int {
        if (apiLevel(context) < CarAppApiLevels.LEVEL_2) return 6
        return runCatching {
            context.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6).coerceAtLeast(2)
    }

    fun toast(context: CarContext, text: String) {
        CarToast.makeText(context, text, CarToast.LENGTH_LONG).show()
    }
}

/** Rows for the items of a dashboard, on [screen], acting through [live]. */
class Rows(private val screen: Screen, private val live: LiveDashboard) {
    private val context: CarContext get() = screen.carContext

    /**
     * Adds [sections] to [builder], as many rows as the car allows. What doesn't fit goes behind a "More" row
     * (a screen of its own, which does the same). Returns false when there was nothing to add.
     */
    fun addSections(builder: ListTemplate.Builder, sections: List<Section>, onMore: (List<Section>) -> Unit): Boolean {
        val limit = CarUi.listLimit(context)
        val total = sections.sumOf { it.items.size }
        val room = if (total > limit) limit - 1 else limit
        var used = 0
        val shown = mutableListOf<Section>()
        val rest = mutableListOf<Section>()
        for (section in sections) {
            val fits = (room - used).coerceAtLeast(0)
            when {
                fits >= section.items.size -> shown += section
                fits > 0 -> {
                    shown += section.copy(items = section.items.take(fits))
                    rest += section.copy(items = section.items.drop(fits))
                }
                else -> rest += section
            }
            used += minOf(fits, section.items.size)
        }
        if (shown.isEmpty() && rest.isEmpty()) return false
        shown.forEachIndexed { index, section ->
            val list = ItemList.Builder()
            for (item in section.items) list.addItem(row(item))
            if (index == shown.lastIndex && rest.isNotEmpty()) list.addItem(moreRow(rest, onMore))
            builder.addSectionedList(SectionedItemList.create(list.build(), section.title?.takeIf { it.isNotBlank() } ?: " "))
        }
        if (shown.isEmpty()) {
            builder.setSingleList(ItemList.Builder().addItem(moreRow(rest, onMore)).build())
        }
        return true
    }

    private fun moreRow(rest: List<Section>, onMore: (List<Section>) -> Unit): Row = Row.Builder()
        .setTitle("Meer…")
        .addText("${rest.sumOf { it.items.size }} andere")
        .setBrowsable(true)
        .setOnClickListener { onMore(rest) }
        .build()

    fun row(item: Item): Row {
        val builder = Row.Builder().setTitle(item.name.ifBlank { " " })
        val on = item.toggle?.value == true
        builder.setImage(CarUi.icon(context, CarUi.iconRes(item.icon), if (on) onColor(item) else null))
        val toggle = item.toggle
        when {
            item.type == "flow" -> {
                builder.addText(if (item.available) "Tik om te starten" else "Kan niet gestart worden")
                builder.setOnClickListener { if (item.available) run(item, "flow") }
            }
            item.type == "mood" -> {
                builder.addText(item.status?.takeIf { it.isNotBlank() } ?: "Mood")
                builder.setOnClickListener { run(item, "mood") }
            }
            item.controls.isNotEmpty() -> {
                item.status?.takeIf { it.isNotBlank() }?.let { builder.addText(it) }
                builder.setBrowsable(true)
                builder.setOnClickListener { screen.screenManager.push(DeviceScreen(context, live, item.key)) }
            }
            toggle != null -> {
                item.status?.takeIf { it.isNotBlank() }?.let { builder.addText(it) }
                builder.setToggle(
                    Toggle.Builder { checked -> switch(item, toggle.capability, checked, if (checked) null else toggle.confirmOff) }
                        .setChecked(toggle.value)
                        .build(),
                )
            }
            else -> {
                item.status?.takeIf { it.isNotBlank() }?.let { builder.addText(it) }
                item.subtitle?.takeIf { it.isNotBlank() }?.let { builder.addText(it) }
            }
        }
        return builder.build()
    }

    private fun onColor(item: Item): CarColor = when (item.icon) {
        "light" -> CarColor.YELLOW
        "garage", "lock", "alarm" -> CarColor.GREEN
        else -> CarColor.BLUE
    }

    /** A yes/no for [item] (all its devices), after [confirm] if given. */
    fun switch(item: Item, capability: String, value: Boolean, confirm: String?) {
        if (confirm != null) {
            screen.screenManager.push(ConfirmScreen(context, confirm, "Ja", onYes = { switch(item, capability, value, null) }, onNo = { screen.invalidate() }))
            return
        }
        live.change(item.key) { current ->
            current.copy(
                toggle = current.toggle?.let { if (it.capability == capability) it.copy(value = value) else it },
                controls = current.controls.map { if (it.capability == capability && it.kind == "toggle") it.copy(boolValue = value) else it },
            )
        }
        if (item.type == "variable") send(item, JSONObject().put("type", "variable").put("id", item.id).put("value", value))
        else setCapability(item, capability, value)
    }

    fun setCapability(item: Item, capability: String, value: Any, done: String? = null) {
        val bodies = item.deviceIds.map { deviceId ->
            JSONObject().put("type", "capability").put("deviceId", deviceId).put("capability", capability).put("value", value)
        }
        send(item, *bodies.toTypedArray(), done = done)
    }

    private fun run(item: Item, type: String) {
        send(item, JSONObject().put("type", type).put("id", item.id), done = if (type == "flow") "${item.name} gestart" else "${item.name} ingesteld")
    }

    private fun send(item: Item, vararg bodies: JSONObject, done: String? = null) {
        val context = context
        live.launch {
            try {
                for (body in bodies) live.act(body)
                if (done != null) CarUi.toast(context, done)
            } catch (error: HomeyException) {
                CarUi.toast(context, "${item.name}: ${error.message}")
                live.refresh()
            }
        }
    }
}
