/*
 * OMNEX AR — authoritative match simulation.
 *
 * One instance per match. The host owns it; clients receive snapshots. Every method is
 * safe to call from a single tick thread — the net layer funnels all calls through one
 * executor, so no locking is needed here (and none of this touches Android APIs).
 */
package dev.omnex.ar.engine

class GameWorld(
    val config: MatchConfig,
    private val clock: TimeSource = SystemClockSource,
) {
    val players = LinkedHashMap<String, PlayerState>()
    val beams = ArrayList<Beam>()

    var phase: MatchPhase = MatchPhase.LOBBY
        private set
    var startedAtMillis: Long = 0L
        private set
    var endedAtMillis: Long = 0L
        private set

    private val rng = Rng(config.seed)
    private var lastTickMillis = 0L
    private var spawnCursor = 0
    private val botBrains = HashMap<String, BotBrain>()

    /** Total damage dealt per team, used as the tie-breaker on equal kills. */
    private var cyanKills = 0
    private var magentaKills = 0
    private var soloKills = 0

    val playerCount: Int get() = players.size

    fun canJoin(): Boolean = players.size < config.maxPlayers

    fun addPlayer(name: String, team: Team, isBot: Boolean = false, id: String = "p${players.size + 1}"): PlayerState {
        val resolvedTeam = if (!config.teamBased) Team.NONE else team
        val spawn = spawnPoint(resolvedTeam)
        val player = PlayerState(
            id = id,
            name = name.ifBlank { "OPERATOR" },
            team = resolvedTeam,
            isBot = isBot,
            spawn = spawn,
        )
        player.position = spawn
        player.aim = Vec3(spawn.x * -0.2f, 0f, spawn.z * -0.2f).normalized()
        player.lastSeenAtMillis = clock.nowMillis()
        players[id] = player
        if (isBot) botBrains[id] = BotBrain(id, rng)
        return player
    }

    fun removePlayer(id: String): Boolean {
        botBrains.remove(id)
        val removed = players.remove(id) ?: return false
        if (config.teamBased) {
            // Keep the room balanced: if one side empties, the survivor counts as a win.
            if (players.none { it.value.team == removed.team } && players.isNotEmpty() && phase == MatchPhase.RUNNING) {
                endMatch()
            }
        }
        return removed != null
    }

    fun populateBots(count: Int = config.botCount) {
        repeat(count) { index ->
            val team = when {
                !config.teamBased -> Team.NONE
                index % 2 == 0 -> Team.MAGENTA
                else -> Team.CYAN
            }
            addPlayer("SPECTER-${index + 1}", team, isBot = true, id = "bot-${index + 1}")
        }
    }

    fun start(nowMillis: Long = clock.nowMillis()) {
        if (phase == MatchPhase.RUNNING) return
        phase = MatchPhase.RUNNING
        startedAtMillis = nowMillis
        lastTickMillis = nowMillis
        endedAtMillis = 0L
        players.values.forEach { it.respawn(spawnPoint(it.team)) }
    }

    fun endMatch(nowMillis: Long = clock.nowMillis()) {
        if (phase == MatchPhase.ENDED) return
        phase = MatchPhase.ENDED
        endedAtMillis = nowMillis
    }

    fun remainingSeconds(nowMillis: Long = clock.nowMillis()): Int {
        if (phase == MatchPhase.LOBBY) return config.durationSeconds
        val elapsed = (nowMillis - startedAtMillis) / 1000L
        return (config.durationSeconds - elapsed).coerceAtLeast(0L).toInt()
    }

    fun updateInput(id: String, position: Vec3?, aim: Vec3?, rotation: Quat? = null) {
        val p = players[id] ?: return
        if (position != null) p.position = clampToArena(position)
        if (aim != null) p.aim = aim.normalized()
        if (rotation != null) p.rotation = rotation
        p.lastSeenAtMillis = clock.nowMillis()
    }

    /**
     * Hitscan shot. Runs the ray against every other live player, keeps the nearest
     * torso/head hit, and records a beam for the renderer either way.
     */
    fun fire(id: String, nowMillis: Long = clock.nowMillis()): FireOutcome {
        val shooter = players[id] ?: return FireOutcome(false)
        if (phase != MatchPhase.RUNNING || !shooter.alive) return FireOutcome(false)
        if (nowMillis - shooter.lastFireAtMillis < FIRE_COOLDOWN_MS) return FireOutcome(false)
        shooter.lastFireAtMillis = nowMillis
        shooter.shotsFired++

        val origin = shooter.position + Vec3(0f, 1.45f, 0f)
        val dir = shooter.aim.normalized()
        var best: Raycast.Hit? = null
        var victim: PlayerState? = null
        for (other in players.values) {
            if (other.id == id || !other.alive) continue
            if (!config.friendlyFire && config.teamBased && other.team == shooter.team) continue
            val hit = Raycast.player(origin, dir, other.position) ?: continue
            if (hit.distance > MAX_RANGE_METERS) continue
            if (best == null || hit.distance < best.distance) {
                best = hit
                victim = other
            }
        }

        val endPoint = if (best != null && victim != null) {
            origin + dir * best.distance
        } else {
            origin + dir * MAX_RANGE_METERS
        }
        beams.add(
            Beam(
                ownerId = id,
                team = shooter.team,
                origin = origin,
                end = endPoint,
                bornAtMillis = nowMillis,
                hit = victim != null,
            ),
        )
        if (beams.size > MAX_BEAMS) beams.subList(0, beams.size - MAX_BEAMS).clear()

        if (victim == null || best == null) return FireOutcome(true, end = endPoint)

        val damage = if (best.head) HEADSHOT_DAMAGE else BODY_DAMAGE
        applyDamageShooterSide(shooter, victim, damage, nowMillis)
        return FireOutcome(
            fired = true,
            victimId = victim.id,
            damage = damage,
            headshot = best.head,
            end = endPoint,
        )
    }

    private fun applyDamageShooterSide(shooter: PlayerState, victim: PlayerState, damage: Int, nowMillis: Long): Boolean {
        shooter.shotsHit++
        victim.health -= damage
        if (victim.health > 0) return false

        victim.health = 0
        victim.alive = false
        victim.deaths++
        victim.respawnAtMillis = nowMillis + RESPAWN_DELAY_MS
        shooter.kills++
        when (shooter.team) {
            Team.CYAN -> cyanKills++
            Team.MAGENTA -> magentaKills++
            Team.NONE -> soloKills++
        }
        return true
    }

    /** Bot death credit path (bots call fire() themselves, this exists for scripted damage). */
    fun applyDamage(victimId: String, damage: Int, nowMillis: Long = clock.nowMillis()): Boolean {
        val victim = players[victimId] ?: return false
        if (!victim.alive) return false
        victim.health -= damage
        if (victim.health <= 0) {
            victim.health = 0
            victim.alive = false
            victim.deaths++
            victim.respawnAtMillis = nowMillis + RESPAWN_DELAY_MS
            return true
        }
        return false
    }

    /** Advances the simulation. dt is derived from the clock so pausing never fast-forwards. */
    fun tick(nowMillis: Long = clock.nowMillis()) {
        if (phase == MatchPhase.LOBBY) {
            lastTickMillis = nowMillis
            return
        }
        val dt = if (lastTickMillis == 0L) 0f else ((nowMillis - lastTickMillis) / 1000f).coerceIn(0f, 0.25f)
        lastTickMillis = nowMillis

        if (phase == MatchPhase.RUNNING && remainingSeconds(nowMillis) <= 0) {
            endMatch(nowMillis)
        }

        for (p in players.values) {
            if (!p.alive && p.respawnAtMillis in 1..nowMillis) {
                p.respawn(spawnPoint(p.team))
            }
        }

        if (phase == MatchPhase.RUNNING) {
            for ((id, brain) in botBrains) {
                val bot = players[id] ?: continue
                brain.update(bot, this, dt, nowMillis)
            }
        }

        pruneBeams(nowMillis)
    }

    private fun pruneBeams(nowMillis: Long) {
        beams.removeAll { nowMillis - it.bornAtMillis > it.ttlMillis }
    }

    fun scores(): TeamScore {
        var cyan = 0
        var magenta = 0
        var solo = 0
        for (p in players.values) {
            when (p.team) {
                Team.CYAN -> cyan += p.kills
                Team.MAGENTA -> magenta += p.kills
                Team.NONE -> solo += p.kills
            }
        }
        return TeamScore(cyan, magenta, solo)
    }

    fun result(): MatchResult {
        val s = scores()
        return MatchResult(s.cyan, s.magenta, s.solo, players.values.sortedByDescending { it.kills })
    }

    /** Alternating ring spawns per team, far enough apart that nobody spawns in a crossfire. */
    fun spawnPoint(team: Team): Vec3 {
        val radius = config.arenaRadiusMeters * 0.62f
        val baseAngle = when (team) {
            Team.CYAN -> Math.PI.toFloat()
            Team.MAGENTA -> 0f
            Team.NONE -> (spawnCursor % 8) * (Math.PI.toFloat() / 4f)
        }
        val jitter = (spawnCursor % 3) * 0.34f
        spawnCursor++
        val angle = baseAngle + jitter
        return Vec3(
            x = kotlin.math.cos(angle) * radius,
            y = 0f,
            z = kotlin.math.sin(angle) * radius,
        )
    }

    fun clampToArena(position: Vec3): Vec3 {
        val r = config.arenaRadiusMeters
        val d = position.distanceXZ(Vec3.ZERO)
        if (d <= r) return Vec3(position.x, 0f, position.z)
        val k = r / d
        return Vec3(position.x * k, 0f, position.z * k)
    }

    fun leaderboard(): List<PlayerState> = players.values.sortedWith(
        compareByDescending<PlayerState> { it.kills }.thenBy { it.deaths },
    )

    companion object {
        const val FIRE_COOLDOWN_MS = 260L
        const val RESPAWN_DELAY_MS = 3000L
        const val BODY_DAMAGE = 34
        const val HEADSHOT_DAMAGE = 100
        const val MAX_RANGE_METERS = 40f
        const val MAX_BEAMS = 48
    }
}
