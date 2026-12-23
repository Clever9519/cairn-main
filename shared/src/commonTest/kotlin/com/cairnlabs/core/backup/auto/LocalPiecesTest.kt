package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** P10.7e: a piece name from a sealed head, found in the live vault. */
class LocalPiecesTest {

    private val blob = "0123456789abcdef0123456789abcdef.blob"
    private val thumb = "fedcba9876543210fedcba9876543210.thumb"

    private fun fs(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        fs.createDirectories("vault/files")
        fs.createDirectories("vault/thumbs")
        fs.writeDurably("vault/files/$blob", byteArrayOf(1, 2, 3))
        fs.writeDurably("vault/thumbs/$thumb", byteArrayOf(9, 8))
        return fs
    }

    @Test
    fun aBlobNameMapsToTheLiveBlob() {
        val source = assertNotNull(LocalPieces(fs()).open(blob))
        source.use {
            assertEquals(3L, it.size)
            val into = ByteArray(3)
            it.readFully(0, into, 0, 3)
            assertContentEquals(byteArrayOf(1, 2, 3), into)
        }
    }

    @Test
    fun aThumbNameMapsToTheLiveThumb() {
        val source = assertNotNull(LocalPieces(fs()).open(thumb))
        source.use { assertEquals(2L, it.size) }
    }

    @Test
    fun aMissingPieceIsNull() {
        assertNull(LocalPieces(fs()).open("00000000000000000000000000000000.blob"))
    }

    @Test
    fun aNameThatIsNotAPieceIsNull() {
        val pieces = LocalPieces(fs())
        assertNull(pieces.open("head"))
        assertNull(pieces.open("../vault.hdr"))
        assertNull(pieces.open("vault/files/$blob"))
        assertNull(pieces.open("$blob.part"))
    }
}
