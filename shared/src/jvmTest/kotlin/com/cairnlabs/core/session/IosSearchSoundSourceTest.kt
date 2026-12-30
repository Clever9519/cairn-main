package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A recording plays in its row of Search with the Audio tab's own player, and stops where the tab's does (Owner, 2026-12-30, number 8). */
class IosSearchSoundSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private fun swift(name: String) = code("iosApp/Cairn/$name")
    private val page by lazy { swift("Search/SearchPage.swift") }
    private val row by lazy { swift("Search/SearchSoundRow.swift") }
    private val results by lazy { swift("Search/SearchResultsView.swift") }

    private fun String.body(start: String): String {
        assertTrue(start in this, start)
        return substringAfter(start).substringBefore("\n    }\n")
    }

    /** One player for the app: Search has no sound code of its own, and what is under the row is what the tab shows there. */
    @Test
    fun itIsTheAudioTabsPlayer() {
        assertTrue("SoundPlayer(key: key, sound: sound, durationMs: row.durationMs)" in row && "tab.sound(key: key)" in row)
        for (part in listOf("PlayerView(player: player, tab: tab)", "SpokenWords(gallery: gallery, tab: tab, player: player)", "S.SHOW_TEXT", "W.ADD_A_NOTE")) {
            assertTrue(part in row && part in swift("Audio/AudioScreen.swift"), part)
        }
        for ((name, text) in mapOf("row" to row, "page" to page, "results" to results)) for (own in listOf("AVAudio", "MPNowPlaying", "MPRemote", "import MediaPlayer")) {
            assertFalse(own in text, "$name: $own")
        }
    }

    /** Before another plays, the one that is open is closed: it is kept in one place, which only this class writes. */
    @Test
    fun onePlaysAtATime() {
        val sound = row.substringAfter("final class SearchSound {").substringBefore("\n}\n")
        assertTrue("private(set) var player: SoundPlayer?" in sound)
        val toggle = sound.body("func toggle(_ key: String, on tab: IosAudioTab) {")
        assertTrue(toggle.indexOf("let same") in 0 until toggle.indexOf("close()"))
        assertTrue(toggle.indexOf("close()") < toggle.indexOf("SoundPlayer("))
        assertTrue("player?.close()" in sound.body("func close() {") && "player = nil" in sound.body("func close() {"))
        assertEquals(1, Regex("SearchSound\\(\\)").findAll(page).count())
    }

    /** The page going (a lock, another tab), choosing, and whatever opens over it; a share and Show Text only pause, as on the tab. */
    @Test
    fun itStopsWhereTheTabsStops() {
        assertTrue("sound.close()" in page.substringAfter(".onDisappear {").substringBefore("\n        }\n"))
        for (open in listOf("openNote(_ key: String)", "openFile(_ key: String)", "openRecording(_ key: String)")) {
            assertTrue("sound.close()" in page.body("private func $open {"), open)
        }
        val photo = page.substringAfter("photo: { key, keys in").substringBefore("viewing = ViewerTarget(")
        assertTrue("sound.close()" in photo)
        val select = page.substringAfter("Button(W.SELECT, systemImage: \"checkmark.circle\") {").substringBefore("\n                    }\n")
        assertTrue("sound.close()" in select && "results.session.select(on: true)" in select)
        assertTrue("sound.pause()" in page.substringAfter("share: { keys in").substringBefore("share = keys"))
        assertTrue("sound.pause()" in page.body("private func showText(_ key: String) {"))
        assertTrue(".onDisappear { closePlayer() }" in swift("Audio/AudioScreen.swift"), "the tab's own, when Search comes up")
    }

    /** Deleted, or no longer among the results: nothing plays that has no pause on the page. */
    @Test
    fun itStopsOnceItsRowIsGone() {
        val gone = page.body("private func stopUndrawn() {")
        assertTrue("!search.draws(key: key, columns: columns)" in gone && "sound.close()" in gone)
        assertTrue(".onChange(of: results?.watch.tick ?? 0) { _, _ in stopUndrawn() }" in page)
        val search = code("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosSearch.kt")
        assertTrue("fun draws(key: String, columns: Int): Boolean = page.draws(key, columns)" in search)
    }

    /** The circle plays, the rest of the row opens the recording's page as before; both can be hit and are named. */
    @Test
    fun theCirclePlaysAndTheRowOpensThePage() {
        val line = row.body("private func line(open: Bool) -> some View {")
        assertTrue("taps.play(row.key)" in line && "taps.row(row)" in line)
        assertTrue(".frame(minWidth: 44, minHeight: 44)" in line && "SearchRowWords(row: row).frame(minHeight: 44).contentShape(.rect)" in line)
        assertTrue("open ? T.CLOSE : T.PLAY" in line && ".accessibilityLabel(\"\\(word), \\(row.title)\")" in line)
        assertTrue("default: openRecording(row.key)" in page)
        // The view holds only Kotlin's objects: it reads the tick itself.
        assertTrue(row.body("    var body: some View {").trimStart().startsWith("let _ = watch.tick"))
        val entry = results.body("@ViewBuilder private func entry(_ row: IphoneSearchRow) -> some View {")
        assertTrue(entry.trimStart().startsWith("let _ = box.watch.tick"))
        assertTrue("row.kind == \"audio\", !search.selecting" in entry && "found(row)" in entry, "while choosing a tap chooses")
        assertEquals(2, Regex("(?<!func )\\bentry\\(row\\)").findAll(results).count(), "in the list and beside photos")
    }
}
