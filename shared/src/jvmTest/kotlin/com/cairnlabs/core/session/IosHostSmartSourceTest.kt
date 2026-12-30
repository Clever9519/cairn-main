package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone's host for Smart features, read as text (UIKit and Core ML cannot run on a PC): what a lock waits for, what a
 * decoy may see, and the parts it does as `AndroidAppHost`. The rules themselves are tested in `LettingGoTest`,
 * `IosOwnDownloadsTest`, `IosModelRoomTest` and the shared tests.
 */
class IosHostSmartSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val iosMain = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String =
        file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    private val host = code(iosMain.resolve("IosAppHost.kt"))
    private val smart = host.substringAfter("private var onScreen").substringBefore("private val noShare")

    private fun block(text: String, start: String): String {
        val at = text.indexOf(start)
        assertTrue(at >= 0, "missing: $start")
        val open = text.indexOf('{', at)
        var depth = 0
        for (i in open until text.length) when (text[i]) {
            '{' -> depth++
            '}' -> if (--depth == 0) return text.substring(at, i + 1)
        }
        error("unbalanced after $start")
    }

    @Test
    fun aLockWaitsForEveryQueueThatCanHoldSomethingDecrypted() {
        for (queue in listOf("onSmart", "onFaces", "onMeaning", "onScanWorker")) assertTrue("lock.waitAlsoFor { done -> $queue { main(done) } }" in smart, queue)
        // A new queue of the smart part must be thought of here.
        val queues = Regex("dispatch_queue_create\\(\\s*\"([^\"]+)\"").findAll(smart).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("smart-index", "smart-faces", "meaning-search", "model-download"), queues, "model-download holds nothing of the vault")
        assertTrue("lettingGo.wait(go = stillAway) { giveTimeBack() }" in code(root.resolve("shared/src/iosLogic/kotlin/com/cairnlabs/core/session/IosLockDriver.kt")))
    }

    @Test
    fun theLockLetsGoOfWhatWasFoundInsideIt() {
        val listener = block(smart, "lock.manager.addLockListener")
        val later = block(listener, "main {")
        for (needed in listOf("galleryView.smart.clear()", "gallery = null", "swiftGalleries.clear()", "smartAlbumAsked = null", "categoryRuns.vectorsWiped()",
            "ownDownloads.locked()", "wordsOf = null", "deletedSeen = emptySet()")) {
            assertTrue(needed in listener && needed !in later, needed)
        }
    }

    @Test
    fun aDecoySeesAndStopsOnlyItsOwnDownloads() {
        assertTrue("if (!installShownNow()) return ownDownloads.shown(" in block(smart, "override fun modelDownload("))
        assertTrue("if (ownDownloads.stop(feature, installShownNow())) modelDownloader.cancel(feature)" in block(smart, "override fun cancelModelDownload("))
        for (remove in listOf("override fun removeModels(", "override fun removeModel(")) {
            val b = block(smart, remove)
            val gate = b.indexOf("if (!ownDownloads.mayDelete(installShownNow()))")
            assertTrue(gate in 0 until b.indexOf("modelDownloader.remove"), remove)
        }
        assertEquals(1, Regex("modelDownloader\\.cancel\\(").findAll(smart).count())
        assertTrue("if (!installShownNow())" in block(smart, "override val modelBytesOnPhone"))
        assertTrue("ownDownloads.bytes(" in block(smart, "override val modelBytesOnPhone").substringBefore("modelDownloader.state(it).doneBytes"), "only what it downloaded itself")
        // The stop after two crashes: taken back as a feature is turned on, only where it is not told of.
        assertTrue("ownDownloads.takesBackTheStop(smartRunGuard.tripped, smartInstallShown(vault))" in block(smart, "private fun turnedOn("))
        for (set in listOf("setPhotoSearch", "setSpeech", "setFaces", "setColours")) assertTrue("if (ok && on) turnedOn(vault)" in block(smart, "override fun $set("), set)
    }

    @Test
    fun onlyAVaultThatIsSurelyTheMainOneIsToldOfThePhonesDownloads() {
        assertTrue(Regex("internal fun smartInstallShown\\(vault: UnlockedVaultV2\\): Boolean =[^\\n]*&&\\s*vault\\.isSurelyMain\\n").containsMatchIn(host))
        // Counted first of all after an unlock, before anything else waits on the vault's worker; then the pages read again.
        val ready = block(host, "override fun vaultReady(")
        val count = ready.indexOf("runCatching { vault.settleAreasHeld() }")
        assertTrue(count in 0 until ready.indexOf("lock.unlocked(vault)"))
        assertTrue("modelTick++" in ready.substring(count, ready.indexOf("lock.unlocked(vault)")))
        assertTrue("ownDownloads.opened(vault.area)" in ready)
    }

    /** A repaired decoy that claimed every area would hold as many as the main vault: the engine can, and no app asks it to. */
    @Test
    fun noAppLetsARepairedAreaClaimTheOthers() {
        val calls = listOf(root.resolve("shared/src"), root.resolve("androidApp/src")).flatMap { it.walkTopDown().filter { f -> f.extension == "kt" && "Test" !in f.path } }
            .filter { "claimAllAreas(" in code(it) }
        assertEquals(listOf("DecoysV2.kt"), calls.map { it.name })
    }

    @Test
    fun aDownloadIsTheAreasWhoseSwitchAskedForIt() {
        for (set in listOf("setPhotoSearch", "setSpeech", "setFaces")) {
            assertTrue("asking(vault) { onDone(ok) }" in block(smart, "override fun $set("), set)
        }
        val start = smart.substringAfter("override fun downloadModels(").substringBefore("override fun cancelModelDownload(")
        assertTrue("ownDownloads.asked(feature, (askingNow ?: lock.manager.vault)?.area, others = !began, after = modelDownloader.state(feature))" in start)
        assertEquals(1, Regex("ownDownloads\\.asked\\(").findAll(host).count())
    }

    @Test
    fun whatADecoyRemovedIsNotReadWithEither() {
        for (remove in listOf("override fun removeModels(", "override fun removeModel(")) {
            val gate = block(block(smart, remove), "if (!ownDownloads.mayDelete(installShownNow()))")
            assertTrue("ownDownloads.removed(" in gate || "ownDownloads::removed" in gate, remove)
        }
        val order = host.substringAfter("fun needs(feature").substringBefore("listOf(")
        assertTrue("!ownDownloads.isRemoved(feature)" in order)
        for (use in listOf("override fun searchByMeaning(", "override fun categorize(")) assertTrue("if (clipGone())" in block(smart, use), use)
        assertTrue("clipGone()" in block(smart, "private fun loadCategoryAlbums("))
    }

    @Test
    fun roomIsAskedForAsAppleSaysForWhatTheOwnerAskedFor() {
        val free = code(iosMain.resolve("smart/IosModelFiles.kt")).substringAfter("override fun freeBytes()").substringBefore("override fun exists(")
        assertTrue("NSURLVolumeAvailableCapacityForImportantUsageKey" in free)
        assertTrue(free.indexOf("forImportantUse()") in 0 until free.indexOf("fs.usableSpace()"), "the other value is the fallback")
    }

    @Test
    fun oneBigPhotoIsDecryptedAtATime() {
        val pixels = block(code(iosMain.resolve("media/IosVaultPictures.kt")), "fun pixels(file: com.cairnlabs.core.smart.SmartFile")
        val wait = pixels.indexOf("if (big) dispatch_semaphore_wait(oneBig, DISPATCH_TIME_FOREVER)")
        assertTrue(wait in 0 until pixels.indexOf("try {"))
        assertTrue(pixels.indexOf("try {") < pixels.indexOf("file.open()"))
        assertTrue("dispatch_semaphore_signal(oneBig)" in block(pixels, "finally {"))
    }

    @Test
    fun turningAFeatureOffLetsGoAtOnceOnTheMainThread() {
        for ((set, kind) in listOf("setPhotoSearch" to "KIND_IMAGE_VECTORS", "setSpeech" to "KIND_TRANSCRIPTS", "setFaces" to "KIND_FACES", "setColours" to "KIND_COLOURS")) {
            val onMain = block(block(smart, "override fun $set("), "main {")
            assertTrue("resultsGone(com.cairnlabs.core.format.v2.SmartShard.$kind)" in onMain, set)
        }
        assertTrue("resultsGone(kind)" in block(block(smart, "override fun deleteSmartResults("), "main {"))
        for (slow in listOf("override fun people(", "override fun facesIn(", "override fun faceCrop(", "internal fun swiftFaceCrop(")) {
            val b = block(smart, slow)
            assertTrue("onFaces {" in b && "onSmart {" !in b, slow)
        }
    }

    @Test
    fun anOpenGalleryFollowsWhatWasChangedOnTheSmartSearchPages() {
        for (change in listOf("override fun setSmartPlace(", "override fun setMemories(")) {
            assertTrue("tellGalleries { it.refresh() }" in block(block(smart, change), "main {"), change)
        }
        assertTrue("tellGalleries { it.refresh() }" in block(smart, "private fun resultsGone("), "deleteSmartResults and every switch turned off")
        val told = block(host, "private fun tellGalleries(")
        assertTrue("gallery?.let(what)" in told && "swiftGalleries" in told)
    }

    @Test
    fun onlyTheLatestSearchAnswers() {
        val b = block(smart, "override fun searchByMeaning(")
        assertTrue("ItemSearch.askMeaning()" in b && "ItemSearch.isWanted(asked)" in b && "ItemSearch.answerMeaning(asked, shown)) onDone(shown)" in b)
        assertFalse("ItemSearch.meaning = hits" in b)
    }

    @Test
    fun peopleAreEditedUnderTheVaultsLock() {
        assertTrue("vault.editSmartPeople(edit)" in block(smart, "private fun changePeople("))
        for (f in iosMain.walkTopDown().filter { it.extension == "kt" }) assertFalse("setSmartPeople(" in code(f), f.name)
    }

    @Test
    fun deletedItemsAreLeftOutAndRestoredOnesFoundAgain() {
        for (b in listOf("private fun shownPeople(", "private fun loadPeopleWords(", "private fun workOutCategories(", "override fun searchByMeaning(", "override fun categorize(")) {
            assertTrue("vault.shownItems(nowMillis())" in block(smart, b) && "it in here" in block(smart, b), b)
        }
        assertTrue("soon = { start -> main { start(); lookForRestored(vault) } }" in block(smart, "override fun startSmartIndex("))
    }

    @Test
    fun coreMlsNumbersAreReadInOnePlaceAndZeroedOnEveryWayOut() {
        val files = iosMain.resolve("smart").walkTopDown().filter { it.extension == "kt" }.toList()
        assertEquals(listOf("IosCoreMl.kt"), files.filter { "multiArrayValue" in code(it) || "objectAtIndexedSubscript" in code(it) }.map { it.name })
        val read = block(code(iosMain.resolve("smart/IosCoreMl.kt")), "fun read(")
        val end = block(read, "finally {")
        assertEquals(2, Regex("memset\\(base, 0").findAll(end).count())
        assertTrue("array.setObject(zero, atIndexedSubscript = i)" in end)
        val before = read.substringBefore("try {")
        assertEquals(1, Regex("return").findAll(before).count(), "only when there is no output at all")
        assertTrue("IosCoreMl.read(result, OUTPUT" in code(iosMain.resolve("smart/photo/IosClipModels.kt")))
    }

    @Test
    fun theModelFolderIsLookedAfterAtEveryLaunchWithoutAConnection() {
        val startup = code(iosMain.resolve("session/IosStartup.kt"))
        assertTrue("onWorker { made.checkModelFiles() }" in block(startup, "fun contentController("))
        assertTrue("IosModelDisk().keepOutOfBackup()" in block(startup, "fun launch("))
        val check = block(smart, "internal fun checkModelFiles(")
        for (never in listOf("start(", "downloadModels", "IosModelHttp")) assertFalse(never in check, never)
        assertFalse("NSURLSession" in block(code(iosMain.resolve("smart/IosModelHttp.kt")), "internal class IosModelHttp").substringBefore("override fun open("))
    }

    @Test
    fun typingCountsAsUseAndIsNeverRead() {
        val startup = code(iosMain.resolve("session/IosStartup.kt"))
        val typing = block(startup, "private fun watchTyping(")
        assertTrue("UITextFieldTextDidChangeNotification" in typing && "UITextViewTextDidChangeNotification" in typing && "driver.used(OwnerUse.ACTIVE)" in typing)
        assertFalse(".text" in typing || "userInfo" in typing || "`object`" in typing)
        assertTrue("override fun ownerUsed(use: com.cairnlabs.core.session.OwnerUse) = lock.used(use)" in host)
    }

    /** What Android's host does for Smart features, the iPhone's does: a member added there is missed here, unless it is one of these. */
    @Test
    fun everySmartMemberOfAndroidsHostIsHere() {
        fun members(text: String) = Regex("override (?:fun|val) (\\w+)").findAll(text).map { it.groupValues[1] }.toSet()
        val android = code(root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt"))
        val part = members(android.substring(android.indexOf("override fun setMemories("), android.indexOf("override fun setBackupReminderDays(")))
        val textIsNotReadHere = setOf("textReadingAvailable", "textReadingProgress", "setTextReading")
        // `onReceive` is a broadcast receiver of its own inside that part.
        assertEquals(textIsNotReadHere, part - members(host) - "onReceive")
    }
}
