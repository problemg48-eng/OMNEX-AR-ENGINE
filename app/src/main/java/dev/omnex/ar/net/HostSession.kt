/*
 * OMNEX AR — process-wide host holder.
 * Hosting a room must survive the LobbyActivity -> GameActivity transition without tearing
 * down the WebSocket server, so the live MatchHost sits here. It is stopped on explicit
 * leave, on a new host request, or when the process dies.
 */
package dev.omnex.ar.net

import dev.omnex.ar.engine.GameWorld

object HostSession {
    @Volatile var host: MatchHost? = null
        private set
    @Volatile var lobbyName: String = ""
        private set

    fun isHosting(): Boolean = host != null

    fun start(config: dev.omnex.ar.engine.MatchConfig, lobbyName: String, events: MatchHost.Events = MatchHost.Events()): MatchHost? {
        stop()
        val candidate = MatchHost(config, lobbyName, WsServer.DEFAULT_PORT, events)
        if (!candidate.start()) {
            candidate.stop()
            return null
        }
        host = candidate
        this.lobbyName = lobbyName
        return candidate
    }

    fun world(): GameWorld? = host?.world

    fun stop() {
        host?.stop()
        host = null
        lobbyName = ""
    }
}
