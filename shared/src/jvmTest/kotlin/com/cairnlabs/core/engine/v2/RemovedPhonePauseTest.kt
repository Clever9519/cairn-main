package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.BackupRun
import com.cairnlabs.core.backup.auto.DestinationKind
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.auto.FullSyncReason
import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.Opening
import com.cairnlabs.core.backup.auto.RemovedPhones
import com.cairnlabs.core.backup.auto.RunOutcome
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.auto.keepForDrive
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.gallery.Timers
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
 * Step 4, §26.7: while the owner has not answered about a phone that was removed on another account, this phone's backup on Drive is paused: nothing goes, comes or
 * is removed, by a sync, an opening or a job without keys, and nothing runs out. The state file's own part, and what each answer does after it. Every test runs with
 * the switch for cloud items off and on. ReviewStep4Test has the faults this came from.
 */
class RemovedPhonePauseTest {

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
        lateinit var v: UnlockedVaultV2
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(
            BackupSetStore(noBackup), clock = now, driveNow = { states.read().drive?.deleting == false }, accountNow = { states.read().drive?.account }, cloudItems = cloud,
            asksNow = { states.read().mayHaveToAsk(it) },
        )
        val sync = DeviceSync(
            sets, states, { account, _, _ -> drives.getValue(account) }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now, lists = LockedLists(noBackup), cloudItems = cloud, smallFiles = 0L,
        )
        val me get() = v.manifest.sync!!.deviceId
        val ids get() = v.manifest.items.map { it.id }.toSet()
        val alive get() = v.manifest.items.filter { it.deletedAt == 0L }.map { it.id }.toSet()
        val held get() = v.manifest.sync!!.heldDeletes?.ops.orEmpty().mapNotNull { it.targetItem }.toSet()
        val account get() = states.read().drive!!.account
        val drive get() = drives.getValue(account)
        val about get() = sync.removedHere(v, account)?.phones?.map { it.info?.name }

        fun begins(photos: Int): Phone {
            v = TestVaultsV2.create(disk).also { it.syncClock = now }
            sets.afterUnlock(v)
            repeat(photos) { add() }
            states.update { it.copy(drive = DriveDestinationState(FIRST, qualityAsked = true)) }
            sets.startSet(v)
            synced()
            return this
        }

