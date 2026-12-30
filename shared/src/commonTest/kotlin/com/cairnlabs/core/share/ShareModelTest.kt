package com.cairnlabs.core.share

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.media.NotCleanedException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P9.1: making the clean copies, the share sheet's round trip, and every way it can end. */
class ShareModelTest {

    private lateinit var fs: MemoryFileSystem
    private lateinit var vault: UnlockedVaultV2
    private val queued = ArrayDeque<() -> Unit>()
    private var inline = true
    private var mainInline = true
    private val mainQueued = ArrayDeque<() -> Unit>()
    private val launcher = FakeLauncher()
    private var holds = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        vault = AppVaults.create(fs)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private class FakeLauncher : ShareLauncher {
        var opens = true
        var launched: List<SharedFile>? = null
        var contents: List<ByteArray> = emptyList()
        var returned: (() -> Unit)? = null
        var revokes = 0
        lateinit var fs: MemoryFileSystem

        override fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean {
            if (!opens) return false
            launched = files
            contents = files.map { fs.readBytes(it.path) }
            returned = onReturned
            return true
        }

        override fun revokeAll() {
            revokes++
        }
    }

    private val seg = { marker: Int, payload: ByteArray ->
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload
    }

    /** A JPEG with a comment that names a place, a table and some image data. */
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + seg(0xFE, "Home, 12 Elm St".encodeToByteArray()) +
        seg(0xDB, ByteArray(65) { it.toByte() }) + seg(0xDA, byteArrayOf(1, 1, 0, 0, 0x3F, 0)) +
        ByteArray(5_000) { (it % 255).toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    private fun add(mime: String, bytes: ByteArray = jpeg, video: Boolean = false, createdAt: Long = 1): ItemV2 =
        vault.addItem(
            NewItemV2(if (video) ItemV2.MEDIA_VIDEO else ItemV2.MEDIA_PHOTO, mime, createdAt = createdAt, addedAt = createdAt),
            AppVaults.source(bytes),
            null,
        )

    private var reencoded = 0

    private fun model(reencode: (UnlockedVaultV2, ItemV2, ByteSink) -> Unit = { _, _, sink ->
        reencoded++
        sink.write(jpeg, 0, jpeg.size)
    }): ShareModel {
        launcher.fs = fs
        return ShareModel(
            vault, fs, { if (inline) it() else queued += it }, { if (mainInline) it() else mainQueued += it }, launcher, reencode,
            holdIdle = { holds++; ({ holds-- }) },
            newFolderName = { "f1" },
        )
    }

    private fun ByteArray.has(text: String) = decodeToString().contains(text)

    @Test
    fun aPhotoIsCopiedAsStoredIntoShareAndDeletedWhenTheSheetComesBack() {
        val item = add("image/jpeg")
        val m = model()
        m.start(listOf(item))
        val launched = assertNotNull(launcher.launched)
        assertEquals(listOf("share/f1/photo-1.jpg"), launched.map { it.path })
        assertEquals("image/jpeg", launched.single().mimeType)
        assertContentEquals(jpeg, launcher.contents.single(), "P21.22: sent as stored, metadata and all")
        assertTrue(m.sheetOpen)
        assertFalse(m.running)
        assertEquals(0, holds, "the idle hold is released once the copies are made")

        launcher.returned!!()
        assertFalse(m.sheetOpen)
        assertEquals(1, launcher.revokes, "grants revoked when the sheet comes back")
        assertFalse(fs.exists("share/f1"), "the copies are deleted")
        assertNull(m.summary, "nothing to say when everything went")
        // The original in the vault is unchanged.
        assertContentEquals(jpeg, AppVaults.readAll(vault, item))
    }

    @Test
    fun aGifAndAJpegThatWillNotParseAreSentAsTheyAre() {
        // P21.22: nothing is cleaned, so no kind of photo is held back.
        val gif = add("image/gif", "GIF89a....".encodeToByteArray(), createdAt = 2)
        val broken = add("image/jpeg", "not a jpeg".encodeToByteArray(), createdAt = 1)
        val m = model()
        m.start(listOf(gif, broken))
        assertEquals(listOf("share/f1/photo-1.gif", "share/f1/photo-2.jpg"), launcher.launched!!.map { it.path })
        assertContentEquals("not a jpeg".encodeToByteArray(), launcher.contents[1])
        launcher.returned!!()
        assertNull(m.summary)
    }

    @Test
    fun noAppToShareWithDeletesTheCopies() {
        launcher.opens = false
        val m = model()
        m.start(listOf(add("image/jpeg")))
        assertTrue(assertNotNull(m.summary).noApp)
        assertFalse(m.sheetOpen)
        assertFalse(fs.exists("share/f1"))
        assertEquals(1, launcher.revokes)
    }

    @Test
    fun aHeicIsSentAsAHeic() {
        val m = model()
        m.start(listOf(add("image/heic", ByteArray(100) { 4 })))
        assertEquals(0, reencoded, "P21.22: no longer turned into a JPEG")
        assertEquals("share/f1/photo-1.heic", launcher.launched!!.single().path)
        assertEquals("image/heic", launcher.launched!!.single().mimeType)
    }

    @Test
    fun anMkvIsSentAsAnMkv() {
        val m = model()
        m.start(listOf(add("video/x-matroska", byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1, 2), video = true)))
        assertEquals("share/f1/video-1.mkv", launcher.launched!!.single().path)
        assertEquals("video/x-matroska", launcher.launched!!.single().mimeType)
    }

