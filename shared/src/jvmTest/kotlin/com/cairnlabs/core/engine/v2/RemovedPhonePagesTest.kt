package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AnswerLook
import com.cairnlabs.core.backup.auto.AutoBackupModel
import com.cairnlabs.core.backup.auto.AutoBackupPlatform
import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupTrouble
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDeleteAnswer
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.PhoneConditions
import com.cairnlabs.core.backup.auto.PickedFolder
import com.cairnlabs.core.backup.auto.RemovedLook
import com.cairnlabs.core.backup.auto.autoBackupTrouble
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
 * The screens about a removed phone (docs/HANDOFF_MISSING_SCREENS.md), as they meet the app's own [DeviceSync]: the pause, "Answer", what each answer starts again, and
 * the refused delete. Every kind of phone that can pause is here once: see [pausesAndGoesOn]. The switch for cloud items off and on.
 */
class RemovedPhonePagesTest {
    private val drives = linkedMapOf(FIRST to TestDrive(), SECOND to TestDrive())
    private val second get() = drives.getValue(SECOND)
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1
    private var requests = 0
    private var jobs = 0
    private var signsIn: String? = SECOND
    private var asksGoogle = 0
    private var refusesDelete = false

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean) {
        val disk = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        lateinit var vault: UnlockedVaultV2
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(
            BackupSetStore(noBackup), clock = now, driveNow = { states.read().drive?.deleting == false }, accountNow = { states.read().drive?.account }, cloudItems = cloud,
            asksNow = { states.read().mayHaveToAsk(it) },
        )
        var net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        val sync = DeviceSync(
            sets, states, { account, _, _ -> requests++; drives.getValue(account) }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now,
            network = { net }, lists = LockedLists(noBackup), cloudItems = cloud, smallFiles = 0L,
        )
        val me get() = vault.manifest.sync!!.deviceId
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
            repeat(4) { add() }
            states.update { it.copy(drive = DriveDestinationState(FIRST, qualityAsked = true)) }
            sets.startSet(vault)
            assertIs<VaultSyncOutcome.Synced>(run())
            return this
        }

        fun joins(setId: ObjectId, on: String = FIRST): Phone {
            ms += 1000
            val drive = drives.getValue(on)
            vault = TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
                    VaultStoreV2(disk).joinFromSet(drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice(name, SyncDevice.ANDROID, 0, 0), replace = false, now = now).first
                }
            }
            vault.syncClock = now
            states.write(AutoBackupState(drive = DriveDestinationState(on, qualityAsked = true), sharesSet = true))
            sets.afterUnlock(vault)
            sets.holdJoinedSet(vault, states)
            assertIs<VaultSyncOutcome.Synced>(run())
            return this
        }

        fun goesTo(to: String): VaultSyncOutcome? {
            vault.forgetWhatDriveHolds()
            states.update { it.copy(drive = DriveDestinationState(to, qualityAsked = true)) }
            return run()
        }

        fun removes(b: Phone) { ms += 1000; sync.removeDevice(vault, b.me, vault.manifest.sync!!.seenFrom(b.me)) }

        /** The app was closed, or the vault locked: nothing is left in memory. */
        fun unlocksAgain(): AutoBackupModel {
            sets.sealAtLock(vault).let { task -> vault.lock(); task?.invoke() }
            sets.locked(vault)
            sync.locked()
            vault = TestVaultsV2.open(disk).also { it.syncClock = now }
            sets.afterUnlock(vault)
            return model(this)
        }

        fun isOnDrive(photo: ObjectId) = SyncNames.blob(photo) in drives.getValue(account!!).files
    }

    private fun model(p: Phone, vault: UnlockedVaultV2 = p.vault) = AutoBackupModel(
        vault, p.sets, p.states,
        object : AutoBackupPlatform {
            override fun pickFolder(onResult: (PickedFolder?) -> Unit) = onResult(null)
            override fun probe(folder: PickedFolder) = true
            override fun release(treeUri: String) = Unit
            override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) { asksGoogle++; onResult(signsIn) }
            override fun revokeDrive(account: String) = Unit
            override fun schedule(state: AutoBackupState) = Unit
            override fun runNow(kind: DestinationKind) { jobs++ }
            override fun cancel(kind: DestinationKind) = Unit
            override fun cancelAll() = Unit
            override fun askNotifications() = Unit
            override fun now() = ms
            override fun syncThen(vault: UnlockedVaultV2, then: () -> Unit) { ms += 1000; p.sync.run(vault); then() }
            override fun removedHere(vault: UnlockedVaultV2, account: String) = p.sync.removedHere(vault, account)
            override fun lookForRemoved(vault: UnlockedVaultV2, account: String, then: (RemovedLook) -> Unit) = then(p.sync.lookForRemoved(vault, account))
            override fun answerRemoved(vault: UnlockedVaultV2, account: String, target: ObjectId, share: Boolean, then: (Boolean) -> Unit) {
                ms += 1000
                then(runCatching { p.sync.answerRemoved(vault, account, target, share) }.getOrDefault(false))
            }
            override fun leaveRemoved(vault: UnlockedVaultV2, account: String, target: ObjectId, then: (Boolean) -> Unit) =
                then(runCatching { p.sync.leaveRemoved(vault, account, target) }.getOrDefault(false))
            override fun beforeDriveDelete(vault: UnlockedVaultV2, mark: () -> Unit, then: (DriveDeleteAnswer) -> Unit) =
                then(if (refusesDelete) DriveDeleteAnswer.No(emptyList()) else p.sync.beforeDelete(vault, emptySet(), mark))
        },
        worker = { it() }, main = { it() }, cloudItems = p.cloud,
    )

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        for (cloud in listOf(false, true)) try { test(cloud) } catch (e: AssertionError) { throw AssertionError("cloud items $cloud: ${e.message}", e) }
    }

    private fun clean() {
        drives.values.forEach { it.files.clear(); it.before = { _, _ -> } }
        signsIn = SECOND
        jobs = 0
        asksGoogle = 0
        refusesDelete = false
    }

    private class Case(val paused: Phone, val removed: List<Phone>)

    /** A removed B on the first account, and comes to the second one, where B is. */
    private fun remover(cloud: Boolean, name: String = "Galaxy A52"): Case {
        val a = Phone("A", cloud).begins()
        val b = Phone(name, cloud).joins(a.vault.activeSync!!.setId)
        a.run()
        b.goesTo(SECOND)
        a.removes(b)
        assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
        return Case(a, listOf(b))
    }

    /** The same, but A was on the second account before B came there. */
    private fun removerWasThereFirst(cloud: Boolean): Case {
        val a = Phone("A", cloud).begins()
        val b = Phone("Galaxy A52", cloud).joins(a.vault.activeSync!!.setId)
        a.run(); a.removes(b)
        assertIs<VaultSyncOutcome.Synced>(a.goesTo(SECOND))
        b.goesTo(SECOND)
        assertIs<VaultSyncOutcome.AsksFirst>(a.run())
        return Case(a, listOf(b))
    }

    /** C only heard of the removal, on the first account. */
    private fun thirdPhone(cloud: Boolean): Case {
        val a = Phone("A", cloud).begins()
        val set = a.vault.activeSync!!.setId
        val b = Phone("Galaxy A52", cloud).joins(set)
        val c = Phone("C", cloud).joins(set)
        a.run(); b.goesTo(SECOND); a.removes(b); c.run()
        assertIs<VaultSyncOutcome.AsksFirst>(c.goesTo(SECOND))
        return Case(c, listOf(b))
    }

    private fun withFolder(cloud: Boolean): Case = remover(cloud).also { c -> c.paused.states.update { it.copy(folder = FolderDestinationState("tree", "Backups")) } }

    private fun twoRemoved(cloud: Boolean): Case {
        val a = Phone("A", cloud).begins()
        val set = a.vault.activeSync!!.setId
        val b = Phone("Galaxy A52", cloud).joins(set)
        val c = Phone("Pixel 6", cloud).joins(set)
        a.run(); b.goesTo(SECOND); c.goesTo(SECOND); a.removes(b); a.removes(c)
        assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
        return Case(a, listOf(b, c))
    }

    /** B's own file with its name is gone from the account. */
    private fun noName(cloud: Boolean): Case = remover(cloud, "").also { c -> assertNull(c.removed.single().name.takeIf { it.isNotEmpty() }) }

    /** A was removed itself, by B on the first account, had removed C before, and turned its backup on again on the second one, where C is. */
    private fun wasRemovedItself(cloud: Boolean): Case {
        val a = Phone("A", cloud).begins()
        val set = a.vault.activeSync!!.setId
        val b = Phone("B", cloud).joins(set)
        val c = Phone("Galaxy A52", cloud).joins(set)
        a.run(); c.goesTo(SECOND); a.removes(c); b.run(); b.removes(a)
        assertIs<VaultSyncOutcome.Revoked>(a.run())
        assertNull(a.states.read().drive)
        a.vault.markTakenOverRead()
        assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
        return Case(a, listOf(c))
    }

    private val kinds: Map<String, (Boolean) -> Case> = linkedMapOf(
        "the phone that removed it" to { c -> remover(c) }, "it was there first" to { c -> removerWasThereFirst(c) }, "a third phone" to { c -> thirdPhone(c) }, "with a folder" to { c -> withFolder(c) },
        "two removed phones" to { c -> twoRemoved(c) }, "no name" to { c -> noName(c) }, "removed itself" to { c -> wasRemovedItself(c) },
    )

    private fun everyKind(share: Boolean, afterUnlock: Boolean) = inBothWorlds { cloud ->
        for ((kind, make) in kinds) try { clean(); pausesAndGoesOn(make(cloud), share, afterUnlock) } catch (e: AssertionError) { throw AssertionError("$kind: ${e.message}", e) }
    }

    /** Paused and saying so, "Answer" opens the question, one for each phone, and after the last answer the backup starts again without another tap. */
    private fun pausesAndGoesOn(case: Case, share: Boolean, afterUnlock: Boolean) {
        val p = case.paused
        val new = p.add()
        val m = if (afterUnlock) p.unlocksAgain() else model(p)
        assertTrue(m.paused)
        assertEquals(p.states.read().folder != null, m.folderGoesOn)
        // Another phone's question comes up by itself after the sync at an unlock; before that, at "Answer".
        if (m.removedPhone == null) m.answer()
        assertNull(m.answerLook)
        val asked = mutableListOf<ObjectId>()
        repeat(case.removed.size) {
            val q = assertNotNull(m.removedPhone, "question ${it + 1}")
            assertEquals(case.removed.single { b -> b.me == q.phone }.name.takeIf(String::isNotEmpty), q.name)
            assertTrue(m.paused, "until the last answer")
            assertFalse(p.isOnDrive(new))
            asked += q.phone
            if (share) m.shareWithRemoved() else m.keepRemoved()
        }
        assertEquals(case.removed.map { it.me }.toSet(), asked.toSet())
        assertNull(m.removedPhone)
        assertFalse(m.paused)
        assertFalse(m.busy)
        assertTrue(p.isOnDrive(new), "it started again by itself")
        assertFalse(p.states.read().asksAboutPhone)
        assertFalse(p.unlocksAgain().paused)
        for (b in case.removed) if (share) assertIs<VaultSyncOutcome.Synced>(b.run()) else assertIs<VaultSyncOutcome.Revoked>(b.run())
    }

    @Test
    fun afterShareEveryKindOfPhoneStartsAgainByItself() = everyKind(share = true, afterUnlock = false)

    @Test
    fun afterKeepEveryKindOfPhoneStartsAgainByItself() = everyKind(share = false, afterUnlock = false)

    @Test
    fun afterTheAppWasClosedAndShareToo() = everyKind(share = true, afterUnlock = true)

    @Test
    fun afterTheAppWasClosedAndKeepToo() = everyKind(share = false, afterUnlock = true)

    /** Known from the first moment after an unlock, with no internet: "Answer" says so, and nothing is answered by it. */
    @Test
    fun withNoInternetTheCardStaysAndSaysSo() = inBothWorlds { cloud ->
        clean()
        val c = remover(cloud)
        val p = c.paused
        val m = p.unlocksAgain()
        p.net = PhoneConditions(connected = false, unmetered = false, batteryLow = false)
        val before = second.files.toMap()
        assertTrue(m.paused)
        requests = 0
        repeat(2) {
            m.answer()
            assertEquals(AnswerLook.NO_INTERNET, m.answerLook)
            assertNull(m.removedPhone)
            assertTrue(m.paused)
            assertFalse(m.busy)
        }
        assertEquals(0, requests)
        m.refresh()
        assertEquals(AnswerLook.NO_INTERNET, m.answerLook, "it stays until the next tap")
        p.net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        m.answer()
        assertEquals(AnswerLook.NOT_ANSWERING, m.answerLook)
        assertTrue(m.paused)
        second.before = { _, _ -> }
        assertEquals(before.keys, second.files.keys)
        m.answer()
        assertNull(m.answerLook)
        assertEquals("Galaxy A52", m.removedPhone?.name)
        assertEquals(before.keys, second.files.keys, "a look sends nothing")
    }

    /** What the card said of a look that failed is gone once the question is there, also after Cancel. */
    @Test
    fun anOldNoInternetDoesNotStay() = inBothWorlds { cloud ->
        clean()
        val p = remover(cloud).paused
        val m = p.unlocksAgain()
        p.net = PhoneConditions(connected = false, unmetered = false, batteryLow = false)
        m.answer()
        assertEquals(AnswerLook.NO_INTERNET, m.answerLook)
        assertFalse(m.wantsToAnswer, "a question that a later sync finds comes by itself")
        p.net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        assertIs<VaultSyncOutcome.AsksFirst>(p.run())
        m.refresh()
        assertNotNull(m.removedPhone)
        assertNull(m.answerLook)
        m.leaveRemoved()
        assertNull(m.answerLook)
        assertTrue(m.paused)
    }

    /** "Answer" with the question waiting behind another page brings it there: until it is answered or closed, not after. */
    @Test
    fun answerBringsAQuestionThatWaits() = inBothWorlds { cloud ->
        clean()
        val p = twoRemoved(cloud).paused
        val m = model(p)
        assertNotNull(m.removedPhone)
        assertFalse(m.wantsToAnswer)
        m.answer()
        assertTrue(m.wantsToAnswer)
        m.leaveRemoved()
        assertFalse(m.wantsToAnswer)
        m.answer()
        assertTrue(m.wantsToAnswer)
        m.shareWithRemoved()
        assertNotNull(m.removedPhone)
        assertTrue(m.wantsToAnswer, "the second phone")
        m.shareWithRemoved()
        assertFalse(m.wantsToAnswer)
        assertFalse(m.paused)
    }

    /** A tap that was meant for one phone is no answer about the next one. */
    @Test
    fun anAnswerIsAboutThePhoneOnTheScreenOnly() = inBothWorlds { cloud ->
        clean()
        val c = twoRemoved(cloud)
        val m = model(c.paused)
        val first = assertNotNull(m.removedPhone).phone
        m.shareWithRemoved(first)
        val second = assertNotNull(m.removedPhone).phone
        assertTrue(first != second)
        m.shareWithRemoved(first); m.keepRemoved(first)
        assertEquals(second, m.removedPhone?.phone)
        assertTrue(m.paused)
    }

    /** With a folder that is gone or full nothing goes there, so nothing says so, and the card about the folder is not kept back by the pause. */
    @Test
    fun aFolderThatFailsIsNotSaidToGoOn() = inBothWorlds { cloud ->
        clean()
        val p = withFolder(cloud).paused
        assertTrue(model(p).folderGoesOn)
        p.states.update { s -> s.copy(folder = s.folder!!.copy(lastProblem = Problem.FULL, problemSince = ms), drive = s.drive!!.copy(lastProblem = Problem.SIGNED_OUT, problemSince = 1)) }
        val m = model(p)
        assertTrue(m.paused)
        assertFalse(m.folderGoesOn)
        val trouble = autoBackupTrouble(p.states.read(), ms + BackupTrouble.TROUBLE_AFTER_MS)
        assertEquals(BackupTrouble(DestinationKind.FOLDER, Problem.FULL), trouble, "not Drive, which waits longer")
    }

    /** Everybody is answered about, but no look has said so. A delete that is refused for another reason then says that it did not work. */
    @Test
    fun aRefusalForAnotherReasonIsSaid() {
        clean()
        val p = remover(cloud = false).paused
        val m = p.unlocksAgain()
        m.answer()
        p.net = PhoneConditions(connected = false, unmetered = false, batteryLow = false)
        m.shareWithRemoved()
        assertFalse(m.paused)
        assertTrue(p.states.read().asksAboutPhone)
        refusesDelete = true
        m.turnDriveOff(deleteFromDrive = true)
        assertFalse(m.deleteWaits)
        assertNotNull(m.message)
        assertEquals(false, p.states.read().drive?.deleting)
    }

    /** Cancel, Back, a lock, the app closed: each time the question is still there, and nothing of it was sent. */
    @Test
    fun closingIsNoAnswer() = inBothWorlds { cloud ->
        clean()
        val p = remover(cloud).paused
        val before = second.files.keys.toSet()
        var m = model(p)
        repeat(3) {
            m.answer()
            assertNotNull(m.removedPhone)
            m.leaveRemoved()
            assertNull(m.removedPhone)
            assertTrue(m.paused)
            m.refresh()
            assertNull(m.removedPhone, "not by itself again before the next unlock")
            m.answer()
            assertNotNull(m.removedPhone)
            m = p.unlocksAgain() // with the question open
            assertTrue(m.paused)
            assertIs<VaultSyncOutcome.AsksFirst>(p.run())
            m.refresh()
            assertNotNull(m.removedPhone, "it comes by itself after an unlock")
            m.leaveRemoved()
        }
        assertEquals(before, second.files.keys.toSet())
    }

    /** On mobile data with "Use mobile data" off no sync runs. The question comes all the same, both answers count, and the page stops saying that the backup is paused. */
    @Test
    fun onMobileDataTheAnswerCountsAndTheBackupWaitsForWifi() = inBothWorlds { cloud ->
        for (share in listOf(true, false)) {
            clean()
            val p = twoRemoved(cloud).paused
            val m = p.unlocksAgain()
            p.net = PhoneConditions(connected = true, unmetered = false, batteryLow = false)
            assertNull(p.run())
            val new = p.add()
            m.answer()
            repeat(2) {
                assertNotNull(m.removedPhone, "question ${it + 1}")
                if (share) m.shareWithRemoved() else m.keepRemoved()
            }
            assertNull(m.removedPhone)
            assertFalse(m.paused)
            assertFalse(p.states.read().asksAboutPhone)
            assertFalse(p.isOnDrive(new))
            assertFalse(p.unlocksAgain().paused, "also after an unlock")
            p.net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
            assertIs<VaultSyncOutcome.Synced>(p.run())
            assertTrue(p.isOnDrive(new))
        }
    }

    /** "Share" needs no internet. The second question comes at once, and the pause is over on the page; Drive is asked again before anything is sent. */
    @Test
    fun sharedWithNoInternet() = inBothWorlds { cloud ->
        clean()
        val c = twoRemoved(cloud)
        val p = c.paused
        val m = model(p)
        p.net = PhoneConditions(connected = false, unmetered = false, batteryLow = false)
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        assertNotNull(m.removedPhone)
        m.shareWithRemoved()
        assertTrue(m.paused)
        assertNotNull(m.removedPhone)
        m.shareWithRemoved()
        assertFalse(m.answerFailed)
        assertNull(m.removedPhone)
        assertFalse(m.paused)
        val later = p.unlocksAgain()
        assertFalse(later.paused, "nobody is left to ask about, by this phone's own index")
        p.net = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        second.before = { _, _ -> }
        assertIs<VaultSyncOutcome.Synced>(p.run())
    }

    /** "Keep it removed" writes to Drive: with no internet it says that it could not save, and the question stays, with the pause. */
    @Test
    fun keptWithNoInternetTheQuestionStays() = inBothWorlds { cloud ->
        clean()
        val c = remover(cloud)
        val m = model(c.paused)
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        m.keepRemoved()
        assertTrue(m.answerFailed)
        assertNotNull(m.removedPhone)
        assertTrue(m.paused)
        assertFalse(m.busy)
        second.before = { _, _ -> }
        m.keepRemoved()
        assertFalse(m.answerFailed)
        assertFalse(m.paused)
        assertIs<VaultSyncOutcome.Revoked>(c.removed.single().run())
    }

    /** The phone that is asked about left the account meanwhile: "Answer" finds nobody, and the backup goes on without a word. */
    @Test
    fun thePauseEndsByItself() = inBothWorlds { cloud ->
        clean()
        val c = remover(cloud)
        val p = c.paused
        val m = p.unlocksAgain()
        val folder = c.removed.single().me
        second.files.keys.filter { SyncNames.deviceFolder(it) == folder }.forEach { second.files.remove(it) }
        val new = p.add()
        assertTrue(m.paused)
        m.answer()
        assertNull(m.removedPhone)
        assertFalse(m.paused)
        assertNull(m.answerLook)
        assertNull(m.message)
        assertTrue(p.isOnDrive(new))
    }

    @Test
    fun signedOutGoogleIsAskedFirst() = inBothWorlds { cloud ->
        clean()
        val p = remover(cloud).paused
        val m = p.unlocksAgain()
        second.before = { _, _ -> throw DestinationException(Problem.SIGNED_OUT) }
        signsIn = null
        m.answer()
        assertEquals(1, asksGoogle)
        assertTrue(m.paused)
        assertNull(m.removedPhone)
        assertNull(m.answerLook)
        assertFalse(m.busy)
        // Signed in this time.
        signsIn = SECOND
        second.before = { _, _ -> }
        m.answer()
        assertEquals(2, asksGoogle)
        assertEquals("Galaxy A52", m.removedPhone?.name)
        // Google that goes on refusing is asked for once a tap, not round and round.
        m.leaveRemoved()
        val again = p.unlocksAgain()
        second.before = { _, _ -> throw DestinationException(Problem.SIGNED_OUT) }
        again.answer()
        assertEquals(3, asksGoogle)
        assertEquals(AnswerLook.NOT_ANSWERING, again.answerLook)
        assertTrue(again.paused)
    }

    /** "Turn off and delete" while the answer is awaited: refused before anything is asked, with both ways on. */
    @Test
    fun theDeleteIsRefusedUntilTheAnswer() = inBothWorlds { cloud ->
        clean()
        val c = remover(cloud)
        val p = c.paused
        val m = p.unlocksAgain()
        val before = second.files.keys.toSet()
        requests = 0
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(m.deleteWaits)
        assertEquals(0, requests)
        assertNull(m.message)
        assertNull(m.cloudQuestion)
        assertEquals(SECOND, p.account)
        m.leaveDeleteWaits()
        assertFalse(m.deleteWaits)
        assertTrue(m.paused)
        m.turnDriveOff(deleteFromDrive = true)
        m.answerFirst()
        assertFalse(m.deleteWaits)
        assertNotNull(m.removedPhone)
        assertEquals(SECOND, p.account, "it is still on")
        m.leaveRemoved()
        m.turnDriveOff(deleteFromDrive = true)
        m.turnOffWithoutDeleting()
        assertFalse(m.deleteWaits)
        assertNull(p.states.read().drive)
        assertFalse(m.paused)
        assertNull(m.removedPhone)
        assertEquals(before, second.files.keys.toSet())
        assertIs<VaultSyncOutcome.Synced>(c.removed.single().run())
    }

    /** B came to the account a moment ago, and no sync has said so: the look before the delete finds it. With cloud items on the pattern or PIN is asked for first, so only off. */
    @Test
    fun theDeleteFindsThePhoneItself() {
        val cloud = false
        clean()
        val a = Phone("A", cloud).begins()
        val b = Phone("Galaxy A52", cloud).joins(a.vault.activeSync!!.setId)
        a.run(); a.removes(b); a.goesTo(SECOND)
        b.goesTo(SECOND)
        val m = model(a)
        assertFalse(m.paused)
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(m.deleteWaits)
        assertTrue(m.paused)
        assertNull(m.message)
        assertEquals(false, a.states.read().drive?.deleting)
        m.answerFirst()
        assertEquals("Galaxy A52", m.removedPhone?.name)
        m.leaveRemoved()
        // Without the tick nothing is refused.
        m.turnDriveOff(deleteFromDrive = false)
        assertFalse(m.deleteWaits)
        assertNull(a.states.read().drive)
    }

    @Test
    fun aDecoyShowsNothingOfIt() = inBothWorlds { cloud ->
        clean()
        val p = withFolder(cloud).paused
        TestVaultsV2.otherPhrase().use { w -> p.vault.setUpDecoy(TestVaultsV2.otherPin, w, TestVaultsV2.hardware) }
        p.unlocksAgain()
        p.sets.sealAtLock(p.vault).let { task -> p.vault.lock(); task?.invoke() }
        p.sets.locked(p.vault)
        p.sync.locked()
        TestVaultsV2.open(p.disk, TestVaultsV2.otherPin).use { decoy ->
            p.sets.afterUnlock(decoy)
            val m = model(p, decoy)
            requests = 0
            repeat(2) {
                assertFalse(m.paused)
                assertFalse(m.folderGoesOn)
                assertNull(m.removedPhone)
                assertNull(m.answerLook)
                m.answer(); m.answerFirst(); m.turnDriveOff(deleteFromDrive = true); m.refresh()
                assertFalse(m.deleteWaits)
            }
            assertEquals(RemovedLook.UNREACHED, p.sync.lookForRemoved(decoy, SECOND))
            assertEquals(0, requests)
            p.sets.locked(decoy)
        }
        assertTrue(p.states.read().asksAboutPhone, "the owner's question is still there")
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
    }
}
