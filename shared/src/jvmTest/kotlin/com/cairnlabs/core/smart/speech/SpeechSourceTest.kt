package com.cairnlabs.core.smart.speech

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Speech to text (2026-12-25), read as source: no file is written on the way (rule 6), ONNX Runtime's telemetry is off
 * and it runs on two threads, the models are let go of at the lock, the model files are the ones the README names, and
 * copying goes through the sensitive clipboard.
 */
class SpeechSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    private val common = "shared/src/commonMain/kotlin/com/cairnlabs/core"
    private val android = "shared/src/androidMain/kotlin/com/cairnlabs/core"

    @Test
    fun nothingOnTheWayWritesAFile() {
        val files = listOf(
            "$common/smart/speech/WhisperMel.kt", "$common/smart/speech/WhisperVocab.kt", "$common/smart/speech/WhisperDecoding.kt",
            "$common/smart/speech/TranscriptData.kt", "$common/smart/speech/SpeechModel.kt", "$common/smart/speech/SpeechReading.kt", "$common/smart/speech/Resampler.kt",
            "$common/smart/speech/TranscriptWords.kt", "$common/ui/TranscriptScreens.kt",
            "$android/smart/speech/AndroidWhisperModels.kt", "$android/smart/speech/AndroidAudioPcm.kt",
        )
        for (path in files) {
            val source = text(path)
            for (word in listOf("FileOutputStream", "createTempFile", "cacheDir", "filesDir", "openFileOutput", "MediaStore", "RandomAccessFile", "setDataSource(path", "FileDescriptor")) {
                assertFalse(word in source, "$word in $path")
            }
            assertFalse(Regex("\\bjava\\.io\\.File\\b|\\bFile\\(").containsMatchIn(source), "a file in $path")
        }
    }

    @Test
    fun theSoundIsDecodedFromTheDecryptingReaderInMemory() {
        val pcm = text("$android/smart/speech/AndroidAudioPcm.kt")
        assertTrue("DecryptingReader(file.open())" in pcm)
        val file = text("$common/smart/SmartFile.kt").substringAfter("fun UnlockedVaultV2.smartFile(")
        assertTrue("{ openItem(item.id) }" in file, "the vault's own decrypting reader")
        assertTrue("extractor.setDataSource(VaultSource(reader))" in pcm, "the extractor reads memory, never a path")
        val close = pcm.substringAfter("override fun close() {").substringBefore("\n    }\n")
        assertTrue("codec.release()" in close && "reader.close()" in close && "resampler.wipe()" in close && "raw.fill(0)" in close)
    }

    @Test
    fun telemetryIsOffTwoThreadsAndTheModelsGoAtTheLock() {
        val models = text("$android/smart/speech/AndroidWhisperModels.kt")
        assertTrue("env.setTelemetry(false)" in models)
        assertTrue("fun open(context: Context, threads: Int = 2)" in models)
        assertTrue("setIntraOpNumThreads(threads)" in models && "setInterOpNumThreads(1)" in models)
        val close = models.substringAfter("override fun close() {\n        runCatching { placeholders").substringBefore("\n    }\n")
        assertTrue("encoder?.close()" in close && "decoder?.close()" in close)
        val model = text("$common/smart/speech/SpeechModel.kt")
        assertTrue("rest()" in model.substringAfter("override fun close() {").substringBefore("\n    }\n"), "the lock lets go of all that a rest does")
        val rest = model.substringAfter("override fun rest() {").substringBefore("\n    }\n")
        assertTrue("models?.close()" in rest && "models = null" in rest)
        // The indexer closes every model at the lock, and the host stops the indexer inside the lock.
        assertTrue("models.forEach { m -> runCatching { m.close() } }" in text("$common/smart/SmartIndexer.kt"))
        val host = text("$android/AndroidAppHost.kt")
        assertTrue("smartIndex?.second?.stop()" in host.substringAfter("lock.manager.addLockListener {"))
        assertTrue("transcriptWords.wipe()" in host.substringAfter("lock.manager.addLockListener {").substringBefore("decodeSandbox.end()"))
    }

    @Test
    fun theModelFilesAreTheWrittenOnes() {
        // Downloaded since 2026-12-25: the list names the files the README describes (ModelListTest hashes the files).
        val readme = File(root, "androidApp/src/main/assets/smart/README.txt").readText()
        val files = com.cairnlabs.core.smart.ModelList.files(com.cairnlabs.core.smart.SmartFeature.SPEECH)
        assertEquals(listOf("whisper_encoder.onnx", "whisper_decoder.onnx", "whisper_vocab.bin.gz"), files.map { it.name })
        for (f in files) assertTrue(f.sha256 in readme, "${f.name}'s SHA-256 in the README")
        assertEquals(ENCODER_SHA256, com.cairnlabs.core.smart.ModelList.WHISPER_ENCODER.sha256)
        assertEquals(DECODER_SHA256, com.cairnlabs.core.smart.ModelList.WHISPER_DECODER.sha256)
        val vocab = File(root, "testvectors/smart-models/whisper_vocab.bin.gz")
        assertEquals(com.cairnlabs.core.smart.ModelList.WHISPER_VOCAB.sha256, MessageDigest.getInstance("SHA-256").digest(vocab.readBytes()).joinToString("") { "%02x".format(it) })
        for (d in listOf("docs/licenses", "androidApp/src/main/assets/licenses")) {
            val notice = File(root, "$d/Whisper-NOTICE.md").readText()
            assertTrue("MIT License" in notice && "OpenAI" in notice, d)
        }
    }

    @Test
    fun recordingTextCopiesThroughTheSensitiveClipboardAndChecksTheLock() {
        val app = text("$common/VaultApp.kt").substringAfter("private fun GalleryParts.AudioTab(").substringBefore("\n}\n")
        assertTrue("copy = host::copyText" in app && "host.transcript(vault, item, done)" in app)
        val host = text("$android/AndroidAppHost.kt").substringAfter("override fun transcript(").substringBefore("\n    }\n")
        assertTrue("if (vault.isLocked) null else" in host)
        val load = text("$common/smart/speech/TranscriptWords.kt").substringAfter("object TranscriptText")
        assertTrue(Regex("check\\(!vault.isLocked\\)[^\\n]*\\n[^\\n]*decodeToString").containsMatchIn(load), "checked before decoding")
        val back = text("$common/VaultApp.kt").substringAfter("private fun GalleryParts.HomeBackEffects(").substringBefore("\n}\n")
        assertTrue("host.setBackHandler { audio.closeOpen() }" in back, "Back closes the recording's page first")
    }

    companion object {
        const val ENCODER_SHA256 = "6e8001198c490bbae018c0044f630c2915efb826bad957006ce36152d0ab2a10"
        const val DECODER_SHA256 = "dd4761a3f7add26afda3512abff4706920404c2517e85a9f2ff090b0c0987909"
    }
}
