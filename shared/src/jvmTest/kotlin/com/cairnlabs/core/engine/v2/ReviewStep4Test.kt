package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.IndexFileV2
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
import kotlin.test.assertTrue

/**
 * The second review of step 4 (docs/REVIEW_STEP_4.md): one or more tests for each of its faults 1 to 6. **They fail on purpose** until the fault is fixed: the
 * number in a test's name is the fault's number in the review. Each one runs with the switch for cloud items off and on and says which of the two failed.
 */
class ReviewStep4Test {

    private val drives = linkedMapOf(FIRST to TestDrive(), SECOND to TestDrive())
    private val first get() = drives.getValue(FIRST)
    private val second get() = drives.getValue(SECOND)
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean, val disk: MemoryFileSystem = MemoryFileSystem()) {
        lateinit var v: UnlockedVaultV2
        var on = FIRST
        val drive get() = drives.getValue(on)
        val me get() = v.manifest.sync!!.deviceId
        val ids get() = v.manifest.items.map { it.id }.toSet()
        val alive get() = v.manifest.items.filter { it.deletedAt == 0L }.map { it.id }.toSet()
        val device get() = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

        fun sync(): VaultSyncOutcome { ms += 1000; v.syncClock = now; return v.syncWithSet(drive, device, now, null, place = on, cloudItems = cloud, smallFiles = 0L) }
        fun goTo(to: String): VaultSyncOutcome { v.forgetWhatDriveHolds(); on = to; return sync() }
        fun add(): ObjectId {
            ms += 1000
            return v.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG.jpg"),
                TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
            ).id
        }
        fun forGood(vararg id: ObjectId) { ms += 1000; v.deleteForGood(id.toList()) }
        fun removes(b: Phone) { ms += 1000; v.removeSyncDevice(drive, b.me, v.manifest.sync!!.seenFrom(b.me), now) }
        fun keeps(b: Phone): Boolean { ms += 1000; return v.keepRemovedHere(drive, b.me, now) }
        fun shares(b: Phone): Boolean { ms += 1000; return v.shareWithRemoved(b.me) }

        /** The index cannot be read any more: "Forgot PIN" with the 12 words, and Drive backup goes on. */
        fun losesItsIndex() {
            val area = v.area
            // What the app's state file says beside the index ([com.cairnlabs.core.backup.auto.RemovedPhones]; RemovedPhonePauseTest has the file itself).
            val removed = v.manifest.sync!!.revoked.associate { it.deviceId to it.upto }
            v.lock()
            disk.writeDurably("vault/index", disk.readBytes("vault/index").also { b ->
                val record = IndexFileV2.parse(b).recordLength
                for (i in 0 until 200) b[16 + area * record + i] = (b[16 + area * record + i].toInt() xor 0x55).toByte()
            })
            val r = TestVaultsV2.phrase().use { words -> VaultStoreV2(disk).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
            assertTrue(r.rebuiltIndex)
            v = r.vault
            v.syncClock = now
            v.attachToSet(drive, setId, now)
            v.rememberRemoved(removed)
        }
    }

    private fun joins(name: String, cloud: Boolean, on: String): Phone {
        ms += 1000
        val p = Phone(name, cloud)
        p.on = on
        p.v = TestVaultsV2.phrase().use { words ->
            assertNotNull(JoinSource.fromKeys(p.drive, setId, words)).use { source ->
                VaultStoreV2(p.disk).joinFromSet(p.drive, source, words, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, p.device, replace = false, now = now).first
            }
        }
        p.v.syncClock = now
        p.sync()
        return p
    }

    private fun begin(cloud: Boolean, photos: Int = 10): Triple<Phone, Phone, List<ObjectId>> {
        for (d in drives.values) { d.files.clear(); d.before = { _, _ -> }; d.after = { _, _ -> } }
        val a = Phone("A", cloud)
        a.v = TestVaultsV2.create(a.disk)
        a.v.syncClock = now
        a.v.attachToSet(first, setId, now)
        val ids = List(photos) { a.add() }
        a.sync()
        val b = joins("B", cloud, FIRST)
        a.sync(); b.sync()
        return Triple(a, b, ids)
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            runCatching { test(cloud) }.exceptionOrNull()?.let { "CLOUD_ITEMS ${if (cloud) "ON" else "OFF"}: ${it::class.simpleName} ${it.message}" }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    private fun VaultSyncOutcome.asked(): List<String?> = when (this) {
        is VaultSyncOutcome.AsksFirst -> about.map { it.info?.name }
        is VaultSyncOutcome.Synced -> askAbout.map { it.info?.name }
        else -> throw AssertionError("$this")
    }

    // ---- Fault 1: a delete on A takes the photo from B before the answer -------------------------------------

    /** A is on the second account first, B comes later and the question is open. A deletes a photo; then the owner keeps B removed. */
    @Test
    fun fault1_aDeleteHereTakesThePhotoFromBWhileTheQuestionIsOpen() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.removes(b); a.sync()
        a.goTo(SECOND)
        b.goTo(SECOND)
        assertEquals(listOf<String?>("B"), a.sync().asked())
        a.forGood(ids[0])
        assertEquals(listOf<String?>("B"), a.sync().asked(), "still not answered")
        b.sync()
        assertTrue(a.keeps(b)); a.sync()
        assertTrue(ids[0] in b.ids && b.v.hasContainer(ids[0]), "B lost a photo before the owner answered, and then kept it removed")
    }

    /** The same with a delete made on the first account, by a phone that had a place on the second one from before. */
    @Test
    fun fault1_aDeleteMadeOnTheFirstAccountTakesItToo() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.goTo(SECOND); a.goTo(FIRST)
        b.goTo(SECOND)
        a.removes(b)
        a.forGood(ids[0]); a.sync()
        assertEquals(listOf<String?>("B"), a.goTo(SECOND).asked())
        b.sync()
        assertTrue(ids[0] in b.ids, "B lost a photo and the question was never answered")
    }

    /** The same with a delete that only goes to Recently deleted. */
    @Test
    fun fault1_aDeleteIntoRecentlyDeletedToo() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.goTo(SECOND); b.goTo(SECOND)
        repeat(2) { a.sync(); b.sync() }
        a.goTo(FIRST); a.removes(b)
        assertEquals(listOf<String?>("B"), a.goTo(SECOND).asked())
        ms += 1000; a.v.moveToRecentlyDeleted(listOf(ids[0]), ms)
        assertEquals(listOf<String?>("B"), a.sync().asked(), "still not answered")
        b.sync()
        assertTrue(ids[0] in b.alive, "A's delete put B's photo into Recently deleted, and the owner has not answered")
    }

    // ---- Fault 2: B's delete reaches A through a third phone -------------------------------------------------

    /** 2a. The question about B is open on A. B deleted a photo after it was removed. C, a phone that only knows the second account, brings that delete to A. */
    @Test
    fun fault2a_aThirdPhoneBringsBsDeleteWhileTheQuestionIsOpen() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.goTo(SECOND); b.goTo(SECOND)
        repeat(2) { a.sync(); b.sync() }
        a.goTo(FIRST)
        a.removes(b)
        assertEquals(listOf<String?>("B"), a.goTo(SECOND).asked())
        b.forGood(ids[0]); b.sync()
        a.sync()
        assertTrue(ids[0] in a.ids, "straight from B it waits: right")
        val c = joins("C", cloud, SECOND)
        assertFalse(ids[0] in c.ids)
        assertEquals(listOf<String?>("B"), a.sync().asked(), "still not answered")
        assertTrue(ids[0] in a.ids && a.v.hasContainer(ids[0]), "A lost a photo that B deleted after it was removed, and the owner has not answered")
    }

    /** 2a with a delete that only goes to Recently deleted. */
    @Test
    fun fault2a_aDeleteIntoRecentlyDeletedToo() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.goTo(SECOND); b.goTo(SECOND)
        repeat(2) { a.sync(); b.sync() }
        a.goTo(FIRST); a.removes(b)
        assertEquals(listOf<String?>("B"), a.goTo(SECOND).asked())
        ms += 1000; b.v.moveToRecentlyDeleted(listOf(ids[0]), ms); b.sync()
        joins("C", cloud, SECOND)
        assertEquals(listOf<String?>("B"), a.sync().asked(), "still not answered")
        assertTrue(ids[0] in a.alive, "B's delete put A's photo into Recently deleted, and the owner has not answered")
    }

    /** 2b. Two phones, two answers: C "Share", A "Keep it removed". */
    @Test
    fun fault2b_twoPhonesAnswerDifferently() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        val c = joins("C", cloud, FIRST)
        a.sync(); b.sync()
        b.goTo(SECOND)
        a.removes(b); a.sync(); c.sync()
        b.forGood(ids[0]); b.sync()
        assertEquals(listOf<String?>("B"), c.goTo(SECOND).asked())
        c.shares(b); c.sync(); c.sync()
        assertFalse(ids[0] in c.ids, "shared: B's delete counts on C, as asked")
        assertIs<VaultSyncOutcome.AsksFirst>(a.goTo(SECOND))
        assertTrue(a.keeps(b))
        a.sync(); c.sync(); a.sync()
        assertTrue(ids[0] in a.ids && a.v.hasContainer(ids[0]), "the owner said Keep it removed on A, and B's delete took A's photo all the same")
    }

    // ---- Fault 3: after a lost index nobody asks about B any more --------------------------------------------

    /** A fix that keeps the removed ids outside the index has to be put into [Phone.losesItsIndex] too, or this test does not see it. */
    @Test
    fun fault3_afterALostIndexNobodyIsAsked() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.removes(b); a.sync()
        a.goTo(SECOND); b.goTo(SECOND)
        assertEquals(listOf<String?>("B"), a.sync().asked())
        a.losesItsIndex()
        val asked = a.sync().asked()
        a.sync()
        b.forGood(ids[0]); b.sync()
        a.sync()
        assertTrue(ids[0] in a.ids, "asked after the lost index: $asked; B's later delete took A's photo and the owner never answered")
    }

    // ---- Fault 4: "Keep it removed" can take the last file of a photo on B -----------------------------------

    /** Needs a photo that B has only on Drive, so not in the app before "Free up space". The same cause as B2 in HANDOFF_CLOUD_STORAGE.md. */
    @Test
    fun fault4_keepTakesTheOnlyFileOfAPhotoThatWasRestoredOnB() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.goTo(SECOND); b.goTo(SECOND)
        a.v.moveToRecentlyDeleted(listOf(ids[0]), ms)
        repeat(2) { a.sync(); b.sync() }
        a.goTo(FIRST); a.removes(b)
        assertEquals(listOf<String?>("B"), a.goTo(SECOND).asked())
        ms += 1000
        b.v.restore(listOf(ids[0])); b.sync()
        assertEquals(setOf(ids[0]), b.v.freed(second, SECOND, listOf(ids[0]), b.device, now))
        b.sync()
        ms += 31 * DAY_MS
        a.sync()
        assertTrue(SyncNames.blob(ids[0]) in second.files, "before the answer it stays: right")
        assertTrue(a.keeps(b))
        repeat(3) { a.sync() }
        b.sync()
        assertTrue(ids[0] in b.ids)
        assertTrue(SyncNames.blob(ids[0]) in second.files || b.v.hasContainer(ids[0]) || a.v.hasContainer(ids[0]), "the last file of a photo that B shows is gone everywhere, by Keep it removed")
    }

    // ---- Fault 5: "could not save", but B is removed all the same (the page itself: ReviewStep4ModelTest) ----

    /** "Keep" stops between its two small files; then the owner says "Share". */
    @Test
    fun fault5_keepStoppedHalfwayAndThenShare() = inBothWorlds { cloud ->
        val (a, b, _) = begin(cloud)
        b.goTo(SECOND)
        a.removes(b); a.sync()
        assertIs<VaultSyncOutcome.AsksFirst>(a.goTo(SECOND))
        var writes = 0
        second.before = { call, _ -> if (call == "write" && ++writes == 2) throw DestinationException(Problem.UNREACHABLE) }
        assertTrue(runCatching { a.keeps(b) }.isFailure, "the app says: could not save")
        second.before = { _, _ -> }
        assertTrue(a.shares(b), "the question was still there, and the owner says Share now")
        a.sync()
        val photo = b.add()
        val r = b.sync()
        assertTrue(r is VaultSyncOutcome.Synced && SyncNames.blob(photo) in second.files, "B was removed though the app said that Keep was not saved and the owner chose Share: $r")
    }

    /** The same, and then the owner cancels: A goes back to the first account. */
    @Test
    fun fault5_keepStoppedHalfwayAndThenCancel() = inBothWorlds { cloud ->
        val (a, b, _) = begin(cloud)
        b.goTo(SECOND)
        a.removes(b); a.sync()
        assertIs<VaultSyncOutcome.AsksFirst>(a.goTo(SECOND))
        var writes = 0
        second.before = { call, _ -> if (call == "write" && ++writes == 2) throw DestinationException(Problem.UNREACHABLE) }
        assertTrue(runCatching { a.keeps(b) }.isFailure)
        second.before = { _, _ -> }
        a.goTo(FIRST) // what Cancel does after a change of account
        val photo = b.add()
        val r = b.sync()
        assertTrue(r is VaultSyncOutcome.Synced && SyncNames.blob(photo) in second.files, "B was removed though the owner cancelled: $r")
    }

    // ---- Fault 6: a photo restored on B goes on A after 60 days without an answer ----------------------------

    /** B keeps the photo, and "Share" brings it back to A: both are checked before the last line, which is the one that fails. */
    @Test
    fun fault6_aRestoreOnBIsNotWaitedForPast60Days() = inBothWorlds { cloud ->
        val (a, b, ids) = begin(cloud)
        a.goTo(SECOND); b.goTo(SECOND)
        a.v.moveToRecentlyDeleted(listOf(ids[0]), ms)
        repeat(2) { a.sync(); b.sync() }
        a.goTo(FIRST); a.removes(b)
        a.goTo(SECOND)
        ms += 20 * DAY_MS
        b.v.restore(listOf(ids[0])); b.sync()
        ms += 41 * DAY_MS
        assertEquals(listOf<String?>("B"), a.sync().asked())
        a.v.purgeExpired(ms) // as at every unlock, whether the sync got through or not
        val gone = ids[0] !in a.ids
        a.shares(b)
        repeat(3) { a.sync(); b.sync() }
        assertTrue(ids[0] in b.alive && b.v.hasContainer(ids[0]), "B lost it")
        assertTrue(ids[0] in a.alive, "after Share it is not back on A")
        assertFalse(gone, "it went on A after 60 days with the question open (Share brings it back, B never lost it)")
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
