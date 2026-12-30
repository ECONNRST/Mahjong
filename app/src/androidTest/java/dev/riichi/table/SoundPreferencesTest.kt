package dev.riichi.table

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SoundPreferencesTest {
    private val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "sound-test-" + UUID.randomUUID())

    // Use a new store each time so reading cannot reuse the previous in-memory snapshot.
    private suspend fun open(block: suspend (SoundPreferences, DataStore<Preferences>) -> Unit) {
        check(directory.isDirectory || directory.mkdir())
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
            File(directory, "test.preferences_pb")
        }
        try {
            block(SoundPreferences(store), store)
        } finally {
            job.cancelAndJoin()
        }
    }

    @After fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test fun musicMuteAndLevelPersistWithoutRewritingOlderChoices() = runBlocking {
        val base = PlayState()
        val volume = intPreferencesKey("musicVolume")
        val restore = intPreferencesKey("musicRestore")
        val old = base.copy(sound = false, buttonSounds = false, tableVolume = 0, tableRestore = 35,
            voiceVolume = 46, voiceRestore = 46, dropTone = DropTone.Soft)
        assertEquals(60, base.musicVolume)
        assertEquals(60, base.musicRestore)
        open { sounds, store ->
            val original = store.edit {
                it[booleanPreferencesKey("sound")] = false
                it[booleanPreferencesKey("buttonSounds")] = false
                it[intPreferencesKey("tableVolume")] = 0
                it[intPreferencesKey("tableRestore")] = 35
                it[intPreferencesKey("voiceVolume")] = 46
                it[stringPreferencesKey("dropTone")] = "soft"
            }
            assertEquals(old, sounds.restore(base, original))
            var state = sounds.musicVolume(old, 31)
            state = sounds.musicVolume(state, 0)
            state = sounds.musicVolume(state, 0)
            assertEquals(old.copy(musicVolume = 0, musicRestore = 31), state)
            val saved = store.data.first()
            assertEquals(original.asMap(), saved.asMap() - volume - restore)
            assertEquals(0, saved[volume])
            assertEquals(31, saved[restore])
        }
        open { sounds, store ->
            val muted = sounds.restore(base, store.data.first())
            val on = sounds.sound(muted, true)
            assertEquals(old.copy(sound = true, musicVolume = 0, musicRestore = 31), on)
            sounds.musicVolume(on, on.musicRestore)
        }
        open { sounds, store ->
            val restored = sounds.restore(base, store.data.first())
            assertEquals(old.copy(sound = true, musicVolume = 31, musicRestore = 31), restored)
        }
    }

    @Test fun buttonEffectsAreIndependentOfTheMasterSwitchAndGameLevels() = runBlocking {
        val base = PlayState()
        val key = booleanPreferencesKey("buttonSounds")
        assertTrue(base.buttonSounds)
        open { sounds, store ->
            store.edit { it[booleanPreferencesKey("sound")] = false }
            val old = sounds.restore(base.copy(buttonSounds = false), store.data.first())
            assertEquals(base.copy(sound = false), old)
            val off = sounds.buttonSounds(old, false)
            assertEquals(old.copy(buttonSounds = false), off)
            assertEquals(false, store.data.first()[key])
        }
        open { sounds, store ->
            val muted = sounds.restore(base, store.data.first())
            assertEquals(base.copy(sound = false, buttonSounds = false), muted)
            val audible = sounds.sound(muted, true)
            assertFalse(audible.buttonSounds)
            val quiet = sounds.tableVolume(audible, 0)
            assertEquals(quiet.copy(buttonSounds = true), sounds.buttonSounds(quiet, true))
        }
        open { sounds, store ->
            val restored = sounds.restore(base.copy(buttonSounds = false), store.data.first())
            assertEquals(base.copy(tableVolume = 0), restored)
            val session = SoundPreferences(null)
            assertFalse(session.buttonSounds(restored, false).buttonSounds)
            assertEquals(true, store.data.first()[key])
        }
    }

    @Test fun dropToneSurvivesMutingAndCanBeChangedWhileMuted() = runBlocking {
        val key = stringPreferencesKey("dropTone")
        val base = PlayState()
        assertEquals(DropTone.Jade, base.dropTone)
        open { sounds, _ ->
            val crisp = sounds.dropTone(base, DropTone.Crisp)
            sounds.sound(sounds.tableVolume(crisp, 0), false)
        }
        val muted = base.copy(sound = false, tableVolume = 0)
        open { sounds, store ->
            val prefs = store.data.first()
            assertEquals("crisp", prefs[key])
            val restored = sounds.restore(base, prefs)
            assertEquals(muted.copy(dropTone = DropTone.Crisp), restored)
            assertEquals(muted.copy(dropTone = DropTone.Soft), sounds.dropTone(restored, DropTone.Soft))
        }
        open { sounds, store ->
            val prefs = store.data.first()
            assertEquals("soft", prefs[key])
            val restored = sounds.restore(base, prefs)
            val unmuted = sounds.sound(sounds.tableVolume(restored, restored.tableRestore), true)
            assertEquals(base.copy(dropTone = DropTone.Soft), unmuted)
            sounds.dropTone(unmuted, DropTone.Full)
        }
        open { sounds, store ->
            val prefs = store.data.first()
            assertEquals("full", prefs[key])
            // An explicit selection of the old default survives the upgrade.
            val restored = sounds.restore(base, prefs)
            assertEquals(base.copy(dropTone = DropTone.Full), restored)
            assertEquals(base, sounds.dropTone(restored, DropTone.Jade))
        }
        open { sounds, store ->
            val prefs = store.data.first()
            assertEquals("jade", prefs[key])
            assertEquals(base, sounds.restore(base.copy(dropTone = DropTone.Full), prefs))
        }
    }

    @Test fun mutedLevelsAndAllFiveRolesSurviveReopening() = runBlocking {
        val cast = VoiceCast(7, 3, 2, 7, 1)
        val base = PlayState(id = 27, step = 41, fast = true)
        open { sounds, store ->
            var state = sounds.restore(base, store.data.first())
            assertEquals(base, state)
            assertTrue(state.actorReading)
            state = sounds.tableVolume(state, 85)
            state = sounds.voiceVolume(state, 12)
            state = sounds.voiceCast(state, cast)
            state = sounds.readingMode(state, ReadingMode.Brief)
            state = sounds.tableVolume(state, 0)
            state = sounds.voiceVolume(state, 0)
            state = sounds.voiceVolume(state, 0)
            state = sounds.actorReading(state, false)
            sounds.sound(state, false)
        }
        open { sounds, store ->
            var state = sounds.restore(base, store.data.first())
            assertEquals(base.copy(sound = false, tableVolume = 0, voiceVolume = 0,
                tableRestore = 85, voiceRestore = 12, voiceCast = cast, customCast = cast,
                readingMode = ReadingMode.Brief, actorReading = false), state)
            state = sounds.sound(state, true)
            state = sounds.voiceVolume(state, state.voiceRestore)
            assertEquals(0, state.tableVolume)
            state = sounds.tableVolume(state, state.tableRestore)
            assertFalse(state.actorReading)
            sounds.actorReading(state, true)
        }
        open { sounds, store ->
            assertEquals(base.copy(tableVolume = 85, voiceVolume = 12, tableRestore = 85,
                voiceRestore = 12, voiceCast = cast, customCast = cast, readingMode = ReadingMode.Brief),
                sounds.restore(base.copy(actorReading = false), store.data.first()))
        }
    }

    @Test fun comparingPresetsPreservesTheLastCustomCastAcrossReopen() = runBlocking {
        val cast = VoiceCast(7, 3, 2, 7, 1)
        open { sounds, store ->
            // Migrate a table created before there was a separate custom slot.
            store.edit { it[stringPreferencesKey("voiceCast")] = cast.encode() }
            val migrated = sounds.restore(PlayState(), store.data.first())
            assertEquals(cast, migrated.customCast)
            assertTrue(migrated.actorReading)
            sounds.voiceCast(sounds.actorReading(migrated, false), VoiceCast.Men)
        }
        open { sounds, store ->
            val men = sounds.restore(PlayState(), store.data.first())
            assertEquals(VoiceCast.Men, men.voiceCast)
            assertEquals(cast, men.customCast)
            assertFalse(men.actorReading)
            val mixed = sounds.voiceCast(men, VoiceCast.Mixed)
            assertFalse(mixed.actorReading)
            sounds.voiceCast(mixed, checkNotNull(mixed.customCast))
        }
        open { sounds, store ->
            val chosen = sounds.restore(PlayState(), store.data.first())
            assertEquals(cast, chosen.voiceCast)
            assertEquals(cast, chosen.customCast)
            assertFalse(chosen.actorReading)
        }
    }

    @Test fun oldAndInvalidSettingsKeepIndependentFallbacks() = runBlocking {
        open { sounds, store ->
            store.edit {
                it[booleanPreferencesKey("sound")] = false
                it[intPreferencesKey("tableVolume")] = 0
                it[intPreferencesKey("voiceVolume")] = 23
                it[stringPreferencesKey("voiceCast")] = "05270"
            }
            val old = sounds.restore(PlayState(dropTone = DropTone.Soft), store.data.first())
            assertEquals(DropTone.Jade, old.dropTone)
            assertEquals(70, old.tableRestore)
            assertEquals(23, old.voiceRestore)
            assertEquals(60, old.musicRestore)
            assertEquals(VoiceCast.Mixed, old.voiceCast)
            store.edit {
                it[intPreferencesKey("tableRestore")] = 500
                it[intPreferencesKey("voiceVolume")] = 200
                it[intPreferencesKey("musicVolume")] = -50
                it[intPreferencesKey("musicRestore")] = 101
                it[stringPreferencesKey("voiceCast")] = "45672"
                it[stringPreferencesKey("customVoiceCast")] = "broken"
                it[stringPreferencesKey("dropTone")] = "unknown"
                it[stringPreferencesKey("actorReading")] = "false"
                it[stringPreferencesKey("buttonSounds")] = "false"
            }
            val restored = sounds.restore(PlayState(dropTone = DropTone.Crisp), store.data.first())
            assertEquals(DropTone.Jade, restored.dropTone)
            assertFalse(restored.sound)
            assertTrue(restored.actorReading)
            assertTrue(restored.buttonSounds)
            assertEquals(70, restored.tableRestore)
            assertEquals(100, restored.voiceVolume)
            assertEquals(0, restored.musicVolume)
            assertEquals(60, restored.musicRestore)
            assertEquals(VoiceCast.Women, restored.voiceCast)
            assertEquals(null, restored.customCast)
            store.edit { it[stringPreferencesKey("dropTone")] = "" }
            assertEquals(restored, sounds.restore(PlayState(dropTone = DropTone.Full), store.data.first()))
            store.edit { it[intPreferencesKey("dropTone")] = 1 }
            assertEquals(restored, sounds.restore(PlayState(), store.data.first()))
            store.edit { it[intPreferencesKey("musicVolume")] = 150 }
            assertEquals(restored.copy(musicVolume = 100, musicRestore = 100),
                sounds.restore(PlayState(), store.data.first()))
        }
    }

    @Test fun listeningSessionDoesNotReadOrWriteSavedChoices() = runBlocking {
        open { sounds, store ->
            val cast = sounds.voiceCast(PlayState(), VoiceCast.Men)
            val voices = sounds.actorReading(sounds.dropTone(cast, DropTone.Crisp), false)
            val saved = sounds.musicVolume(voices, 21)
            val snapshot = store.data.first()
            val session = SoundPreferences(null)
            var state = session.restore(PlayState(), snapshot)
            assertEquals(VoiceCast.Women, state.voiceCast)
            assertEquals(60, state.musicVolume)
            assertTrue(state.actorReading)
            state = session.actorReading(state, false)
            assertFalse(session.restore(state, snapshot).actorReading)
            state = session.actorReading(state, true)
            assertEquals(DropTone.Jade, state.dropTone)
            state = session.dropTone(state, DropTone.Soft)
            state = session.voiceCast(state, VoiceCast.Mixed)
            state = session.voiceVolume(state, 13)
            state = session.voiceVolume(state, 0)
            state = session.tableVolume(state, 0)
            state = session.musicVolume(state, 125)
            state = session.musicVolume(state, -1)
            state = session.sound(state, false)
            assertFalse(state.sound)
            assertEquals(0, state.musicVolume)
            assertEquals(100, state.musicRestore)
            assertEquals(DropTone.Soft, session.restore(state, snapshot).dropTone)
            assertEquals(13, state.voiceRestore)
            assertTrue(state.tableRestore > 0)
            assertEquals(saved, sounds.restore(PlayState(), store.data.first()))
        }
    }
}
