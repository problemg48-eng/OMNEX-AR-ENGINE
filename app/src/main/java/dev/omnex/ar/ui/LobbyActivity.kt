/*
 * OMNEX AR — multiplayer lobby.
 * Three paths in one screen: host a room (LAN WebSocket host + UDP beacon), join a discovered
 * room on the same Wi-Fi/hotspot, or join by explicit IP. Team, mode and bot count are chosen
 * here; the chosen values travel to GameActivity as intent extras.
 */
package dev.omnex.ar.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.omnex.ar.data.PlayerSettings
import dev.omnex.ar.data.SettingsStore
import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.MatchConfig
import dev.omnex.ar.engine.Team
import dev.omnex.ar.net.DiscoveredLobby
import dev.omnex.ar.net.HostSession
import dev.omnex.ar.net.LanBrowser
import dev.omnex.ar.net.WsServer
import kotlinx.coroutines.runBlocking

class LobbyActivity : AppCompatActivity() {

    private lateinit var store: SettingsStore
    private lateinit var settings: PlayerSettings

    private var selectedMode: GameMode = GameMode.LOCAL
    private var selectedTeam: Team = Team.CYAN
    private var botCount: Int = 2

    private lateinit var statusView: TextView
    private lateinit var peerView: TextView
    private lateinit var startButton: TextView
    private lateinit var modeButtons: MutableMap<GameMode, TextView>
    private lateinit var botRow: LinearLayout

    private val browser = LanBrowser()
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            refreshHostStatus()
            handler.postDelayed(this, 600L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(applicationContext)
        settings = runBlocking { store.current() }
        selectedTeam = if (settings.team == Team.NONE) Team.CYAN else settings.team

        val scroll = ScrollView(this)
        val column = UiKit.column(this, 20f)
        scroll.addView(column)
        setContentView(UiKit.holoScreen(this, scroll))

        column.addView(UiKit.title(this, "MULTIPLAYER LOBBY", 24f))
        column.addView(UiKit.label(this, "OPERATOR ${settings.playerName} · LAN / HOTSPOT · WebSocket", 10f))
        column.addView(UiKit.spacer(this, 14f))

        // --- mode picker ---
        column.addView(UiKit.label(this, "MODE"))
        modeButtons = mutableMapOf()
        val modeFlow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (rowModes in listOf(listOf(GameMode.PRACTICE, GameMode.LOCAL, GameMode.ONLINE), listOf(GameMode.PRIVATE, GameMode.TEAM_BATTLE, GameMode.FREE_PLAY))) {
            val row = UiKit.row(this)
            for (mode in rowModes) {
                val btn = UiKit.button(this, mode.label, UiKit.CYAN, outlined = true) {
                    selectedMode = mode
                    refreshModeButtons()
                }
                btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
                btn.layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(this@LobbyActivity, 48f), 1f).apply {
                    marginEnd = UiKit.dp(this@LobbyActivity, 6f)
                    bottomMargin = UiKit.dp(this@LobbyActivity, 6f)
                }
                modeButtons[mode] = btn
                row.addView(btn)
            }
            modeFlow.addView(row)
        }
        column.addView(modeFlow)
        refreshModeButtons()
        column.addView(UiKit.spacer(this, 8f))

