package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** -e fixture true -e gles true|false -e class dev.riichi.table.DisplayTest */
@RunWith(AndroidJUnit4::class)
class DisplayTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = "display-${UUID.randomUUID()}.db"
    private val forceGles = InstrumentationRegistry.getArguments().getString("gles").toBoolean()
    private lateinit var root: ViewGroup
    private lateinit var game: Game

    private val fixture = object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
            check(Game.fixtureDb == null)
            runner.runOnMainSync {
                Game.fixtureAspect = 0f
                TableNative.fixtureGles = forceGles
                Game.fixtureDb = name
            }
        }

        override fun after() {
            runner.runOnMainSync {
                Game.fixtureDb = null
                TableNative.fixtureGles = false
                Game.fixtureAspect = 0f
            }
            runner.targetContext.deleteDatabase(name)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private fun report(message: String) {
        val line = "Display elapsed=${SystemClock.elapsedRealtime()} gles=$forceGles $message"
        Log.i("DisplayTest", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    // Read both the platform buffer size and its screen placement. During a
    // resize the View may already be laid out while the old buffer is live.
    private fun tableBounds(): Rect? = compose.runOnUiThread {
        val view = root.descendants.filterIsInstance<SurfaceView>().firstOrNull {
            it.isShown && it.holder.surface.isValid
        } ?: return@runOnUiThread null
        val frame = view.holder.surfaceFrame
        if (frame.isEmpty || frame.width() != view.width || frame.height() != view.height) {
            return@runOnUiThread null
        }
        val xy = IntArray(2)
        view.getLocationInWindow(xy)
        Rect(xy[0].toFloat(), xy[1].toFloat(), (xy[0] + view.width).toFloat(), (xy[1] + view.height).toFloat())
    }

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun tile(index: Int) = hasTestTag("hand-$index")

    private fun tap(matcher: SemanticsMatcher) {
        compose.onNode(matcher).assertIsDisplayed().performTouchInput { click() }
    }

    private fun inside(matcher: SemanticsMatcher, table: Rect): Rect {
        val bounds = compose.onNode(matcher).assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        assertTrue("${matcher.description}: $bounds outside $table",
            bounds.width > 0f && bounds.height > 0f &&
                bounds.left >= table.left - 2 && bounds.right <= table.right + 2 &&
                bounds.top >= table.top - 2 && bounds.bottom <= table.bottom + 2)
        return bounds
    }

    private fun checkMenu(table: Rect) {
        val menu = hasContentDescription("菜单")
        inside(menu, table)
        tap(menu)
        val resume = hasTestTag("menu-continue")
        compose.waitUntil(10_000) { exists(resume) }
        compose.waitForIdle()
        val anchor = inside(resume, table)
        listOf("menu-new", "menu-home", "assist-off", "assist-hint", "assist-auto").forEach {
            inside(hasTestTag(it), table)
        }
        fun checkBack(tag: String) {
            val back = hasTestTag(tag)
            compose.waitUntil(10_000) { exists(back) }
            compose.waitForIdle()
            val box = inside(back, table)
            assertEquals("fixed return x for $tag", anchor.center.x, box.center.x, 2f)
            assertEquals("fixed return y for $tag", anchor.center.y, box.center.y, 2f)
        }
        tap(hasTestTag("sound-settings"))
        checkBack("sound-back")
        // Both settings pages have a scrolling body on short displays.
        compose.onNode(hasTestTag("sound-credits")).performScrollTo()
        tap(hasTestTag("sound-credits"))
        checkBack("credits-back")
        val es = hasText("OpenGL ES", substring = true) or hasText("GLES", substring = true)
        val backend = if (forceGles) es else es or hasText("Vulkan", substring = true)
        val label = compose.onNode(backend).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString { it.text }
        report("width=${table.width.toInt()} backend=$label")
        tap(hasTestTag("credits-back"))
        checkBack("sound-back")
        tap(hasTestTag("sound-back"))
        checkBack("menu-continue")
        tap(resume)
        compose.waitUntil(10_000) { !exists(resume) && exists(tile(0)) }
    }

    private fun resize(aspect: Float, full: Rect, last: Int) {
        compose.runOnUiThread { Game.fixtureAspect = aspect }
        compose.waitUntil(15_000) {
            val rect = tableBounds() ?: return@waitUntil false
            if (aspect == 0f) rect == full else abs(rect.width / rect.height - aspect) < .01f
        }
        // Native projection updates arrive on a separate Choreographer.
        SystemClock.sleep(350)
        compose.waitUntil(10_000) { exists(tile(0)) && exists(tile(last)) }
        val table = checkNotNull(tableBounds())
        val left = inside(tile(0), table)
        val right = inside(tile(last), table)
        assertTrue(left.right < right.left)
        report("aspect=$aspect width=${table.width.toInt()} height=${table.height.toInt()} " +
            "firstX=${left.center.x} lastX=${right.center.x}")
        SystemClock.sleep(2500)
        tap(tile(0))
        compose.onNode(tile(0)).assertIsSelected()
        SystemClock.sleep(300)
        tap(tile(last))
        compose.onNode(tile(0)).assertIsNotSelected()
        compose.onNode(tile(last)).assertIsSelected()
        SystemClock.sleep(300)
        checkMenu(table)
        assertEquals(0, game.state.value.step)
    }

    private fun discardAndVerify() {
        val state = game.state.value
        val index = checkNotNull(state.board).getJSONArray("hand").length() / 2
        tap(tile(index))
        compose.onNode(tile(index)).assertIsSelected()
        SystemClock.sleep(300)
        tap(tile(index))
        // A call window may precede the next draw. Pass through it using the UI.
        var previous = state.step
        while (true) {
            compose.waitUntil(30_000) {
                val ui = game.state.value
                check(ui.error == null) { ui.error.orEmpty() }
                !ui.working && ui.step > previous && ui.board?.let { it.needsPlayer() || it.settled() } == true
            }
            val current = game.state.value
            val actions = checkNotNull(current.board).actions()
            val next = (0 until actions.length()).map { actions.getJSONObject(it) }
                .firstOrNull { it.optString("type") == "dahai" }
            if (next != null) {
                val slot = next.getInt("index")
                compose.waitUntil(10_000) { exists(tile(slot)) }
                inside(tile(slot), checkNotNull(tableBounds()))
                tap(tile(slot))
                compose.onNode(tile(slot)).assertIsSelected()
                report("discard=$index step=${current.step} next hand hit=$slot")
                break
            }
            previous = current.step
            val pass = hasContentDescription("过")
            compose.waitUntil(10_000) { exists(pass) }
            tap(pass)
        }
        val journal = Journal(runner.targetContext, name)
        try {
            runBlocking {
                val save = checkNotNull(journal.latest())
                assertEquals(42L, save.seed)
                val decision = journal.decisions(save.id).first()
                assertEquals(0, decision.step)
                val discard = decision.board.actions().getJSONObject(decision.selected)
                assertEquals("dahai", discard.getString("type"))
                assertEquals(index, discard.getInt("index"))
            }
        } finally {
            journal.close()
        }
        SystemClock.sleep(800)
    }

    @Test
    fun resizeAndPlay() {
        val activity = compose.activity
        compose.runOnUiThread {
            root = activity.window.decorView as ViewGroup
            game = ViewModelProvider(activity)[Game::class.java]
        }
        compose.waitUntil(60_000) { exists(tile(0)) && tableBounds() != null }
        val full = checkNotNull(tableBounds())
        val last = checkNotNull(game.state.value.board).getJSONArray("hand").length() - 1
        for (aspect in listOf(16f / 9f, 20f / 9f, 4f / 3f, 0f)) resize(aspect, full, last)
        discardAndVerify()
    }
}
