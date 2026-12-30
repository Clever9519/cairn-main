package com.cairnlabs.core.smart

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** AuraFace is over GitHub's 100 MB file limit, so the host keeps it in two pieces; the app joins and checks one file. */
class ModelPiecesTest {
    @Test
    fun aPiecedFileHasOneAddressPerPieceAndTheyAddUp() {
        val face = ModelList.FACE_RECOGNIZE
        assertEquals(face.size, face.pieces.sum())
        assertEquals(listOf(0L, 94_371_840L), face.pieceStarts)
        assertEquals(ModelList.BASE_URL + "face_recognize_auraface.onnx.part00", ModelList.addressOf(face, 0))
        assertEquals(ModelList.BASE_URL + "face_recognize_auraface.onnx.part01", ModelList.addressOf(face, 1))
        assertEquals(ModelList.addressOf(ModelList.CLIP_TEXT), ModelList.addressOf(ModelList.CLIP_TEXT, 0))
        val all = ModelList.addresses()
        assertTrue(ModelList.addressOf(face, 1) in all && ModelList.addressOf(face) !in all, "the joined name is never fetched")
        assertEquals(ModelList.all().sumOf { it.pieces.size }, all.size)
    }

    @Test
    fun piecesMustAddUpToTheFile() {
        assertTrue(runCatching { ModelFile("x.onnx", 10L, "0".repeat(64), pieces = listOf(4L, 5L)) }.isFailure)
        assertTrue(runCatching { ModelFile("x.onnx", 10L, "0".repeat(64), pieces = listOf(10L, 0L)) }.isFailure)
    }

    /** Serves pieces by address; the first answer is cut, and [wholeOnRange] answers a Range with the whole piece. */
    private class Host(val pieces: Map<String, ByteArray>) : ModelFetch {
        val asked = ArrayList<Pair<String, Long>>()
        var cutAfter = Long.MAX_VALUE
        var wholeOnRange = false

        override fun get(address: String, from: Long): ModelResponse {
            asked += address to from
            val all = pieces.getValue(address)
            val start = if (wholeOnRange) 0L else from
            val body = all.copyOfRange(start.toInt(), all.size)
            val sent = minOf(cutAfter, body.size.toLong()).toInt()
            cutAfter = Long.MAX_VALUE
            val stream = object : InputStream() {
                var at = 0
                override fun read(): Int = throw IOException("unused")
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
            else ModelResponse(200, null, body.size.toLong(), ByteArrayInputStream(ByteArray(0)).let { stream }) {}
        }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun setUp(): Triple<ModelFile, ByteArray, Map<String, ByteArray>> {
        val whole = Random(7).nextBytes(300_000)
        val file = ModelFile("face_recognize_auraface.onnx", whole.size.toLong(), sha(whole), pieces = listOf(200_000L, 100_000L))
        val pieces = mapOf(
            ModelList.addressOf(file, 0) to whole.copyOfRange(0, 200_000),
            ModelList.addressOf(file, 1) to whole.copyOfRange(200_000, 300_000),
        )
        return Triple(file, whole, pieces)
    }

    @Test
    fun piecesAreJoinedResumedInsideTheSecondPieceAndCheckedAsOneFile() {
        val (file, whole, pieces) = setUp()
        val d = Files.createTempDirectory("models").toFile().also { it.deleteOnExit() }
        val host = Host(pieces)
        // The first piece whole; the second cut after 30,000 bytes, so the retry asks from inside it.
        val dl = ModelDownloader(d, object : ModelFetch {
            var calls = 0
            override fun get(address: String, from: Long): ModelResponse {
                if (++calls == 2) host.cutAfter = 30_000
                return host.get(address, from)
            }
        }, { it() }, sleep = {}, list = { listOf(file) })
        dl.start(SmartFeature.FACES)
        assertTrue(dl.ready(SmartFeature.FACES))
        assertContentEquals(whole, ModelCopies.fileOf(d, file).readBytes())
        assertFalse(ModelCopies.partOf(d, file).exists())
        assertEquals(
            listOf(ModelList.addressOf(file, 0) to 0L, ModelList.addressOf(file, 1) to 0L, ModelList.addressOf(file, 1) to 30_000L),
            host.asked,
        )
    }

    @Test
    fun aWholePieceAnsweringARangeKeepsTheEarlierPieces() {
        val (file, whole, pieces) = setUp()
        val d = Files.createTempDirectory("models").toFile().also { it.deleteOnExit() }
        // A part that already holds the first piece and 50,000 bytes of the second.
        ModelCopies.partOf(d, file).also { it.parentFile.mkdirs() }.writeBytes(whole.copyOfRange(0, 250_000))
        val host = Host(pieces).apply { wholeOnRange = true }
        val dl = ModelDownloader(d, host, { it() }, sleep = {}, list = { listOf(file) })
        dl.start(SmartFeature.FACES)
        assertTrue(dl.ready(SmartFeature.FACES))
        assertContentEquals(whole, ModelCopies.fileOf(d, file).readBytes())
        assertEquals(listOf(ModelList.addressOf(file, 1) to 50_000L), host.asked)
    }

    @Test
    fun aWrongSecondPieceKeepsTheFirstAndIsNotFetchedAgainByItself() {
        val (file, _, pieces) = setUp()
        val d = Files.createTempDirectory("models").toFile().also { it.deleteOnExit() }
        val longer = pieces.toMutableMap().apply { put(ModelList.addressOf(file, 1), ByteArray(100_001)) }
        val host = Host(longer)
        val dl = ModelDownloader(d, host, { it() }, sleep = {}, list = { listOf(file) })
        dl.start(SmartFeature.FACES)
        assertEquals(ModelDownload.State.FAILED, dl.state(SmartFeature.FACES).state)
        assertEquals(2, host.asked.size, "one try of each piece")
        assertEquals(200_000L, ModelCopies.partOf(d, file).length(), "the whole first piece is kept")
    }
}