        // --- team picker ---
        column.addView(UiKit.label(this, "YOUR TEAM"))
        val teamRow = UiKit.row(this)
        val teamButtons = mutableMapOf<Team, TextView>()
        for (team in listOf(Team.CYAN, Team.MAGENTA)) {
            val accent = if (team == Team.CYAN) UiKit.CYAN else UiKit.MAGENTA
            val btn = UiKit.button(this, team.label.uppercase(), accent, outlined = true) {
                selectedTeam = team
                for ((t, v) in teamButtons) styleTeamButton(v, t, t == selectedTeam)
            }
            btn.layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(this@LobbyActivity, 44f), 1f).apply { marginEnd = UiKit.dp(this@LobbyActivity, 6f) }
            teamButtons[team] = btn
            teamRow.addView(btn)
            styleTeamButton(btn, team, team == selectedTeam)
        }
        column.addView(teamRow)
        column.addView(UiKit.spacer(this, 8f))

        // --- bot count (only meaningful when hosting a mode that allows bots) ---
        botRow = UiKit.row(this)
        column.addView(botRow)
        column.addView(UiKit.spacer(this, 8f))

        column.addView(UiKit.divider(this))

        // --- host ---
        column.addView(UiKit.label(this, "HOST A ROOM"))
        column.addView(UiKit.label(this, "Runs the authoritative match on this phone. Peers on the same Wi-Fi or your hotspot find it automatically.", 11f))
        column.addView(UiKit.spacer(this, 8f))
        column.addView(fill(UiKit.button(this, "◈  HOST ROOM (${selectedMode.label.uppercase()})", UiKit.CYAN) { hostRoom() }))
        column.addView(UiKit.spacer(this, 8f))
        statusView = UiKit.label(this, "not hosting", 11f, UiKit.TEXT_DIM)
        column.addView(statusView)
        peerView = UiKit.label(this, "", 11f, UiKit.LIME)
        column.addView(peerView)
        startButton = UiKit.button(this, "▶  START MATCH", UiKit.MAGENTA) { startHostedMatch() }.apply {
            visibility = android.view.View.GONE
        }
        column.addView(startButton)

        column.addView(UiKit.divider(this))

        // --- join ---
        column.addView(UiKit.label(this, "JOIN A ROOM"))
        column.addView(fill(UiKit.button(this, "⟳  SCAN LOCAL NETWORK", UiKit.LIME, outlined = true) { scanLan() }))
        column.addView(UiKit.spacer(this, 8f))
        val ipField = EditText(this).apply {
            hint = "192.168.1.42:${WsServer.DEFAULT_PORT}"
            typeface = UiKit.MONO
            setTextColor(UiKit.TEXT)
            setHintTextColor(UiKit.TEXT_DIM)
            inputType = InputType.TYPE_CLASS_TEXT
            background = UiKit.panelDrawable(this@LobbyActivity, 0xFF0A1220.toInt(), UiKit.PANEL_STROKE, 8f)
            setPadding(UiKit.dp(context, 14f), UiKit.dp(context, 12f), UiKit.dp(context, 14f), UiKit.dp(context, 12f))
            if (settings.lastHost.isNotEmpty()) setText(settings.lastHost)
        }
        column.addView(ipField)
        column.addView(UiKit.spacer(this, 8f))
        column.addView(fill(UiKit.button(this, "→  JOIN BY ADDRESS", UiKit.AMBER, outlined = true) {
            val raw = ipField.text.toString().trim()
            if (raw.isEmpty()) {
                statusView.text = "enter host:port first"
                return@button
            }
            val host = raw.substringBefore(':')
            val port = raw.substringAfter(':', WsServer.DEFAULT_PORT.toString()).toIntOrNull() ?: WsServer.DEFAULT_PORT
            joinRoom(host, port)
        }))
        column.addView(UiKit.spacer(this, 10f))
        column.addView(fill(UiKit.button(this, "←  BACK", UiKit.TEXT, outlined = true) { finish() }))
        column.addView(UiKit.spacer(this, 24f))

        refreshBots()
    }

    override fun onResume() {
        super.onResume()
        handler.post(poll)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(poll)
        browser.stop()
    }

    private fun fill(view: android.view.View): android.view.View {
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return view
    }

    private fun styleTeamButton(view: TextView, team: Team, active: Boolean) {
        val accent = if (team == Team.CYAN) UiKit.CYAN else UiKit.MAGENTA
        view.background = UiKit.ripple(this, if (active) accent else 0xFF0A1420.toInt(), accent or 0x33000000, 8f, accent)
        view.setTextColor(if (active) android.graphics.Color.BLACK else accent)
    }

    private fun refreshModeButtons() {
        modeButtons.forEach { (mode, view) ->
            val active = mode == selectedMode
            view.background = UiKit.ripple(this, if (active) UiKit.CYAN else 0xFF0A1420.toInt(), UiKit.CYAN or 0x33000000, 8f, UiKit.CYAN)
            view.setTextColor(if (active) android.graphics.Color.BLACK else UiKit.CYAN)
        }
        refreshBots()
    }

    private fun refreshBots() {
        botRow.removeAllViews()
        botRow.visibility = if (selectedMode.botsAllowed) LinearLayout.VISIBLE else LinearLayout.GONE
        if (!selectedMode.botsAllowed) return
        botRow.addView(UiKit.label(this, "BOTS ", 12f, UiKit.TEXT).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f)
        })
        for (count in listOf(0, 1, 2, 3, 5)) {
            val active = count == botCount
            val btn = TextView(this).apply {
                text = count.toString()
                typeface = UiKit.MONO
                gravity = Gravity.CENTER
                setTextColor(if (active) android.graphics.Color.BLACK else UiKit.AMBER)
                background = UiKit.ripple(this@LobbyActivity, if (active) UiKit.AMBER else 0xFF0A1420.toInt(), UiKit.AMBER or 0x33000000, 6f, UiKit.AMBER)
                setOnClickListener {
                    botCount = count
                    refreshBots()
                }
                layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(this@LobbyActivity, 40f), 1f).apply { marginEnd = UiKit.dp(this@LobbyActivity, 4f) }
            }
            botRow.addView(btn)
        }
    }

    private fun hostRoom() {
        HostSession.stop()
        val bots = if (selectedMode.botsAllowed) botCount else 0
        val config = MatchConfig(
            mode = selectedMode,
            durationSeconds = 300,
            teamSize = 4,
            botCount = bots,
            seed = System.currentTimeMillis(),
        )
        val host = HostSession.start(config, "${settings.playerName}'S ARENA")
        if (host == null) {
            statusView.text = "could not bind port ${WsServer.DEFAULT_PORT} — close the other host first"
            startButton.visibility = android.view.View.GONE
            return
        }
        statusView.text = "HOSTING ${selectedMode.label.uppercase()} · port ${WsServer.DEFAULT_PORT} · join at your Wi-Fi IP:${WsServer.DEFAULT_PORT}"
        startButton.visibility = android.view.View.VISIBLE
    }

    private fun refreshHostStatus() {
        val host = HostSession.host ?: return
        val world = host.world
        val names = world.players.values.filter { !it.isBot }.joinToString(", ") { "${it.name}[${it.team.label}]" }
        peerView.text = "LOBBY (${world.players.size}/${world.config.maxPlayers}): ${names.ifEmpty { "waiting for peers…" }}"
    }

    private fun startHostedMatch() {
        val host = HostSession.host ?: return
        val config = host.config
        val intent = Intent(this, GameActivity::class.java).apply {
            putExtra(GameActivity.EXTRA_HOST_MODE, true)
            putExtra(GameActivity.EXTRA_HOST_ADDRESS, "127.0.0.1")
            putExtra(GameActivity.EXTRA_PORT, WsServer.DEFAULT_PORT)
            putExtra(GameActivity.EXTRA_PLAYER_NAME, settings.playerName)
            putExtra(GameActivity.EXTRA_TEAM, selectedTeam.name)
            putExtra(GameActivity.EXTRA_MODE, config.mode.name)
            putExtra(GameActivity.EXTRA_DURATION, config.durationSeconds)
            putExtra(GameActivity.EXTRA_BOTS, config.botCount)
            putExtra(GameActivity.EXTRA_SEED, config.seed)
            putExtra(GameActivity.EXTRA_HOST_BEGINS, true)
        }
        startActivity(intent)
    }

    private fun scanLan() {
        statusView.text = "scanning local network…"
        if (!browser.start { lobbies -> runOnUiThread { renderDiscovered(lobbies) } }) {
            statusView.text = "UDP scan unavailable on this device — use JOIN BY ADDRESS"
        }
    }

    private fun renderDiscovered(lobbies: List<DiscoveredLobby>) {
        if (lobbies.isEmpty()) {
            statusView.text = "scanning… no rooms yet (host must be on the same Wi-Fi/hotspot)"
            return
        }
        statusView.text = "found ${lobbies.size} room(s) — tap to join"
        // Show discovered rooms under the scan button by replacing the button area text.
        val first = lobbies.first()
        statusView.setOnClickListener { joinRoom(first.host, first.port) }
        statusView.text = "FOUND: ${first.name} @ ${first.host}:${first.port} (${first.players}/${first.maxPlayers}) — TAP TO JOIN"
    }

    private fun joinRoom(host: String, port: Int) {
        HostSession.stop()
        browser.stop()
        val intent = Intent(this, GameActivity::class.java).apply {
            putExtra(GameActivity.EXTRA_HOST_MODE, false)
            putExtra(GameActivity.EXTRA_HOST_ADDRESS, host)
            putExtra(GameActivity.EXTRA_PORT, port)
            putExtra(GameActivity.EXTRA_PLAYER_NAME, settings.playerName)
            putExtra(GameActivity.EXTRA_TEAM, selectedTeam.name)
            putExtra(GameActivity.EXTRA_MODE, selectedMode.name)
            putExtra(GameActivity.EXTRA_DURATION, 300)
            putExtra(GameActivity.EXTRA_BOTS, 0)
            putExtra(GameActivity.EXTRA_SEED, 0L)
            putExtra(GameActivity.EXTRA_HOST_BEGINS, false)
        }
        runBlocking { store.update { it.copy(lastHost = "$host:$port") } }
        startActivity(intent)
    }
}
