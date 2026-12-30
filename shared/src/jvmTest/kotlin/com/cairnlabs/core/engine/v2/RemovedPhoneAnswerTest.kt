package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDeleteAnswer
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.PickedFolder
import com.cairnlabs.core.backup.auto.RemovedPhoneQuestion
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.InTheWay
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 4 of cloud storage, as the page meets it: [AutoBackupModel.removedPhone] and its three answers, with the app's own [DeviceSync] below. The switch for cloud items off and on. */
class RemovedPhoneAnswerTest {

    private val drives = linkedMapOf(FIRST to TestDrive(), SECOND to TestDrive())
    private val first get() = drives.getValue(FIRST)
    private val second get() = drives.getValue(SECOND)
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean) {
        val disk = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        lateinit var vault: UnlockedVaultV2
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(BackupSetStore(noBackup), clock = now, driveNow = { states.read().drive?.deleting == false })
        var view: DriveSyncView? = null
        val sync = newSync()
        fun newSync() = DeviceSync(
            sets, states, { account, _, _ -> drives.getValue(account) }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now,
            onView = { _, v -> view = v }, lists = LockedLists(noBackup), cloudItems = cloud, smallFiles = 0L,
        )

        val me get() = vault.manifest.sync!!.deviceId
        val ids get() = vault.manifest.items.map { it.id }.toSet()
        val account get() = states.read().drive?.account

        fun run(): VaultSyncOutcome? { ms += 1000; return sync.run(vault) }

        fun add(): ObjectId {
            ms += 1000
            return vault.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 4000, height = 3000, originalName = "$name.jpg"),
                TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300, seeds),
            ).id
        }

        fun begins(): Phone {
            vault = TestVaultsV2.create(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
            repeat(5) { add() }
            states.update { it.copy(drive = DriveDestinationState(FIRST, qualityAsked = true)) }
            sets.startSet(vault)
            assertIs<VaultSyncOutcome.Synced>(run())
            return this
        }

        fun joins(setId: ObjectId): Phone {
            ms += 1000
            vault = TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(first, setId, p)).use { source ->
                    VaultStoreV2(disk).joinFromSet(first, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice(name, SyncDevice.ANDROID, 0, 0), replace = false, now = now).first
                }
            }
            vault.syncClock = now
            states.write(AutoBackupState(drive = DriveDestinationState(FIRST, qualityAsked = true), sharesSet = true))
            sets.afterUnlock(vault)
            sets.holdJoinedSet(vault, states)
            assertIs<VaultSyncOutcome.Synced>(run())
            return this
        }

        fun goesTo(to: String) {
            vault.forgetWhatDriveHolds()
            states.update { it.copy(drive = DriveDestinationState(to, qualityAsked = true)) }
            run()
        }

        fun unlocksAgain() {
            sets.sealAtLock(vault).let { task -> vault.lock(); task?.invoke() }
            sets.locked(vault)
            vault = TestVaultsV2.open(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
        }
    }

    private var signsInAs = SECOND
    private val gaveBack = mutableListOf<String>()
    private var jobs = 0

    private fun model(p: Phone, sync: DeviceSync = p.sync, alone: Boolean = false) = AutoBackupModel(
        p.vault, p.sets, p.states,
        object : AutoBackupPlatform {
            override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
            override fun probe(folder: PickedFolder) = true
            override fun release(treeUri: String) = Unit
            override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) = onResult(signsInAs)
            override fun revokeDrive(account: String) { gaveBack += account }
            override fun onlyPhoneInSet(account: String) = alone
            override fun schedule(state: AutoBackupState) = Unit
            override fun runNow(kind: DestinationKind) { jobs++ }
            override fun cancel(kind: DestinationKind) = Unit
            override fun cancelAll() = Unit
            override fun askNotifications() = Unit
            override fun now() = ms
            override fun syncThen(vault: UnlockedVaultV2, then: () -> Unit) { ms += 1000; sync.run(vault); then() }
            override fun removedHere(vault: UnlockedVaultV2, account: String) = sync.removedHere(vault, account)
            override fun answerRemoved(vault: UnlockedVaultV2, account: String, target: ObjectId, share: Boolean, then: (Boolean) -> Unit) {
                ms += 1000
                then(runCatching { sync.answerRemoved(vault, account, target, share) }.getOrDefault(false))
            }
        },
        worker = { it() }, main = { it() }, cloudItems = p.cloud,
    )

    /** A and B share the first account; A removed B there. B is on the second account by now if [bThere], and does not know of it. */
    private fun removed(cloud: Boolean, bThere: Boolean = true): Pair<Phone, Phone> {
        drives.values.forEach { it.files.clear(); it.before = { _, _ -> } }
        gaveBack.clear()
        jobs = 0
        signsInAs = SECOND
        val a = Phone("A", cloud).begins()
        val b = Phone("Galaxy A52", cloud).joins(a.vault.activeSync!!.setId)
        a.run()
        if (bThere) b.goesTo(SECOND)
        a.sync.removeDevice(a.vault, b.me, a.vault.manifest.sync!!.seenFrom(b.me))
        return a to b
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        for (cloud in listOf(false, true)) try { test(cloud) } catch (e: AssertionError) { throw AssertionError("cloud items $cloud: ${e.message}", e) }
    }

    private fun assertBacksUp(b: Phone, on: TestDrive = second) {
        val photo = b.add()
        assertIs<VaultSyncOutcome.Synced>(b.run())
        assertTrue(SyncNames.blob(photo) in on.files)
    }

    /** What comes before the question: another account chosen at "Sign in to Google again". */
    private fun switched(cloud: Boolean, alone: Boolean = false): Triple<Phone, Phone, AutoBackupModel> {
        val (a, b) = removed(cloud)
        val m = model(a, alone = alone)
        assertNull(m.removedPhone)
        m.signInAgain()
        assertEquals(RemovedPhoneQuestion(b.me, "Galaxy A52", SECOND, waits = true), m.removedPhone)
        assertFalse(m.busy)
        assertTrue(second.files.keys.none { SyncNames.deviceFolder(it) == a.me }, "nothing was sent")
        assertTrue(assertNotNull(a.view).waitsForAnswer)
        assertEquals(emptyList(), a.view!!.devices, "the sheet of phones offers nothing: this one is not in that backup")
        assertEquals(0, jobs, "a job without keys could write there")
        return Triple(a, b, m)
    }

    @Test
    fun cancelAfterASwitchStaysOnTheOldAccount() = inBothWorlds { cloud ->
        val (a, b, m) = switched(cloud, alone = true)
        assertEquals(emptyList(), gaveBack, "Google's access to the old account is still needed")
        val before = second.files.keys.toSet()
        m.leaveRemoved()
        assertNull(m.removedPhone)
        assertEquals(FIRST, a.account)
        assertEquals(FIRST, m.state.drive?.account)
        assertEquals(before, second.files.keys.toSet())
        assertEquals(emptyList(), gaveBack)
        assertBacksUp(a, first)
        assertBacksUp(b)
        assertFalse(m.busy)
    }

    @Test
    fun sharedAfterASwitchBothGoOnThere() = inBothWorlds { cloud ->
        val (a, b, m) = switched(cloud, alone = true)
        val photo = b.add()
        b.run()
        m.shareWithRemoved()
        assertNull(m.removedPhone)
        assertFalse(m.busy)
        assertEquals(SECOND, a.account)
        assertTrue(photo in a.ids)
        assertEquals(listOf(FIRST), gaveBack, "once, when there is no way back any more")
        assertBacksUp(a)
        assertBacksUp(b)
        a.run()
        assertEquals(a.ids, b.ids)
        m.refresh()
        assertEquals(listOf(FIRST), gaveBack)
    }

    @Test
    fun keptRemovedAfterASwitchOnlyThisPhoneGoesOnThere() = inBothWorlds { cloud ->
        val (a, b, m) = switched(cloud)
        val had = b.ids
        m.keepRemoved()
        assertNull(m.removedPhone)
        assertEquals(SECOND, a.account)
        assertBacksUp(a)
        assertIs<VaultSyncOutcome.Revoked>(b.run())
        assertNull(b.states.read().drive, "its Drive backup is off")
        assertEquals(had, b.ids)
        assertTrue(had.all { b.vault.hasContainer(it) })
    }

    @Test
    fun cancelAfterTurningDriveOnTurnsItOffAgain() = inBothWorlds { cloud ->
        val (a, b) = removed(cloud)
        val m = model(a)
        m.turnDriveOff(deleteFromDrive = false)
        assertNull(a.states.read().drive)
        val had = a.ids
        m.turnDriveOn(); m.confirmDriveNotice()
        m.askingQuality?.let { m.chooseQuality(com.cairnlabs.core.quality.PhotoQuality.ORIGINAL) }
        assertEquals("Galaxy A52", m.removedPhone?.name)
        assertEquals(SECOND, a.account)
        val before = second.files.keys.toSet()
        m.leaveRemoved()
        assertNull(m.removedPhone)
        assertNull(a.states.read().drive)
        assertNull(m.state.drive)
        assertEquals(before, second.files.keys.toSet())
        assertEquals(had, a.ids)
        assertBacksUp(b)
    }

    /** B came later: A's own backup is paused from then on, also after Cancel, until an answer. A asks again at "Back up now" and after the next unlock. */
    @Test
    fun cancelWhereThisPhoneWasFirstChangesNothingAndAsksAgainAtTheNextUnlock() = inBothWorlds { cloud ->
        val (a, b) = removed(cloud, bThere = false)
        a.goesTo(SECOND)
        b.goesTo(SECOND)
        val m = model(a)
        val before = second.files.keys.toSet()
        val mine = a.add()
        assertIs<VaultSyncOutcome.AsksFirst>(a.run())
        m.refresh()
        assertEquals(RemovedPhoneQuestion(b.me, "Galaxy A52", SECOND, waits = true), m.removedPhone)
        m.leaveRemoved()
        assertEquals(SECOND, a.account)
        assertIs<VaultSyncOutcome.AsksFirst>(a.run())
        assertEquals(before, second.files.keys.toSet(), "still paused")
        m.refresh()
        assertNull(m.removedPhone, "not again before the next unlock")
        m.backUpNow()
        assertNotNull(m.removedPhone, "but the owner's own Back up now asks")
        m.leaveRemoved()
        a.unlocksAgain()
        val later = a.newSync()
        val again = model(a, later)
        assertNull(again.removedPhone)
        ms += 1000
        later.run(a.vault)
        again.refresh()
        assertNotNull(again.removedPhone)
        assertBacksUp(b)
        again.keepRemoved()
        assertIs<VaultSyncOutcome.Revoked>(b.run())
        assertTrue(SyncNames.blob(mine) in second.files, "what was new went up after the answer")
    }

    /** The app was closed while the question was open: nobody knows any more where it came from. Cancel then leaves it waiting. */
    @Test
    fun afterTheAppWasClosedTheQuestionIsThereAgain() = inBothWorlds { cloud ->
        val (a, b, _) = switched(cloud)
        a.unlocksAgain()
        val later = a.newSync()
        assertIs<VaultSyncOutcome.AsksFirst>(later.run(a.vault))
        val m = model(a, later)
        assertEquals(true, m.removedPhone?.waits)
        m.leaveRemoved()
        assertEquals(SECOND, a.account)
        assertTrue(second.files.keys.none { SyncNames.deviceFolder(it) == a.me })
        m.backUpNow()
        m.shareWithRemoved()
        assertBacksUp(a)
        b.run(); a.run()
        assertEquals(a.ids, b.ids)
    }

    @Test
    fun withNoInternetTheQuestionStays() = inBothWorlds { cloud ->
        val (a, b, m) = switched(cloud)
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        m.keepRemoved()
        assertNotNull(m.removedPhone)
        assertNotNull(m.message)
        assertFalse(m.busy)
        second.before = { _, _ -> }
        assertBacksUp(b)
        m.keepRemoved()
        assertNull(m.removedPhone)
        assertBacksUp(a)
    }

    /** The first look at the new account did not come through: the old account's access stays until it is known that there is no way back. */
    @Test
    fun theOldAccessStaysUntilTheNewAccountWasLookedAt() = inBothWorlds { cloud ->
        val (a, _) = removed(cloud)
        val m = model(a, alone = true)
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        m.signInAgain()
        assertNull(m.removedPhone)
        assertEquals(emptyList(), gaveBack)
        second.before = { _, _ -> }
        m.backUpNow()
        assertNotNull(m.removedPhone)
        assertEquals(emptyList(), gaveBack)
        m.leaveRemoved()
        assertEquals(FIRST, a.account)
        // Where nobody has to be asked about, it goes with the first sync.
        second.files.clear()
        m.signInAgain()
        assertEquals(listOf(FIRST), gaveBack)
        assertNull(m.removedPhone)
    }

    /** Cancel turned it off, and the owner turns it on again at once: the question is there again, or nothing would be backed up and nobody would know why. */
    @Test
    fun turnedOnAgainAfterCancelTheOwnerIsAskedAgain() = inBothWorlds { cloud ->
        val (a, _, m) = switched(cloud)
        m.leaveRemoved()
        m.signInAgain()
        assertEquals("Galaxy A52", m.removedPhone?.name)
        m.leaveRemoved()
        assertEquals(FIRST, a.account)
        m.turnDriveOff(deleteFromDrive = false)
        repeat(2) {
            m.turnDriveOn(); m.confirmDriveNotice()
            m.askingQuality?.let { m.chooseQuality(com.cairnlabs.core.quality.PhotoQuality.ORIGINAL) }
            assertEquals("Galaxy A52", m.removedPhone?.name, "time ${it + 1}")
            m.leaveRemoved()
            assertNull(a.states.read().drive)
        }
    }

    /** Who never removed a phone is asked nothing, so the old account's access goes at once, as before. */
    @Test
    fun withNoRemovedPhoneTheOldAccessGoesAtOnce() = inBothWorlds { cloud ->
        drives.values.forEach { it.files.clear(); it.before = { _, _ -> } }
        gaveBack.clear()
        signsInAs = SECOND
        val a = Phone("A", cloud).begins()
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        model(a, alone = true).signInAgain()
        assertEquals(listOf(FIRST), gaveBack)
    }

    /** Back to the old account by hand, before a look at the new one got through: its access is in use again. */
    @Test
    fun goingBackByHandKeepsTheAccess() = inBothWorlds { cloud ->
        val (a, _) = removed(cloud)
        val m = model(a, alone = true)
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        m.signInAgain()
        signsInAs = FIRST
        m.signInAgain()
        assertEquals(FIRST, a.account)
        assertFalse(FIRST in gaveBack)
        assertBacksUp(a, first)
    }

    /** "Remove" in the sheet of phones, where this phone was first: it is the answer "Keep it removed", and what counted of B there goes on counting. */
    @Test
    fun removeInTheSheetIsTheSameAsKeepRemoved() = inBothWorlds { cloud ->
        val (a, b) = removed(cloud, bThere = false)
        val upto = assertNotNull(a.vault.manifest.sync!!.revokedAfter(b.me))
        a.goesTo(SECOND)
        b.goesTo(SECOND)
        a.run()
        a.sync.removeDevice(a.vault, b.me, afterN = 0)
        assertEquals(upto, a.vault.manifest.sync!!.revokedAfter(b.me))
        assertIs<VaultSyncOutcome.Revoked>(b.run())
        assertEquals(emptyList(), a.sync.removedHere(a.vault, SECOND)?.phones)
    }

    /** What a look said belongs to the vault that closed: after the next unlock nobody is asked before that opening's own look. */
    @Test
    fun aLockForgetsWhatTheLastLookSaid() = inBothWorlds { cloud ->
        val (a, _, _) = switched(cloud)
        a.unlocksAgain()
        a.sync.locked()
        assertNull(a.sync.removedHere(a.vault, SECOND))
    }

    /** "Turn off and delete" while the answer is awaited: the backup there is another phone's. */
    @Test
    fun aBackupThatThisPhoneHasNotJoinedIsNotDeleted() = inBothWorlds { cloud ->
        val (a, b, _) = switched(cloud)
        val before = second.files.keys.toSet()
        val answer = a.sync.beforeDelete(a.vault, emptySet()) { throw AssertionError("marked") }
        assertIs<InTheWay.NotInSet>(assertIs<DriveDeleteAnswer.No>(answer).because.single())
        assertEquals(before, second.files.keys.toSet())
        assertBacksUp(b)
    }

    /** Neither a decoy nor an area whose backup this is not hears of it. */
    @Test
    fun aDecoyIsNotAsked() = inBothWorlds { cloud ->
        val (a, _, _) = switched(cloud)
        TestVaultsV2.otherPhrase().use { p -> a.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        a.sets.sealAtLock(a.vault).let { task -> a.vault.lock(); task?.invoke() }
        a.sets.locked(a.vault)
        TestVaultsV2.open(a.disk, TestVaultsV2.otherPin).use { decoy ->
            a.sets.afterUnlock(decoy)
            assertNull(a.sync.removedHere(decoy, SECOND))
            assertNull(a.sync.run(decoy))
            val m = AutoBackupModel(decoy, a.sets, a.states, object : AutoBackupPlatform by NoPlatform { override fun removedHere(vault: UnlockedVaultV2, account: String) = a.sync.removedHere(vault, account) }, { it() }, { it() }, cloudItems = cloud)
            m.refresh()
            assertNull(m.removedPhone)
            assertFalse(a.sync.answerRemoved(decoy, SECOND, ObjectId.random(), share = true))
            a.sets.locked(decoy)
        }
    }

    private object NoPlatform : AutoBackupPlatform {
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
        override fun now() = 0L
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
    }
}
