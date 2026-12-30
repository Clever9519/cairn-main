package com.cairnlabs.core

import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.SmartProgress
import com.cairnlabs.core.ui.FeatureProgress
import com.cairnlabs.core.ui.Tone
import com.cairnlabs.core.ui.VaultGroup
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.menuCloses
import com.cairnlabs.core.ui.menuTitle
import com.cairnlabs.core.ui.menuWidth
import com.cairnlabs.core.ui.settingsButtonLabel
import com.cairnlabs.core.ui.shownNumber
import com.cairnlabs.core.ui.smartDownloadStopped
import com.cairnlabs.core.ui.smartMenuValue
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The new look's left menu, in place of the Vault tab (Owner 2026-12-27): where it leads, what Back does, and a lock. */
class LeftMenuTest {
    private fun nav(tab: VaultTab = VaultTab.PHOTOS) = HomeNav(leftMenu = true).apply { openTab(tab) }

    private fun HomeNav.back(searchOpen: Boolean = false) =
        homeBack(tab, groupOpen = group != null, searchOpen = searchOpen, inFolder = false, inAlbum = false, menuOpen = menu)

    /** The Vault tab is only ever where a page of the menu stands. */
    private fun HomeNav.sound() = assertEquals(group != null, tab == VaultTab.VAULT, "$tab, $group")

    @Test
    fun theMenuOpensOverTheTabAndBackClosesItFirst() {
        for (tab in VaultTab.entries - VaultTab.VAULT) {
            val nav = nav(tab)
            nav.openTab(VaultTab.VAULT)
            assertTrue(nav.menu)
            assertEquals(tab, nav.tab, "the page stays, as the card")
            nav.sound()
            assertEquals(HomeBack.CLOSE_MENU, nav.back())
            assertEquals(HomeBack.CLOSE_MENU, nav.back(searchOpen = true))
            nav.closeMenu()
            assertFalse(nav.menu)
            assertEquals(if (tab == VaultTab.PHOTOS) HomeBack.LEAVE else HomeBack.TO_PHOTOS, nav.back())
        }
        // Also over a selection on Photos.
        assertEquals(HomeBack.CLOSE_MENU, homeBack(VaultTab.PHOTOS, false, searchOpen = false, inFolder = false, inAlbum = true, selecting = true, menuOpen = true))
    }

    @Test
    fun aRowsPageGoesBackToTheMenuOverTheSameTab() {
        for (group in VaultGroup.entries) {
            val nav = nav(VaultTab.FILES)
            nav.openTab(VaultTab.VAULT)
            nav.group = group
            nav.sound()
            assertEquals(HomeBack.CLOSE_GROUP, nav.back())
            nav.leaveGroup()
            assertEquals(null to VaultTab.FILES, nav.group to nav.tab)
            assertTrue(nav.menu, "the menu, not the tab")
            nav.closeMenu()
            assertEquals(VaultTab.FILES, nav.tab)
        }
    }

    /** Beside its list (a tablet), one row after another is picked, or a page that takes the group's place. */
    @Test
    fun anotherRowKeepsTheTabUnderneath() {
        val nav = nav(VaultTab.NOTES)
        nav.openTab(VaultTab.VAULT)
        nav.group = VaultGroup.LOCK
        nav.group = VaultGroup.ABOUT
        nav.sound()
        nav.group = null
        nav.sound()
        assertEquals(VaultTab.NOTES, nav.tab)
        nav.group = VaultGroup.CAMERA
        nav.openTab(VaultTab.AUDIO)
        nav.sound()
        assertEquals(VaultTab.AUDIO to false, nav.tab to nav.menu)
    }

    @Test
    fun aPageOfItsOwnFindsTheMenuStillOpen() {
        val nav = nav(VaultTab.AUDIO)
        nav.openTab(VaultTab.VAULT)
        nav.page = Page.STORAGE
        nav.leavePage()
        assertEquals(Triple(Page.HOME, VaultTab.AUDIO, true), Triple(nav.page, nav.tab, nav.menu))
    }

    @Test
    fun aGroupOpenedFromElsewhereHasTheMenuUnderIt() {
        val nav = nav(VaultTab.NOTES)
        nav.openGroup(VaultGroup.LOCK)
        nav.sound()
        nav.leaveGroup()
        assertEquals(VaultTab.NOTES to true, nav.tab to nav.menu)
    }

