package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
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
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The second review of step 4 (docs/REVIEW_STEP_4.md), fault 5 as the page meets it: [AutoBackupModel.removedPhone] and its answers, with the app's own [DeviceSync]
 * below. **These fail on purpose** until the fault is fixed. The set-up is that of [RemovedPhoneAnswerTest]. The switch for cloud items off and on.
 */
class ReviewStep4ModelTest {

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

    /** A and B share the first account; A removed B there. B is on the second account by now, and does not know of it. */
    private fun removed(cloud: Boolean): Pair<Phone, Phone> {
        drives.values.forEach { it.files.clear(); it.before = { _, _ -> } }
        gaveBack.clear()
        jobs = 0
        signsInAs = SECOND
        val a = Phone("A", cloud).begins()
        val b = Phone("Galaxy A52", cloud).joins(a.vault.activeSync!!.setId)
        a.run()
        b.goesTo(SECOND)
        a.sync.removeDevice(a.vault, b.me, a.vault.manifest.sync!!.seenFrom(b.me))
        return a to b
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            runCatching { test(cloud) }.exceptionOrNull()?.let { "CLOUD_ITEMS ${if (cloud) "ON" else "OFF"}: ${it::class.simpleName} ${it.message}" }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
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

    /** The page itself: "Keep" loses the internet between its two small files, says that it could not save, and still shows the question. Then the owner cancels. */
    @Test
    fun fault5_keepThatSaidItCouldNotSaveThenCancel() = inBothWorlds { cloud ->
        val (a, b, m) = switched(cloud)
        var writes = 0
        second.before = { call, _ -> if (call == "write" && ++writes == 2) throw DestinationException(Problem.UNREACHABLE) }
        m.keepRemoved()
        second.before = { _, _ -> }
        assertNotNull(m.removedPhone, "still asked"); assertNotNull(m.message, "could not save")
        m.leaveRemoved()
        assertEquals(FIRST, a.account)
        val r = b.run()
        assertTrue(r is VaultSyncOutcome.Synced && b.states.read().drive != null, "cancelled, but B's backup is off: $r")
    }

    /** The same, and then the owner says "Share". */
    @Test
    fun fault5_keepThatSaidItCouldNotSaveThenShare() = inBothWorlds { cloud ->
        val (_, b, m) = switched(cloud)
        var writes = 0
        second.before = { call, _ -> if (call == "write" && ++writes == 2) throw DestinationException(Problem.UNREACHABLE) }
        m.keepRemoved()
        second.before = { _, _ -> }
        assertNotNull(m.removedPhone); assertNotNull(m.message)
        m.shareWithRemoved()
        val r = b.run()
        assertTrue(r is VaultSyncOutcome.Synced && b.states.read().drive != null, "shared, but B's backup is off: $r")
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
    }
}
