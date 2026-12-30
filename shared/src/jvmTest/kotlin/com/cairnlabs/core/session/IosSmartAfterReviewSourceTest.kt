package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone's Smart features after Android's review fixes were merged (2026-12-25), read as text (Swift and Kotlin/Native
 * cannot be compiled on a PC):
 * - a decoy is never told what other areas left on this phone: no "stopped after crashes" notice, no Remove Downloaded
 *   Models row or size, and every download question asked as if the models were missing; nothing is deleted for it;
 * - a photo or a recording is read at the length of the file this phone opened (its smaller Drive copy, too);
 * - Read Now holds the screen and auto-lock only while something is really read or downloaded (the shared `ReadNow`);
 * - nothing reads after the lock: the lock stops the loop, and leaving the app stops it taking items.
 */
class IosSmartAfterReviewSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val iosMain = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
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
        error("unclosed: $start")
    }

    private val host by lazy { code(iosMain.resolve("IosAppHost.kt")) }
    private val smart by lazy { code(iosMain.resolve("session/IosSmart.kt")) }
    private val pages by lazy { code(root.resolve("iosApp/Cairn/Smart/SmartPages.swift")) }

    @Test
    fun aDecoyIsNotToldWhatOtherAreasLeftOnThisPhone() {
        // A decoy as the backups know it: by how it was opened, or by the areas it accounts for.
        assertTrue("internal fun smartInstallShown(vault: UnlockedVaultV2): Boolean = !(vault.isDecoyForBackup || vault.holdsADecoysAreas)" in host)
        assertTrue(Regex("internal fun modelReadyFor\\(vault: UnlockedVaultV2, feature: [\\w.]+\\): Boolean =\\s*smartInstallShown\\(vault\\) && modelDownload\\(feature\\)\\.ready").containsMatchIn(host))
        // The crash notice: the install's marker, never said in a decoy.
        assertTrue("private fun stoppedHere() = host.smartInstallShown(vault) && host.smartStoppedAfterCrashes()" in smart)
        assertEquals(1, Regex("host\\.smartStoppedAfterCrashes\\(\\)").findAll(smart).count(), "only through stoppedHere")
        assertTrue("stopped = stoppedHere()" in block(smart, "fun refresh()"))
        // Remove Downloaded Models and the size on the phone: not offered, not asked, not done in a decoy.
        assertTrue("host.smartInstallShown(vault) && host.modelBytesOnPhone > 0L" in smart)
        assertTrue("if (live && host.smartInstallShown(vault)) removeAsking = true" in block(smart, "fun askRemove()"))
        assertTrue("!host.smartInstallShown(vault)) return" in block(smart, "fun answerRemove("))
        // Swift shows the notice, the row and the size only from those.
        assertTrue("if smart.stopped {" in pages && "if smart.removeOffered {" in pages)
        assertEquals(1, Regex("smart\\.removeDetail").findAll(pages).count())
        assertTrue(pages.indexOf("if smart.removeOffered {") < pages.indexOf("smart.removeDetail"))
        // Every download question asks as if the models were missing in a decoy; no page asks the downloader itself.
        assertEquals(4, Regex("host\\.modelReadyFor\\(vault, ").findAll(smart).count(), "the switch, Turn On, Categories and People")
        assertFalse(Regex("host\\.modelDownload\\([^)]*\\)\\.ready").containsMatchIn(smart), "a page asks modelReadyFor, never the downloader")
        // Nothing is deleted or downloaded for a decoy: its Download only turns the feature on, and a start with the files
        // here fetches nothing (IosModelDownloader.start).
        assertFalse("removeModels" in block(host, "internal fun modelReadyFor("))
    }

    @Test
    fun aFileIsReadAtTheLengthOfWhatWasOpened() {
        val pictures = code(iosMain.resolve("media/IosVaultPictures.kt"))
        val opened = block(pictures, "internal fun decryptOpened(")
        assertTrue("val size = opened.reader.trueLength" in opened && "ByteArray(size.toInt())" in opened)
        assertFalse("plaintextSize" in opened)
        val whole = pictures.substringAfter("internal fun decryptWhole(").substringBefore("internal fun decryptOpened(")
        assertTrue("decryptOpened(opened," in whole)
        // Sized by the opened file (a smaller Drive copy is shorter), bounded by the original's size that callers check.
        assertTrue("decryptOpened(opened, item.plaintextSize)" in whole, "bounded, never Int.MAX_VALUE")
        assertFalse("Int.MAX_VALUE" in whole)
        val pixels = block(pictures, "internal object IosSmartPixels")
        assertTrue("fun pixels(file: com.cairnlabs.core.smart.SmartFile, side: Int)" in pixels)
        assertTrue("file.mediaType != ItemV2.MEDIA_PHOTO || file.size <= 0 || file.size > MAX_PHOTO_BYTES" in pixels)
        assertFalse("item." in pixels || "plaintextSize" in pixels)
        val pcm = code(iosMain.resolve("smart/speech/IosAudioPcm.kt"))
        val open = block(pcm, "fun open(file: SmartFile)")
        assertTrue("DecryptingReader(file.open())" in open && "file.mimeType" in open)
        // A model that will not load is not a photo that could not be read (review 9.9).
        val load = code(iosMain.resolve("smart/IosCoreMl.kt")).substringAfter("fun load(url: NSURL)").substringBefore("\n\n")
        assertTrue("} ?: throw ModelNotLoaded()" in load)
    }

    @Test
    fun readNowHoldsOnlyWhileSomethingIsReallyReadOrDownloaded() {
        val holds = block(smart, "private fun readNowHolds()")
        assertTrue("ReadNow.holds(com.cairnlabs.core.smartFeatures(host), host.smartReading, host.smartPause)" in holds)
        assertTrue("readNowShown && live &&" in holds)
        assertFalse("readNowDone" in holds, "\"not all read\" is not reading")
        assertTrue("host.setReadNow(readNowHolds())" in block(smart, "private fun applyReadNow()"))
        assertTrue("SwiftWatch(read = { readNowHolds() }, changed = { applyReadNow() })" in block(smart, "fun setReadNowShown("))
        assertTrue("ReadNow.allRead(" in smart.substringAfter("val readNowDone").substringBefore("\n\n"))
        // The host says what the loop says, on the main thread.
        assertTrue("override val smartReading: Boolean get() = smartReadingState" in host)
        val show = block(host, "private fun showSmartReading()")
        assertTrue("smartReadingState = smartIndex?.second?.busy == true" in show && "NSThread.isMainThread" in show)
        assertTrue("onBusy = ::showSmartReading," in block(host, "override fun startSmartIndex("))
        // A finished download is shown in the same turn as the reading it leads to is asked for.
        val changed = block(host, "private fun modelChanged(")
        assertTrue("modelsShown[feature] = modelDownloader.state(feature)" in changed)
        assertTrue(changed.indexOf("modelCameBack(feature.kind)") in 0 until changed.indexOf("startSmartIndex(vault)"))
        assertTrue("return modelsShown[feature] ?: modelDownloader.state(feature)" in block(host, "override fun modelDownload("))
    }

    @Test
    fun nothingReadsAfterTheLock() {
        val lock = block(host.substringAfter("lock.manager.addBackgroundListener { onScreen = false }"), "lock.manager.addLockListener {")
        assertTrue("smartIndex?.second?.stop()" in lock && "smartIndex = null" in lock)
        assertTrue("lock.manager.addBackgroundListener { onScreen = false }" in host)
        assertTrue("private fun smartMayRun(): Boolean = onScreen && pauseLast == null" in host)
        // No background task or background processing of any kind starts reading.
        for (banned in listOf("BGTaskScheduler", "BGProcessingTask", "beginBackgroundTask")) {
            assertFalse(banned in block(host, "override fun startSmartIndex("), banned)
            assertFalse(banned in block(host, "private val smartModels"), banned)
        }
    }
}
