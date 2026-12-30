package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** P10.6c: the sealed bundle, `noBackupFilesDir/backupset/sealed` (plan decision 3). */
class BackupSetStoreTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val random = Random(610)

    private fun bundle(headBytes: Int = 600 * 1024, generation: Long = 3) = SealedBundle(
        setId = random.nextBytes(16),
        headGeneration = generation,
        head = random.nextBytes(headBytes),
        pieces = listOf(
            Piece("0123456789abcdef0123456789abcdef.blob", 5_000_123L),
            Piece("fedcba9876543210fedcba9876543210.thumb", 41_000L),
        ),
    )

    private fun assertSame(expected: SealedBundle, actual: SealedBundle?) {
        assertNotNull(actual)
        assertContentEquals(expected.setId, actual.setId)
        assertEquals(expected.headGeneration, actual.headGeneration)
        assertContentEquals(expected.head, actual.head)
        assertEquals(expected.pieces, actual.pieces)
    }

    /** The same layout with its hash recomputed: a bad field the hash cannot catch. */
    private fun resealed(body: ByteArray) = body + VaultCrypto.hash(body)

    private fun bodyOf(encoded: ByteArray) = encoded.copyOfRange(0, encoded.size - 32)

    @Test
    fun aBundleRoundTrips() {
        val b = bundle()
        assertSame(b, SealedBundle.decode(b.encode()))

        val store = BackupSetStore(MemoryFileSystem())
        store.write(b)
        assertSame(b, store.read())
    }

    @Test
    fun aBundleWithNoPiecesRoundTrips() {
        val b = SealedBundle(random.nextBytes(16), 1, random.nextBytes(100), emptyList())
        assertSame(b, SealedBundle.decode(b.encode()))
    }

    @Test
    fun aFlippedByteDecodesToNull() {
        val encoded = bundle().encode()
        for (offset in listOf(0, 30, encoded.size - 1)) {
            val damaged = encoded.copyOf()
            damaged[offset] = (damaged[offset].toInt() xor 0x01).toByte()
            assertNull(SealedBundle.decode(damaged), "flipped byte at $offset")
        }
    }

    @Test
    fun aCutBundleDecodesToNull() {
        val encoded = bundle(headBytes = 1000).encode()
        for (length in listOf(0, 1, 4, 5, 21, 40, encoded.size / 2, encoded.size - 33, encoded.size - 1)) {
            assertNull(SealedBundle.decode(encoded.copyOf(length)), "cut to $length")
        }
        assertNull(SealedBundle.decode(encoded + 0), "a trailing byte")
    }

    @Test
    fun aBadFieldUnderAGoodHashDecodesToNull() {
        val b = bundle(headBytes = 64)
        val body = bodyOf(b.encode())

        // Wrong magic, wrong version.
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[0] = 'X'.code.toByte() })))
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[4] = 2 })))

        // head_length far past the end (must not allocate it), 2^63 or more, and one byte too long.
        val headLengthAt = 4 + 1 + 16 + 8
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { VaultCrypto.u64(Long.MAX_VALUE).copyInto(it, headLengthAt) })))
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[headLengthAt + 7] = 0x80.toByte() })))
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { VaultCrypto.u64(65L).copyInto(it, headLengthAt) })))

        // piece_count too large, and too small (leaves trailing bytes).
        val countAt = headLengthAt + 8 + 64
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { VaultCrypto.u32(0xFFFF_FFFFL).copyInto(it, countAt) })))
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { VaultCrypto.u32(1L).copyInto(it, countAt) })))

        // A name length of zero, a non-ASCII name, a name length past the end.
        val nameAt = countAt + 4
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[nameAt] = 0 })))
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[nameAt + 1] = 0xC3.toByte() })))
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[nameAt] = 0xFF.toByte() })))

        // Printable ASCII that is not a piece name (plan decision 5): an uppercase hex digit, a wrong suffix.
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[nameAt + 1] = 'A'.code.toByte() })))
        val suffixAt = nameAt + 1 + 33
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[suffixAt] = 'x'.code.toByte() })))

        // A size of 2^63 or more.
        val firstSizeAt = nameAt + 1 + b.pieces[0].name.length
        assertNull(SealedBundle.decode(resealed(body.copyOf().also { it[firstSizeAt + 7] = 0x80.toByte() })))

        // The unchanged body still decodes, so each null above came from its field.
        assertSame(b, SealedBundle.decode(resealed(body)))
    }

    @Test
    fun encodeRefusesANameThatIsNotAPiece() {
        val hex = "0123456789abcdef0123456789abcdef"
        for (name in listOf("notes.txt", "head", "head.new", hex.uppercase() + ".blob", "$hex.blob2", "$hex.tmp", hex.drop(1) + ".blob", "../$hex.blob")) {
            val b = SealedBundle(random.nextBytes(16), 1, random.nextBytes(100), listOf(Piece(name, 1)))
            assertFailsWith<IllegalArgumentException>(name) { b.encode() }
        }
        val good = SealedBundle(random.nextBytes(16), 1, random.nextBytes(100), listOf(Piece("$hex.blob", 1), Piece("$hex.thumb", 2)))
        assertSame(good, SealedBundle.decode(good.encode()))
    }

    @Test
    fun randomBytesNeverThrow() {
        val r = Random(7)
        repeat(500) {
            val bytes = r.nextBytes(r.nextInt(0, 200))
            assertNull(SealedBundle.decode(bytes))
            assertNull(SealedBundle.decode(resealed(bytes)))
        }
    }

    @Test
    fun aMissingOrCorruptFileReadsAsNull() {
        val fs = MemoryFileSystem()
        val store = BackupSetStore(fs)
        assertNull(store.read())

        fs.createDirectories(BackupSetStore.DIR)
        fs.writeDurably("${BackupSetStore.DIR}/sealed", byteArrayOf(1, 2, 3))
        assertNull(store.read())
    }

    @Test
    fun writeReplacesAndForgetDeletes() {
        val fs = MemoryFileSystem()
        val store = BackupSetStore(fs)
        val first = bundle(generation = 1)
        val second = bundle(headBytes = 2000, generation = 2)

        store.write(first)
        assertSame(first, store.read())
        store.write(second)
        assertSame(second, store.read())
        assertEquals(listOf("${BackupSetStore.DIR}/sealed"), fs.allFiles())

        store.forget()
        assertNull(store.read())
        assertFalse(fs.exists(BackupSetStore.DIR))
        assertEquals(emptyList(), fs.allFiles())

        // Forgetting again, with nothing there, is fine; and a later write starts afresh.
        store.forget()
        store.write(first)
        assertSame(first, store.read())
    }

    @Test
    fun aLeftoverTmpDoesNotHideTheBundle() {
        val fs = MemoryFileSystem()
        val store = BackupSetStore(fs)
        val first = bundle(generation = 1)
        store.write(first)

        // A crash between writing the tmp file and the rename leaves this behind.
        fs.writeDurably("${BackupSetStore.DIR}/sealed.tmp", random.nextBytes(500))
        assertSame(first, store.read())

        val second = bundle(generation = 2)
        store.write(second)
        assertSame(second, store.read())
        assertEquals(listOf("${BackupSetStore.DIR}/sealed"), fs.allFiles())
    }
}
