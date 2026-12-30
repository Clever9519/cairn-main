package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.drive.DriveBackupsAccess
import com.cairnlabs.core.backup.drive.DriveBackupsProblem
import com.cairnlabs.core.backup.drive.DriveSetSummary
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.SecretCheck
import com.cairnlabs.core.unlock.SecretGate
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The check as the app makes it, over a test vault. [busy]: the phone's key store does not answer that often. */
internal class TestSecretCheck(private val disk: VaultFileSystem, private val worker: (() -> Unit) -> Unit = { it() }) {
    val phone = FakeUnlockPlatform()
    var busy = 0
    private val platform = object : UnlockPlatform by phone {
        override fun existingDeviceKey(): HardwareSecret = if (busy-- > 0) throw HardwareSecretTemporarilyUnavailableException() else TestVaultsV2.hardware
    }

    fun of(vault: UnlockedVaultV2) = SecretCheck(VaultStoreV2(disk), UnlockKindStore(disk), platform, vault, worker, { it() }, onDamaged = {})
    fun failures() = (VaultStoreV2(disk).readAttempts() as AttemptsState.Known).failedAttempts

    companion object {
        fun SecretCheck.enter(secret: ByteArray) = submitCurrent(SecretBytes.of(secret))
    }
}

/** Owner 2026-12-27: deleting a backup from Google Drive asks for the PIN or pattern, last, just before the delete. */
class DeleteAskTest {
    private lateinit var c: CloudVault
    private lateinit var check: TestSecretCheck
    private val jobs = ArrayDeque<() -> Unit>()
    private var held = false

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        c = CloudVault()
        check = TestSecretCheck(c.disk) { if (held) jobs.addLast(it) else it() }
    }

    @AfterTest
    fun tearDown() { if (!c.vault.isLocked) c.vault.lock() }

    private fun runJobs() { while (jobs.isNotEmpty()) jobs.removeFirst()() }
    private fun SecretCheck.enter(secret: ByteArray) = with(TestSecretCheck) { enter(secret) }

    private var canAsk = true
    private var askedDrive = 0
    private var sets = mutableListOf("aa", "bb")
    private var gone = mutableListOf<String>()

    private inner class Platform : AutoBackupPlatform {
        override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
        override fun probe(folder: PickedFolder) = true
        override fun release(treeUri: String) = Unit
        override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(null)
        override fun revokeDrive(account: String) = Unit
        override fun schedule(state: AutoBackupState) = Unit
        override fun runNow(kind: DestinationKind) = Unit
        override fun cancel(kind: DestinationKind) = Unit
        override fun cancelAll() = Unit
        override fun askNotifications() = Unit
        override fun now() = c.ms
        override fun newSecretCheck(vault: UnlockedVaultV2) = if (canAsk) check.of(vault) else null
        override fun beforeDriveDelete(vault: UnlockedVaultV2, mark: () -> Unit, then: (DriveDeleteAnswer) -> Unit) {
            askedDrive++
            mark()
            then(DriveDeleteAnswer.Marked)
        }
        override fun driveBackups(account: String) = object : DriveBackupsAccess {
            override fun list() = sets.map { DriveSetSummary(it, "id-$it", 1, 100) }
            override fun delete(hex: String) { gone.add(hex); sets.remove(hex) }
        }
    }

    private fun model(on: Boolean = true) =
        AutoBackupModel(c.vault, c.sets, c.states, Platform(), worker = { it() }, main = { it() }, cloudItems = on).also { it.refresh() }

    private fun deleting() = c.states.read().drive?.deleting == true

    @Test
    fun turnOffWithTheTickAsksLastAndDeletesOnlyAfterTheRightOne() {
        UnlockKindStore(c.disk).write(UnlockKind.PIN)
        val m = model()
        m.turnDriveOff(deleteFromDrive = true)
        val pad = assertNotNull(m.deleteAsk.ask)
        assertEquals(UnlockKind.PIN, pad.currentPad)
        assertFalse(m.busy || deleting() || askedDrive > 0, "nothing has begun, and nothing was asked of Drive")

        pad.enter(TestVaultsV2.otherPin)
        assertTrue(pad.wrong)
        assertEquals(1, check.failures(), "counted as on the unlock screen")
        assertEquals(0, askedDrive)
        pad.enter(TestVaultsV2.pin)
        assertNull(m.deleteAsk.ask)
        assertTrue(deleting())
        assertEquals(1, askedDrive)
        pad.enter(TestVaultsV2.pin)
        assertEquals(1, askedDrive, "once")
    }

    @Test
    fun backChangesNothingAlsoWhileItIsBeingChecked() {
        val m = model()
        m.turnDriveOff(deleteFromDrive = true)
        m.deleteAsk.cancel()
        assertNull(m.deleteAsk.ask)
        assertFalse(m.busy || deleting())

        held = true
        m.turnDriveOff(deleteFromDrive = true)
        val pad = m.deleteAsk.ask!!
        pad.enter(TestVaultsV2.pin)
        assertTrue(pad.checking)
        m.deleteAsk.cancel()
        runJobs()
        assertFalse(deleting(), "the right one came too late")

        // A lock ends it in the same way.
        m.turnDriveOff(deleteFromDrive = true)
        m.deleteAsk.ask!!.enter(TestVaultsV2.pin)
        c.vault.lock()
        m.locked()
        runJobs()
        assertNull(m.deleteAsk.ask)
        assertFalse(deleting() || askedDrive > 0)
    }

    @Test
    fun aLockAloneStopsItToo() {
        held = true
        val m = model()
        m.turnDriveOff(deleteFromDrive = true)
        m.deleteAsk.ask!!.enter(TestVaultsV2.pin)
        jobs.removeFirst()() // the counter
        jobs.removeFirst().let { it(); }
        assertTrue(deleting())
        c.states.update { it.copy(drive = it.drive!!.copy(deleting = false)) }
        // The same, with the vault locked before the answer is back.
        val n = model()
        n.turnDriveOff(deleteFromDrive = true)
        n.deleteAsk.ask!!.enter(TestVaultsV2.pin)
        c.vault.lock()
        runJobs()
        assertFalse(deleting())
    }

    /** "Remove the old backup?" deletes on Drive as well. */
    @Test
    fun theBackupFromBeforeARestoreAsksTooAndNeverGoesWithItemsInIt() {
        val account = c.states.read().drive!!.account
        fun removing() = c.states.read().oldDriveSet!!.removing
        fun shown(on: Boolean = true): AutoBackupModel {
            c.states.update { it.copy(oldDriveSet = OldDriveSet(account, "aa"), drive = it.drive!!.copy(lastProblem = Problem.FULL)) }
            return model(on).also { assertTrue(it.canRemoveOldBackup) }
        }
        val m = shown()
        m.removeOldBackup()
        val pad = assertNotNull(m.deleteAsk.ask)
        assertFalse(removing())
        pad.enter(TestVaultsV2.pin)
        assertTrue(removing())

        canAsk = false
        val n = shown()
        n.removeOldBackup()
        assertNotNull(n.message)
        assertFalse(removing())

        canAsk = true
        c.send(c.add())
        c.states.update { it.copy(oldDriveSet = OldDriveSet(account, c.vault.manifest.backupOnly.single().setId.toHex()), drive = it.drive!!.copy(lastProblem = Problem.FULL)) }
        val held = model()
        held.removeOldBackup()
        assertNull(held.deleteAsk.ask)
        assertEquals("Some items are only in the old backup, so it can't be removed yet.", held.message)
        assertFalse(removing())

        val old = shown(on = false)
        old.removeOldBackup()
        assertTrue(removing(), "as ever with the switch off")
    }

    @Test
    fun itIsNotAskedWhereNothingIsDeletedOrTheSwitchIsOff() {
        val m = model()
        m.turnDriveOff(deleteFromDrive = false)
        assertNull(m.deleteAsk.ask)
        assertNull(c.states.read().drive)

        c.sets.startSet(c.vault)
        c.driveOn()
        val old = model(on = false)
        old.turnDriveOff(deleteFromDrive = true)
        assertNull(old.deleteAsk.ask)
        assertTrue(deleting(), "as ever")
    }

    /** What is only there comes before it, and the pattern is not asked for when that is the end of it. */
    @Test
    fun theQuestionAboutWhatIsOnlyThereComesFirst() {
        val item = c.add()
        c.send(item)
        val m = model()
        m.turnDriveOff(deleteFromDrive = true)
        assertIs<CloudQuestion.Deleting>(m.cloudQuestion)
        assertNull(m.deleteAsk.ask)
        m.leaveQuestion()
        c.bringBack(item)
        m.turnDriveOff(deleteFromDrive = true)
        assertNull(m.cloudQuestion)
        // Something is only there by the time the right one is in: it is looked at again.
        c.send(item)
        m.deleteAsk.ask!!.enter(TestVaultsV2.pin)
        assertIs<CloudQuestion.Deleting>(m.cloudQuestion)
        assertEquals(0, askedDrive)
        assertNull(m.deleteAsk.ask)
    }

    @Test
    fun whereItCannotBeAskedNothingIsDeleted() {
        canAsk = false
        val m = model()
        m.turnDriveOff(deleteFromDrive = true)
        assertNotNull(m.message)
        assertFalse(m.busy || deleting() || askedDrive > 0)
        val page = m.driveBackups()!!
        page.load()
        page.delete("aa")
        assertEquals(DriveBackupsProblem.FAILED, page.problem)
        assertTrue(gone.isEmpty())
    }

    /** The page "Backups on Google Drive": the same, after its own questions. */
    @Test
    fun theOtherBackupsAskToo() {
        val own = c.sets.setIdHex()!!
        sets.add(own)
        val page = model().driveBackups()!!
        page.load()
        page.delete("aa")
        val pad = assertNotNull(page.deleteAsk.ask)
        assertTrue(gone.isEmpty() && !page.busy)
        pad.enter(TestVaultsV2.otherPin)
        assertTrue(pad.wrong && gone.isEmpty())
        page.deleteAsk.cancel()
        assertTrue(gone.isEmpty())

        page.deleteAllOthers()
        page.deleteAsk.ask!!.enter(TestVaultsV2.pin)
        assertEquals(listOf("aa", "bb"), gone)
        assertEquals(listOf(own), page.rows.map { it.summary.hex })
        page.deleteAllOthers()
        assertNull(page.deleteAsk.ask, "nothing is left to delete")
        page.delete(own)
        assertNull(page.deleteAsk.ask, "never this vault's own")

        // The page is gone: a right one that is still on its way does nothing.
        sets.add("cc")
        page.load()
        held = true
        page.delete("cc")
        page.deleteAsk.ask!!.enter(TestVaultsV2.pin)
        page.dispose()
        runJobs()
        assertTrue("cc" in sets)
    }

    @Test
    fun withTheSwitchOffTheOtherBackupsGoAtOnce() {
        val page = model(on = false).driveBackups()!!
        page.load()
        page.delete("aa")
        assertNull(page.deleteAsk.ask)
        assertEquals(listOf("aa"), gone)
    }

    /** The rules of the unlock screen: a delay is kept, a phone that is busy is no guess, and a decoy's own does not pass. */
    @Test
    fun theCheckCountsAndWaitsAsTheUnlockScreen() {
        TestVaultsV2.otherPhrase().use { p -> c.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        var right = 0
        val gate = SecretGate(on = true) { check.of(c.vault) }
        assertTrue(gate.before { right++ })
        val pad = gate.ask!!
        assertEquals(UnlockKind.PATTERN, pad.currentPad, "nothing says which")
        pad.switchCurrentPad()
        assertEquals(UnlockKind.PIN, pad.currentPad)
        check.busy = 1
        pad.enter(TestVaultsV2.pin)
        assertTrue(pad.tryAgain && !pad.wrong)
        assertEquals(0, check.failures())
        var tries = 0
        while (pad.remainingMs() == 0L) { pad.enter(TestVaultsV2.otherPin); tries++ }
        assertEquals(tries.toLong(), check.failures())
        assertEquals(tries.toLong(), pad.failedAttempts)
        pad.enter(TestVaultsV2.pin)
        assertEquals(0, right, "not while the delay runs, not even the right one")
        // Another page asks: the delay is there from the start.
        gate.before { right++ }
        val next = gate.ask!!
        assertTrue(next !== pad && next.remainingMs() > 0)
        check.phone.lockoutClock.sinceBoot += next.remainingMs()
        next.enter(TestVaultsV2.pin)
        assertEquals(1, right)
        assertNull(gate.ask)
    }
}