    @Test
    fun smartSearchGoesBackToWhereItWasOpened() {
        val fromSearch = nav(VaultTab.FILES)
        fromSearch.openSmart()
        fromSearch.sound()
        fromSearch.leaveGroup()
        assertEquals(VaultTab.FILES to false, fromSearch.tab to fromSearch.menu, "the search it was opened from, no menu")

        val fromMenu = nav(VaultTab.FILES)
        fromMenu.openTab(VaultTab.VAULT)
        fromMenu.openSmart()
        fromMenu.leaveGroup()
        assertEquals(VaultTab.FILES to true, fromMenu.tab to fromMenu.menu)
    }

    /** Categories' "turn on photo search" opens the page that is under it already: Back is still the search. */
    @Test
    fun thePageThatIsOpenAlreadyKeepsItsWayBack() {
        val nav = nav(VaultTab.FILES)
        nav.openSmart()
        nav.page = Page.CATEGORIES
        nav.openGroup(VaultGroup.SMART)
        nav.sound()
        nav.leaveGroup()
        assertEquals(VaultTab.FILES to false, nav.tab to nav.menu)
    }

    /** On a tablet a row of the list opens Storage beside it: the list stays, also after a search opened Smart features. */
    @Test
    fun aRowOfTheListKeepsTheListBesideItsPage() {
        val nav = nav(VaultTab.FILES)
        nav.openSmart()
        nav.group = null
        nav.page = Page.STORAGE
        nav.sound()
        assertTrue(nav.menu)
        nav.leavePage()
        assertEquals(Triple(Page.HOME, VaultTab.FILES, true), Triple(nav.page, nav.tab, nav.menu))
    }

    /** What was cut short is said on the list and on its page, until the menu is left or the vault locks. */
    @Test
    fun theDecoysNoticeOutlivesARowButNotTheMenu() {
        val nav = nav()
        nav.openTab(VaultTab.VAULT)
        nav.decoyNotice = "x"
        nav.group = VaultGroup.PRIVACY
        assertEquals("x", nav.decoyNotice)
        nav.leaveGroup()
        nav.closeMenu()
        assertNull(nav.decoyNotice)
        for (leave in listOf<HomeNav.() -> Unit>({ locked() }, { openTab(VaultTab.AUDIO) })) {
            nav.openTab(VaultTab.VAULT)
            nav.decoyNotice = "x"
            nav.leave()
            assertNull(nav.decoyNotice)
        }
    }

