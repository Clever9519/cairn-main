package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2Codec
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** §26.10.1 (approved by Owner 2026-12-24): Saver copies as AVIF, only while every phone of the set reads them. */
class AvifCopiesTest {

    private class MemoryStore : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()
        override fun list(): Map<String, Long> = files.mapValues { it.value.size.toLong() }
        override fun read(name: String): ByteArray = files.getValue(name).copyOf()
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray =
            files.getValue(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) {
            files[name] = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
        }
        override fun delete(name: String) { files.remove(name) }
    }

    private val store = MemoryStore()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private val original = TestVaultsV2.content(9_000, seed = 4)
    private val jpegBytes = TestVaultsV2.content(700, seed = 8)
    private val avifBytes = TestVaultsV2.content(400, seed = 9)

    /** What the phone's maker does: a JPEG always, an AVIF when [avifToo]; [avifFails] throws as a failed encode would. */
    private fun maker(avifToo: Boolean = true, avifFails: Boolean = false) = object : PhotoJpegMaker {
        val asked = mutableListOf<Int?>()
        override fun jpeg(vault: UnlockedVaultV2, item: ItemV2, crop: com.cairnlabs.core.edit.NormRect, longEdge: Int?, jpegQuality: Int) =
            EditedPhoto(jpegBytes.copyOf(), null, 2048, 1536)
        override fun avif(vault: UnlockedVaultV2, item: ItemV2, longEdge: Int?, avifQuality: Int): EditedPhoto? {
            asked += avifQuality
            if (avifFails) throw IllegalStateException("no encoder")
            return if (avifToo) EditedPhoto(avifBytes.copyOf(), null, 2048, 1536) else null
        }
    }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

    private fun UnlockedVaultV2.sync(name: String) {
        ms += 1000
        syncClock = now
        assertIs<VaultSyncOutcome.Synced>(syncWithSet(store, device(name), now))
    }

    private fun attached(fs: MemoryFileSystem): UnlockedVaultV2 = TestVaultsV2.create(fs).also {
        it.syncClock = now
        it.attachToSet(store, setId, now)
    }

    private fun UnlockedVaultV2.add(name: String = "IMG_1.jpg"): ItemV2 =
        addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
            TestVaultsV2.source(original), TestVaultsV2.content(300),
        )

    private fun join(fs: MemoryFileSystem, name: String = "B"): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(com.cairnlabs.core.engine.v2.JoinSource.fromKeys(store, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(
                store, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = false, now = now,
            ).first.also { it.syncClock = now }
        }
    }

    private fun UnlockedVaultV2.copyOf(item: ItemV2): DriveCopy = assertNotNull(activeSync?.meta?.item(item.id)?.driveCopy)

    private fun recordVersion(name: String): Int = store.files.getValue(name)[5].toInt()

    @Test
    fun aPhoneAloneInItsSetMakesSaverCopiesAsAvif() {
        attached(MemoryFileSystem()).use { a ->
            a.sync("A")
            assertTrue(a.activeSync!!.avifCopies, "no other phone, so none that cannot read them")
            assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
            val item = a.add()
            val maker = maker()
            assertEquals(1, a.makeDriveCopies(maker, now).changed)
            assertEquals(listOf<Int?>(PhotoQuality.SAVER_AVIF_QUALITY), maker.asked)
            val copy = a.copyOf(item)
            assertEquals(DriveCopy.AVIF, copy.format)
            assertEquals(avifBytes.size.toLong(), copy.plaintextSize)
            // The index says 10 while it names the AVIF copy.
            assertEquals(V2.MANIFEST_SCHEMA_AVIF, ManifestV2Codec.encode(a.manifest).let { it[1].toLong() })

            a.sync("A")
            val me = a.activeSync!!.deviceId
            val log = store.files.keys.first { it.startsWith("d/${me.toHex()}/log/") }
            assertEquals(2, recordVersion(log), "a record that names an AVIF copy asks an older app to update")
            assertEquals(1, recordVersion(SyncNames.info(me)))

            // Read as a backup or by an older app's head, the photo is that AVIF, named for it.
            val held = a.manifest.withCopies(mapOf(item.id to copy)).items.single()
            assertEquals("image/avif", held.mimeType)
            assertEquals("IMG_1.avif", held.originalName)
        }
    }

    /** §26.10.1: `photo.png` becomes `photo.avif`, as the other photo types do (Owner, 2026-12-27); any other ending is kept. */
    @Test
    fun anAvifCopyTakesThePlaceOfThePhotosOwnEnding() {
        attached(MemoryFileSystem()).use { a ->
            a.sync("A")
            assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
            val copy = a.add().let { item -> a.makeDriveCopies(maker(), now); a.copyOf(item) }
            fun named(name: String, type: String) = a.manifest.items.single().copy(originalName = name, mimeType = type).asCopy(copy.id, copy).originalName
            assertEquals("photo.avif", named("photo.png", "image/png"))
            assertEquals("Photo.1.avif", named("Photo.1.PNG", "image/png"))
            for (e in listOf("jpg", "jpeg", "heic", "heif", "webp")) assertEquals("photo.avif", named("photo.$e", "image/$e"))
            assertEquals("photo.avif", named("photo.avif", "image/avif"))
            assertEquals("photo.gif.avif", named("photo.gif", "image/gif"))
            assertEquals("photo.avif", named("photo", "image/png"))
            assertEquals("", named("", "image/png"))
        }
    }

    @Test
    fun aPhoneThatJoinedReceivesTheAvifCopyAndSaysItReadsThem() {
        attached(MemoryFileSystem()).use { a ->
            a.sync("A")
            assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
            val item = a.add()
            assertEquals(1, a.makeDriveCopies(maker(), now).changed)
            a.sync("A")
            join(MemoryFileSystem()).use { b ->
                val here = b.manifest.items.single()
                assertEquals(item.id, here.id)
                assertEquals(DriveCopy.AVIF, b.copyOf(item).format)
                assertContentEquals(avifBytes, TestVaultsV2.readAll(b, here))
                assertEquals("image/avif", b.asHeld(here).mimeType)
                b.sync("B")
                assertTrue(b.activeSync!!.avifCopies)
            }
            a.sync("A")
            assertTrue(a.activeSync!!.avifCopies, "B's info says it reads them")
        }
    }

    @Test
    fun whileAnyPhoneCannotSayItReadsThemCopiesStayJpeg() {
        attached(MemoryFileSystem()).use { a ->
            a.sync("A")
            assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
            a.sync("A")
            join(MemoryFileSystem()).use { b ->
                b.sync("B")
                // B as an older app would look: an info this phone cannot read says nothing of AVIF.
                val bInfo = SyncNames.info(b.activeSync!!.deviceId)
                store.files.remove(bInfo)
                a.sync("A")
                assertFalse(a.activeSync!!.avifCopies)
                val item = a.add()
                val maker = maker()
                assertEquals(1, a.makeDriveCopies(maker, now).changed)
                assertEquals(emptyList(), maker.asked, "no AVIF is even tried")
                assertEquals(DriveCopy.JPEG, a.copyOf(item).format)
                assertEquals(V2.MANIFEST_SCHEMA_SYNC, ManifestV2Codec.encode(a.manifest).let { it[1].toLong() })
                a.sync("A")
                val log = store.files.keys.filter { it.startsWith("d/${a.activeSync!!.deviceId.toHex()}/log/") }
                assertTrue(log.isNotEmpty())
                assertTrue(log.all { recordVersion(it) == 1 }, "an older app still reads every record")
            }
        }
    }

    @Test
    fun aPhoneThatCannotMakeAvifOrFailsToMakesJpeg() {
        for (m in listOf(maker(avifToo = false), maker(avifFails = true))) {
            store.files.clear()
            attached(MemoryFileSystem()).use { a ->
                a.sync("A")
                assertTrue(a.setDriveQuality(PhotoQuality.SAVER, ms))
                val item = a.add()
                assertEquals(1, a.makeDriveCopies(m, now).changed)
                assertEquals(DriveCopy.JPEG, a.copyOf(item).format)
                assertEquals(jpegBytes.size.toLong(), a.copyOf(item).plaintextSize)
            }
        }
    }

    @Test
    fun highQualityCopiesStayJpeg() {
        attached(MemoryFileSystem()).use { a ->
            a.sync("A")
            assertTrue(a.setDriveQuality(PhotoQuality.HIGH, ms))
            val item = a.add()
            val maker = maker()
            assertEquals(1, a.makeDriveCopies(maker, now).changed)
            assertEquals(emptyList(), maker.asked)
            assertEquals(DriveCopy.JPEG, a.copyOf(item).format)
        }
    }
}
