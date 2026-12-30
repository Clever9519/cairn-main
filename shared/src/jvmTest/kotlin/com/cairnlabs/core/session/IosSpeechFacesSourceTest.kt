package com.cairnlabs.core.session

import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Speech to text and faces on iPhone (2026-12-25), read as text (Core ML and AudioToolbox cannot run on a PC):
 * - the sound is decoded from the decrypting reader through AudioFile's callbacks and the pixels from memory, never a
 *   file (iPhone rule 6), and every buffer of ours is zeroed;
 * - the models come only from the downloads (Owner 2026-12-25), the files the README names, under Android's model ids;
 * - the models, transcripts, faces, names and face pictures go at the lock.
 */
class IosSpeechFacesSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val iosMain = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")
    private val models = root.resolve("iosApp/Cairn/Models")

    /** The hosted iPhone files, where this computer keeps them (else the tests that read them are skipped). */
    private val hosted: File? = (System.getenv("CAIRN_IOS_MODELS_DIR")?.let(::File) ?: File("/home/claude/models-release/ios")).takeIf { it.isDirectory }

    /** Kotlin without comments (`/* */` and `//`). */
    private fun code(path: String): String {
        val noBlock = iosMain.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    /** From [start] to the brace that closes the first `{` after it. */
    private fun block(text: String, start: String): String {
        val at = text.indexOf(start)
        assertTrue(at >= 0, "missing: $start")
        val open = text.indexOf('{', at)
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(at, i + 1)
            }
        }
        error("unbalanced after $start")
    }

    private val host get() = code("IosAppHost.kt")
    private val smart get() = host.substringAfter("private var onScreen").substringBefore("private val noShare")
    private val pcm get() = code("smart/speech/IosAudioPcm.kt")
    private val whisper get() = code("smart/speech/IosWhisperModels.kt")
    private val faces get() = code("smart/face/IosFaceModels.kt")
    private val coreMl get() = code("smart/IosCoreMl.kt")

    private val noFiles = listOf(
        "NSTemporaryDirectory", "writeToFile", "writeToURL", "createFileAtPath", "fopen", "openWrite", "writeDurably",
        "NSFileManager", "AudioFileOpenURL", "ExtAudioFileOpenURL", "AudioFileCreateWithURL", "ExtAudioFileCreateWithURL",
        "AVAudioFile", "AVAssetReader", "NSURL.fileURLWithPath", "compileModelAtURL", "NSURL.URLWithString", "NSUserDefaults",
        "NSLog", "println",
    )

    @Test
    fun nothingOnTheWayWritesAFile() {
        val faceCrop = block(smart, "override fun faceCrop(") + block(smart, "private fun cropFace(") +
            block(smart, "private fun drawFace(") + block(smart, "private fun previewPixels(")
        for ((name, text) in listOf("IosAudioPcm" to pcm, "IosWhisperModels" to whisper, "IosFaceModels" to faces, "IosCoreMl" to coreMl, "faceCrop" to faceCrop)) {
            for (banned in noFiles) assertFalse(banned in text, "$name: $banned")
        }
        val all = iosMain.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (banned in listOf("onnxruntime", "OrtSession", "SFSpeechRecognizer", "SpeechAnalyzer", "VNDetectFaceRectanglesRequest")) {
            assertFalse(banned in all, "$banned: speech and faces use Android's models, not Apple's own (another model id, §27.3)")
        }
    }

    @Test
    fun theSoundIsDecodedFromTheDecryptingReaderInMemory() {
        val open = block(pcm, "fun open(file: SmartFile)")
        // The file this phone holds (its own, or its smaller Drive copy), at the reader's own length and the file's type.
        assertTrue("DecryptingReader(file.open())" in open && "file.mimeType" in open)
        assertFalse("item." in open || "plaintextSize" in open, "never the original's size or type")
        assertTrue("if (e is com.cairnlabs.core.engine.VaultLockedException) throw e" in open)
        assertTrue(Regex("first\\.fill\\(0\\)").containsMatchIn(open), "the header read for the hint is zeroed")
        val made = block(pcm, "private fun made(")
        assertTrue("AudioFileOpenWithCallbacks(" in made, "AudioFile reads through callbacks, never a path")
        assertTrue("ExtAudioFileWrapAudioFileID(" in made)
        assertTrue("kAudioFormatFlagIsFloat" in made)
        // What was opened is let go of when the source is not made.
        val cleanUp = made.substringAfter("} finally {")
        assertTrue("ExtAudioFileDispose" in cleanUp && "AudioFileClose" in cleanUp && "ref.dispose()" in cleanUp)
        // The callback copies through one scratch array, zeroed after each copy and when it fails.
        val read = block(pcm, "fun readInto(")
        assertTrue("reader.readAt(" in read)
        assertTrue("scratch.fill(0, 0, n)" in read)
        assertTrue(Regex("catch \\(e: Throwable\\) \\{\\s*failed = true\\s*if \\(e is VaultLockedException\\) locked = e\\s*scratch\\.fill\\(0\\)").containsMatchIn(read), "a C callback never throws, and keeps a lock")
        // Each decoded chunk is zeroed once it went to the resampler; closing zeroes and lets go of everything.
        val step = block(pcm, "private fun step()")
        assertTrue("raw.fill(0f, 0, frames * channels)" in step && "mono.fill(0f, 0, frames)" in step)
        assertTrue("check(status == 0 && !source.failed)" in step, "a failed read ends the decode")
        // A lock during decoding is rethrown as the lock, before the check, so the look is not saved as finished.
        val rethrow = step.indexOf("source.locked?.let { throw it }")
        assertTrue(rethrow >= 0 && rethrow < step.indexOf("check(status == 0"), "the lock is rethrown before the check")
        val close = block(pcm, "override fun close()")
        for (needed in listOf("ExtAudioFileDispose(ext)", "AudioFileClose(fileId)", "ref.dispose()", "source.close()", "resampler.wipe()", "raw.fill(0f)", "mono.fill(0f)")) {
            assertTrue(needed in close, needed)
        }
        val sourceClose = block(block(pcm, "internal class Source("), "fun close()")
        assertTrue("scratch.fill(0)" in sourceClose && "reader.close()" in sourceClose)
    }

    @Test
    fun theModelsComeOnlyFromTheDownloadsUnderAndroidsIds() {
        assertTrue("fun url(name: String): NSURL? = IosModelFolder.compiled(name)" in coreMl)
        assertFalse("NSBundle" in coreMl, "the bundle carries only the Doc scan's corner model")
        assertTrue("computeUnits = MLComputeUnitsAll" in coreMl)
        for (text in listOf(whisper, faces)) {
            assertFalse("modelId" in text, "the shared models' ids, never one of iPhone's own")
            assertTrue("IosCoreMl.load(" in text)
            assertFalse("NSBundle" in text || "fun present()" in text)
        }
        // The host names the shared models and their ids, and no Core ML type.
        assertTrue("SPEECH_MODEL_ID" in host && "FACE_MODEL_ID" in host)
        for (banned in listOf("CoreML", "MLModel")) assertFalse(banned in host, banned)
        // Offered always, as on Android; each reads only once its downloads are here (NeedsModels).
        assertTrue("override val speechAvailable: Boolean get() = true" in host)
        assertTrue("override val facesAvailable: Boolean get() = true" in host)
        val order = block(smart, "private val smartModels")
        assertTrue("com.cairnlabs.core.smart.NeedsModels(model) { modelDownloader.ready(feature) }" in order)
        for (f in listOf("PHOTO_SEARCH", "FACES", "SPEECH")) assertTrue("com.cairnlabs.core.smart.SmartFeature.$f," in order, f)
        assertTrue("IosWhisperModels.vocab(modelDownloader.plain(com.cairnlabs.core.smart.ModelList.IOS_WHISPER_VOCAB))" in order)
        // Open only when both compiled models are here.
        val speechOpen = block(whisper, "fun open()")
        assertTrue("IosCoreMl.url(ENCODER) ?: return null" in speechOpen && "IosCoreMl.url(DECODER) ?: return null" in speechOpen)
        val facesOpen = block(faces, "fun open()")
        assertTrue("IosCoreMl.url(DETECTOR) ?: return null" in facesOpen && "IosCoreMl.url(RECOGNIZER) ?: return null" in facesOpen)
    }

    @Test
    fun theOrderIsAndroids() {
        val order = block(smart, "private val smartModels")
        val at = listOf("ColourModel(", "PhotoSearchModel(", "FaceModel(", "SpeechModel(").map { order.indexOf(it) }
        assertTrue(at.all { it >= 0 } && at == at.sorted(), "colours, photo search, faces, speech: $at")
        assertTrue("IosAudioPcm.open(file)" in order && "IosSmartPixels.pixels(file, side)" in order)
    }

    @Test
    fun theLockLetsGoOfTranscriptsFacesAndTheirPictures() {
        val listener = block(smart, "lock.manager.addLockListener")
        for (needed in listOf("transcriptWords.wipe()", "forgetFaces()", "facesReading = false", "speechProgressState = null", "facesProgressState = null")) {
            assertTrue(needed in listener, needed)
        }
        val forget = block(smart, "private fun forgetFaces()")
        assertTrue("faceIndex.wipe()" in forget && "peopleWords.wipe()" in forget)
        assertTrue("faceCrops.forEach(com.cairnlabs.core.media.IosImages::erase)" in forget && "faceCrops.clear()" in forget)
        // Search's words are published only while the vault is open.
        val publish = block(smart, "private fun publishOtherWords(")
        assertTrue("listOf(colourWords, transcriptWords, peopleWords)" in publish)
        assertTrue(Regex("if \\(vault\\.isLocked\\) \\{\\s*colourWords\\.wipe\\(\\)\\s*transcriptWords\\.wipe\\(\\)\\s*peopleWords\\.wipe\\(\\)").containsMatchIn(publish))
        // A face picture that comes after a lock or after the page let go of it is erased, never shown.
        val crop = block(smart, "override fun faceCrop(")
        assertTrue("if (gone || vault.isLocked || bitmap == null)" in crop)
        assertTrue("if (faceCrops.remove(b)) com.cairnlabs.core.media.IosImages.erase(b)" in crop)
        val cut = block(smart, "private fun cropFace(")
        assertTrue(Regex("finally \\{\\s*px\\.fill\\(0\\)").containsMatchIn(cut))
        assertTrue(Regex("finally \\{\\s*img\\.wipe\\(\\)").containsMatchIn(block(smart, "private fun drawFace(")))
        // Turning faces off forgets the vectors and names at once (Android's review fix).
        val off = block(smart, "override fun setFaces(")
        assertTrue("faceIndex.wipe()" in off && "peopleWords.wipe()" in off)
        // Grouping waits for the end of reading, as on Android.
        assertTrue("faceIndex.people(people, fresh = !facesReading)" in smart)
    }

    @Test
    fun theModelsAreLetGoOfAndTheirBuffersZeroed() {
        val whisperClose = block(whisper, "override fun close()")
        assertTrue("encoder = null" in whisperClose && "decoder = null" in whisperClose)
        val begin = block(whisper, "override fun begin(")
        assertTrue("StatelessWhisperWindow(" in begin, "the shared stateless path")
        assertTrue(Regex("onClose = \\{\\s*hidden\\.fill\\(0f\\)").containsMatchIn(begin), "the encoder's output is zeroed with the window")
        val step = block(whisper, "private fun step(")
        assertTrue(Regex("finally \\{\\s*scores\\.fill\\(0f\\)").containsMatchIn(step))
        val faceClose = block(faces, "override fun close()")
        assertTrue("detector = null" in faceClose && "recognizer = null" in faceClose)
        // Each run in its own autorelease pool; outputs zeroed once read.
        for (text in listOf(block(whisper, "override fun begin("), step, block(faces, "override fun detect("), block(faces, "override fun embed("))) {
            assertTrue("autoreleasepool" in text)
        }
        val read = block(coreMl, "fun read(")
        assertEquals(2, Regex("memset\\(base, 0").findAll(read).count())
        assertTrue("array.pixelBuffer == null" in read, "a pixel-buffer array is read only through NSNumber")
        // The vocabulary is the downloader's checked bytes, in memory only.
        assertTrue("fun vocab(bytes: ByteArray?): WhisperVocab? = bytes?.let { runCatching { WhisperVocab.parse(it) }.getOrNull() }" in whisper)
    }

    @Test
    fun theNamesInTheCodeAreTheModelsOwn() {
        val dir = hosted ?: return println("IosSpeechFacesSourceTest: no hosted iPhone models on this computer, skipped")
        fun spec(name: String) = dir.resolve("$name.model.mlmodel").readBytes().toString(Charsets.ISO_8859_1)
        val encoder = spec("WhisperEncoder")
        val decoder = spec("WhisperDecoder")
        for (n in listOf("mel", "hidden")) assertTrue(n in encoder, n)
        for (n in listOf("tokens", "hidden", "last", "logits")) assertTrue(n in decoder, n)
        for (n in listOf("\"mel\"", "\"hidden\"", "\"tokens\"", "\"last\"", "\"logits\"")) assertTrue(n in whisper, n)
        val detect = spec("FaceDetect")
        for (kind in listOf("cls", "obj", "bbox", "kps")) for (s in listOf(8, 16, 32)) assertTrue("${kind}_$s" in detect, "${kind}_$s")
        assertTrue("input" in detect && "\"input\"" in faces)
        val recognize = spec("FaceRecognize")
        assertTrue("data" in recognize && "embedding" in recognize && "\"data\"" in faces && "\"embedding\"" in faces)
    }

    @Test
    fun theDownloadedFilesAreTheOnesTheReadmeNamesAndTheBundleHasNone() {
        val readme = models.resolve("README.txt").readText()
        for (f in com.cairnlabs.core.smart.ModelList.all(com.cairnlabs.core.smart.ModelPlatform.IOS)) {
            assertTrue(f.sha256 in readme, "${f.name}'s SHA-256 is the one README.txt names")
        }
        // Nothing of the Smart features is in the app: only the Doc scan's corner model and the notes.
        assertEquals(setOf("Corners.mlmodel", "README.txt"), models.list()!!.filter { !it.startsWith(".") }.toSet())
        // The token bytes and the merges are Android's, uncompressed.
        fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
        fun unzipped(name: String) = GZIPInputStream(root.resolve("testvectors/smart-models/$name").inputStream()).use { it.readBytes() }
        assertEquals(com.cairnlabs.core.smart.ModelList.IOS_WHISPER_VOCAB.sha256, sha(unzipped("whisper_vocab.bin.gz")))
        assertEquals(com.cairnlabs.core.smart.ModelList.IOS_CLIP_BPE.sha256, sha(unzipped("clip_bpe.txt.gz")))
        assertEquals(com.cairnlabs.core.smart.ModelList.IOS_WHISPER_VOCAB.size, unzipped("whisper_vocab.bin.gz").size.toLong())
    }
}