    @Test
    fun namesCountPhotosAndVideosApart() {
        val m = model()
        val video = mp4()
        m.start(listOf(add("image/jpeg"), add("video/mp4", video, video = true), add("image/png", png())))
        assertEquals(listOf("share/f1/photo-1.jpg", "share/f1/video-1.mp4", "share/f1/photo-2.png"), launcher.launched!!.map { it.path })
    }

    // ---- P21.25: a copy goes under the item's own name --------------------------------

    private fun named(name: String, mime: String = "image/jpeg", video: Boolean = false): ItemV2 {
        val item = add(mime, video = video)
        vault.renameItem(item.id, name)
        return vault.items.single { it.id == item.id }
    }

    @Test
    fun aRenamedPhotoOrVideoIsSharedUnderItsNameAndAnUnnamedOneIsNumbered() {
        val m = model()
        m.start(listOf(named("Beach day.jpg"), add("image/jpeg"), named("Holiday.mkv", "video/x-matroska", video = true), add("video/mp4", mp4(), video = true)))
        assertEquals(
            listOf("share/f1/Beach day.jpg", "share/f1/photo-1.jpg", "share/f1/Holiday.mkv", "share/f1/video-1.mp4"),
            launcher.launched!!.map { it.path },
        )
    }

    @Test
    fun twoPhotosWithOneNameAreBothSent() {
        val m = model()
        m.start(listOf(named("Beach.jpg"), named("Beach.jpg")))
        assertEquals(listOf("share/f1/Beach.jpg", "share/f1/Beach (2).jpg"), launcher.launched!!.map { it.path })
    }

    @Test
    fun aNameKeepsAKnownEndingAndGetsOneOtherwise() {
        assertEquals("IMG.JPEG", namedCopyName(named("IMG.JPEG"), fresh = false))
        assertEquals("Trip v1.2.jpg", namedCopyName(named("Trip v1.2"), fresh = false))
        assertEquals("holiday.mp4", namedCopyName(named("holiday", "video/mp4", video = true), fresh = false))
        assertEquals("a_b.jpg", namedCopyName(named("a/b.jpg"), fresh = false))
        assertEquals("_._x.jpg", namedCopyName(named("../x.jpg"), fresh = false))
        assertNull(namedCopyName(add("image/jpeg"), fresh = false))
        assertNull(namedCopyName(file("a.txt", "text/plain", byteArrayOf(1)), fresh = false), "a file keeps its own rule")
    }

