package com.cairnlabs.core.backup

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * P10.1 and P10.2 on a phone: whether a descriptor can be read with random
 * access is asked of the system, so a provider that streams through a pipe is
 * told apart from a real file. Written overnight on 2026-11-13, not yet run.
 */
class AndroidBackupDocumentsDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aRegularFileIsReadWithRandomAccess() {
        val file = File(context.cacheDir, "backup-documents-test.bin")
        val bytes = ByteArray(10_000) { (it * 7).toByte() }
        file.writeBytes(bytes)
        try {
            val source = assertNotNull(randomAccessOrNull(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)))
            source.use {
                assertEquals(10_000, it.size)
                val middle = ByteArray(100)
                it.readFully(5_000, middle, 0, 100)
                assertContentEquals(bytes.copyOfRange(5_000, 5_100), middle)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun aPipeIsRefusedSoTheRestoreOffersToCopyFirst() {
        val (read, write) = ParcelFileDescriptor.createPipe()
        try {
            assertNull(randomAccessOrNull(read), "a pipe cannot be read with random access")
        } finally {
            write.close()
        }
    }
}
