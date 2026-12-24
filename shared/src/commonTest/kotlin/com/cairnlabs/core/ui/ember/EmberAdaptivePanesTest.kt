package com.cairnlabs.core.ui.ember

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.Page
import com.cairnlabs.core.BESIDE_THE_VAULT
import com.cairnlabs.core.ui.TABS_HEIGHT
import com.cairnlabs.core.ui.VaultGroup
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.nothingOpenText
import com.cairnlabs.core.ui.railSlot
import com.cairnlabs.core.ui.undoSpot
import com.cairnlabs.core.vaultRowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.13: the layout comes from the window's width and the text size, and nothing else. */
class EmberAdaptivePanesTest {
    @Test
    fun phonesAndNarrowSplitsKeepTheBarAndOnePage() {
        for (width in listOf(280, 320, 360, 411, 480, 599)) {
            for (font in listOf(0.85f, 1f, 1.5f, 2f)) assertEquals(EmberPanes.Phone, EmberPanes.of(width.dp, font), "$width dp at $font")
        }
    }

    @Test
    fun theListEndsAtTheFoldOfAnOpenFoldable() {
        for (width in listOf(704, 768, 800, 852, 976)) {
            val panes = EmberPanes.of(width.dp, 1f)
            assertTrue(panes.rail)
            assertEquals(width.dp / 2, EmberAdaptive.RailWidth + panes.list!!, "$width dp: list and page meet in the middle")
        }
    }

    @Test
    fun theListIsNeverTooNarrowOrTooWideAndThePageHasTheLargerPart() {
        for (width in 600..2000 step 4) for (font in listOf(1f, 1.3f, 1.5f, 2f)) {
            val panes = EmberPanes.of(width.dp, font)
            assertEquals(width.dp - EmberAdaptive.RailWidth, panes.room)
            val list = panes.list ?: continue
            assertTrue(list in EmberAdaptive.ListMin..EmberAdaptive.ListMax)
            assertTrue(panes.room - list >= list, "$width dp")
        }
        assertEquals(EmberAdaptive.ListMax, EmberPanes.of(1280.dp, 1f).list)
    }

    @Test
    fun largeTextWaitsForMoreRoomBeforeTwoSides() {
        assertTrue(EmberPanes.of(800.dp, 1f).side)
        assertFalse(EmberPanes.of(800.dp, 1.5f).side)
        assertTrue(EmberPanes.of(1280.dp, 2f).side)
    }

    @Test
    fun rowsAreCentredAtAReadableWidth() {
        assertEquals(16.dp, readableEdge(560.dp))
        assertEquals(16.dp, readableEdge(EmberAdaptive.ReadMax))
        val room = 1192.dp
        assertEquals(EmberAdaptive.ReadMax, room - readableEdge(room) * 2)
    }

    @Test
    fun onlyTabletsAndOpenFoldablesTurn() {
        for (phone in listOf(320f, 360f, 411f, 480f, 599.9f)) assertFalse(EmberAdaptive.mayTurn(phone, keepUpright = false), "$phone")
        for (wide in listOf(600f, 673f, 852f, 1024f)) {
            assertTrue(EmberAdaptive.mayTurn(wide, keepUpright = false), "$wide")
            assertFalse(EmberAdaptive.mayTurn(wide, keepUpright = true), "the camera is open")
        }
    }

    @Test
    fun theRailFitsALowWindowAndNeverGrows() {
        assertEquals(64.dp, railSlot(900.dp))
        assertEquals(48.dp, railSlot(200.dp))
        val inBetween: Dp = railSlot(320.dp)
        assertTrue(inBetween in 48.dp..64.dp)
        assertTrue(72.dp + 8.dp + 12.dp + inBetween * 4 <= 320.dp)
    }

    @Test
    fun undoStandsLowerWhereNoBarIs() {
        val bar = undoSpot(cameraOrScan = false, overViewer = false)
        val rail = undoSpot(cameraOrScan = false, overViewer = false, tabsRoom = 0.dp)
        assertEquals(TABS_HEIGHT, bar.gap - rail.gap)
    }

    @Test
    fun theQuietPageSaysWhatToPickAndNothingWhenThereIsNothing() {
        for (tab in listOf(VaultTab.NOTES, VaultTab.FILES, VaultTab.VAULT)) {
            assertTrue(nothingOpenText(tab, nothingToPick = false)!!.startsWith("Pick a "))
            assertNull(nothingOpenText(tab, nothingToPick = true))
        }
        assertNull(nothingOpenText(VaultTab.PHOTOS, false))
        assertNull(nothingOpenText(VaultTab.AUDIO, false))
    }

    /** What takes a PIN or the words, or erases, never has a list to tap beside it. */
    @Test
    fun secretPagesHaveTheWholeWindow() {
        assertEquals(setOf(Page.STORAGE, Page.AUTO_BACKUP, Page.DRIVE_BACKUPS, Page.HISTORY, Page.DISGUISE), BESIDE_THE_VAULT)
        assertEquals(VaultGroup.STORAGE, vaultRowOf(Page.STORAGE))
        assertEquals(VaultGroup.BACKUP, vaultRowOf(Page.AUTO_BACKUP))
        assertNull(vaultRowOf(Page.HISTORY), "from a row inside a group: the group stays marked")
    }
}
