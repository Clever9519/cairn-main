package com.cairnlabs.core.smart

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The model files on the phone (2026-12-25): opened only once their hash matches, hashed once per process before the
 * first use, a wrong one deleted and never opened; nothing copied from the app.
 */
class ModelFilesTest {
    private val bytes = ByteArray(200_000) { (it * 31 + 7).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val model = ModelFile("m.onnx", bytes.size.toLong(), sha)

    private fun dir(): File = Files.createTempDirectory("models").toFile().also { it.deleteOnExit() }

    @Test
    fun aFileIsOpenedOnlyOnceItsHashMatchesAndAWrongOneIsDeleted() {
        val d = dir()
        assertNull(ModelCopies.path(d, model), "not downloaded")
        assertFalse(ModelCopies.present(d, model))
        val file = ModelCopies.fileOf(d, model)
        assertEquals("m-${sha.take(16)}.onnx", file.name, "the name the copies from the app had")
        file.writeBytes(bytes)
        assertTrue(ModelCopies.present(d, model))
        assertEquals(file.absolutePath, ModelCopies.path(d, model))
        // A file of the right size but other bytes, found on disk in a new process (a new folder here): deleted.
        val other = dir()
        val wrong = ModelCopies.fileOf(other, model)
        wrong.writeBytes(bytes.copyOf().also { it[5] = (it[5] + 1).toByte() })
        assertTrue(ModelCopies.present(other, model), "the size alone says nothing")
        assertNull(ModelCopies.path(other, model))
        assertFalse(wrong.exists(), "deleted, never opened")
        var opened = false
        assertFailsWith<IllegalStateException> { ModelCopies.open(other, model) { opened = true } }
        assertFalse(opened)
    }

    @Test
    fun aSessionThatFailsHasTheFileHashedAgain() {
        val d = dir()
        val file = ModelCopies.fileOf(d, model)
        file.writeBytes(bytes)
        assertEquals(bytes.size.toLong(), ModelCopies.open(d, model) { p -> File(p).length() })
        // Changed on disk after it was checked: the failed session has it hashed again, and it goes.
        file.writeBytes(ByteArray(bytes.size))
        assertFailsWith<IllegalStateException> { ModelCopies.open(d, model) { error("cannot open") } }
        assertFalse(file.exists())
    }

    @Test
    fun removeAllAndSweepLeaveOnlyWhatIsAsked() {
        val d = dir()
        ModelCopies.fileOf(d, model).writeBytes(bytes)
        ModelCopies.partOf(d, model).writeBytes(ByteArray(10))
        File(d, "clip_image-0000000000000000.onnx").writeBytes(ByteArray(3))
        ModelCopies.sweep(d, listOf(model))
        assertEquals(setOf(ModelCopies.nameOf(model), ModelCopies.nameOf(model) + ".part"), d.list()!!.toSet())
        assertEquals(bytes.size + 10L, ModelCopies.bytesIn(d))
        ModelCopies.removeAll(d)
        assertEquals(0, d.list()!!.size)
        assertNotNull(d)
    }
}
