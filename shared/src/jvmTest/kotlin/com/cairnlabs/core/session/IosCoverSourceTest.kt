package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.5: the iPhone's cover window, capture watch and screenshot observer, read as text (UIKit cannot run on a PC).
 * - The cover is shown at once, with no queue and no animation, flushed before it returns, and never made key.
 * - The keyboard is closed when the cover goes up.
 * - The capture watch reads once when it starts, and listens to both sources.
 * - Nothing here, nor the notice, writes anything: no file system, no `NSUserDefaults`.
 */
class IosCoverSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    /** The code without comments, so a KDoc that names a rule does not count as following it. */
    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val iosMain = "shared/src/iosMain/kotlin/com/cairnlabs/core/session"
    private val cover = code("$iosMain/IosCoverWindow.kt")
    private val watch = code("$iosMain/IosCaptureWatch.kt")
    private val lifecycle = code("$iosMain/IosLifecycle.kt")
    private val notice = code("shared/src/iosLogic/kotlin/com/cairnlabs/core/session/ScreenshotNotice.kt")

    private val queues = listOf("dispatch_async", "dispatch_after", "performSelector", "NSOperationQueue", "launch(", "Dispatchers")

    @Test
    fun theCoverIsShownWithNoQueue() {
        for (q in queues) {
            assertFalse(cover.contains(q), "the cover window must not use $q")
            assertFalse(watch.contains(q), "the capture watch must not use $q")
        }
        val observers = lifecycle.substringAfter("class IosLifecycle(")
        for (q in queues) assertFalse(observers.contains(q), "the lifecycle observers run at once, with no $q")
        assertTrue(Regex("""addObserverForName\(name, null, null\)""").containsMatchIn(lifecycle), "no queue: run on the posting thread")
    }

    @Test
    fun theCoverHasNoAnimationAndIsFlushedBeforeItReturns() {
        val show = cover.substringAfter("fun show(cover: Cover)").substringBefore("fun remove()")
        assertTrue(show.contains("CATransaction.setDisableActions(true)"))
        assertTrue(show.contains("UIView.performWithoutAnimation"))
        assertTrue(show.contains("CATransaction.flush()"), "on screen before the notification returns")
        assertTrue(show.indexOf("CATransaction.commit()") < show.indexOf("CATransaction.flush()"))
        for (anim in listOf("animateWithDuration", "UIViewPropertyAnimator", "transitionWithView", "CABasicAnimation", "alpha")) {
            assertFalse(cover.contains(anim), "no $anim")
        }
    }

    @Test
    fun theCoverWindowIsNeverKey() {
        assertFalse(cover.contains("makeKeyAndVisible"))
        assertFalse(cover.contains("makeKeyWindow"))
        assertFalse(cover.contains("becomeKeyWindow"))
        assertTrue(Regex("""override fun canBecomeKeyWindow\(\): Boolean = false""").containsMatchIn(cover))
        assertTrue(cover.contains("private val window = CoverUIWindow(scene)"), "the window is the one that refuses")
    }

    @Test
    fun theCoverIsAboveAlertsAndTakesTouches() {
        assertTrue(cover.contains("window.windowLevel = UIWindowLevelAlert + 1.0"))
        assertTrue(cover.contains("window.userInteractionEnabled = true"))
        assertTrue(cover.contains("view.userInteractionEnabled = true"))
        assertFalse(cover.contains("userInteractionEnabled = false"))
        assertFalse(cover.contains("hitTest"), "no touch passes through it")
    }

    @Test
    fun theCoverIsUpFromTheStartAndSaysWhyOnlyWhenCaptured() {
        val init = cover.substringAfter("init {").substringBefore("fun show(")
        assertTrue(init.trimEnd().endsWith("show(first)\n    }"), "created with the driver's current cover")
        val show = cover.substringAfter("fun show(cover: Cover)").substringBefore("fun remove()")
        assertTrue(show.contains("line.text = cover.line"))
        assertTrue(show.contains("line.hidden = cover.line == null"), "INACTIVE: no text")
        assertFalse(cover.contains("UIImage"), "no logo")
    }

    @Test
    fun theKeyboardIsClosedWhenTheCoverGoesUp() {
        val show = cover.substringAfter("fun show(cover: Cover)").substringBefore("fun remove()")
        assertTrue(show.contains("if (goesUp) closeKeyboard()"))
        assertTrue(show.indexOf("window.hidden = false") < show.indexOf("closeKeyboard()"), "the cover first")
        val close = cover.substringAfter("private fun closeKeyboard()").substringBefore("private class CoverUIWindow")
        assertTrue(close.contains("scene.windows"))
        assertTrue(close.contains("endEditing(true)"))
    }

    @Test
    fun theCaptureWatchReadsOnceAndListensToBothSources() {
        val start = watch.substringAfter("fun start()").substringBefore("fun stop()")
        assertTrue(start.trimEnd().endsWith("read()\n    }"), "the first reading, before start returns")
        assertTrue(start.contains("UIScreenCapturedDidChangeNotification"))
        assertTrue(start.contains("registerForTraitChanges"))
        assertTrue(start.contains("\"UITraitSceneCaptureState\""))
        val read = watch.substringAfter("internal fun read()")
        assertTrue(read.contains("scene.traitCollection.sceneCaptureState"))
        assertTrue(read.contains("scene.screen.captured"))
        assertTrue(read.contains("CaptureState.isCaptured("), "the rule tested on the PC decides")
    }

    @Test
    fun theCaptureStateIsReadAgainBeforeTheCoverCanComeDown() {
        val observers = lifecycle.substringAfter("fun start()").substringBefore("private fun on(")
        val active = observers.substringAfter("on(UIApplicationDidBecomeActiveNotification) {").substringBefore("}")
        assertTrue(active.contains("readCapture()") && active.contains("driver.active()"))
        assertTrue(active.indexOf("readCapture()") < active.indexOf("driver.active()"), "read before the cover can come down")
        val foreground = observers.substringAfter("on(UIApplicationWillEnterForegroundNotification) {").substringBefore("}")
        assertTrue(foreground.indexOf("readCapture()") in 0 until foreground.indexOf("driver.foreground()"))
        assertTrue(Regex("""(?m)^    internal fun read\(\)""").containsMatchIn(watch), "the startup can read again")
    }

    @Test
    fun aScreenshotGoesToTheNotice() {
        assertTrue(lifecycle.contains("on(UIApplicationUserDidTakeScreenshotNotification) { onScreenshot() }"))
    }

    @Test
    fun nothingIsWritten() {
        val writes = listOf("NSUserDefaults", "NSFileManager", "VaultFileSystem", "writeToFile", "writeToURL", "fopen", "Keychain", "SecItem")
        for ((name, text) in listOf("ScreenshotNotice" to notice, "IosCaptureWatch" to watch, "IosCoverWindow" to cover)) {
            for (w in writes) assertFalse(text.contains(w), "$name must not use $w")
        }
    }
}
