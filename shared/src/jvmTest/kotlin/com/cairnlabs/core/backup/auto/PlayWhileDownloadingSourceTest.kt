package com.cairnlabs.core.backup.auto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/HANDOFF_STEP_6.md: what needs a phone to run, and who may do what, read as text. */
class PlayWhileDownloadingSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private val main: Map<String, String> = listOf("shared/src", "androidApp/src").flatMap { root.resolve(it).listFiles().orEmpty().toList() }
        .filter { it.isDirectory && !it.name.contains("test", ignoreCase = true) }
        .flatMap { it.walkTopDown().filter { f -> f.extension == "kt" }.toList() }
        .associate { f ->
            f.relativeTo(root).invariantSeparatorsPath to
                f.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.replace(Regex("(?<!:)//.*$"), "") }
        }

    private fun users(pattern: String) = main.filterValues { Regex(pattern).containsMatchIn(it) }.keys.map { it.substringAfterLast('/') }.toSet()

    @Test
    fun onlyThePlayerReadsWhatStillArrivesAndNobodyAsksForItYet() {
        assertTrue(main.size > 300, "the app's own code was read: ${main.size}")
        assertEquals(setOf("ArrivingCopyV2.kt", "ExoVideoEngine.kt"), users("""\bopenWhileArriving\("""))
        assertEquals(setOf("CloudOpen.kt"), users("""\bopenToPlay\("""), "the screens' to call, once they exist")
        assertEquals(setOf("ArrivingCopyV2.kt", "CloudOpen.kt"), users("""\bfetchToPlay\("""))
        assertEquals(setOf("ArrivingCopyV2.kt", "UnlockedVaultV2.kt", "BackupOnlyV2.kt"), users("""\bopenArriving\("""), "and the check of a file that is whole, which a lock ends too")
    }

    /** A read that waits for the internet must not hold up the main thread, which closes the player at a lock and at a swipe. */
    @Test
    fun thePlayerIsLetGoBeforeItsReaderCloses() {
        val video = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/viewer/ExoVideoEngine.kt")
        val shared = video.substringAfter("internal class SharedReader(").substringBefore("internal class VaultDataSource(")
        val close = shared.substringAfter("fun close() {")
        assertTrue(close.indexOf("arriving?.close()") in 0 until close.indexOf("reader?.close()"))
        // An ordinary video: opened by the line it always was, after the question.
        val get = shared.substringAfter("fun get(): DecryptingReader {").substringBefore("fun close()")
        assertTrue(get.indexOf("vault.openWhileArriving(id)?.let") in 0 until get.indexOf("return reader ?: DecryptingReader(vault.openItem(id)).also { reader = it }"))
        assertTrue("if (arriving) ARRIVING_BUFFER_MS else START_BUFFER_MS)" in video)
        assertTrue("if (arriving) setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)" in video, "Media3's own end of a wait is not for an ordinary video to lose")
        // What was arriving ended, and the item is here another way: read there.
        assertTrue(get.indexOf("if (arriving?.isClosed == true)") in 0 until get.indexOf("vault.openWhileArriving(id)?.let"))
    }

    /** Owner, 2026-12-27: the idle lock waits while a video loads (VideoLoadingLockTest has the rule itself). */
    @Test
    fun onlyAVideoThatStillArrivesTellsThatItWaits() {
        val video = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/viewer/ExoVideoEngine.kt")
        assertTrue("shouldWait(): Boolean = arriving && !released && player.playbackState == Player.STATE_BUFFERING && player.playWhenReady" in video)
        assertEquals(1, Regex("""events\.onWaiting\(""").findAll(video).count())
        // Told before "not playing", and its end after "playing": the hold is not let go of in between.
        for (first in listOf("onPlaybackStateChanged(playbackState: Int) {", "onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {")) {
            assertTrue(video.substringAfter("override fun $first").trimStart().startsWith("if (shouldWait()) tellWaits(true)"), first)
        }
        assertTrue("override fun onEvents(player: Player, events: Player.Events) = tellWaits(shouldWait())" in video)
        assertEquals(listOf("true", "shouldWait()"), Regex("""[ )]tellWaits\((\w+(?:\(\))?)\)""").findAll(video).map { it.groupValues[1] }.distinct().toList())
        assertTrue("loading = com.cairnlabs.core.viewer.LoadWatch(loaded = { vault.bytesArrived(item.id) }" in main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt"))
    }

    /** The cache ([OpenedFilesTest] has the rules): who may touch it, and that the app wires every moment that empties it. */
    @Test
    fun theCacheIsReachedOnlyByTheOwnersCloudOpenAndByWhatEmptiesIt() {
        assertEquals(setOf("VaultStoreV2.kt", "App.kt", "AndroidAppHost.kt", "BackupWorker.kt", "ArrivingFiles.kt", "OpenedFiles.kt"), users("""\bOpenedFiles\("""))
        assertEquals(setOf("AreaKeys.kt", "DecoysV2.kt", "OpenedFiles.kt"), users("""\bpaths\.opened\b|\bval opened = "|[+] opened\b"""))
        assertTrue("AutoBackupStateStore.placeGone = { runCatching { com.cairnlabs.core.backup.set.OpenedFiles(files).setAside() }.getOrDefault {} }" in main.getValue("androidApp/src/main/kotlin/app/fl/App.kt"))
        val host = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertEquals(listOf("private val openedFiles = com.cairnlabs.core.backup.set.OpenedFiles(files)"), Regex(""".*\bOpenedFiles\(.*""").findAll(host).map { it.value.trim() }.toList())
        val job = main.getValue("shared/src/androidMain/kotlin/com/cairnlabs/core/backup/auto/BackupWorker.kt")
        assertTrue(job.indexOf(".trimOffScreen()") in job.indexOf("override fun doWork()") until job.indexOf("if (mustWait())"), "also when the job itself has to wait")
        assertEquals(setOf("BackupWorker.kt", "OpenedFiles.kt"), users("""\btrimOffScreen\("""), "the only one that frees space without the owner's vault")
        // The vault hears of it at every opening, before what an opening deletes.
        val opening = host.substringAfter("private fun openFromLists(").substringBefore("deviceSync.openFromLists(")
        assertTrue("CloudOpen.useCache(vault, deviceSync, " in opening)
        assertEquals(1, Regex("""addBackgroundListener \{\s*onScreen = false\s*com\.cairnlabs\.core\.backup\.set\.OpenedFiles\.appIsOnScreen = false""").findAll(host).count())
        assertEquals(1, host.split("OpenedFiles.appIsOnScreen = true").size - 1, "when the first page starts, and not when a job starts the process")
        // What the owner asked to have on this phone is no room for anything.
        assertTrue("OpenedFiles.askedFor = { BackupSetStore(noBackupFs).readWanted()?.names.orEmpty().toHashSet() }" in root.resolve("androidApp/src/main/kotlin/app/fl/App.kt").readText())
        // Any open vault keeps a job from freeing space, a decoy too, also under a picker with the app off the screen.
        assertTrue("OpenedFiles.vaultIsOpen = { lock.manager.isUnlocked }" in host.substringAfter("init {").substringBefore("lock.manager.addBackgroundListener"))
        // No screen asks yet.
        assertEquals(setOf("CloudOpen.kt"), users("""\b(cacheUsed|clearCache)\("""))
    }

    /** Rule 6, rule 2: the file gets what came, and nothing that was opened; nothing is told of it anywhere. */
    @Test
    fun whatIsOpenedIsNeverWritten() {
        val copy = main.getValue("shared/src/commonMain/kotlin/com/cairnlabs/core/engine/v2/ArrivingCopyV2.kt")
        assertEquals(setOf("sink.writeAt(0, head)", "sink.writeAt(from(i), sealed)"), Regex("""sink\.write\w*\(.*""").findAll(copy).map { it.value.trim() }.toSet())
        for (never in listOf("println", "Log.", "readChunk", "readAll", "writeDurably", "openAppend")) assertFalse(never in copy, never)
    }
}
