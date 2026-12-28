/*
 * OMNEX AR — results screen.
 * Reads the final result from intent extras, writes one MatchRecord to Room, shows team
 * scores, the ranking table and career totals.
 */
package dev.omnex.ar.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import dev.omnex.ar.data.AppDatabase
import dev.omnex.ar.data.MatchRecord
import dev.omnex.ar.engine.Team
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class ResultsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        val column = UiKit.column(this, 20f)
        scroll.addView(column)
        setContentView(UiKit.holoScreen(this, scroll))

        val mode = intent.getStringExtra(EXTRA_MODE) ?: "FREE_PLAY"
        val cyan = intent.getIntExtra(EXTRA_CYAN, 0)
        val magenta = intent.getIntExtra(EXTRA_MAGENTA, 0)
        val solo = intent.getIntExtra(EXTRA_SOLO, 0)
        val myId = intent.getStringExtra(EXTRA_LOCAL_ID) ?: ""
        val tracking = intent.getStringExtra(EXTRA_TRACKING) ?: "unknown"
        val duration = intent.getIntExtra(EXTRA_DURATION, 0)
        val ranking = parseRanking(intent.getStringExtra(EXTRA_RANKING))

        val mine = ranking.firstOrNull { it.id == myId }
        val myKills = mine?.kills ?: 0
        val myDeaths = mine?.deaths ?: 0

        val winnerText = when {
            cyan > magenta && cyan > solo -> "CYAN VICTORY"
            magenta > cyan && magenta > solo -> "MAGENTA VICTORY"
            solo > cyan && solo > magenta -> "SOLO VICTORY"
            else -> "DRAW"
        }

        column.addView(UiKit.spacer(this, 18f))
        column.addView(UiKit.title(this, "MATCH COMPLETE", 14f, UiKit.CYAN).apply { gravity = Gravity.CENTER })
        column.addView(UiKit.title(this, winnerText, 30f).apply { gravity = Gravity.CENTER })
        column.addView(UiKit.label(this, "$mode · ${duration}s · tracking=$tracking", 11f).apply { gravity = Gravity.CENTER })
        column.addView(UiKit.spacer(this, 16f))

        val scoreRow = UiKit.row(this)
        scoreRow.addView(scoreCard("CYAN", cyan, UiKit.CYAN))
        scoreRow.addView(scoreCard("MAGENTA", magenta, UiKit.MAGENTA))
        scoreRow.addView(scoreCard("SOLO", solo, UiKit.AMBER))
        column.addView(scoreRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        column.addView(UiKit.spacer(this, 16f))
        column.addView(UiKit.label(this, "RANKING"))
        column.addView(UiKit.spacer(this, 6f))
        if (ranking.isEmpty()) {
            column.addView(UiKit.label(this, "no player data reported", 12f))
        } else {
            ranking.forEachIndexed { index, row ->
                val teamColor = when (row.team) {
                    Team.CYAN -> UiKit.CYAN
                    Team.MAGENTA -> UiKit.MAGENTA
                    Team.NONE -> UiKit.AMBER
                }
                val line = UiKit.label(
                    this,
                    "%2d. %-14s %s   K %02d  D %02d".format(index + 1, row.name.take(14), row.team.label.take(1), row.kills, row.deaths),
                    13f,
                    teamColor,
                )
                column.addView(line)
            }
        }

        column.addView(UiKit.spacer(this, 18f))
        val historyView = UiKit.label(this, "saving to local history…", 11f)
        column.addView(historyView)

        CoroutineScope(Dispatchers.IO).launch {
            val db = AppDatabase.get(applicationContext)
            db.matchDao().insert(
                MatchRecord(
                    mode = mode,
                    cyanScore = cyan,
                    magentaScore = magenta,
                    soloScore = solo,
                    myKills = myKills,
                    myDeaths = myDeaths,
                    durationSeconds = duration,
                    trackingKind = tracking,
                    playedAtMillis = System.currentTimeMillis(),
                ),
            )
            val count = db.matchDao().count()
            val totalKills = db.matchDao().totalKills()
            val totalDeaths = db.matchDao().totalDeaths()
            runOnUiThread {
                historyView.text = "CAREER: ${count} matches · ${totalKills} kills · ${totalDeaths} deaths"
            }
        }

        column.addView(UiKit.spacer(this, 22f))
        column.addView(UiKit.button(this, "▸  RETURN TO MENU", UiKit.CYAN) { finish() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        column.addView(UiKit.spacer(this, 22f))
    }

    private fun scoreCard(label: String, score: Int, color: Int): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = UiKit.panelDrawable(this@ResultsActivity, 0xFF0A1220.toInt(), color, 10f)
            setPadding(0, UiKit.dp(context, 12f), 0, UiKit.dp(context, 12f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(context, 6f)
            }
        }
        card.addView(UiKit.label(this, label, 11f, color).apply { gravity = Gravity.CENTER })
        card.addView(UiKit.title(this, score.toString(), 28f, UiKit.TEXT).apply { gravity = Gravity.CENTER })
        return card
    }

    private data class Row(val id: String, val name: String, val team: Team, val kills: Int, val deaths: Int)

    private fun parseRanking(raw: String?): List<Row> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val o: JSONObject = array.getJSONObject(i)
                Row(
                    id = o.optString("id"),
                    name = o.optString("n"),
                    team = Team.fromWire(o.optString("team")),
                    kills = o.optInt("k"),
                    deaths = o.optInt("d"),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_CYAN = "cyan"
        const val EXTRA_MAGENTA = "magenta"
        const val EXTRA_SOLO = "solo"
        const val EXTRA_LOCAL_ID = "localId"
        const val EXTRA_TRACKING = "tracking"
        const val EXTRA_DURATION = "duration"
        const val EXTRA_RANKING = "ranking"
    }
}
