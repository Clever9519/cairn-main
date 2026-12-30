package com.cairnlabs.core

import com.cairnlabs.core.files.StarterFolder as SF
import com.cairnlabs.core.setup.KeepPick as KP
import com.cairnlabs.core.setup.KeepPicks as KPS

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.ui.SETTINGS_LABEL
import com.cairnlabs.core.ui.Tone
import com.cairnlabs.core.ui.VaultGroup
import com.cairnlabs.core.ui.VaultHeader
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.ui.WORDS_NOT_SAVED
import com.cairnlabs.core.ui.aboutRows
import com.cairnlabs.core.ui.groupValue
import com.cairnlabs.core.ui.settingsOutline
import com.cairnlabs.core.ui.vaultGroups
import com.cairnlabs.core.ui.vaultStatus
import com.cairnlabs.core.ui.vaultTabOutline
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P21.3: the five tabs, the Vault tab and its group pages, Back from each, and a lock clearing them. */
class VaultTabTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // ---- Back --------------------------------------------------------------------------------------------

    @Test
    fun backOnTheVaultTabClosesAGroupPageThenGoesToPhotos() {
        assertEquals(HomeBack.CLOSE_GROUP, homeBack(VaultTab.VAULT, groupOpen = true, searchOpen = false, inFolder = false, inAlbum = false))
        assertEquals(HomeBack.TO_PHOTOS, homeBack(VaultTab.VAULT, groupOpen = false, searchOpen = false, inFolder = false, inAlbum = false))
        // A search or an album left open on another tab waits there: the Vault tab has neither.
        assertEquals(HomeBack.TO_PHOTOS, homeBack(VaultTab.VAULT, groupOpen = false, searchOpen = true, inFolder = true, inAlbum = true))
        assertEquals(HomeBack.CLOSE_GROUP, homeBack(VaultTab.VAULT, groupOpen = true, searchOpen = true, inFolder = true, inAlbum = true))
    }

    @Test
    fun backOnPhotosClosesTheSearchThenTheAlbumThenLeavesTheApp() {
        // P22.14: a Photos selection clears first, before a search, an album or leaving.
        assertEquals(HomeBack.CLEAR_SELECTION, homeBack(VaultTab.PHOTOS, false, searchOpen = true, inFolder = false, inAlbum = true, selecting = true))
        assertEquals(HomeBack.CLEAR_SELECTION, homeBack(VaultTab.PHOTOS, false, searchOpen = false, inFolder = false, inAlbum = false, selecting = true))
        assertEquals(HomeBack.LEAVE, homeBack(VaultTab.PHOTOS, false, searchOpen = false, inFolder = false, inAlbum = false, selecting = false))
        assertEquals(HomeBack.CLOSE_SEARCH, homeBack(VaultTab.PHOTOS, false, searchOpen = true, inFolder = false, inAlbum = true))
        assertEquals(HomeBack.CLOSE_ALBUM, homeBack(VaultTab.PHOTOS, false, searchOpen = false, inFolder = false, inAlbum = true))
        assertEquals(HomeBack.LEAVE, homeBack(VaultTab.PHOTOS, false, searchOpen = false, inFolder = false, inAlbum = false))
        // A folder is the Files tab's.
        assertEquals(HomeBack.LEAVE, homeBack(VaultTab.PHOTOS, false, searchOpen = false, inFolder = true, inAlbum = false))
    }

    @Test
    fun backOnFilesClosesTheSearchThenTheFolderThenGoesToPhotos() {
        assertEquals(HomeBack.CLOSE_SEARCH, homeBack(VaultTab.FILES, false, searchOpen = true, inFolder = true, inAlbum = false))
        assertEquals(HomeBack.CLOSE_FOLDER, homeBack(VaultTab.FILES, false, searchOpen = false, inFolder = true, inAlbum = false))
        assertEquals(HomeBack.TO_PHOTOS, homeBack(VaultTab.FILES, false, searchOpen = false, inFolder = false, inAlbum = true))
    }

    @Test
    fun backOnAudioAndNotesClosesTheSearchThenGoesToPhotos() {
        for (tab in listOf(VaultTab.AUDIO, VaultTab.NOTES)) {
            assertEquals(HomeBack.CLOSE_SEARCH, homeBack(tab, false, searchOpen = true, inFolder = false, inAlbum = false), tab.name)
            assertEquals(HomeBack.TO_PHOTOS, homeBack(tab, false, searchOpen = false, inFolder = true, inAlbum = true), tab.name)
        }
    }

    @Test
    fun onlyPhotosEverLeavesTheApp() {
        for (tab in VaultTab.entries) for (group in listOf(true, false)) for (search in listOf(true, false)) for (folder in listOf(true, false)) for (album in listOf(true, false)) {
            val back = homeBack(tab, group, search, folder, album)
            if (back == HomeBack.LEAVE) assertEquals(VaultTab.PHOTOS, tab)
            // The FEEDBACK fix (2026-11-17): Back where Settings were never closes the app.
            if (tab == VaultTab.VAULT) assertTrue(back == HomeBack.CLOSE_GROUP || back == HomeBack.TO_PHOTOS)
        }
        assertEquals(VaultTab.PHOTOS, backFrom(VaultTab.VAULT))
    }

    /** Back, step by step, from a Vault group page: the Vault tab, then Photos, then out. */
    @Test
    fun backWalksFromAGroupPageToTheTabToPhotosToOut() {
        val nav = HomeNav()
        nav.openGroup(VaultGroup.PRIVACY)
        val steps = mutableListOf<HomeBack>()
        while (true) {
            val back = homeBack(nav.tab, nav.group != null, searchOpen = false, inFolder = false, inAlbum = false)
            steps += back
            when (back) {
                HomeBack.CLOSE_GROUP -> nav.group = null
                HomeBack.TO_PHOTOS -> nav.openTab(VaultTab.PHOTOS)
                else -> break
            }
        }
        assertEquals(listOf(HomeBack.CLOSE_GROUP, HomeBack.TO_PHOTOS, HomeBack.LEAVE), steps)
    }

    @Test
    fun everyVaultPageGoesBackToTheGroupPageItWasOpenedFrom() {
        for (group in VaultGroup.entries) for (page in Page.entries - Page.HOME) {
            val nav = HomeNav()
            nav.openGroup(group)
            nav.page = page
            nav.leavePage()
            assertEquals(Triple(Page.HOME, VaultTab.VAULT, group), Triple(nav.page, nav.tab, nav.group), "$group $page")
        }
        // Storage is opened from the tab itself, with no group page: Back is the tab.
        val nav = HomeNav()
        nav.openTab(VaultTab.VAULT)
        nav.page = Page.STORAGE
        nav.leavePage()
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, null), Triple(nav.page, nav.tab, nav.group))
    }

    @Test
    fun aPageOpenedFromPhotosGoesBackToPhotos() {
        for (page in listOf(Page.STORAGE, Page.RECENTLY_DELETED, Page.AUTO_BACKUP, Page.RECOVERY_WORDS)) {
            val nav = HomeNav()
            nav.page = page
            nav.leavePage()
            assertEquals(Page.HOME to VaultTab.PHOTOS, nav.page to nav.tab, page.name)
        }
    }

    @Test
    fun theFirstCameraAfterSetupGoesWithALock() {
        // P31.9: due once after setup made the vault; the camera ending or a lock ends it, from any tab or page.
        val nav = HomeNav()
        assertFalse(nav.ready)
        nav.ready = true
        nav.locked()
        assertFalse(nav.ready)
        nav.ready = true
        nav.openGroup(VaultGroup.LOCK)
        nav.page = Page.CHANGE_SECRET
        nav.locked()
        assertFalse(nav.ready)
        assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, null), Triple(nav.page, nav.tab, nav.group))
    }

    @Test
    fun setupsPicksGoWithALock() {
        // P24.2: the picks are held for the Ready screen in memory only, and a lock drops them.
        val nav = HomeNav()
        assertTrue(nav.picks.isEmpty())
        nav.picks = setOf(com.cairnlabs.core.setup.KeepPick.IDS)
        nav.locked()
        assertTrue(nav.picks.isEmpty())
    }

    @Test
    fun keepPicksFolderListAndFirstPick() {
        assertEquals(setOf(KP.PHOTOS), KPS.DEFAULT)
        assertEquals(listOf(SF.IDS, SF.HEALTH), KPS.folders(emptySet()))
        assertEquals(listOf(SF.IDS, SF.HEALTH), KPS.folders(setOf(KP.PHOTOS, KP.NOTES)))
        assertEquals(listOf(SF.HEALTH, SF.WORK), KPS.folders(setOf(KP.WORK, KP.HEALTH, KP.PHOTOS)))
        assertEquals(KP.PHOTOS, KPS.first(emptySet()))
        assertEquals(KP.HEALTH, KPS.first(setOf(KP.NOTES, KP.HEALTH)))
        assertEquals(
            listOf("Private photos & videos", "IDs & cards", "Health records", "Money & tax", "Work & study", "Notes & voice"),
            KP.entries.map { it.title },
        )
        // A paper kind's tile and its folder carry the same name.
        for (pick in KP.entries) pick.folder?.let { assertEquals(it.folderName, pick.title) }
        // P26.2: no page asks, so a new vault starts with the usual pair.
        assertEquals(listOf("IDs & cards", "Health records"), KPS.folders(KPS.DEFAULT).map { it.folderName })
    }

    @Test
    fun leavingTheVaultTabClosesItsGroupPage() {
        val nav = HomeNav()
        nav.openGroup(VaultGroup.CAMERA)
        nav.openTab(VaultTab.NOTES)
        assertNull(nav.group)
        nav.openTab(VaultTab.VAULT)
        assertNull(nav.group, "coming back shows the tab, not the old group page")
        nav.group = VaultGroup.LOCK
        nav.openTab(VaultTab.VAULT)
        assertEquals(VaultGroup.LOCK, nav.group)
    }

    // ---- The lock ----------------------------------------------------------------------------------------

    /** DESIGN principle 3: a lock from any tab, group page or page leaves Photos with nothing over it, in one step. */
    @Test
    fun aLockFromAnyTabOrVaultPageClearsTheStack() {
        for (tab in VaultTab.entries) for (group in VaultGroup.entries + listOf<VaultGroup?>(null)) for (page in Page.entries) {
            val nav = HomeNav()
            if (group != null) nav.openGroup(group) else nav.openTab(tab)
            if (group == null) nav.openTab(tab)
            nav.page = page
            nav.locked()
            assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, null), Triple(nav.page, nav.tab, nav.group), "$tab $group $page")
        }
    }

    @Test
    fun theUpgradesFingerprintButtonOpensUnlockAndLock() {
        val nav = HomeNav()
        nav.page = Page.STORAGE
        nav.openGroup(VaultGroup.LOCK)
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, VaultGroup.LOCK), Triple(nav.page, nav.tab, nav.group))
    }

    // ---- The tab's rows ----------------------------------------------------------------------------------

    @Test
    fun theVaultTabListsTheEightGroupsInOrder() {
        assertEquals(
            listOf("Backup and recovery", "Unlock and lock", "Disguise and decoy", "Camera", "Smart search", "Storage", "About security", "Help and privacy"),
            vaultGroups(backup = true, storage = true, privacy = true).map { it.title },
        )
        assertEquals(listOf(VaultGroup.LOCK, VaultGroup.CAMERA, VaultGroup.SMART, VaultGroup.ABOUT, VaultGroup.HELP), vaultGroups(backup = false, storage = false, privacy = false))
        // P26.4 (H9): the shield is the status card's alone; the Backup group is a cloud and Unlock a key.
        assertEquals(VaultTab.VAULT, VaultTab.entries.last())
        assertEquals("Vault", VaultTab.VAULT.label)
    }

    @Test
    fun theVaultTabHasNoSearchCount() {
        val counts = ItemSearch.counts(emptyList(), ItemSearch.terms("red")) { "" }
        assertFalse(VaultTab.VAULT in counts)
        assertEquals(listOf(VaultTab.PHOTOS, VaultTab.AUDIO, VaultTab.FILES, VaultTab.NOTES), counts.keys.toList())
    }

    @Test
    fun aboutSecurityStatesTheAppsOwnRules() {
        val rows = aboutRows(null).associate { it.first to it.second }
        assertEquals("XChaCha20-Poly1305", rows["Encryption"])
        assertEquals("Argon2id", rows["Key from your pattern or PIN"])
        assertEquals("None", rows["Account"])
        assertEquals("None", rows["Ads and analytics"])
        // P26.1 (M14): the Offline Vault row says it; there is no second "Internet" row.
        assertFalse("Internet" in rows)
    }

    @Test
    fun aGroupsValueReadsOnlyTheInstallAndTheAreasOwnWords() {
        val saved = VaultHeader(items = 3, lastBackup = "Never backed up", autoBackup = null, wordsSaved = true)
        assertEquals(null to Tone.NEUTRAL, groupValue(VaultGroup.BACKUP, saved, AppSettings(), cameraWhileLocked = null))
        assertEquals("Recovery words not saved" to Tone.WARN, groupValue(VaultGroup.BACKUP, saved.copy(wordsSaved = false), AppSettings(), null))
        // P32.16: whole words, under the title.
        assertEquals("Locks after 2 min" to Tone.NEUTRAL, groupValue(VaultGroup.LOCK, saved, AppSettings(), null))
        assertEquals("PIN, locks after 2 min" to Tone.NEUTRAL, groupValue(VaultGroup.LOCK, saved, AppSettings(), null, UnlockKind.PIN))
        assertEquals("Pattern, locks after 5 min" to Tone.NEUTRAL, groupValue(VaultGroup.LOCK, saved, AppSettings(idleMinutes = 5), null, UnlockKind.PATTERN))
        assertEquals("Works without unlocking" to Tone.NEUTRAL, groupValue(VaultGroup.CAMERA, saved, AppSettings(), true))
        assertEquals(null to Tone.NEUTRAL, groupValue(VaultGroup.CAMERA, saved, AppSettings(), false))
        // Privacy never says whether a decoy is set up: that would tell a decoy from its parent.
        assertEquals(null to Tone.NEUTRAL, groupValue(VaultGroup.PRIVACY, saved, AppSettings(), true))
    }

    // ---- Rule 5: a decoy gets the same rows ----------------------------------------------------------------

    private val decoyPin = "58392047".encodeToByteArray()
    private val now = 1_800_000_000_000L

    private fun headerOf(v: UnlockedVaultV2) = VaultHeader(
        items = v.items.size,
        lastBackup = BackupReminder.lastBackupText(v.manifest.lastBackupAt, now),
        autoBackup = null,
        wordsSaved = v.wordsSaved,
    )

    /** The tab and every group page, as VaultApp draws them for this area, the host's inputs fixed. */
    private fun shownIn(v: UnlockedVaultV2): List<String> {
        val coercion = ProtectionModel.of(v.manifest)
        val groups = vaultGroups(backup = true, storage = true, privacy = true)
        return vaultTabOutline(headerOf(v), groups, backUpNow = true) +
            settingsOutline(fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true, coercion = coercion)
    }

    @Test
    fun aDecoyGetsTheSameVaultRowsAsAFirstVaultAndItsParent() {
        val first = AppVaults.create(MemoryFileSystem()).use { shownIn(it) }
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        val decoy = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { shownIn(it) }
        val parent = VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { shownIn(it) }
        assertEquals(first, decoy, "a decoy's Vault tab is a first vault's, row for row")
        assertEquals(first, parent, "and its parent's")
        assertTrue(SETTINGS_LABEL in first)
        // "Appearance" is Ember's own row (P36.8); it reads the phone alone.
        for (group in VaultGroup.entries - VaultGroup.APPEARANCE) assertTrue(group.title in first, group.title)
    }

    @Test
    fun theHeaderReadsTheOpenAreaButTheRowsStayTheSame() {
        val groups = vaultGroups(backup = true, storage = true, privacy = true)
        val fresh = VaultHeader(items = 0, lastBackup = "Never backed up", autoBackup = null, wordsSaved = true)
        val busy = VaultHeader(items = 412, lastBackup = "Last backup yesterday", autoBackup = "Google Drive · Daily · Done", wordsSaved = false)
        val done = VaultHeader(items = 412, lastBackup = "Last backup 2 h ago", autoBackup = "Google Drive · Daily · Done", wordsSaved = true, backedUp = true)
        // P26.8 review: switched on but never finished is not "backed up".
        val waiting = VaultHeader(items = 412, lastBackup = "Never backed up", autoBackup = "Google Drive · Daily", wordsSaved = true)
        val a = vaultTabOutline(fresh, groups, backUpNow = true)
        val b = vaultTabOutline(busy, groups, backUpNow = true)
        val c = vaultTabOutline(done, groups, backUpNow = true)
        // P26.4 (C2): one status card by the worst state; the words come before backups.
        assertTrue("One step left" in a && "Set up backups" in a, "words saved, no backup")
        assertTrue("Not protected if you lose this phone" in b && "Save recovery words" in b, "an area whose own words are not saved says so")
        assertFalse("Set up backups" in b, "backups wait for the words")
        assertTrue("Everything is sealed and backed up" in c && "Last backup 2 h ago" in c)
        assertFalse("Set up backups" in c || "Save recovery words" in c, "nothing left to do")
        assertEquals("Everything is sealed and backed up", vaultStatus(done).headline)
        assertTrue(vaultStatus(done).sealed && !vaultStatus(busy).sealed && !vaultStatus(fresh).sealed, "only the all-good state wears the shield")
        assertEquals("Waiting for the first backup", vaultStatus(waiting).headline)
        assertFalse(vaultStatus(waiting).sealed, "a backup that never finished is not sealed and backed up")
        assertFalse("1 of 2 done" in vaultStatus(busy).sub, "no step is done while the words wait")
        assertEquals(a.dropWhile { it != SETTINGS_LABEL }, b.dropWhile { it != SETTINGS_LABEL }, "the same rows under the header")
        assertEquals(a.dropWhile { it != SETTINGS_LABEL }, c.dropWhile { it != SETTINGS_LABEL })
    }
}