        fun joins(setId: ObjectId, on: String = FIRST): Phone {
            ms += 1000
            v = TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(drives.getValue(on), setId, p)).use { source ->
                    VaultStoreV2(disk).joinFromSet(
                        drives.getValue(on), source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice(name, SyncDevice.ANDROID, 0, 0), replace = false, now = now,
                    ).first
                }
            }
            v.syncClock = now
            states.write(AutoBackupState(drive = DriveDestinationState(on, qualityAsked = true), sharesSet = true))
            sets.afterUnlock(v)
            sets.holdJoinedSet(v, states)
            synced()
            return this
        }

        fun run(): VaultSyncOutcome? { ms += 1000; return sync.run(v) }
        fun synced(): VaultSyncOutcome.Synced = assertIs<VaultSyncOutcome.Synced>(run())
        fun asks() = assertEquals(listOf<String?>("B"), assertIs<VaultSyncOutcome.AsksFirst>(run()).about.map { it.info?.name })

        fun goesTo(to: String): VaultSyncOutcome? {
            v.forgetWhatDriveHolds()
            states.update { it.copy(drive = DriveDestinationState(to, qualityAsked = true)) }
            return run()
        }

        fun add(): ObjectId {
            ms += 1000
            return v.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 4000, height = 3000, originalName = "$name.jpg"),
                TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300, seeds),
            ).id
        }

        fun forGood(vararg id: ObjectId) { ms += 1000; v.deleteForGood(id.toList()) }
        fun bins(vararg id: ObjectId) { ms += 1000; v.moveToRecentlyDeleted(id.toList(), ms) }
        fun removes(b: Phone) { ms += 1000; sync.removeDevice(v, b.me, v.manifest.sync!!.seenFrom(b.me)) }
        fun answers(b: Phone, share: Boolean): Boolean { ms += 1000; return sync.answerRemoved(v, account, b.me, share) }

        fun lock() {
            ms += 1000
            val bundle = sets.sealAtLock(v)
            val outbox = sets.outboxAtLock(v)
            v.lock()
            bundle?.invoke()
            keepForDrive(states, outbox)
            sets.locked(v)
            sync.locked()
        }

        fun job(kind: DestinationKind = DestinationKind.DRIVE, folder: TestFolder? = null): RunOutcome {
            ms += 1000
            return BackupRun(
                kind, BackupSetStore(noBackup), states, { s, _, _ -> folder ?: if (s.drive == null) null else TestFolder(drive.files) }, LocalPieces(disk)::open,
                openSet = { _, _, _ -> drive }, vaultIsOpen = { false }, lists = LockedLists(noBackup), cloudItems = cloud, now = now,
            ).run({ false }) { _, _ -> }
        }

        fun unlock() {
            ms += 1000
            v = TestVaultsV2.open(disk).also { it.syncClock = now }
            sets.afterUnlock(v)
        }

        /** Without one request. Null with the switch off. */
        fun opens(): Opening? {
            val before = drive.before
            drive.before = { call, name -> throw AssertionError("the opening asks Drive: $call $name") }
            try {
                if (cloud) v.waitForLists()
                return sync.openFromLists(v) { Timers.sweep(v, ms) }
            } finally {
                drive.before = before
            }
        }

        /** The index cannot be read any more: "Forgot PIN" with the 12 words. The state file is as it was. */
        fun losesItsIndex() {
            val area = v.area
            v.lock()
            sets.locked(v)
            disk.writeDurably("vault/index", disk.readBytes("vault/index").also { b ->
                val record = IndexFileV2.parse(b).recordLength
                for (i in 0 until 200) b[16 + area * record + i] = (b[16 + area * record + i].toInt() xor 0x55).toByte()
            })
            val r = TestVaultsV2.phrase().use { words -> VaultStoreV2(disk).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
            assertTrue(r.rebuiltIndex)
            v = r.vault.also { it.syncClock = now }
            sets.afterUnlock(v)
        }
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            for (d in drives.values) { d.files.clear(); d.writes.clear(); d.before = { _, _ -> }; d.after = { _, _ -> } }
            runCatching { test(cloud) }.exceptionOrNull()?.let { "CLOUD_ITEMS ${if (cloud) "ON" else "OFF"}: ${it::class.simpleName} ${it.message}\n${it.stackTraceToString().lines().filter { l -> "RemovedPhonePauseTest" in l }.take(4).joinToString("\n")}" }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    private fun two(cloud: Boolean, photos: Int = 10): Triple<Phone, Phone, List<ObjectId>> {
        val a = Phone("A", cloud).begins(photos)
        val b = Phone("B", cloud).joins(a.v.activeSync!!.setId)
        a.synced(); b.synced()
        return Triple(a, b, a.v.manifest.items.map { it.id })
    }

    /** A and B share both accounts, then A removes B on the first one and comes back to the second, where B goes on. The question is open. */
    private fun asked(cloud: Boolean, photos: Int = 10): Triple<Phone, Phone, List<ObjectId>> {
        val (a, b, ids) = two(cloud, photos)
        a.goesTo(SECOND); b.goesTo(SECOND)
        repeat(2) { a.synced(); b.synced() }
        a.goesTo(FIRST); a.removes(b)
        assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
        return Triple(a, b, ids)
    }

    private fun Phone.namesThere() = second.files.keys.filter { SyncNames.deviceFolder(it) == me }.toSet()

    // ---- The job without keys ------------------------------------------------------------------------------------------------------------

    /** The question is known, or it is not yet: B came since the last look. Either way the job sends nothing, fetches nothing and removes nothing, and the next opening asks. */
    @Test
    fun theJobHoldsWhileTheQuestionIsOpen() = inBothWorlds { cloud ->
        for (known in listOf(true, false)) {
            for (d in drives.values) d.files.clear()
            val (a, b, ids) = if (known) asked(cloud) else two(cloud).also { (a, b, _) ->
                a.goesTo(SECOND); a.synced(); a.goesTo(FIRST); a.removes(b); assertIs<VaultSyncOutcome.Synced>(a.goesTo(SECOND))
            }
            val mine = a.add()
            a.forGood(ids[0])
            a.lock()
            if (!known) b.goesTo(SECOND)
            val before = second.files.mapValues { it.value.copyOf() }
            assertEquals(RunOutcome.HELD, a.job(), "known $known")
            assertEquals(before.keys, second.files.keys, "known $known")
            assertTrue(before.all { (name, bytes) -> bytes.contentEquals(second.files.getValue(name)) })
            assertNull(a.states.read().drive!!.lastProblem, "no trouble of Drive's")
            assertTrue(a.states.read().asksAboutPhone, "known $known")
            a.unlock()
            if (cloud) assertEquals(FullSyncReason.ASKS_FIRST, assertNotNull(a.opens()).fullSync, "the next opening has to ask, known $known")
            a.asks()
            b.run()
            assertTrue(ids[0] in b.ids, "A's delete waits")
            assertTrue(a.answers(b, share = false))
            a.synced()
            assertTrue(SyncNames.blob(mine) in second.files, "and all goes on after the answer")
            assertFalse(a.states.read().asksAboutPhone)
            a.add(); a.lock()
            assertTrue(a.job() in setOf(RunOutcome.SENT, RunOutcome.LOOKED), "the job goes on too")
            a.unlock()
            assertIs<VaultSyncOutcome.Revoked>(b.run())
            assertTrue(ids[0] in b.ids, "and after Keep it removed it never comes to B")
        }
    }

    /** B comes while the job is sending. What went up stays; the record that names it, and a delete with it, does not go. */
    @Test
    fun theJobLooksAgainBeforeEveryStep() = inBothWorlds { cloud ->
        val (a, b, ids) = two(cloud)
        a.goesTo(SECOND); a.synced(); a.goesTo(FIRST); a.removes(b); assertIs<VaultSyncOutcome.Synced>(a.goesTo(SECOND))
        a.add(); a.add(); a.forGood(ids[0])
        a.lock()
        var came = false
        second.before = { call, name -> if (!came && call == "upload" && name.endsWith(".blob")) { came = true; b.goesTo(SECOND) } }
        val records = second.files.keys.filter { SyncNames.parse(it) is SyncNames.Log }.toSet()
        assertEquals(RunOutcome.HELD, a.job())
        second.before = { _, _ -> }
        assertTrue(came)
        assertEquals(records, second.files.keys.filter { SyncNames.parse(it).let { l -> l is SyncNames.Log && l.device == a.me } }.toSet().plus(records))
        b.run()
        assertTrue(ids[0] in b.ids)
        a.unlock()
        a.asks()
    }

    /** The backup to a folder is no part of this. */
    @Test
    fun theFolderBackupGoesOn() = inBothWorlds { cloud ->
        val (a, _, _) = asked(cloud, photos = 3)
        a.states.update { it.copy(folder = FolderDestinationState("content://folder", "Folder")) }
        val photo = a.add()
        a.lock()
        val folder = TestFolder()
        assertEquals(RunOutcome.DONE, a.job(DestinationKind.FOLDER, folder))
        assertTrue(SyncNames.blob(photo) in folder.files)
        assertEquals(RunOutcome.HELD, a.job())
        assertFalse(SyncNames.blob(photo) in second.files)
        a.unlock()
    }

    // ---- An opening, and what runs out -----------------------------------------------------------------------------------------------------

    /** Lists that a job had fetched before the owner removed B, and B's own records in them: nothing of them counts before the answer. */
    @Test
    fun anOpeningTakesInNothing() = inBothWorlds { cloud ->
        val (a, b, ids) = two(cloud)
        a.goesTo(SECOND); b.goesTo(SECOND)
        repeat(2) { a.synced(); b.synced() }
        a.goesTo(FIRST); a.removes(b)
        b.forGood(ids[0]); b.synced()
        val at = ms
        a.v.forgetWhatDriveHolds()
        val before = a.v.manifest.generation
        val end = a.v.mergeLists(second, a.v.activeSync!!.setId, at, SECOND, now)
        assertIs<ListsMerge.AsksFirst>(end)
        assertEquals(before, a.v.manifest.generation)
        assertTrue(ids[0] in a.ids)
    }

    /** At an unlock without the internet nobody can look, but the state file says that the question is open. */
    @Test
    fun nothingRunsOutAfterAnUnlockWithoutTheInternet() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud)
        a.v.setDeleteAfter(ids[1], ms + DAY_MS)
        a.bins(ids[0])
        a.lock()
        ms += 70 * DAY_MS
        a.unlock()
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        fun runsOut(): Int = (Timers.sweep(a.v, ms) ?: -1) + a.v.purgeExpired(ms)
        assertEquals(0, runsOut())
        if (cloud) a.v.let { v -> v.waitForLists(); a.sync.openFromLists(v) { Timers.sweep(v, ms) } }
        assertNull(a.run())
        assertEquals(0, runsOut())
        assertTrue(ids[0] in a.ids && ids[1] in a.ids)
        second.before = { _, _ -> }
        assertTrue(a.answers(b, share = false))
        assertEquals(0, runsOut(), "not before the sync after the answer")
        a.synced()
        runsOut()
        assertFalse(ids[0] in a.ids || ids[1] in a.ids, "after the answer both run out as ever")
    }

    /** A comes to the second account and the internet goes before it has looked there once. It knows of a removal, so it cannot know yet whether it has to ask. */
    @Test
    fun nothingRunsOutBeforeTheFirstLookOnAnotherAccount() = inBothWorlds { cloud ->
        val (a, b, ids) = two(cloud)
        a.goesTo(SECOND); b.goesTo(SECOND)
        repeat(2) { a.synced(); b.synced() }
        a.goesTo(FIRST); a.removes(b)
        a.v.setDeleteAfter(ids[1], ms + DAY_MS)
        a.bins(ids[0])
        second.before = { _, _ -> throw DestinationException(Problem.UNREACHABLE) }
        assertNull(a.goesTo(SECOND))
        ms += 70 * DAY_MS
        fun runsOut(): Int = (Timers.sweep(a.v, ms) ?: -1) + a.v.purgeExpired(ms)
        assertEquals(0, runsOut())
        a.lock(); a.unlock()
        assertEquals(0, runsOut())
        second.before = { _, _ -> }
        a.asks()
        assertEquals(0, runsOut())
        assertTrue(ids[0] in a.ids && ids[1] in a.ids)
        // One that comes to an account without the removed phone is not held up once it has looked.
        second.files.clear()
        a.synced()
        runsOut()
        assertFalse(ids[0] in a.ids || ids[1] in a.ids)
    }

    /** B took the timer off after it was removed elsewhere, and A cannot know that before the answer. */
    @Test
    fun aTimerThatBTookOffDoesNotRunOut() = inBothWorlds { cloud ->
        val (a, b, ids) = two(cloud)
        a.goesTo(SECOND); b.goesTo(SECOND)
        a.v.setDeleteAfter(ids[0], ms + 10 * DAY_MS)
        repeat(2) { a.synced(); b.synced() }
        a.goesTo(FIRST); a.removes(b)
        assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
        ms += DAY_MS
        b.v.setDeleteAfter(ids[0], 0); b.synced()
        ms += 10 * DAY_MS
        a.asks()
        assertEquals(0, Timers.sweep(a.v, ms))
        assertTrue(ids[0] in a.ids)
        assertTrue(a.answers(b, share = true))
        a.synced()
        assertEquals(0, Timers.sweep(a.v, ms), "B's word counts after Share")
        assertTrue(ids[0] in a.ids)
    }

    /** Drive backup is off, or somewhere else: a question on that account holds up nothing here. */
    @Test
    fun aQuestionOnAnotherAccountHoldsUpNothing() = inBothWorlds { cloud ->
        val (a, _, ids) = asked(cloud)
        a.bins(ids[0])
        ms += 31 * DAY_MS
        assertEquals(0, a.v.purgeExpired(ms))
        assertIs<VaultSyncOutcome.Synced>(a.goesTo(FIRST))
        assertFalse(a.states.read().asksAboutPhone)
        assertFalse(ids[0] in a.ids, "its 30 days are over, and the first account was heard")
    }

    // ---- B comes while A writes ------------------------------------------------------------------------------------------------------------

    /** A long upload: A had looked before it, and B was not there. */
    @Test
    fun bComesDuringAnUpload() = inBothWorlds { cloud ->
        val (a, b, ids) = two(cloud)
        a.removes(b); a.forGood(ids[0]); a.synced()
        var came = false
        second.before = { call, name -> if (!came && call == "upload" && name.endsWith(".blob")) { came = true; b.goesTo(SECOND) } }
        assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
        second.before = { _, _ -> }
        assertTrue(came)
        assertEquals(listOf<String?>("B"), a.about)
        assertEquals(emptySet(), a.namesThere(), "A wrote no record after B came")
        b.synced()
        assertTrue(ids[0] in b.ids)
        assertTrue(a.answers(b, share = false))
        a.synced()
        assertIs<VaultSyncOutcome.Revoked>(b.run())
        assertTrue(ids[0] in b.ids)
    }

    /** B comes when A has told the second account of its delete long since, and A has not looked again. B asks its owner, as any phone does that is new to an account. */
    @Test
    fun bComesAfterTheDeleteWentUp() = inBothWorlds { cloud ->
        for (keep in listOf(true, false)) {
            for (d in drives.values) d.files.clear()
            val (a, b, ids) = two(cloud)
            a.removes(b); a.forGood(ids[0]); a.synced()
            a.goesTo(SECOND); a.synced()
            b.goesTo(SECOND); b.synced()
            assertTrue(ids[0] in b.ids && b.v.hasContainer(ids[0]))
            assertEquals(setOf(ids[0]), b.held)
            ms += 1000
            b.v.decideHeldDeletes(keep, ms)
            b.synced()
            assertEquals(keep, ids[0] in b.ids)
            a.asks()
            a.answers(b, share = true)
            repeat(2) { a.synced(); b.synced() }
            assertEquals(a.ids, b.ids)
            assertEquals(keep, ids[0] in a.ids)
        }
    }

    /** The same after an ordinary change of account, with nobody removed. Then deletes go through as ever. */
    @Test
    fun aPhoneNewToAnAccountAsksBeforeItTakesInDeletes() = inBothWorlds { cloud ->
        val (a, b, ids) = two(cloud)
        a.goesTo(SECOND)
        a.forGood(ids[0]); a.synced()
        assertIs<VaultSyncOutcome.Synced>(b.goesTo(SECOND))
        b.synced()
        assertEquals(setOf(ids[0]), b.held)
        assertTrue(ids[0] in b.ids)
        a.forGood(ids[1]); a.synced(); b.synced()
        assertFalse(ids[1] in b.ids, "B has its place there by now")
        assertEquals(setOf(ids[0]), b.held)
        ms += 1000
        b.v.decideHeldDeletes(keep = false, nowMs = ms)
        b.synced(); a.synced()
        assertEquals(a.ids, b.ids)
    }

    // ---- The answers -----------------------------------------------------------------------------------------------------------------------

    /** "A delete on one deletes on both", also one from before the answer, from either phone. */
    @Test
    fun afterShareTheDeletesFromBeforeCountOnBoth() = inBothWorlds { cloud ->
        for (bFirst in listOf(true, false)) {
            for (d in drives.values) d.files.clear()
            // So many that the question about a big delete stays out of it.
            val (a, b, ids) = two(cloud, photos = 20)
            if (!bFirst) { a.goesTo(SECOND); a.synced(); a.goesTo(FIRST) }
            b.goesTo(SECOND)
            a.removes(b)
            a.forGood(ids[0]); a.bins(ids[1]); a.synced()
            b.forGood(ids[2]); b.bins(ids[3]); b.synced()
            assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
            assertTrue(ids[0] in b.alive && ids[1] in b.alive && ids[2] in a.alive && ids[3] in a.alive, "not before the answer")
            assertTrue(a.answers(b, share = true))
            repeat(3) { a.synced(); b.synced() }
            for (p in listOf(a, b)) {
                assertFalse(ids[0] in p.ids, "deleted on A for good, still on ${p.name}, B there first: $bFirst")
                assertFalse(ids[1] in p.alive, "in Recently deleted on A, not on ${p.name}, B there first: $bFirst")
                assertFalse(ids[2] in p.ids, "deleted on B for good, still on ${p.name}, B there first: $bFirst")
                assertFalse(ids[3] in p.alive, "in Recently deleted on B, not on ${p.name}, B there first: $bFirst")
            }
            assertEquals(a.alive, b.alive)
        }
    }

    /** C shared with B and took in its delete; A kept B removed. The delete comes to A by C, by a sync or by lists, and waits there for the owner. */
    @Test
    fun aDeleteOfBsThatComesByAnotherPhoneWaits() = inBothWorlds { cloud ->
        for (bin in listOf(false, true)) for (keep in listOf(true, false)) for (byLists in if (cloud) listOf(false, true) else listOf(false)) {
            val how = "bin $bin, keep $keep, by lists $byLists"
            for (d in drives.values) d.files.clear()
            val (a, b, ids) = two(cloud)
            val c = Phone("C", cloud).joins(a.v.activeSync!!.setId)
            a.synced(); b.synced()
            for (p in listOf(a, c)) p.goesTo(SECOND)
            a.synced(); c.synced(); a.goesTo(FIRST); c.goesTo(FIRST)
            b.goesTo(SECOND)
            a.removes(b); c.synced()
            if (bin) b.bins(ids[0]) else b.forGood(ids[0])
            b.synced()
            assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
            assertIs<VaultSyncOutcome.AsksFirst>(c.goesTo(SECOND))
            assertTrue(a.answers(b, share = false))
            // C answered before it heard of that.
            assertTrue(c.answers(b, share = true))
            val theirs = second.files.filterKeys { SyncNames.parse(it) is SyncNames.Revoke || SyncNames.parse(it) is SyncNames.Revoked }
            for (name in theirs.keys) second.files.remove(name)
            c.synced(); c.synced()
            second.files += theirs
            assertFalse(ids[0] in c.alive, "$how: C took it in, as asked")
            c.synced()
            if (byLists) { a.lock(); a.job(); a.unlock(); a.opens() } else a.synced()
            if (byLists) assertTrue(ids[0] in a.alive, "$how: the opening took it in")
            a.synced(); a.synced()
            assertTrue(ids[0] in a.alive && a.v.hasContainer(ids[0]), how)
            assertEquals(setOf(ids[0]), a.held, how)
            // C's own 30 days run out, by its own clock then.
            if (bin) { ms += 31 * DAY_MS; c.synced(); c.synced(); a.synced(); assertTrue(ids[0] in a.alive, "$how, after 30 days on C") }
            ms += 1000
            a.v.decideHeldDeletes(keep, ms)
            repeat(2) { a.synced(); c.synced() }
            for (p in listOf(a, c)) assertEquals(keep, ids[0] in p.alive, "$how, on ${p.name}")
            assertEquals(emptySet(), a.held, "$how: asked once")
            // An ordinary delete of C's goes through as ever.
            c.forGood(ids[5]); c.synced(); a.synced()
            assertFalse(ids[5] in a.ids, how)
        }
    }

    /** "Keep" stops half-way and the internet stays away: it counts for nothing, on this account and for B, whatever comes next. */
    @Test
    fun aKeepThatStoppedCountsForNothing() = inBothWorlds { cloud ->
        for (next in listOf("share", "cancel", "asked again", "keep")) {
            for (d in drives.values) d.files.clear()
            val (a, b, _) = asked(cloud)
            var writes = 0
            second.before = { call, _ -> if (call == "write" && ++writes == 2 || writes >= 2) throw DestinationException(Problem.UNREACHABLE) }
            assertTrue(runCatching { a.answers(b, share = false) }.isFailure)
            if (next == "share") assertTrue(runCatching { a.answers(b, share = true) }.getOrNull() != true, "Share cannot count while the half is there")
            if (next == "cancel") assertTrue(runCatching { a.sync.leaveRemoved(a.v, SECOND, b.me) }.getOrNull() != true, "nor can Cancel")
            assertEquals(listOf<String?>("B"), a.about, "still asked")
            second.before = { _, _ -> }
            when (next) {
                "share" -> { assertTrue(a.answers(b, share = true)); a.synced() }
                "cancel" -> { assertTrue(a.sync.leaveRemoved(a.v, SECOND, b.me)); a.goesTo(FIRST) }
                "asked again" -> { a.lock(); a.unlock(); a.asks() }
                "keep" -> { assertTrue(a.answers(b, share = false)); a.synced() }
            }
            if (next == "keep") assertIs<VaultSyncOutcome.Revoked>(b.run())
            else {
                assertIs<VaultSyncOutcome.Synced>(b.run(), next)
                assertTrue(second.files.keys.none { SyncNames.parse(it) is SyncNames.Revoke || SyncNames.parse(it) is SyncNames.Revoked }, next)
            }
        }
    }

    /** B put a photo back after A deleted it, and has its file on Drive alone. "Keep it removed" leaves that file there, also when a job without keys removes A's. */
    @Test
    fun aFileThatBPutBackStaysOnDrive() = inBothWorlds { cloud ->
        for (byJob in if (cloud) listOf(false, true) else listOf(false)) {
            for (d in drives.values) d.files.clear()
            val (a, b, ids) = two(cloud)
            a.goesTo(SECOND); b.goesTo(SECOND)
            a.bins(ids[0], ids[1])
            repeat(2) { a.synced(); b.synced() }
            a.goesTo(FIRST); a.removes(b)
            assertIs<VaultSyncOutcome.AsksFirst>(a.goesTo(SECOND))
            a.forGood(ids[0], ids[1])
            ms += 1000
            b.v.restore(listOf(ids[0])); b.synced()
            assertEquals(setOf(ids[0]), b.v.freed(second, SECOND, listOf(ids[0]), SyncDevice("B", SyncDevice.ANDROID, 0, 0), now))
            b.synced()
            assertTrue(a.answers(b, share = false))
            if (byJob) repeat(2) { a.lock(); a.job(); a.unlock(); a.opens() } else repeat(3) { a.synced() }
            assertTrue(SyncNames.blob(ids[0]) in second.files, "the only file of a photo that B shows, by a job: $byJob")
            if (!byJob) assertFalse(SyncNames.blob(ids[1]) in second.files, "B did not put that one back")
            repeat(2) { a.synced() }
            assertTrue(SyncNames.blob(ids[0]) in second.files)
            assertFalse(SyncNames.blob(ids[1]) in second.files)
        }
    }

    // ---- The state file ------------------------------------------------------------------------------------------------------------------

    /** A repair that finds no index: the state file still knows of B, and the first sync after it asks. */
    @Test
    fun afterALostIndexTheStateFileStillKnows() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud)
        assertEquals(RemovedPhones(mapOf(b.me.toHex() to a.v.activeSync!!.revokedAfter(b.me)!!), SECOND), a.states.read().removed)
        a.losesItsIndex()
        assertNull(a.v.activeSync)
        b.forGood(ids[0]); b.synced()
        a.asks()
        assertTrue(ids[0] in a.ids)
        assertTrue(a.answers(b, share = false))
        a.synced()
        assertTrue(ids[0] in a.ids)
        assertIs<VaultSyncOutcome.Revoked>(b.run())
    }

    /** What "Share" ends does not come back from the file, and what is known is known also with Drive backup off. */
    @Test
    fun theStateFileFollowsTheIndex() = inBothWorlds { cloud ->
        val (a, b, _) = asked(cloud)
        val removed = a.states.read().removed.phones
        a.states.update { it.copy(drive = null) }
        assertEquals(removed, a.states.read().removed.phones)
        assertFalse(a.states.read().asksAboutPhone)
        a.states.update { it.copy(drive = DriveDestinationState(SECOND, qualityAsked = true)) }
        assertTrue(a.answers(b, share = true))
        a.synced()
        assertEquals(RemovedPhones(), a.states.read().removed)
        a.losesItsIndex()
        assertIs<VaultSyncOutcome.Synced>(a.run())
        assertEquals(RemovedPhones(), a.states.read().removed)
    }

    /** A phone that was itself removed and joins again keeps what it knew of B, and takes its own mark for nobody else's. */
    @Test
    fun aPhoneThatJoinsAgainStillAsks() = inBothWorlds { cloud ->
        val (a, b, _) = asked(cloud)
        val c = Phone("C", cloud).joins(a.v.activeSync!!.setId, SECOND)
        c.removes(a)
        val was = a.me
        // Removed there itself: that comes before any question.
        assertIs<VaultSyncOutcome.Revoked>(a.run())
        a.v.markTakenOverRead()
        a.states.update { it.copy(drive = DriveDestinationState(SECOND, qualityAsked = true)) }
        a.asks()
        assertEquals(setOf(b.me), a.v.manifest.sync!!.revoked.map { it.deviceId }.toSet())
        assertFalse(was == a.me)
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