    @Test
    fun aSmallerCopyOfANamedPhotoIsThatNameAsAJpeg() {
        val m = transformingModel()
        m.start(listOf(named("Beach.png", "image/png"), named("Sea.jpg")), ShareOptions(size = ShareSize.SMALLER))
        assertEquals(listOf("share/f1/Beach.jpg", "share/f1/Sea.jpg"), launcher.launched!!.map { it.path })
        assertEquals("Trip v1.2.jpg", namedCopyName(named("Trip v1.2"), fresh = true))
    }

    @Test
    fun notEnoughSpaceIsSaidAndNothingIsWritten() {
        fs.usable = ShareModel.SPARE_BYTES
        val m = model()
        m.start(listOf(add("image/jpeg")))
        assertEquals("there is not enough free space on the phone", assertNotNull(m.summary).notShared.single().reason)
    }

    @Test
    fun stopEndsItAndSharesNothing() {
        inline = false
        val m = model()
        m.start(listOf(add("image/jpeg"), add("image/jpeg")))
        assertTrue(m.running)
        assertEquals(1, holds)
        m.cancel()
        queued.removeFirst()()
        assertNull(launcher.launched)
        assertTrue(assertNotNull(m.summary).cancelled)
        assertFalse(fs.exists("share/f1"))
        assertEquals(0, holds)
    }

    @Test
    fun aLockWhileCopyingSaysNothingAndOpensNothing() {
        inline = false
        val m = model()
        m.start(listOf(add("image/jpeg")))
        vault.lock()
        queued.removeFirst()()
        assertNull(launcher.launched)
        assertNull(m.summary)
        assertFalse(m.running)
        assertEquals(0, holds)
    }

    @Test
    fun aLockAfterTheCopiesButBeforeTheSheetOpensNothing() {
        // P16.5 final review: the copies are made, the vault locks, then the main thread runs.
        mainInline = false
        val m = model()
        m.start(listOf(add("image/jpeg")))
        assertTrue(fs.exists("share/f1"))
        vault.lock()
        while (mainQueued.isNotEmpty()) mainQueued.removeFirst()()
        assertNull(launcher.launched, "no sheet after a lock")
        assertFalse(m.sheetOpen)
        assertFalse(m.running)
        assertNull(m.summary)
        assertFalse(fs.exists("share/f1"), "and the copies are deleted")
        assertEquals(0, holds)
    }

    @Test
    fun oneShareAtATime() {
        val m = model()
        val item = add("image/jpeg")
        m.start(listOf(item))
        val first = launcher.launched
        m.start(listOf(item)) // the sheet is still open
        assertTrue(first === launcher.launched)
    }

    // ---- P16.5: files are sent as they are -------------------------------------------

