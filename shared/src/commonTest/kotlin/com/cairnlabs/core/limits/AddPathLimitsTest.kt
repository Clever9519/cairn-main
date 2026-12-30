package com.cairnlabs.core.limits

import com.cairnlabs.core.camera.CameraEngine
import com.cairnlabs.core.camera.CameraEvents
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.CameraPermission
import com.cairnlabs.core.camera.CameraSaved
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.camera.RecordingEvents
import com.cairnlabs.core.camera.SelfTimer
import com.cairnlabs.core.camera.VideoAbilities
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.CropMath
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.edit.PhotoEditModel
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.imports.FakeImportSource
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.imports.ItemPipeline
import com.cairnlabs.core.imports.itemSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.phoneCameraMayOpen
import com.cairnlabs.core.scan.FakeScanPlatform
import com.cairnlabs.core.scan.PartialScan
import com.cairnlabs.core.scan.ScanFormat
import com.cairnlabs.core.scan.ScanModel
import com.cairnlabs.core.scan.ScanStep
import com.cairnlabs.core.ui.Tone
import com.cairnlabs.core.ui.freeLimitText
import com.cairnlabs.core.ui.importSummary
import com.cairnlabs.core.ui.importTone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 11 §4.2: every user-facing add path takes exactly what the limit leaves, and refuses one more. */
class AddPathLimitsTest {

    private lateinit var vault: UnlockedVaultV2
    private lateinit var allowance: ItemAllowance

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = TestVaultsV2.create(MemoryFileSystem())
        allowance = freeAllowance(vault)
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun count(kind: LimitKind) = MediaCounts.of(vault.items).count(kind)

    // ---- The vault camera --------------------------------------------------------------

