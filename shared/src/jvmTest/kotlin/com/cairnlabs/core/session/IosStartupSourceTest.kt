package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.5 and P33.4: the iPhone's start, read as text (UIKit cannot run on a PC). [IosLaunchTest] tests the order itself.
 * - Swift can call only `launch(enclave, aes)`, `attach(scene)`, `detach(scene)` and, from P33.6, `contentController()`
 *   (the Compose screens, Debug builds only), from P33.9 `firstRun()` (the SwiftUI first-run screens' models) and
 *   `userInteraction()` (the idle lock); the rest of the iPhone wiring is internal.
 * - `attach` shows the cover before it returns: the window first, then the capture watch, with no queue.
 * - The order of `launch`; P33.4's two places are filled from the Keychain, which only `IosKeychain` calls.
 */
class IosStartupSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val iosMain = "shared/src/iosMain/kotlin/com/cairnlabs/core/session"
    private val startup = code("$iosMain/IosStartup.kt")

    /**
     * The declarations at one indent (0: top level, 4: members of a top-level object) that are not `private` or
     * `internal`: what Swift would see. Every line at that indent counts, whatever starts it (an annotation, `suspend`,
     * `operator`, `infix`...), so a form this does not know is reported, not missed. Only `init` blocks are left out.
     */
    private fun publicAt(indent: Int, text: String): List<String> = text.lines()
        .filter { it.isNotBlank() && it.length > indent && it.take(indent).isBlank() && !it[indent].isWhitespace() }
        .map { it.trim().replace(Regex("""@[\w.:]+(\([^)]*\))?\s*"""), "").trim() } // an annotation's own line is then empty
        .filter { it.isNotEmpty() && it[0] != '}' && it[0] != ')' && it[0] != ']' }
        .filterNot { it.startsWith("package ") || it.startsWith("import ") || it.startsWith("init ") || it == "init{" }
        .filterNot { Regex("""^(private|internal)\b""").containsMatchIn(it) }
        .map { line ->
            Regex("""\b(?:class|object|interface|fun|val|var|typealias)\s+(?:<[^>]*>\s*)?([A-Za-z_]\w*)""").find(line)?.groupValues?.get(1) ?: line
        }

    @Test
    fun swiftCanCallOnlyLaunchAttachAndDetach() {
        assertTrue(startup.contains("object IosStartup {"))
        assertEquals(listOf("IosStartup"), publicAt(0, startup))
        assertEquals(listOf("launch", "attach", "detach", "contentController", "firstRun", "gallery", "userInteraction"), publicAt(4, startup))
        assertTrue(startup.contains("fun gallery(): IosGallery"))
        assertTrue(startup.contains("fun firstRun(): IosFirstRun"))
        assertTrue(startup.contains("fun contentController(): UIViewController"))
        assertTrue(startup.contains("fun userInteraction()"))
        assertTrue(startup.contains("fun launch(enclave: EnclaveShim, aes: AesGcmShim)"))
        assertTrue(startup.contains("fun attach(scene: UIWindowScene)"))
        assertTrue(startup.contains("fun detach(scene: UIWindowScene)"))
        for (name in listOf("IosCoverWindow", "IosCaptureWatch", "IosLifecycle", "IosKeys")) {
            assertEquals(emptyList(), publicAt(0, code("$iosMain/$name.kt")), "$name: nothing public")
        }
    }

    @Test
    fun attachShowsTheCoverBeforeItReturns() {
        val attach = startup.substringAfter("fun attach(scene: UIWindowScene)").substringBefore("fun detach(")
        val window = attach.indexOf("IosCoverWindow(scene, driver.cover)")
        val watch = attach.indexOf("IosCaptureWatch(scene)")
        assertTrue(window >= 0 && watch > window, "the cover window first, then the capture watch")
        assertTrue(attach.contains(".also { it.start() }"), "the first reading before attach returns")
        assertTrue(attach.indexOf("earlier?.remove()") > window, "a replaced scene's cover goes only after the new one is up")
        for (q in listOf("dispatch_async", "onMain", "onWorker", "onLowPriority")) assertFalse(attach.contains(q), "no $q in attach")
        assertTrue(attach.contains("checkNotNull(started)"), "attach never runs before launch")
    }

    @Test
    fun detachReleasesOnlyWhatBelongsToThatScene() {
        val detach = startup.substringAfter("fun detach(scene: UIWindowScene)").substringBefore("private fun startLocking")
        assertTrue(detach.contains("captureWatch?.takeIf { it.scene === scene }"))
        assertTrue(detach.contains("coverWindow?.takeIf { it.scene === scene }"))
        assertTrue(detach.contains("it.stop()") && detach.contains("it.remove()"))
    }

    @Test
    fun theDeclarationCheckSeesEveryForm() {
        val sample = """
            object S {
                fun a() {}
                @Throws(Exception::class) fun b() {}
                @JvmStatic
                fun c() {}
                suspend fun d() {}
                operator fun plus(o: Int) = 0
                infix fun e(o: Int) = 0
                @Volatile var f = 0
                private fun hidden() {}
                internal val alsoHidden = 0
                @Volatile
                private var g = 0
            }
        """.trimIndent()
        assertEquals(listOf("a", "b", "c", "d", "plus", "e", "f"), publicAt(4, sample))
        assertEquals(listOf("S"), publicAt(0, sample))
    }

    @Test
    fun theCoverFollowsTheDriverAtOnce() {
        assertTrue(startup.contains("onCover = { coverWindow?.show(it) }"))
    }

    @Test
    fun launchRunsInThePlansOrder() {
        val launch = startup.substringAfter("fun launch(enclave: EnclaveShim, aes: AesGcmShim)").substringBefore("fun attach(")
        val steps = listOf(
            "check(NSThread.isMainThread)",
            "VaultCrypto.initialize()",
            "IosFolders.files()",
            "IosFolders.noBackup()",
            "Housekeeping(files, noBackup)",
            "IosKeychain()",
            "IosKeys(files, keychain, enclave, aes, worker = ::onWorker)",
            "IosLaunch(",
            ").launch()",
        )
        val at = steps.map { launch.indexOf(it) }
        assertTrue(at.none { it < 0 }, "every step is there: ${steps.zip(at)}")
        assertEquals(at.sorted(), at, "in order: ${steps.zip(at)}")
        assertTrue(launch.contains("housekeeping.atLaunch()\n                com.cairnlabs.core.share.IosShareInbox.collect(files)"))
        assertTrue(launch.contains("worker = ::onWorker"))
        assertTrue(launch.contains("lowPriority = ::onLowPriority"))
        assertTrue(launch.contains("{ files.keepOutOfSystemBackup() }, { noBackup.keepOutOfSystemBackup() }"))
    }

    @Test
    fun theLockSweepsOnTheWorkerAndTheNoticeHearsScreenshots() {
        val locking = startup.substringAfter("private fun startLocking").substringBefore("private fun watchProtectedData")
        assertTrue(locking.contains("background = ::onWorker"))
        assertTrue(locking.contains("onWorker {\n                    housekeeping.onLock()"))
        // Build 23 (share-in, parked until App Groups): the shared folder follows each lock and unlock, and items move
        // in on the serial worker before the unlock's own work.
        assertTrue(locking.contains("com.cairnlabs.core.share.IosShareInbox.mirror(it)"))
        assertTrue(locking.contains("onForeground = { files?.let { f -> onWorker { com.cairnlabs.core.share.IosShareInbox.collect(f) } } }"))
        assertTrue(locking.contains("afterWork = { block -> onWorker { onMain(block) } }"))
        assertTrue(locking.contains("ScreenshotNotice(manager) { driver.covered }"))
        assertTrue(locking.contains("driver, onScreenshot = { notice.onScreenshot() }, readCapture = { captureWatch?.read() },"))
        assertTrue(startup.contains("dispatch_queue_create(\"worker\", null)"), "one serial queue for the vault")
    }

    @Test
    fun theKeychainPlacesAreFilledAndOnlyIosKeychainCallsTheKeychain() {
        val launch = startup.substringAfter("fun launch(enclave: EnclaveShim, aes: AesGcmShim)").substringBefore("fun attach(")
        // IosLaunch keeps the guard (no vault for certain, after the sweep); this only gives it the deletion.
        assertTrue(launch.contains("forgetOldKeychainItems = { keychain.deleteAll() }"))
        assertTrue(launch.contains("val erased = runCatching { madeKeys.eraser.finishIfPending() }.getOrDefault(false)"))
        assertFalse(launch.contains("forgetOldKeychainItems = null"))
        for (k in listOf("SecItem", "kSecClass", "kSecAttr", "LAContext", "SecKey", "Security.")) {
            assertFalse(startup.contains(k), "no $k here: the Keychain is IosKeychain's")
        }
        val keys = code("$iosMain/IosKeys.kt")
        assertTrue(keys.contains("val eraser: VaultEraser = iosVaultEraser(files, keychain) { forgetBackups() }"))
        val eraser = code("shared/src/iosLogic/kotlin/com/cairnlabs/core/engine/IosVaultEraser.kt")
        val step = eraser.substringAfter("VaultEraser(files, deleteKeys = {")
        // The keys go first; the "don't ask about originals" file after, and it can never stop the erase (P33.12).
        assertTrue(step.trimStart().startsWith("keychain.deleteAll()"))
        assertTrue(step.contains("runCatching { com.cairnlabs.core.files.OriginalsChoice(files).delete() }"))
    }

    @Test
    fun protectedDataIsNotReadFromUiKitOnTheWorker() {
        assertTrue(startup.contains("protectedDataAvailable = { protectedData }"))
        val watchFn = startup.substringAfter("private fun watchProtectedData()").substringBefore("private fun onWorker")
        assertTrue(watchFn.contains("UIApplicationProtectedDataDidBecomeAvailable"))
        assertTrue(watchFn.contains("UIApplicationProtectedDataWillBecomeUnavailable"))
    }
}
