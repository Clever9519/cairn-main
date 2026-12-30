package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Screens 1, 3, 4, 7 and 9 of docs/ios/SCREENS_TO_REVIEW.md: what must hold whatever they look like. */
class IosShellSourceTest {
    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun swift(path: String) = root.resolve("iosApp/Cairn/$path").readText().replace("\r\n", "\n")

    @Test
    fun everyTabHasTheMenuAndTheLock() {
        for (tab in listOf("Photos/PhotosScreen.swift", "Audio/AudioScreen.swift", "Files/FilesScreen.swift", "Notes/NotesScreen.swift")) {
            val text = swift(tab)
            assertEquals(1, text.split("MenuButton(gallery: gallery)").size - 1, tab)
            assertTrue("gallery.lockNow()" in text || "LockButton(gallery: gallery)" in text, tab)
            assertTrue(".modifier(FloatsOverScroll())" in text, tab)
        }
    }

    /** The sheet is the shared navigation's Vault tab and nothing else, so a lock, which leaves it, takes the sheet too. */
    @Test
    fun theSheetFollowsTheSharedNavigation() {
        val home = swift("Photos/PhotosHome.swift")
        assertTrue("private var vaultUp: Bool { gallery.tabIndex == 4 }" in home)
        assertTrue(".sheet(isPresented: Binding(get: { vaultUp }" in home)
        assertTrue(".interactiveDismissDisabled(!path.isEmpty)" in swift("Vault/VaultScreen.swift"), "no swipe closes a page with a PIN half typed")
    }

    /** What must be said once is said over the sheet as well as over the tabs. */
    @Test
    fun theNotesAreSaidOnTopOfTheSheetToo() {
        val home = swift("Photos/PhotosHome.swift")
        assertTrue("HomeAlerts(gallery: gallery, watch: watch, active: vaultUp)" in home.substringAfter(".sheet(isPresented:").substringBefore(".onChange(of: gallery.tabIndex"))
        assertTrue("HomeAlerts(gallery: gallery, watch: watch, active: !vaultUp)" in home)
        // What it holds is the same when a note comes in, so it has to hear of it itself (KotlinWatch.swift, build 17).
        assertTrue("let _ = watch.tick" in home.substringAfter("struct HomeAlerts: ViewModifier").substringBefore(".alert("))
        assertEquals(1, home.split("gallery.screenshotNote ?? \"\"").size - 1)
    }

    /** An open page keeps its place when the phone folds: one stack, with or without the rows beside it. */
    @Test
    fun foldingKeepsTheOpenPage() {
        assertEquals(1, swift("Vault/VaultScreen.swift").split("NavigationStack(path: \$path)").size - 1)
        assertEquals(1, swift("Vault/VaultSheet.swift").split("page.frame(maxWidth: .infinity)").size - 1)
    }

    /** Beside the rows, a page that works or has a PIN or the words on it is not left by a row or Close, and only a page itself ends itself. */
    @Test
    fun besideThePageTheRowsWaitWhileAPageCannotBeLeft() {
        val vault = swift("Vault/VaultScreen.swift")
        assertTrue("return tab.working || tab.backup.saving || secret.contains(last)" in vault)
        assertTrue("[.changeSecret, .words, .decoySetup, .duressSetup]" in vault)
        assertTrue("choose: { if !held { path = [\$0] } }" in vault)
        assertTrue("Button(role: .close) { onClose() }.disabled(held)" in vault)
        assertTrue("MainButton(title: button) { take(card.step) }.disabled(held)" in vault)
        assertTrue(".disabled(rows.held)" in vault)
        assertTrue("pop()" !in vault, "a page that ends late must not close another one")
        assertEquals(1, vault.split("path.removeLast()").size - 1)
        assertTrue("if path.last == done { path.removeLast() }" in vault)
    }

    /** One place hides Back, for a page that stands alone and for one that works: of two calls only one may count. */
    @Test
    fun aPageThatWorksHasNoBack() {
        assertTrue("navigationBarBackButtonHidden(alone || holds)" in swift("Vault/VaultScreen.swift"))
        assertEquals(2, swift("Vault/SettingsPages.swift").split("gallery: gallery, holds: tab.working)").size - 1, "the decoy's page and the duress PIN's")
        assertTrue("navigationBarBackButtonHidden" !in swift("Vault/SettingsPages.swift"))
        val backup = swift("Vault/BackupPage.swift")
        assertTrue(backup.indexOf(".navigationBarBackButtonHidden(backup.saving)") in 1 until backup.indexOf("holds: backup.saving)"))
    }

    /** Owner, 2026-12-26: Back from a person or a category returns to the page it was opened from. */
    @Test
    fun theSheetFindsItsPageAgain() {
        val home = swift("Photos/PhotosHome.swift")
        assertTrue("@State private var vaultPath: [VaultPage] = []" in home && "path: \$vaultPath" in home)
        assertTrue("@Binding var path: [VaultPage]" in swift("Vault/VaultScreen.swift"))
        assertEquals(3, home.split("vaultPath = []").size, "from the three lines and when the sheet is closed, never when a page goes on to Photos")
        assertTrue("vaultPath = []" in home.substringAfter("private func closeVault()").substringBefore("\n    }"))
    }

    /** A sheet asked for while another closes may never come up: "Turn On" waits for its page to go, and a lock forgets it. */
    @Test
    fun turnOnWaitsForItsPageToGo() {
        val asks = listOf("Photos/ViewerScreen.swift", "Find/SmartCorrections.swift")
        for (file in asks) {
            assertTrue("SmartDoor.ask()" in swift(file), file)
            assertTrue("openSmartFeatures()" !in swift(file), file)
        }
        assertTrue(Regex("""if let onLeave \{\s+SmartDoor\.ask\(\)\s+onLeave\(\)\s+\} else""").containsMatchIn(swift("Audio/SpokenWords.swift")))
        val photos = swift("Photos/PhotosScreen.swift")
        assertTrue(".fullScreenCover(item: \$viewing, onDismiss: { SmartDoor.closed(gallery) })" in photos)
        assertTrue(".sheet(item: \$addToAlbum, onDismiss: { SmartDoor.closed(gallery) })" in photos)
        for (file in listOf("Camera/CameraHome.swift", "Search/SearchPage.swift")) assertTrue("SmartDoor.closed(gallery)" in swift(file), file)
        assertTrue("SmartDoor.forget()" in swift("Photos/PhotosHome.swift").substringAfter(".onDisappear {"))
    }

    @Test
    fun aLockTakesTheSheetAwayAtOnce() {
        val root = swift("Screens/AppRoot.swift").substringAfter(".transaction(value: screenKey) {").substringBefore("}")
        assertTrue("\$0.animation = nil" in root && "\$0.disablesAnimations = true" in root)
    }

    @Test
    fun uprightUnlessTheScreenIsWideAndTall() {
        val delegate = swift("AppDelegate.swift")
        assertTrue("traits.horizontalSizeClass == .regular && traits.verticalSizeClass == .regular" in delegate)
        assertTrue("guard !cameraUp" in delegate && "else { return .portrait }" in delegate)
    }
}
