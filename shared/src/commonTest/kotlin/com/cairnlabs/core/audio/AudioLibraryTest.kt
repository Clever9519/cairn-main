package com.cairnlabs.core.audio

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P16.3e: the Audio tab's Favourites chip, search, star and note, with a real vault in memory. */
class AudioLibraryTest {

    private val now = 1_800_000_000_000L
    private lateinit var vault: UnlockedVaultV2
    private lateinit var lib: AudioLibrary
    private lateinit var r1: ItemV2
    private lateinit var r2: ItemV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        // r1 has no name (the automatic "Recording 14 Nov, 21:14"); r2 is named.
        r1 = recording(now - 2_000, "")
        r2 = recording(now - 1_000, "Interview")
        lib = AudioLibrary(vault, now = { now })
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun recording(createdAt: Long, name: String): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_AUDIO, "audio/mp4", createdAt = createdAt, addedAt = createdAt, durationMs = 5_000, originalName = name),
            AppVaults.source(AppVaults.content(300, seed = (createdAt % 200).toInt())),
            null,
        )

    private fun shownIds() = lib.groups.flatMap { it.items }.map { it.id }
    private fun item(i: ItemV2) = vault.manifest.items.single { it.id == i.id }

    @Test
    fun favouritesChip() {
        vault.setFavourite(listOf(r1.id), true)
        lib.refresh()
        lib.setFavouritesOnly(true)
        assertEquals(listOf(r1.id), shownIds())
        assertEquals(2, lib.count)
        assertEquals(1, lib.shown)
    }

    @Test
    fun searchMatchesAutomaticName() {
        lib.setSearch(ItemSearch.terms("recording"))
        assertEquals(listOf(r1.id), shownIds())
    }

    @Test
    fun searchMatchesNote() {
        vault.setCaption(r2.id, "board meeting")
        lib.refresh()
        lib.setSearch(ItemSearch.terms("meeting"))
        assertEquals(listOf(r2.id), shownIds())
    }

    @Test
    fun searchAndChipTogether() {
        vault.setFavourite(listOf(r2.id), true)
        lib.refresh()
        lib.setFavouritesOnly(true)
        lib.setSearch(ItemSearch.terms("recording"))
        assertEquals(emptyList(), shownIds())
        assertEquals(0, lib.shown)
        assertEquals(2, lib.count)
    }

    @Test
    fun setNoteCleans() {
        lib.setNote(r1, " hi \n")
        assertEquals("hi", item(r1).caption)
    }

    @Test
    fun setFavouriteToggles() {
        lib.setFavourite(r1, true)
        assertTrue(item(r1).favourite)
        lib.setFavourite(item(r1), false)
        assertEquals(false, item(r1).favourite)
    }

    @Test
    fun aFailedChangeIsSaid() {
        vault.deleteForGood(r1.id)
        lib.setFavourite(r1, true)
        assertTrue(lib.changeFailed)
        lib.dismissChangeFailed()
        assertEquals(false, lib.changeFailed)
    }

    // ---- P18.1b: date under the name, details, note and star ----

    @Test
    fun theDateShowsForNamedAndUnnamedRecordingsAndSurvivesARename() {
        val at = 1_763_154_840_000L // 2025-11-14 21:14 UTC
        val named = recording(at, "Interview")
        val unnamed = recording(at + 60_000, "")
        assertEquals("14 Nov 2025, 21:14", lib.recordedAt(item(named)))
        assertEquals("14 Nov 2025, 21:15", lib.recordedAt(item(unnamed)))
        assertEquals("Recording 14 Nov, 21:15", lib.label(item(unnamed)))
        lib.rename(item(unnamed), "Call with Anna")
        assertEquals("Call with Anna", lib.label(item(unnamed)))
        assertEquals("14 Nov 2025, 21:15", lib.recordedAt(item(unnamed)), "a rename leaves the date")
        lib.rename(item(unnamed), "")
        assertEquals("14 Nov 2025, 21:15", lib.recordedAt(item(unnamed)))
    }

    @Test
    fun theDateUsesThePhonesTimeZone() {
        val tz = AudioLibrary(vault, now = { now }, zoneOffsetMs = { 3_600_000 * 5 + 1_800_000 })
        val r = recording(1_763_154_840_000L, "x") // 21:14 UTC is 02:44 the next day at +5:30
        assertEquals("15 Nov 2025, 02:44", tz.recordedAt(item(r)))
    }

    @Test
    fun aNoteAndAStarAreSavedAndSurviveARename() {
        lib.setNote(r1, "  about the roof  ")
        lib.setFavourite(r1, true)
        lib.rename(item(r1), "Roof call")
        val kept = item(r1)
        assertEquals("about the roof", kept.caption)
        assertTrue(kept.favourite)
        assertEquals("Roof call", kept.originalName)
        assertEquals(r1.createdAt, kept.createdAt)
    }

    @Test
    fun theHiddenUnlockHistoryNeverShowsInTheAudioList() {
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, createdAt = now, addedAt = now, source = ItemV2.SOURCE_INBOX),
            AppVaults.source(AppVaults.content(100, seed = 9)),
            null,
        )
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_EVENT, createdAt = now, addedAt = now, source = ItemV2.SOURCE_INBOX),
            AppVaults.source(AppVaults.content(100, seed = 10)),
            null,
        )
        lib.refresh()
        assertEquals(2, lib.count)
        assertEquals(setOf(r1.id, r2.id), shownIds().toSet())
    }
}
