package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.memoriesOn
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the review of the iPhone's Photos pieces found (2026-12-29), where plain Kotlin can reach it. */
class IosPhotosReviewTest {
    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }

    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    @Test
    fun aDragSkipsASlotThatIsNoLongerInTheGrid() {
        val live = listOf("month-2|a", "month-2|b")
        assertEquals("month-2|b", GridHit.liveSlot(listOf("result-words|z", "month-2|b"), live))
        assertNull(GridHit.liveSlot(listOf("result-words|z"), live))
    }

    @Test
    fun oneAskerLettingGoKeepsTheScreenOnForTheOther() {
        var changes = 0
        val holds = ScreenHolds { changes++ }
        val player = holds.holder()
        val video = holds.holder()
        video(true)
        player(true)
        video(false)
        assertTrue(holds.any, "the player still asks")
        player(false)
        assertFalse(holds.any)
        assertTrue(changes > 0)
    }

    @Test
    fun aLockLetsGoOfEveryHold() {
        val holds = ScreenHolds {}
        val player = holds.holder()
        player(true)
        holds.releaseAll()
        assertFalse(holds.any)
        // What a screen turns off as it goes changes nothing for a later asker.
        val later = holds.holder()
        later(true)
        player(false)
        assertTrue(holds.any)
    }

    @Test
    fun theDatesButtonIsOffWhenNothingFits() {
        val at = 1_798_027_200_000L
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at), AppVaults.source(AppVaults.content(50, 1)), null)
        val model = GalleryModel(vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, now = { at })
        val dates = IosDateFilter(vault, model)
        val here = MonthKey.of(at, 0).ordinal
        assertTrue(dates.canApply(-1, -1))
        assertTrue(dates.canApply(here, here))
        assertFalse(dates.canApply(here + 2, here + 3), dates.countLine(here + 2, here + 3))
        // Everything stays pressable, also where there is nothing.
        model.setLook(GalleryFilter(favouritesOnly = true), model.sort)
        assertFalse(dates.canApply(-1, -1))
    }

    @Test
    fun theMemoriesSwitchIsKeptInTheVault() {
        val phone = SmartFakePhone(vault)
        val switch = IosMemorySwitch(phone.host, vault)
        assertTrue(switch.on)
        switch.setOn(false)
        assertFalse(vault.memoriesOn)
        assertFalse(switch.on)
        switch.setOn(true)
        assertTrue(vault.memoriesOn && switch.on)
        assertNull(switch.problem)
    }

    @Test
    fun voiceOverSaysWhichHighlightOfWhichMemory() {
        assertEquals("Photo 2 of 5. On this day, 2025", memorySentence(false, 1, 5, "On this day, 2025"))
        assertEquals("Video 1 of 1. 2024", memorySentence(true, 0, 1, "2024"))
    }
}
