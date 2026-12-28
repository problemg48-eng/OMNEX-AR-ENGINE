package dev.omnex.ar

import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.GameWorld
import dev.omnex.ar.engine.MatchConfig
import dev.omnex.ar.engine.MatchPhase
import dev.omnex.ar.engine.PlayerState
import dev.omnex.ar.engine.Team
import dev.omnex.ar.engine.Vec3
import dev.omnex.ar.net.Incoming
import dev.omnex.ar.net.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    @Test
    fun helloRoundTrip() {
        val parsed = Protocol.parse(Protocol.hello("NOVA", Team.MAGENTA)) as Incoming.Unknown
        assertEquals("hello", parsed.type)
    }

    @Test
    fun welcomeParsesEveryField() {
        val msg = Protocol.parse(Protocol.welcome("p7", "NOVA", GameMode.PRIVATE, 240, Team.MAGENTA, 12345L))
        assertTrue(msg is Incoming.Welcome)
        msg as Incoming.Welcome
        assertEquals("p7", msg.id)
        assertEquals("NOVA", msg.name)
        assertEquals(GameMode.PRIVATE, msg.mode)
        assertEquals(240, msg.durationSeconds)
        assertEquals(Team.MAGENTA, msg.team)
        assertEquals(12345L, msg.seed)
    }

    @Test
    fun snapshotRoundTripPreservesPlayersAndBeams() {
        val world = GameWorld(MatchConfig(mode = GameMode.TEAM_BATTLE, durationSeconds = 300, teamSize = 4, seed = 7L))
        val a = world.addPlayer("A", Team.CYAN, id = "a")
        val b = world.addPlayer("B", Team.MAGENTA, id = "b")
        world.start(1_000_000L)
        a.position = Vec3(1.5f, 0f, -2.5f)
        b.position = Vec3(-3f, 0f, 4f)
        b.aim = Vec3(0f, 0f, 1f)
        a.aim = Vec3(0f, 0f, -1f)
        world.fire("a", 1_000_100L)

        val payload = Protocol.snapshot(world, 1_000_500L)
        val parsed = Protocol.parse(payload)
        assertTrue(parsed is Incoming.Snapshot)
        parsed as Incoming.Snapshot
        assertEquals(MatchPhase.RUNNING, parsed.phase)
        assertEquals(300, parsed.remainingSeconds)
        assertEquals(2, parsed.players.size)
        val pa = parsed.players.first { it.id == "a" }
        val pb = parsed.players.first { it.id == "b" }
        assertEquals(1.5f, pa.position.x, 1e-3f)
        assertEquals(-2.5f, pa.position.z, 1e-3f)
        assertEquals(-1f, pa.aim.z, 1e-3f)
        assertEquals(Team.CYAN, pa.team)
        assertEquals(Team.MAGENTA, pb.team)
        assertEquals(1, parsed.beams.size)
        assertEquals(400L, parsed.beams[0].ageMillis)
    }

    @Test
    fun lobbyAndResultRoundTrip() {
        val world = GameWorld(MatchConfig(mode = GameMode.TEAM_BATTLE, teamSize = 4))
        world.addPlayer("A", Team.CYAN, id = "a")
        world.addPlayer("B", Team.MAGENTA, id = "b")
        val lobby = Protocol.parse(Protocol.lobby(world.players.values)) as Incoming.Lobby
        assertEquals(2, lobby.players.size)
        assertEquals("a", lobby.players[0].id)

        val result = Protocol.parse(Protocol.ended(world.result())) as Incoming.Ended
        assertEquals(2, result.result.ranking.size)
        assertEquals(0, result.result.cyan)
    }

    @Test
    fun hitPongAndErrors() {
        val hit = Protocol.parse(Protocol.hit("a", "b", 34, headshot = false, victimHealth = 66)) as Incoming.Hit
        assertEquals("a", hit.shooterId)
        assertEquals("b", hit.victimId)
        assertEquals(34, hit.damage)
        assertEquals(66, hit.victimHealth)

        val pong = Protocol.parse(Protocol.pong(1000L, 1050L)) as Incoming.Pong
        assertEquals(1000L, pong.clientTime)
        assertEquals(1050L, pong.serverTime)

        val err = Protocol.parse(Protocol.error("Lobby full")) as Incoming.Error
        assertEquals("Lobby full", err.message)

        val malformed = Protocol.parse("not json")
        assertTrue(malformed is Incoming.Unknown)
    }

    @Test
    fun clientMessagesCarryExpectedTypes() {
        assertEquals("input", (Protocol.parse(Protocol.input(Vec3(1f, 0f, 2f), Vec3(0f, 0f, -1f))) as Incoming.Unknown).type)
        assertEquals("fire", (Protocol.parse(Protocol.fire()) as Incoming.Unknown).type)
        assertEquals("begin", (Protocol.parse(Protocol.requestStart()) as Incoming.Unknown).type)
        assertEquals("ping", (Protocol.parse(Protocol.ping(42L)) as Incoming.Unknown).type)
    }

    @Test
    fun snapshotOfPopulatedBotWorldIsParseable() {
        val world = GameWorld(MatchConfig(mode = GameMode.PRACTICE, botCount = 3, seed = 5L))
        world.populateBots(3)
        world.start(0L)
        var now = 100L
        repeat(50) { world.tick(now); now += 100 }
        val parsed = Protocol.parse(Protocol.snapshot(world, now)) as Incoming.Snapshot
        assertEquals(3, parsed.players.size)
        assertNotNull(parsed.players.firstOrNull { it.isBot })
    }
}
