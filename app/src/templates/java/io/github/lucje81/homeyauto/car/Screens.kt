package io.github.lucje81.homeyauto.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.lucje81.homeyauto.R
import io.github.lucje81.homeyauto.data.Control
import io.github.lucje81.homeyauto.data.Item
import io.github.lucje81.homeyauto.data.Section
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private fun gone(): Template =
    MessageTemplate.Builder("Dit staat niet meer op het dashboard.").setTitle("Homey").setHeaderAction(Action.BACK).build()

private fun LiveDashboard.item(key: String): Item? = ready?.dashboard?.item(key)

private fun Item.control(capability: String): Control? = controls.firstOrNull { it.capability == capability }

/** A device's own screen: its switches, and rows that open a choice, a level or − and +. */
class DeviceScreen(carContext: CarContext, private val live: LiveDashboard, private val key: String) : Screen(carContext) {
    private val rows = Rows(this, live)

    init {
        follow(live)
    }

    override fun onGetTemplate(): Template {
        val item = live.item(key) ?: return gone()
        val list = ItemList.Builder()
        // What can be operated first; readings after it, as far as the car allows.
        val controls = item.controls.sortedBy { if (it.kind == "value") 1 else 0 }.take(CarUi.listLimit(carContext))
        for (control in controls) list.addItem(row(item, control))
        if (controls.isEmpty()) list.setNoItemsMessage(item.status?.takeIf { it.isNotBlank() } ?: "Niets te bedienen.")
        return ListTemplate.Builder().setTitle(item.name.ifBlank { "Apparaat" }).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }

    private fun row(item: Item, control: Control): Row {
        val builder = Row.Builder().setTitle(control.title.ifBlank { " " })
        val text = control.text?.takeIf { it.isNotBlank() }
        when (control.kind) {
            "toggle" -> {
                text?.let { builder.addText(it) }
                builder.setToggle(
                    Toggle.Builder { checked -> rows.switch(item, control.capability, checked, if (checked) null else control.confirmOff) }
                        .setChecked(control.boolValue == true)
                        .build(),
                )
            }
            "button" -> {
                builder.addText("Tik om in te drukken")
                builder.setOnClickListener { rows.setCapability(item, control.capability, true, done = "${control.title}: ingedrukt") }
            }
            "percent" -> {
                text?.let { builder.addText(it) }
                builder.setBrowsable(true).setOnClickListener { screenManager.push(PercentScreen(carContext, live, key, control.capability)) }
            }
            "stepper" -> {
                text?.let { builder.addText(it) }
                builder.setBrowsable(true).setOnClickListener { screenManager.push(StepperScreen(carContext, live, key, control.capability)) }
            }
            "enum" -> {
                text?.let { builder.addText(it) }
                builder.setBrowsable(true).setOnClickListener { screenManager.push(OptionsScreen(carContext, live, key, control.capability)) }
            }
            else -> text?.let { builder.addText(it) }
        }
        return builder.build()
    }
}

