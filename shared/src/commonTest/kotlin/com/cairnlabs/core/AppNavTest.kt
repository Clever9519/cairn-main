package com.cairnlabs.core

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.pro.ProUnlock
import com.cairnlabs.core.protection.DecoyStatus
import com.cairnlabs.core.protection.DuressStatus
import com.cairnlabs.core.ui.FirstAction
import com.cairnlabs.core.ui.VaultGroup
import com.cairnlabs.core.ui.VaultTab
import com.cairnlabs.core.unlock.FingerprintSetup
import com.cairnlabs.core.unlock.RepairReason
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P33.7: the navigation moved out of `VaultApp.kt` into [AppNav]. These pin what Android did before the move: which
 * screen is chosen, what a lock clears, what an unlock says and asks, and where each page's Back goes.
 */
class AppNavTest {

    private class FakeHost : AppNavHost {
        var exists = false
        var unlocked = false
        var lockedShare = false
        override var hasFilePicker = true
        val lockListeners = mutableListOf<() -> Unit>()
        val handedOver = mutableListOf<UnlockedVaultV2>()
        var cutShort = false
        var downgrade: String? = null
        var pro: ProUnlock? = null
        var trialEndSeen = 0
        var proAfterUnlock = false
        var scanAfterUnlock = false
        var recordAfterUnlock = false
        var askFingerprint = false
        var guideResets = 0
        var incoming = 0
        var incomingNotice: String? = null
        override var trialEndIsCard = false
        override var startPagesElsewhere = false

        override fun vaultExists() = exists
        override fun isUnlocked() = unlocked
        override fun lockedShareShown() = lockedShare
        var area: Int? = null
        override fun openArea() = area
        override fun addLockListener(listener: () -> Unit): () -> Unit {
            lockListeners += listener
            return { lockListeners -= listener }
        }
        override fun vaultReady(vault: UnlockedVaultV2) {
            handedOver += vault
            unlocked = true
        }
        override fun nowMillis() = 1_794_657_600_000L
        override fun unlockKind() = com.cairnlabs.core.unlock.UnlockKind.PIN
        override fun takePhoneCameraCutShort() = cutShort.also { cutShort = false }
        override fun proDowngrade() = downgrade
        override fun proAtUnlock() = pro
        override fun proTrialEndSeen() {
            trialEndSeen++
        }
        override fun takeProAfterUnlock() = proAfterUnlock.also { proAfterUnlock = false }
        override fun takeScanAfterUnlock() = scanAfterUnlock.also { scanAfterUnlock = false }
        override fun takeRecordAfterUnlock() = recordAfterUnlock.also { recordAfterUnlock = false }
        override fun shouldAskFingerprintBack(vault: UnlockedVaultV2) = askFingerprint
        override fun resetGuide() {
            guideResets++
        }
        override fun incomingWaiting() = incoming > 0
        override fun incomingCount() = incoming
        override fun incomingNotice() = incomingNotice
        override fun dismissIncomingNotice() {
            incomingNotice = null
        }
        override fun newUpgradeFlow(
            v1: com.cairnlabs.core.engine.UnlockedVault,
            secret: com.cairnlabs.core.crypto.SecretBytes,
            onDone: (UnlockedVaultV2) -> Unit,
            onStopped: () -> Unit,
        ): com.cairnlabs.core.upgrade.UpgradeFlow = error("not in these tests")

        fun lock() {
            unlocked = false
            lockListeners.toList().forEach { it() }
        }
    }

    private val host = FakeHost()
    private val app = AppNav(host).also { it.attach() }

    private val vaultLazy = lazy {
        VaultCrypto.initialize()
        AppVaults.create(MemoryFileSystem())
    }
    private val vault: UnlockedVaultV2 by vaultLazy

    @AfterTest
    fun tearDown() {
        if (vaultLazy.isInitialized()) vault.close()
    }

