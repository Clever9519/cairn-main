package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Step 4 of cloud storage. The owner removed B from the backup on one Google account, and B backs up on the other one: only the owner's answer removes it there
 * too, or shares that backup with it. And what a phone still lists once its old backup is gone.
 *
 * Every test runs with the switch for cloud items off and on: a removed phone is in the app of today.
 */
class RemovedPhoneTest {

    private val first = TestDrive()
    private val second = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = manifest.sync!!.deviceId
    private val UnlockedVaultV2.ids get() = manifest.items.map { it.id }.toSet()

    private fun UnlockedVaultV2.sync(name: String, on: TestDrive, cloud: Boolean): VaultSyncOutcome {
        ms += 1000
        syncClock = now
        return syncWithSet(on, device(name), now, null, place = if (on === first) FIRST else SECOND, cloudItems = cloud, smallFiles = 0L)
    }

    private fun UnlockedVaultV2.add(): ObjectId = addItem(
        NewItemV2(com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG.jpg"),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
    ).id

    private fun UnlockedVaultV2.goTo(name: String, on: TestDrive, cloud: Boolean): VaultSyncOutcome {
        forgetWhatDriveHolds()
        return sync(name, on, cloud)
    }

    /** A and B share the backup on the first account, five photos in it, and all is sent and read. */
    private fun two(cloud: Boolean, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, five: List<ObjectId>) -> Unit) {
        for (d in listOf(first, second)) d.files.clear()
        TestVaultsV2.create(MemoryFileSystem()).use { a ->
            a.syncClock = now
            a.attachToSet(first, setId, now)
            val five = List(5) { a.add() }
            a.sync("A", first, cloud)
            TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(first, setId, p)).use { source ->
                    VaultStoreV2(MemoryFileSystem()).joinFromSet(
                        first, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = false, now = now,
                    ).first
                }
            }.use { b ->
                b.sync("B", first, cloud)
                a.sync("A", first, cloud)
                then(a, b, five)
            }
        }
    }

    private fun removesB(a: UnlockedVaultV2, b: UnlockedVaultV2) = a.removeSyncDevice(first, b.me, a.manifest.sync!!.seenFrom(b.me), now)

    private fun inBothWorlds(test: (cloud: Boolean, how: String) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            val how = "cloud items ${if (cloud) "on" else "off"}"
            runCatching { test(cloud, how) }.exceptionOrNull()?.let { "$how: ${it.message}" }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    /** Whom A's owner is asked about after a sync that ended with this. */
    private fun VaultSyncOutcome.asked(): List<String?> = when (this) {
        is VaultSyncOutcome.AsksFirst -> about.map { it.info?.name }
        is VaultSyncOutcome.Synced -> askAbout.map { it.info?.name }
        else -> throw AssertionError("$this")
    }

    /** B was removed on the first account, and both are on the second one now: [bFirst], B was there before A came. [then] gets A's last sync. */
    private fun bothOnTheSecond(cloud: Boolean, bFirst: Boolean, then: (a: UnlockedVaultV2, b: UnlockedVaultV2, five: List<ObjectId>, last: VaultSyncOutcome) -> Unit) = two(cloud) { a, b, five ->
        if (bFirst) b.goTo("B", second, cloud)
        removesB(a, b)
        a.sync("A", first, cloud)
        if (!bFirst) { a.goTo("A", second, cloud); b.goTo("B", second, cloud) }
        then(a, b, five, if (bFirst) a.goTo("A", second, cloud) else a.sync("A", second, cloud))
    }

    private fun inBothOrders(test: (a: UnlockedVaultV2, b: UnlockedVaultV2, five: List<ObjectId>, last: VaultSyncOutcome, cloud: Boolean, bFirst: Boolean) -> Unit) = inBothWorlds { cloud, _ ->
        for (bFirst in listOf(true, false)) try {
            bothOnTheSecond(cloud, bFirst) { a, b, five, last -> test(a, b, five, last, cloud, bFirst) }
        } catch (e: AssertionError) {
            throw AssertionError("B there first: $bFirst: ${e.message}", e)
        }
    }

    /** Nothing says on the second account that B is removed, and its own backup there goes on. */
    private fun assertStillBacksUp(b: UnlockedVaultV2, cloud: Boolean) {
        assertFalse(SyncNames.revoked(b.me) in second.files, "B was removed here too, and nobody asked")
        assertTrue(second.files.keys.none { SyncNames.parse(it) is SyncNames.Revoke }, "a record here says that B is removed")
        val photo = b.add()
        assertIs<VaultSyncOutcome.Synced>(b.sync("B", second, cloud))
        assertTrue(SyncNames.blob(photo) in second.files, "B's backup stopped")
    }

    // ---- A phone that was removed on the other account -------------------------------------------------------

    /** B went to the second account before it was removed on the first, and A comes there after. */
    @Test
    fun aPhoneRemovedOnOneAccountIsNotRemovedOnTheOtherWhereItWasFirst() = inBothWorlds { cloud, _ ->
        two(cloud) { a, b, _ ->
            b.goTo("B", second, cloud)
            removesB(a, b)
            a.sync("A", first, cloud)
            val before = second.files.keys.toSet()
            a.goTo("A", second, cloud)
            assertStillBacksUp(b, cloud)
            assertEquals(emptySet(), before - second.files.keys, "nothing of B's leaves")
        }
    }

    /** A is on the second account already, and B comes there after, without having heard that it was removed on the first. */
    @Test
    fun aPhoneRemovedOnOneAccountIsNotRemovedOnTheOtherWhereItComesLater() = inBothWorlds { cloud, _ ->
        two(cloud) { a, b, _ ->
            removesB(a, b)
            a.sync("A", first, cloud)
            a.goTo("A", second, cloud)
            b.goTo("B", second, cloud)
            a.sync("A", second, cloud)
            assertStillBacksUp(b, cloud)
        }
    }

    /** Coming to the account where B is, A tells it nothing before the answer: a delete of A's would reach B, and B may be kept removed. */
    @Test
    fun nothingGoesToTheRemovedPhoneBeforeTheAnswer() = inBothWorlds { cloud, _ ->
        two(cloud) { a, b, five ->
            b.goTo("B", second, cloud)
            removesB(a, b)
            a.deleteForGood(listOf(five[0]))
            a.sync("A", first, cloud)
            a.goTo("A", second, cloud)
            assertTrue(second.files.keys.none { SyncNames.deviceFolder(it) == a.me }, "A wrote to B's backup before anybody was asked")
            b.sync("B", second, cloud)
            assertTrue(five[0] in b.ids, "a delete of A's reached B")
        }
    }

    /** Nor does anything of B's come to A before the answer. */
    @Test
    fun nothingComesFromTheRemovedPhoneBeforeTheAnswer() = inBothWorlds { cloud, _ ->
        for (isFirst in listOf(true, false)) two(cloud) { a, b, five ->
            if (isFirst) b.goTo("B", second, cloud)
            removesB(a, b)
            a.sync("A", first, cloud)
            if (!isFirst) { a.goTo("A", second, cloud); b.goTo("B", second, cloud) }
            val photo = b.add()
            b.deleteForGood(listOf(five[1]))
            b.sync("B", second, cloud)
            if (isFirst) a.goTo("A", second, cloud) else a.sync("A", second, cloud)
            assertEquals(five.toSet(), a.ids, "B is there first: $isFirst")
            assertFalse(photo in a.ids)
        }
    }

    /** Also where A was first and has its place there: its own backup pauses until the answer, and what is new on it goes up after that. */
    @Test
    fun theOwnerIsAskedInBothOrdersAndAtEverySyncUntilTheAnswer() = inBothOrders { a, b, five, last, cloud, _ ->
        assertIs<VaultSyncOutcome.AsksFirst>(last)
        assertEquals(listOf<String?>("B"), last.asked())
        val before = second.files.keys.toSet()
        val generation = a.manifest.generation
        repeat(2) { assertEquals(listOf<String?>("B"), a.sync("A", second, cloud).asked()) }
        assertEquals(before, second.files.keys.toSet())
        assertEquals(generation, a.manifest.generation, "nothing changed")
        val mine = a.add()
        assertEquals(listOf<String?>("B"), a.sync("A", second, cloud).asked())
        assertEquals(before, second.files.keys.toSet(), "a new photo stays on A")
        assertTrue(a.hasContainer(mine))
        assertStillBacksUp(b, cloud)
        assertTrue(a.ids.containsAll(five))
        assertTrue(a.keepRemovedHere(second, b.me, now))
        assertIs<VaultSyncOutcome.Synced>(a.sync("A", second, cloud))
        assertTrue(SyncNames.blob(mine) in second.files, "and goes up after the answer")
    }

    @Test
    fun sharedBothShowTheSameAndADeleteOnOneDeletesOnBoth() = inBothOrders { a, b, five, _, cloud, _ ->
        val before = b.add()
        b.sync("B", second, cloud)
        a.sync("A", second, cloud)
        assertFalse(before in a.ids)
        assertTrue(a.shareWithRemoved(b.me))
        assertFalse(a.shareWithRemoved(b.me), "answered")
        val fromA = a.add()
        val fromB = b.add()
        repeat(2) { b.sync("B", second, cloud); assertEquals(emptyList(), a.sync("A", second, cloud).asked()) }
        b.sync("B", second, cloud)
        val all = five.toSet() + before + fromA + fromB
        for (v in listOf(a, b)) assertEquals(all, v.ids)
        assertTrue(cloud || a.hasContainer(before) && a.hasContainer(fromB) && b.hasContainer(fromA))
        a.deleteForGood(listOf(five[0]))
        b.deleteForGood(listOf(five[1]))
        repeat(2) { b.sync("B", second, cloud); a.sync("A", second, cloud) }
        for (v in listOf(a, b)) assertEquals(all - five[0] - five[1], v.ids)
        repeat(2) { b.sync("B", second, cloud); a.sync("A", second, cloud) }
        for (id in five.take(2)) assertFalse(SyncNames.blob(id) in second.files, "and its file goes, as between any two phones")
        assertStillBacksUp(b, cloud)
    }

    /** What B deleted before the answer counts too, but a big delete is asked about like any other phone's. */
    @Test
    fun sharedABigDeleteFromBeforeIsAskedAbout() = inBothOrders { a, b, five, _, cloud, _ ->
        b.deleteForGood(five.take(3))
        b.sync("B", second, cloud)
        a.shareWithRemoved(b.me)
        a.sync("A", second, cloud)
        assertEquals(five.toSet(), a.ids)
        assertEquals(five.take(3).toSet(), a.manifest.sync!!.heldDeletes?.ops.orEmpty().map { it.targetItem }.toSet())
    }

    @Test
    fun keptRemovedItStopsBackingUpAndNothingOnItIsDeleted() = inBothOrders { a, b, five, _, cloud, _ ->
        val mine = b.add()
        assertTrue(a.keepRemovedHere(second, b.me, now))
        assertTrue(SyncNames.revoked(b.me) in second.files && SyncNames.revoke(a.me, b.me) in second.files)
        assertEquals(emptyList(), a.sync("A", second, cloud).asked())
        assertTrue(SyncNames.info(a.me) in second.files, "A's own backup goes on")
        a.deleteForGood(listOf(five[0]))
        a.sync("A", second, cloud)
        val before = second.files.keys.toSet()
        assertIs<VaultSyncOutcome.Revoked>(b.sync("B", second, cloud))
        assertEquals(before, second.files.keys.toSet(), "B writes nothing more")
        assertEquals(five.toSet() + mine, b.ids, "nothing on it is deleted")
        assertTrue((five + mine).all { b.hasContainer(it) })
        assertEquals(five.drop(1).toSet(), a.ids, "nothing of it came")
    }

    /** Drive does not answer: then nothing is answered either, and the owner is asked again. */
    @Test
    fun withNoInternetNothingIsAnswered() = inBothOrders { a, b, _, _, cloud, _ ->
        second.before = { _, _ -> throw com.cairnlabs.core.backup.set.DestinationException(com.cairnlabs.core.backup.set.Problem.UNREACHABLE) }
        assertTrue(runCatching { a.keepRemovedHere(second, b.me, now) }.isFailure)
        second.before = { _, _ -> }
        assertEquals(listOf<String?>("B"), a.sync("A", second, cloud).asked())
        assertStillBacksUp(b, cloud)
    }

    /** Shared on the second account, removed on the first: each set says so of itself. Coming back from there A knows of the removal again, and asks again. */
    @Test
    fun afterAVisitToTheFirstAccountTheOwnerIsAskedAgain() = inBothOrders { a, b, five, _, cloud, _ ->
        a.shareWithRemoved(b.me)
        a.sync("A", second, cloud); b.sync("B", second, cloud); a.sync("A", second, cloud)
        assertEquals(emptyList(), a.goTo("A", first, cloud).asked())
        val r = a.goTo("A", second, cloud)
        assertIs<VaultSyncOutcome.AsksFirst>(r, "A has its place there, and waits all the same")
        assertEquals(listOf<String?>("B"), r.asked())
        assertStillBacksUp(b, cloud)
        a.shareWithRemoved(b.me)
        a.sync("A", second, cloud); b.sync("B", second, cloud)
        assertEquals(a.ids, b.ids)
        assertTrue(a.ids.containsAll(five))
    }

    /** While A waits for the answer it takes no file from the second account that B may still need. */
    @Test
    fun noFileLeavesBeforeTheAnswer() = inBothWorlds { cloud, _ ->
        bothOnTheSecond(cloud, bFirst = false) { a, b, five, _ ->
            a.deleteForGood(listOf(five[0]))
            repeat(3) { a.sync("A", second, cloud); b.sync("B", second, cloud) }
            assertTrue(SyncNames.blob(five[0]) in second.files)
            a.keepRemovedHere(second, b.me, now)
            repeat(2) { a.sync("A", second, cloud) }
            assertFalse(SyncNames.blob(five[0]) in second.files, "removed, B keeps nothing there")
        }
    }

    /**
     * B's backup goes on, so what B says there after it was removed elsewhere counts for A's deletes: here a change that keeps the photo, whose only file is on the
     * account. Neither A's sync nor a job without keys may take that file away.
     */
    @Test
    fun aPhotoThatTheRemovedPhoneKeptKeepsItsOnlyFile() = inBothWorlds { cloud, how ->
        two(cloud) { a, b, five ->
            a.goTo("A", second, cloud)
            b.goTo("B", second, cloud)
            repeat(2) { a.sync("A", second, cloud); b.sync("B", second, cloud) }
            val photo = five[0]
            assertEquals(setOf(photo), b.freed(second, SECOND, listOf(photo), device("B"), now))
            a.sync("A", second, cloud)
            a.goTo("A", first, cloud)
            removesB(a, b)
            assertEquals(listOf<String?>("B"), a.goTo("A", second, cloud).asked())
            ms += 1000
            a.deleteForGood(listOf(photo))
            a.sync("A", second, cloud)
            ms += 1000
            b.setCaption(photo, "mine")
            repeat(2) { b.sync("B", second, cloud) }
            repeat(2) {
                a.sync("A", second, cloud)
                val job = a.sealNotes(null, null, SECOND, needsSync = false, ms) { ByteArray(it) }?.remove
                val b1 = job?.phones?.single { it.id == b.me }
                assertTrue(b1 == null || b1.inSet && b1.upTo == null, "a job would not look at what B said since: $how")
                b.sync("B", second, cloud)
            }
            assertTrue(SyncNames.blob(photo) in second.files, "the only file of a photo that B has: $how")
            assertTrue(photo in b.ids && photo in b.listedOn(SECOND))
            assertTrue(a.shareWithRemoved(b.me))
            repeat(2) { a.sync("A", second, cloud); b.sync("B", second, cloud) }
            assertTrue(photo in a.ids, "shared, A has it again: $how")
            assertTrue(SyncNames.blob(photo) in second.files)
        }
    }

    /** §26.8: a photo that B took out of Recently deleted does not go at A when its 30 days are over, while A may not take in what B says. */
    @Test
    fun aRestoreOnTheRemovedPhoneIsWaitedFor() = inBothWorlds { cloud, how ->
        two(cloud) { a, b, five ->
            a.goTo("A", second, cloud)
            b.goTo("B", second, cloud)
            a.moveToRecentlyDeleted(listOf(five[0]), ms)
            repeat(2) { a.sync("A", second, cloud); b.sync("B", second, cloud) }
            a.goTo("A", first, cloud)
            removesB(a, b)
            a.goTo("A", second, cloud)
            ms += 20 * DAY_MS
            b.restore(listOf(five[0]))
            b.sync("B", second, cloud)
            ms += 11 * DAY_MS
            a.sync("A", second, cloud)
            assertTrue(five[0] in a.ids, "it went, though B says something that A has not read: $how")
            a.shareWithRemoved(b.me)
            a.sync("A", second, cloud)
            assertEquals(0L, a.manifest.items.single { it.id == five[0] }.deletedAt, how)
        }
    }

    /** On the account where the owner removed it, B stays removed, whatever the other one says. */
    @Test
    fun onTheAccountWhereItWasRemovedItStaysRemoved() = inBothWorlds { cloud, _ ->
        two(cloud) { a, b, five ->
            removesB(a, b)
            a.sync("A", first, cloud)
            assertIs<VaultSyncOutcome.Revoked>(b.sync("B", first, cloud))
            assertEquals(five.toSet(), b.ids, "nothing on it is deleted")
        }
    }

    // ---- A list whose backup is gone (seed 781860355 of [BackupOnlyRandomTest]) --------------------------------

    /**
     * B has three photos only in the backup on the first account when it is removed there, and joins again on the second. The owner deletes those photos on A, and later the
     * whole backup on the first account: nobody waits for B there. B changed all three after that. Back on the first account it must not go on listing what the owner deleted and
     * nobody has.
     */
    @Test
    fun whatTheOwnerDeletedIsNotListedOnceItsBackupIsGone() = inBothWorlds { cloud, _ ->
        two(cloud) { a, b, five ->
            val three = five.take(3)
            assertEquals(three.toSet(), b.freed(first, FIRST, three, device("B"), now))
            a.sync("A", first, cloud)
            removesB(a, b)
            assertIs<VaultSyncOutcome.Revoked>(b.sync("B", first, cloud))
            for (id in three) { ms += 1000; a.deleteForGood(listOf(id)) }
            a.sync("A", first, cloud)
            assertTrue(three.none { SyncNames.blob(it) in first.files }, "nobody waits for B any more")

            a.goTo("A", second, cloud)
            b.forgetWhatDriveHolds()
            b.attachToSet(second, setId, now)
            ms += 1000
            for (id in three) b.setCaption(id, "mine")
            repeat(2) { b.sync("B", second, cloud); a.sync("A", second, cloud) }
            first.files.clear() // "turn off and delete" on the first account
            a.goTo("A", first, cloud)

            b.goTo("B", first, cloud)
            b.sync("B", first, cloud)
            val r = assertIs<VaultSyncOutcome.Synced>(b.sync("B", first, cloud))
            val listed = b.manifest.backupOnly.flatMap { h -> h.items.map { it.id } }
            assertTrue(three.none { it in listed }, "still listed: ${three.count { it in listed }} photos whose backup is gone, ${r.missingFromBackup} said to be missing")
            assertEquals(five.drop(3).toSet(), b.ids)
            repeat(2) { a.sync("A", first, cloud); b.sync("B", first, cloud) }
            for (v in listOf(a, b)) assertEquals(five.drop(3).toSet(), v.ids, "it came back")
        }
    }

    private fun UnlockedVaultV2.listedOn(account: String) = manifest.backupOnly.filter { it.place == account }.flatMap { h -> h.items.map { it.id } }.toSet()

    /**
     * What the seed itself came to: B lists the photos on both accounts, and neither has them. One account alone cannot say that of the other, so each takes away what the list
     * says of itself, and the last one the photo. With a big delete still waiting for the answer too: "Keep" could keep nothing of them.
     */
    @Test
    fun whatNeitherAccountHasIsNotListedForTheOthersSake() = inBothWorlds { cloud, how ->
        for (asked in listOf(false, true)) for (onSecond in listOf(false, true)) two(cloud) { a, b, five ->
            val three = five.take(3)
            b.freed(first, FIRST, three, device("B"), now)
            a.sync("A", first, cloud)
            // The second account had them once, and B still says so.
            b.commitIndex(
                b.manifest.copy(generation = b.manifest.generation + 1, backupOnly = b.manifest.backupOnly + BackupHold(BackupHold.DRIVE, setId, SECOND, three.map { HeldItem(it) })),
                recordSync = false,
            )
            removesB(a, b)
            assertIs<VaultSyncOutcome.Revoked>(b.sync("B", first, cloud))
            val files = three.associateWith { first.files.getValue(SyncNames.blob(it)) }
            for (id in three) { ms += 1000; a.deleteForGood(listOf(id)) }
            a.sync("A", first, cloud)
            a.goTo("A", second, cloud)
            b.forgetWhatDriveHolds()
            b.attachToSet(second, setId, now)
            ms += 1000
            for (id in three) b.setCaption(id, "mine")
            if (onSecond) for ((id, bytes) in files) second.files[SyncNames.blob(id)] = bytes
            if (asked) { a.deleteForGood(five.drop(3)); a.sync("A", second, cloud) }
            repeat(2) { b.sync("B", second, cloud); a.sync("A", second, cloud) }
            assertEquals(asked, b.manifest.sync!!.heldDeletes != null)
            val why = "$how, asked $asked, on the second account $onSecond"
            if (onSecond) assertEquals(three.toSet(), b.listedOn(SECOND), "they are there: $why")
            first.files.clear()
            a.goTo("A", first, cloud)
            b.goTo("B", first, cloud)
            if (asked) { b.decideHeldDeletes(keep = true, nowMs = ms) }
            repeat(3) { b.sync("B", first, cloud); a.sync("A", first, cloud) }
            if (onSecond) {
                // B's change brought them back there, for every phone.
                assertEquals(three.toSet(), b.listedOn(SECOND), "still on the second: $why")
                assertTrue(b.ids.containsAll(three), why)
                b.goTo("B", second, cloud)
                for (id in three) assertTrue(b.isBack(second, id), "it comes back from there: $why")
            } else {
                assertEquals(emptySet(), b.listedOn(FIRST).intersect(three.toSet()), "gone from the first: $why")
                // With cloud items nothing goes while an answer is awaited, as before: the second account had no say yet.
                if (cloud && asked) { b.goTo("B", second, cloud); b.sync("B", second, cloud) }
                assertTrue(three.none { it in b.ids }, "still shown: $why")
                assertTrue(three.none { it in a.ids }, "it came back: $why")
            }
        }
    }

    /** "Keep it removed" writes to the set before this phone has a place in it: what it lists there is looked at all the same, and all of it, or the sync ends. */
    @Test
    fun afterKeepRemovedTheListIsLookedAtToo() = inBothWorlds { cloud, how ->
        two(cloud) { a, b, _ ->
            val many = List(30) { a.add() }
            repeat(2) { a.sync("A", first, cloud); b.sync("B", first, cloud) }
            b.goTo("B", second, cloud)
            removesB(a, b)
            assertEquals(many.toSet(), a.freed(first, FIRST, many, device("A"), now))
            // The second account had them once, by A's list; A changed them since the owner deleted them on B.
            a.commitIndex(a.manifest.copy(generation = a.manifest.generation + 1, backupOnly = listOf(BackupHold(BackupHold.DRIVE, setId, SECOND, many.map { HeldItem(it) }))), recordSync = false)
            for (id in many) { ms += 1000; b.deleteForGood(listOf(id)); b.sync("B", second, cloud) }
            ms += 1000
            assertEquals(listOf<String?>("B"), a.goTo("A", second, cloud).asked())
            a.keepRemovedHere(second, b.me, now)
            // B's own records count no more, and A holds the change that would bring them back: so its purges, as if A had read them on the first account.
            val purges = b.manifest.sync!!.meta.purged
            val s = a.manifest.sync!!
            val later = ms * 65_536L
            val items = a.manifest.items.filter { it.id in many }
            a.commitIndex(
                a.manifest.copy(
                    generation = a.manifest.generation + 1,
                    sync = s.copy(
                        meta = s.meta.copy(items = s.meta.items.map { m -> if (m.id in many) m.copy(clocks = m.clocks.map { it.copy(clock = later) }) else m }, purged = purges),
                        clock = maxOf(s.clock, later),
                        pending = com.cairnlabs.core.format.v2.SyncChange(items.map { com.cairnlabs.core.format.v2.SyncOp.putItem(it, later, null) }),
                    ),
                ),
                recordSync = false,
            )
            second.before = { call, _ -> if (call == "find") throw com.cairnlabs.core.backup.set.DestinationException(com.cairnlabs.core.backup.set.Problem.UNREACHABLE) }
            runCatching { a.sync("A", second, cloud) }
            second.before = { _, _ -> }
            repeat(3) { a.sync("A", second, cloud) }
            assertEquals(emptySet(), a.listedOn(SECOND), "still listed: $how")
            assertTrue(many.none { it in a.ids }, how)
        }
    }

    /** The same way round, but the owner deleted nothing: the photos stay listed, and come back once a phone that has them backs up there again. */
    @Test
    fun whatTheOwnerDidNotDeleteStaysListedAndComesBack() = inBothWorlds { cloud, _ ->
        two(cloud) { a, b, five ->
            val three = five.take(3)
            assertEquals(three.toSet(), b.freed(first, FIRST, three, device("B"), now))
            a.sync("A", first, cloud)
            removesB(a, b)
            assertIs<VaultSyncOutcome.Revoked>(b.sync("B", first, cloud))
            b.forgetWhatDriveHolds()
            b.attachToSet(second, setId, now)
            b.sync("B", second, cloud)
            first.files.clear()
            b.goTo("B", first, cloud)
            assertEquals(five.toSet(), b.ids)
            assertTrue(three.all { id -> b.manifest.backupOnly.any { h -> h.items.any { it.id == id } } }, "still listed: A has them")
            a.goTo("A", first, cloud)
            b.sync("B", first, cloud)
            for (id in three) assertTrue(b.isBack(first, id))
            assertEquals(five.toSet(), b.ids)
        }
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
