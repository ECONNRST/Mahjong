package dev.riichi.table

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.rules.ExternalResource

/**
 * Optional foreground for isolated instrumentation matches on a locked test
 * tablet. Only the test APK registers this callback. The device stays locked.
 * Never show a regular game, a saved match or a manual preview here.
 */
internal class FixtureScreen : ExternalResource() {
    private val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val callback = ActivityLifecycleCallback { activity, stage ->
        if (stage == Stage.CREATED && activity is MainActivity && Build.VERSION.SDK_INT >= 27 &&
            BuildConfig.DEBUG && activity.packageName == "dev.riichi.table.qa" &&
            Game.fixtureDb != null && !activity.intent.getBooleanExtra("soundPreview", false)) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        }
    }

    override fun before() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("fixture") == "true" && args.getString("showFixture") == "true") {
            instrumentation.runOnMainSync { monitor.addLifecycleCallback(callback) }
        }
    }

    override fun after() {
        instrumentation.runOnMainSync { monitor.removeLifecycleCallback(callback) }
    }
}
