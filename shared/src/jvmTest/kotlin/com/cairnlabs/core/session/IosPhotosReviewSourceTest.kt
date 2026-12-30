package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The review's findings that lie in Swift or the iOS Kotlin, read as text; the rest are `IosPhotosReviewTest`. */
class IosPhotosReviewSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private fun swift(name: String) = code("iosApp/Cairn/$name")
    private fun ios(name: String) = code("shared/src/iosMain/kotlin/com/cairnlabs/core/$name")

    private fun String.body(start: String) = substringAfter(start).substringBefore("\n    }\n")

    @Test
    fun theGridIsNeverBuiltAnewForTheCorrections() {
        val screen = swift("Photos/PhotosScreen.swift")
        val overlay = screen.substringAfter("private struct CorrectionOverlay").substringBefore("\n}\n")
        assertTrue("content.overlay" in overlay)
        assertFalse("content.modifier" in overlay || "else" in overlay, "one shape, with and without the session")
    }

    @Test
    fun aDragAsksOnlyTheSlotsOnScreenAndInTheGrid() {
        val screen = swift("Photos/PhotosScreen.swift")
        assertTrue("frames.shown.insert(tile.slot)" in screen && "frames.shown.remove(tile.slot)" in screen)
        assertTrue("GridHit.shared.liveSlot(hits: frames.keys(at: point), live: live)" in screen)
        assertFalse("frames.key(at:" in screen)
        assertTrue("shown.contains(\$0.key) && \$0.value.contains(point)" in swift("Photos/ShareFlow.swift"))
    }

    @Test
    fun theMemoryMarksHearTheirProgress() {
        val player = swift("Photos/MemoriesViews.swift")
        val marks = player.substringAfter("GeometryReader { mark in").substringBefore(".frame(height: 3)")
        assertTrue(marks.trimStart().startsWith("Watched(box.watch)"))
    }

    @Test
    fun aTouchTheSystemTakesAwayDoesNotHoldTheMemory() {
        val player = swift("Photos/MemoriesViews.swift")
        assertTrue("@GestureState private var holding = false" in player)
        assertTrue(".updating(\$holding)" in player && "!holding && video == nil" in player)
        assertFalse("pressedAt == nil" in player)
    }

    @Test
    fun aMemorysVideoOpensTheViewerWithItsActionsAndNoCorrections() {
        assertTrue("over: .grid(tab, inAlbum: false), fromMemory: true" in swift("Photos/MemoriesViews.swift"))
        assertTrue("if who == nil, !fromMemory, case" in swift("Photos/ViewerScreen.swift"))
        assertTrue("model.openMemory?.highlights?.firstOrNull" in ios("session/IosGallery.kt"))
    }

    @Test
    fun theMemoriesRowIsOnTheSmartSearchPage() {
        val page = swift("Smart/SmartPages.swift")
        assertTrue("MemoriesSwitchSection(gallery: gallery)" in page)
        val row = page.substringAfter("private struct MemoriesSwitchSection")
        assertTrue("memories.setOn(on:" in row && "memories.problem" in row)
    }

    @Test
    fun everyScreenOverAnotherHasItsOwnHoldAndALockDropsThem() {
        val host = ios("IosAppHost.kt")
        assertTrue("IosVideo(vault, item, ::holdIdle, screenHolder())" in host)
        assertTrue("val screen = screenHolder()" in host.body("internal fun holdAwake(): () -> Unit {"))
        assertTrue("screenHolds.releaseAll()" in host)
        assertTrue("|| screenHolds.any" in host)
        assertTrue("host.screenHolder()" in ios("session/IosMemories.kt"))
    }

    @Test
    fun voiceOverHasOneElementForTheHighlight() {
        val player = swift("Photos/MemoriesViews.swift")
        assertTrue(".accessibilityLabel(player.spoken)" in player)
        assertFalse(".accessibilityLabel(\"Photo\")" in player)
    }

    @Test
    fun thePageGoesBeforeTheAlbumOpens() {
        val take = swift("Photos/PhotosScreen.swift").body("private func takeSmartAlbum() {")
        assertTrue(take.indexOf("smartPage = nil") in 0 until take.indexOf("tab.takeSmartAlbum()"))
        assertTrue("Task { @MainActor in" in take)
    }

    @Test
    fun theKeptLineHasOneListenerThatGoesWithThePage() {
        val who = ios("session/IosWho.kt")
        assertFalse("uploads?.let" in who)
        assertTrue(Regex("host\\.addLockListener \\{\\s+uploads\\?\\.locked\\(\\)\\s+listener\\(\\)").containsMatchIn(who))
        val host = ios("IosAppHost.kt")
        val made = host.substringAfter("internal fun pendingUploads(").substringBefore("internal fun dayOf(")
        assertFalse("folderPlatform" in made)
        assertTrue("uploads = host.pendingUploads(vault)" in ios("session/IosGallery.kt"))
    }
}
