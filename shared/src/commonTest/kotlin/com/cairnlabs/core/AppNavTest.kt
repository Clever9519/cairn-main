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

        override fun vaultExists() = exists
        override fun isUnlocked() = unlocked
        override fun lockedShareShown() = lockedShare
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
