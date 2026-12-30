package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.auto.CloudVault.Companion.sealed
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.InCloud
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.ThumbnailSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/PLAN_CLOUD_3.md, job 1: where each item is. */
class WhereaboutsTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun Whereabouts.now(): Places? { repeat(2) { look() }; return places }
    private fun Whereabouts.ids() = assertNotNull(now()).cloud.keys

    @Test
    fun aFileThatIsHereWins() {
        val c = CloudVault()
        val (a, b, d) = List(3) { c.add() }
        val w = c.whereabouts()
        assertEquals(Places(emptyMap(), any = false, backupOn = true), w.now())
        c.send(a, b)
        assertEquals(mapOf(a.id to InCloud(sealed(500), onDrive = true), b.id to InCloud(sealed(500), onDrive = true)), w.now()?.cloud)
        // Stopped between the list and the file, or put back by a sync that was cut off: listed, and here.
        c.send(d, gone = false)
        assertEquals(setOf(a.id, b.id), w.ids())
        c.bringBack(a)
        assertEquals(setOf(b.id), w.ids())
        c.vault.lock()
    }

    @Test
    fun theSizeIsThatOfWhatWouldComeDown() {
        val c = CloudVault()
        val (original, small, both, folder) = List(4) { c.add(size = 90_000) }
        val copy = DriveCopy(ObjectId.random(), SyncMeta.QUALITY_SAVER, 7_000, 40, 30)
        c.send(original)
        c.send(small, copy = copy)
        c.send(both, copy = copy, place = "b@example.com")
        c.send(both, kind = BackupHold.FOLDER)
        c.send(folder, kind = BackupHold.FOLDER)
        val cloud = assertNotNull(c.whereabouts().now()).cloud
        assertEquals(InCloud(sealed(90_000), onDrive = true), cloud[original.id])
        assertEquals(InCloud(sealed(7_000), onDrive = true), cloud[small.id])
        assertEquals(InCloud(sealed(90_000), onDrive = true), cloud[both.id], "a folder has the original")
        assertEquals(InCloud(sealed(90_000), onDrive = false), cloud[folder.id])
        c.vault.lock()
    }

    @Test
    fun aLookedAtCopyIsStillCloud() {
        val c = CloudVault()
        val a = c.add()
        c.send(a)
        // As ViewCopiesV2 keeps it while its page is open.
        c.disk.under.writeDurably("vault/tmp/view-${ObjectId.random().toHex()}.blob", byteArrayOf(1))
        // And as the queue keeps what is on its way.
        c.disk.under.createDirectories("vault/arriving")
        c.disk.under.writeDurably("vault/arriving/${a.id.toHex()}.blob", byteArrayOf(1))
        assertEquals(setOf(a.id), c.whereabouts().ids())
        c.vault.lock()
    }

    /** Rule 2: what is neither here nor on the list must never look safely stored. */
    @Test
    fun whatIsStillComingIsNotCloud() {
        val c = CloudVault()
        val coming = c.add()
        val away = c.add()
        c.disk.under.delete(c.path(coming.id))
        c.send(away)
        assertEquals(setOf(away.id), c.whereabouts().ids())
        c.vault.lock()
    }

    @Test
    fun theFirstAnswerIsThereAtOnceAndSaysNothingOfABackup() {
        val c = CloudVault()
        val (a, b) = List(2) { c.add() }
        c.send(a)
        c.send(b, gone = false)
        val w = c.whereabouts()
        val first = assertNotNull(w.places)
        assertEquals(setOf(a.id, b.id), first.cloud.keys)
        assertFalse(first.known || first.backupOn)
        val then = assertNotNull(w.now())
        assertEquals(setOf(a.id), then.cloud.keys)
        assertTrue(then.known && then.backupOn)
        c.backupOff()
        assertFalse(assertNotNull(w.now()).backupOn)
        assertEquals(setOf(a.id), w.ids(), "it stays marked")
        c.vault.lock()
    }

    @Test
    fun aDecoyHasNoWhereabouts() {
        val c = CloudVault()
        val a = c.add()
        c.send(a)
        assertNull(c.whereabouts(on = false).places, "nor anybody with the switch off")
        assertNull(c.whereabouts(on = false).now())
        TestVaultsV2.otherPhrase().use { p -> c.vault.setUpDecoy(TestVaultsV2.otherPin, p, TestVaultsV2.hardware) }
        val decoy = c.reopen(TestVaultsV2.otherPin)
        assertNull(c.whereabouts().places)
        assertNull(c.whereabouts().now())
        assertNull(cloudStanding(decoy, c.states.read(), null, owns = c.sets.owns(decoy), on = true))
        // The owner's again.
        c.reopen()
        assertEquals(setOf(a.id), c.whereabouts().ids())
        c.vault.lock()
    }

    /** Another area owns this phone's backup: its own old list says nothing once that is known, and names no backup before. */
    @Test
    fun anAreaWhoseBackupThisIsNotHasNone() {
        val c = CloudVault()
        val other = CloudVault()
        val b = other.add()
        other.send(b)
        val w = Whereabouts(other.vault, c.sets, c.states, worker = { it() }, main = { it() }, on = true)
        assertFalse(assertNotNull(w.places).known)
        assertNull(w.now())
        c.vault.lock()
        other.vault.lock()
    }

    @Test
    fun aLockEmptiesIt() {
        val c = CloudVault()
        c.send(c.add())
        val waiting = ArrayDeque<() -> Unit>()
        val w = Whereabouts(c.vault, c.sets, c.states, worker = { waiting += it }, main = { it() }, on = true)
        w.look()
        c.vault.lock()
        w.locked()
        assertNull(w.places)
        waiting.removeFirst()()
        assertNull(w.places, "an answer that was on its way")
        w.look()
        assertTrue(waiting.isEmpty())
    }

    /** Nothing stays out of sight because the disk, or the state file, could not be read. */
    @Test
    fun aLookThatFailsHidesNothing() {
        val c = CloudVault()
        val a = c.add()
        c.send(a)
        val w = c.whereabouts()
        c.disk.closed = true
        w.look()
        assertNull(w.places)
        c.disk.closed = false
        assertEquals(setOf(a.id), w.ids())
        c.disk.closed = true
        c.driveOn()
        c.states.update { it.copy(driveOnMobileData = true) }
        w.look()
        assertEquals(setOf(a.id), w.places?.cloud?.keys, "what was known stays")
        c.disk.closed = false
        c.vault.lock()
    }

    @Test
    fun noDiskOnTheMainThread() {
        val c = CloudVault()
        c.send(c.add())
        val waiting = ArrayDeque<() -> Unit>()
        fun closed(yes: Boolean) { c.disk.closed = yes; c.noBackup.closed = yes }
        closed(true)
        val w = Whereabouts(c.vault, c.sets, c.states, worker = { waiting += it }, main = { task -> closed(true); task(); closed(false) }, on = true)
        repeat(3) { w.look() }
        assertEquals(1, waiting.size, "one at a time")
        closed(false)
        waiting.removeFirst()()
        assertTrue(assertNotNull(w.places).known)
        closed(true)
        w.look()
        assertTrue(waiting.isEmpty(), "nothing changed")
        closed(false)
        c.vault.lock()
    }

    private object NoPictures : ThumbnailSource<Unit> {
        override fun lease(id: ObjectId): ThumbnailLease<Unit>? = null
        override fun clear() = Unit
        override fun close() = Unit
    }

    @Test
    fun fortyEightThousandItemsAskTheDiskOnce() {
        val c = CloudVault()
        val one = c.add()
        val many = List(48_000) { ItemV2(ObjectId.random(), one.thumbId, one.mediaType, one.mimeType, 500, one.createdAt, one.addedAt) }
        c.save { m -> m.copy(items = m.items + many, backupOnly = listOf(BackupHold(BackupHold.DRIVE, c.setId, CloudVault.ACCOUNT, many.map { HeldItem(it.id, null) }))) }
        c.disk.startCounting()
        val w = c.whereabouts()
        assertEquals(0, c.disk.lists + c.disk.questions)
        assertEquals(48_000, assertNotNull(w.now()).cloud.size)
        assertEquals(1 to 0, c.disk.lists to c.disk.questions)
        c.vault.lock()
    }

    /** Found on the way: the gallery asked about the whole list again for every photo without a preview. */
    @Test
    fun theGalleryAsksOnceWhichAreAway() {
        val c = CloudVault()
        val here = c.add()
        val away = List(40) { c.add() }
        // Placeholders: a preview that was never made.
        (away + here).forEach { c.vault.setThumbnail(it.id, null) }
        c.send(*away.toTypedArray())
        val tried = mutableListOf<ObjectId>()
        val none = HashSet<ObjectId>()
        val tasks = ArrayDeque<() -> Unit>()
        val m = GalleryModel(c.vault, NoPictures, { tasks += it }, { it() }, { _, item -> tried += item.id; false }, none, now = c.now)
        c.disk.startCounting()
        m.start()
        while (tasks.isNotEmpty()) tasks.removeFirst()()
        assertEquals(1, c.disk.lists)
        assertEquals(0, c.disk.questions)
        assertEquals(listOf(here.id), tried)
        assertEquals(setOf(here.id), none, "one that is only in the backup is not taken for one that does not decode")
        c.vault.lock()
    }
}
