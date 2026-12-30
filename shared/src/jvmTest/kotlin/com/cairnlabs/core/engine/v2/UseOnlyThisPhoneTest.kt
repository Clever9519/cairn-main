package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.ui.OTHER_PHONE_STAYS
import java.io.File
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * §26.12, "No, use only this phone" (approved by Owner 2026-12-28): the old phone is removed once the new vault is in place, never before. If the app is closed or
 * Drive is out of reach in between, the next sync does it, and until then the app says so.
 */
class UseOnlyThisPhoneTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Closed : IOException("the app was closed")

    /** Closed at the [failAt]th write of the phone, and every one after it fails too. */
    private class Cut(val base: MemoryFileSystem) : VaultFileSystem by base {
        var failAt = Int.MAX_VALUE
        var calls = 0
        private fun step() { if (++calls >= failAt) throw Closed() }
        override fun writeDurably(path: String, bytes: ByteArray) { step(); base.writeDurably(path, bytes) }
        override fun rename(from: String, to: String) { step(); base.rename(from, to) }
        override fun delete(path: String) { step(); base.delete(path) }
        override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) { step(); base.overwriteDurably(path, position, bytes) }
    }

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = activeSync!!.deviceId
    private val UnlockedVaultV2.owed get() = activeSync!!.removalsOwed.map { it.deviceId }
    private val UnlockedVaultV2.names get() = manifest.items.map { it.originalName }.toSet()
    private fun removed(id: ObjectId) = SyncNames.revoked(id) in drive.files

    private fun UnlockedVaultV2.sync(name: String): VaultSyncOutcome { ms += 1000; return syncWithSet(drive, device(name), now) }
    private fun attached() = TestVaultsV2.create(MemoryFileSystem()).also { it.syncClock = now; it.attachToSet(drive, setId, now) }

    private fun UnlockedVaultV2.add(name: String): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 400, height = 300, originalName = name),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
    )

    private fun join(name: String, replace: Boolean = true, fs: VaultFileSystem = MemoryFileSystem(), inPlace: (UnlockedVaultV2) -> Unit = {}): Pair<UnlockedVaultV2, JoinedSet> =
        TestVaultsV2.phrase().use { p ->
            ms += 1000
            assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
                VaultStoreV2(fs).joinFromSet(
                    drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = replace, now = now, inPlace = inPlace,
                ).also { it.first.syncClock = now }
            }
        }

    private fun open(fs: VaultFileSystem) = TestVaultsV2.open(fs).also { it.syncClock = now }

    /** Everybody who joins now sees what [b] sees. */
    private fun assertAllOnTheSet(b: UnlockedVaultV2, why: String) = join("late", replace = false).first.use { assertEquals(b.names, it.names, why) }

    @Test
    fun theOldPhoneIsRemovedOnlyOnceTheVaultIsInPlace(): Unit = attached().use { a ->
        a.add("1.jpg"); a.sync("A")
        val fs = MemoryFileSystem()
        var asked = false
        val (b, joined) = join("B", fs = fs) { v ->
            asked = true
            assertTrue(fs.exists("vault/index"))
            assertFalse(removed(a.me), "what stands beside the vault is written first")
            assertEquals(listOf(a.me), v.owed)
        }
        b.use {
            assertTrue(asked && removed(a.me))
            assertEquals(listOf(a.me), joined.revoked)
            assertFalse(joined.notRemoved)
            assertEquals(emptyList(), b.owed)
            assertIs<VaultSyncOutcome.Revoked>(a.sync("A"))
            b.add("2.jpg")
            assertIs<VaultSyncOutcome.Synced>(b.sync("B"))
            assertAllOnTheSet(b, "after")
        }
    }

    /** Closed at any write of the phone: either there is no new vault and the old phone goes on, or the next sync of the new one removes it. */
    @Test
    fun closedAtAnyWriteOnThePhoneTheNextOpeningFinishesIt() {
        var finished = 0
        for (at in 1..60) {
            drive = TestDrive()
            attached().use { a ->
                a.add("1.jpg"); a.sync("A")
                val cut = Cut(MemoryFileSystem()).also { it.failAt = at }
                runCatching { join("B", fs = cut).first.lock() }
                if (!cut.base.exists("vault/index")) {
                    assertFalse(removed(a.me), "write $at: no new vault, and the old phone was stopped")
                    assertIs<VaultSyncOutcome.Synced>(a.sync("A"), "write $at")
                } else open(cut.base).use { b ->
                    if (b.owed.isNotEmpty()) finished++
                    b.add("2.jpg")
                    assertIs<VaultSyncOutcome.Synced>(b.sync("B"), "write $at")
                    assertTrue(removed(a.me), "write $at")
                    assertEquals(emptyList(), b.owed, "write $at")
                    assertIs<VaultSyncOutcome.Revoked>(a.sync("A"), "write $at")
                    assertEquals(setOf("1.jpg", "2.jpg"), b.names)
                    assertAllOnTheSet(b, "write $at")
                }
            }
        }
        assertTrue(finished > 0, "none was closed between the two")
    }

    /** The same, closed at any request to Drive, before it or right after Drive did it. */
    @Test
    fun closedAtAnyRequestToDriveTheNextOpeningFinishesIt() {
        var finished = 0
        for (late in listOf(false, true)) for (at in 1..40) {
            drive = TestDrive()
            attached().use { a ->
                a.add("1.jpg"); a.sync("A")
                val fs = MemoryFileSystem()
                var calls = 0
                val stop = { _: String, _: String -> if (++calls >= at) throw Closed() }
                if (late) drive.after = stop else drive.before = stop
                val made = runCatching { join("B", fs = fs) }.getOrNull()
                made?.let { (b, joined) ->
                    assertEquals(joined.notRemoved, b.owed.isNotEmpty(), "request $at")
                    b.lock()
                }
                drive.before = { _, _ -> }; drive.after = { _, _ -> }
                if (!fs.exists("vault/index")) {
                    assertFalse(removed(a.me), "request $at")
                    assertIs<VaultSyncOutcome.Synced>(a.sync("A"), "request $at")
                } else open(fs).use { b ->
                    if (b.owed.isNotEmpty()) finished++
                    b.add("2.jpg")
                    assertIs<VaultSyncOutcome.Synced>(b.sync("B"), "request $at")
                    assertTrue(removed(a.me), "request $at")
                    assertEquals(emptyList(), b.owed, "request $at")
                    assertIs<VaultSyncOutcome.Revoked>(a.sync("A"), "request $at")
                    assertAllOnTheSet(b, "request $at")
                }
            }
        }
        assertTrue(finished > 2, "closed between the two: $finished")
    }

    /** The other phone backs up as ever meanwhile, and Drive stays out of reach for a few openings. Two phones: one removed, the other not, is finished too. */
    @Test
    fun withDriveOutOfReachItIsOwedUntilASyncCould(): Unit = attached().use { a ->
        a.add("1.jpg"); a.sync("A")
        join("C", replace = false).first.use { c ->
            c.sync("C"); a.sync("A")
            val fs = MemoryFileSystem()
            var revokes = 0
            drive.before = { call, name -> if (call == "write" && SyncNames.parse(name) is SyncNames.Revoke && ++revokes > 1) throw Closed() }
            val (first, joined) = join("B", fs = fs)
            assertTrue(joined.notRemoved)
            assertEquals(setOf(a.me, c.me), joined.revoked.toSet())
            assertEquals(1, listOf(a.me, c.me).count(::removed))
            assertEquals(setOf(a.me, c.me), first.owed.toSet())
            first.lock()
            open(fs).use { b ->
                assertFails { b.sync("B") }
                assertEquals(2, b.owed.size)
                drive.before = { _, _ -> }
                assertIs<VaultSyncOutcome.Synced>(b.sync("B"))
                assertEquals(emptyList(), b.owed)
                for (old in listOf(a, c)) { assertTrue(removed(old.me)); assertIs<VaultSyncOutcome.Revoked>(old.sync("old")) }
                assertAllOnTheSet(b, "both gone")
            }
        }
    }

    /** "Remove" under Phones using this backup, for one of two that are owed: the number that says so is used up, so the other goes as well. */
    @Test
    fun removedByHandTheOthersAreNotForgotten(): Unit = attached().use { a ->
        a.add("1.jpg"); a.sync("A")
        join("C", replace = false).first.use { c ->
            c.sync("C")
            val (b, joined) = join("B") { drive.before = { _, _ -> throw Closed() } }
            drive.before = { _, _ -> }
            b.use {
                assertTrue(joined.notRemoved)
                b.removeSyncDevice(drive, a.me, b.activeSync!!.seenFrom(a.me), now)
                assertTrue(removed(a.me) && removed(c.me))
                assertEquals(emptyList(), b.owed)
                b.add("2.jpg")
                assertIs<VaultSyncOutcome.Synced>(b.sync("B"))
                assertAllOnTheSet(b, "by hand")
            }
        }
    }

    /** Keeping both, nobody there, or only phones that were removed long ago: nothing is owed, and nobody hears of a phone that could not be removed. */
    @Test
    fun nothingIsOwedWhereNobodyWasToBeRemoved(): Unit = attached().use { a ->
        a.add("1.jpg"); a.sync("A")
        join("K", replace = false).first.use { k ->
            assertEquals(emptyList(), k.owed)
            assertIs<VaultSyncOutcome.Synced>(k.sync("K"))
            k.removeSyncDevice(drive, a.me, k.activeSync!!.seenFrom(a.me), now)
            k.sync("K")
            for (replace in listOf(false, true)) {
                val seen = mutableListOf<List<ObjectId>>()
                drive.writes.clear()
                val (b, joined) = join("B", replace) { seen += it.owed }
                b.use {
                    if (!replace) assertEquals(listOf(emptyList()), seen) else assertTrue(k.me in seen.single() && k.me in joined.revoked && removed(k.me))
                    assertFalse(a.me in joined.revoked)
                    assertFalse(drive.writes.any { (SyncNames.parse(it) as? SyncNames.Revoke)?.target == a.me || it == SyncNames.revoked(a.me) }, "A was removed before")
                    assertFalse(joined.notRemoved)
                    assertEquals(emptyList(), b.owed)
                    b.add("$replace.jpg")
                    assertIs<VaultSyncOutcome.Synced>(b.sync("B"))
                    assertAllOnTheSet(b, "$replace")
                    // B goes the way of A, so the next round knows of two that were removed before.
                    if (!replace) { k.sync("K"); k.removeSyncDevice(drive, b.me, k.activeSync!!.seenFrom(b.me), now) }
                }
            }
        }
    }

    /** Meanwhile the old phone removed the new one, or somebody deleted the backup: this phone removes nobody then. */
    @Test
    fun aPhoneThatIsOutItselfRemovesNobody() {
        for (deleted in listOf(false, true)) {
            drive = TestDrive()
            attached().use { a ->
                a.add("1.jpg"); a.sync("A")
                val (b, _) = join("B") { drive.before = { _, _ -> throw Closed() } }
                drive.before = { _, _ -> }
                b.use {
                    a.sync("A")
                    if (deleted) drive.files.clear() else a.removeSyncDevice(drive, b.me, a.activeSync!!.seenFrom(b.me), now)
                    val there = drive.files.keys.toSet()
                    b.finishRemovals(drive, now)
                    assertEquals(there, drive.files.keys.toSet(), "deleted: $deleted")
                    if (!deleted) assertIs<VaultSyncOutcome.Revoked>(b.sync("B"))
                }
            }
        }
    }

    @Test
    fun theLineIsShownWhereItBelongs() {
        assertEquals("The other phone could not be removed from this backup. You can remove it under Phones using this backup.", OTHER_PHONE_STAYS)
        val pages = File("src/commonMain/kotlin/com/cairnlabs/core/ui/BackupScreens.kt").readText()
        assertTrue("if (summary.otherPhoneStays) {\n            NoticeCard(OTHER_PHONE_STAYS" in pages)
        val app = File("src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        assertTrue("LaunchedEffect(host.otherPhoneStays) { app.otherPhone(host.otherPhoneStays) }" in app)
        // P33.7: the notice, and what follows a restore, are in the navigation that both phones share.
        val nav = File("src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText()
        assertTrue(".also { it.otherPhoneStays = result.otherPhoneStays }" in nav)
        assertTrue("fun otherPhone(stays: Boolean) {\n        notice = withOtherPhone(notice, stays)\n    }" in nav)
        val host = File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        val end = host.substringAfter("deviceSync.otherPhoneStays(vault)").substringBefore("syncAgainIfOwed(vault)")
        assertTrue("if (!vault.isLocked) otherPhoneStays = stays" in end, "said when the sync has ended")
        assertTrue("otherPhoneStays = false" in host.substringAfter("syncView = null").substringBefore("syncChanged = null"), "never in the area that opens next")
        assertTrue("Phones using this backup" in File("src/commonMain/kotlin/com/cairnlabs/core/ui").walk().filter { it.isFile && it.name != "BackupScreens.kt" }.joinToString { it.readText() }, "the page that the line names")
    }
}
