/*
 * OMNEX AR — wire protocol (JSON over WebSocket).
 * Compact keys: a 15 Hz snapshot for 8 players must stay well under a Wi-Fi MTU burst, and
 * phones on a hotspot are not a fat pipe.
 */
package dev.omnex.ar.net

import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.GameWorld
import dev.omnex.ar.engine.MatchPhase
import dev.omnex.ar.engine.MatchResult
import dev.omnex.ar.engine.PlayerState
import dev.omnex.ar.engine.Team
import dev.omnex.ar.engine.Vec3
import org.json.JSONArray
import org.json.JSONObject

sealed class Incoming {
    data class Welcome(
        val id: String,
        val name: String,
        val mode: GameMode,
        val durationSeconds: Int,
        val team: Team,
        val seed: Long,
    ) : Incoming()

    data class Lobby(val players: List<LobbyPlayer>) : Incoming()
    data class Countdown(val startsInMillis: Long) : Incoming()
    data class Snapshot(
        val phase: MatchPhase,
        val remainingSeconds: Int,
        val players: List<RemotePlayer>,
        val beams: List<RemoteBeam>,
    ) : Incoming()

    data class Hit(val shooterId: String, val victimId: String, val damage: Int, val headshot: Boolean, val victimHealth: Int) : Incoming()
    data class Ended(val result: RemoteResult) : Incoming()
    data class Pong(val clientTime: Long, val serverTime: Long) : Incoming()
    data class Error(val message: String) : Incoming()
    data class Unknown(val type: String) : Incoming()
}

data class LobbyPlayer(val id: String, val name: String, val team: Team, val isBot: Boolean, val ready: Boolean)

data class RemotePlayer(
    val id: String,
    val name: String,
    val team: Team,
    val position: Vec3,
    val aim: Vec3,
    val health: Int,
    val alive: Boolean,
    val kills: Int,
    val deaths: Int,
    val isBot: Boolean,
)

data class RemoteBeam(val from: Vec3, val to: Vec3, val team: Team, val ageMillis: Long)

data class RemoteResult(val cyan: Int, val magenta: Int, val solo: Int, val ranking: List<RemotePlayer>)

object Protocol {

    const val VERSION = 1

    // ---- client -> server -------------------------------------------------

    fun hello(name: String, team: Team): String = JSONObject()
        .put("t", "hello")
        .put("v", VERSION)
        .put("n", name)
        .put("team", team.name)
        .toString()

    fun input(position: Vec3, aim: Vec3): String = JSONObject()
        .put("t", "input")
        .put("p", doubleArrayOf(position.x.toDouble(), position.y.toDouble(), position.z.toDouble()))
        .put("a", doubleArrayOf(aim.x.toDouble(), aim.y.toDouble(), aim.z.toDouble()))
        .toString()

    fun fire(): String = JSONObject().put("t", "fire").toString()

    fun ping(clientTime: Long): String = JSONObject().put("t", "ping").put("ts", clientTime).toString()

    fun requestStart(): String = JSONObject().put("t", "begin").toString()

    fun leave(): String = JSONObject().put("t", "leave").toString()

    // ---- server -> client -------------------------------------------------

    fun welcome(id: String, name: String, mode: GameMode, durationSeconds: Int, team: Team, seed: Long): String =
        JSONObject()
            .put("t", "welcome")
            .put("id", id)
            .put("n", name)
            .put("mode", mode.name)
            .put("duration", durationSeconds)
            .put("team", team.name)
            .put("seed", seed)
            .put("v", VERSION)
            .toString()

    fun lobby(players: Collection<PlayerState>): String {
        val array = JSONArray()
        for (p in players) {
            array.put(
                JSONObject()
                    .put("id", p.id)
                    .put("n", p.name)
                    .put("team", p.team.name)
                    .put("bot", p.isBot)
                    .put("ready", p.connected),
            )
        }
        return JSONObject().put("t", "lobby").put("players", array).toString()
    }

    fun countdown(startsInMillis: Long): String =
        JSONObject().put("t", "start").put("in", startsInMillis).toString()

    fun snapshot(world: GameWorld, nowMillis: Long): String {
        val players = JSONArray()
        for (p in world.players.values) {
            players.put(
                JSONObject()
                    .put("id", p.id)
                    .put("n", p.name)
                    .put("team", p.team.name)
                    .put("p", doubleArrayOf(p.position.x.toDouble(), p.position.y.toDouble(), p.position.z.toDouble()))
                    .put("a", doubleArrayOf(p.aim.x.toDouble(), p.aim.y.toDouble(), p.aim.z.toDouble()))
                    .put("hp", p.health)
                    .put("alive", p.alive)
                    .put("k", p.kills)
                    .put("d", p.deaths)
                    .put("bot", p.isBot),
            )
        }
        val beams = JSONArray()
        for (b in world.beams) {
            beams.put(
                JSONObject()
                    .put("f", doubleArrayOf(b.origin.x.toDouble(), b.origin.y.toDouble(), b.origin.z.toDouble()))
                    .put("t2", doubleArrayOf(b.end.x.toDouble(), b.end.y.toDouble(), b.end.z.toDouble()))
                    .put("team", b.team.name)
                    .put("age", nowMillis - b.bornAtMillis),
            )
        }
        return JSONObject()
            .put("t", "snap")
            .put("phase", world.phase.name)
            .put("rem", world.remainingSeconds(nowMillis))
            .put("players", players)
            .put("beams", beams)
            .toString()
    }

