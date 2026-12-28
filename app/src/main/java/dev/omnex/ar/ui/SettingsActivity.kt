/*
 * OMNEX AR — settings.
 * Player callsign, preferred team, control sensitivity, haptics/sound, tracking override and
 * the persisted last host. Saved to DataStore on every change; no apply button needed.
 */
package dev.omnex.ar.ui

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.omnex.ar.data.PlayerSettings
import dev.omnex.ar.data.SettingsStore
import dev.omnex.ar.engine.Team
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class SettingsActivity : AppCompatActivity() {

    private lateinit var store: SettingsStore
    private lateinit var current: PlayerSettings
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(applicationContext)
        current = runBlocking { store.current() }

        val scroll = ScrollView(this)
        val column = UiKit.column(this, 22f)
        scroll.addView(column)
        setContentView(UiKit.holoScreen(this, scroll))

        column.addView(UiKit.title(this, "SETTINGS", 26f))
        column.addView(UiKit.spacer(this, 18f))

        column.addView(UiKit.label(this, "CALLSIGN"))
        val nameField = EditText(this).apply {
            setText(current.playerName)
            typeface = UiKit.MONO
            setTextColor(UiKit.TEXT)
            setHintTextColor(UiKit.TEXT_DIM)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            background = UiKit.panelDrawable(this@SettingsActivity, 0xFF0A1220.toInt(), UiKit.PANEL_STROKE, 8f)
            setPadding(UiKit.dp(context, 14f), UiKit.dp(context, 12f), UiKit.dp(context, 14f), UiKit.dp(context, 12f))
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    current = current.copy(playerName = text.toString().uppercase().take(14).ifBlank { "OPERATOR" })
                    persist()
                }
            }
        }
        column.addView(nameField)
        column.addView(UiKit.spacer(this, 18f))

        column.addView(UiKit.label(this, "PREFERRED TEAM"))
        val teamRow = UiKit.row(this).apply { gravity = Gravity.START }
        val teamButtons = mutableMapOf<Team, TextView>()
        fun refreshTeam() {
            teamButtons.forEach { (team, view) ->
                view.background = UiKit.ripple(
                    this,
                    if (current.team == team) accentFor(team) else 0xFF0A1420.toInt(),
                    accentFor(team) or 0x33000000,
                    8f,
                    accentFor(team),
                )
                view.setTextColor(if (current.team == team) android.graphics.Color.BLACK else accentFor(team))
            }
        }
        for (team in listOf(Team.CYAN, Team.MAGENTA)) {
            val btn = UiKit.button(this, team.label.uppercase(), accentFor(team), outlined = true) {
                current = current.copy(team = team)
                refreshTeam()
                persist()
            }
            val lp = LinearLayout.LayoutParams(0, UiKit.dp(this@SettingsActivity, 46f), 1f).apply { marginEnd = UiKit.dp(this@SettingsActivity, 8f) }
            btn.layoutParams = lp
            teamButtons[team] = btn
            teamRow.addView(btn)
        }
        refreshTeam()
        column.addView(teamRow)
        column.addView(UiKit.spacer(this, 18f))

        column.addView(UiKit.label(this, "AIM SENSITIVITY  ×${"%.2f".format(current.sensitivity)}"))
        val sensitivityLabel = column.getChildAt(column.childCount - 1) as TextView
        val seek = SeekBar(this).apply {
            max = 21
            progress = ((current.sensitivity - 0.4f) * 10f).toInt().coerceIn(0, 21)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val value = 0.4f + progress * 0.1f
                    current = current.copy(sensitivity = value)
                    sensitivityLabel.text = "AIM SENSITIVITY  ×${"%.2f".format(value)}"
                }

                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = persist()
            })
        }
        column.addView(seek)
        column.addView(UiKit.spacer(this, 8f))

        column.addView(switchRow("HAPTIC FEEDBACK", current.hapticsEnabled) { enabled ->
            current = current.copy(hapticsEnabled = enabled)
            persist()
        })
        column.addView(switchRow("SOUND EFFECTS", current.soundEnabled) { enabled ->
            current = current.copy(soundEnabled = enabled)
            persist()
        })
        column.addView(switchRow("FORCE COMPASS ARENA TRACKING (skip ARCore)", current.forceSensorTracking) { enabled ->
            current = current.copy(forceSensorTracking = enabled)
            persist()
        })

        column.addView(UiKit.spacer(this, 24f))
        column.addView(UiKit.button(this, "BACK", UiKit.CYAN, outlined = true) { finish() })
        column.addView(UiKit.spacer(this, 24f))
    }

    private fun accentFor(team: Team): Int = when (team) {
        Team.CYAN -> UiKit.CYAN
        Team.MAGENTA -> UiKit.MAGENTA
        Team.NONE -> UiKit.AMBER
    }

    private fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = UiKit.row(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, UiKit.dp(context, 10f), 0, UiKit.dp(context, 10f))
        }
        val labelView = UiKit.label(this, label, 13f, UiKit.TEXT).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        @Suppress("DEPRECATION")
        val toggle = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.addView(labelView)
        row.addView(toggle)
        return row
    }

    private fun persist() {
        val snapshot = current
        scope.launch { store.update { snapshot } }
    }
}
