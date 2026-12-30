package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.AutoBackupStateStore
import com.cairnlabs.core.backup.auto.DeviceSync
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.DriveSyncView
import com.cairnlabs.core.backup.auto.holdJoinedSet
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.gallery.Timers
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.HeldCounts
import com.cairnlabs.core.sync.HeldDeletes
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.LocalRecord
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
 * §26.8: the card about another phone's deletes says what is true. It counts only what is still on this phone and what the second button would still do something to, and
 * nothing goes that the owner did not see. The words are in HeldWordsTest. Every test runs with the switch for cloud items off and on.
 */
class HeldDeletesTest {

    private val first = TestDrive()
    private val second = TestDrive()
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean) {
        val disk = MemoryFileSystem()
        val noBackup = MemoryFileSystem()
        lateinit var v: UnlockedVaultV2
        var view: DriveSyncView? = null
        val states = AutoBackupStateStore(noBackup)
        val sets = BackupSets(BackupSetStore(noBackup), clock = now, driveNow = { states.read().drive?.deleting == false }, accountNow = { states.read().drive?.account }, cloudItems = cloud)
        val sync = DeviceSync(
            sets, states, { account, _, _ -> if (account == FIRST) first else second }, { SyncDevice(name, SyncDevice.ANDROID, 0, 0) }, now, onView = { _, it -> view = it },
            lists = LockedLists(noBackup), cloudItems = cloud, smallFiles = 0L,
        )
        val me get() = v.manifest.sync!!.deviceId
        val ids get() = v.manifest.items.map { it.id }.toSet()
        val alive get() = v.items.map { it.id }.toSet()
        val binned get() = v.recentlyDeleted.map { it.id }.toSet()
        val waits get() = v.manifest.sync!!.heldDeletes != null
        val held get() = v.heldDeletes(ms)

        fun synced(): VaultSyncOutcome.Synced { ms += 1000; return assertIs<VaultSyncOutcome.Synced>(sync.run(v)) }

        fun goesTo(to: String) {
            v.forgetWhatDriveHolds()
            states.update { it.copy(drive = DriveDestinationState(to, qualityAsked = true)) }
            synced()
        }

        fun forGood(vararg id: ObjectId) { ms += 1000; v.deleteForGood(id.toList()) }
        fun bins(vararg id: ObjectId) { ms += 1000; v.moveToRecentlyDeleted(id.toList(), ms) }
        fun restores(vararg id: ObjectId) { ms += 1000; v.restore(id.toList()) }
        fun lets(seen: HeldDeletes): HeldDeletes? { ms += 1000; return sync.deleteHeld(v, seen) }
        fun answers(keep: Boolean) { ms += 1000; sync.decideHeld(v, keep) }
    }

    /** A and B share ten photos on the first account, the last [binnedOnBoth] of them in Recently deleted. A goes to the second one, does [does] there, and B follows: it is new there, so it asks about every delete. */
    private fun asked(cloud: Boolean, binnedOnBoth: Int = 0, does: (a: Phone, ids: List<ObjectId>) -> Unit): Triple<Phone, Phone, List<ObjectId>> {
        for (d in listOf(first, second)) { d.files.clear(); d.writes.clear() }
        val a = Phone("A", cloud)
        a.v = TestVaultsV2.create(a.disk).also { it.syncClock = now }
        a.sets.afterUnlock(a.v)
        val ids = List(10) {
            ms += 1000
            a.v.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", 1, ms, width = 4000, height = 3000, originalName = "$it.jpg"),
                TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300, seeds),
            ).id
        }
        a.states.update { it.copy(drive = DriveDestinationState(FIRST, qualityAsked = true)) }
        a.sets.startSet(a.v)
        a.synced()
        val setId = a.v.activeSync!!.setId
        val b = Phone("B", cloud)
        ms += 1000
        b.v = TestVaultsV2.phrase().use { p ->
            assertNotNull(JoinSource.fromKeys(first, setId, p)).use { source ->
                VaultStoreV2(b.disk).joinFromSet(first, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace = false, now = now).first
            }
        }
        b.v.syncClock = now
        b.states.write(AutoBackupState(drive = DriveDestinationState(FIRST, qualityAsked = true), sharesSet = true))
        b.sets.afterUnlock(b.v)
        b.sets.holdJoinedSet(b.v, b.states)
        if (binnedOnBoth > 0) a.bins(*ids.takeLast(binnedOnBoth).toTypedArray())
        b.synced(); a.synced(); b.synced()
        a.goesTo(SECOND)
        does(a, ids)
        a.synced()
        b.goesTo(SECOND); b.synced()
        assertTrue(b.waits)
        return Triple(a, b, ids)
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            runCatching { test(cloud) }.exceptionOrNull()?.let { "CLOUD_ITEMS ${if (cloud) "ON" else "OFF"}: ${it::class.simpleName} ${it.message}\n${it.stackTraceToString().lines().filter { l -> "HeldDeletesTest" in l }.take(4).joinToString("\n")}" }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    // ---- What the button does is what the card says ------------------------------------------------------------------------------------------

    @Test
    fun oneThatWentToRecentlyDeletedGoesThereHere() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.bins(ids[0]) }
        assertEquals(HeldDeletes(toRecentlyDeleted = setOf(ids[0])), b.held)
        assertEquals(HeldCounts(toRecentlyDeleted = 1), b.view!!.held)
        assertEquals(1, b.view!!.heldDeletes)
        assertNull(b.lets(b.held))
        assertTrue(ids[0] in b.binned && b.v.hasContainer(ids[0]), "it can still be restored")
        b.restores(ids[0])
        assertTrue(ids[0] in b.alive)
        b.synced()
        assertEquals(0, b.view!!.heldDeletes)
    }

    @Test
    fun oneThatWasDeletedForGoodGoesForGood() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0]) }
        assertEquals(HeldDeletes(forGood = setOf(ids[0])), b.held)
        assertNull(b.lets(b.held))
        assertFalse(ids[0] in b.ids || b.v.hasContainer(ids[0]))
    }

    @Test
    fun oneThatIsInRecentlyDeletedHere() = inBothWorlds { cloud ->
        for (keep in listOf(true, false)) {
            val (a, b, all) = asked(cloud, binnedOnBoth = 1) { a, ids -> a.forGood(ids.last()) }
            val ids = all.takeLast(1)
            assertEquals(HeldDeletes(outOfRecentlyDeleted = setOf(ids[0])), b.held)
            if (keep) b.answers(keep = true) else assertNull(b.lets(b.held))
            assertEquals(keep, ids[0] in b.binned, "Keep it there, keep $keep")
            assertFalse(ids[0] in b.alive)
            repeat(2) { b.synced(); a.synced() }
            assertEquals(keep, ids[0] in a.binned)
        }
    }

    @Test
    fun aMix() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud, binnedOnBoth = 1) { a, ids -> a.bins(ids[0], ids[1]); a.forGood(ids[2], ids[3], ids[9]) }
        val all = HeldDeletes(setOf(ids[0], ids[1]), setOf(ids[2], ids[3]), setOf(ids[9]))
        assertEquals(all, b.held)
        assertEquals(HeldCounts(2, 2, 1), b.sync.viewAtUnlock(b.v)!!.held)
        assertNull(b.lets(all))
        assertEquals(setOf(ids[0], ids[1]), b.binned)
        assertEquals(ids.subList(4, 9).toSet(), b.alive)
        repeat(2) { b.synced(); a.synced() }
        assertEquals(a.ids, b.ids)
    }

    /** "Keep them on every phone": those that went to Recently deleted, and those that are gone there. */
    @Test
    fun keepBringsThemBackOnEveryPhone() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud) { a, ids -> a.bins(ids[0]); a.forGood(ids[1]) }
        b.answers(keep = true)
        repeat(2) { b.synced(); a.synced() }
        for (p in listOf(a, b)) assertEquals(ids.toSet(), p.alive, p.name)
        assertEquals(HeldDeletes.NONE, b.held)
    }

    // ---- What is gone from this phone, or was restored, does not count -----------------------------------------------------------------------

    @Test
    fun oneThatTheOwnerDeletedHereDoesNotCount() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0], ids[1]) }
        b.forGood(ids[0])
        assertEquals(HeldDeletes(forGood = setOf(ids[1])), b.held)
        assertEquals(HeldCounts(forGood = 1), b.sync.viewAtUnlock(b.v)!!.held)
        b.synced()
        assertEquals(1, b.view!!.heldDeletes)
        assertTrue(ids[1] in b.alive)
        b.answers(keep = true)
        repeat(2) { b.synced(); a.synced() }
        for (p in listOf(a, b)) assertTrue(ids[0] !in p.ids && ids[1] in p.alive, "Keep them is not for the one that is gone here: ${p.name}")
    }

    @Test
    fun oneWhoseTimerRanOutHereDoesNotCount() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.bins(ids[0]); a.forGood(ids[1]) }
        b.v.setDeleteAfter(ids[0], ms + 1000)
        ms += 2000
        Timers.sweep(b.v, ms)
        assertFalse(ids[0] in b.ids)
        assertEquals(HeldDeletes(forGood = setOf(ids[1])), b.held)
    }

    @Test
    fun oneThatTheOwnerBinnedHereTooDoesNotCount() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.bins(ids[0], ids[1]) }
        b.bins(ids[0])
        assertEquals(HeldDeletes(toRecentlyDeleted = setOf(ids[1])), b.held, "it is in Recently deleted on both phones")
    }

    /** Put into Recently deleted here after it was deleted for good there: what was done here is later, so the other delete does nothing to it. */
    @Test
    fun oneThatTheOwnerBinnedHereAfterItWasDeletedThereStaysInRecentlyDeleted() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0], ids[1]) }
        b.bins(ids[0])
        assertEquals(HeldDeletes(forGood = setOf(ids[1])), b.held)
        assertNull(b.lets(b.held))
        assertTrue(ids[0] in b.binned && b.v.hasContainer(ids[0]))
        repeat(2) { b.synced(); a.synced() }
        assertTrue(ids[0] in a.binned)
    }

    /** Taken out of Recently deleted here while the question was open: later than the delete, so nothing deletes it. */
    @Test
    fun oneThatTheOwnerRestoredHereDoesNotCount() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0], ids[1]) }
        b.bins(ids[0]); b.restores(ids[0])
        val left = HeldDeletes(forGood = setOf(ids[1]))
        assertEquals(left, b.held)
        assertNull(b.lets(left))
        assertTrue(ids[0] in b.alive && b.v.hasContainer(ids[0]))
        repeat(2) { b.synced(); a.synced() }
        assertTrue(ids[0] in a.alive, "and it is back on the other phone")
        assertFalse(ids[1] in b.ids)
    }

    @Test
    fun oneThatWasRestoredOnTheOtherPhoneDoesNotCount() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud) { a, ids -> a.bins(ids[0], ids[1]) }
        a.restores(ids[0]); a.synced(); b.synced()
        assertEquals(HeldDeletes(toRecentlyDeleted = setOf(ids[1])), b.held)
        assertEquals(1, b.view!!.heldDeletes)
    }

    // ---- With none left there is no question, and nothing hangs ------------------------------------------------------------------------------

    @Test
    fun withNoneLeftTheQuestionIsOver() = inBothWorlds { cloud ->
        for (how in listOf("deleted here", "restored there")) {
            val (a, b, ids) = asked(cloud) { a, ids -> if (how == "deleted here") a.forGood(ids[0]) else a.bins(ids[0]) }
            if (how == "deleted here") b.forGood(ids[0]) else { a.restores(ids[0]); a.synced(); b.synced() }
            assertTrue(b.held.isEmpty, how)
            assertNull(b.sync.viewAtUnlock(b.v), how)
            repeat(2) { b.synced(); a.synced() }
            assertFalse(b.waits, "$how: it would hold up what may leave the set")
            assertEquals(how != "deleted here", ids[0] in b.alive, how)
            assertEquals(a.alive, b.alive, how)
            if (how == "deleted here") {
                assertFalse(SyncNames.blob(ids[0]) in second.files, "$how: the file goes")
                // The next delete goes through as ever.
                a.forGood(ids[1]); a.synced(); b.synced()
                assertFalse(ids[1] in b.ids, how)
            }
        }
    }

    /** What still counts keeps the question open, and is not let through with the rest. */
    @Test
    fun whatStillCountsWaitsOn() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0], ids[1]) }
        b.forGood(ids[0])
        repeat(3) { b.synced() }
        assertTrue(b.waits && ids[1] in b.alive && b.v.hasContainer(ids[1]))
    }

    /** This phone's date was set back by years: the deletes are later than its own time, and still wait. */
    @Test
    fun aDateSetBackAnswersNothing() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0]) }
        val was = ms
        ms -= 1000L * 24 * 60 * 60 * 1000
        assertEquals(HeldDeletes(forGood = setOf(ids[0])), b.held)
        b.v.settleHeldDeletes(ms)
        assertTrue(b.waits)
        ms = was
        assertTrue(ids[0] in b.alive)
    }

    // ---- Nothing goes that the owner did not see ---------------------------------------------------------------------------------------------

    /** The next step showed one, and another came or changed its kind meanwhile. */
    @Test
    fun whatTheNextStepDidNotShowIsNotDeleted() = inBothWorlds { cloud ->
        val (a, b, ids) = asked(cloud) { a, ids -> a.bins(ids[0]) }
        val seen = b.held
        // Emptied on the other phone: what would have gone to Recently deleted would go for good now.
        a.forGood(ids[0]); a.synced(); b.synced()
        val now = HeldDeletes(forGood = setOf(ids[0]))
        assertEquals(now, b.lets(seen))
        assertTrue(ids[0] in b.alive && b.v.hasContainer(ids[0]) && b.waits, "nothing is deleted")
        assertNull(b.lets(now))
        assertFalse(ids[0] in b.ids)
    }

    @Test
    fun whatTheOwnerDeletedOrRestoredUnderTheNextStepIsShownAgain() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0], ids[1], ids[2]) }
        val seen = b.held
        b.forGood(ids[0]); b.bins(ids[1]); b.restores(ids[1])
        val now = HeldDeletes(forGood = setOf(ids[2]))
        assertEquals(now, b.lets(seen))
        assertTrue(ids[1] in b.alive && ids[2] in b.alive)
        assertNull(b.lets(now))
        assertTrue(ids[1] in b.alive && ids[2] !in b.ids)
    }

    /** No screen shows the unlock history, so it is no "1 item". */
    @Test
    fun theUnlockHistoryDoesNotCount() = inBothWorlds { cloud ->
        val (_, b, ids) = asked(cloud) { a, ids -> a.forGood(ids[0]) }
        ms += 1000
        val history = b.v.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, ItemV2.MIME_HISTORY, 1, ms, source = ItemV2.SOURCE_INBOX), TestVaultsV2.source(TestVaultsV2.content(500, seeds++)), TestVaultsV2.content(300, seeds),
        ).id
        val m = b.v.manifest
        val sync = m.sync!!
        ms += 1000
        val both = m.copy(sync = sync.copy(heldDeletes = SyncChange(sync.heldDeletes!!.ops + SyncOp.purge(history, Hlc.of(ms)))))
        assertEquals(HeldDeletes(forGood = setOf(ids[0])), LocalRecord.heldEffect(both, ms))
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
    }
}
