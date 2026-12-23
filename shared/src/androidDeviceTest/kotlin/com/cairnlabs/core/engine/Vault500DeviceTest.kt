package com.cairnlabs.core.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.media.AndroidThumbnails
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 4's done-when on a phone (P4.6): 500 items added, listed, read and
 * deleted on real app-private storage with real directory fsyncs, and the
 * cost of each printed. On f2fs a directory fsync is a checkpoint and an add
 * does five, which is what this measures; P4.6 decided that if adds are too
 * slow, the answer is batching items into one commit, not dropping fsyncs.
 *
 * Look for the `P4.6 device:` lines in logcat.
 */
class Vault500DeviceTest {

    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "vault-500-test")

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        root.deleteRecursively()
        root.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun report(what: String, nanos: LongArray) {
        val sorted = nanos.sorted()
        fun ms(n: Long) = "%.1f".format(n / 1_000_000.0)
        println(
            "P4.6 device: ${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT}: $what x${nanos.size}: " +
                "median ${ms(sorted[sorted.size / 2])} ms, p90 ${ms(sorted[sorted.size * 9 / 10])} ms, total ${ms(nanos.sum())} ms",
        )
    }

    private inline fun timed(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    /** A 6 MP JPEG with a gradient, about what a phone photo decodes like. */
    private fun photoJpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRect(
            0f, 0f, 3000f, 2000f,
            Paint().apply { shader = LinearGradient(0f, 0f, 3000f, 2000f, Color.MAGENTA, Color.CYAN, Shader.TileMode.CLAMP) },
        )
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray().also { bitmap.recycle() }
    }

    @Test
    fun fiveHundredItemsOnRealStorage() {
        val fs = JavaVaultFileSystem(root, OsDirectorySync)
        val photo = photoJpeg()

        // Thumbnail generation, timed on 20 of them; the rest reuse the result.
        lateinit var thumb: ByteArray
        report("thumbnail from a 6 MP JPEG", LongArray(20) { timed { thumb = AndroidThumbnails.imageFromBytes(photo).jpeg!! } })

        val contents = HashMap<String, ByteArray>()
        val addTimes = LongArray(500)
        TestVaults.create(fs).use { vault ->
            for (i in 0 until 500) {
                val bytes = TestVaults.content(65_536, seed = i) // one full chunk each
                addTimes[i] = timed {
                    val item = vault.addItem(TestVaults.photo(addedAt = i.toLong()), TestVaults.source(bytes), thumb)
                    contents[item.id.toHex()] = bytes
                }
            }
        }
        report("add (64 KiB + thumbnail, 5 directory fsyncs)", addTimes)
        report("add, first 50", addTimes.copyOfRange(0, 50))
        report("add, last 50", addTimes.copyOfRange(450, 500))

        val readTimes = LongArray(500)
        TestVaults.open(fs).use { vault ->
            assertEquals(500, vault.manifest.items.size)
            vault.manifest.items.forEachIndexed { i, item ->
                readTimes[i] = timed { assertContentEquals(contents.getValue(item.id.toHex()), TestVaults.readAll(vault, item)) }
            }
        }
        report("read 64 KiB", readTimes)

        val deleteTimes = LongArray(500)
        TestVaults.open(fs).use { vault ->
            vault.manifest.items.toList().forEachIndexed { i, item -> deleteTimes[i] = timed { vault.deleteItem(item.id) } }
            assertTrue(vault.manifest.items.isEmpty())
        }
        report("delete", deleteTimes)
        assertTrue(fs.list("vault/files").isEmpty())
        assertTrue(fs.list("vault/thumbs").isEmpty())
    }
}