    private fun file(name: String, mime: String, bytes: ByteArray): ItemV2 =
        vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, mime, createdAt = 1, addedAt = 1, originalName = name, source = ItemV2.SOURCE_IMPORT),
            AppVaults.source(bytes),
            null,
        )

    @Test
    fun aFileIsSharedUnchangedUnderItsName() {
        // Text that a cleaner would strip from a photo stays: a document is sent as it is.
        val pdf = "%PDF-1.7\n/Author (Home, 12 Elm St)\n".encodeToByteArray() + AppVaults.content(150_000)
        val m = model()
        m.start(listOf(file("Lease.pdf", "application/pdf", pdf)))
        val shared = assertNotNull(launcher.launched).single()
        assertTrue(shared.path.endsWith("/Lease.pdf"), shared.path)
        assertEquals("share/f1/Lease.pdf", shared.path)
        assertEquals("application/pdf", shared.mimeType)
        assertContentEquals(pdf, launcher.contents.single())
        assertEquals(0, reencoded)
        launcher.returned!!()
        assertFalse(fs.exists("share/f1"), "deleted when the sheet comes back, as photos are")
        assertNull(m.summary)
    }

    @Test
    fun aFileWithAHostileNameStaysInsideShare() {
        val m = model()
        m.start(listOf(file("../x", "application/octet-stream", byteArrayOf(1, 2, 3))))
        val path = assertNotNull(launcher.launched).single().path
        assertTrue(path.startsWith("share/"), path)
        assertTrue(path.startsWith("share/f1/"), path)
        assertFalse(path.removePrefix("share/f1/").contains('/'), path)
        assertFalse(path.contains("/../"), path)
        assertContentEquals(byteArrayOf(1, 2, 3), launcher.contents.single())
    }

    @Test
    fun twoFilesWithOneNameAreBothSent() {
        val m = model()
        val photo = add("image/jpeg")
        m.start(listOf(file("Scan.pdf", "application/pdf", byteArrayOf(1)), photo, file("Scan.pdf", "application/pdf", byteArrayOf(2))))
        val launched = assertNotNull(launcher.launched)
        assertEquals(listOf("share/f1/Scan.pdf", "share/f1/photo-1.jpg", "share/f1/Scan (2).pdf"), launched.map { it.path })
        assertContentEquals(byteArrayOf(1), launcher.contents[0])
        assertContentEquals(byteArrayOf(2), launcher.contents[2])
        assertContentEquals(jpeg, launcher.contents[1], "the photo beside them is sent as stored too")
    }

    @Test
    fun aFileWithNoNameIsNamedByItsType() {
        val m = model()
        m.start(listOf(file("", "text/plain", "hello".encodeToByteArray()), file("", "application/x-unknown", byteArrayOf(9))))
        assertEquals(listOf("share/f1/File.txt", "share/f1/File.bin"), launcher.launched!!.map { it.path })
        assertEquals(listOf("text/plain", "application/x-unknown"), launcher.launched!!.map { it.mimeType })
    }

    @Test
    fun aStoredTypeIsSentNormalised() {
        // Stored before the final review's fix, as the provider gave it.
        val m = model()
        m.start(listOf(file("a.txt", "Text/Plain; charset=UTF-8", byteArrayOf(1)), file("b", "text/<b>junk", byteArrayOf(2))))
        assertEquals(listOf("text/plain", "application/octet-stream"), launcher.launched!!.map { it.mimeType })
    }

    // ---- Small valid files -----------------------------------------------------------

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val payload = parts.fold(ByteArray(0)) { a, b -> a + b }
        return be32(8 + payload.size) + type.encodeToByteArray() + payload
    }

    private fun mp4() = box("ftyp", "isom".encodeToByteArray(), ByteArray(8)) + box("mdat", ByteArray(2_000) { 5 }) +
        box("moov", box("mvhd", ByteArray(100)))

    // ---- P9.3: smaller and cropped copies ------------------------------------------

    private val transformed = ArrayList<Pair<ItemV2, ShareOptions>>()
    private val small = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())

    private fun transformingModel(fail: String? = null): ShareModel {
        launcher.fs = fs
        return ShareModel(
            vault, fs, { if (inline) it() else queued += it }, { it() }, launcher,
            reencode = { _, _, sink -> reencoded++; sink.write(jpeg, 0, jpeg.size) },
            holdIdle = { holds++; ({ holds-- }) },
            newFolderName = { "f1" },
            transform = { _, item, options, sink ->
                fail?.let { throw NotCleanedException(it) }
                transformed += item to options
                sink.write(small, 0, small.size)
            },
        )
    }

    @Test
    fun aSmallerPhotoIsAFreshJpegAndAVideoIsCleanedAsBefore() {
        val m = transformingModel()
        val video = mp4()
        val photo = add("image/png", png())
        m.start(listOf(photo, add("video/mp4", video, video = true)), ShareOptions(size = ShareSize.SMALLER))
        assertEquals(listOf("share/f1/photo-1.jpg", "share/f1/video-1.mp4"), launcher.launched!!.map { it.path })
        assertEquals(listOf("image/jpeg", "video/mp4"), launcher.launched!!.map { it.mimeType })
        assertContentEquals(small, launcher.contents[0], "the platform's fresh JPEG")
        assertEquals(listOf(photo.id), transformed.map { it.first.id }, "the video is not handed over")
        assertEquals(ShareSize.SMALLER, transformed.single().second.size)
    }

    @Test
    fun originalSizeSendsTheStoredPhotoAndNeverTheTransform() {
        val m = transformingModel()
        m.start(listOf(add("image/jpeg")), ShareOptions())
        assertTrue(transformed.isEmpty())
        assertContentEquals(jpeg, launcher.contents.single(), "as stored (P21.22)")
    }

    @Test
    fun aCropIsKeptForOnePhotoAndDroppedForSeveral() {
        val crop = com.cairnlabs.core.edit.NormRect(0.1f, 0.1f, 0.6f, 0.9f)
        transformingModel().start(listOf(add("image/jpeg")), ShareOptions(crop = crop, rotation = 90))
        assertEquals(crop, transformed.single().second.crop)
        assertEquals(90, transformed.single().second.rotation)
        transformed.clear()
        launcher.returned?.invoke()
        transformingModel().start(listOf(add("image/jpeg"), add("image/jpeg")), ShareOptions(size = ShareSize.SMALLEST, crop = crop, rotation = 90))
        assertEquals(2, transformed.size)
        assertTrue(transformed.all { it.second.crop == null && it.second.rotation == 0 && it.second.size == ShareSize.SMALLEST })
    }

    @Test
    fun coversGoIntoTheFreshCopyAndAPhotoThatCannotTakeThemIsNotShared() {
        val box = listOf(com.cairnlabs.core.edit.Cover(com.cairnlabs.core.edit.NormRect(0.1f, 0.1f, 0.4f, 0.4f), coarse = false))
        transformingModel().start(listOf(add("image/jpeg")), ShareOptions(covers = box))
        assertEquals(box, transformed.single().second.covers, "drawn into the fresh copy")
        transformed.clear()
        launcher.returned?.invoke()
        launcher.launched = null
        // A GIF cannot be made as a fresh copy: it would leave uncovered, so it does not leave at all.
        val m = transformingModel()
        m.start(listOf(add("image/gif")), ShareOptions(covers = box))
        assertTrue(transformed.isEmpty())
        assertNull(launcher.launched)
        assertEquals(ShareModel.COVERS_NOT_APPLIED, m.summary!!.notShared.single().reason)
    }

    @Test
    fun aPhotoThatCannotBeMadeSmallerIsNotSharedAndSaysWhy() {
        val m = transformingModel(fail = "it is too large to change here")
        m.start(listOf(add("image/jpeg")), ShareOptions(size = ShareSize.SMALLER))
        assertNull(launcher.launched)
        assertEquals("it is too large to change here", m.summary!!.notShared.single().reason)
        assertTrue(fs.list("share").isEmpty() || !fs.exists("share/f1"), "nothing is left behind")
    }

    @Test
    fun theSizesAndTheirArithmetic() {
        assertEquals(2048 to 1536, ShareSizing.fit(4000, 3000, 2048))
        assertEquals(960 to 1280, ShareSizing.fit(3000, 4000, 1280))
        assertEquals(1000 to 800, ShareSizing.fit(1000, 800, 1280), "never enlarged")
        assertEquals(4000 to 3000, ShareSizing.fit(4000, 3000, null))
        assertEquals(2048 to 1, ShareSizing.fit(10_000, 1, 2048), "a sliver keeps a pixel")
        assertEquals(1, ShareSizing.sampleFor(4000, 3000, 2048), "half would be under 2048")
        assertEquals(4, ShareSizing.sampleFor(9000, 6000, 1280))
        assertEquals(1, ShareSizing.sampleFor(9000, 6000, null))
        assertFalse(ShareOptions().transforms)
        assertTrue(ShareOptions(rotation = 90).transforms)
        val video = add("video/mp4", mp4(), video = true)
        val gif = add("image/gif")
        assertFalse(ShareOptions(size = ShareSize.SMALLER).appliesTo(video))
        assertFalse(ShareOptions(size = ShareSize.SMALLER).appliesTo(gif), "a type P9.1 refuses stays refused")
        assertTrue(ShareOptions(size = ShareSize.SMALLER).appliesTo(add("image/heic")))
    }

    private fun png(): ByteArray {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val t = type.encodeToByteArray()
            return be32(data.size) + t + data + be32(com.cairnlabs.core.io.Crc32.of(t + data).toInt())
        }
        return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            chunk("IHDR", ByteArray(13)) + chunk("IDAT", ByteArray(100)) + chunk("IEND", ByteArray(0))
    }
}
