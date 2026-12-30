package com.cairnlabs.core.smart

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The model downloader (Owner 2026-12-25) against a fake host: only the listed addresses, a resume from the part with a
 * Range, a hash checked before the rename (a wrong file deleted, never kept), at most three retries, cancel and remove.
 * The files are the real list's names and sizes; a test that wants a match gives the downloader the made-up bytes' hashes.
 */
class ModelDownloaderTest {
    private fun dir(): File = Files.createTempDirectory("models").toFile().also { it.deleteOnExit() }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Serves [files] by name; [cutAfter] ends a body early, [corrupt] flips a byte, [code] answers instead. */
    private class FakeHost(val files: Map<String, ByteArray>) : ModelFetch {
        val asked = ArrayList<Pair<String, Long>>()
        var cutAfter: Long = Long.MAX_VALUE
        var corrupt = false
        var code: Int? = null
        var ignoreRange = false
        var failures = 0

        override fun get(address: String, from: Long): ModelResponse {
            asked += address to from
            assertTrue(address.startsWith(ModelList.BASE_URL), address)
            if (failures > 0) {
                failures--
                throw IOException("down")
            }
            code?.let { return ModelResponse(it, null, -1, ByteArrayInputStream(ByteArray(0))) {} }
            val all = files.getValue(address.removePrefix(ModelList.BASE_URL)).let { if (corrupt) it.copyOf().also { c -> c[c.size - 1] = (c[c.size - 1] + 1).toByte() } else it }
            val start = if (ignoreRange) 0L else from
            val body = all.copyOfRange(start.toInt(), all.size)
            val sent = minOf(cutAfter, body.size.toLong()).toInt()
            val stream: InputStream = object : InputStream() {
                var at = 0
                override fun read(): Int = if (at >= sent) throw IOException("cut") else body[at++].toInt() and 0xff
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (at >= body.size) return -1
                    if (at >= sent) throw IOException("cut")
                    val n = minOf(len, sent - at)
                    System.arraycopy(body, at, b, off, n)
                    at += n
                    return n
                }
            }
            return if (start > 0) ModelResponse(206, start, body.size.toLong(), stream) {}
            else ModelResponse(200, null, body.size.toLong(), stream) {}
        }
    }

    // Text reading's two files are the smallest feature (16.5 MB): the tests use their real names and sizes.
    private val feature = SmartFeature.TEXT_READING
    private val real = ModelList.files(feature)

    @Test
    fun theListHasOneHttpsBaseAndEveryFeatureButColoursNeedsFiles() {
        assertTrue(ModelList.BASE_URL.startsWith("https://") && ModelList.BASE_URL.endsWith("/"))
        for (f in SmartFeature.entries) assertTrue(ModelList.files(f).isNotEmpty(), "$f")
        for (file in ModelList.all()) {
            assertEquals(ModelList.BASE_URL + file.name, ModelList.addressOf(file))
            assertTrue(Regex("[a-z0-9_.]+").matches(file.name), file.name)
            assertTrue(Regex("[0-9a-f]{64}").matches(file.sha256), file.name)
        }
        assertEquals("87 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.PHOTO_SEARCH)))
        assertEquals("16 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.TEXT_READING)))
        assertEquals("77 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.SPEECH)))
        assertEquals("131 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.FACES)))
        assertEquals("311 MB", ModelList.megabytes(ModelList.all().sumOf { it.size }))
        assertEquals("1 MB", ModelList.megabytes(1))
        // iPhone has its own list (Core ML), in its own folder: IosModelDownloaderTest.
        assertTrue(ModelList.files(SmartFeature.PHOTO_SEARCH, ModelPlatform.IOS).none { f -> ModelList.all().any { it.name == f.name } })
    }

    /** Bytes made to the real sizes of text reading's files: their hashes are not the list's, so tests that want a match give their own list. */
    private fun realBytes(): Map<String, ByteArray> = real.associate { it.name to ByteArray(it.size.toInt()) { i -> (i * 7 + it.name.length).toByte() } }

    @Test
    fun aDownloadThatDoesNotMatchTheListIsDeletedAndNeverKept() {
        val d = dir()
        // The made-up bytes cannot have the real hashes: the mismatch is deleted, and not fetched again by itself.
        val host = FakeHost(realBytes())
        var slept = 0L
        val dl = ModelDownloader(d, host, { it() }, sleep = { slept += it })
        assertEquals(ModelDownload.State.MISSING, dl.state(feature).state)
        dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, dl.state(feature).state)
        assertEquals(1, host.asked.count { it.first.endsWith(real[0].name) }, "a wrong file is not fetched again without the owner")
        assertEquals(0L, slept)
        assertEquals(0, d.list()!!.size, "nothing kept")
        assertFalse(dl.ready(feature))
        // Try again starts from the first byte.
        dl.start(feature)
        assertEquals(2, host.asked.count { it.first.endsWith(real[0].name) })
        assertTrue(host.asked.all { it.second == 0L }, "a wrong part is deleted, so each try starts from the first byte")
    }

    @Test
    fun aMatchingDownloadResumesFromItsPartAndIsReady() {
        // A list of one feature whose hashes are the made-up bytes', through a downloader on its own small files.
        val d = dir()
        val files = realBytes()
        val host = FakeHost(files)
        host.cutAfter = 1_000_000
        val changes = ArrayList<SmartFeature>()
        val mine = real.map { m -> ModelFile(m.name, m.size, sha(files.getValue(m.name))) }
        val dl = ModelDownloader(d, host, { it() }, onChange = { changes += it }, sleep = {}, list = { mine })
        dl.start(feature)
        assertTrue(changes.isNotEmpty() && changes.all { it == feature }, "progress is said, for this feature only")
        // The first answer was cut after 1 MB: the retry asks from there with a Range, and the rest come whole.
        val first = host.asked.filter { it.first.endsWith(real[0].name) }
        assertEquals(0L, first[0].second)
        assertEquals(1_000_000L, first[1].second, "resumed from the part")
        assertEquals(ModelDownload.State.FAILED, dl.state(feature).state, "every answer is cut, so it runs out of retries")
        host.cutAfter = Long.MAX_VALUE
        host.asked.clear()
        dl.start(feature)
        assertTrue(dl.ready(feature))
        assertEquals(ModelDownload.State.READY, dl.state(feature).state)
        for (m in mine) {
            val kept = ModelCopies.fileOf(d, m)
            assertContentEquals(files.getValue(m.name), kept.readBytes())
            assertFalse(ModelCopies.partOf(d, m).exists())
        }
        assertTrue(host.asked.all { it.second > 0L }, "each file went on from its part")
        // Ready: starting again asks nothing.
        host.asked.clear()
        dl.start(feature)
        assertTrue(host.asked.isEmpty())
    }

    @Test
    fun aHostThatIgnoresTheRangeIsTakenFromTheStart() {
        val d = dir()
        val files = realBytes()
        val host = FakeHost(files)
        val list: (SmartFeature) -> List<ModelFile> = { real.map { m -> ModelFile(m.name, m.size, sha(files.getValue(m.name))) } }
        // A part already here; the host answers 200 with the whole file.
        val m = real[0]
        ModelCopies.partOf(d, ModelFile(m.name, m.size, sha(files.getValue(m.name)))).also { it.parentFile.mkdirs() }.writeBytes(files.getValue(m.name).copyOf(5000))
        host.ignoreRange = true
        val dl = ModelDownloader(d, host, { it() }, sleep = {}, list = list)
        assertEquals(5000L, dl.state(feature).doneBytes, "a part counts as done")
        dl.start(feature)
        assertTrue(dl.ready(feature))
        assertContentEquals(files.getValue(m.name), ModelCopies.fileOf(d, list(feature)[0]).readBytes())
    }

    @Test
    fun errorsAreRetriedThreeTimesAndCancelAndRemoveStopAndDelete() {
        val d = dir()
        val files = realBytes()
        val host = FakeHost(files)
        val list: (SmartFeature) -> List<ModelFile> = { real.map { m -> ModelFile(m.name, m.size, sha(files.getValue(m.name))) } }
        host.failures = 3
        val dl = ModelDownloader(d, host, { it() }, sleep = {}, list = list)
        dl.start(feature)
        assertTrue(dl.ready(feature), "three failures, then the fourth try works")
        host.failures = 4
        ModelCopies.removeAll(d)
        dl.refresh()
        dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, dl.state(feature).state, "a fourth failure is the end")
        // A 404 fails at once: asking again by itself would only bring the same answer.
        host.failures = 0
        host.code = 404
        host.asked.clear()
        dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, dl.state(feature).state)
        assertEquals(1, host.asked.size, "no retries for a 404")
        host.code = null
        // Cancel while queued: nothing is fetched.
        val queued = ArrayList<() -> Unit>()
        val later = ModelDownloader(d, host, { queued += it }, sleep = {}, list = list)
        host.asked.clear()
        later.start(feature)
        assertEquals(ModelDownload.State.QUEUED, later.state(feature).state)
        later.cancel(feature)
        queued.forEach { it() }
        assertTrue(host.asked.isEmpty())
        assertEquals(ModelDownload.State.MISSING, later.state(feature).state)
        // Remove deletes everything.
        dl.start(feature)
        assertTrue(dl.ready(feature))
        assertTrue(dl.bytesHere() > 0)
        dl.removeAll()
        assertEquals(0L, dl.bytesHere())
        assertEquals(ModelDownload.State.MISSING, dl.state(feature).state)
        // A file deleted behind its back (a failed hash at first use) makes the feature need its download again.
        dl.start(feature)
        ModelCopies.fileOf(d, list(feature)[0]).delete()
        assertFalse(dl.ready(feature))
        assertEquals(ModelDownload.State.MISSING, dl.state(feature).state)
    }

    // Small files of their own for each feature, for removing one.
    private fun small(f: SmartFeature, n: Int) = ByteArray(1000 + n) { (it * 3 + f.ordinal * 7 + n).toByte() }
    private val smallBytes = SmartFeature.entries.flatMap { f -> (0..1).map { "${f.name.lowercase()}_$it.onnx" to small(f, it) } }.toMap()
    private fun smallFile(name: String) = smallBytes.getValue(name).let { ModelFile(name, it.size.toLong(), sha(it)) }
    private val smallList: (SmartFeature) -> List<ModelFile> = { f -> (0..1).map { smallFile("${f.name.lowercase()}_$it.onnx") } }

    @Test
    fun removingOneDownloadLeavesTheOthers() {
        val d = dir()
        val dl = ModelDownloader(d, FakeHost(smallBytes), { it() }, sleep = {}, list = smallList)
        SmartFeature.entries.forEach(dl::start)
        assertTrue(SmartFeature.entries.all(dl::ready))
        ModelCopies.partOf(d, smallList(SmartFeature.FACES)[0]).writeBytes(ByteArray(5))
        var done = 0
        dl.remove(SmartFeature.FACES) { done++ }
        assertEquals(1, done)
        assertEquals(ModelDownload(ModelDownload.State.MISSING, 0L, 2001L), dl.state(SmartFeature.FACES))
        assertEquals((SmartFeature.entries - SmartFeature.FACES).flatMap(smallList).map(ModelCopies::nameOf).toSet(), d.list()!!.toSet())
        assertTrue((SmartFeature.entries - SmartFeature.FACES).all(dl::ready))
        dl.start(SmartFeature.FACES)
        assertTrue(dl.ready(SmartFeature.FACES), "it can be downloaded again")
    }

    @Test
    fun removingADownloadThatIsGoingOnStopsItAndTakesItsParts() {
        val d = dir()
        val host = FakeHost(smallBytes)
        val queue = ArrayDeque<() -> Unit>()
        lateinit var dl: ModelDownloader
        val fetch = ModelFetch { address, from ->
            // The first file is here and the second is asked for when Remove is pressed.
            if (address.endsWith("speech_1.onnx")) dl.remove(SmartFeature.SPEECH)
            host.get(address, from)
        }
        dl = ModelDownloader(d, fetch, { queue += it }, sleep = {}, list = smallList)
        ModelCopies.partOf(d, smallList(SmartFeature.SPEECH)[1]).also { it.parentFile.mkdirs() }.writeBytes(ByteArray(10))
        dl.start(SmartFeature.SPEECH)
        dl.start(SmartFeature.FACES)
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(ModelDownload(ModelDownload.State.MISSING, 0L, 2001L), dl.state(SmartFeature.SPEECH))
        assertTrue(dl.ready(SmartFeature.FACES), "the next in the queue goes on")
        assertEquals(smallList(SmartFeature.FACES).map(ModelCopies::nameOf).toSet(), d.list()!!.toSet())
    }

    @Test
    fun aFileThatAnotherFeatureListsTooStaysWhileThatOneHasIt() {
        val d = dir()
        val both = smallFile("faces_0.onnx")
        val list: (SmartFeature) -> List<ModelFile> = { f -> if (f == SmartFeature.TEXT_READING) listOf(both, smallFile("text_reading_1.onnx")) else smallList(f) }
        val dl = ModelDownloader(d, FakeHost(smallBytes), { it() }, sleep = {}, list = list)
        dl.start(SmartFeature.FACES)
        dl.start(SmartFeature.TEXT_READING)
        dl.remove(SmartFeature.FACES)
        assertTrue(dl.ready(SmartFeature.TEXT_READING))
        assertFalse(dl.ready(SmartFeature.FACES))
        dl.remove(SmartFeature.TEXT_READING)
        assertEquals(0, d.list()!!.size, "nobody has it any more")
    }

    @Test
    fun wantedAgainBeforeItsFilesWentItKeepsThem() {
        val d = dir()
        val queue = ArrayDeque<() -> Unit>()
        val dl = ModelDownloader(d, FakeHost(smallBytes), { queue += it }, sleep = {}, list = smallList)
        dl.start(SmartFeature.SPEECH)
        queue.removeFirst()()
        assertTrue(dl.ready(SmartFeature.SPEECH))
        var done = 0
        dl.remove(SmartFeature.SPEECH) { done++ }
        dl.start(SmartFeature.SPEECH)
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, done)
        assertTrue(dl.ready(SmartFeature.SPEECH))
    }

    @Test
    fun contentRangeIsRead() {
        assertEquals(100L, ModelDownloader.rangeStart("bytes 100-199/200"))
        assertNull(ModelDownloader.rangeStart("items 1-2/3"))
        assertNull(ModelDownloader.rangeStart(null))
    }
}