    @Test
    fun aPersonsPhotosLeadBackThroughThePageToTheMenu() {
        val nav = nav(VaultTab.AUDIO)
        nav.openTab(VaultTab.VAULT)
        nav.group = VaultGroup.SMART
        nav.openPeople(Page.HOME)
        nav.showFound()
        assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, false), Triple(nav.page, nav.tab, nav.menu), "the photos, with no menu over them")
        nav.backToFound()
        nav.sound()
        assertEquals(Triple(Page.PEOPLE, VaultGroup.SMART, true), Triple(nav.page, nav.group, nav.menu))
        nav.leavePeople()
        nav.leaveGroup()
        assertEquals(VaultTab.AUDIO to true, nav.tab to nav.menu)
    }

    @Test
    fun aLockClosesTheMenuAndItsPageTogether() {
        for (group in listOf(null, VaultGroup.SMART)) {
            val nav = nav(VaultTab.NOTES)
            nav.openTab(VaultTab.VAULT)
            nav.group = group
            nav.locked()
            assertEquals(Triple(VaultTab.PHOTOS, null, false), Triple(nav.tab, nav.group, nav.menu))
            nav.backToFound()
            nav.leaveGroup()
            assertFalse(nav.menu, "nothing brings it back")
        }
    }

    @Test
    fun theOldLookHasNoMenu() {
        val nav = HomeNav()
        nav.openTab(VaultTab.VAULT)
        nav.openGroup(VaultGroup.LOCK)
        nav.leaveGroup()
        assertEquals(VaultTab.VAULT to false, nav.tab to nav.menu)
    }

    // ---- What it says ------------------------------------------------------------------------------------

    @Test
    fun onlyTwoRowsHaveANewName() {
        assertEquals("Encrypted backup", menuTitle(VaultGroup.BACKUP))
        assertEquals("Smart search", menuTitle(VaultGroup.SMART))
        for (g in VaultGroup.entries - VaultGroup.BACKUP - VaultGroup.SMART) assertEquals(g.title, menuTitle(g))
        assertEquals("Settings" to "Settings, needs you", settingsButtonLabel(false) to settingsButtonLabel(true))
    }

    private fun on(done: Int = 10, total: Int = 10, running: Boolean = false, download: ModelDownload? = null) =
        FeatureProgress("x", SmartProgress(kind = 1, done = done, total = total, running = running), download)

    @Test
    fun smartSearchSaysTheWorstFirst() {
        fun said(vararg on: FeatureProgress, stopped: Boolean = false, reading: Boolean = false) = smartMenuValue(on.toList(), stopped, reading)
        val failed = on(download = ModelDownload(ModelDownload.State.FAILED, 0, 9))
        val cut = on(download = ModelDownload(ModelDownload.State.MISSING, 3, 9))
        val never = on(download = ModelDownload(ModelDownload.State.MISSING, 0, 9))
        val busy = on(download = ModelDownload(ModelDownload.State.DOWNLOADING, 3, 9))
        val ready = on(download = ModelDownload.READY)
        assertEquals("Off" to Tone.NEUTRAL, said())
        assertEquals("On" to Tone.NEUTRAL, said(on(), ready))
        assertEquals("Reading, 1,265 left" to Tone.NEUTRAL, said(on(done = 0, total = 1265, running = true), on(done = 5)))
        assertEquals("On" to Tone.NEUTRAL, said(on(done = 5)), "nothing is read now")
        assertEquals("Downloading" to Tone.NEUTRAL, said(busy, on(done = 5, running = true)))
        assertEquals("Download stopped" to Tone.WARN, said(busy, failed))
        assertEquals("Download stopped" to Tone.WARN, said(cut))
        assertEquals("Not downloaded yet" to Tone.WARN, said(never))
        assertEquals("Stopped" to Tone.WARN, said(ready, stopped = true))
        assertTrue(smartDownloadStopped(listOf(ready, cut)) && smartDownloadStopped(listOf(failed)))
        assertFalse(smartDownloadStopped(listOf(ready, busy, on())) || smartDownloadStopped(emptyList()))
    }

    @Test
    fun theNumberUnderATabsName() {
        assertEquals("1,204 items", shownNumber(1204, "item"))
        assertEquals("1 recording", shownNumber(1, "recording"))
        assertEquals("2 entries", shownNumber(2, "entry", "entries"))
        assertNull(shownNumber(0, "file"), "hidden at 0")
    }

    // ---- The finger --------------------------------------------------------------------------------------

    @Test
    fun aFingerToTheLeftClosesItPastTwoFifthsOrWithAFlick() {
        assertFalse(menuCloses(open = 0.7f, flick = 0f))
        assertTrue(menuCloses(open = 0.6f, flick = 0f))
        assertTrue(menuCloses(open = 0.95f, flick = 900f))
        assertFalse(menuCloses(open = 0.3f, flick = -900f), "thrown back open")
    }

    @Test
    fun aStripOfThePageAlwaysStaysInView() {
        for (w in listOf(320, 360, 412, 599)) assertTrue(menuWidth(w.dp) <= (w - 72).dp)
        assertEquals(284.dp, menuWidth(360.dp))
        assertEquals(400.dp, menuWidth(1280.dp), "no wider on a tablet")
    }

    /** Phone check 2026-12-28: Back from Smart search, opened from a photo's Details, showed the grid. */
    @Test
    fun aPhotoLeftForSmartSearchWaitsUntilTheOwnerGoesElsewhere() {
        val photo = com.cairnlabs.core.ui.PhotoLeft(com.cairnlabs.core.format.ObjectId.of(ByteArray(16)), album = null)
        val nav = nav()
        nav.lists.photoLeft = photo
        nav.page = Page.SMART_INTRO
        nav.openSmart()
        assertEquals(photo, nav.lists.photoLeft)
        nav.leaveGroup()
        assertEquals(VaultTab.PHOTOS to photo, nav.tab to nav.lists.photoLeft)
        assertFalse(nav.menu)
        nav.openTab(VaultTab.FILES)
        assertNull(nav.lists.photoLeft)
        // Closing the menu, or another page of it, is elsewhere too (a wide window has both beside Smart search).
        nav.lists.photoLeft = photo
        nav.closeMenu()
        assertNull(nav.lists.photoLeft)
        nav.lists.photoLeft = photo
        nav.group = VaultGroup.LOCK
        assertNull(nav.lists.photoLeft)
        // A lock forgets it, and the menu's Storage line.
        nav.lists.photoLeft = photo
        nav.lists.storageLine = "412 MB"
        nav.locked()
        assertNull(nav.lists.photoLeft)
        assertNull(nav.lists.storageLine)
    }
}
