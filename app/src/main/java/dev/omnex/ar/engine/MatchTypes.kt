/*
 * OMNEX AR — match model. Pure Kotlin so the whole ruleset runs under JVM tests.
 */
package dev.omnex.ar.engine

enum class GameMode(val label: String, val botsAllowed: Boolean, val teamBased: Boolean) {
    PRACTICE("Practice", true, false),
    LOCAL("Local Multiplayer", false, true),
    ONLINE("Online Multiplayer", false, true),
    PRIVATE("Private Room", true, true),
    TEAM_BATTLE("Team Battle", true, true),
    FREE_PLAY("Free Play", true, false),
    ;

    companion object {
        fun fromWire(value: String?): GameMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: FREE_PLAY
    }
}

enum class Team(val label: String) {
    NONE("Solo"),
    CYAN("Cyan"),
    MAGENTA("Magenta"),
    ;

    val opposite: Team
        get() = when (this) {
            CYAN -> MAGENTA
            MAGENTA -> CYAN
            NONE -> NONE
        }

    companion object {
        fun fromWire(value: String?): Team =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: NONE
    }
}

enum class MatchPhase { LOBBY, RUNNING, ENDED }

data class MatchConfig(
    val mode: GameMode = GameMode.PRACTICE,
    val durationSeconds: Int = 300,
    val teamSize: Int = 4,
    val friendlyFire: Boolean = false,
    val botCount: Int = 3,
    val arenaRadiusMeters: Float = 12f,
    val seed: Long = 0x1A2B3C4DL,
) {
    val teamBased: Boolean
        get() = mode.teamBased

    val maxPlayers: Int
        get() = if (mode.teamBased) teamSize * 2 else maxOf(2, teamSize)
}

class PlayerState(
    val id: String,
    var name: String,
    var team: Team,
    val isBot: Boolean = false,
    spawn: Vec3 = Vec3.ZERO,
) {
    var position: Vec3 = spawn
    var rotation: Quat = Quat.IDENTITY
    var health: Int = MAX_HEALTH
    var kills: Int = 0
    var deaths: Int = 0
    var shotsFired: Int = 0
    var shotsHit: Int = 0
    var alive: Boolean = true
    var respawnAtMillis: Long = 0L
    var lastFireAtMillis: Long = 0L
    var lastSeenAtMillis: Long = 0L
    var connected: Boolean = true
    var latencyMs: Int = 0

    /** Aim direction in world space. Clients set it every input frame. */
    var aim: Vec3 = Vec3.FORWARD

    val accuracy: Float
        get() = if (shotsFired == 0) 0f else shotsHit.toFloat() / shotsFired

    fun respawn(spawn: Vec3) {
        position = spawn
        health = MAX_HEALTH
        alive = true
        respawnAtMillis = 0L
    }

    companion object {
        const val MAX_HEALTH = 100
    }
}

data class Beam(
    val ownerId: String,
    val team: Team,
    val origin: Vec3,
    val end: Vec3,
    val bornAtMillis: Long,
    val ttlMillis: Long = 140L,
    val hit: Boolean = false,
)

data class FireOutcome(
    val fired: Boolean,
    val victimId: String? = null,
    val damage: Int = 0,
    val headshot: Boolean = false,
    val end: Vec3 = Vec3.ZERO,
)

data class TeamScore(val cyan: Int, val magenta: Int, val solo: Int)

data class MatchResult(
    val cyan: Int,
    val magenta: Int,
    val solo: Int,
    val ranking: List<PlayerState>,
) {
    val winner: Team
        get() = when {
            cyan > magenta && cyan > solo -> Team.CYAN
            magenta > cyan && magenta > solo -> Team.MAGENTA
            else -> Team.NONE
        }
}

interface TimeSource {
    fun nowMillis(): Long
}

object SystemClockSource : TimeSource {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
