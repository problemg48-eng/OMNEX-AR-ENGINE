/*
 * OMNEX AR — bot controller for Practice / Free Play, where a lone device still
 * deserves opponents. Bots move on the arena ring, acquire the nearest legal target,
 * aim with a deliberate error cone and respect the same fire cooldown as a human.
 */
package dev.omnex.ar.engine

class BotBrain(
    private val id: String,
    private val rng: Rng,
) {
    private var waypoint: Vec3 = Vec3.ZERO
    private var nextWaypointAt: Long = 0L
    private var aimErrorDeg: Float = 2.5f
    private var burstUntil: Long = 0L

    fun update(bot: PlayerState, world: GameWorld, dt: Float, nowMillis: Long) {
        if (!bot.alive) return

        // 1. Target acquisition: nearest living enemy inside the arena.
        var target: PlayerState? = null
        var bestDist = Float.MAX_VALUE
        for (other in world.players.values) {
            if (other.id == id || !other.alive) continue
            if (world.config.teamBased && !world.config.friendlyFire && other.team == bot.team) continue
            val d = bot.position.distanceXZ(other.position)
            if (d < bestDist) {
                bestDist = d
                target = other
            }
        }

        // 2. Movement: circle the target inside ~4-8 m, or patrol when alone.
        if (target != null && bestDist < 10f) {
            val toTarget = (target.position - bot.position).normalized()
            val strafe = Vec3(-toTarget.z, 0f, toTarget.x) * (if (rng.nextFloat() > 0.5f) 1f else -1f)
            val approach = if (bestDist > 6.5f) toTarget * 0.7f else if (bestDist < 3.2f) toTarget * -0.8f else Vec3.ZERO
            val step = (strafe * 0.85f + approach).normalized() * (BOT_SPEED * dt)
            bot.position = world.clampToArena(bot.position + step)
        } else {
            if (nowMillis > nextWaypointAt || waypoint == Vec3.ZERO) {
                val angle = rng.range(0f, (2 * Math.PI).toFloat())
                val radius = rng.range(2f, world.config.arenaRadiusMeters * 0.85f)
                waypoint = Vec3(kotlin.math.cos(angle) * radius, 0f, kotlin.math.sin(angle) * radius)
                nextWaypointAt = nowMillis + rng.range(2200f, 5000f).toLong()
            }
            val delta = waypoint - bot.position
            if (delta.length() > 0.25f) {
                val step = delta.normalized() * (BOT_SPEED * dt)
                bot.position = world.clampToArena(bot.position + step)
            }
        }

        // 3. Aim with error cone; the error shrinks the longer a bot keeps a target.
        if (target != null) {
            aimErrorDeg = (aimErrorDeg - dt * 1.4f).coerceAtLeast(0.6f)
            val toTarget = (target.position + Vec3(0f, 1.1f, 0f)) - (bot.position + Vec3(0f, 1.45f, 0f))
            val base = toTarget.normalized()
            val errX = rng.range(-aimErrorDeg, aimErrorDeg) * 0.35f
            val errY = rng.range(-aimErrorDeg, aimErrorDeg)
            val yaw = Quat.fromAxisAngle(Vec3.UP, errX)
            val right = base.cross(Vec3.UP).normalized()
            val pitch = Quat.fromAxisAngle(right, errY)
            bot.aim = (yaw * pitch).rotate(base).normalized()
            bot.rotation = Quat.IDENTITY

            // 4. Fire in short bursts once roughly on target.
            val aligned = bot.aim.dot(base) > 0.985f
            val inRange = bestDist < 14f
            if (aligned && inRange && nowMillis > burstUntil) {
                world.fire(id, nowMillis)
                burstUntil = nowMillis + rng.range(260f, 620f).toLong()
            }
        } else {
            aimErrorDeg = 2.5f
        }
    }

    companion object {
        const val BOT_SPEED = 2.1f
    }
}
