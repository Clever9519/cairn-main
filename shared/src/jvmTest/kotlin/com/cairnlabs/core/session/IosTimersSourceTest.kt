package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Final review, finding 1: how the iPhone uses [OpenTimers], read as text (Kotlin/Native is not run on a PC). */
class IosTimersSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(path: String): String {
        val noBlock = ios.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val host by lazy { code("IosAppHost.kt") }

    private fun bridge(file: String, name: String) = code("session/$file").substringAfter("class $name internal constructor").substringBefore("\n}\n")

    @Test
    fun theHostGivesTheSameTimersToTheLoopAndToTheSwiftScreens() {
        assertTrue("override fun newTimerActions(vault: UnlockedVaultV2) = openTimers.of(vault)" in host)
        assertTrue("internal fun newSwiftTimers(vault: UnlockedVaultV2) = openTimers.of(vault)" in host)
        assertTrue("override fun sweepTimers(" in host && "openTimers.sweep(vault, timers, minute, onDone)" in host)
        assertFalse(Regex("(?<!\\w)TimerActions\\(").containsMatchIn(host), "none is made beside them")
        val lock = host.substringAfter("lock.manager.addLockListener {").substringBefore("main {")
        assertTrue("openTimers.forget()" in lock, "inside the lock, before anything else can open")
        assertTrue("alsoHeld = { cameraNow != null || cameraPhotoNow != null }" in host)
    }

    @Test
    fun everyScreenOverAnOpenItemHoldsTheSweepUntilItCloses() {
        val gallery = bridge("IosGallery.kt", "IosPhotosTab")
        val memories = bridge("IosMemories.kt", "IosMemories")
        val viewers = Regex("IosViewer\\((.*)\\) \\{ host\\.newSwiftVideo\\(vault, it\\) \\}")
        assertEquals(2, viewers.findAll(gallery).onEach { assertTrue(it.groupValues[1].endsWith("letGo = host.holdTimers(vault)"), it.value) }.count())
        assertEquals(2, viewers.findAll(memories).onEach { assertTrue(it.groupValues[1].endsWith("letGo = host.holdTimers(vault)"), it.value) }.count())
        assertTrue("letGo()" in bridge("IosViewer.kt", "IosViewer").substringAfter("fun close() {"))
        assertTrue("letGo()" in bridge("IosSound.kt", "IosSound").substringAfter("fun close() {"))
        assertTrue("::holdIdle, holdTimers(vault))" in host.substringAfter("internal fun newSwiftSound("))
        for ((file, name) in listOf("IosNotesTab.kt" to "IosNoteEditor", "IosSmart.kt" to "IosShownText", "IosTranscriptPage.kt" to "IosTranscriptPage")) {
            val body = bridge(file, name)
            assertTrue("private val letGo = host.holdTimers(vault)" in body, name)
            assertTrue("letGo()" in body.substringAfter("fun close() {"), name)
        }
    }

    /** One that is made and never shown would hold the sweep until the next lock. */
    @Test
    fun aViewerIsMadeOnlyWhenNoneIsUpAndTheLastOneIsLetGoOf() {
        val gallery = bridge("IosGallery.kt", "IosPhotosTab")
        for (name in listOf("fun openViewerOver(", "fun openViewer(")) {
            assertTrue("return viewers.give(IosViewer(" in gallery.substringAfter(name).substringBefore("\n    }"), name)
        }
        assertTrue("private val viewers = LastGiven(IosViewer::close)" in gallery)
        assertTrue("viewers.close()" in gallery.substringAfter("private fun forget() {").substringBefore("\n    }"), "at a lock, and as the tab closes")
        val player = bridge("IosMemories.kt", "IosMemoryPlayer")
        assertTrue("videos.give(newViewer(index))" in player && "videos.close()" in player.substringAfter("fun close() {"))
        assertTrue("if (closed) return" in bridge("IosViewer.kt", "IosViewer").substringAfter("fun close() {").substringBefore("letGo()"), "twice is harmless")
        val app = root.resolve("iosApp/Cairn")
        assertTrue("guard viewing == nil, let viewer = tab.openViewer(" in app.resolve("Photos/PhotosScreen.swift").readText())
        assertTrue("guard viewing == nil, let viewer = photos?.session.openViewerOver(" in app.resolve("Search/SearchPage.swift").readText())
        assertTrue("guard video == nil, let key = player.currentKey, let viewer = player.openVideo()" in app.resolve("Photos/MemoriesViews.swift").readText())
    }

    @Test
    fun aShareAndTheFileReaderHoldItToo() {
        val gallery = bridge("IosGallery.kt", "IosPhotosTab")
        val actions = bridge("IosItemActions.kt", "IosItemActions")
        val files = bridge("IosFilesTab.kt", "IosFilesTab")
        assertTrue("TimerHand(host.newSwiftTimers(vault), held = { share.running })" in gallery)
        assertTrue("TimerHand(host.newSwiftTimers(vault), held = { share.running || inUse() })" in actions)
        for (part in listOf("tab.reader != null", "tab.opening != null", "tools.combine != null", "tools.split != null", "elsewhere.running")) {
            assertTrue(part in files.substringAfter("inUse = {").substringBefore("},"), part)
        }
        for (body in listOf(gallery, actions)) assertTrue("timers.close()" in body.substringAfter("fun close() {"))
    }
}