    private class Engine(val events: CameraEvents) : CameraEngine {
        var shots = 0
        var recording: RecordingEvents? = null
        var stops = 0
        override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {
            shots++
            onJpeg(byteArrayOf(1, 2, 3))
        }
        override fun setFlash(mode: FlashMode) {}
        override fun focusAt(x: Float, y: Float) {}
        override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
            recording = events
            return true
        }
        override fun stopRecording() { stops++ }
        override fun release() {}
    }

    private lateinit var engine: Engine

    /** Saves waiting for [land], as the app's run on the vault's worker. */
    private val saves = mutableListOf<() -> Unit>()

    private fun land() {
        while (saves.isNotEmpty()) saves.removeAt(0)()
    }

    private fun camera(): CameraModel {
        val granted = object : CameraPermission {
            override fun granted() = true
            override fun request(onResult: (Boolean) -> Unit) = onResult(true)
            override fun openSettings() {}
        }
        val model = CameraModel(
            permission = granted,
            hasLens = { true },
            newEngine = { _, events -> Engine(events).also { engine = it } },
            save = { _, done -> saves += { done(CameraSaved.InVault(vault.fill(ItemV2.MEDIA_PHOTO, 1).single())) } },
            saveVideo = { path, _, _, done ->
                saves += { done(path?.let { CameraSaved.InVault(vault.fill(ItemV2.MEDIA_VIDEO, 1).single()) }) }
            },
            schedule = { _, block -> block(); {} },
            allowance = allowance,
        )
        model.start()
        engine.events.onOpened()
        return model
    }

    @Test
    fun theShutterTakesTheHundredthPhotoAndNoMore() {
        vault.fill(ItemV2.MEDIA_PHOTO, 99)
        val camera = camera()
        camera.shutter()
        // Not in the vault yet, but its place is taken: a second press captures nothing.
        camera.shutter()
        assertEquals(1, engine.shots)
        assertEquals(LimitKind.PHOTOS, allowance.refused)
        land()
        assertEquals(100, count(LimitKind.PHOTOS))
        camera.shutter()
        assertEquals(1, engine.shots)
        assertEquals(100, count(LimitKind.PHOTOS))
    }

    @Test
    fun theSelfTimerIsRefusedAtThePress() {
        vault.fill(ItemV2.MEDIA_PHOTO, 100)
        val camera = camera()
        camera.selectTimer(SelfTimer.THREE)
        camera.shutter()
        assertNull(camera.countdown)
        assertEquals(0, engine.shots)
        assertEquals(LimitKind.PHOTOS, allowance.refused)
    }

    @Test
    fun aRecordingStartedAtNineVideosIsSavedAndTheNextIsRefused() {
        vault.fill(ItemV2.MEDIA_VIDEO, 9)
        val camera = camera()
        camera.selectMode(CaptureMode.VIDEO)
        camera.record()
        assertTrue(camera.recording)
        // Something else fills the limit meanwhile: the recording is not cut off.
        vault.fill(ItemV2.MEDIA_VIDEO, 1)
        assertTrue(camera.recording)
        camera.record()
        assertEquals(1, engine.stops, "the second press still stops it")
        engine.recording!!.onFinished("rec/a")
        land()
        assertEquals(11, count(LimitKind.VIDEOS), "saved")
        camera.record()
        assertFalse(camera.recording)
        assertEquals(LimitKind.VIDEOS, allowance.refused)
    }

    @Test
    fun aVideoStillBeingSealedHoldsItsPlace() {
        vault.fill(ItemV2.MEDIA_VIDEO, 9)
        val camera = camera()
        camera.selectMode(CaptureMode.VIDEO)
        camera.record()
        engine.recording!!.onFinished("rec/a")
        camera.record()
        assertFalse(camera.recording)
        land()
        assertEquals(10, count(LimitKind.VIDEOS))
    }

    @Test
    fun aRecordingThatLeftNothingFreesItsPlace() {
        vault.fill(ItemV2.MEDIA_VIDEO, 9)
        val camera = camera()
        camera.selectMode(CaptureMode.VIDEO)
        camera.record()
        engine.recording!!.onFinished(null)
        land()
        assertEquals(1, allowance.allowance(LimitKind.VIDEOS))
    }

    @Test
    fun aPhotoWhileRecordingIsAPhotoLikeAnyOtherAndRefusingItLeavesTheRecordingRunning() {
        vault.fill(ItemV2.MEDIA_PHOTO, 100)
        val camera = camera()
        camera.selectMode(CaptureMode.VIDEO)
        engine.events.onVideoAbilities(VideoAbilities(snapshot = true))
        camera.record()
        camera.snapshot()
        assertEquals(0, engine.shots)
        assertEquals(LimitKind.PHOTOS, allowance.refused)
        assertTrue(camera.recording)
        assertEquals(0, engine.stops)
    }

    // ---- The phone's camera ------------------------------------------------------------

    @Test
    fun thePhonesCameraOpensOnlyWhileThereIsRoom() {
        vault.fill(ItemV2.MEDIA_PHOTO, 99)
        vault.fill(ItemV2.MEDIA_VIDEO, 10)
        assertTrue(phoneCameraMayOpen(allowance, CaptureMode.PHOTO))
        assertFalse(phoneCameraMayOpen(allowance, CaptureMode.VIDEO))
        assertEquals(LimitKind.VIDEOS, allowance.refused)
        vault.fill(ItemV2.MEDIA_PHOTO, 1)
        assertFalse(phoneCameraMayOpen(allowance, CaptureMode.PHOTO))
        assertEquals(LimitKind.PHOTOS, allowance.refused)
    }

    // ---- Imports: the gallery, the file picker, a share --------------------------------

    private fun photoSource() = FakeImportSource(PhoneCameraFixtures.jpegWithGps())
    private fun videoSource() = FakeImportSource(byteArrayOf(0, 0, 0, 24) + "ftypisom".encodeToByteArray() + ByteArray(40))
    private fun fileSource() = FakeImportSource("%PDF-1.7 a document".encodeToByteArray(), name = "a.pdf")

    private fun import(picked: List<FakeImportSource>, shared: Boolean = false, gallery: Boolean = false): ImportModel {
        val model = ImportModel(
            vault = vault,
            importOne = { v, handle ->
                val source = handle as FakeImportSource
                if (gallery) {
                    allowance.importing { allowed -> ItemPipeline.pickedMedia(source, v.itemSink(), { 1 }, allowed) }
                } else {
                    allowance.importing { allowed -> ItemPipeline.picked(source, v.itemSink(), { 1 }, if (shared) ItemV2.SOURCE_SHARE_IN else ItemV2.SOURCE_IMPORT, allowed) }
                }
            },
            worker = { it() },
            main = { it() },
            holdIdle = { ({}) },
            onAdded = {},
        )
        model.start(picked)
        return model
    }

    @Test
    fun aGalleryBatchAcrossTheLimitAddsExactlyTheAllowanceInTheOrderPicked() {
        vault.fill(ItemV2.MEDIA_PHOTO, 97)
        val picked = List(15) { photoSource() }
        val model = import(picked, gallery = true)
        assertEquals(100, count(LimitKind.PHOTOS))
        assertEquals(3, model.added)
        assertEquals<List<Any>>(picked.take(3), model.addedHandles, "only these may have their originals deleted")
        assertEquals(mapOf(LimitKind.PHOTOS to 12), model.overLimit)
        assertEquals(0, model.failed)
        assertTrue(picked.drop(3).all { it.streamed == 0 }, "what was left out is not read")
        assertEquals("3 added. 12 weren't added. Free keeps 100 photos; Pro has no limit.", importSummary(model))
        assertEquals(Tone.INFO, importTone(model.added, 0, 0, 0, false, 12))
    }

    @Test
    fun eachKindStopsAtItsOwnLimitAndTheOthersCarryOn() {
        vault.fill(ItemV2.MEDIA_VIDEO, 9)
        vault.fill(ItemV2.MEDIA_FILE, 19)
        val model = import(listOf(videoSource(), videoSource(), fileSource(), fileSource(), fileSource(), photoSource()))
        assertEquals(10, count(LimitKind.VIDEOS))
        assertEquals(20, count(LimitKind.FILES))
        assertEquals(1, count(LimitKind.PHOTOS))
        assertEquals(3, model.added)
        assertEquals(mapOf(LimitKind.VIDEOS to 1, LimitKind.FILES to 2), model.overLimit)
        assertEquals("3 added. 1 wasn't added. Free keeps 10 videos; Pro has no limit. 2 weren't added. Free keeps 20 files; Pro has no limit.", importSummary(model))
    }

    @Test
    fun aShareWhileUnlockedAtTheLimitAddsNothing() {
        vault.fill(ItemV2.MEDIA_FILE, 20)
        val model = import(listOf(fileSource()), shared = true)
        assertEquals(20, count(LimitKind.FILES))
        assertEquals(0, model.added)
        assertTrue(model.addedHandles.isEmpty())
        assertEquals("0 added. 1 wasn't added. Free keeps 20 files; Pro has no limit.", importSummary(model))
    }

    @Test
    fun anImportLeavesRoomForAShotNotYetSaved() {
        vault.fill(ItemV2.MEDIA_PHOTO, 98)
        val camera = camera()
        camera.shutter()
        val model = import(listOf(photoSource(), photoSource()), gallery = true)
        assertEquals(1, model.added)
        land()
        assertEquals(100, count(LimitKind.PHOTOS))
    }

    @Test
    fun aSaveWhileLockedIsNeverLimited() {
        vault.fill(ItemV2.MEDIA_FILE, 20)
        assertEquals(
            com.cairnlabs.core.imports.ImportItemResult.ADDED,
            ItemPipeline.sharedLocked(fileSource(), vault.itemSink(), { 1 }),
        )
    }

    // ---- The scanner -------------------------------------------------------------------

    private fun scan(): ScanModel = ScanModel(
        vault, FakeScanPlatform(),
        worker = { it() },
        main = { it() },
        now = { 1_795_267_500_000L },
        allowance = allowance,
    )

    private fun ScanModel.onePageToSave() {
        addJpeg(byteArrayOf(1)) {}
        review()
        toSave()
    }

    @Test
    fun theTwentiethFileMayBeAScanAndTheNextKeepsItsPages() {
        val files = vault.fill(ItemV2.MEDIA_FILE, 19)
        val first = scan()
        first.onePageToSave()
        first.save()
        assertEquals(ScanStep.SAVED, first.step)
        assertEquals(20, count(LimitKind.FILES))

        val second = scan()
        second.onePageToSave()
        assertNull(allowance.refused, "the pages and the editor are open to anyone")
        second.save()
        assertEquals(LimitKind.FILES, allowance.refused)
        assertEquals(ScanStep.SAVE, second.step)
        assertEquals(1, second.pageCount, "nothing lost")
        assertEquals(20, count(LimitKind.FILES))
        // Room again (a file deleted): the same pages save.
        vault.moveToRecentlyDeleted(listOf(files[0].id), 5)
        second.save()
        assertEquals(ScanStep.SAVED, second.step)
        assertEquals(20, count(LimitKind.FILES))
        assertEquals(0, allowance.allowance(LimitKind.FILES))
    }

    // ---- Edit --------------------------------------------------------------------------

    private fun edit(item: ItemV2, saved: (ItemV2) -> Unit) = PhotoEditModel(
        vault, item, 4000f, 3000f,
        { _, _, _, _, _ -> EditedPhoto(byteArrayOf(9, 9), null, 3000, 4000) },
        worker = { it() },
        main = { it() },
        now = { 7 },
        onSaved = saved,
        allowance = allowance,
    ).also { it.rotateRight() }

    @Test
    fun saveAsACopyIsRefusedAtTheLimitAndReplaceStillWorks() {
        val photos = vault.fill(ItemV2.MEDIA_PHOTO, 99)
        var saved: ItemV2? = null
        edit(photos[0]) { saved = it }.save(replace = false)
        assertNotNull(saved)
        assertEquals(100, count(LimitKind.PHOTOS))

        saved = null
        val model = edit(photos[1]) { saved = it }
        model.save(replace = false)
        assertNull(saved)
        assertEquals(LimitKind.PHOTOS, allowance.refused)
        assertTrue(model.unsaved, "the edit is still on screen")
        assertFalse(model.busy)
        assertTrue(CropMath.same(model.crop, com.cairnlabs.core.edit.NormRect.FULL))
        assertEquals(100, count(LimitKind.PHOTOS))

        model.save(replace = true)
        assertNotNull(saved)
        assertEquals(100, count(LimitKind.PHOTOS))
    }

    // ---- Review I1: two adds at once never make 101 -------------------------------------

    @Test
    fun anImportsItemHoldsItsPlaceWhileItIsEncryptedSoTheShutterCannotTakeIt() {
        vault.fill(ItemV2.MEDIA_PHOTO, 99)
        val camera = camera()
        allowance.importing { allowed ->
            assertTrue(allowed(ItemV2.MEDIA_PHOTO), "the import's item takes the last place")
            // Meanwhile, on the main thread: the shutter.
            camera.shutter()
            land()
            assertEquals(0, engine.shots, "no shot is taken")
            assertEquals(LimitKind.PHOTOS, allowance.refused)
            vault.fill(ItemV2.MEDIA_PHOTO, 1) // The import's item lands.
        }
        assertEquals(100, count(LimitKind.PHOTOS))
        assertEquals(0, allowance.allowance(LimitKind.PHOTOS))
    }

    @Test
    fun anImportItemThatDoesNotLandFreesItsPlace() {
        vault.fill(ItemV2.MEDIA_VIDEO, 9)
        allowance.importing { allowed -> assertTrue(allowed(ItemV2.MEDIA_VIDEO)); assertEquals(0, allowance.allowance(LimitKind.VIDEOS)) }
        assertEquals(1, allowance.allowance(LimitKind.VIDEOS))
        runCatching { allowance.importing<Unit> { allowed -> allowed(ItemV2.MEDIA_VIDEO); error("the copy failed") } }
        assertEquals(1, allowance.allowance(LimitKind.VIDEOS))
        // Kinds that never count take nothing.
        allowance.importing { allowed -> assertTrue(allowed(ItemV2.MEDIA_AUDIO)) }
        assertNull(allowance.refused, "an import says nothing itself: its card counts what was left out")
    }

    @Test
    fun takeChecksAndHoldsInOneStep() {
        vault.fill(ItemV2.MEDIA_FILE, 19)
        val first = allowance.take(LimitKind.FILES)
        assertNotNull(first)
        assertNull(allowance.take(LimitKind.FILES), "the last place is held")
        assertEquals(LimitKind.FILES, allowance.refused)
        allowance.dismiss()
        assertNull(allowance.take(LimitKind.FILES, quietly = true))
        assertNull(allowance.refused)
        first()
        first()
        assertNotNull(allowance.take(LimitKind.FILES), "released, once, however often it is called")
    }

    @Test
    fun theFilesTabsCardIsNotGreenWhenTheLimitLeftFilesOut() {
        vault.fill(ItemV2.MEDIA_FILE, 18)
        val model = import(List(5) { fileSource() })
        assertEquals(2, model.added)
        assertEquals(mapOf(LimitKind.FILES to 3), model.overLimit)
        assertEquals(Tone.INFO, importTone(model))
        assertEquals("2 added. 3 weren't added. Free keeps 20 files; Pro has no limit.", importSummary(model))
    }

    @Test
    fun theRefusalSaysTheLimit() {
        assertEquals(
            "The free limit is 10 videos. Nothing was added or lost.",
            freeLimitText(LimitKind.VIDEOS),
        )
    }

    /** P23.2: scan pages saved as photos count against the photo limit; what does not fit stays in the scan. */
    @Test
    fun aScanSavedAsPhotosStopsAtThePhotoLimitAndKeepsTheOtherPages() {
        vault.fill(ItemV2.MEDIA_PHOTO, 98)
        val m = scan()
        repeat(3) { m.addJpeg(byteArrayOf(1)) {} }
        m.review()
        m.toSave()
        m.chooseFormat(ScanFormat.PHOTOS)
        m.save()
        assertEquals(100, count(LimitKind.PHOTOS))
        assertEquals(ScanStep.SAVE, m.step)
        assertEquals(1, m.pageCount)
        assertEquals(PartialScan(saved = 2, left = 1, limit = true), m.partial)
        assertEquals(
            "2 of 3 pages saved to Photos. The rest were not: the free limit is 100 photos. They are still here.",
            m.partial!!.text,
        )
        assertNull(allowance.refused, "the page says it; no sheet over it")

        m.save()
        assertEquals(LimitKind.PHOTOS, allowance.refused)
        assertEquals(1, m.pageCount, "nothing lost")
        assertEquals(100, count(LimitKind.PHOTOS))
        assertEquals(0, allowance.allowance(LimitKind.PHOTOS), "no place left held")

        // The same page can still be a PDF: that is a file.
        m.chooseFormat(ScanFormat.PDF)
        m.save()
        assertEquals(ScanStep.SAVED, m.step)
        assertEquals(1, count(LimitKind.FILES))
    }
}
