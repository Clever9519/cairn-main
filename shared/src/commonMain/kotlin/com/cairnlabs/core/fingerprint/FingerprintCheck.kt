package com.cairnlabs.core.fingerprint

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.v2.ItemOnlyInBackupException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.isOnlyViewed
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink

/** How a check of one item ended (P18.8). */
sealed interface CheckOutcome {
    /** The content hashes to the fingerprint recorded as it entered. */
    data object Unchanged : CheckOutcome

    /** The container opened and every chunk authenticated, but the hash is not the recorded one. */
    data object Changed : CheckOutcome

    /** The container failed to open or authenticate (or its length is wrong): damaged, which is not "changed". */
    data object Damaged : CheckOutcome

    /** The item has no fingerprint. */
    data object NotRecorded : CheckOutcome

    /** The vault locked while the check ran. */
    data object Locked : CheckOutcome

    /** The item could not be read for another reason (missing file, a read error, a newer format). */
    data object Unreadable : CheckOutcome

    /** The owner stopped it, or left the sheet. */
    data object Cancelled : CheckOutcome
}

/**
 * Check (P18.8, plan F7): streams an item's content through SHA-256 and compares it with the fingerprint the
 * item carries. **A read, so no change lock is taken.** The item is opened as any read opens it
 * ([UnlockedVaultV2.openItem]): every chunk is authenticated, padding included, **before** its bytes reach the
 * hash, so a flipped byte anywhere fails as [CheckOutcome.Damaged] and can never be read as [CheckOutcome.Changed].
 * Uses [VaultCrypto.streamingSha256], the engine's own hash (spec §6.3). Run it on the vault's I/O thread.
 */
object FingerprintCheck {

    private class Stopped : RuntimeException()

    /**
     * @param progress called with (bytes read, true length) after each chunk, on the calling thread.
     * @param cancelled asked before each chunk; true ends the check as [CheckOutcome.Cancelled].
     */
    fun run(
        vault: UnlockedVaultV2,
        item: ItemV2,
        progress: (done: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): CheckOutcome {
        // §26.10: only the photo's Drive copy is here, and the fingerprint is the original's: there is nothing to compare.
        // §26.14: a copy that is here only to be looked at is not checked, so what it is does not matter.
        val expected = (if (vault.isOnlyViewed(item.id)) item else vault.asHeld(item)).captureSha256 ?: return CheckOutcome.NotRecorded
        val sha = VaultCrypto.streamingSha256()
        var finished = false
        return try {
            vault.openKept(item.id).use { opened ->
                val total = opened.reader.trueLength
                var done = 0L
                opened.reader.readAll(
                    ByteSink { bytes, offset, length ->
                        if (cancelled()) throw Stopped()
                        sha.update(bytes, offset, length)
                        done += length
                        progress(done, total)
                    },
                )
            }
            val digest = sha.finish().also { finished = true }
            if (digest.contentEquals(expected)) CheckOutcome.Unchanged else CheckOutcome.Changed
        } catch (e: Stopped) {
            CheckOutcome.Cancelled
        } catch (e: Exception) {
            // A lock wipes the keys under a read, and the read then fails like a damaged item: say which it was first.
            if (vault.isLocked) return CheckOutcome.Locked
            when {
                // §8.4: only in a backup, on purpose: not damaged, it cannot be read now.
                e is ItemOnlyInBackupException -> CheckOutcome.Unreadable
                e is VaultTamperedException -> CheckOutcome.Damaged // includes DamagedV2Exception (wrong size, bad layout)
                // A container that is not there cannot be read, now or later: damaged, not "try again".
                e !is ItemNotFoundException && !vault.hasContainer(item.id) -> CheckOutcome.Damaged
                else -> CheckOutcome.Unreadable
            }
        } finally {
            // An unfinished SHA-256 state holds up to 63 bytes of plaintext (Stop, a lock, damage): end it, as a dropped draft does.
            if (!finished) runCatching { VaultCrypto.wipe(sha.finish()) }
        }
    }
}
