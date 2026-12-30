package com.cairnlabs.core.media

import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.engine.v2.OpenedItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import platform.posix.memset
import kotlin.concurrent.AtomicReference

/**
 * P33.12: one whole item decrypted **into memory, never a file** (rule 6 on iPhone), for an Apple reader that wants the
 * whole of it: PDFKit, or the sound player. The memory is the app's own and is **zeroed when the last user lets go of it**
 * (Apple's readers' own copies cannot be wiped, spec §6.4).
 *
 * The item stays open meanwhile, so the vault's lock runs [onGone] at once, as it closes a PDF on Android; its reader
 * then drops the data. [close] does the same and is idempotent.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosHeldData private constructor(private val opened: OpenedItemV2, data: NSData) {
    private val held = AtomicReference<NSData?>(data)

    /** The bytes, or null once closed or locked. */
    val data: NSData? get() = held.value

    /** Runs [listener] once when this ends, on whichever thread ends it (at once if it has). */
    fun onGone(listener: () -> Unit) = opened.addCloseListener {
        held.value = null
        listener()
    }

    fun close() {
        held.value = null
        runCatching { opened.close() }
    }

    companion object {
        /**
         * Worker thread. Null if [item] is empty or there is no memory for it.
         * @throws VaultLockedException when the vault locked meanwhile; a damaged item throws as [UnlockedVaultV2.openItem] does.
         */
        @OptIn(BetaInteropApi::class)
        fun of(vault: UnlockedVaultV2, item: ItemV2): IosHeldData? {
            val size = item.plaintextSize
            if (size <= 0) return null
            val opened = vault.openItem(item.id)
            val memory = malloc(size.convert())?.reinterpret<ByteVar>()
            if (memory == null) {
                runCatching { opened.close() }
                return null
            }
            var written = 0L
            try {
                opened.reader.readAll { bytes, offset, count ->
                    check(written + count <= size) { "longer than its index says" }
                    if (count > 0) bytes.usePinned { memcpy(memory + written, it.addressOf(offset), count.convert()) }
                    written += count
                }
            } catch (e: Throwable) {
                memset(memory, 0, size.convert())
                free(memory)
                runCatching { opened.close() }
                if (vault.isLocked) throw VaultLockedException()
                throw e
            }
            val data = NSData.create(bytesNoCopy = memory, length = written.convert(), deallocator = { at, _ ->
                memset(at, 0, size.convert())
                free(at)
            })
            return IosHeldData(opened, data)
        }
    }
}