    @Test
    fun theScreenIsChosenInTheOrderVaultAppAlwaysUsed() {
        fun screen(
            upgrading: Boolean = false, unlocked: Boolean = false, restored: Boolean = false, exists: Boolean = false,
            share: Boolean = false, repairing: Boolean = false, restoring: Boolean = false, picker: Boolean = true,
        ) = appScreen(upgrading, unlocked, restored, exists, share, repairing, restoring, picker)

        assertEquals(AppScreen.UPGRADE, screen(upgrading = true, unlocked = true, exists = true, repairing = true))
        assertEquals(AppScreen.RESTORED, screen(unlocked = true, restored = true, exists = true))
        assertEquals(AppScreen.HOME, screen(unlocked = true, exists = true, share = true, repairing = true))
        assertEquals(AppScreen.LOCKED_SHARE, screen(exists = true, share = true, repairing = true))
        assertEquals(AppScreen.REPAIR, screen(exists = true, repairing = true))
        assertEquals(AppScreen.UNLOCK, screen(exists = true, restoring = true))
        assertEquals(AppScreen.RESTORE, screen(restoring = true))
        assertEquals(AppScreen.SETUP, screen(restoring = true, picker = false), "no file picker: no restore screen")
        assertEquals(AppScreen.SETUP, screen(share = true, repairing = true), "no vault: a share or repair waits")
        // The restored page is only ever over an unlocked vault.
        assertEquals(AppScreen.SETUP, screen(restored = true))
    }

    @Test
    fun theModelFollowsTheHost() {
        assertEquals(AppScreen.SETUP, app.screen)
        app.startRestore()
        assertEquals(AppScreen.RESTORE, app.screen)
        app.restoreCancelled()
        host.exists = true
        assertEquals(AppScreen.UNLOCK, app.screen)
        app.repair(RepairReason.FORGOT)
        assertEquals(AppScreen.REPAIR, app.screen)
        app.repairCancelled()
        host.lockedShare = true
        assertEquals(AppScreen.LOCKED_SHARE, app.screen)
        host.lockedShare = false
        app.unlocked(vault, biometricOff = false)
        assertEquals(AppScreen.HOME, app.screen)
        host.lock()
        assertEquals(AppScreen.UNLOCK, app.screen)
    }

    @Test
    fun aLockClearsEverythingInOneGo() {
        host.exists = true
        host.pro = ProUnlock(lastDay = true, trialEnded = true)
        host.downgrade = "Decoy kept"
        host.askFingerprint = true
        app.unlocked(vault, biometricOff = false)
        app.created(setOf(com.cairnlabs.core.setup.KeepPick.entries.first()))
        app.home.openGroup(VaultGroup.BACKUP)
        app.openPage(Page.AUTO_BACKUP)
        app.home.firstAction = FirstAction.SCAN
        app.home.restored = com.cairnlabs.core.ui.restoredSummary(vault, skipped = 0)
        app.notice = "something"
        app.repaired(RepairReason.DAMAGED, RepairResultV2(vault, emptyList(), emptyList(), rebuiltIndex = true, otherAreasMayBeLost = false))
        val lists = app.home.lists
        assertTrue(app.askTrialEnd && app.askFingerprintBack && app.decoyMayBeLost && app.proCards.showLastDay)
        val before = app.version

        host.lock()

        assertNull(app.notice)
        assertFalse(app.proCards.showLastDay || app.proCards.showOff, "Pro cards")
        assertEquals(Triple(Page.HOME, VaultTab.PHOTOS, null), Triple(app.home.page, app.home.tab, app.home.group))
        assertFalse(app.home.ready || app.home.firstShotProof)
        assertTrue(app.home.picks.isEmpty())
        assertNull(app.home.restored)
        assertNull(app.home.firstAction)
        assertNull(app.home.firstFolder)
        assertTrue(lists !== app.home.lists, "list places start again")
        assertFalse(app.decoyMayBeLost || app.askFingerprintBack || app.askTrialEnd || app.askCapturePro)
        assertTrue(app.version > before)
    }

    @Test
    fun anUnlockSaysWhatWasLostWhileLockedThenItsOwnMessageThenWhatCameIn() {
        host.exists = true
        app.notice = "A photo was deleted"
        host.cutShort = true
        vault.foldedIn = 3
        app.unlocked(vault, biometricOff = true)
        assertEquals(
            listOf("A photo was deleted", PHONE_CAMERA_CUT_SHORT, BIOMETRIC_OFF, addedWhileLockedText(3)),
            app.notice!!.split("\n"),
        )
        assertEquals(0, vault.foldedIn, "the count is said once")
        assertEquals(listOf(vault), host.handedOver)
        assertFalse(app.askFingerprintBack, "not after a fingerprint unlock")
    }

