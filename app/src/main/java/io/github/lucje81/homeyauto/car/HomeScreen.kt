package io.github.lucje81.homeyauto.car

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels
import io.github.lucje81.homeyauto.R
import io.github.lucje81.homeyauto.data.Column
import io.github.lucje81.homeyauto.data.Dashboard

/**
 * The first screen in the car: the chosen dashboard. With several columns each becomes a tab (cars with Android Auto
 * that know tabs); otherwise one list. With more than one car dashboard (or Homey) a "Switch" tab or button chooses
 * another one.
 */
class HomeScreen(carContext: CarContext, private val live: LiveDashboard) : Screen(carContext) {
    private val rows = Rows(this, live)
    internal var activeTab: String? = null

    /** Why tabs could not be drawn the last time (the list is shown instead); for the tests. */
    internal var tabProblem: Throwable? = null

    init {
        follow(live)
    }

    override fun onGetTemplate(): Template = when (val state = live.state.value) {
        CarState.Loading -> ListTemplate.Builder().setTitle("Homey").setHeaderAction(Action.APP_ICON).setLoading(true).build()
        CarState.NoServers -> message("Koppel eerst een Homey: open de app Homey Auto op je gsm.", retry = false)
        is CarState.Problem -> message(state.message, retry = true)
        is CarState.Choose -> {
            val builder = ListTemplate.Builder().setTitle("Kies een dashboard").setHeaderAction(Action.APP_ICON)
            Choices.addTo(builder, carContext, state.choices, null) { live.select(it) }
            builder.build()
        }
        is CarState.Ready -> dashboard(state)
    }

    private fun message(text: String, retry: Boolean): Template {
        val builder = MessageTemplate.Builder(text).setTitle("Homey").setHeaderAction(Action.APP_ICON)
        if (retry) builder.addAction(Action.Builder().setTitle("Opnieuw").setOnClickListener { live.reload() }.build())
        if (live.choices.size > 1) {
            builder.addAction(Action.Builder().setTitle("Ander dashboard").setOnClickListener { screenManager.push(SwitchScreen(carContext, live)) }.build())
        }
        return builder.build()
    }

    private fun dashboard(state: CarState.Ready): Template {
        val columns = state.dashboard.columns
        val switchable = live.choices.size > 1
        val tabs = CarUi.apiLevel(carContext) >= CarAppApiLevels.LEVEL_6 &&
            (columns.size >= 2 || (switchable && columns.isNotEmpty()))
        if (tabs) {
            try {
                return tabs(state, switchable).also { tabProblem = null }
            } catch (error: RuntimeException) {
                tabProblem = error
                Log.w(TAG, "Tabs not possible, showing a list", error)
            }
        }
        return list(state, switchable)
    }

    private fun list(state: CarState.Ready, switchable: Boolean): Template {
        val dashboard = state.dashboard
        val builder = ListTemplate.Builder()
            .setTitle(if (state.live) dashboard.name else "${dashboard.name} · niet live")
            .setHeaderAction(Action.APP_ICON)
        val added = rows.addSections(builder, dashboard.columns.flatMap { it.sections }) { rest ->
            screenManager.push(MoreScreen(carContext, live, dashboard.name, rest.keys()))
        }
        if (!added) builder.setSingleList(ItemList.Builder().setNoItemsMessage(emptyText(dashboard)).build())
        if (switchable) {
            builder.setActionStrip(
                ActionStrip.Builder()
                    .addAction(Action.Builder().setTitle("Wisselen").setOnClickListener { screenManager.push(SwitchScreen(carContext, live)) }.build())
                    .build(),
            )
        }
        return builder.build()
    }

    private fun tabs(state: CarState.Ready, switchable: Boolean): Template {
        val columns = state.dashboard.columns
        val room = if (switchable) 3 else 4
        // At most four tabs: what doesn't fit joins the last column's tab.
        val shown = if (columns.size <= room) columns else {
            columns.take(room - 1) + Column(columns[room - 1].title, columns.drop(room - 1).flatMap { it.sections })
        }
        val ids = shown.indices.map { "c$it" } + if (switchable) listOf(SWITCH) else emptyList()
        val active = activeTab?.takeIf { it in ids } ?: ids.first()

        val builder = TabTemplate.Builder(object : TabTemplate.TabCallback {
            override fun onTabSelected(tabContentId: String) {
                activeTab = tabContentId
                invalidate()
            }
        })
        builder.setHeaderAction(Action.APP_ICON)
        shown.forEachIndexed { index, column ->
            val icon = column.sections.firstOrNull()?.items?.firstOrNull()?.icon ?: "device"
            builder.addTab(
                Tab.Builder()
                    .setTitle(column.title.ifBlank { "Kolom ${index + 1}" })
                    .setIcon(CarUi.icon(carContext, CarUi.iconRes(icon)))
                    .setContentId("c$index")
                    .build(),
            )
        }
        if (switchable) {
            builder.addTab(Tab.Builder().setTitle("Wisselen").setIcon(CarUi.icon(carContext, R.drawable.ic_swap)).setContentId(SWITCH).build())
        }

        val content = ListTemplate.Builder()
        if (active == SWITCH) {
            Choices.addTo(content, carContext, live.choices, state) { choice ->
                activeTab = null
                live.select(choice)
            }
        } else {
            val column = shown[active.removePrefix("c").toInt()]
            val added = rows.addSections(content, column.sections) { rest ->
                screenManager.push(MoreScreen(carContext, live, column.title, rest.keys()))
            }
            if (!added) content.setSingleList(ItemList.Builder().setNoItemsMessage("Leeg").build())
        }
        builder.setTabContents(TabContents.Builder(content.build()).build())
        builder.setActiveTabContentId(active)
        return builder.build()
    }

    private fun emptyText(dashboard: Dashboard): String =
        if (dashboard.hidden.isNotEmpty()) "Niets dat de auto kan tonen (${dashboard.hidden.joinToString()})." else "Dit dashboard is leeg."

    private companion object {
        const val TAG = "HomeyAuto"
        const val SWITCH = "switch"
    }
}

/** The car dashboards, per Homey; the shown one is marked. */
object Choices {
    fun addTo(builder: ListTemplate.Builder, context: CarContext, choices: List<Choice>, current: CarState.Ready?, onPick: (Choice) -> Unit) {
        if (choices.isEmpty()) {
            builder.setSingleList(ItemList.Builder().setNoItemsMessage("Geen auto-dashboards gevonden.").build())
            return
        }
        for ((_, group) in choices.groupBy { it.server.id }) {
            val list = ItemList.Builder()
            for (choice in group) {
                val shown = current != null && current.server.id == choice.server.id && current.dashboard.id == choice.dashboard.id
                list.addItem(
                    Row.Builder()
                        .setTitle(choice.dashboard.name.ifBlank { "Dashboard" })
                        .setImage(CarUi.icon(context, if (shown) R.drawable.ic_check else R.drawable.ic_dashboard))
                        .setOnClickListener { onPick(choice) }
                        .build(),
                )
            }
            builder.addSectionedList(SectionedItemList.create(list.build(), group.first().server.name))
        }
    }
}
