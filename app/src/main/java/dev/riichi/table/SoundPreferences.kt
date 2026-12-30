package dev.riichi.table

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

enum class DropTone(val title: String) { Jade("玉响"), Full("厚实"), Crisp("清脆"), Soft("轻柔") }

// Stored names are stable across releases, regardless of the order of the buttons.
private val DropTone.storageId: String
    get() = when (this) {
        DropTone.Jade -> "jade"
        DropTone.Full -> "full"
        DropTone.Crisp -> "crisp"
        DropTone.Soft -> "soft"
    }

/** A null store keeps changes local to the QA fixture or listening session. */
internal class SoundPreferences(private val store: DataStore<Preferences>?) {
    private val soundKey = booleanPreferencesKey("sound")
    private val buttonSoundsKey = booleanPreferencesKey("buttonSounds")
    private val dropToneKey = stringPreferencesKey("dropTone")
    private val voiceCastKey = stringPreferencesKey("voiceCast")
    private val customKey = stringPreferencesKey("customVoiceCast")
    private val readingKey = stringPreferencesKey("readingMode")
    private val actorReadingKey = booleanPreferencesKey("actorReading")
    private val tableVolumeKey = intPreferencesKey("tableVolume")
    private val tableRestoreKey = intPreferencesKey("tableRestore")
    private val voiceVolumeKey = intPreferencesKey("voiceVolume")
    private val voiceRestoreKey = intPreferencesKey("voiceRestore")
    private val musicVolumeKey = intPreferencesKey("musicVolume")
    private val musicRestoreKey = intPreferencesKey("musicRestore")

    fun restore(state: PlayState, prefs: Preferences): PlayState {
        if (store == null) return state
        val values = prefs.asMap()
        fun level(key: Preferences.Key<Int>, default: Int) =
            ((values[key] as? Int) ?: default).coerceIn(0, 100)
        // Older saves only recorded zero when muted. Keep their original 70% fallback.
        fun previous(key: Preferences.Key<Int>, current: Int, fallback: Int = 70) = if (current > 0) current
            else (values[key] as? Int)?.takeIf { it in 1..100 } ?: fallback
        val table = level(tableVolumeKey, state.tableVolume)
        val voice = level(voiceVolumeKey, state.voiceVolume)
        val music = level(musicVolumeKey, state.musicVolume)
        val cast = VoiceCast.decode(values[voiceCastKey])
        val custom = cast.takeUnless { it.isPreset }
            ?: VoiceCast.decode(values[customKey]).takeUnless { it.isPreset }
        return state.copy(sound = values[soundKey] != false, buttonSounds = values[buttonSoundsKey] != false,
            dropTone = DropTone.entries.firstOrNull { it.storageId == values[dropToneKey] } ?: DropTone.Jade,
            tableVolume = table, tableRestore = previous(tableRestoreKey, table),
            voiceVolume = voice, voiceRestore = previous(voiceRestoreKey, voice),
            musicVolume = music, musicRestore = previous(musicRestoreKey, music, DEFAULT_MUSIC_VOLUME),
            voiceCast = cast, customCast = custom, readingMode = ReadingMode.decode(values[readingKey]),
            actorReading = values[actorReadingKey] != false)
    }

    suspend fun sound(state: PlayState, enabled: Boolean): PlayState {
        store?.edit { it[soundKey] = enabled }
        return state.copy(sound = enabled)
    }

    suspend fun buttonSounds(state: PlayState, enabled: Boolean): PlayState {
        if (state.buttonSounds == enabled) return state
        store?.edit { it[buttonSoundsKey] = enabled }
        return state.copy(buttonSounds = enabled)
    }

    suspend fun dropTone(state: PlayState, tone: DropTone): PlayState {
        if (state.dropTone == tone) return state
        store?.edit { it[dropToneKey] = tone.storageId }
        return state.copy(dropTone = tone)
    }

    suspend fun voiceCast(state: PlayState, value: VoiceCast): PlayState {
        if (state.voiceCast == value) return state
        // A quick comparison with another preset must not erase the last
        // hand-picked table. Save both in the same DataStore transaction.
        val custom = value.takeUnless { it.isPreset } ?: state.customCast
        store?.edit {
            it[voiceCastKey] = value.encode()
            if (custom != null) it[customKey] = custom.encode()
        }
        return state.copy(voiceCast = value, customCast = custom)
    }

    suspend fun readingMode(state: PlayState, value: ReadingMode): PlayState {
        if (state.readingMode == value) return state
        store?.edit { it[readingKey] = value.id }
        return state.copy(readingMode = value)
    }

    // Leave the dedicated narrator in the cast so switching back restores it.
    suspend fun actorReading(state: PlayState, enabled: Boolean): PlayState {
        if (state.actorReading == enabled) return state
        store?.edit { it[actorReadingKey] = enabled }
        return state.copy(actorReading = enabled)
    }

    suspend fun tableVolume(state: PlayState, value: Int): PlayState {
        val level = value.coerceIn(0, 100)
        val restore = if (level > 0) level else state.tableRestore
        store?.edit {
            it[tableVolumeKey] = level
            it[tableRestoreKey] = restore
        }
        return state.copy(tableVolume = level, tableRestore = restore)
    }

    suspend fun voiceVolume(state: PlayState, value: Int): PlayState {
        val level = value.coerceIn(0, 100)
        val restore = if (level > 0) level else state.voiceRestore
        store?.edit {
            it[voiceVolumeKey] = level
            it[voiceRestoreKey] = restore
        }
        return state.copy(voiceVolume = level, voiceRestore = restore)
    }

    suspend fun musicVolume(state: PlayState, value: Int): PlayState {
        val level = value.coerceIn(0, 100)
        val restore = if (level > 0) level else state.musicRestore
        store?.edit {
            it[musicVolumeKey] = level
            it[musicRestoreKey] = restore
        }
        return state.copy(musicVolume = level, musicRestore = restore)
    }
}