    @Test
    fun anUnlockSetsTheProCardsAndTheQuestionsDue() {
        host.exists = true
        host.pro = ProUnlock(lastDay = true, trialEnded = false)
        host.downgrade = "Line one\nLine two"
        host.proAfterUnlock = true
        app.repair(RepairReason.FORGOT)
        app.unlocked(vault, biometricOff = false)
        assertTrue(app.proCards.showLastDay)
        assertEquals(listOf("Line one", "Line two"), app.proCards.off)
        assertFalse(app.askTrialEnd)
        assertTrue(app.captureProDue, "a shortcut opened without Pro")
        assertNull(app.repairReason)
        assertNull(app.notice)
    }

    @Test
    fun theTrialEndSheetWinsOverTheShortcutsAndWaitsForTheOtherQuestions() {
        host.exists = true
        host.pro = ProUnlock(lastDay = false, trialEnded = true)
        host.proAfterUnlock = true
        host.askFingerprint = true
        app.unlocked(vault, biometricOff = false)
        assertFalse(app.askCapturePro, "the trial-end sheet says it already")
        assertTrue(app.fingerprintBackDue)
        assertFalse(app.trialEndDue, "after the lockdown question")
        app.fingerprintBackAnswered(FingerprintSetup.entries.first { it != FingerprintSetup.FAILED })
        assertNull(app.notice)
        assertTrue(app.trialEndDue)
        host.incoming = 1
        assertFalse(app.trialEndDue, "not over a waiting share")
        host.incoming = 0
        app.home.restored = com.cairnlabs.core.ui.restoredSummary(vault, skipped = 0)
        assertFalse(app.trialEndDue, "not over the restore's page")
        app.leaveRestored()
        app.trialEndAnswered()
        assertFalse(app.trialEndDue)
        assertEquals(1, host.trialEndSeen)
    }

    @Test
    fun aFailedLockdownAnswerIsSaidOnlyWhileUnlocked() {
        host.exists = true
        host.askFingerprint = true
        app.unlocked(vault, biometricOff = false)
        app.fingerprintBackAnswered(FingerprintSetup.FAILED)
        assertEquals(FINGERPRINT_NOT_ON, app.notice)
        app.notice = null
        host.unlocked = false
        app.fingerprintBackAnswered(FingerprintSetup.FAILED)
        assertNull(app.notice, "it would wait for the next unlock, which may be a decoy's")
    }

    @Test
    fun aRepairSaysWhatItDidAndMayLoseTheDecoy() {
        host.exists = true
        app.repair(RepairReason.KEY_GONE)
        app.repaired(RepairReason.KEY_GONE, RepairResultV2(vault, emptyList(), emptyList(), rebuiltIndex = true, otherAreasMayBeLost = false))
        assertTrue(app.notice!!.startsWith("Your new PIN is set. Its index was rebuilt"))
        assertTrue(app.decoyMayBeLost)
        assertNull(app.repairReason)
    }

    @Test
    fun afterSetupTheCameraComesFirstUnlessAShareIsWaiting() {
        host.exists = true
        app.created(setOf(com.cairnlabs.core.setup.KeepPick.entries.first()))
        assertEquals(1, host.guideResets)
        assertTrue(app.home.ready && app.home.firstShotProof)
        app.home.openTab(VaultTab.FILES)
        app.homeAppeared()
        assertEquals(VaultTab.PHOTOS to FirstAction.CAMERA, app.home.tab to app.home.firstAction)
        assertTrue(app.home.picks.isEmpty())
        assertTrue(app.home.ready, "until the first camera ends")
        app.firstCameraDone(FirstCameraEnd.SAVED)
        assertFalse(app.home.ready || app.home.firstShotProof)
        assertEquals(FirstCameraEnd.SAVED.note, app.notice)
        app.notice = null
        app.firstCameraDone(FirstCameraEnd.NOTHING)
        assertNull(app.notice, "once only")

        host.lock()
        app.created(emptySet())
        host.incoming = 2
        app.homeAppeared()
        assertFalse(app.home.ready)
        assertNull(app.home.firstAction)
    }

    @Test
    fun theFirstCameraSaysWhyItClosed() {
        app.created(emptySet())
        app.firstCameraDone(FirstCameraEnd.NOTHING)
        assertEquals(FirstCameraEnd.NOTHING.note, app.notice)
        assertTrue(app.home.firstShotProof, "only a saved shot shows the proof line")
    }

