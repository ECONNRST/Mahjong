package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.espresso.IdlingPolicies
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain

/** Start from the selected format, waiting for each real UI control in the caller's clock. */
internal fun confirmAiRoom(press: (String) -> Unit) {
    press("new-match-confirm")
    for (seat in 1..3) press("lan-ai-$seat")
    press("lan-start")
}

/** Real activity, private journal and no user settings. Install the fixture before ActivityScenario. */
internal class FixtureTable(private val home: Boolean = false) {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    // Software emulators may take much longer per frame. Extend deadlines only.
    private val timeoutScale = args.getString("timeoutScale")?.toIntOrNull()?.coerceIn(1, 20) ?: 1
    private val database = "table-ui-${UUID.randomUUID()}.db"
    private var lifetime: Job? = null
    val compose = createAndroidComposeRule<MainActivity>()
    lateinit var game: Game
        private set
    val ui get() = game.state.value
    private val fixture = object : ExternalResource() {
        private val originalTimeout by lazy { IdlingPolicies.getMasterIdlingPolicy() }
        override fun before() {
            assumeTrue("Use -e fixture true", args.getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName == "dev.riichi.table.qa")
            check(Game.fixtureDb == null && !Game.fixtureHome)
            if (args.getString("simple") == "true") {
                journal { it.start(42L, simple = true) }
            }
            runner.runOnMainSync {
                TableNative.fixtureGles = args.getString("gles").toBoolean()
                Game.fixtureDb = database
                Game.fixtureHome = home
            }
            // On CPU-only AVDs even the first SoundPool load can outlast
            // Espresso's 60 s deadline before the first Compose interaction.
            if (timeoutScale > 1) {
                IdlingPolicies.setMasterPolicyTimeout(
                    originalTimeout.idleTimeout * timeoutScale, originalTimeout.idleTimeoutUnit)
            }
        }

        override fun after() {
            try {
                lifetime?.let { runBlocking { withTimeout(15_000) { it.join() } } }
            } finally {
                runner.runOnMainSync {
                    Game.fixtureAspect = 0f
                    TableNative.fixtureGles = false
                    Game.fixtureHome = false
                    Game.fixtureDb = null
                }
                if (timeoutScale > 1) {
                    IdlingPolicies.setMasterPolicyTimeout(originalTimeout.idleTimeout, originalTimeout.idleTimeoutUnit)
                }
                runner.targetContext.deleteDatabase(database)
            }
        }
    }

    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    fun <T> journal(block: suspend (Journal) -> T): T {
        val journal = Journal(runner.targetContext, database)
        return try {
            runBlocking { withTimeout(30_000) { block(journal) } }
        } finally {
            journal.close()
        }
    }

    fun report(message: String) {
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$message\n") })
    }

    // Pace Compose alongside the independent Surface, Room and JNI workers.
    // Timeouts are real time. Entrance animations require actual Compose frames.
    private fun frame() {
        val remaining = SystemClock.uptimeMillis() + 16
        compose.mainClock.advanceTimeByFrame()
        val wait = remaining - SystemClock.uptimeMillis()
        if (wait > 0) SystemClock.sleep(wait)
    }

    fun hold(ms: Long = 260) {
        val until = compose.mainClock.currentTime + ms
        while (compose.mainClock.currentTime < until) frame()
    }

    fun await(label: String, timeout: Long = 30_000, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout * timeoutScale
        while (!ready()) {
            check(ui.error == null) { "Waiting for $label: ${ui.error}" }
            check(SystemClock.uptimeMillis() < end) {
                "Waiting for $label: game=${ui.id} step=${ui.step} review=${game.fixtureVisibleReview} " +
                    "library=${ui.library?.size} working=${ui.working} notice=${ui.notice}"
            }
            frame()
        }
    }

    fun node(tag: String) = compose.onNodeWithTag(tag)
    fun shown(tag: String) = node(tag).isDisplayed()
    fun description(tag: String) = node(tag).fetchSemanticsNode()
        .config[SemanticsProperties.ContentDescription].joinToString(" ")
    fun tap(matcher: SemanticsMatcher) {
        val target = compose.onNode(matcher and isEnabled())
        await(matcher.description) { target.isDisplayed() }
        target.performTouchInput { click() }
        hold(125)
    }
    fun tap(tag: String) = tap(hasTestTag(tag))
    fun chooseRoomFormat(entry: String = "home-new") {
        tap(entry)
        tap("lan-create")
    }
    fun startAiRoom() = confirmAiRoom(::tap)
    fun menu() = tap(hasContentDescription("菜单"))
    fun back() {
        val activity = compose.activity
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        hold()
    }

    fun aspect(ratio: Float) {
        compose.runOnUiThread { Game.fixtureAspect = ratio }
        hold(340)
    }

    private fun foreground(): Boolean {
        val activity = compose.activity
        return compose.runOnUiThread { activity.hasWindowFocus() && activity.window.decorView.isShown }
    }

    fun shot(label: String, vararg tags: String) {
        await(label) { !ui.working && tags.all { shown(it) } }
        hold()
        compose.waitForIdle()
        tags.forEach { node(it).assertIsDisplayed() }
        if (args.getString("capture") != "true") return
        check(foreground()) { "QA window lost focus before $label" }
        report("screen=$label")
        hold(1900)
    }

    fun test(block: FixtureTable.() -> Unit) {
        val activity = compose.activity
        game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        lifetime = game.viewModelScope.coroutineContext.job
        compose.mainClock.autoAdvance = false
        try {
            await("foreground fixture", 60_000) {
                !ui.working && foreground() && if (home) shown("home")
                else ui.board?.needsPlayer() == true && shown("hand-13")
            }
            hold(380)
            block()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
