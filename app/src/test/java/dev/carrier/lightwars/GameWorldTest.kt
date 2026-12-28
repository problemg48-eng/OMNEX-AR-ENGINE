package dev.omnex.ar

import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.GameWorld
import dev.omnex.ar.engine.MatchConfig
import dev.omnex.ar.engine.MatchPhase
import dev.omnex.ar.engine.Team
import dev.omnex.ar.engine.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameWorldTest {

    private fun freshWorld(mode: GameMode = GameMode.TEAM_BATTLE, bots: Int = 0, duration: Int = 60): GameWorld {
        val world = GameWorld(MatchConfig(mode = mode, durationSeconds = duration, botCount = bots, teamSize = 4, seed = 99L))
        return world
    }

    @Test
    fun fireHitsOpponentAndAppliesDamage() {
        val world = freshWorld()
        val shooter = world.addPlayer("A", Team.CYAN, id = "a")
        val target = world.addPlayer("B", Team.MAGENTA, id = "b")
        world.start(1000L)
        shooter.position = Vec3(0f, 0f, 5f)
        target.position = Vec3(0f, 0f, 0f)
        // Aim from eye height at the torso centre.
        shooter.aim = ((target.position + Vec3(0f, 1.05f, 0f)) - (shooter.position + Vec3(0f, 1.45f, 0f))).normalized()

        val outcome = world.fire("a", 2000L)
        assertTrue(outcome.fired)
        assertEquals("b", outcome.victimId)
        assertEquals(GameWorld.BODY_DAMAGE, outcome.damage)
        assertEquals(100 - GameWorld.BODY_DAMAGE, target.health)
        assertTrue(target.alive)
        assertEquals(1, world.beams.size)
    }

    @Test
    fun threeBodyShotsKillAndScheduleRespawn() {
        val world = freshWorld()
        val shooter = world.addPlayer("A", Team.CYAN, id = "a")
        val target = world.addPlayer("B", Team.MAGENTA, id = "b")
        world.start(1000L)
        shooter.position = Vec3(0f, 0f, 5f)
        target.position = Vec3(0f, 0f, 0f)
        shooter.aim = ((target.position + Vec3(0f, 1.05f, 0f)) - (shooter.position + Vec3(0f, 1.45f, 0f))).normalized()

        var now = 2000L
        repeat(2) {
            world.fire("a", now)
            now += GameWorld.FIRE_COOLDOWN_MS
        }
        val lethal = world.fire("a", now)
        assertEquals("b", lethal.victimId)
        assertFalse(target.alive)
        assertEquals(0, target.health)
        assertEquals(1, shooter.kills)
        assertEquals(1, target.deaths)
        assertEquals(1, world.scores().cyan)
        assertEquals(0, world.scores().magenta)

        // Before the respawn delay: still down.
        world.tick(now + GameWorld.RESPAWN_DELAY_MS - 100)
        assertFalse(target.alive)
        // After: alive at full health on a spawn point.
        world.tick(now + GameWorld.RESPAWN_DELAY_MS + 50)
        assertTrue(target.alive)
        assertEquals(100, target.health)
    }

    @Test
    fun fireCooldownBlocksSpam() {
        val world = freshWorld()
        val shooter = world.addPlayer("A", Team.CYAN, id = "a")
        world.addPlayer("B", Team.MAGENTA, id = "b")
        world.start(1000L)
        assertTrue(world.fire("a", 5000L).fired)
        assertFalse("second shot inside cooldown must be rejected", world.fire("a", 5000L + GameWorld.FIRE_COOLDOWN_MS - 1).fired)
        assertTrue(world.fire("a", 5000L + GameWorld.FIRE_COOLDOWN_MS).fired)
    }

    @Test
    fun teamKillIsNotScoredWithoutFriendlyFire() {
        val world = freshWorld()
        val a = world.addPlayer("A", Team.CYAN, id = "a")
        val b = world.addPlayer("B", Team.CYAN, id = "b")
        world.start(1000L)
        a.position = Vec3(0f, 0f, 5f)
        b.position = Vec3(0f, 0f, 0f)
        a.aim = ((b.position + Vec3(0f, 1.05f, 0f)) - (a.position + Vec3(0f, 1.45f, 0f))).normalized()
        val outcome = world.fire("a", 2000L)
        assertTrue(outcome.fired)
        assertEquals(null, outcome.victimId)
        assertEquals(100, b.health)
        assertEquals(0, a.kills)
    }

    @Test
    fun friendlyFireSwitchEnablesTeamDamage() {
        val world = GameWorld(MatchConfig(mode = GameMode.TEAM_BATTLE, friendlyFire = true, teamSize = 4))
        val a = world.addPlayer("A", Team.CYAN, id = "a")
        val b = world.addPlayer("B", Team.CYAN, id = "b")
        world.start(1000L)
        a.position = Vec3(0f, 0f, 5f)
        b.position = Vec3(0f, 0f, 0f)
        a.aim = ((b.position + Vec3(0f, 1.05f, 0f)) - (a.position + Vec3(0f, 1.45f, 0f))).normalized()
        val outcome = world.fire("a", 2000L)
        assertEquals("b", outcome.victimId)
    }

    @Test
    fun headshotIsLethalInOneShot() {
        val world = freshWorld()
        val a = world.addPlayer("A", Team.CYAN, id = "a")
        val b = world.addPlayer("B", Team.MAGENTA, id = "b")
        world.start(1000L)
        a.position = Vec3(0f, 0f, 5f)
        b.position = Vec3(0f, 0f, 0f)
        // Shots leave from the shooter's eye height (1.45 m); aim that ray at the head centre.
        a.aim = ((b.position + Vec3(0f, 1.62f, 0f)) - (a.position + Vec3(0f, 1.45f, 0f))).normalized()
        val outcome = world.fire("a", 2000L)
        assertTrue("expected headshot, victim=${outcome.victimId} head=${outcome.headshot}", outcome.headshot)
        assertFalse(b.alive)
        assertEquals(1, a.kills)
    }

    @Test
    fun timerEndsMatchAndResultIsSorted() {
        val world = freshWorld(duration = 30)
        world.addPlayer("A", Team.CYAN, id = "a")
        world.addPlayer("B", Team.MAGENTA, id = "b")
        world.start(1_000_000L)
        assertEquals(30, world.remainingSeconds(1_000_000L))
        assertEquals(20, world.remainingSeconds(1_010_000L))
        world.tick(1_010_000L)
        assertEquals(MatchPhase.RUNNING, world.phase)
        world.tick(1_031_000L)
        assertEquals(MatchPhase.ENDED, world.phase)
        val result = world.result()
        assertEquals(MatchPhase.ENDED, world.phase)
        assertNotNull(result.ranking)
        assertEquals(2, result.ranking.size)
    }

    @Test
    fun lobbyEnforcesCapacity() {
        val world = GameWorld(MatchConfig(mode = GameMode.TEAM_BATTLE, teamSize = 1))
        world.addPlayer("A", Team.CYAN, id = "a")
        world.addPlayer("B", Team.MAGENTA, id = "b")
        assertFalse(world.canJoin())
        assertTrue(world.players.size == 2)
    }

    @Test
    fun botsFightWhenMatchRuns() {
        val world = GameWorld(MatchConfig(mode = GameMode.PRACTICE, durationSeconds = 120, botCount = 3, seed = 42L))
        world.populateBots(3)
        assertEquals(3, world.players.size)
        world.start(0L)
        var shots = 0
        var now = 100L
        repeat(300) {
            world.tick(now)
            // Bots shoot via world.fire internally; count beams created along the way.
            shots += world.players.values.sumOf { it.shotsFired }
            now += 100
        }
        assertTrue("bots should engage each other during a 30s window, shots=$shots", shots > 0)
        assertTrue(world.beams.size <= GameWorld.MAX_BEAMS)
    }

    @Test
    fun arenaClampKeepsPlayersInBounds() {
        val world = GameWorld(MatchConfig(mode = GameMode.FREE_PLAY, arenaRadiusMeters = 10f))
        val p = world.addPlayer("A", Team.NONE, id = "a")
        world.start(0L)
        world.updateInput("a", Vec3(50f, 0f, 0f), null)
        val d = kotlin.math.hypot(p.position.x.toDouble(), p.position.z.toDouble())
        assertTrue("clamped radius $d", d <= 10.01)
    }
}
