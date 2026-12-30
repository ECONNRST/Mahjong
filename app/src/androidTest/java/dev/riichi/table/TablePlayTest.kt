package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
class TablePlayTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val name = "table-play-${UUID.randomUUID()}.db"

    // Runner extras are not Activity intent extras. Install the isolated database
    // before ActivityScenario launches, and keep it until the activity closes.
    private val fixture = object : ExternalResource() {
        override fun before() {
            assumeTrue("Pass -e fixture true to run TablePlayTest",
                InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && Game.fixtureDb == null)
            Game.fixtureDb = name
        }

        override fun after() {
            Game.fixtureDb = null
            instrumentation.targetContext.deleteDatabase(name)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private fun report(message: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$message\n") })
    }

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun await(matcher: SemanticsMatcher, timeout: Long = 15_000L) {
        compose.waitUntil(timeoutMillis = timeout) { exists(matcher) }
        compose.onAllNodes(matcher)[0].assertIsDisplayed()
    }

    private fun press(matcher: SemanticsMatcher) {
        val enabled = matcher and isEnabled()
        await(enabled)
        compose.onNode(enabled).performClick()
    }

    private fun tile(index: Int) {
        val tag = hasTestTag("hand-$index")
        await(tag)
        compose.onNode(tag).performTouchInput { click() }
    }

    private fun hintsOff() {
        await(hasTestTag("review-hints"))
        compose.onNode(hasTestTag("review-policy")).assertDoesNotExist()
        compose.onNode(hasTestTag("review-compare")).assertDoesNotExist()
        compose.onNodeWithText("直接揭晓").assertDoesNotExist()
        compose.onNodeWithText("Miai 偏好").assertDoesNotExist()
        compose.onNodeWithText("实战").assertDoesNotExist()
    }

    private fun policy() {
        await(hasText("Miai 偏好"))
        press(hasTestTag("review-policy-tab"))
        await(hasText("%", substring = true))
        compose.onNodeWithText("分析失败").assertDoesNotExist()
    }

    private fun verifyDiscard() = runBlocking {
        val journal = Journal(instrumentation.targetContext, name)
        try {
            val save = checkNotNull(journal.latest())
            assertEquals(42L, save.seed)
            val first = journal.decisions(save.id).first()
            assertTrue(first.marked)
            val action = first.board.actions().getJSONObject(first.selected)
            assertEquals("dahai", action.getString("type"))
            assertEquals(1, action.getInt("index"))
        } finally {
            journal.close()
        }
    }

    @Test
    fun bookmarkDiscardRetryAndSettle() {
        await(hasTestTag("hand-13"), 60_000L)
        press(hasContentDescription("添加书签"))
        await(hasContentDescription("取消书签"))
        tile(0)
        tile(1)
        await(hasContentDescription("取消书签"))
        tile(1)
        await(hasContentDescription("添加书签"))
        press(hasContentDescription("菜单"))
        press(hasTestTag("menu-replay"))
        hintsOff()
        press(hasTestTag("replay-directory"))
        press(hasTestTag("replay-bookmarks"))
        await(hasTestTag("replay-mark-0"))
        press(hasTestTag("replay-mark-0"))
        verifyDiscard()
        report("Bookmarked discard at slot 1 verified in the fixture journal")

        press(hasTestTag("review-hints"))
        policy()
        await(hasText("实战"))
        await(hasText("建议"))
        compose.onNodeWithText("重选").assertDoesNotExist()
        press(hasTestTag("review-hints"))
        hintsOff()
        press(hasTestTag("review-hints"))
        policy()
        press(hasTestTag("review-hand-0"))
        await(hasTestTag("review-outs-active"))
        compose.onNodeWithText("再试一次").assertDoesNotExist()
        report("Hints stay hidden until enabled, with read-only candidate inspection")

        press(hasTestTag("replay-return"))
        await(hasTestTag("menu-continue"))
        val start = SystemClock.elapsedRealtime()
        press(hasTestTag("assist-auto"))
        press(hasTestTag("menu-continue"))
        await(hasText("回放与复盘"), 90_000L)
        await(hasText("下一局") or hasText("新开对局"))
        report("First hand settled after ${SystemClock.elapsedRealtime() - start} ms of autoplay")
    }
}