    @Test
    fun theScanAndRecordShortcutsOpenTheirTabsOnceUnlocked() {
        host.scanAfterUnlock = true
        app.homeAppeared()
        assertEquals(VaultTab.FILES to FirstAction.SCAN, app.home.tab to app.home.firstAction)
        host.recordAfterUnlock = true
        app.homeAppeared()
        assertEquals(VaultTab.AUDIO to FirstAction.RECORD, app.home.tab to app.home.firstAction)
        app.home.firstAction = null
        app.homeAppeared()
        assertNull(app.home.firstAction, "each is taken once")
    }

    @Test
    fun pagesGoBackWhereTheyWereOpened() {
        app.home.openGroup(VaultGroup.BACKUP)
        app.openStorage()
        app.openRecentlyDeleted(from = Page.STORAGE)
        app.leaveRecentlyDeleted()
        assertEquals(Page.STORAGE, app.home.page)
        app.leaveStorage()
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, VaultGroup.BACKUP), Triple(app.home.page, app.home.tab, app.home.group))

        app.openPage(Page.AUTO_BACKUP)
        app.openRecoveryWords(from = Page.AUTO_BACKUP)
        app.leaveRecoveryWords()
        assertEquals(Page.AUTO_BACKUP, app.home.page)
        app.home.leavePage()
        app.openRecoveryWords(from = Page.HOME)
        app.leaveRecoveryWords()
        assertEquals(Page.HOME, app.home.page)

        app.openDuress(DuressStatus.ON)
        app.changeDuress()
        assertEquals(Page.DURESS_SETUP, app.home.page)
        app.leaveDuressSetup()
        assertEquals(Page.DURESS, app.home.page)
        app.home.leavePage()
        app.openDuress(DuressStatus.OFF)
        app.leaveDuressSetup()
        assertEquals(Page.HOME, app.home.page)
        app.openDuress(DuressStatus.NEEDS_DECOY)
        assertEquals(Page.HOME, app.home.page, "no decoy: the row only says so")

        app.openDecoy(DecoyStatus.MAY_BE_LOST)
        assertEquals(Page.DECOY_FIND, app.home.page)
        app.home.leavePage()
        app.openDecoy(DecoyStatus.CANT)
        assertEquals(Page.HOME, app.home.page)
    }

    @Test
    fun theRestoredPageLeadsToItsTwoOffers() {
        host.exists = true
        host.unlocked = true
        app.home.restored = com.cairnlabs.core.ui.restoredSummary(vault, skipped = 0)
        assertEquals(AppScreen.RESTORED, app.screen)
        app.leaveRestored(group = VaultGroup.LOCK)
        assertEquals(AppScreen.HOME, app.screen)
        assertEquals(Triple(Page.HOME, VaultTab.VAULT, VaultGroup.LOCK), Triple(app.home.page, app.home.tab, app.home.group))
        app.home.restored = com.cairnlabs.core.ui.restoredSummary(vault, skipped = 0)
        app.leaveRestored(then = Page.AUTO_BACKUP)
        assertEquals(Page.AUTO_BACKUP, app.home.page)
    }

    @Test
    fun theNoticesFallBackToTheSharesOwn() {
        host.incoming = 1
        assertEquals(com.cairnlabs.core.imports.IncomingShare.setupNote(1), app.setupNotice)
        host.incoming = 0
        host.incomingNotice = "Text only"
        assertEquals("Text only", app.setupNotice)
        assertEquals("Text only", app.homeNotice)
        app.notice = "Ours"
        assertEquals("Ours", app.homeNotice)
        assertEquals("Ours", app.setupNotice)
        app.dismissHomeNotice()
        assertNull(app.homeNotice)
    }

    @Test
    fun anErasedVaultIsSaidAndSetupIsChosenAgain() {
        host.exists = true
        val before = app.version
        host.exists = false
        app.erased()
        assertEquals(ERASED, app.notice)
        assertTrue(app.version > before)
        assertEquals(AppScreen.SETUP, app.screen)
        app.setupFinished()
        assertNull(app.notice)
    }

    /** P36.4: what must be gone before anything is drawn again goes first, while the model still has its state. */
    @Test
    fun whatIsGivenToAttachRunsInsideEveryLockBeforeTheModelClears() {
        val seen = mutableListOf<String?>()
        lateinit var other: AppNav
        other = AppNav(host)
        val remove = other.attach { seen += other.notice }
        other.notice = "still here"
        host.lock()
        assertEquals(listOf<String?>("still here"), seen)
        assertNull(other.notice)
        remove()
        host.lock()
        assertEquals(1, seen.size)
    }

    /** P36.10: the pages between the first camera and Photos: once, before the note and the questions, and gone with a lock. */
    @Test
    fun theStartPagesComeAfterTheFirstCameraOnly() {
        host.unlocked = true
        app.firstCameraDone(FirstCameraEnd.NOTHING) { error("the first camera was not due") }
        app.created(emptySet())
        app.homeAppeared()
        host.proAfterUnlock = true
        app.opened(vault, null)
        app.notice = null
        val pages = com.cairnlabs.core.ui.StartPages(null, shortcut = false, price = true, openAfter = true)
        app.firstCameraDone(FirstCameraEnd.NOTHING) { pages }
        assertEquals(pages, app.home.start)
        assertNull(app.notice, "the note waits for the pages")
        assertFalse(app.captureProDue, "nothing is asked over them")
        app.home.firstAction = null
        app.startPagesDone()
        assertNull(app.home.start)
        assertEquals(com.cairnlabs.core.ui.FirstAction.OPEN_SCAN, app.home.firstAction)
        assertEquals(FirstCameraEnd.NOTHING.note, app.notice)
        assertTrue(app.captureProDue)

        app.home.start = pages
        host.lock()
        assertNull(app.home.start, "a lock ends them for good")
        app.startPagesDone()
        assertNull(app.notice, "nothing is said after the lock")
    }

    private fun shot() = com.cairnlabs.core.ui.FirstShot(
        com.cairnlabs.core.format.v2.ItemV2(
            id = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { 1 }), thumbId = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { 2 }),
            mediaType = com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO, mimeType = "", plaintextSize = 1, createdAt = 1, addedAt = 1,
        ),
        byPhoneCamera = false,
    )

    /** The proof needs a shot that is really in the vault, whatever the camera said. */
    @Test
    fun thereIsNoProofWithoutASavedShot() {
        assertNull(firstShot(vault, FirstCameraEnd.SAVED), "the vault is empty")
        val saved = vault.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(100)), null)
        assertNull(firstShot(vault, FirstCameraEnd.NOTHING))
        assertNull(firstShot(vault, null))
        val shot = firstShot(vault, FirstCameraEnd.SAVED)!!
        assertEquals(saved.id to 1, shot.item.id to shot.count)
        assertNull(proofAlone(null, FirstCameraEnd.SAVED))
        assertTrue(proofAlone(shot, FirstCameraEnd.SAVED_TO_OPEN)!!.openAfter)
    }

    /** P33.22, iPhone: camera, proof, Photos, with nothing said over Photos afterwards. */
    @Test
    fun onIphoneTheProofComesOnceAfterTheFirstSavedShot() {
        host.startPagesElsewhere = true
        host.unlocked = true
        app.created(emptySet())
        app.homeAppeared()
        assertEquals(FirstAction.CAMERA, app.home.firstAction)
        assertNull(app.home.start, "never before the shot is saved")
        app.firstCameraDone(FirstCameraEnd.SAVED) { proofAlone(shot(), FirstCameraEnd.SAVED) }
        assertEquals(listOf(com.cairnlabs.core.ui.StartStep.PROOF), app.home.start!!.steps, "no shortcut and no price page")
        assertNull(app.notice)
        // A scan's Files tab came up behind the page: Continue goes to Photos.
        app.home.openTab(VaultTab.FILES)
        app.startPagesDone()
        assertNull(app.home.start)
        assertEquals(VaultTab.PHOTOS, app.home.tab)
        assertNull(app.notice)
        assertNull(app.home.firstAction?.takeIf { it == FirstAction.OPEN_SCAN })
        app.firstCameraDone(FirstCameraEnd.SAVED) { error("the first camera was over") }
    }

    @Test
    fun onIphoneSkipOrARefusedCameraGoesStraightToPhotos() {
        host.startPagesElsewhere = true
        host.unlocked = true
        app.created(emptySet())
        app.homeAppeared()
        app.firstCameraDone(FirstCameraEnd.NOTHING) { proofAlone(null, FirstCameraEnd.NOTHING) }
        assertNull(app.home.start)
        assertNull(app.notice, "nothing more")
        assertEquals(VaultTab.PHOTOS, app.home.tab)
        assertFalse(app.home.ready)
    }

    @Test
    fun onIphoneAScanWhoseOpenWasTappedStaysOnFiles() {
        host.startPagesElsewhere = true
        host.unlocked = true
        app.created(emptySet())
        app.firstCameraDone(FirstCameraEnd.SAVED_TO_OPEN) { proofAlone(shot(), FirstCameraEnd.SAVED_TO_OPEN) }
        app.home.openTab(VaultTab.FILES)
        app.startPagesDone()
        assertEquals(VaultTab.FILES to FirstAction.OPEN_SCAN, app.home.tab to app.home.firstAction)
        assertNull(app.notice)
    }

    /** A lock on any of it ends it for good: the camera due, the camera open, the proof up. The unlock brings nothing back. */
    @Test
    fun onIphoneALockEndsTheFirstCameraAndTheProof() {
        host.startPagesElsewhere = true
        for (at in 0..2) {
            host.unlocked = true
            app.created(emptySet())
            if (at > 0) app.homeAppeared()
            if (at > 1) app.firstCameraDone(FirstCameraEnd.SAVED) { proofAlone(shot(), FirstCameraEnd.SAVED) }
            host.lock()
            assertNull(app.home.start, "at $at")
            assertFalse(app.home.ready || app.home.firstShotProof)
            assertNull(app.home.firstAction)
            // The camera closing after the lock says nothing to the next vault.
            app.firstCameraDone(FirstCameraEnd.SAVED) { error("a lock ended it") }
            app.opened(vault, null)
            app.homeAppeared()
            assertNull(app.home.start)
            assertNull(app.home.firstAction, "an unlocked vault, a decoy's too, never starts it")
            assertFalse(app.home.ready)
        }
    }

    /** Get Started's words row (P33.22): the Vault tab, once, and gone with a lock. */
    @Test
    fun theWordsPageIsAskedForOnceAndALockForgetsIt() {
        app.home.askForWords()
        assertEquals(VaultTab.VAULT to true, app.home.tab to app.home.wordsAsked)
        assertNull(app.home.group)
        host.lock()
        assertFalse(app.home.wordsAsked)
        app.home.askForWords()
        app.home.openTab(VaultTab.PHOTOS)
        assertFalse(app.home.wordsAsked)
    }

    /** P36.11: in the new look the trial's end is a card on Photos; the last day is a page that waits for the questions. */
    @Test
    fun inTheNewLookTheTrialsEndIsACardAndTheLastDayWaits() {
        host.trialEndIsCard = true
        host.pro = ProUnlock(lastDay = false, trialEnded = true)
        app.opened(vault, null)
        assertFalse(app.askTrialEnd)
        host.lock()
        host.pro = ProUnlock(lastDay = true, trialEnded = false)
        host.proAfterUnlock = true
        app.opened(vault, null)
        assertFalse(app.lastDayDue, "the shortcut's question first")
        app.captureProAnswered()
        assertTrue(app.lastDayDue)
        app.proCards.hideLastDay()
        assertFalse(app.lastDayDue)
    }

    /** P36.14: what one area said too late is said when that area opens, never in another, and never after an erase. */
    @Test
    fun aLateNoticeWaitsForItsOwnArea() {
        val otherArea = vault.area + 1
        assertFalse(app.lateNotices.showsNow(vault.area, null, "A note was not saved."))
        assertFalse(app.lateNotices.showsNow(otherArea, null, "The other vault's."))
        host.lock()
        app.opened(vault, null)
        assertEquals("A note was not saved.", app.notice)
        app.erased()
        assertNull(app.lateNotices.take(otherArea))
    }

    /** iPhone, build 19: a note, a recording or a backup lost at a lock was said in whichever vault opened next. */
    @Test
    fun whatALockLostIsNeverSaidInAnotherVault() {
        host.area = vault.area + 1
        app.sayLate(vault.area, "The backup was not saved.")
        assertNull(app.notice, "another vault is open")
        host.area = null
        app.sayLate(vault.area, "The backup was not saved.")
        assertNull(app.notice, "nor while locked: the next vault would take it")
        app.opened(vault, null)
        assertEquals("The backup was not saved.", app.notice)
        host.area = vault.area
        app.sayLate(vault.area, "Now.")
        assertEquals("Now.", app.notice, "its own vault is open")
    }

    @Test
    fun detachingStopsHearingLocks() {
        val other = AppNav(host)
        val remove = other.attach()
        other.notice = "kept"
        remove()
        host.lock()
        assertEquals("kept", other.notice)
    }
}
