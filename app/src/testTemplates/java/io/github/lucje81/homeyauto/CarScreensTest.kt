package io.github.lucje81.homeyauto

import androidx.car.app.HandshakeInfo
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.car.app.testing.TestCarContext
import androidx.test.core.app.ApplicationProvider
import io.github.lucje81.homeyauto.car.CarState
import io.github.lucje81.homeyauto.car.CarUi
import io.github.lucje81.homeyauto.car.Choice
import io.github.lucje81.homeyauto.car.ConfirmScreen
import io.github.lucje81.homeyauto.car.DeviceScreen
import io.github.lucje81.homeyauto.car.HomeScreen
import io.github.lucje81.homeyauto.car.LiveDashboard
import io.github.lucje81.homeyauto.car.MoreScreen
import io.github.lucje81.homeyauto.car.OptionsScreen
import io.github.lucje81.homeyauto.car.PercentScreen
import io.github.lucje81.homeyauto.car.StepperScreen
import io.github.lucje81.homeyauto.car.SwitchScreen
import io.github.lucje81.homeyauto.car.keys
import io.github.lucje81.homeyauto.data.DashboardRef
import io.github.lucje81.homeyauto.data.Parse
import io.github.lucje81.homeyauto.data.Server
import io.github.lucje81.homeyauto.data.ServerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Builds every car screen from a dashboard as the server sends it. The template builders check Android Auto's rules,
// so a screen the car would refuse fails here.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarScreensTest {
    private lateinit var carContext: TestCarContext
    private lateinit var live: LiveDashboard
    private val server = Server("s1", "luc-homey", "https://luc-homey.example", "hac_test")
    private val pro = Server("s2", "Homey Pro", "https://luc-homeypro.example", "hac_test2")

    @Before
    fun setUp() {
        carContext = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        // As a car with tabs (Car App API 8) would say; the library sets this when the car connects.
        val classes = generateSequence<Class<*>>(carContext.javaClass) { it.superclass }.toList()
        val handshake = classes.flatMap { it.declaredMethods.asList() }.firstOrNull { it.name == "updateHandshakeInfo" }
        if (handshake != null) {
            handshake.isAccessible = true
            handshake.invoke(carContext, HandshakeInfo("com.google.android.projection.gearhead", 8))
        } else {
            val field = classes.flatMap { it.declaredFields.asList() }
                .first { it.name.contains("ApiLevel", ignoreCase = true) && it.type == Int::class.javaPrimitiveType }
            field.isAccessible = true
            field.setInt(carContext, 8)
        }
        assertEquals(8, carContext.carAppApiLevel)
        live = LiveDashboard(ServerStore(carContext), CoroutineScope(Dispatchers.Unconfined))
    }

    private fun dashboard(json: String = SAMPLE) = Parse.dashboard(JSONObject(json))

    private fun ready(json: String = SAMPLE, choices: Int = 2) {
        val d = dashboard(json)
        val all = listOf(Choice(server, DashboardRef(d.id, d.name)), Choice(pro, DashboardRef("db9", "Garage")))
        live.showForTest(CarState.Ready(server, d, live = true), all.take(choices))
    }

    @Test
    fun parsesEveryKind() {
        val d = dashboard()
        assertEquals(3, d.columns.size)
        assertEquals(listOf("Deurbel"), d.hidden)
        val kinds = d.items.flatMap { it.controls.asSequence() }.map { it.kind }.toSet()
        assertTrue(kinds.containsAll(listOf("toggle", "percent", "stepper", "enum", "value", "button")))
        assertEquals("Voordeur ontgrendelen?", d.item("w1:2")!!.controls[0].confirmOff)
        assertEquals("Alarm uitschakelen?", d.item("w7:0")!!.controls[0].confirm["disarmed"])
        assertEquals(20.5, d.item("w3:0")!!.controls[0].numberValue!!, 0.001)
    }

    @Test
    fun homeWithTabs() {
        ready()
        val screen = HomeScreen(carContext, live)
        for (tab in listOf(null, "c0", "c1", "c2", "switch")) {
            screen.activeTab = tab
            val template = screen.onGetTemplate()
            assertNull("tabs failed: ${screen.tabProblem}", screen.tabProblem)
            assertTrue("expected tabs, got $template", template is TabTemplate)
        }
    }

    @Test
    fun homeAsOneList() {
        ready(ONE_COLUMN, choices = 1)
        val template = HomeScreen(carContext, live).onGetTemplate()
        assertTrue(template is ListTemplate)
    }

    @Test
    fun homeAsListWithSwitch() {
        ready(ONE_COLUMN, choices = 2)
        // One column and another dashboard: tabs (the column and "Switch") where the car knows tabs.
        val template = HomeScreen(carContext, live).onGetTemplate()
        assertTrue(template is TabTemplate || template is ListTemplate)
    }

    @Test
    fun longListGetsMore() {
        ready(LONG, choices = 1)
        val screen = HomeScreen(carContext, live)
        val template = screen.onGetTemplate() as ListTemplate
        val rows = template.sectionedLists.flatMap { it.itemList.items }
        val limit = CarUi.listLimit(carContext)
        assertTrue("at most the car's limit ($limit): ${rows.size}", rows.size <= limit)
        if (limit < 9) assertEquals("Meer…", (rows.last() as Row).title.toString())
        val d = live.ready!!.dashboard
        val rest = d.columns[0].sections.map { it.copy(items = it.items.drop(minOf(limit - 1, 8))) }
        assertTrue(MoreScreen(carContext, live, "Lang", rest.keys()).onGetTemplate() is ListTemplate)
    }

    @Test
    fun otherStates() {
        live.showForTest(CarState.Loading, emptyList())
        assertTrue(HomeScreen(carContext, live).onGetTemplate() is ListTemplate)
        live.showForTest(CarState.NoServers, emptyList())
        assertTrue(HomeScreen(carContext, live).onGetTemplate() is MessageTemplate)
        live.showForTest(CarState.Problem("Homey is niet bereikbaar."), listOf(Choice(server, DashboardRef("a", "A")), Choice(pro, DashboardRef("b", "B"))))
        assertTrue(HomeScreen(carContext, live).onGetTemplate() is MessageTemplate)
        val choices = listOf(Choice(server, DashboardRef("a", "Auto")), Choice(pro, DashboardRef("b", "Garage")))
        live.showForTest(CarState.Choose(choices, emptyList()), choices)
        assertTrue(HomeScreen(carContext, live).onGetTemplate() is ListTemplate)
    }

    @Test
    fun deviceScreens() {
        ready()
        assertTrue(DeviceScreen(carContext, live, "w1:1").onGetTemplate() is ListTemplate) // light with dim
        assertTrue(DeviceScreen(carContext, live, "w1:2").onGetTemplate() is ListTemplate) // lock
        assertTrue(DeviceScreen(carContext, live, "w3:0").onGetTemplate() is ListTemplate) // thermostat
        assertTrue(DeviceScreen(carContext, live, "w7:0").onGetTemplate() is ListTemplate) // alarm, button
        assertTrue(DeviceScreen(carContext, live, "w9:0").onGetTemplate() is ListTemplate) // light group
        assertTrue(DeviceScreen(carContext, live, "nope").onGetTemplate() is MessageTemplate)
        assertTrue(PercentScreen(carContext, live, "w1:1", "dim").onGetTemplate() is ListTemplate)
        assertTrue(PercentScreen(carContext, live, "w8:0", "windowcoverings_set").onGetTemplate() is ListTemplate)
        assertTrue(StepperScreen(carContext, live, "w3:0", "target_temperature").onGetTemplate() is PaneTemplate)
        assertTrue(OptionsScreen(carContext, live, "w3:0", "thermostat_mode").onGetTemplate() is ListTemplate)
        assertTrue(OptionsScreen(carContext, live, "w7:0", "homealarm_state").onGetTemplate() is ListTemplate)
        assertTrue(ConfirmScreen(carContext, "Voordeur ontgrendelen?", "Ja", onYes = {}).onGetTemplate() is MessageTemplate)
        val switch: Template = SwitchScreen(carContext, live).onGetTemplate()
        assertTrue(switch is ListTemplate)
    }

    companion object {
        private fun device(key: String, name: String, icon: String, status: String, toggle: String?, controls: String = "[]") =
            """{"type":"device","key":"$key","name":"$name","deviceIds":["d-$key"],"icon":"$icon","status":"$status","available":true,"toggle":${toggle ?: "null"},"controls":$controls}"""

        private val ITEMS_OUTSIDE = listOf(
            device("w1:0", "Garagepoort", "garage", "Dicht", """{"capability":"garagedoor_closed","value":true}"""),
            device(
                "w1:1", "Oprit", "light", "Aan • 40 %", """{"capability":"onoff","value":true}""",
                """[{"kind":"toggle","capability":"onoff","title":"Aan","value":true,"text":"Aan"},{"kind":"percent","capability":"dim","title":"Dimniveau","value":0.4,"text":"40 %"}]""",
            ),
            device(
                "w1:2", "Voordeur", "lock", "Vergrendeld", null,
                """[{"kind":"toggle","capability":"locked","title":"Vergrendeld","value":true,"text":"Vergrendeld","confirmOff":"Voordeur ontgrendelen?"}]""",
            ),
        ).joinToString(",")

        val SAMPLE = """
        {"id":"db1","name":"Auto","hidden":["Deurbel"],"columns":[
          {"title":"Buiten","sections":[
            {"title":"Buiten","items":[$ITEMS_OUTSIDE]},
            {"title":"Flows","items":[{"type":"flow","key":"w2:0","id":"f1","advanced":false,"name":"Thuiskomen","icon":"flow","available":true}]},
            {"title":null,"items":[{"type":"mood","key":"w6:0","id":"m1","name":"Avond","icon":"mood","available":true,"status":"Woonkamer"}]}
          ]},
          {"title":"Thermostaat","sections":[
            {"title":"Thermostaat","items":[${device(
                "w3:0", "Thermostaat", "thermostat", "19,8 °C", null,
                """[{"kind":"stepper","capability":"target_temperature","title":"Doeltemperatuur","value":20.5,"text":"20,5 °C","min":5,"max":30,"step":0.5,"units":"°C","decimals":1},
                    {"kind":"value","capability":"measure_temperature","title":"Temperatuur","text":"19,8 °C"},
                    {"kind":"enum","capability":"thermostat_mode","title":"Modus","value":"heat","text":"Verwarmen","options":[{"id":"heat","title":"Verwarmen"},{"id":"off","title":"Uit"}]}]""",
            )}]},
            {"title":"Auto","items":[
              {"type":"value","key":"w4:0","name":"Batterij","subtitle":"Tesla","status":"81 %","icon":"sensor","deviceIds":["d5"]},
              {"type":"variable","key":"w5:0","id":"v1","name":"Vakantie","icon":"variable","available":true,"status":"Nee","toggle":{"capability":"value","value":false}},
              {"type":"value","key":"w5:1","name":"Teller","status":"3","icon":"variable"}
            ]}
          ]},
          {"title":"Beveiliging","sections":[
            {"title":"Alarm","items":[${device(
                "w7:0", "Alarm", "alarm", "Uitgeschakeld", null,
                """[{"kind":"enum","capability":"homealarm_state","title":"Alarm","value":"disarmed","text":"Uitgeschakeld","options":[{"id":"armed","title":"Ingeschakeld"},{"id":"disarmed","title":"Uitgeschakeld"}],"confirm":{"disarmed":"Alarm uitschakelen?"}},
                    {"kind":"button","capability":"button","title":"Sirene testen"}]""",
            )}]},
            {"title":"Rolluiken","items":[${device(
                "w8:0", "Rolluik", "blinds", "50 % open", null,
                """[{"kind":"percent","capability":"windowcoverings_set","title":"Positie","value":0.5,"text":"50 %"},{"kind":"enum","capability":"windowcoverings_state","title":"Beweging","value":"idle","text":"Stil","options":[{"id":"up","title":"Omhoog"},{"id":"idle","title":"Stop"},{"id":"down","title":"Omlaag"}]}]""",
            )}]},
            {"title":"Lichten","items":[{"type":"device","key":"w9:0","name":"Lichten Tuin","deviceIds":["l1","l2"],"icon":"light","status":"Aan • 1 van 2","available":true,"toggle":{"capability":"onoff","value":true},
              "controls":[{"kind":"toggle","capability":"onoff","title":"Aan/uit","value":true,"text":"1 van 2 aan"},{"kind":"percent","capability":"dim","title":"Helderheid","value":0.6,"text":"60 %"}]}]}
          ]}
        ]}
        """.trimIndent()

        val ONE_COLUMN = """
        {"id":"db2","name":"Garage","hidden":[],"columns":[{"title":"Garage","sections":[{"title":"Garage","items":[$ITEMS_OUTSIDE]}]}]}
        """.trimIndent()

        val LONG = """
        {"id":"db3","name":"Lang","hidden":[],"columns":[{"title":"Lang","sections":[{"title":"Alles","items":[${
            (0 until 9).joinToString(",") { device("w$it:0", "Licht $it", "light", "Uit", """{"capability":"onoff","value":false}""") }
        }]}]}]}
        """.trimIndent()
    }
}
