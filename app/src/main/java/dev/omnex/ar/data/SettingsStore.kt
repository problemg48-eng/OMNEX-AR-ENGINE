/*
 * OMNEX AR — preferences store (DataStore).
 * Keeps player identity, control sensitivity and haptic/sound toggles. Everything is local.
 */
package dev.omnex.ar.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.omnex.ar.engine.GameMode
import dev.omnex.ar.engine.Team
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "lightwars_settings")

data class PlayerSettings(
    val playerName: String = "OPERATOR",
    val team: Team = Team.CYAN,
    val sensitivity: Float = 1f,
    val hapticsEnabled: Boolean = true,
    val soundEnabled: Boolean = true,
    val preferredMode: GameMode = GameMode.PRACTICE,
    val lastHost: String = "",
    val forceSensorTracking: Boolean = false,
)

class SettingsStore(private val context: Context) {

    val flow: Flow<PlayerSettings> = context.dataStore.data.map { prefs -> prefs.toSettings() }

    suspend fun current(): PlayerSettings = flow.first()

    suspend fun update(transform: (PlayerSettings) -> PlayerSettings) {
        val updated = transform(current())
        context.dataStore.edit { prefs ->
            prefs[KEY_NAME] = updated.playerName
            prefs[KEY_TEAM] = updated.team.name
            prefs[KEY_SENSITIVITY] = updated.sensitivity
            prefs[KEY_HAPTICS] = updated.hapticsEnabled
            prefs[KEY_SOUND] = updated.soundEnabled
            prefs[KEY_MODE] = updated.preferredMode.name
            prefs[KEY_LAST_HOST] = updated.lastHost
            prefs[KEY_FORCE_SENSOR] = updated.forceSensorTracking
        }
    }

    private fun Preferences.toSettings(): PlayerSettings = PlayerSettings(
        playerName = this[KEY_NAME] ?: "OPERATOR",
        team = Team.fromWire(this[KEY_TEAM]),
        sensitivity = (this[KEY_SENSITIVITY] ?: 1f).coerceIn(0.4f, 2.5f),
        hapticsEnabled = this[KEY_HAPTICS] ?: true,
        soundEnabled = this[KEY_SOUND] ?: true,
        preferredMode = GameMode.fromWire(this[KEY_MODE]),
        lastHost = this[KEY_LAST_HOST] ?: "",
        forceSensorTracking = this[KEY_FORCE_SENSOR] ?: false,
    )

    companion object {
        private val KEY_NAME = stringPreferencesKey("player_name")
        private val KEY_TEAM = stringPreferencesKey("team")
        private val KEY_SENSITIVITY = floatPreferencesKey("sensitivity")
        private val KEY_HAPTICS = booleanPreferencesKey("haptics")
        private val KEY_SOUND = booleanPreferencesKey("sound")
        private val KEY_MODE = stringPreferencesKey("preferred_mode")
        private val KEY_LAST_HOST = stringPreferencesKey("last_host")
        private val KEY_FORCE_SENSOR = booleanPreferencesKey("force_sensor")
    }
}
