package com.cairnlabs.core.files

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P16.5: reading a plain-text file for the in-vault reader. */
class TextFileReaderTest {

    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(bytes: ByteArray) = vault.addItem(
        NewItemV2(ItemV2.MEDIA_FILE, "text/plain", createdAt = 1, addedAt = 1, originalName = "a.txt"),
        AppVaults.source(bytes),
        null,
    )

    private fun read(bytes: ByteArray) = TextFileReader.read(vault, add(bytes))

    @Test
    fun readsUtf8() {
        val result = read("Café 🙂\n".encodeToByteArray())
        assertEquals("Café 🙂\n", result.text)
        assertFalse(result.truncated)
    }

    @Test
    fun aBomIsDropped() {
        val result = read(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hi".encodeToByteArray())
        assertEquals("hi", result.text)
    }

    @Test
    fun aLargeFileIsCutAndSaysSo() {
        val result = read(ByteArray(TextFileReader.MAX_BYTES + 10) { 'a'.code.toByte() })
        assertTrue(result.truncated)
        assertTrue(result.text.length <= TextFileReader.MAX_BYTES)
        assertTrue(result.text.all { it == 'a' })
    }

    @Test
    fun aCutInsideAnEmojiLeavesNoReplacementCharacter() {
        // The emoji is 4 bytes; the cut falls after its first 2.
        val head = ByteArray(TextFileReader.MAX_BYTES - 2) { 'a'.code.toByte() }
        val result = read(head + "🙂".encodeToByteArray() + "tail".encodeToByteArray())
        assertTrue(result.truncated)
        assertFalse(result.text.contains('\uFFFD'))
        assertEquals(TextFileReader.MAX_BYTES - 2, result.text.length)
    }

    @Test
    fun invalidBytesBecomeReplacementCharacters() {
        val result = read(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte()))
        assertEquals("a\uFFFDb", result.text)
        assertFalse(result.truncated)
    }
}
