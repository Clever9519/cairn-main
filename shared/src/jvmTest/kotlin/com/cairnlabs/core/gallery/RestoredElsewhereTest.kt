package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.JoinSource
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.engine.v2.joinFromSet
import com.cairnlabs.core.engine.v2.syncWithSet
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.sync.SyncNames
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** docs/SAFETY_REVIEW_CLOUD_3.md: a page of Recently deleted that was open during a sync must not delete what another phone brought back. */
class RestoredElsewhereTest {

    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var seeds = 1

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

    private fun UnlockedVaultV2.sync(name: String) {
        ms += 1000
        assertIs<VaultSyncOutcome.Synced>(syncWithSet(drive, device(name), now))
    }

    private fun UnlockedVaultV2.add(): ObjectId = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 400, height = 300),
        TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++)), TestVaultsV2.content(300),
    ).id

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): ThumbnailLease<String> = error("not asked for")
        override fun clear() = Unit
        override fun close() = Unit
    }

    private fun UnlockedVaultV2.page() = RecentlyDeletedModel(this, NoThumbnails, { it() }, { it() }, now)

    /** Phones A and B on one set. [back] and [other] are in Recently deleted on both; [test] gets A's page as it was opened then, after B brought [back] back and A heard of it. */
    private fun afterARestoreElsewhere(test: (a: UnlockedVaultV2, b: UnlockedVaultV2, page: RecentlyDeletedModel<String>, back: ObjectId, other: ObjectId) -> Unit) {
        drive = TestDrive()
        TestVaultsV2.create(MemoryFileSystem()).use { a ->
            a.syncClock = now
            a.attachToSet(drive, setId, now)
            val ids = List(12) { a.add() }
            a.sync("A")
            TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { s ->
                    VaultStoreV2(MemoryFileSystem()).joinFromSet(
                        drive, s, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device("B"), replace = false, now = now,
                    ).first
                }
            }.use { b ->
                b.syncClock = now
                ms += 1000
                a.moveToRecentlyDeleted(ids.take(2), ms)
                a.sync("A")
                b.sync("B")
                assertEquals(2, b.recentlyDeleted.size)
                val page = a.page()
                ms += 1000
                b.restore(listOf(ids[0]))
                b.sync("B")
                a.sync("A")
                assertEquals(listOf(ids[1]), a.recentlyDeleted.map { it.id }, "A knows")
                test(a, b, page, ids[0], ids[1])
                for ((v, name) in listOf(b to "B", a to "A", b to "B")) v.sync(name)
                for (v in listOf(a, b)) {
                    assertTrue(v.items.any { it.id == ids[0] }, "the photo that was brought back")
                    assertTrue(v.fsForSync.exists(v.paths.blob(ids[0])), "and its file")
                    assertEquals(11, v.manifest.items.size)
                }
                assertTrue(SyncNames.blob(ids[0]) in drive.files)
            }
        }
    }

    @Test
    fun emptyLeavesAPhotoThatAnotherPhoneBroughtBack() = afterARestoreElsewhere { a, _, page, _, other ->
        assertEquals(2, page.items.size, "the page is as it was opened")
        var ok: Boolean? = null
        page.empty { ok = it }
        assertEquals(true, ok)
        assertEquals(0, page.failures)
        assertEquals(emptyList(), page.items)
        assertTrue(a.manifest.items.none { it.id == other }, "what is in Recently deleted goes")
    }

    @Test
    fun deleteNowLeavesAPhotoThatAnotherPhoneBroughtBack() = afterARestoreElsewhere { _, _, page, back, other ->
        page.toggle(back)
        page.toggle(other)
        page.deleteNowSelected()
        assertEquals(0, page.failures)
        assertEquals(emptyList(), page.items)
    }

    /** The page reads the vault again after a sync, so it does not go on showing what is back. */
    @Test
    fun thePageHearsOfASync() {
        val app = File("src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        assertTrue("host.syncDrive(vault) { addedSomething(); onSynced() }" in app && "onSynced = { nav.synced++ }" in app)
        val page = app.substringAfter("private fun RecentlyDeletedPage(").substringBefore("private fun Settings(")
        assertTrue("LaunchedEffect(model, synced) { model.refresh() }" in page)
        assertEquals(1, app.split("synced = nav.synced").size - 1)
    }
}