    fun hit(shooterId: String, victimId: String, damage: Int, headshot: Boolean, victimHealth: Int): String =
        JSONObject()
            .put("t", "hit")
            .put("by", shooterId)
            .put("victim", victimId)
            .put("dmg", damage)
            .put("head", headshot)
            .put("hp", victimHealth)
            .toString()

    fun ended(result: MatchResult): String {
        val array = JSONArray()
        for (p in result.ranking) {
            array.put(
                JSONObject()
                    .put("id", p.id)
                    .put("n", p.name)
                    .put("team", p.team.name)
                    .put("k", p.kills)
                    .put("d", p.deaths),
            )
        }
        return JSONObject()
            .put("t", "end")
            .put("cyan", result.cyan)
            .put("magenta", result.magenta)
            .put("solo", result.solo)
            .put("rank", array)
            .toString()
    }

    fun pong(clientTime: Long, serverTime: Long): String =
        JSONObject().put("t", "pong").put("ts", clientTime).put("now", serverTime).toString()

    fun error(message: String): String =
        JSONObject().put("t", "error").put("msg", message).toString()

    // ---- parsing ----------------------------------------------------------

    fun parse(text: String): Incoming {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return Incoming.Unknown("malformed")
        }
        return try {
            when (root.optString("t")) {
                "welcome" -> Incoming.Welcome(
                    id = root.optString("id"),
                    name = root.optString("n"),
                    mode = GameMode.fromWire(root.optString("mode")),
                    durationSeconds = root.optInt("duration", 300),
                    team = Team.fromWire(root.optString("team")),
                    seed = root.optLong("seed", 0L),
                )
                "lobby" -> {
                    val players = root.optJSONArray("players") ?: JSONArray()
                    Incoming.Lobby((0 until players.length()).map { i ->
                        val o = players.getJSONObject(i)
                        LobbyPlayer(
                            id = o.optString("id"),
                            name = o.optString("n"),
                            team = Team.fromWire(o.optString("team")),
                            isBot = o.optBoolean("bot"),
                            ready = o.optBoolean("ready", true),
                        )
                    })
                }
                "start" -> Incoming.Countdown(root.optLong("in", 0L))
                "snap" -> {
                    val players = root.optJSONArray("players") ?: JSONArray()
                    val beams = root.optJSONArray("beams") ?: JSONArray()
                    Incoming.Snapshot(
                        phase = runCatching { MatchPhase.valueOf(root.optString("phase")) }.getOrDefault(MatchPhase.RUNNING),
                        remainingSeconds = root.optInt("rem", 0),
                        players = (0 until players.length()).map { i ->
                            val o = players.getJSONObject(i)
                            RemotePlayer(
                                id = o.optString("id"),
                                name = o.optString("n"),
                                team = Team.fromWire(o.optString("team")),
                                position = vec(o.optJSONArray("p")),
                                aim = vec(o.optJSONArray("a")),
                                health = o.optInt("hp"),
                                alive = o.optBoolean("alive", true),
                                kills = o.optInt("k"),
                                deaths = o.optInt("d"),
                                isBot = o.optBoolean("bot"),
                            )
                        },
                        beams = (0 until beams.length()).map { i ->
                            val o = beams.getJSONObject(i)
                            RemoteBeam(
                                from = vec(o.optJSONArray("f")),
                                to = vec(o.optJSONArray("t2")),
                                team = Team.fromWire(o.optString("team")),
                                ageMillis = o.optLong("age"),
                            )
                        },
                    )
                }
                "hit" -> Incoming.Hit(
                    shooterId = root.optString("by"),
                    victimId = root.optString("victim"),
                    damage = root.optInt("dmg"),
                    headshot = root.optBoolean("head"),
                    victimHealth = root.optInt("hp"),
                )
                "end" -> {
                    val rank = root.optJSONArray("rank") ?: JSONArray()
                    Incoming.Ended(
                        RemoteResult(
                            cyan = root.optInt("cyan"),
                            magenta = root.optInt("magenta"),
                            solo = root.optInt("solo"),
                            ranking = (0 until rank.length()).map { i ->
                                val o = rank.getJSONObject(i)
                                RemotePlayer(
                                    id = o.optString("id"),
                                    name = o.optString("n"),
                                    team = Team.fromWire(o.optString("team")),
                                    position = Vec3.ZERO,
                                    aim = Vec3.FORWARD,
                                    health = 0,
                                    alive = false,
                                    kills = o.optInt("k"),
                                    deaths = o.optInt("d"),
                                    isBot = false,
                                )
                            },
                        ),
                    )
                }
                "pong" -> Incoming.Pong(root.optLong("ts"), root.optLong("now"))
                "error" -> Incoming.Error(root.optString("msg"))
                else -> Incoming.Unknown(root.optString("t"))
            }
        } catch (e: Exception) {
            Incoming.Unknown("parse-error: ${e.message}")
        }
    }

    private fun vec(array: JSONArray?): Vec3 {
        if (array == null || array.length() < 3) return Vec3.ZERO
        return Vec3(
            array.optDouble(0).toFloat(),
            array.optDouble(1).toFloat(),
            array.optDouble(2).toFloat(),
        )
    }
}
