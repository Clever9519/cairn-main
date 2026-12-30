package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.upgrade.RestoreResultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.ui.RESTORED_NOT_ALL_READ
import com.cairnlabs.core.ui.restoreNotice
import com.cairnlabs.core.ui.restoredSummary
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * docs/SAFETY_REVIEW_CLOUD_3.md: a restore with "No, use only this phone" that could not read all of another phone must not cut that phone off, or what it did
 * not read is lost for good.
 */
class JoinNotAllReadTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = manifest.sync!!.deviceId
    private val UnlockedVaultV2.names get() = manifest.items.map { it.originalName }.toSet()

    private fun UnlockedVaultV2.sync(name: String = "A"): VaultSyncOutcome {
        ms += 1000
        return syncWithSet(drive, device(name), now)
    }

    private fun attached(): UnlockedVaultV2 = TestVaultsV2.create(MemoryFileSystem()).also {
        it.syncClock = now
        it.attachToSet(drive, setId, now)
    }

    private fun UnlockedVaultV2.add(name: String): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 400, height = 300, originalName = name),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
    )

    private fun join(replace: Boolean = true): Pair<UnlockedVaultV2, JoinedSet> = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
            VaultStoreV2(MemoryFileSystem()).joinFromSet(
                drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = replace, now = now,
            ).also { it.first.syncClock = now }
        }
    }

    /** 1.jpg, then 2.jpg while the date is 40 days ahead, then 3.jpg and a star on 1.jpg with the date right again. */
    private fun UnlockedVaultV2.withAWrongDate() {
        val first = add("1.jpg")
        sync()
        val today = ms
        ms += 40 * DAY
        add("2.jpg")
        sync()
        ms = today
        add("3.jpg")
        setFavourite(first.id, true)
        sync()
    }

    private fun assertStillConnected(a: UnlockedVaultV2, joined: JoinedSet, why: String) {
        assertFalse(joined.allRead, why)
        assertEquals(emptyList(), joined.revoked, why)
        assertFalse(SyncNames.revoked(a.me) in drive.files, why)
        assertIs<VaultSyncOutcome.Synced>(a.sync(), why)
    }

    @Test
    fun aPhoneThatHadAWrongDateIsNotCutOff(): Unit = attached().use { a ->
        a.withAWrongDate()
        val (b, joined) = join()
        b.use {
            assertEquals(setOf("1.jpg"), b.names, "what §26.6 lets it read")
            assertStillConnected(a, joined, "wrong date")
            // Once the real date has passed the wrong one, the rest comes by itself.
            ms += 41 * DAY
            a.sync()
            b.sync("B")
            assertEquals(setOf("1.jpg", "2.jpg", "3.jpg"), b.names)
            assertTrue(b.manifest.items.single { it.originalName == "1.jpg" }.favourite)
        }
    }

    /** The phone wrote a new full list since: what it added or changed while the date was wrong is left out whole. */
    @Test
    fun aPhoneWhoseFullListHasAWrongDateIsNotCutOff(): Unit = attached().use { a ->
        a.withAWrongDate()
        val snap = drive.files.getValue(SyncNames.snap(a.me))
        var n = 0
        while (drive.files.getValue(SyncNames.snap(a.me)).contentEquals(snap)) {
            check(n++ < 200) { "no new full list" }
            a.setCaption(a.manifest.items.single { it.originalName == "3.jpg" }.id, "$n")
            a.sync()
        }
        val (b, joined) = join()
        b.use {
            assertEquals(setOf("1.jpg", "3.jpg"), b.names)
            assertStillConnected(a, joined, "full list")
            // A second restore, once the date has passed, has all of it.
            ms += 41 * DAY
            join().first.use { c -> assertEquals(setOf("1.jpg", "2.jpg", "3.jpg"), c.names) }
        }
    }

    @Test
    fun aPhoneWithADamagedOrMissingRecordIsNotCutOff() {
        for (missing in listOf(false, true)) {
            drive = TestDrive()
            attached().use { a ->
                for (i in 1..4) { a.add("$i.jpg"); a.sync() }
                val name = SyncNames.log(a.me, 2)
                val was = drive.files.getValue(name)
                if (missing) drive.files.remove(name) else drive.files[name] = was.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
                val (b, joined) = join()
                b.use {
                    assertEquals(setOf("1.jpg"), b.names)
                    assertStillConnected(a, joined, "missing: $missing")
                    drive.files[name] = was
                    b.sync("B")
                    assertEquals(4, b.names.size)
                }
            }
        }
    }

    /** With everything read the choice does what it says, as before. */
    @Test
    fun aPhoneThatWasReadWholeIsStillCutOff(): Unit = attached().use { a ->
        a.add("1.jpg"); a.add("2.jpg")
        a.sync()
        val (b, joined) = join()
        b.use {
            assertTrue(joined.allRead)
            assertEquals(listOf(a.me), joined.revoked)
            assertEquals(2, b.names.size)
            assertTrue(a.sync() is VaultSyncOutcome.Revoked)
        }
    }

    /** "Yes, keep both in step" cuts nobody off as ever, and the owner hears of it as well. */
    @Test
    fun withBothPhonesKeptItIsSaidToo(): Unit = attached().use { a ->
        a.withAWrongDate()
        val (b, joined) = join(replace = false)
        b.use { assertStillConnected(a, joined, "keep both") }
    }

    @Test
    fun theOwnerIsTold() {
        val v = TestVaultsV2.create(MemoryFileSystem())
        v.use {
            val told = RestoreResultV2(v, emptyList(), emptyList(), notAllRead = true)
            assertTrue(restoreNotice(told).endsWith(" $RESTORED_NOT_ALL_READ"))
            assertFalse(RESTORED_NOT_ALL_READ in restoreNotice(RestoreResultV2(v, emptyList(), emptyList())))
            assertTrue(restoredSummary(v, 0, notAllRead = true).notAllRead)
        }
        // P33.7: what follows a restore is in the navigation that both phones share.
        val app = File("src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText()
        assertTrue("restoredSummary(result.vault, result.skippedItems.size, result.backupCreatedAt, result.notAllRead)" in app)
        assertTrue("if (result.skippedItems.isEmpty() && !result.notAllRead) null else com.cairnlabs.core.ui.restoreNotice(result)" in app)
        val flow = File("src/commonMain/kotlin/com/cairnlabs/core/backup/RestoreFlow.kt").readText()
        assertTrue("notAllRead = !made.second.allRead" in flow)
        assertTrue("if (summary.notAllRead) {" in File("src/commonMain/kotlin/com/cairnlabs/core/ui/BackupScreens.kt").readText())
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
