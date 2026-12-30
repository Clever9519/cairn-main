package com.cairnlabs.core

import com.cairnlabs.core.camera.PhoneCameraOutcome
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.FilesLibrary
import com.cairnlabs.core.files.FilesTabModel
import com.cairnlabs.core.files.OpenFile
import com.cairnlabs.core.files.OriginalsResult
import com.cairnlabs.core.files.PdfOpen
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.ImportItemResult
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.DELETE_ORIGINALS
import com.cairnlabs.core.ui.OPEN_ELSEWHERE
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.notDeletedText
import com.cairnlabs.core.ui.otherTabsLine
import com.cairnlabs.core.ui.showsStandIn
import com.cairnlabs.core.viewer.PageState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Proves the commonTest source set compiles and runs under `./gradlew check`,
 * and checks the home screen's wiring that lives outside Compose: the phone
 * camera's notices (P8.6, P8.7) and the Files tab (P16.5).
 */
class VaultAppTest {

    @Test
    fun appNameIsStable() {
        // The launcher label and the Play listing are generated from this.
        assertEquals("Cairn", VAULT_APP_NAME)
    }

    @Test
    fun backFromTheBackupPageReturnsWhereItWasOpened() { // P10.4 Review Focus 5; P21.3
        val nav = HomeNav()
        nav.page = Page.AUTO_BACKUP // from the reminder card on Photos (P21.31: Back up now opens it)
        nav.leavePage()
        assertEquals(Page.HOME to VaultTab.PHOTOS, nav.page to nav.tab)
        nav.openGroup(com.cairnlabs.core.ui.VaultGroup.BACKUP)
        nav.page = Page.AUTO_BACKUP // from Backup and recovery
        nav.leavePage()
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, com.cairnlabs.core.ui.VaultGroup.BACKUP), Triple(nav.page, nav.tab, nav.group))
    }

    /** S25, 2026-12-26: Back from Smart features opened with the search's button went to the Vault tab, not to the search. */
    @Test
    fun backFromSmartFeaturesReturnsToTheSearchItWasOpenedFrom() {
        fun where(n: HomeNav) = Triple(n.page, n.tab, n.group)
        val smart = com.cairnlabs.core.ui.VaultGroup.SMART
        for (tab in VaultTab.entries - VaultTab.VAULT) {
            val nav = HomeNav()
            nav.openTab(tab)
            nav.openSmart()
            assertEquals(Triple(Page.HOME, VaultTab.VAULT, smart), where(nav))
            nav.leaveGroup()
            assertEquals(Triple(Page.HOME, tab, null), where(nav))
        }
        // Through its first page, and with a category looked at meanwhile.
        val nav = HomeNav()
        nav.page = Page.SMART_INTRO
        nav.openSmart()
        nav.page = Page.CATEGORIES
        nav.showFound()
        nav.backToFound()
        nav.leavePage()
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, smart), where(nav))
        nav.openGroup(smart) // "Turn on" on the Categories page
        nav.leaveGroup()
        assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, null), where(nav))
    }

    @Test
    fun aGroupPageOpenedFromTheVaultTabGoesBackToIt() {
        val smart = com.cairnlabs.core.ui.VaultGroup.SMART
        val nav = HomeNav()
        nav.openTab(VaultTab.VAULT)
        nav.group = smart
        nav.leaveGroup()
        assertEquals(VaultTab.VAULT to null, nav.tab to nav.group)
        // Where an earlier one came from is forgotten with it: another group, another tab, a lock.
        nav.openTab(VaultTab.PHOTOS)
        nav.openSmart()
        nav.group = com.cairnlabs.core.ui.VaultGroup.LOCK
        nav.leaveGroup()
        assertEquals(VaultTab.VAULT to null, nav.tab to nav.group)
        nav.openTab(VaultTab.NOTES)
        nav.openSmart()
        nav.locked()
        nav.openTab(VaultTab.VAULT)
        nav.group = smart
        nav.leaveGroup()
        assertEquals(VaultTab.VAULT to null, nav.tab to nav.group)
    }

    /** Owner 2026-12-26, S25: Back from a category's photos went to the Vault tab's list, not to Categories. */
    @Test
    fun backFromACategorysPhotosReturnsToItsPage() {
        fun where(n: HomeNav) = Triple(n.page, n.tab, n.group)
        val smart = com.cairnlabs.core.ui.VaultGroup.SMART
        val nav = HomeNav()
        nav.openGroup(smart)
        nav.page = Page.CATEGORIES
        nav.showFound()
        assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, null), where(nav))
        nav.backToFound()
        assertEquals(Triple(Page.CATEGORIES, VaultTab.VAULT, smart), where(nav))
        nav.openPeople(Page.CATEGORIES)
        nav.showFound()
        nav.backToFound()
        assertEquals(Triple(Page.PEOPLE, VaultTab.VAULT, smart), where(nav))
        nav.leavePeople()
        assertEquals(Page.CATEGORIES, nav.page)
        nav.leavePage()
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, smart), where(nav))
        nav.openPeople(Page.HOME)
        nav.leavePeople()
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, smart), where(nav))
        // A lock forgets it.
        nav.page = Page.CATEGORIES
        nav.showFound()
        nav.locked()
        nav.backToFound()
        assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, null), where(nav))
    }

    /** P8.6: a saved, cancelled or refused-while-busy photo says nothing; every loss is said once. */
    @Test
    fun phoneCameraNoticesSayOnlyWhatWasLost() {
        for (quiet in listOf(PhoneCameraOutcome.SAVED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.BUSY)) {
            assertNull(phoneCameraNotice(quiet), "$quiet")
        }
        for (loud in listOf(PhoneCameraOutcome.LOCKED, PhoneCameraOutcome.NO_PERMISSION, PhoneCameraOutcome.NO_CAMERA_APP, PhoneCameraOutcome.FAILED)) {
            assertNotNull(phoneCameraNotice(loud), "$loud")
        }
        assertTrue("deleted" in phoneCameraNotice(PhoneCameraOutcome.LOCKED)!!)
    }

    /** P8.7: the same for a video, with its own words. The sheet's words are tested in PhoneCameraEntryTest (P8.17). */
    @Test
    fun phoneCameraVideoNoticesAndTheNoteSayWhatTheOwnerMustKnow() {
        for (quiet in listOf(PhoneCameraOutcome.SAVED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.BUSY)) {
            assertNull(phoneCameraNotice(quiet, video = true), "$quiet")
        }
        for (loud in PhoneCameraOutcome.entries - listOf(PhoneCameraOutcome.SAVED, PhoneCameraOutcome.CANCELLED, PhoneCameraOutcome.BUSY)) {
            val said = assertNotNull(phoneCameraNotice(loud, video = true), "$loud")
            assertTrue("photo" !in said, "$loud speaks of a video: $said")
        }
        val locked = phoneCameraNotice(PhoneCameraOutcome.LOCKED, video = true)!!
        assertTrue("deleted" in locked && "screen turns off" in locked)
        assertTrue("gallery" in phoneCameraNotice(PhoneCameraOutcome.MISSING, video = true)!!, "a copy the vault cannot reach is said plainly")
    }

    // ---- The Files tab (P16.5) ----------------------------------------------------

    // 14 Nov 2026, 12:00 UTC.
    private val now = 1_794_657_600_000L

    private val vaultLazy = lazy {
        VaultCrypto.initialize()
        AppVaults.create(MemoryFileSystem())
    }
    private val vault: UnlockedVaultV2 by vaultLazy

    @AfterTest
    fun tearDown() {
        if (vaultLazy.isInitialized()) vault.close()
    }

    private fun addFile(mime: String, name: String, bytes: ByteArray = AppVaults.content(100), pages: Long = 0): ItemV2 {
        val made = vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = now, addedAt = now, originalName = name, source = ItemV2.SOURCE_IMPORT, pageCount = pages),
            AppVaults.source(bytes),
            null,
        )
        return vault.manifest.items.single { it.id == made.id }
    }

    /** What the file import adds, and what it was asked to delete afterwards. */
    private var importResult = ImportItemResult.ADDED
    private val originalsAsked = ArrayList<List<Any>>()
    private var originalsResult = OriginalsResult(0, emptyList())

    /** The Files tab as `VaultApp` builds it from the host, with everything on the calling thread. */
    private fun filesTab(pdf: (ItemV2) -> PdfOpen = { PdfOpen.Unsupported }): FilesTabModel {
        val library = FilesLibrary(vault, { now })
        val import = ImportModel(vault, { _, _ -> importResult }, { it() }, { it() }, holdIdle = { ({}) }, onAdded = library::refresh)
        return FilesTabModel(
            vault = vault,
            library = library,
            import = import,
            openPdf = pdf,
            deleteOriginals = { handles, onResult ->
                originalsAsked += handles
                onResult(originalsResult)
            },
            worker = { it() },
            main = { it() },
        )
    }

    @Test
    fun theFilesTabSitsBetweenAudioAndNotes() {
        assertEquals(listOf(VaultTab.PHOTOS, VaultTab.AUDIO, VaultTab.FILES, VaultTab.NOTES, VaultTab.VAULT), VaultTab.entries)
        assertEquals(listOf("Photos", "Audio", "Files", "Notes", "Vault"), VaultTab.entries.map { it.label })
    }

    @Test
    fun aFileRowShowsItsNameAndLine() {
        addFile("application/pdf", "Lease 2026.pdf", pages = 3)
        val row = filesTab().library.rows.single()
        assertEquals("Lease 2026.pdf", row.name)
        assertEquals("PDF · 3 pages · Today", row.line)
    }

    @Test
    fun tappingADocxAsksBeforeOpeningElsewhere() {
        val docx = addFile("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Will.docx")
        val tab = filesTab()
        tab.open(tab.library.rows.single().item)
        assertNull(tab.reader, "the vault has no reader for a docx")
        assertEquals(docx.id, tab.elsewhere?.item?.id)
        assertNull(tab.elsewhere?.reason, "nothing went wrong; it is simply opened elsewhere")
        assertEquals("Open in another app?", OPEN_ELSEWHERE.title)
        assertEquals("That app will see this file and may keep a copy. The vault locks after 60 s.", OPEN_ELSEWHERE.body)
        assertEquals("Open", OPEN_ELSEWHERE.confirm)
        assertEquals("Cancel", OPEN_ELSEWHERE.dismiss)
        tab.dismissElsewhere()
        assertNull(tab.elsewhere)
    }

    @Test
    fun tappingATextFileOpensTheReader() {
        addFile("text/plain", "List.txt", "milk\neggs\n".encodeToByteArray())
        val tab = filesTab()
        tab.open(tab.library.rows.single().item)
        assertNull(tab.elsewhere)
        val reader = assertIs<OpenFile.Text>(tab.reader)
        assertEquals("milk\neggs\n", reader.content.text)
        assertFalse(reader.content.truncated)
        tab.closeReader()
        assertNull(tab.reader)
    }

    @Test
    fun afterAddingTheDeleteOriginalsOfferShows() {
        val tab = filesTab()
        assertFalse(tab.offerOriginals)
        originalsResult = OriginalsResult(deleted = 1, notDeleted = listOf("b.pdf"))
        tab.add(listOf("a", "b"))
        assertTrue(tab.offerOriginals, "asked once the import is done")
        assertEquals("Delete the originals?", DELETE_ORIGINALS.title)
        assertEquals("The originals are still on the phone, unencrypted.", DELETE_ORIGINALS.body)
        assertEquals("Delete", DELETE_ORIGINALS.confirm)
        assertEquals("Keep", DELETE_ORIGINALS.dismiss)
        tab.deleteTheOriginals()
        assertFalse(tab.offerOriginals, "asked once")
        assertEquals(listOf<List<Any>>(listOf("a", "b")), originalsAsked, "exactly what this import added")
        assertEquals(
            "These could not be deleted here. Delete them in your file app: b.pdf",
            notDeletedText(assertNotNull(tab.notDeleted)),
        )
        tab.dismissNotDeleted()
        assertNull(tab.notDeleted)
    }

    @Test
    fun keepAsksNothingMoreAndAnImportThatAddedNothingDoesNotAsk() {
        val tab = filesTab()
        tab.add(listOf("a"))
        tab.keepTheOriginals()
        assertFalse(tab.offerOriginals)
        assertTrue(originalsAsked.isEmpty())
        importResult = ImportItemResult.FAILED
        tab.add(listOf("b"))
        assertFalse(tab.offerOriginals, "nothing was added, so there are no originals to delete")
    }

    @Test
    fun backOnFilesGoesToPhotos() {
        assertEquals(VaultTab.PHOTOS, backFrom(VaultTab.FILES))
        assertEquals(VaultTab.PHOTOS, backFrom(VaultTab.AUDIO))
        assertEquals(VaultTab.PHOTOS, backFrom(VaultTab.NOTES))
        assertEquals(VaultTab.PHOTOS, backFrom(VaultTab.VAULT))
        assertNull(backFrom(VaultTab.PHOTOS), "Back on Photos leaves the app")
    }

    @Test
    fun backOnRecentlyDeletedClosesTheViewerThenClearsTheSelectionThenLeaves() {
        assertEquals(DeletedBack.CLOSE_VIEWER, recentlyDeletedBack(viewerOpen = true, selecting = true))
        assertEquals(DeletedBack.CLOSE_VIEWER, recentlyDeletedBack(viewerOpen = true, selecting = false))
        assertEquals(DeletedBack.CLEAR_SELECTION, recentlyDeletedBack(viewerOpen = false, selecting = true))
        assertEquals(DeletedBack.LEAVE, recentlyDeletedBack(viewerOpen = false, selecting = false))
    }

    /** The light grid must not flash between the vault camera and the phone's, either way. */
    @Test
    fun theDarkCoverHoldsFromTheRequestUntilTheShotIsSettled() {
        val loading = com.cairnlabs.core.viewer.PageState.Loading
        assertTrue(viewerMayArrive(fromCamera = false, waitedEnough = false, first = loading), "from the grid, at once")
        assertFalse(viewerMayArrive(fromCamera = true, waitedEnough = false, first = loading), "not before its photo")
        assertTrue(viewerMayArrive(fromCamera = true, waitedEnough = true, first = loading), "a slow photo is not waited for")
        for (shown in listOf(com.cairnlabs.core.viewer.PageState.Shown("p"), com.cairnlabs.core.viewer.PageState.Video, com.cairnlabs.core.viewer.PageState.Failed, null)) {
            assertTrue(viewerMayArrive(fromCamera = true, waitedEnough = false, first = shown), "$shown")
        }
        // P22.15: a photo from the camera also waits for its upload to the graphics chip; the rest do not.
        val photo = com.cairnlabs.core.viewer.PageState.Shown("p")
        assertFalse(viewerMayArrive(fromCamera = true, waitedEnough = false, first = photo, uploaded = false), "not before its upload")
        assertTrue(viewerMayArrive(fromCamera = true, waitedEnough = true, first = photo, uploaded = false), "never longer than the wait")
        assertTrue(viewerMayArrive(fromCamera = false, waitedEnough = false, first = photo, uploaded = false), "from the grid, at once")
        assertTrue(viewerMayArrive(fromCamera = true, waitedEnough = false, first = com.cairnlabs.core.viewer.PageState.Video, uploaded = false), "a video waits for no upload")
        assertTrue(phoneCameraCover(opening = true, busy = false, cameraOpen = false, savingVideo = false), "the vault camera just closed")
        assertTrue(phoneCameraCover(opening = false, busy = true, cameraOpen = false, savingVideo = false), "the phone's camera is open")
        assertFalse(phoneCameraCover(opening = true, busy = false, cameraOpen = true, savingVideo = false), "the vault camera is still up")
        assertFalse(phoneCameraCover(opening = false, busy = true, cameraOpen = false, savingVideo = true), "the saving progress shows")
        assertFalse(phoneCameraCover(opening = false, busy = false, cameraOpen = false, savingVideo = false), "nothing is out")
    }

    /** The square thumbnail must not flash before a photo that loads quickly: that opened it in two steps. */
    @Test
    fun theViewerShowsTheThumbnailOnlyForASlowOrUnshowablePhoto() {
        assertFalse(showsStandIn(PageState.Loading, slow = false))
        assertTrue(showsStandIn(PageState.Loading, slow = true))
        assertTrue(showsStandIn(PageState.TooLarge, slow = false))
        assertTrue(showsStandIn(PageState.Failed, slow = false))
    }

    @Test
    fun otherTabsLineSkipsCurrentAndZero() =
        assertEquals(
            listOf(VaultTab.FILES to "Files 2", VaultTab.NOTES to "Notes 1"),
            otherTabsLine(mapOf(VaultTab.PHOTOS to 3, VaultTab.AUDIO to 0, VaultTab.FILES to 2, VaultTab.NOTES to 1), VaultTab.PHOTOS),
        )

    @Test
    fun otherTabsLineEmpty() = assertEquals(emptyList(), otherTabsLine(mapOf(VaultTab.PHOTOS to 1), VaultTab.PHOTOS))
}
