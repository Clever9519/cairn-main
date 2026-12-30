package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Three pieces of work changed how a phone is removed, and these are the rules that all of them have to keep together: a restore with "No, use only this phone"
 * (§26.12) removes the old phones last and once, a removal on another account is still the owner's to answer (§26.7), what a removed phone deleted waits for the
 * owner (§26.8), and no phone is left half removed. Every test runs with the switch for cloud items off and on.
 */
class JoinedRemovalsTest {

    private val drives = linkedMapOf(FIRST to TestDrive(), SECOND to TestDrive())
    private val first get() = drives.getValue(FIRST)
    private val second get() = drives.getValue(SECOND)
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean) {
        val disk = MemoryFileSystem()
        lateinit var v: UnlockedVaultV2
        var on = FIRST
        val drive get() = drives.getValue(on)
        val me get() = v.manifest.sync!!.deviceId
        val ids get() = v.manifest.items.map { it.id }.toSet()
        val waits get() = v.manifest.sync!!.heldDeletes?.ops.orEmpty().mapNotNull { it.targetItem }.toSet()
        val owed get() = v.manifest.sync!!.removalsOwed.map { it.deviceId }.toSet()
        val device get() = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

        fun sync(): VaultSyncOutcome { ms += 1000; v.syncClock = now; return v.syncWithSet(drive, device, now, null, place = on, cloudItems = cloud, smallFiles = 0L) }
        fun synced(): VaultSyncOutcome.Synced = assertIs<VaultSyncOutcome.Synced>(sync(), name)
        fun goTo(to: String): VaultSyncOutcome { v.forgetWhatDriveHolds(); on = to; return sync() }
        fun add(): ObjectId {
            ms += 1000
            return v.addItem(
                NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG.jpg"),
                TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
            ).id
        }
        fun forGood(ids: Collection<ObjectId>) { ms += 1000; v.deleteForGood(ids.toList()) }
        fun removes(b: Phone) { ms += 1000; v.removeSyncDevice(drive, b.me, v.manifest.sync!!.seenFrom(b.me), now) }
        fun keeps(b: Phone): Boolean { ms += 1000; return v.keepRemovedHere(drive, b.me, now) }
        fun shares(b: Phone): Boolean { ms += 1000; return v.shareWithRemoved(b.me) }

        /** "Forgot PIN" with the 12 words, and the index cannot be read any more. */
        fun losesItsIndex() {
            val area = v.area
            v.lock()
            disk.writeDurably("vault/index", disk.readBytes("vault/index").also { b ->
                val record = IndexFileV2.parse(b).recordLength
                for (i in 0 until 200) b[16 + area * record + i] = (b[16 + area * record + i].toInt() xor 0x55).toByte()
            })
            val r = TestVaultsV2.phrase().use { words -> VaultStoreV2(disk).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
            assertTrue(r.rebuiltIndex)
            v = r.vault
            v.syncClock = now
        }

        fun reopens() { v.lock(); v = TestVaultsV2.open(disk).also { it.syncClock = now } }
    }

    /** With [onlyThis] as after "No, use only this phone". */
    private fun joins(name: String, cloud: Boolean, onlyThis: Boolean = false, on: String = FIRST): Phone {
        ms += 1000
        val p = Phone(name, cloud)
        p.on = on
        p.v = TestVaultsV2.phrase().use { words ->
            assertNotNull(JoinSource.fromKeys(p.drive, setId, words)).use { source ->
                VaultStoreV2(p.disk).joinFromSet(p.drive, source, words, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, p.device, replace = onlyThis, now = now).first
            }
        }
        p.v.syncClock = now
        return p
    }

    /** A with ten photos, and C beside it. */
    private fun begin(cloud: Boolean): Triple<Phone, Phone, List<ObjectId>> {
        for (d in drives.values) { d.files.clear(); d.writes.clear(); d.before = { _, _ -> }; d.after = { _, _ -> } }
        val a = Phone("A", cloud)
        a.v = TestVaultsV2.create(a.disk)
        a.v.syncClock = now
        a.v.attachToSet(first, setId, now)
        val ids = List(10) { a.add() }
        a.synced()
        val c = joins("C", cloud)
        c.synced(); a.synced()
        return Triple(a, c, ids)
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            runCatching { test(cloud) }.exceptionOrNull()?.let { e ->
                "CLOUD_ITEMS ${if (cloud) "ON" else "OFF"}: ${e::class.simpleName} ${e.message}\n" + e.stackTraceToString().lines().filter { "JoinedRemovalsTest" in it }.take(3).joinToString("\n")
            }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    private fun VaultSyncOutcome.asked(): Set<String?> = when (this) {
        is VaultSyncOutcome.AsksFirst -> about.map { it.info?.name }.toSet()
        is VaultSyncOutcome.Synced -> askAbout.map { it.info?.name }.toSet()
        else -> throw AssertionError("$this")
    }

    /** What one phone writes to the set to remove another: two files, the record and the mark that the removed phone looks for. */
    private fun removalOf(id: ObjectId, name: String) = name == SyncNames.revoked(id) || (SyncNames.parse(name) as? SyncNames.Revoke)?.target == id
    private fun TestDrive.said(id: ObjectId) = files.keys.any { (SyncNames.parse(it) as? SyncNames.Revoke)?.target == id }
    private fun TestDrive.marked(id: ObjectId) = SyncNames.revoked(id) in files
    private fun TestDrive.assertWhole(p: Phone, removed: Boolean, how: String) {
        assertEquals(removed, said(p.me), "$how: the record that ${p.name} is removed")
        assertEquals(removed, marked(p.me), "$how: the mark for ${p.name}")
    }

    /** Drive goes out of reach at the first file that would remove a phone, or at the [after]th. */
    private fun stopsAtARemoval(after: Int = 1) {
        var n = 0
        first.before = { call, name -> if (call == "write" && (SyncNames.parse(name) is SyncNames.Revoke || "revoked" in name) && ++n >= after) throw IOException("no internet") }
    }

    // ---- Last, once and unasked -----------------------------------------------------------------------------------------------------

    @Test
    fun useOnlyThisPhoneRemovesTheOthersLastAndOnce() = inBothWorlds { cloud ->
        val (a, c, ids) = begin(cloud)
        first.writes.clear()
        val b = joins("B", cloud, onlyThis = true)
        val joined = first.writes.toList()
        val removals = joined.indices.filter { i -> removalOf(a.me, joined[i]) || removalOf(c.me, joined[i]) }
        assertEquals(4, removals.size, "two files for each of the two: $joined")
        val own = joined.indices.filter { SyncNames.deviceFolder(joined[it]) == b.me && it !in removals }
        assertTrue(own.isNotEmpty() && own.max() < removals.min(), "B's own place is there first: $joined")
        repeat(3) {
            b.add()
            assertEquals(emptySet(), b.synced().asked(), "the owner has said it already")
        }
        b.reopens()
        assertEquals(emptySet(), b.synced().asked())
        for (old in listOf(a, c)) {
            assertEquals(1, first.writes.count { it == SyncNames.revoked(old.me) }, "${old.name} is removed twice")
            assertEquals(1, first.writes.count { (SyncNames.parse(it) as? SyncNames.Revoke)?.target == old.me }, "${old.name} is removed twice")
            first.assertWhole(old, removed = true, how = "after")
            assertIs<VaultSyncOutcome.Revoked>(old.sync())
        }
        assertTrue(b.ids.containsAll(ids) && b.owed.isEmpty())
    }

    /** "Remove" on the page, for one that the restore still owes: both go, each once, and nothing is owed after. */
    @Test
    fun removedByHandWhileItIsOwedItIsRemovedOnce() = inBothWorlds { cloud ->
        val (a, c, _) = begin(cloud)
        stopsAtARemoval()
        val b = joins("B", cloud, onlyThis = true)
        first.before = { _, _ -> }
        assertEquals(setOf(a.me, c.me), b.owed)
        first.writes.clear()
        b.removes(a)
        assertEquals(emptySet(), b.owed)
        b.add(); b.synced(); b.synced()
        for (old in listOf(a, c)) {
            assertEquals(1, first.writes.count { it == SyncNames.revoked(old.me) }, old.name)
            assertEquals(1, first.writes.count { (SyncNames.parse(it) as? SyncNames.Revoke)?.target == old.me }, old.name)
        }
    }

    /**
     * A phone that starts anew in a set brings along what it knows of removals: by its index, where it was removed itself, or by the settings file, where the index was
     * lost ([known]). It has no change number behind it then, as right after a restore, but nobody said "only this phone": the owner is asked, and no phone is removed.
     */
    @Test
    fun aMarkThatAPhoneBringsAlongIsAskedAboutAndNotOwed() = inBothWorlds { cloud ->
        for (byFile in listOf(false, true)) for (share in listOf(false, true)) {
            val how = "${if (byFile) "by the settings file" else "by the index"}, ${if (share) "shared" else "kept removed"}"
            val (a, c, ids) = begin(cloud)
            a.removes(c); a.synced()
            c.goTo(SECOND); c.synced()
            // Another phone there deleted one photo before this one comes.
            val e = joins("E", cloud, on = SECOND)
            e.synced(); e.forGood(ids.takeLast(1)); e.synced(); e.synced()
            val d = joins("D", cloud)
            d.synced()
            d.removes(a)
            assertIs<VaultSyncOutcome.Revoked>(a.sync(), how)
            val known = a.v.manifest.sync!!.revoked.filter { it.deviceId == c.me }.associate { it.deviceId to it.upto }
            assertEquals(1, known.size, how)
            if (byFile) a.losesItsIndex()
            a.on = SECOND
            a.v.attachToSet(second, setId, now)
            if (byFile) a.v.rememberRemoved(known)
            assertEquals(emptySet(), a.owed, how)
            second.writes.clear()
            repeat(2) { assertEquals(setOf<String?>("C"), a.sync().asked(), how) }
            assertEquals(emptyList(), second.writes, "$how: nothing before the answer")
            second.assertWhole(c, removed = false, how = how)
            assertTrue(if (share) a.shares(c) else a.keeps(c), how)
            repeat(2) { assertEquals(emptySet(), a.synced().asked(), how) }
            second.assertWhole(c, removed = !share, how = how)
            assertTrue(a.ids.containsAll(ids.dropLast(1)), how)
            // Without its index it asks about that delete (§26.8), and after a "Keep it removed", which used up a change number. Else it is as new as any phone that
            // joins, which does not ask: that it starts one number higher is no sync that ended.
            val asks = byFile || !share
            assertEquals(if (asks) setOf(ids.last()) else emptySet(), a.waits, how)
            if (asks) { ms += 1000; a.v.decideHeldDeletes(keep = false, nowMs = ms, count = 1); a.synced() }
            assertFalse(ids.last() in a.ids, how)
            // And a single delete of another phone goes through as ever after that.
            e.synced(); a.synced()
            e.forGood(ids.take(1)); e.synced(); a.synced()
            assertEquals(emptySet(), a.waits, how)
            assertFalse(ids[0] in a.ids, how)
        }
    }

    // ---- Deletes of a removed phone -------------------------------------------------------------------------------------------------

    /** Drive was out of reach for the removal, and the old phone deletes everything meanwhile: it is removed before anything of it is read. */
    @Test
    fun whatAnOldPhoneDeletesBeforeItIsRemovedTakesNothing() = inBothWorlds { cloud ->
        val (a, c, ids) = begin(cloud)
        stopsAtARemoval()
        val b = joins("B", cloud, onlyThis = true)
        first.before = { _, _ -> }
        a.forGood(ids)
        a.synced(); c.sync()
        b.reopens()
        assertEquals(emptySet(), b.synced().asked())
        repeat(2) { b.synced() }
        assertTrue(b.ids.containsAll(ids), "${ids.count { it !in b.ids }} photos went with a phone that the owner did not want")
        assertEquals(emptySet(), b.waits, "and nobody is asked about them")
        first.assertWhole(a, removed = true, how = "after the sync")
        first.assertWhole(c, removed = true, how = "after the sync")
    }

    /**
     * The restore removed A on the first account. On the second one A goes on, with D beside it, and deletes three photos; D takes them in and says so too.
     * B comes there: the owner is asked about A. Kept removed, what A deleted reaches B only by D, and still waits for the owner.
     */
    @Test
    fun deletesOfAPhoneThatARestoreRemovedWaitOnAnotherAccount() = inBothWorlds { cloud ->
        for (share in listOf(false, true)) {
            val how = if (share) "shared" else "kept removed"
            val (a, _, ids) = begin(cloud)
            val b = joins("B", cloud, onlyThis = true)
            b.synced()
            a.goTo(SECOND); a.synced()
            val d = joins("D", cloud, on = SECOND)
            d.synced(); a.synced()
            a.forGood(ids.take(3))
            a.synced(); d.synced()
            // Three of ten are many, so D's owner is asked too, and lets them go.
            assertEquals(ids.take(3).toSet(), d.waits, how)
            ms += 1000
            d.v.decideHeldDeletes(keep = false, nowMs = ms, count = 3)
            d.synced()
            assertTrue(ids.take(3).none { it in d.ids }, how)
            assertEquals(setOf<String?>("A"), b.goTo(SECOND).asked(), how)
            assertTrue(b.ids.containsAll(ids), "$how: before the answer")
            assertFalse(second.said(a.me) || second.marked(a.me), "$how: removed here too, and nobody was asked")
            assertEquals(emptySet(), b.owed, how)
            assertTrue(if (share) b.shares(a) else b.keeps(a), how)
            repeat(2) { b.synced() }
            assertEquals(ids.take(3).toSet(), b.waits, "$how: they wait for the owner")
            assertTrue(b.ids.containsAll(ids), "$how: and nothing is gone yet")
            second.assertWhole(a, removed = !share, how = how)
            ms += 1000
            b.v.decideHeldDeletes(keep = true, nowMs = ms, count = b.waits.size)
            repeat(2) { b.synced(); d.synced() }
            assertTrue(b.ids.containsAll(ids), "$how: kept")
            assertEquals(emptySet(), b.waits, how)
        }
    }

    /** Deletes that wait here already go on waiting when the phone that made them is removed. */
    @Test
    fun deletesThatWaitGoOnWaitingWhenTheirPhoneIsRemoved() = inBothWorlds { cloud ->
        val (a, c, ids) = begin(cloud)
        a.forGood(ids); a.synced()
        c.synced()
        assertEquals(ids.toSet(), c.waits)
        c.removes(a)
        repeat(2) { c.synced() }
        assertEquals(ids.toSet(), c.waits)
        assertTrue(c.ids.containsAll(ids))
        first.assertWhole(a, removed = true, how = "by hand")
    }

    // ---- Nothing half removed -------------------------------------------------------------------------------------------------------

    /**
     * The removals of the restore stop at any of their files, and the owner changes the account before they could be finished. What was to be removed is asked about
     * instead, on both accounts, and whatever the answer nobody is left in between. Of the two files it is the record that counts, for every phone that reads the set
     * and for the removed one itself: where the restore stopped right after it, the hint beside it is missing, and only the job without keys of the old phone misses it.
     */
    @Test
    fun aChangeOfAccountInTheMiddleLeavesNobodyHalfRemoved() = inBothWorlds { cloud ->
        for (stop in 1..4) for (share in listOf(false, true)) {
            val how = "stopped at file $stop, ${if (share) "shared" else "kept removed"}"
            val (a, c, _) = begin(cloud)
            stopsAtARemoval(stop)
            val b = joins("B", cloud, onlyThis = true)
            first.before = { _, _ -> }
            assertEquals(setOf(a.me, c.me), b.owed, how)
            for (old in listOf(a, c)) { old.goTo(SECOND); old.synced() }
            assertEquals(setOf<String?>("A", "C"), b.goTo(SECOND).asked(), how)
            assertEquals(emptySet(), b.owed, "$how: not without a question on another account")
            for (old in listOf(a, c)) second.assertWhole(old, removed = false, how = "$how, before the answer")
            for (old in listOf(a, c)) assertTrue(if (share) b.shares(old) else b.keeps(old), how)
            repeat(2) { assertEquals(emptySet(), b.synced().asked(), how) }
            for (old in listOf(a, c)) second.assertWhole(old, removed = !share, how = how)
            // Back on the first account, where the restore began to remove them.
            val asked = b.goTo(FIRST).asked()
            for (old in listOf(a, c)) if (old.name in asked) assertTrue(b.keeps(old), how)
            b.synced(); b.synced()
            for ((i, old) in listOf(a, c).sortedWith { x, y -> com.cairnlabs.core.sync.Hlc.compareIds(x.me, y.me) }.withIndex()) {
                val at = "$how, ${old.name} on the first account"
                // Two files for each: the record, then the hint. The restore got as far as [stop] - 1 of the four. "Share" takes back what had not begun.
                val begun = stop - 1 >= 2 * i + 1
                val whole = stop - 1 >= 2 * i + 2
                assertEquals(!share || begun, first.said(old.me), at)
                assertEquals(whole || !share && !begun, first.marked(old.me), at)
                if (first.said(old.me)) assertIs<VaultSyncOutcome.Revoked>(old.goTo(FIRST), at) else assertIs<VaultSyncOutcome.Synced>(old.goTo(FIRST), at)
            }
        }
    }

    // ---- Only heard of --------------------------------------------------------------------------------------------------------------

    /** An older Cairn, by its own word on the set. */
    private fun Phone.isOld() = with(v) {
        val name = SyncNames.info(me)
        val (n, d) = DeviceRecordV1.openInfo(drive.files.getValue(name), keys.syncKey, vaultId, area, me)
        drive.files[name] = DeviceRecordV1.sealInfo(d.copy(knowsBackupOnly = false, reliesOn = 0), keys.syncKey, vaultId, area, me, n)
    }

    /** B was removed and turns its backup on again, beside an older Cairn: it hears of that removal in its first sync, whole or cut, and did not make it. */
    @Test
    fun aPhoneThatOnlyHearsOfARemovalOwesNone() = inBothWorlds { cloud ->
        for (cut in listOf(false, true)) {
            val (a, c, _) = begin(cloud)
            val b = joins("B", cloud)
            b.synced(); a.synced(); c.synced()
            a.removes(b); a.synced(); c.synced()
            c.isOld()
            assertIs<VaultSyncOutcome.Revoked>(b.sync())
            val before = b.me
            b.v.attachToSet(first, setId, now)
            if (cut) first.before = { call, _ -> if (call == "write") throw IOException("no internet") }
            val end = runCatching { b.sync() }
            first.before = { _, _ -> }
            assertEquals(cut, end.isFailure, "cut=$cut")
            assertEquals(listOf(before), b.v.manifest.sync!!.revoked.map { it.deviceId }, "cut=$cut: it heard of it")
            assertEquals(emptySet(), b.owed, "cut=$cut")
        }
    }

    /**
     * X was removed on the first account and backs up on the second. There the owner taps "Keep it removed" on A, the internet goes in the middle of it, and then Cancel, which
     * takes back what was written: X stays. In between B turned its backup on again there and heard of the half that was written. B may not remove X.
     */
    @Test
    fun aRemovalThatWasTakenBackIsNotDoneByAnotherPhone() = inBothWorlds { cloud ->
        val both = listOf(false, true)
        for (olderCairn in both) for (aIsNewThere in both) for (cut in both) {
            val how = "olderCairn=$olderCairn aIsNewThere=$aIsNewThere cut=$cut"
            val (a, c, _) = begin(cloud)
            val x = joins("X", cloud); x.synced()
            val b = joins("B", cloud); b.synced(); a.synced(); c.synced(); x.synced()
            val go = if (aIsNewThere) listOf(c, x, b) else listOf(a, c, x, b)
            for (p in go) p.goTo(SECOND)
            for (p in go) p.synced()
            c.removes(b); c.synced()
            if (a.on != FIRST) a.goTo(FIRST)
            a.synced(); a.removes(x); a.synced()
            assertEquals(setOf<String?>("X"), a.goTo(SECOND).asked(), how)
            if (olderCairn) c.isOld()
            // Both files of "Keep it removed" are written, the last answer is lost, and nothing can be taken back yet.
            var gone = false
            second.after = { call, name -> if (call == "write" && SyncNames.parse(name) is SyncNames.Revoke) { gone = true; throw IOException("no internet") } }
            second.before = { _, _ -> if (gone) throw IOException("no internet") }
            assertTrue(runCatching { a.keeps(x) }.isFailure, how)
            second.after = { _, _ -> }; second.before = { _, _ -> }
            second.assertWhole(x, removed = true, how = how)

            assertIs<VaultSyncOutcome.Revoked>(b.sync(), how)
            b.v.attachToSet(second, setId, now)
            if (cut) second.before = { call, name -> if (call == "write" && SyncNames.parse(name) is SyncNames.Seen) throw IOException("no internet") }
            runCatching { b.sync() }
            second.before = { _, _ -> }

            a.v.takeBackKeep(second, x.me, now)
            second.assertWhole(x, removed = false, how = "$how, after Cancel")
            b.sync()
            second.assertWhole(x, removed = false, how = "$how, after B's next sync")
            assertIs<VaultSyncOutcome.Synced>(x.sync(), how)
        }
    }

    private companion object {
        const val FIRST = "a@example.com"
        const val SECOND = "b@example.com"
    }
}
