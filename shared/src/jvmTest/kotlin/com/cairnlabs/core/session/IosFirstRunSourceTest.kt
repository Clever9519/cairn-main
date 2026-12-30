package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.9: the iPhone's SwiftUI first-run screens (`iosApp/Cairn/Screens`), read as text (Swift cannot be compiled on
 * a PC). What they must never do, whatever the look:
 * - Hold a digit, a dot or a recovery word in Swift state: the pads send each key to Kotlin (plan §3.4), and the words
 *   are read one at a time where they are drawn (iPhone rule 2, approved by Owner 2026-12-21).
 * - Log, copy or offer to select anything, or use a system text field for a PIN or the words (rule 2 on iPhone).
 * - Show which key was pressed (plan §4.5): every pad key uses `StillButtonStyle`.
 * - Ship in Release: the SwiftUI layer sits on the Compose screens, which are Debug only (P33.6).
 */
class IosFirstRunSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val screens = root.resolve("iosApp/Cairn/Screens")

    /** Swift without comments. */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val swift: Map<String, String> by lazy {
        screens.listFiles { f -> f.name.endsWith(".swift") }!!.sortedBy { it.name }.associate { it.name to code(it) }
    }

    @Test
    fun everyScreenIsThere() {
        for (name in listOf("AppRoot.swift", "Pads.swift", "Pages.swift", "NewSecretPage.swift", "SetupView.swift", "Words.swift", "UnlockView.swift", "Recovery.swift", "RecoveryChrome.swift", "ProofPage.swift")) {
            assertTrue(name in swift, name)
        }
    }

    @Test
    fun noSecretIsKeptLoggedOrCopied() {
        for ((name, text) in swift) {
            for (banned in listOf("print(", "NSLog", "os_log", "Logger(", "UIPasteboard", ".textSelection(.enabled)", "TextField", "SecureField", "UserDefaults", "@AppStorage", "@SceneStorage")) {
                assertFalse(banned in text, "$name: $banned")
            }
            // State holds only layout and the finger's place: never a word, a digit or a dot.
            for (line in text.lines().filter { "@State" in it }) {
                for (word in listOf("word", "digit", "pin", "phrase", "secret", "dot")) {
                    assertFalse(Regex(word, RegexOption.IGNORE_CASE).containsMatchIn(line.substringBefore("=")), "$name: $line")
                }
            }
        }
    }

    @Test
    fun theWordsAreReadWhereTheyAreDrawnAndMarkedPrivate() {
        val words = swift.getValue("Words.swift")
        assertTrue("session.wordAt(i: Int32($0))" in words)
        assertTrue("word(i) ?? \"\"" in words, "read where it is drawn")
        assertTrue(words.split("privacySensitive()").size >= 2, "every place a word is drawn")
        // Typing them (build 23): the place, the line being typed and each offered word.
        assertTrue(swift.getValue("RecoveryChrome.swift").split("privacySensitive()").size >= 5)
        assertFalse(".words()" in words, "the whole list never comes to Swift")
        assertFalse(Regex("flow\\.words\\b").containsMatchIn(words))
    }

    @Test
    fun noWordIsKeptInAnActionAndTypedWordsLeaveWithTheirPage() {
        assertFalse("take(word:" in swift.getValue("Words.swift"), "a suggestion is taken by its place, not its word")
        val chrome = swift.getValue("RecoveryChrome.swift")
        assertTrue(".onDisappear { words.clear() }" in chrome.substringAfter("struct RecoveryWordsPage"))
        assertFalse("take(word:" in chrome)
        assertTrue("takeSuggestion(i: Int32(i))" in chrome)
    }

    /** The flows refuse a button on the wrong step; the screens call the sessions' guarded ones (a double tap). */
    @Test
    fun buttonsGoThroughTheGuardedCalls() {
        val all = swift.values.joinToString("\n")
        for (call in listOf("retry()", "agreeToPartial()", "agreeToLeaveOut()", "keepWords()", "removeWords()", "wroteDown()", "skipConfirmed()", "skipCancelled()", "copyToPhone()", "declineCopy()", "chooseFile()", "chooseFolder()", "chooseAgain()")) {
            assertFalse("flow.$call" in all, call)
        }
    }

    @Test
    fun padKeysShowNothingWhenPressed() {
        val pads = swift.getValue("Pads.swift")
        assertEquals(3, Regex("\\.buttonStyle\\(StillButtonStyle\\(\\)\\)").findAll(pads).count(), "digit, Delete and OK")
        assertTrue("onPress(Int32(place))" in pads, "a key sends its place; Kotlin knows the digit")
        assertTrue("PatternGrid.shared.hit(" in pads, "the dot under the finger is found by the shared geometry")
        // Build 23: the word keyboard is drawn like the iPhone's but keeps no press look and no key pop-up.
        val keyboard = swift.getValue("RecoveryChrome.swift").substringAfter("private struct WordKeyboard")
        assertEquals(3, Regex("\\.buttonStyle\\(StillButtonStyle\\(\\)\\)").findAll(keyboard).count(), "letters, Delete and the offered words")
    }

    @Test
    fun everyLetterKeyKeepsItsWidth() {
        // iPhone 12 check 7 (2026-12-22): Delete's higher layout priority took the third row, so z to m vanished and
        // the reset could not be finished. Every key in a row shares the width.
        val keyboard = swift.getValue("RecoveryChrome.swift").substringAfter("private struct WordKeyboard")
        assertFalse("layoutPriority" in keyboard)
        // One width for every letter key, worked out from the keyboard's width; Delete gets its own fixed share.
        assertTrue("let key = (geo.size.width - side * 2 - gap * 9) / 10" in keyboard)
        assertTrue("Array(\"zxcvbnm\")" in keyboard && "row(\"qwertyuiop\"" in keyboard && "row(\"asdfghjkl\"" in keyboard)
        val suggestions = keyboard.substringAfter("private func suggestion(")
        assertTrue("lineLimit(1)" in suggestions && "minimumScaleFactor" in suggestions, "four long words still fit one row")
    }

    @Test
    fun theLayerIsDebugOnlyAndFollowsTheSharedNavigation() {
        val scene = code(root.resolve("iosApp/Cairn/SceneDelegate.swift"))
        val release = scene.substringAfter("#else").substringBefore("#endif")
        assertFalse("AppRoot" in release || "firstRun" in release, "Release keeps its empty screen")
        assertTrue("AppRoot(compose:" in scene.substringBefore("#else"))
        val root = swift.getValue("AppRoot.swift")
        assertTrue("app.firstRun.swiftUIShown" in root)
        val host = code(this.root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt"))
        assertTrue("VaultApp(this@IosAppHost, nav, com.cairnlabs.core.firstrun.SWIFTUI_SCREENS" in host, "Compose draws nothing for those screens")
    }

    @Test
    fun eachScreenClosesWhatItOpens() {
        for (name in listOf("SetupView.swift", "UnlockView.swift", "Recovery.swift")) {
            val text = swift.getValue(name)
            val opens = Regex("\\.onAppear").findAll(text).count()
            val closes = Regex("\\.onDisappear \\{\\s*\\w+\\?\\.close\\(\\)").findAll(text).count()
            assertTrue(opens > 0 && opens == closes, "$name: $opens opened, $closes closed")
            assertTrue(Regex("watch\\??\\.close\\(\\)").containsMatchIn(text), "$name: the watch is closed too")
        }
    }

    /**
     * Build 10 on the iPhone 12: the PIN keys did nothing, as SwiftUI skipped a page whose inputs compared equal and the
     * page never read the watch. Each view that reads Kotlin state reads its watch first thing in its own body.
     */
    @Test
    fun everyViewThatReadsKotlinReadsItsWatch() {
        val all = swift.values.joinToString("\n")
        for (view in listOf("struct NewSecretPage", "struct PinPadView", "struct PatternPadView", "struct RecoveryWordsPage", "struct WordGrid", "struct CurrentWord", "struct WordKeyboard", "struct RestoredView", "struct WordsPage", "struct ProofPage")) {
            val body = all.substringAfter(view).substringAfter("var body: some View {").trimStart()
            assertTrue(body.startsWith("let _ = watch.tick") || body.startsWith("let _ = model.watch.tick"), view)
        }
    }

    /**
     * Owner, iPhone 12, build 17: the last word typed did not show, Delete stayed off, and Continue stayed grey. SwiftUI
     * keeps what a stored closure or a loop over fixed places drew, so those are drawn in `Watched`, and a page keeps what
     * its closures made, not the closures.
     */
    @Test
    fun whatALoopDrawsFromKotlinIsWatched() {
        val chrome = swift.getValue("RecoveryChrome.swift")
        for (part in listOf("Watched(watch) { cell(i) }", "Watched(watch) { suggestion(i) }", "Watched(watch) { suggestionBar }", "Watched(watch) { deleteKey(width:")) {
            assertTrue(part in chrome, part)
        }
        val recoveryPage = chrome.substringAfter("struct RecoveryPage<").substringBefore("var body")
        assertTrue("private let content: Content" in recoveryPage, "the page keeps what its builder made, not the builder")
        val page = swift.getValue("Pages.swift").substringAfter("struct ScrollPage<").substringBefore("var body")
        assertTrue("let content: Content" in page && "let buttons: Buttons" in page)
        assertFalse("let content: ()" in page || "let buttons: ()" in page)
        val watched = code(root.resolve("iosApp/Cairn/KotlinWatch.swift")).substringAfter("struct Watched<").substringAfter("var body")
        assertTrue("watch.tick" in watched)
    }

    @Test
    fun faceIdStartsOnlyFromItsButton() {
        val unlock = swift.getValue("UnlockView.swift")
        assertEquals(1, Regex("useFaceId\\(\\)").findAll(unlock).count())
        assertTrue("model.useFaceId() } label:" in unlock.replace("\n", " ").replace(Regex("\\s+"), " ") || "{ model.useFaceId() }" in unlock)
    }

    /** P33.22: onboarding, as approved 2026-12-24; the sixth page, Smart Search, 2026-12-29. */
    @Test
    fun onboardingHasSixPagesAndSkipsOnAllButTheLast() {
        val setup = swift.getValue("SetupView.swift")
        val welcome = setup.substringAfter("private struct WelcomeView").substringBefore("private struct OnboardingPageView")
        assertEquals((0..5).toList(), Regex("pageView\\((\\d), shown: page\\)\\.tag\\(\\1\\)").findAll(welcome).map { it.groupValues[1].toInt() }.toList())
        assertTrue("let last = words.ONBOARDING.count - 1" in welcome)
        val skip = welcome.substringAfter("Button(words.SKIP)").substringBefore("TabView")
        assertTrue("flow.continueFromWelcome()" in skip && ".disabled(page >= last)" in skip && ".accessibilityHidden(page >= last)" in skip)
        assertEquals(2, Regex("flow\\.continueFromWelcome\\(\\)").findAll(welcome).count(), "Skip and Create My Vault")
    }

    @Test
    fun theBackupButtonIsOnTheFirstPageOnly() {
        val setup = swift.getValue("SetupView.swift")
        assertTrue("let restore = page == 0 && firstRun.sessions.canRestore" in setup)
        assertEquals(1, Regex("startRestore\\(\\)").findAll(setup).count())
        assertTrue("notice: first ? firstRun.nav.setupNotice : nil" in setup, "the notices stay on page 1")
        assertTrue("discarded: first && model.session.flow.phraseDiscarded" in setup)
    }

    /** Build 19 (Owner): the icon and the name were missing. On page 1 only, over the picture, as on Android. */
    @Test
    fun theFirstPageSaysWhoseAppItIs() {
        val setup = swift.getValue("SetupView.swift")
        assertTrue("appName: first ? firstRun.appName : nil" in setup)
        assertTrue(setup.indexOf("if let appName { BrandRow(name: appName) }") in 1 until setup.indexOf("OnboardingArt(index: index"))
        val row = setup.substringAfter("private struct BrandRow").substringBefore("\nprivate struct ")
        assertTrue("Cat(pose: .face(covering: false))" in row && "Text(name)" in row)
    }

    @Test
    fun theArtIsSilentAndTheCatStandsStill() {
        val setup = swift.getValue("SetupView.swift")
        val art = setup.substringAfter("OnboardingArt(index: index").substringBefore("Text(page.title)")
        assertTrue(".accessibilityHidden(true)" in art)
        assertTrue("textSize.isAccessibilitySize ? nil : (short ? 140 : 204)" in setup)
        assertTrue(".accessibilityAddTraits(.isHeader)" in setup && ".accessibilityElement(children: .combine)" in setup)
        val cat = code(root.resolve("iosApp/Cairn/MoodCat.swift"))
        assertTrue("accessibilityReduceMotion" in cat && "reduceMotion: reduceMotion" in cat)
        assertTrue("paused: !moving" in cat && "1.0 / 30.0" in cat)
        assertTrue("onScreen && active && appActive" in cat)
        assertTrue("willResignActiveNotification" in cat && ".onDisappear { onScreen = false }" in cat)
        assertTrue(".accessibilityHidden(true)" in cat)
        assertTrue("CatPieces.of(mood)" in cat, "the paths are made once")
        assertFalse("Path(" in cat.substringBefore("private enum CatPieces").substringAfter("struct MoodCat"), "not each frame")
    }

    /**
     * Owner, 2026-12-24: the forgot-PIN and restore pages "still is an Android layout". Build 23 puts them in Apple's
     * structure (Apple design skill): a real navigation bar with Back or Cancel and the one action on the right, choices
     * as inset grouped lists, and the app's own keyboard drawn like the iPhone's. The old floating row and the
     * capitalised section labels are gone from these pages; setup keeps its own pages.
     */
    @Test
    fun restoreAndResetUseApplesStructure() {
        val recovery = swift.getValue("Recovery.swift")
        val steps = recovery.substringAfter("private struct RestoreSteps").substringBefore("struct RestoredView") +
            recovery.substringAfter("private struct RepairSteps")
        assertFalse("TopBar(" in steps, "no Android-style floating row on these pages")
        assertFalse("RESTORE_WHERE.lowercased()" in steps)
        assertTrue("RecoveryWordsPage(" in steps && "listStyle(.insetGrouped)" in steps)
        assertEquals(2, Regex("showsTopBar: false").findAll(steps).count(), "the new PIN page sits under the bar, once in each flow")
        val chrome = swift.getValue("RecoveryChrome.swift")
        assertTrue("NavigationStack {" in chrome && ".navigationTitle(title)" in chrome)
        assertTrue("placement: .cancellationAction" in chrome && "placement: .confirmationAction" in chrome)
        assertTrue("systemImage: \"chevron.backward\"" in chrome, "the standard Back")
        assertTrue("words.complete" in chrome, "Continue waits for all twelve words")
        // Still no system keyboard anywhere in these pages.
        for (banned in listOf("TextField", "SecureField", "UIKeyInput", ".keyboardType")) assertFalse(banned in chrome, banned)
        assertTrue("words.letter(c: code)" in chrome && "words.delete()" in chrome)
    }
}
