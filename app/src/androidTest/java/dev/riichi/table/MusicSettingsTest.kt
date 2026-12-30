package dev.riichi.table

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusicSettingsTest {
    private val table = FixtureTable(home = true)
    @get:Rule val rules = table.rules

    @Test fun musicControlsPreviewMuteAndRetainSelections() = table.test {
        val original = ui
        tap("home-settings")
        val slider = node("sound-volume-music")
        val mute = node("sound-mute-music")
        shot("music-settings", "sound-volume-music", "sound-mute-music", "music-audition")
        slider.assertContentDescriptionEquals("背景音乐")
        mute.assertContentDescriptionEquals("将背景音乐设为静音")
        node("music-audition").assertIsEnabled()

        slider.performTouchInput {
            down(center)
            moveTo(centerRight)
        }
        await("preview only during drag") { game.musicPreview == 100 }
        assertEquals(60, ui.musicVolume)
        slider.performTouchInput { cancel() }
        await("cancelled drag restores saved music level") { game.musicPreview == null }
        assertEquals(60, ui.musicVolume)

        slider.performTouchInput {
            down(center)
            moveTo(centerLeft)
        }
        await("drag to silence") { game.musicPreview == 0 }
        assertEquals(60, ui.musicVolume)
        slider.performTouchInput { up() }
        await("release commits music level") { ui.musicVolume == 0 && game.musicPreview == null }
        mute.assertContentDescriptionEquals("恢复背景音乐")
        node("music-audition").assertIsNotEnabled()
        tap("sound-mute-music")
        await("restore previous music level") { ui.musicVolume == 60 }

        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(37f) }
        await("accessible music level") { ui.musicVolume == 37 }
        tap("option-sound")
        await("master switch preserves the level") { !ui.sound && ui.musicVolume == 37 }
        node("music-audition").assertIsNotEnabled()
        tap("sound-mute-music")
        await("music can be muted independently") { ui.musicVolume == 0 && ui.musicRestore == 37 }
        tap("option-sound")
        await("restoring master keeps music muted") { ui.sound && ui.musicVolume == 0 }
        tap("home-options")
        tap("home-sound")
        node("music-audition").assertIsNotEnabled()
        tap("sound-mute-music")
        await("restore after leaving the panel") { ui.musicVolume == 37 && game.musicPreview == null }
        assertEquals(original.tableVolume, ui.tableVolume)
        assertEquals(original.voiceVolume, ui.voiceVolume)
        assertEquals(original.buttonSounds, ui.buttonSounds)
        assertEquals(original.dropTone, ui.dropTone)
        tap("sound-credits")
        // Scroll using an actual gesture so the manually driven clock advances.
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp(durationMillis = 420) }
        hold(500)
        node("sound-music-credits").assertIsDisplayed()
        tap("credits-back")
        tap("sound-back")
        game.restore(fresh = true)
        await("new match keeps session choices") { !ui.working && ui.id != original.id }
        assertEquals(37, ui.musicVolume)
        assertEquals(37, ui.musicRestore)
    }

    @Test fun musicAuditionCoversEveryTrackAndReturnsWithoutChanges() = table.test {
        val original = ui
        val lengths = mapOf("porch" to 90f, "rain" to 84f, "grove" to 80f, "moon" to 76.8f,
            "tide" to 80f, "spark" to 80f)
        tap("home-settings")
        for (ratio in listOf(0f, 4f / 3, 20f / 9)) {
            aspect(ratio)
            tap("music-audition")
            hold()
            node("music-theme-rain").assertIsSelected()
            node("music-version-normal").assertIsSelected()
            for (id in lengths.keys) node("music-theme-$id").assertIsDisplayed()
            for (id in listOf("normal", "riichi", "attack")) node("music-version-$id").assertIsDisplayed()
            node("music-toggle").assertIsDisplayed()
            node("music-seek").assertIsDisplayed()
            if (ratio == 0f) {
                shot("music-audition", "music-toggle", "music-seek", "music-theme-rain", "music-theme-spark")
                tap("music-toggle")
                compose.onNodeWithText("继续试听").assertIsDisplayed()
                node("music-seek").performSemanticsAction(SemanticsActions.SetProgress) { it(15f) }
                tap("music-toggle")
                compose.onNodeWithText("暂停试听").assertIsDisplayed()
                for ((id, duration) in lengths) {
                    tap("music-theme-$id")
                    node("music-theme-$id").assertIsSelected()
                    node("music-version-normal").assertIsSelected()
                    val range = node("music-seek").fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
                    assertEquals(0f..duration, range.range)
                    for (part in listOf("riichi", "attack")) {
                        val tag = "music-version-$part"
                        if (id == "porch") node(tag).assertIsNotEnabled() else {
                            tap(tag)
                            node(tag).assertIsSelected()
                            tap("music-version-normal")
                            node("music-version-normal").assertIsSelected()
                        }
                    }
                }
                tap("music-version-attack")
            }
            if (ratio == 0f) back() else tap("music-audition-back")
            node("music-audition").assertIsDisplayed()
            assertEquals(original.musicVolume, ui.musicVolume)
            assertEquals(original.id, ui.id)
            assertEquals(original.step, ui.step)
        }
        aspect(0f)
        tap("sound-back")
        await("settings panel finished returning to the garden") { shown("home-settings") }
        node("home-settings").assertIsDisplayed()
    }
}
