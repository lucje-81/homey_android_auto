package io.github.lucje81.homeyauto.phone

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.lucje81.homeyauto.data.HomeyClient
import io.github.lucje81.homeyauto.data.HomeyException
import io.github.lucje81.homeyauto.data.Server
import io.github.lucje81.homeyauto.data.ServerStore
import kotlinx.coroutines.launch

/**
 * The app on the phone: link a Homey (from the dashboard's "Open in the Homey Auto app" link, or by hand), see the
 * linked ones and remove them, and how to get the app into Android Auto.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var store: ServerStore
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ServerStore(this)
        setContentView(layout())
        refresh()
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    // homeyauto://pair?url=…&token=…&name=…
    private fun handle(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "homeyauto" || uri.host != "pair") return
        setIntent(Intent(this, MainActivity::class.java)) // not again after rotating
        val url = uri.getQueryParameter("url")
        val token = uri.getQueryParameter("token")
        val name = uri.getQueryParameter("name")?.takeIf { it.isNotBlank() } ?: "Homey"
        if (url.isNullOrBlank() || token.isNullOrBlank()) {
            Toast.makeText(this, "Deze koppellink is onvolledig.", Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Homey koppelen")
            .setMessage("\"$name\" ($url) toevoegen aan Homey Auto?")
            .setPositiveButton("Koppelen") { _, _ -> link(name, url, token) }
            .setNegativeButton("Annuleren", null)
            .show()
    }

    private fun link(name: String, url: String, token: String) {
        val server = Server("", name, url.trim().trimEnd('/'), token.trim())
        lifecycleScope.launch {
            try {
                val dashboards = HomeyClient(server).dashboards()
                store.add(name, url, token)
                refresh()
                val text = when (dashboards.size) {
                    0 -> "Gekoppeld. Er staat nog geen dashboard in de auto-app: zet \"Tonen in de auto-app\" aan in het dashboardmenu."
                    1 -> "Gekoppeld. In de auto: ${dashboards[0].name}."
                    else -> "Gekoppeld. In de auto: ${dashboards.joinToString { it.name }}."
                }
                MaterialAlertDialogBuilder(this@MainActivity).setTitle(name).setMessage(text).setPositiveButton("OK", null).show()
            } catch (error: HomeyException) {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Koppelen mislukt")
                    .setMessage("${error.message}\n\nToch bewaren? (Bijvoorbeeld als je nu niet thuis bent en het adres alleen thuis werkt.)")
                    .setPositiveButton("Toch bewaren") { _, _ ->
                        store.add(name, url, token)
                        refresh()
                    }
                    .setNegativeButton("Annuleren", null)
                    .show()
            }
        }
    }

    private fun refresh() {
        list.removeAllViews()
        val servers = store.servers()
        if (servers.isEmpty()) {
            list.addView(text("Nog geen Homey gekoppeld. Open in het webdashboard Instellingen → Auto-app → Gsm koppelen, op deze gsm."))
        }
        for (server in servers) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(16))
            }
            card.addView(text(server.name, bold = true, size = 18f))
            card.addView(text(server.url, size = 13f))
            val status = text("Bezig met controleren…", size = 13f)
            card.addView(status)
            val remove = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                this.text = "Verwijderen"
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(server.name)
                        .setMessage("Verwijderen uit Homey Auto? Ontkoppel de gsm ook in het webdashboard, dan werkt de sleutel nergens meer.")
                        .setPositiveButton("Verwijderen") { _, _ ->
                            store.remove(server.id)
                            refresh()
                        }
                        .setNegativeButton("Annuleren", null)
                        .show()
                }
            }
            card.addView(remove, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            list.addView(card)
            lifecycleScope.launch {
                status.text = try {
                    val dashboards = HomeyClient(server).dashboards()
                    if (dashboards.isEmpty()) "Bereikbaar, maar nog geen auto-dashboards." else "In de auto: ${dashboards.joinToString { it.name }}"
                } catch (error: HomeyException) {
                    error.message ?: "Niet bereikbaar"
                }
            }
        }
    }

    private fun addByHand() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun field(hint: String, type: Int) = EditText(this).apply {
            this.hint = hint
            inputType = type
            form.addView(this)
        }
        val name = field("Naam (bv. Homey Pro)", InputType.TYPE_CLASS_TEXT)
        val url = field("Adres (https://…)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val token = field("Sleutel (hac_…)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        MaterialAlertDialogBuilder(this)
            .setTitle("Homey toevoegen")
            .setView(form)
            .setPositiveButton("Koppelen") { _, _ ->
                if (url.text.isNotBlank() && token.text.isNotBlank()) link(name.text.toString(), url.text.toString(), token.text.toString())
            }
            .setNegativeButton("Annuleren", null)
            .show()
    }

    private fun layout(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(32))
        }
        column.addView(text("Homey Auto", bold = true, size = 28f))
        column.addView(text("Je Homey-dashboards in Android Auto. Welke dashboards in de auto komen, kies je in het webdashboard: dashboardmenu → \"Tonen in de auto-app\"."))
        column.addView(heading("Gekoppelde Homeys"))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list)
        column.addView(MaterialButton(this).apply {
            text = "Homey toevoegen"
            setOnClickListener { addByHand() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        column.addView(heading("In de auto zetten"))
        column.addView(
            text(
                "Deze app komt niet uit de Play Store, dus Android Auto verbergt hem tot je dat toelaat (één keer):\n\n" +
                    "1. Open de instellingen van Android Auto op je gsm (Instellingen → Verbonden apparaten → Verbindingsvoorkeuren → Android Auto).\n" +
                    "2. Tik onderaan 10 keer op \"Versie\" tot de ontwikkelaarsinstellingen aan staan.\n" +
                    "3. Menu (⋮) rechtsboven → Instellingen voor ontwikkelaars → zet \"Onbekende bronnen\" aan.\n" +
                    "4. Terug in de instellingen van Android Auto → \"Launcher aanpassen\": vink Homey Auto aan.\n\n" +
                    "Daarna staat Homey Auto tussen je andere apps in de auto.",
            ),
        )
        return ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        }
    }

    private fun heading(value: String) = text(value, bold = true, size = 18f).apply { setPadding(0, dp(24), 0, dp(8)) }

    private fun text(value: String, bold: Boolean = false, size: Float = 15f) = TextView(this).apply {
        text = value
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
