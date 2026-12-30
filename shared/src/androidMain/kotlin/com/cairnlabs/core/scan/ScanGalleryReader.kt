package com.cairnlabs.core.scan

import android.content.Context
import android.net.Uri
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.imports.AndroidImportSource
import com.cairnlabs.core.imports.isNotThePicked
import com.cairnlabs.core.media.WipingBuffer

/**
 * P32.3: one photo the scanner's picker returned, read into memory. The photo picker grants read access to the
 * picked items only, so no storage permission is needed. Nothing is written to a file (rule 6); the chunk buffer is
 * zeroed, and the result is the caller's to wipe once decoded.
 */
object ScanGalleryReader {

    /** The most a picked photo may be, as the scanner's limit for a vault photo. */
    private const val MAX_BYTES = 128L shl 20

    private const val CHUNK = 64 * 1024

    fun read(context: Context, handle: Any): ByteArray? {
        val uri = handle as? Uri ?: return null
        val chunk = ByteArray(CHUNK)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                WipingBuffer().use { out ->
                    var total = 0L
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return null
                        out.write(chunk, 0, n)
                    }
                    // P35.30: not the photo that was picked is no photo, as one that cannot be read.
                    if (total == 0L || isNotThePicked(AndroidImportSource(context.contentResolver, uri).pickedSize(), total)) null else out.toByteArray()
                }
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } finally {
            VaultCrypto.wipe(chunk)
        }
    }
}
