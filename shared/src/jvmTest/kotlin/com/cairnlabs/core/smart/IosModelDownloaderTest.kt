package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.VaultCrypto
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's model list and downloads (Owner 2026-12-25), on the PC: the shared engine in `iosLogic` against a folder
 * on disk, a fake host and a fake compiler. Only the listed iPhone addresses, a resume from the part with a Range, the
 * hash checked before the rename (a wrong file deleted, never kept), at most three retries, the packages put together
 * and compiled once all three files are checked, cancel and remove.
 */
class IosModelDownloaderTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val hosted: File? = (System.getenv("CAIRN_IOS_MODELS_DIR")?.let(::File) ?: File("/home/claude/models-release/ios")).takeIf { it.isDirectory }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 20)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                d.update(b, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- The iPhone list ----

    @Test
    fun theIphoneListIsItsOwnFolderAtTheSameCommitAndNamesEveryFileOnce() {
        val all = ModelList.all(ModelPlatform.IOS)
        assertEquals(20, all.size)
        assertEquals(all.size, SmartFeature.entries.sumOf { ModelList.files(it, ModelPlatform.IOS).size }, "no file in two features")
        assertTrue(ModelList.files(SmartFeature.TEXT_READING, ModelPlatform.IOS).isEmpty(), "text reading is not offered on iPhone")
        assertEquals(0L, ModelList.bytes(SmartFeature.TEXT_READING, ModelPlatform.IOS))
        // The same repository and commit as Android's, its ios/ folder.
        assertEquals(ModelList.BASE_URL.removeSuffix("android/") + "ios/", ModelList.IOS_BASE_URL)
        assertTrue(Regex("https://[a-z0-9.-]+/[^?#\\s]+/ios/").matches(ModelList.IOS_BASE_URL))
        val addresses = ModelList.addresses(ModelPlatform.IOS)
        assertEquals(all.map { ModelList.IOS_BASE_URL + it.name }.toSet(), addresses, "each file once, in one piece, under ios/")
        assertTrue(addresses.none { it in ModelList.addresses(ModelPlatform.ANDROID) })
        assertTrue(ModelList.addresses(ModelPlatform.ANDROID).all { it.startsWith(ModelList.BASE_URL) })
        for (f in all) {
            assertEquals(listOf(f.size), f.pieces, "${f.name}: under GitHub's 100 MB, one piece")
            assertTrue(Regex("[A-Za-z0-9_.]+").matches(f.name), f.name)
            assertTrue(Regex("[0-9a-f]{64}").matches(f.sha256), f.name)
        }
        // The sizes the owner is told on iPhone.
        assertEquals("113 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.PHOTO_SEARCH, ModelPlatform.IOS)))
        assertEquals("66 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.FACES, ModelPlatform.IOS)))
        assertEquals("74 MB", ModelList.megabytes(ModelList.bytes(SmartFeature.SPEECH, ModelPlatform.IOS)))
        // Packages: photo search two, faces two, speech two, each with its three files; the rest used as they are.
        fun names(f: SmartFeature) = IosModelPackages.of(ModelList.files(f, ModelPlatform.IOS)).map { it.name }
        assertEquals(listOf("ClipImage", "ClipText"), names(SmartFeature.PHOTO_SEARCH))
        assertEquals(listOf("FaceDetect", "FaceRecognize"), names(SmartFeature.FACES))
        assertEquals(listOf("WhisperEncoder", "WhisperDecoder"), names(SmartFeature.SPEECH))
        assertEquals(listOf("clip_bpe.txt"), IosModelPackages.plain(ModelList.files(SmartFeature.PHOTO_SEARCH, ModelPlatform.IOS)).map { it.name })
        assertEquals(listOf("whisper_vocab.bin"), IosModelPackages.plain(ModelList.files(SmartFeature.SPEECH, ModelPlatform.IOS)).map { it.name })
        assertTrue(IosModelPackages.plain(ModelList.files(SmartFeature.FACES, ModelPlatform.IOS)).isEmpty())
        assertEquals("ClipImage-ca0b4b38f6df4654.mlmodelc", IosModelPackages.named("ClipImage")!!.compiled)
        assertNull(IosModelPackages.named("Corners"), "the Doc scan's model stays in the app")
    }

    @Test
    fun theHostedIphoneFilesAreTheListedOnes() {
        val dir = hosted ?: return println("IosModelDownloaderTest: no hosted iPhone copies on this computer, skipped")
        val all = ModelList.all(ModelPlatform.IOS)
        for (file in all) {
            val f = File(dir, file.name)
            assertTrue(f.isFile, "${file.name} kept for hosting")
            assertEquals(file.size, f.length(), file.name)
            assertEquals(file.sha256, sha(f), file.name)
        }
        assertEquals(all.map { it.name }.toSet(), dir.list()!!.filter { !it.startsWith(".") }.toSet(), "nothing else to host")
        // Each Manifest.json names the two paths the phone puts the package back together with.
        for (p in IosModelPackages.of(all)) {
            val manifest = File(dir, p.manifest.name).readText()
            assertTrue("\"path\": \"com.apple.CoreML/model.mlmodel\"" in manifest, p.name)
            assertTrue("\"path\": \"com.apple.CoreML/weights\"" in manifest, p.name)
        }
        assertEquals("Data/com.apple.CoreML/model.mlmodel", IosModelPackages.MODEL)
        assertEquals("Data/com.apple.CoreML/weights/weight.bin", IosModelPackages.WEIGHTS)
    }

    // ---- The downloader, on made-up bytes ----

    /** The folder on disk. */
    private class FileDisk(val root: File) : ModelDisk {
        private fun f(name: String): File {
            require(name.isNotEmpty() && name.split('/').none { it == ".." || it.isEmpty() })
            return File(root, name)
        }

        override fun ready(): Boolean = root.isDirectory || root.mkdirs()
        override fun exists(name: String) = f(name).exists()
        override fun size(name: String): Long = f(name).let { if (it.isFile) it.length() else -1L }
        override fun append(name: String): ModelSink {
            val out = FileOutputStream(f(name), true)
            return object : ModelSink {
                override fun write(bytes: ByteArray, count: Int) = out.write(bytes, 0, count)
                override fun sync() = out.fd.sync()
                override fun close() = out.close()
            }
        }
        override fun cut(name: String, length: Long) = RandomAccessFile(f(name), "rw").use { it.setLength(length) }
        override fun read(name: String, each: (ByteArray, Int) -> Unit) {
            f(name).inputStream().use { i ->
                val b = ByteArray(4096)
                while (true) {
                    val n = i.read(b)
                    if (n < 0) break
                    each(b, n)
                }
            }
        }
        override fun rename(from: String, to: String): Boolean {
            f(to).delete()
            return f(from).renameTo(f(to))
        }
        override fun delete(name: String) {
            f(name).deleteRecursively()
        }
        override fun makeFolders(name: String) {
            f(name).mkdirs()
        }
        override fun link(from: String, to: String): Boolean = runCatching {
            Files.createLink(f(to).toPath(), f(from).toPath())
            true
        }.getOrDefault(false)
        override fun names(): List<String> = root.list()?.sorted() ?: emptyList()
    }

    /** Serves [files] by name, a body in pieces of [chunk]; [cutAfter] ends a body early, [corrupt] flips a byte, [code] answers instead. */
    private class FakeHost(val files: Map<String, ByteArray>) : IosModelFetch {
        val asked = ArrayList<Pair<String, Long>>()
        var cutAfter: Long = Long.MAX_VALUE
        var corrupt = false
        var code: Int? = null
        var ignoreRange = false
        var failures = 0
        var chunk = 64 * 1024
        var onBytes: (Long) -> Unit = {}

        override fun open(address: String, from: Long): ModelCall {
            asked += address to from
            assertTrue(address in ModelList.addresses(ModelPlatform.IOS), address)
            return object : ModelCall {
                @Volatile var stopped = false

                override fun run(receiver: ModelReceiver): Boolean {
                    if (failures > 0) {
                        failures--
                        return false
                    }
                    code?.let { return receiver.head(ModelHead(it, null, -1)) && false }
                    val all = files.getValue(address.removePrefix(ModelList.IOS_BASE_URL)).let {
                        if (corrupt) it.copyOf().also { c -> c[c.size - 1] = (c[c.size - 1] + 1).toByte() } else it
                    }
                    val start = if (ignoreRange) 0L else from
                    val body = all.copyOfRange(start.toInt(), all.size)
                    val head = if (start > 0) ModelHead(206, start, body.size.toLong()) else ModelHead(200, null, body.size.toLong())
                    if (!receiver.head(head)) return false
                    val sent = minOf(cutAfter, body.size.toLong()).toInt()
                    var at = 0
                    val buf = ByteArray(chunk)
                    while (at < sent) {
                        if (stopped) return false
                        val n = minOf(chunk, sent - at)
                        body.copyInto(buf, 0, at, at + n)
                        if (!receiver.bytes(buf, n)) return false
                        at += n
                        onBytes(at.toLong())
                    }
                    return !stopped && sent == body.size
                }

                override fun stop() {
                    stopped = true
                }
            }
        }
    }

    /** Core ML's compiler: checks the package's three files are in their places, and writes a folder. */
    private class FakeCompiler(val disk: FileDisk) : ModelCompiler {
        val compiled = ArrayList<String>()
        var works = true

        override fun compile(packageName: String, into: String): Boolean {
            compiled += packageName
            if (!works) return false
            val pkg = File(disk.root, packageName)
            for (inside in listOf(IosModelPackages.MANIFEST, IosModelPackages.MODEL, IosModelPackages.WEIGHTS)) {
                assertTrue(File(pkg, inside).isFile, "$packageName/$inside")
            }
            File(disk.root, into).mkdirs()
            File(disk.root, "$into/coremldata.bin").writeBytes(File(pkg, IosModelPackages.WEIGHTS).readBytes())
            return true
        }
    }

    // Photo search's seven files under their real names, with small made-up bytes and their hashes.
    private val feature = SmartFeature.PHOTO_SEARCH
    private val bytes: Map<String, ByteArray> = ModelList.files(feature, ModelPlatform.IOS).withIndex().associate { (i, f) ->
        f.name to ByteArray(200_000 + i * 37_000) { k -> (k * 13 + i).toByte() }
    }
    private val mine: List<ModelFile> = ModelList.files(feature, ModelPlatform.IOS).map { ModelFile(it.name, bytes.getValue(it.name).size.toLong(), sha(bytes.getValue(it.name))) }
    private val list: (SmartFeature) -> List<ModelFile> = { if (it == feature) mine else emptyList() }

    private class Rig(val disk: FileDisk, val host: FakeHost, val compiler: FakeCompiler, val dl: IosModelDownloader, val slept: List<Long>, val changes: List<SmartFeature>)

    private fun rig(host: FakeHost = FakeHost(bytes), worker: (() -> Unit) -> Unit = { it() }, files: (SmartFeature) -> List<ModelFile> = list, folder: File? = null): Rig {
        val disk = FileDisk(folder ?: Files.createTempDirectory("ios-models").toFile().also { it.deleteOnExit() })
        val compiler = FakeCompiler(disk)
        val slept = ArrayList<Long>()
        val changes = ArrayList<SmartFeature>()
        val dl = IosModelDownloader(disk, host, compiler, worker, { it() }, onChange = { changes += it }, sleep = { slept += it }, list = files)
        return Rig(disk, host, compiler, dl, slept, changes)
    }

    @Test
    fun nothingIsFetchedUntilStartedAndAWholeFeatureIsCompiledAndReady() {
        val r = rig()
        assertEquals(ModelDownload.State.MISSING, r.dl.state(feature).state)
        assertEquals(mine.sumOf { it.size }, r.dl.state(feature).totalBytes)
        assertTrue(r.host.asked.isEmpty(), "made, nothing fetched")
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature))
        assertEquals(ModelDownload.READY.state, r.dl.state(feature).state)
        assertTrue(r.changes.isNotEmpty() && r.changes.all { it == feature })
        assertEquals(listOf("ClipImage.mlpackage", "ClipText.mlpackage"), r.compiler.compiled)
        // Only the compiled models and the merges are left: the package folders and the three files of each are gone.
        val packages = IosModelPackages.of(mine)
        val left = r.disk.names().toSet()
        assertEquals(packages.map { it.compiled }.toSet() + IosModelDownloader.nameOf(mine.last()), left)
        assertContentEquals(bytes.getValue("clip_bpe.txt"), r.dl.plain(mine.last()))
        // Ready: starting again asks nothing.
        r.host.asked.clear()
        r.dl.start(feature)
        assertTrue(r.host.asked.isEmpty())
        // A feature with no files on iPhone needs nothing.
        assertEquals(ModelDownload.State.READY, r.dl.state(SmartFeature.TEXT_READING).state)
    }

    @Test
    fun aDownloadThatDoesNotMatchIsDeletedNeverKeptAndNotFetchedAgainByItself() {
        val host = FakeHost(bytes).apply { corrupt = true }
        val r = rig(host)
        r.dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, r.dl.state(feature).state)
        assertEquals(1, host.asked.size, "a wrong file ends the try at once")
        assertTrue(r.slept.isEmpty())
        assertTrue(r.disk.names().isEmpty(), "nothing kept")
        assertTrue(r.compiler.compiled.isEmpty(), "never compiled")
        // Try again starts from the first byte.
        r.dl.start(feature)
        assertEquals(2, host.asked.size)
        assertTrue(host.asked.all { it.second == 0L })
    }

    @Test
    fun aCutDownloadResumesFromItsPartWithARange() {
        val host = FakeHost(bytes).apply { cutAfter = 100_000 }
        val r = rig(host)
        r.dl.start(feature)
        val first = host.asked.filter { it.first.endsWith(mine[0].name) }
        assertEquals(0L, first[0].second)
        assertEquals(100_000L, first[1].second, "resumed from the part")
        assertEquals(ModelDownload.State.FAILED, r.dl.state(feature).state, "every answer is cut, so it runs out of retries")
        assertEquals(IosModelDownloader.BACKOFF_MS.sum(), r.slept.sum(), "2, 6 and 15 seconds between the tries")
        val partly = r.dl.state(feature).doneBytes
        assertTrue(partly > 0, "a part counts as done")
        host.cutAfter = Long.MAX_VALUE
        host.asked.clear()
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature))
        assertTrue(host.asked.first().second > 0L, "the cut file went on from its part")
    }

    @Test
    fun aHostThatIgnoresTheRangeIsTakenFromTheStart() {
        val host = FakeHost(bytes).apply { ignoreRange = true }
        val folder = Files.createTempDirectory("ios-models").toFile().also { it.deleteOnExit() }
        val m = mine[2]
        File(folder, IosModelDownloader.nameOf(m) + IosModelDownloader.PART).writeBytes(bytes.getValue(m.name).copyOf(5000))
        val r = rig(host, folder = folder)
        assertEquals(5000L, r.dl.state(feature).doneBytes)
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature))
    }

    @Test
    fun brokenConnectionsAreRetriedThreeTimesAndOtherAnswersFail() {
        val host = FakeHost(bytes).apply { failures = 3 }
        val r = rig(host)
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature), "three failures, then the fourth try works")
        r.dl.removeAll()
        host.failures = 4
        r.dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, r.dl.state(feature).state, "a fourth failure is the end")
        host.failures = 0
        host.code = 404
        host.asked.clear()
        r.dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, r.dl.state(feature).state)
        assertEquals(1, host.asked.size, "no retries for a 404")
    }

    @Test
    fun cancelKeepsThePartAndRemoveDeletesEverything() {
        val host = FakeHost(bytes).apply { chunk = 10_000 }
        lateinit var r: Rig
        host.onBytes = { at -> if (at >= 50_000) r.dl.cancel(feature) }
        r = rig(host)
        r.dl.start(feature)
        val after = r.dl.state(feature)
        assertEquals(ModelDownload.State.MISSING, after.state, "stopped, and says how far it got")
        assertEquals(50_000L, after.doneBytes)
        assertTrue(IosModelDownloader.nameOf(mine[0]) + IosModelDownloader.PART in r.disk.names())
        // Cancel while queued: nothing is fetched.
        val queued = ArrayList<() -> Unit>()
        val q = rig(FakeHost(bytes), worker = { queued += it })
        q.dl.start(feature)
        assertEquals(ModelDownload.State.QUEUED, q.dl.state(feature).state)
        q.dl.cancel(feature)
        queued.forEach { it() }
        assertTrue(q.host.asked.isEmpty())
        assertEquals(ModelDownload.State.MISSING, q.dl.state(feature).state)
        // Remove deletes everything, compiled models too.
        host.onBytes = {}
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature))
        r.dl.removeAll()
        assertTrue(r.disk.names().isEmpty())
        assertEquals(ModelDownload.State.MISSING, r.dl.state(feature).state)
        assertEquals(0L, r.dl.state(feature).doneBytes)
    }

    @Test
    fun aCompileThatFailsKeepsTheFilesForTryAgain() {
        val r = rig()
        r.compiler.works = false
        r.dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, r.dl.state(feature).state)
        assertFalse(r.dl.ready(feature))
        assertTrue(r.disk.names().none { it.endsWith(".mlpackage") || it.endsWith(".mlmodelc") }, "no half-made package or model")
        assertEquals(mine.sumOf { it.size }, r.dl.state(feature).doneBytes, "the downloads are kept")
        // Try again compiles them without fetching anything.
        r.compiler.works = true
        r.host.asked.clear()
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature))
        assertTrue(r.host.asked.isEmpty())
    }

    @Test
    fun aFileLeftFromAnEarlierRunIsHashedAgainBeforeItIsCompiled() {
        val folder = Files.createTempDirectory("ios-models").toFile().also { it.deleteOnExit() }
        // Every file is here, as if downloaded before a restart, but one was changed on disk since.
        for (m in mine) File(folder, IosModelDownloader.nameOf(m)).writeBytes(bytes.getValue(m.name))
        val bad = mine[1]
        File(folder, IosModelDownloader.nameOf(bad)).writeBytes(bytes.getValue(bad.name).copyOf().also { it[0] = (it[0] + 1).toByte() })
        val r = rig(folder = folder)
        r.dl.start(feature)
        assertEquals(ModelDownload.State.FAILED, r.dl.state(feature).state)
        assertTrue(r.compiler.compiled.isEmpty(), "the changed file is never compiled")
        assertFalse(File(folder, IosModelDownloader.nameOf(bad)).exists(), "and it is deleted")
        // Try again fetches only that one.
        r.dl.start(feature)
        assertTrue(r.dl.ready(feature))
        assertEquals(listOf(ModelList.IOS_BASE_URL + bad.name), r.host.asked.map { it.first })
    }

    @Test
    fun theMergesAreCheckedOnEveryReadAndAGoneModelNeedsItsDownloadAgain() {
        val r = rig()
        r.dl.start(feature)
        val merges = mine.last()
        val at = File(r.disk.root, IosModelDownloader.nameOf(merges))
        at.writeBytes(bytes.getValue(merges.name).copyOf().also { it[10] = (it[10] + 1).toByte() })
        assertNull(r.dl.plain(merges), "a changed file is not used")
        assertFalse(at.exists(), "and is deleted")
        assertFalse(r.dl.ready(feature))
        assertEquals(ModelDownload.State.MISSING, r.dl.state(feature).state)
        r.dl.start(feature)
        assertNotNull(r.dl.plain(merges))
        // A compiled model deleted behind its back makes the feature need its download again.
        r.disk.delete(IosModelPackages.of(mine)[0].compiled)
        assertFalse(r.dl.ready(feature))
        assertEquals(ModelDownload.State.MISSING, r.dl.state(feature).state)
    }

    @Test
    fun sweepKeepsOnlyTheListedFilesAndModels() {
        val r = rig()
        r.dl.start(feature)
        for (stray in listOf("old-model.mlmodelc", "ClipImage.mlpackage", "something.part")) File(r.disk.root, stray).mkdirs()
        r.dl.sweep()
        assertEquals(IosModelPackages.of(mine).map { it.compiled }.toSet() + IosModelDownloader.nameOf(mine.last()), r.disk.names().toSet())
        assertTrue(r.dl.ready(feature))
    }

    @Test
    fun contentRangeAndNamesAreRead() {
        assertEquals(100L, IosModelDownloader.rangeStart("bytes 100-199/200"))
        assertNull(IosModelDownloader.rangeStart("items 1-2/3"))
        assertNull(IosModelDownloader.rangeStart(null))
        assertEquals("ClipImage.weight-f6df4654d8b4f6c4.bin", IosModelDownloader.nameOf(ModelList.IOS_CLIP_IMAGE_WEIGHTS))
        assertEquals("ab01ff", IosModelDownloader.hex(byteArrayOf(0xab.toByte(), 1, 0xff.toByte())))
    }
}
