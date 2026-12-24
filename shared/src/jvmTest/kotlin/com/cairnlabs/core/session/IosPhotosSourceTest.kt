package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.10: the iPhone's SwiftUI Photos tab (`iosApp/Cairn/Photos`), read as text (Swift cannot be compiled on a PC).
 * - Nothing is logged, copied or kept outside memory.
 * - Every text field (search, album names, note, name) asks for no autocorrection and no Writing Tools (iPhone rule 2).
 * - Lock is its own toolbar item, never in the "…" menu (plan §4.3).
 * - Each view that reads Kotlin reads its watch (P33.9 decision 7); each screen closes what it opens.
 * - Compose draws nothing for the Photos tab on iPhone, so its models are never made twice.
 */
class IosPhotosSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val photos = root.resolve("iosApp/Cairn/Photos")

    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val swift: Map<String, String> by lazy {
        photos.listFiles { f -> f.name.endsWith(".swift") }!!.sortedBy { it.name }.associate { it.name to code(it) }
    }

    @Test
    fun everyScreenIsThere() {
        for (name in listOf(
            "PhotosHome.swift", "PhotosScreen.swift", "AlbumViews.swift", "ViewerScreen.swift", "DeletedScreen.swift",
            // P33.10b
            "VideoPage.swift", "EditScreen.swift", "SlideshowScreen.swift", "ShareFlow.swift",
        )) {
            assertTrue(name in swift, name)
        }
    }

    @Test
    fun nothingIsLoggedCopiedOrStored() {
        for ((name, text) in swift) {
            for (banned in listOf("print(", "NSLog", "os_log", "Logger(", "UIPasteboard", ".textSelection(.enabled)", "SecureField", "UserDefaults", "@AppStorage", "@SceneStorage", "FileManager", "PHPhotoLibrary")) {
                assertFalse(banned in text, "$name: $banned")
            }
        }
    }

    @Test
    fun everyTextFieldIsPrivate() {
        for ((name, text) in swift) {
            if ("TextField(" in text || ".searchable(" in text) {
                assertTrue(".autocorrectionDisabled()" in text, "$name: no autocorrection")
                assertTrue(".writingToolsBehavior(.disabled)" in text, "$name: no Writing Tools")
            }
        }
    }

    @Test
    fun lockIsNeverInTheMoreMenu() {
        val screen = swift.getValue("PhotosScreen.swift")
        val more = screen.substringAfter("private var moreMenu: some View {").substringBefore("private func emptyView")
        assertFalse("W.LOCK" in more, "Lock stays out of the overflow")
        assertTrue("Label(W.LOCK, systemImage: \"lock.fill\")" in screen)
        assertTrue("gallery.lockNow()" in screen)
    }

    @Test
    fun everyViewThatReadsKotlinReadsItsWatch() {
        for ((name, text) in swift) {
            // Each struct that is given a watch reads it at the top of its body.
            for (block in text.split(Regex("(?=\\n(private )?struct \\w+: (View|ViewModifier) \\{)")).drop(1)) {
                val view = Regex("struct (\\w+)").find(block)!!.groupValues[1]
                if ("let watch: KotlinWatch" !in block) continue
                val opener = if ("func body(content: Content) -> some View {" in block) "func body(content: Content) -> some View {" else "var body: some View {"
                val body = block.substringAfter(opener).trimStart()
                assertTrue(body.startsWith("let _ = watch.tick"), "$name: $view")
            }
        }
    }

    @Test
    fun eachScreenClosesWhatItOpens() {
        for ((name, text) in swift) {
            for (box in Regex("final class (\\w+Box)").findAll(text).map { it.groupValues[1] }) {
                val block = text.substringAfter("final class $box").substringBefore("\n}")
                val watched = "KotlinWatch" in block
                if (watched) assertTrue("watch.close()" in block, "$name: $box closes its watch")
                val closes = Regex("\\.close\\(\\)").findAll(block).count()
                assertTrue(closes >= (if (watched) 2 else 1), "$name: $box closes its model")
            }
        }
        assertTrue("box?.close()" in swift.getValue("PhotosHome.swift"))
        assertTrue(".onDisappear { box.close() }" in swift.getValue("ViewerScreen.swift"))
        assertTrue("box?.close()" in swift.getValue("DeletedScreen.swift"))
        assertTrue("loader.stop()" in swift.getValue("PhotosHome.swift"), "a thumbnail is let go with its tile")
    }

    @Test
    fun composeDrawsNothingForPhotosOnIphone() {
        val host = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt").readText()
        assertTrue("tabsElsewhere = SWIFTUI_TABS" in host)
        val app = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText().replace("\r\n", "\n")
        assertTrue(") { if (tab in tabsElsewhere) {\n" in app, "before any tab is drawn, Vault too")
    }

    @Test
    fun theLayerFollowsTheSharedNavigation() {
        val rootView = code(root.resolve("iosApp/Cairn/Screens/AppRoot.swift"))
        assertTrue("app.gallery.photosShown" in rootView)
        val bridge = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosGallery.kt").readText()
        assertTrue("nav.screen == AppScreen.HOME && nav.home.page == Page.HOME\n" in bridge.replace("\r\n", "\n"), "all five tabs")
    }

    @Test
    fun theViewerPagesWithOneDragAndRecentlyDeletedOpensPhotos() {
        // iPhone 12, build 12: a swipe worked one try in four or five, and Recently Deleted's tiles could not be opened.
        val viewer = swift.getValue("ViewerScreen.swift")
        assertFalse("tabViewStyle(.page" in viewer, "no system pager fighting the page's gestures")
        assertTrue("including: zoomed ? .subviews : .all" in viewer)
        assertFalse("preferredColorScheme" in viewer, "a preferred scheme repaints the whole window under the zoom")
        val deleted = swift.getValue("DeletedScreen.swift")
        assertFalse(".disabled(!selecting)" in deleted)
        assertTrue("deleted.openViewer(key: tile.key)" in deleted)
        assertFalse("placement: .bottomBar" in deleted, "Restore and Delete sat behind the tab bar")
    }
}
