package com.cairnlabs.core.backup

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.AppVaults.content
import com.cairnlabs.core.engine.v2.AppVaults.photo
import com.cairnlabs.core.engine.v2.AppVaults.source
import com.cairnlabs.core.engine.v2.exportBackup
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P33.14a: "Check a Backup" on a real backup, a damaged one, another file, and one that cannot be read. */
class BackupCheckModelTest {

    private var picked: ByteArray? = null
    private var readable = true
    private var locked = false
    private var released = 0
    private var held = 0
    private var beforeRead: () -> Unit = {}

    private fun backup(): ByteArray {
        VaultCrypto.initialize()
        val sink = MemorySink()
        AppVaults.create(MemoryFileSystem()).use { vault ->
            vault.addItem(photo(), source(content(150_000)), null)
            vault.exportBackup(sink, 1L)
        }
        return sink.toByteArray()
    }

    private val model = BackupCheckModel(
        pick = { done ->
            done(picked?.let { bytes ->
                object : PickedBackup {
                    override val size get() = bytes.size.toLong()
                    override fun openStream(): BackupStream = error("read in place")
                    override fun openRandomAccess(): FileSource? = if (!readable) null else object : FileSource {
                        private val memory = MemorySource(bytes)
                        override val size get() = memory.size
                        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                            beforeRead()
                            memory.readFully(position, into, offset, length)
                        }

                        override fun close() {}
                    }
                }
            })
        },
        release = { released++ },
        worker = { it() },
        main = { it() },
        isLocked = { locked },
        holdIdle = {
            held++
            { held-- }
        },
    )

    @Test
    fun aWholeBackupIsWhole() {
        picked = backup()
        model.start()
        assertEquals(CheckResult.WHOLE, model.result)
        assertFalse(model.running)
        assertEquals(1, released)
        assertEquals(0, held)
        model.dismiss()
        assertNull(model.result)
    }

    @Test
    fun aDamagedOneAndAnotherFileAreNot() {
        picked = backup().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        model.start()
        assertEquals(CheckResult.NOT_WHOLE, model.result)
        picked = backup().let { it.copyOf(it.size - 40) }
        model.start()
        assertEquals(CheckResult.NOT_WHOLE, model.result)
        picked = ByteArray(5_000) { 7 }
        model.start()
        assertEquals(CheckResult.NOT_WHOLE, model.result)
    }

    @Test
    fun aFileThatCannotBeReadSaysSo() {
        picked = ByteArray(10)
        readable = false
        model.start()
        assertEquals(CheckResult.NOT_READ, model.result)
        assertEquals(1, released)
    }

    @Test
    fun cancellingTheLockAndStopSayNothing() {
        model.start()
        assertNull(model.result)
        picked = backup()
        beforeRead = { locked = true }
        model.start()
        assertNull(model.result)
        locked = false
        beforeRead = { model.stop() }
        model.start()
        assertNull(model.result)
        assertFalse(model.running)
        assertEquals(2, released)
        assertTrue(held == 0)
    }
}
