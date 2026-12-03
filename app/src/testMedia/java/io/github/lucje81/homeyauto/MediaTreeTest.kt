package io.github.lucje81.homeyauto

import io.github.lucje81.homeyauto.data.DashboardRef
import io.github.lucje81.homeyauto.data.Parse
import io.github.lucje81.homeyauto.data.Server
import io.github.lucje81.homeyauto.media.HomeyMediaService
import io.github.lucje81.homeyauto.media.Ids
import io.github.lucje81.homeyauto.media.MediaTree
import io.github.lucje81.homeyauto.media.Target
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaTreeTest {
    private val server = Server("s1", "luc-homey", "https://luc-homey.example", "hac_test")
    private val dashboard = Parse.dashboard(JSONObject(SAMPLE))

    @Test
    fun rootWithOneDashboardShowsItsColumns() {
        val root = MediaTree.root(listOf(Target(server, DashboardRef("db1", "Auto"))), dashboard)
        assertEquals(listOf("Buiten", "Klimaat"), root.map { it.title })
        assertTrue(root.all { it.browsable })
    }

    @Test
    fun rootWithSeveralDashboards() {
        val pro = Server("s2", "Homey Pro", "https://pro.example", "hac_2")
        val root = MediaTree.root(listOf(Target(server, DashboardRef("db1", "Auto")), Target(pro, DashboardRef("db9", "Garage"))), null)
        assertEquals(listOf("Auto", "Garage"), root.map { it.title })
        assertEquals("Homey Pro", root[1].subtitle)
        assertEquals("dash", Ids.parts(root[1].id)[0])
    }

    @Test
    fun columnItems() {
        val nodes = MediaTree.column(server, dashboard, 0)
        val garage = nodes.first { it.title == "Garagepoort" }
        assertFalse(garage.browsable)
        assertEquals("Dicht · tik om te openen", garage.subtitle)
        assertEquals("Buiten", garage.group)
        assertEquals(listOf("act", "s1", "db1", "w1:0", "toggle", "garagedoor_closed", ""), Ids.parts(garage.id))
        assertTrue(nodes.first { it.title == "Oprit" }.browsable) // dimmable: its own folder
        assertEquals("flow", Ids.parts(nodes.first { it.title == "Thuiskomen" }.id)[4])
    }

    @Test
    fun deviceFolder() {
        val oprit = MediaTree.device("s1", "db1", dashboard.item("w1:1")!!)
        assertEquals(1 + 5, oprit.size) // on/off and five levels
        val thermostat = MediaTree.device("s1", "db1", dashboard.item("w3:0")!!)
        assertTrue(thermostat.any { it.title == "Doeltemperatuur hoger" })
        assertTrue(thermostat.any { it.title == "Verwarmen" && it.subtitle == "✓ nu" })
    }

    @Test
    fun serviceStarts() {
        val service = Robolectric.buildService(HomeyMediaService::class.java).create().get()
        val root = service.onGetRoot("com.google.android.projection.gearhead", 0, null)
        assertEquals(Ids.ROOT, root.rootId)
        service.onDestroy()
    }

    companion object {
        val SAMPLE = """
        {"id":"db1","name":"Auto","hidden":[],"columns":[
          {"title":"Buiten","sections":[
            {"title":"Buiten","items":[
              {"type":"device","key":"w1:0","name":"Garagepoort","deviceIds":["d1"],"icon":"garage","status":"Dicht","available":true,"toggle":{"capability":"garagedoor_closed","value":true},"controls":[]},
              {"type":"device","key":"w1:1","name":"Oprit","deviceIds":["d2"],"icon":"light","status":"Aan • 40 %","available":true,"toggle":{"capability":"onoff","value":true},
               "controls":[{"kind":"toggle","capability":"onoff","title":"Aan","value":true,"text":"Aan"},{"kind":"percent","capability":"dim","title":"Dimniveau","value":0.4,"text":"40 %"}]}
            ]},
            {"title":"Flows","items":[{"type":"flow","key":"w2:0","id":"f1","name":"Thuiskomen","icon":"flow","available":true}]}
          ]},
          {"title":"Klimaat","sections":[
            {"title":null,"items":[{"type":"device","key":"w3:0","name":"Thermostaat","deviceIds":["d3"],"icon":"thermostat","status":"19,8 °C","available":true,"toggle":null,
              "controls":[{"kind":"stepper","capability":"target_temperature","title":"Doeltemperatuur","value":20.5,"text":"20,5 °C","min":5,"max":30,"step":0.5,"units":"°C","decimals":1},
                          {"kind":"enum","capability":"thermostat_mode","title":"Modus","value":"heat","text":"Verwarmen","options":[{"id":"heat","title":"Verwarmen"},{"id":"off","title":"Uit"}]}]}]}
          ]}
        ]}
        """.trimIndent()
    }
}
