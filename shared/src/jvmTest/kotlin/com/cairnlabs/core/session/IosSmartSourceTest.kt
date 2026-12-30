package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Smart features on iPhone (Owner 2026-12-24), read as text (UIKit cannot run on a PC):
 * - the lock lets go of Read now's idle hold and iOS's idle timer, and removes the phone watchers;
 * - the pixels colours reads are decoded from memory, never a file (rule 6 on iPhone);
 * - photo search runs on Core ML (Owner 2026-12-25) once its downloaded models are here, its vectors and typed words
 *   wiped at the lock, nothing written;
 * - text reading stays off on iPhone, and ONNX Runtime is not used there.
 */
class IosSmartSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val iosMain = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    /** Kotlin without comments (`/* */` and `//`). */
    private fun code(path: String): String {
        val noBlock = iosMain.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    /** From [start] to the brace that closes the first `{` after it. */
    private fun block(text: String, start: String): String {
        val at = text.indexOf(start)
        assertTrue(at >= 0, "missing: $start")
        val open = text.indexOf('{', at)
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(at, i + 1)
            }
        }
        error("unbalanced after $start")
    }

    private val host get() = code("IosAppHost.kt")

    /** The smart part of the host: from its first member to the parts that are off until their own step. */
    private val smart get() = host.substringAfter("private var onScreen").substringBefore("private val noShare")

    @Test
    fun theLockReleasesReadNowAndTheWatchersAndStopsReading() {
        val listener = block(smart, "lock.manager.addLockListener")
        for (needed in listOf("smartIndex?.second?.stop()", "smartIndex = null", "colourWords.wipe()", "readNow.off()", "watchPauses(false)",
            "ItemSearch.otherWords = emptyList()", "ItemSearch.noteText = null", "ItemSearch.meaning = null")) {
            assertTrue(needed in listener, needed)
        }
    }

    @Test
    fun theIdleTimerAndTheIdleHoldGoOnlyThroughReadNow() {
        val readNow = "private val readNow" + smart.substringAfter("private val readNow").substringBefore("override fun setReadNow")
        assertTrue("lock.holdIdle()" in readNow)
        assertTrue("readNowKeepsOn = it; applyIdleTimer()" in readNow)
        // iOS's one idle timer is off while the screens or Read now want it off, so neither turns off the other's.
        assertTrue("idleTimerDisabled = screenKeptOn || readNowKeepsOn" in host)
        // Elsewhere in the smart part, nothing sets the idle timer or takes an idle hold of its own.
        val rest = smart.replace(readNow, "")
        assertFalse("idleTimerDisabled" in rest)
        assertFalse("holdIdle(" in rest)
    }

    /** Owner 2026-12-24, both phones: on a low battery the syncs and backups the app starts by itself wait. */
    @Test
    fun onALowBatteryWhatTheAppStartsByItselfWaits() {
        val auto = block(host, "private fun autoSync(")
        assertTrue("backups.power.isLow()" in auto && "backups.power.until(com.cairnlabs.core.backup.auto.IosBackups.WAIT_SYNC)" in auto)
        assertTrue("lock.manager.vault === vault && !vault.isLocked" in auto, "it resumes only for the vault still open")
        // The syncs the app starts itself go through it: at unlock, after Drive's first copy, and one owed for Wi-Fi.
        assertTrue("main { autoSync(vault) }" in block(host, "override fun syncDrive("))
        assertTrue("if (vault != null && !vault.isLocked) autoSync(vault)" in host)
        assertTrue("if (backups.power.isLow()) return autoSync(vault)" in block(host, "private fun syncIfOwed("))
        // The owner's own steps still sync at once.
        assertTrue("if (ok) onDriveSync { syncNow(vault) }" in block(host, "override fun decideHeldDeletes("))
        assertTrue("backups.power.drop(com.cairnlabs.core.backup.auto.IosBackups.WAIT_SYNC)" in host, "the lock lets go of a waiting sync")
        // Both runs wait too ("Back up now" does not: IosBackupLowBatteryTest).
        val backups = code("backup/auto/IosBackups.kt")
        assertTrue(Regex("batteryLow = power::isLow").findAll(backups).count() == 2)
        assertTrue("power.until(WAIT_FOLDER, then)" in backups && "power.until(WAIT_DRIVE, then)" in backups)
        // The rule is Smart features' battery half, and monitoring is shared, so neither turns it off under the other.
        val power = code("backup/auto/IosPower.kt")
        assertTrue("com.cairnlabs.core.smart.IosSmartPause.batteryLow(" in power)
        assertTrue("main { wait.changed() }" in power && "removeObserver(observer)" in power)
        assertFalse("batteryMonitoringEnabled" in host, "only IosPowerMonitor turns battery monitoring on or off")
    }

    @Test
    fun watchersAreRemovedWhenWatchingStops() {
        val watch = block(smart, "private fun watchPauses(")
        val off = watch.substringAfter("} else {")
        assertTrue("removeObserver(observer)" in off)
        assertTrue("pauseObservers.clear()" in off)
        assertTrue("IosPowerMonitor.end()" in off, "battery monitoring is shared with the backups' wait")
        // Every reading from a notification goes to the main thread (UIKit's battery readings are main thread only).
        assertTrue("addObserverForName(name, null, null) { main { refreshPause() } }" in watch)
        // Watching starts only with reading or Read now.
        val starts = Regex("watchPauses\\(true\\)").findAll(smart).count()
        assertTrue(starts == 2, "watchPauses(true) in startSmartIndex and setReadNow only, found $starts")
    }

    @Test
    fun pixelsAreDecodedInMemoryOnly() {
        val pictures = code("media/IosVaultPictures.kt")
        val pixels = block(pictures, "internal object IosSmartPixels")
        assertTrue("file.open().use { opened -> decryptOpened(opened, MAX_PHOTO_BYTES) }" in pixels)
        assertTrue(Regex("finally \\{\\s*VaultCrypto\\.wipe\\(bytes\\)").containsMatchIn(pixels))
        val images = code("media/IosImages.kt")
        val argb = block(images, "fun argb(")
        assertTrue("withSource(bytes)" in argb)
        assertTrue(Regex("finally \\{\\s*rgba\\.fill\\(0\\)").containsMatchIn(argb))
        // The crash counter writes one digit, never pixels; it is left out of this look.
        val smartReading = smart.substringBefore("private val smartRunGuard") + smart.substringAfter("override fun smartStoppedAfterCrashes")
        for ((path, text) in listOf("IosVaultPictures.kt" to pixels, "IosImages.argb" to argb, "IosAppHost smart" to smartReading)) {
            for (banned in listOf("NSTemporaryDirectory", "writeToFile", "writeToURL", "createFileAtPath", "CGImageDestinationCreateWithURL",
                "CGImageSourceCreateWithURL", "fopen", "openWrite", "writeDurably")) {
                assertFalse(banned in text, "$path: $banned")
            }
        }
    }

    private val clip get() = code("smart/photo/IosClipModels.kt")

    @Test
    fun photoSearchOnCoreMlTextReadingStillOff() {
        assertTrue("override val coloursAvailable: Boolean get() = true" in host)
        // Offered always; it works once its models are downloaded (Owner 2026-12-25), as on Android.
        assertTrue("override val photoSearchAvailable: Boolean get() = true" in host)
        assertTrue("private fun clipReady() = modelDownloader.ready(com.cairnlabs.core.smart.SmartFeature.PHOTO_SEARCH)" in host)
        assertTrue("MeaningSearch({ if (clipReady()) clipModels else null }" in host)
        assertTrue("if (!clipReady() || vault.isLocked || terms.isEmpty() || !vault.photoSearchOn)" in block(smart, "override fun searchByMeaning("))
        assertTrue("if (!clipReady() || vault.isLocked || !vault.photoSearchOn) return onDone(null)" in block(smart, "override fun categorize("))
        // Colours first, then photo search, as on Android.
        val models = block(smart, "private val smartModels")
        assertTrue(models.indexOf("ColourModel(") in 0 until models.indexOf("PhotoSearchModel("), models)
        // Text reading keeps AppHost's "not available" until Owner chooses how iPhone reads text.
        for (off in listOf("textReadingAvailable", "copyPhotoText", "TextModel(")) assertFalse(off in host, off)
        // Core ML only, inside IosClipModels: the host itself names no Core ML type, and no ONNX Runtime anywhere.
        assertTrue("import platform.CoreML.MLModel" in clip)
        assertTrue("computeUnits = MLComputeUnitsAll" in clip)
        for (banned in listOf("CoreML", "MLModel")) assertFalse(banned in host, banned)
        val all = iosMain.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (banned in listOf("onnxruntime", "OrtSession", "OrtEnvironment")) assertFalse(banned in all, banned)
        // Same model id as Android: the shared PhotoSearchModel and PHOTO_MODEL_ID, never an iPhone id of its own.
        assertFalse("modelId" in clip)
        assertTrue("PHOTO_MODEL_ID" in host)
    }

    @Test
    fun theLockWipesPhotoVectorsAndTypedWords() {
        val listener = block(smart, "lock.manager.addLockListener")
        for (needed in listOf("ItemSearch.meaning = null", "photoVectors.wipe()", "meaningSearch.wipe()", "photoProgress = null")) {
            assertTrue(needed in listener, needed)
        }
        // The text half is closed only if the models were ever made: the lock never loads them only to close them.
        assertTrue("if (clipModelsLazy.isInitialized()) runCatching { clipModels.closeText() }" in listener)
        assertTrue(Regex("closeText").findAll(listener).count() == 1)
        // A search's answer that comes after a lock is dropped; a search queued before it does not start.
        val search = block(smart, "override fun searchByMeaning(")
        assertTrue("if (vault.isLocked) return@onMeaning" in search)
        assertTrue(Regex("main \\{\\s*if \\(!vault\\.isLocked\\)").containsMatchIn(search))
        val categorize = block(smart, "override fun categorize(")
        assertTrue("main { if (!vault.isLocked) onDone(out) }" in categorize)
        // A load that a lock overtook keeps nothing.
        val load = block(smart, "private fun loadPhotoVectors(")
        assertTrue("if (vault.isLocked) photoVectors.wipe()" in load)
        assertTrue(Regex("finally \\{\\s*entries\\.values\\.forEach\\(VaultCrypto::wipe\\)").containsMatchIn(load))
    }

    @Test
    fun searchesHaveTheirOwnQueue() {
        // Off the main thread, off [worker] and off the reading queue, as Android's `meaningIo`.
        assertTrue("dispatch_queue_create(\"meaning-search\"" in smart)
        for (start in listOf("override fun searchByMeaning(", "override fun categorize(", "override fun searchNoteText(")) {
            val b = block(smart, start)
            assertTrue("onMeaning {" in b, start)
            assertFalse("onSmart {" in b || "worker {" in b, start)
        }
    }

    @Test
    fun clipModelsWriteNoFileAndZeroTheirInputs() {
        for (banned in listOf("NSTemporaryDirectory", "writeToFile", "writeToURL", "createFileAtPath", "fopen", "openWrite",
            "writeDurably", "NSFileManager", "compileModelAtURL", "NSUserDefaults", "NSLog", "println")) {
            assertFalse(banned in clip, banned)
        }
        // The models come only from the downloads, compiled there (IosModelDownloader); the encoders download and
        // compile nothing themselves, and look a model up at each load, so one downloaded later is found.
        assertTrue("private fun modelUrl(name: String): NSURL? = com.cairnlabs.core.smart.IosCoreMl.url(name)" in clip)
        assertFalse("NSURL.URLWithString" in clip || "NSBundle" in clip)
        // A model that is not here or will not load is the model's fault, not the photo's (review 9.9, 2026-12-25).
        assertTrue("modelUrl(name) ?: throw com.cairnlabs.core.smart.ModelNotLoaded()" in block(clip, "private fun load(name: String)"))
        // The merges are only the bytes the downloader read and checked.
        assertTrue("IosClipModels.tokenizer(modelDownloader.plain(com.cairnlabs.core.smart.ModelList.IOS_CLIP_BPE))" in host)
        // Each run in its own autorelease pool; the token copy zeroed after use.
        val predict = block(clip, "private fun predict(")
        assertTrue("autoreleasepool" in predict)
        val text = block(clip, "override fun text(")
        assertTrue(Regex("finally \\{\\s*row\\.fill\\(0\\)").containsMatchIn(text))
        // The pixels and vectors are never written: the host's smart part writes only the crash counter (checked above).
        val smartReading = smart.substringBefore("private val smartRunGuard") + smart.substringAfter("override fun smartStoppedAfterCrashes")
        for (banned in listOf("writeDurably", "files.write", "openWrite")) assertFalse(banned in smartReading, banned)
    }

    @Test
    fun theTextHalfLoadsOnlyForSearchingAndCanBeClosedAlone() {
        val image = block(clip, "override fun image(")
        assertTrue("load(IMAGE_MODEL)" in image)
        assertFalse("textModel" in image)
        val closeText = block(clip, "fun closeText(")
        assertTrue("textModel = null" in closeText)
        assertFalse("imageModel" in closeText)
    }

    @Test
    fun readingStopsAfterTwoCrashesAsOnAndroid() {
        assertTrue("guard = smartRunGuard" in host, "the indexer counts unfinished runs")
        assertTrue("override fun smartStoppedAfterCrashes(): Boolean = smartRunGuard.tripped" in host)
        assertTrue("override fun restartSmartFeatures() = smartRunGuard.reset()" in host)
        assertFalse("guard = null" in host)
    }

    @Test
    fun copiedTextStaysOnThisPhoneAndExpires() {
        val copy = host.substringAfter("override fun copyText(").substringBefore("\n    }\n")
        assertTrue("UIPasteboardOptionLocalOnly to true" in copy, "never Universal Clipboard")
        assertTrue("UIPasteboardOptionExpirationDate" in copy)
        assertTrue("lock.manager.isUnlocked" in copy)
    }

    @Test
    fun pdfFlateUsesTheSystemZlibAndWipesWhatItLetsGo() {
        val inflate = code("smart/text/PdfInflate.ios.kt")
        assertTrue("platform.zlib.inflate" in inflate && "inflateEnd(zs.ptr)" in inflate)
        assertTrue(Regex("out\\.fill\\(0\\)").findAll(inflate).count() >= 3)
        assertFalse("= null\n" in inflate.substringAfter("internal actual fun pdfInflate").substringBefore("{"), "not the stub")
    }
}
