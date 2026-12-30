package dev.riichi.table

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HandGestureTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = "hand-gesture-${UUID.randomUUID()}.db"
    private val fixture = object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
            check(Game.fixtureDb == null)
            Game.fixtureDb = name
        }

        override fun after() {
            Game.fixtureDb = null
            runner.targetContext.deleteDatabase(name)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private fun tile(slot: Int) = compose.onNode(hasTestTag("hand-$slot")).assertIsDisplayed()

    private fun unchanged(journal: Journal, initial: Save) {
        compose.waitForIdle()
        runBlocking {
            assertEquals(initial, journal.latest())
            assertTrue(journal.decisions(initial.id).isEmpty())
        }
    }

    @Test
    fun onlyUpwardReleaseDiscards() {
        compose.waitUntil(timeoutMillis = 60_000) {
            compose.onAllNodes(hasTestTag("hand-3")).fetchSemanticsNodes().isNotEmpty()
        }
        val activity = compose.activity
        val game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        val journal = Journal(runner.targetContext, name)
        try {
            val initial = runBlocking { checkNotNull(journal.latest()) }
            assertEquals(42L, initial.seed)
            assertTrue(initial.history.isEmpty())

            // A little finger movement within touch slop still selects the tile.
            tile(3).performTouchInput {
                swipe(center, center + Offset(1f, -1f), durationMillis = 80)
            }
            tile(3).assertIsSelected()
            unchanged(journal, initial)

            // Dragging a selected tile sideways must not become a second tap.
            tile(3).performTouchInput {
                swipe(center, center + Offset(height * 1.2f, 0f), durationMillis = 200)
            }
            unchanged(journal, initial)

            // Exceed the vertical threshold, but travel even farther to the left.
            tile(8).performTouchInput {
                swipe(center, center + Offset(-height * 1.35f, -height * .8f), durationMillis = 240)
            }
            unchanged(journal, initial)

            // One continuous contact crosses the threshold then returns before release.
            tile(5).performTouchInput {
                down(center)
                for (i in 1..8) moveTo(center - Offset(0f, height * .15f * i), 20L)
                for (i in 7 downTo 0) moveTo(center - Offset(0f, height * .15f * i), 20L)
                advanceEventTime(24L)
                up()
            }
            unchanged(journal, initial)

            val slot = 9
            tile(slot).performTouchInput {
                swipe(center, center + Offset(height * .10f, -height * 1.25f), durationMillis = 240)
            }
            compose.waitUntil(timeoutMillis = 30_000) {
                val state = game.state.value
                check(state.error == null) { state.error.orEmpty() }
                !state.working && state.step > 0 && state.board?.let { it.needsPlayer() || it.settled() } == true
            }
            runBlocking {
                // Opponents can already have played several batches. Count only human choices.
                val decision = journal.decisions(initial.id).single()
                assertEquals(0, decision.step)
                val action = decision.board.actions().getJSONObject(decision.selected)
                assertEquals("dahai", action.getString("type"))
                assertEquals(slot, action.getInt("index"))
                assertEquals(decision.selected, checkNotNull(journal.latest()).history.first().first())
            }
        } finally {
            journal.close()
        }
    }
}
