/*
 * OMNEX AR — device diagnostics.
 * Renders the live HardwareCapabilities report, the compatibility matrix and recent match
 * history. Every line is a real probe read on this device at screen-open time.
 */
package dev.omnex.ar.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.omnex.ar.data.AppDatabase
import dev.omnex.ar.diag.CapabilityReport
import dev.omnex.ar.diag.HardwareCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

class DiagnosticsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val column = UiKit.column(this, 18f)
        scroll.addView(column)
        setContentView(UiKit.holoScreen(this, scroll))

        column.addView(UiKit.title(this, "DEVICE DIAGNOSTICS", 22f))
        column.addView(UiKit.spacer(this, 8f))

        val report = HardwareCapabilities.collect(this)
        val reportText = HardwareCapabilities.render(report)
        val matrix = HardwareCapabilities.compatibilityMatrix(this, report)

        column.addView(UiKit.label(this, "COMPATIBILITY MATRIX (this device)", 12f, UiKit.CYAN))
        column.addView(UiKit.spacer(this, 6f))
        for ((feature, status) in matrix) {
            val supported = status.startsWith("SUPPORTED") || status.startsWith("PRESENT") || status.startsWith("READY") || status.startsWith("AVAILABLE")
            val line = TextView(this).apply {
                text = "• $feature\n    → $status"
                typeface = UiKit.MONO_REGULAR
                textSize = 11.5f
                setTextColor(if (supported) UiKit.LIME else UiKit.AMBER)
                setLineSpacing(UiKit.dp(context, 2f).toFloat(), 1f)
                setPadding(0, UiKit.dp(context, 4f), 0, UiKit.dp(context, 4f))
            }
            column.addView(line)
        }

        column.addView(UiKit.spacer(this, 10f))
        column.addView(UiKit.divider(this))
        column.addView(UiKit.label(this, "FULL REPORT", 12f, UiKit.CYAN))
        column.addView(UiKit.spacer(this, 6f))
        val reportView = TextView(this).apply {
            text = reportText
            typeface = UiKit.MONO_REGULAR
            textSize = 11f
            setTextColor(UiKit.TEXT)
            setLineSpacing(UiKit.dp(context, 3f).toFloat(), 1f)
            setTextIsSelectable(true)
        }
        column.addView(reportView)

        column.addView(UiKit.spacer(this, 12f))
        column.addView(UiKit.button(this, "⧉  COPY REPORT", UiKit.LIME, outlined = true) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("OMNEX AR report", reportText))
            android.widget.Toast.makeText(this, "Report copied", android.widget.Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })

        column.addView(UiKit.divider(this))
        column.addView(UiKit.label(this, "LOCAL MATCH HISTORY", 12f, UiKit.CYAN))
        val historyView = UiKit.label(this, "loading…", 11f)
        column.addView(historyView)

        CoroutineScope(Dispatchers.IO).launch {
            val dao = AppDatabase.get(applicationContext).matchDao()
            val records = dao.recent(10)
            val total = dao.count()
            val kills = dao.totalKills()
            val deaths = dao.totalDeaths()
            val text = buildString {
                append("matches=$total kills=$kills deaths=$deaths\n")
                if (records.isEmpty()) append("no matches recorded yet")
                records.forEach { r ->
                    append("\n${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(Date(r.playedAtMillis))} ")
                    append("${r.mode} C${r.cyanScore}/M${r.magentaScore}/S${r.soloScore} ")
                    append("K${r.myKills} D${r.myDeaths} ${r.trackingKind}")
                }
            }
            withContext(Dispatchers.Main) { historyView.text = text }
        }

        column.addView(UiKit.spacer(this, 18f))
        column.addView(UiKit.button(this, "←  BACK", UiKit.CYAN, outlined = true) { finish() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        column.addView(UiKit.spacer(this, 20f))
    }
}
