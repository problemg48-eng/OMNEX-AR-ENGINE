/*
 * OMNEX AR — main menu.
 * Animated holo backdrop, title block, and the four entries: play (practice), multiplayer
 * lobby, settings, diagnostics. No account, no sign-in, no network on this screen.
 */
package dev.omnex.ar.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.omnex.ar.data.SettingsStore
import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.MatchConfig
import dev.omnex.ar.net.HostSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class MainActivity : AppCompatActivity() {

    private lateinit var store: SettingsStore
    private lateinit var profileLine: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(applicationContext)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setVerticalScrollBarEnabled(false)
        }
        val column = UiKit.column(this, 22f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scroll.addView(column)

        column.addView(UiKit.spacer(this, 48f))

        val emblem = TextView(this).apply {
            text = "◈"
            typeface = UiKit.MONO
            textSize = 54f
            setTextColor(UiKit.CYAN)
            gravity = Gravity.CENTER
        }
        column.addView(emblem)

        column.addView(UiKit.title(this, "OMNEX", 34f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        column.addView(UiKit.title(this, "I N D E P E N D E N T   A R   G A M E   E N G I N E", 12f, UiKit.CYAN).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.42f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        column.addView(UiKit.spacer(this, 10f))

        profileLine = UiKit.label(this, "OPERATOR // loading", 12f, UiKit.TEXT_DIM).apply { gravity = Gravity.CENTER }
        column.addView(profileLine)

        column.addView(UiKit.spacer(this, 34f))

        column.addView(fill(UiKit.button(this, "▸  PLAY — PRACTICE ARENA", UiKit.CYAN) { startPractice() }))
        column.addView(UiKit.spacer(this, 12f))
        column.addView(fill(UiKit.button(this, "◈  MULTIPLAYER LOBBY", UiKit.MAGENTA, outlined = true) {
            startActivity(Intent(this@MainActivity, LobbyActivity::class.java))
        }))
        column.addView(UiKit.spacer(this, 12f))
        column.addView(fill(UiKit.button(this, "⚙  SETTINGS", UiKit.TEXT, outlined = true) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }))
        column.addView(UiKit.spacer(this, 12f))
        column.addView(fill(UiKit.button(this, "⛭  DEVICE DIAGNOSTICS", UiKit.LIME, outlined = true) {
            startActivity(Intent(this@MainActivity, DiagnosticsActivity::class.java))
        }))

        column.addView(UiKit.spacer(this, 34f))
        column.addView(UiKit.label(this, "API 24+ · MARKER AR · SENSOR FALLBACK · CAMERA LOCAL", 10f, UiKit.TEXT_DIM).apply {
            gravity = Gravity.CENTER
        })

        setContentView(UiKit.holoScreen(this, scroll))

        // Staggered entrance.
        for (i in 0 until column.childCount) {
            val child = column.getChildAt(i)
            child.alpha = 0f
            child.translationY = UiKit.dp(this, 18f).toFloat()
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(40L * i)
                .setDuration(320L)
                .start()
        }
    }

    override fun onResume() {
        super.onResume()
        val settings = runBlocking { store.current() }
        profileLine.text = "OPERATOR // ${settings.playerName} · ${settings.team.label.uppercase()} · ${settings.preferredMode.label.uppercase()}"
    }

    private fun fill(view: View): View {
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return view
    }

    private fun startPractice() {
        // Practice always runs locally: host on loopback with bots, zero network dependency.
        val settings = runBlocking { store.current() }
        HostSession.stop()
        val config = MatchConfig(
            mode = GameMode.PRACTICE,
            durationSeconds = 180,
            teamSize = 4,
            botCount = 3,
            seed = System.currentTimeMillis(),
        )
        val intent = Intent(this, GameActivity::class.java).apply {
            putExtra(GameActivity.EXTRA_HOST_MODE, true)
            putExtra(GameActivity.EXTRA_HOST_ADDRESS, "127.0.0.1")
            putExtra(GameActivity.EXTRA_PORT, dev.omnex.ar.net.WsServer.DEFAULT_PORT)
            putExtra(GameActivity.EXTRA_PLAYER_NAME, settings.playerName)
            putExtra(GameActivity.EXTRA_TEAM, settings.team.name)
            putExtra(GameActivity.EXTRA_MODE, config.mode.name)
            putExtra(GameActivity.EXTRA_DURATION, config.durationSeconds)
            putExtra(GameActivity.EXTRA_BOTS, config.botCount)
            putExtra(GameActivity.EXTRA_SEED, config.seed)
        }
        startActivity(intent)
    }
}
