package com.cairnlabs.core.pro

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.history.HistoryInbox
import com.cairnlabs.core.history.UnlockHistory
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.protection.CameraWhileLocked
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.ui.disguiseNeedsPro
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P11.3b: what happens when Pro ends (plan §6.1), row by row. */
class ProDowngradeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Tile : CameraWhileLocked.Tile {
        var on = false
        var refuses = false
        override fun isEnabled() = on
        override fun setEnabled(on: Boolean) {
            if (!refuses) this.on = on
        }
    }

    private class Shortcut : CameraWhileLocked.Shortcut {
        var added = false
        override fun isAdded() = added
        override fun add() {
            added = true
        }
        override fun remove() {
            added = false
        }
    }

    private val tile = Tile()
    private val shortcut = Shortcut()
    private val camera = CameraWhileLocked(tile, shortcut)
    private var settings = AppSettings()
    private var updates = 0
    private val proFs = MemoryFileSystem()
    private val clock = FakeProClock()
    private val model = ProModel(ProStore(proFs), clock, FakePurchaseStore())

    private fun allOn() {
        camera.set(true)
        settings = AppSettings(idleMinutes = 5, panicLock = true, unlockHistory = true, intruderPhotoAfter = 3)
    }

    /** The unlock's pass, wired as the host wires it. */
    private fun unlock(): String? = ProDowngrade.apply(
        ended = model.hasEnded(),
        settings = settings,
        updateSettings = { settings = it; updates++ },
        noticeSeen = model::turnedOffNoticeSeen,
        noticeShown = model::turnedOffNoticeShown,
    )

    private fun endTrial() {
        model.startTrial()
        clock.pass(ProRules.TRIAL_MS)
    }

    @Test
    fun aTrialNotStartedReadsAsFreeButHasNotEndedAndTurnsNothingOff() {
        allOn()
        assertEquals(ProStatus.Free, model.status.value)
        assertFalse(model.hasEnded(), "a vault older than the trial keeps its features until its first unlock")
        assertNull(unlock())
        assertTrue(camera.isOn())
        assertEquals(0, updates)
    }

    @Test
    fun duringTheTrialAndWithABoughtProNothingChanges() {
        allOn()
        model.startTrial()
        clock.pass(ProRules.TRIAL_MS - 1)
        assertNull(unlock())
        assertTrue(camera.isOn())
        assertEquals(3, settings.intruderPhotoAfter)

        ProStore(proFs).write(ProStore(proFs).read().copy(playStatus = PlayStatus.OWNED))
        clock.pass(ProRules.TRIAL_MS)
        assertFalse(model.hasEnded())
        assertNull(unlock())
        assertTrue(settings.unlockHistory)
    }

    @Test
    fun theLockedCheckAppliesTheClockWithoutAnotherCheckpoint() {
        model.startTrial()
        val written = proFs.readBytes(ProStore.PATH)
        clock.pass(ProRules.TRIAL_MS)
        assertTrue(model.hasEnded(), "the last checkpoint may be days old")
        assertContentEquals(written, proFs.readBytes(ProStore.PATH), "and nothing is written")
    }

    /** P11.3b review: a `pro` file that cannot be read never turns a feature off (it reads as a trial not started). */
    @Test
    fun aDamagedProFileAfterTheTrialTurnsNothingOff() {
        allOn()
        endTrial()
        assertTrue(model.hasEnded())
        val bytes = proFs.readBytes(ProStore.PATH)
        bytes[10] = (bytes[10].toInt() xor 1).toByte() // the CRC no longer matches
        proFs.writeDurably(ProStore.PATH, bytes)
        assertFalse(model.hasEnded())
        assertNull(unlock())
        assertTrue(camera.isOn())
        assertEquals(0, updates)
    }

    @Test
    fun aPendingPurchaseAfterTheTrialIsNotPro() {
        endTrial()
        ProStore(proFs).write(ProStore(proFs).read().copy(playStatus = PlayStatus.PENDING))
        assertTrue(model.hasEnded())
    }

    @Test
    fun photoAndHistoryAreTurnedOffAndSaidOnceAndCaptureStaysOn() {
        allOn()
        endTrial()
        val notice = unlock()
        assertEquals(
            listOf(ProDowngrade.PHOTO_OFF, ProDowngrade.HISTORY_OFF, ProDowngrade.DECOY_KEPT).joinToString("\n"),
            notice,
        )
        // P24.5 (plan F6 q. C): the shortcuts stay and ask for Pro when opened.
        assertTrue(camera.isOn())
        assertTrue(shortcut.added)
        assertFalse("Capture" in notice!!)
        // Nothing else of the settings is touched.
        assertEquals(AppSettings(idleMinutes = 5, panicLock = true), settings)
        assertTrue(ProStore(proFs).read().turnedOffSeen)

        assertNull(unlock(), "the next unlock has nothing to say")
        // Once per install: bought, turned on again, refunded.
        allOn()
        assertNull(unlock())
        assertTrue(camera.isOn(), "P24.5: never turned off")
        assertEquals(0, settings.intruderPhotoAfter)
    }

    @Test
    fun onlyWhatWasOnIsNamed() {
        settings = AppSettings(unlockHistory = true)
        endTrial()
        assertEquals(listOf(ProDowngrade.HISTORY_OFF, ProDowngrade.DECOY_KEPT).joinToString("\n"), unlock())
        assertFalse(settings.unlockHistory)
    }

    @Test
    fun withNothingOnNothingIsWrittenAndNoNoticeIsSpent() {
        endTrial()
        assertNull(unlock())
        assertEquals(0, updates)
        assertFalse(ProStore(proFs).read().turnedOffSeen)
    }

    @Test
    fun withOnlyCaptureOnTheTrialEndTurnsNothingOffAndSaysNothing() {
        // P24.5: the switch is no longer part of the downgrade.
        camera.set(true)
        endTrial()
        assertNull(unlock())
        assertTrue(camera.isOn())
        assertEquals(0, updates)
        assertFalse(ProStore(proFs).read().turnedOffSeen, "the notice is not spent")
    }

    @Test
    fun theNoticeBitSurvivesTheFileAndLaterCheckpoints() {
        allOn()
        endTrial()
        unlock()
        model.checkpoint()
        assertTrue(ProStore(proFs).read().turnedOffSeen)
        assertEquals(4, ProStore.encode(ProState(turnedOffSeen = true))[5].toInt(), "flags bit 2 (VAULT_FORMAT §17)")
        assertTrue(ProStore.decode(ProStore.encode(ProState(turnedOffSeen = true)))!!.turnedOffSeen)
    }

    @Test
    fun theDisguiseStaysAndOnlyTheAppsOwnLookCanBeChosenWithoutPro() {
        // ProDowngrade is given no disguise control at all; the page lets only the way back through.
        for (choice in Disguise.entries) {
            assertEquals(choice != Disguise.atInstall, disguiseNeedsPro(choice, allows = false), "$choice")
            assertFalse(disguiseNeedsPro(choice, allows = true))
        }
    }

    @Test
    fun everyFeatureIsGatedByTheSameStatus() {
        endTrial()
        model.checkpoint()
        for (feature in ProFeature.entries) assertFalse(model.gate.allows(feature), "$feature")
        // Unlimited items: only adding past the limit stops; nothing held is counted away.
        val allowance = ItemAllowance(model.gate) { emptyList() }
        assertEquals(LimitKind.PHOTOS.free, allowance.allowance(LimitKind.PHOTOS))
    }

    @Test
    fun historyAlreadyNotedStaysViewableAndClearable() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).use { it.lock() }
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), 1_000))
        VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { v ->
            UnlockHistory.mergeAtUnlock(v, 2_000, recordUnlock = true)
            val noted = UnlockHistory.read(v)
            settings = AppSettings(unlockHistory = true)
            endTrial()
            unlock()
            assertEquals(noted, UnlockHistory.read(v))
            assertFalse(UnlockHistory.afterUnlock(v, 3_000, settings.unlockHistory), "no new unlock is noted")
            assertEquals(noted, UnlockHistory.read(v))
            assertTrue(UnlockHistory.clear(v))
        }
    }

    /** Plan §6.1's last row: the duress PIN and the decoy are free, and no Pro change reaches them. */
    @Test
    fun noProChangeTouchesTheDecoyOrTheDuressPin() {
        val fs = MemoryFileSystem()
        val decoyPin = "58392047".encodeToByteArray()
        val duressPin = "46461739".encodeToByteArray()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { v.setUpDecoy(decoyPin, it, AppVaults.hardware) }
            v.setDuressSecret(duressPin, AppVaults.hardware)
        }
        AppSettingsStore(fs).write(AppSettings(unlockHistory = true, intruderPhotoAfter = 1))
        fun vaultFiles() = fs.allFiles().filter { it != AppSettingsStore.PATH }.associateWith { fs.readBytes(it).toList() }
        val before = vaultFiles()

        allOn()
        endTrial()
        assertNotNull(
            ProDowngrade.apply(
                ended = model.hasEnded(), settings = AppSettingsStore(fs).read(), updateSettings = AppSettingsStore(fs)::write,
                noticeSeen = model::turnedOffNoticeSeen, noticeShown = model::turnedOffNoticeShown,
            ),
        )
        model.onVaultOpened()
        assertEquals(before, vaultFiles(), "not a vault byte changed")

        var opened: UnlockedVaultV2? = null
        val flow = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), FakeUnlockPlatform(), { it() }, { it() },
            onUnlocked = { v, _ -> opened = v }, settings = { AppSettingsStore(fs).read() }, proEnded = { true },
        )
        flow.start()
        flow.submit(SecretBytes.of(duressPin))
        val v = assertNotNull(opened, "the duress PIN still opens")
        assertTrue(v.openedByDuress, "and still does its work")
        v.lock()
    }
}