/** A level (0–100 %): brightness, a blind's position, volume, as a few fixed steps. */
class PercentScreen(
    carContext: CarContext,
    private val live: LiveDashboard,
    private val key: String,
    private val capability: String,
) : Screen(carContext) {
    private val rows = Rows(this, live)

    init {
        follow(live)
    }

    override fun onGetTemplate(): Template {
        val item = live.item(key) ?: return gone()
        val control = item.control(capability) ?: return gone()
        val steps = if (capability.startsWith("windowcoverings")) {
            listOf(1.0 to "Open (100 %)", 0.75 to "75 %", 0.5 to "50 %", 0.25 to "25 %", 0.0 to "Dicht (0 %)")
        } else {
            listOf(1.0 to "100 %", 0.75 to "75 %", 0.5 to "50 %", 0.25 to "25 %", 0.1 to "10 %")
        }
        val list = ItemList.Builder()
        for ((value, label) in steps.take(CarUi.listLimit(carContext))) {
            val row = Row.Builder().setTitle(label).setOnClickListener {
                rows.setCapability(item, capability, value)
                live.change(key) { current ->
                    current.copy(controls = current.controls.map {
                        if (it.capability == capability) it.copy(numberValue = value, text = "${(value * 100).roundToLong()} %") else it
                    })
                }
                screenManager.pop()
            }
            val now = control.numberValue
            if (now != null && abs(now - value) < 0.02) row.setImage(CarUi.icon(carContext, R.drawable.ic_check))
            list.addItem(row.build())
        }
        return ListTemplate.Builder().setTitle("${item.name}: ${control.title}").setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** A number with − and + (a thermostat's target). Quick taps are sent as one change. */
class StepperScreen(
    carContext: CarContext,
    private val live: LiveDashboard,
    private val key: String,
    private val capability: String,
) : Screen(carContext) {
    private val rows = Rows(this, live)
    private var pending: Double? = null
    private var sending: Job? = null

    init {
        follow(live)
    }

    override fun onGetTemplate(): Template {
        val item = live.item(key) ?: return gone()
        val control = item.control(capability) ?: return gone()
        val pane = Pane.Builder()
        pane.addRow(Row.Builder().setTitle(control.title.ifBlank { "Ingesteld" }).addText(format(pending ?: control.numberValue, control)).build())
        for (reading in item.controls.filter { it.kind == "value" }.take(2)) {
            pane.addRow(Row.Builder().setTitle(reading.title.ifBlank { " " }).addText(reading.text ?: "–").build())
        }
        pane.addAction(Action.Builder().setTitle("−").setOnClickListener { nudge(item, control, -1) }.build())
        pane.addAction(Action.Builder().setTitle("+").setOnClickListener { nudge(item, control, 1) }.build())
        return PaneTemplate.Builder(pane.build()).setTitle(item.name.ifBlank { control.title }).setHeaderAction(Action.BACK).build()
    }

    private fun nudge(item: Item, control: Control, direction: Int) {
        val step = control.step?.takeIf { it > 0 } ?: 0.5
        val base = pending ?: control.numberValue ?: control.min ?: 0.0
        var next = Math.round((base + direction * step) / step) * step
        control.min?.let { next = maxOf(it, next) }
        control.max?.let { next = minOf(it, next) }
        pending = next
        invalidate()
        sending?.cancel()
        sending = live.launch {
            delay(800)
            val value = pending ?: return@launch
            rows.setCapability(item, capability, value)
            live.change(key) { current ->
                current.copy(controls = current.controls.map {
                    if (it.capability == capability) it.copy(numberValue = value, text = format(value, it)) else it
                })
            }
            pending = null
        }
    }

    private fun format(value: Double?, control: Control): String {
        if (value == null) return "–"
        val number = String.format(Locale.forLanguageTag("nl-BE"), "%.${control.decimals.coerceIn(0, 2)}f", value)
        return control.units?.let { "$number $it" } ?: number
    }
}

/** A choice (a mode); the alarm asks first before it is switched off. */
class OptionsScreen(
    carContext: CarContext,
    private val live: LiveDashboard,
    private val key: String,
    private val capability: String,
) : Screen(carContext) {
    private val rows = Rows(this, live)

    init {
        follow(live)
    }

    override fun onGetTemplate(): Template {
        val item = live.item(key) ?: return gone()
        val control = item.control(capability) ?: return gone()
        val list = ItemList.Builder()
        for (option in control.options.take(CarUi.listLimit(carContext))) {
            val row = Row.Builder().setTitle(option.title.ifBlank { option.id }).setOnClickListener {
                val question = control.confirm[option.id]
                if (question != null) {
                    screenManager.push(ConfirmScreen(carContext, question, "Ja", onYes = { choose(item, option.id, option.title) }))
                } else {
                    choose(item, option.id, option.title)
                }
            }
            if (option.id == control.stringValue || option.id == control.numberValue?.toString()) {
                row.setImage(CarUi.icon(carContext, R.drawable.ic_check))
            }
            list.addItem(row.build())
        }
        if (control.options.isEmpty()) list.setNoItemsMessage("Geen keuzes.")
        return ListTemplate.Builder().setTitle("${item.name}: ${control.title}").setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }

    private fun choose(item: Item, id: String, title: String) {
        rows.setCapability(item, capability, id)
        live.change(key) { current ->
            current.copy(controls = current.controls.map { if (it.capability == capability) it.copy(stringValue = id, text = title) else it })
        }
        screenManager.pop()
    }
}

/** "Are you sure?" before unlocking a door or switching off the alarm. Leaving it any other way counts as no. */
class ConfirmScreen(
    carContext: CarContext,
    private val question: String,
    private val yes: String,
    private val onYes: () -> Unit,
    private val onNo: () -> Unit = {},
) : Screen(carContext) {
    private var answered = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (!answered) onNo()
            }
        })
    }

    override fun onGetTemplate(): Template = MessageTemplate.Builder(question)
        .setTitle("Bevestigen")
        .setHeaderAction(Action.BACK)
        .addAction(Action.Builder().setTitle(yes).setOnClickListener {
            answered = true
            screenManager.pop()
            onYes()
        }.build())
        .addAction(Action.Builder().setTitle("Nee").setOnClickListener {
            answered = true
            screenManager.pop()
            onNo()
        }.build())
        .build()
}

/** Another car dashboard, of this Homey or another one. */
class SwitchScreen(carContext: CarContext, private val live: LiveDashboard) : Screen(carContext) {
    private var loading = true
    private var problems: List<String> = emptyList()

    init {
        lifecycleScope.launch {
            problems = live.refreshChoices()
            loading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder().setTitle("Kies een dashboard").setHeaderAction(Action.BACK)
        if (loading) return builder.setLoading(true).build()
        if (live.choices.isEmpty() && problems.isNotEmpty()) {
            return builder.setSingleList(ItemList.Builder().setNoItemsMessage(problems.first()).build()).build()
        }
        Choices.addTo(builder, carContext, live.choices, live.ready) { choice ->
            live.select(choice)
            screenManager.popToRoot()
        }
        return builder.build()
    }
}

/** The rows that didn't fit on the screen before it. */
class MoreScreen(
    carContext: CarContext,
    private val live: LiveDashboard,
    private val title: String,
    private val keys: List<Pair<String?, List<String>>>,
) : Screen(carContext) {
    private val rows = Rows(this, live)

    init {
        follow(live)
    }

    override fun onGetTemplate(): Template {
        val dashboard = live.ready?.dashboard
        val sections = keys.mapNotNull { (sectionTitle, itemKeys) ->
            Section(sectionTitle, itemKeys.mapNotNull { dashboard?.item(it) }).takeIf { it.items.isNotEmpty() }
        }
        val builder = ListTemplate.Builder().setTitle(title.ifBlank { "Meer" }).setHeaderAction(Action.BACK)
        val added = rows.addSections(builder, sections) { rest ->
            screenManager.push(MoreScreen(carContext, live, title, rest.keys()))
        }
        if (!added) builder.setSingleList(ItemList.Builder().setNoItemsMessage("Niets meer.").build())
        return builder.build()
    }
}
