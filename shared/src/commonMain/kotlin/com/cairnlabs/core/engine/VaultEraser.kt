package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.unlock.UnlockKindStore

/**
 * Erases the vault for good: the auto-wipe (P5.4c, decision 4).
 *
 * The order is the point:
 * 1. **`wipe.pending`** is written, so a wipe cut short is finished at the
 *    next launch ([finishIfPending]) instead of leaving a vault that only
 *    looks damaged.
 * 2. **The header's whole slot table is overwritten with random bytes** and
 *    fsynced. From here no copy of the VMK exists on the phone, so nothing
 *    opens the vault, the recovery phrase included; only a backup can bring
 *    the photos back. Flash may keep the old bytes in cells the overwrite did
 *    not reach (spec §14); deleting the device key in step 3 still makes the
 *    unlock slot unopenable even from those.
 * 3. **The device and fingerprint keys are deleted** ([deleteKeys], the platform's).
 * 4. **The files go:** `vault/`, any `vault.new/`, `vault.upgrade/` or `vault.v1/`
 *    (P14.7), `unlock.kind` and `settings`. Both formats are erased: a v2
 *    header loses all 16 slots, so every area goes (spec v2 §11).
 * 5. `wipe.pending` goes last.
 *
 * Killing the app after step 2 is too late to save the vault.
 */
class VaultEraser(
    private val fs: VaultFileSystem,
    private val deleteKeys: () -> Unit,
    private val random: (Int) -> ByteArray = VaultCrypto::randomBytes,
) {
    /** Runs every step. Returns false, having destroyed nothing, if even the marker could not be written. */
    fun erase(): Boolean {
        try {
            fs.writeDurably(PENDING, MARKER)
            fs.syncDirectory(ROOT)
        } catch (_: Exception) {
            return false
        }
        finish()
        return true
    }

    /** At launch, before anything else touches the vault: completes a wipe that was cut short. */
    fun finishIfPending(): Boolean {
        if (!fs.exists(PENDING)) return false
        finish()
        return true
    }

    private fun finish() {
        // Every vault folder there may be: the live one, a restore's, and an
        // upgrade's two (P14.7). Each header's whole slot table goes first.
        for (base in FOLDERS) runCatching { destroySlotTable(fs, base, random) }
        runCatching { deleteKeys() }
        // The vault itself first (Owner, 2026-12-28), and what was opened of a backup after it: a delete that is still going on in there must not hold up the rest.
        for (base in FOLDERS) for (name in fs.list(base)) if (name !in OPENED_FROM_A_BACKUP) fs.deleteRecursively("$base/$name")
        com.cairnlabs.core.backup.set.OpenedFiles.quiet()
        for (base in FOLDERS) fs.deleteRecursively(base)
        UnlockKindStore(fs).delete()
        AppSettingsStore(fs).delete()
        com.cairnlabs.core.settings.CameraSettingsStore(fs).delete()
        com.cairnlabs.core.settings.GridSizeStore(fs).delete()
        fs.syncDirectory(ROOT)
        fs.delete(PENDING)
        fs.syncDirectory(ROOT)
    }

    companion object {
        const val PENDING = "wipe.pending"

        /** Where [com.cairnlabs.core.backup.set.OpenedFiles] moves and deletes files: only sealed ones that the backup has too, and what never became part of the vault. */
        private val OPENED_FROM_A_BACKUP = setOf("opened", "tmp")
        private const val ROOT = ""
        private val MARKER = byteArrayOf(0x56, 0x57, 0x50, 1) // "VWP" v1

        /** Spec v1 §2.1 and v2 §3: the slot table starts at byte 96 of `vault.hdr` in both formats. */
        const val SLOT_TABLE_OFFSET = 96L

        /** The folders a vault can be in: live, a restore's staging, an upgrade's new and old (P14.7). */
        val FOLDERS = listOf(VaultPaths.LIVE, VaultPaths.STAGING, UPGRADE, UPGRADED_FROM)

        /** Where an upgrade builds the v2 vault (P14.7). */
        const val UPGRADE = "vault.upgrade"

        /** Where the v1 vault waits, between the upgrade's swap and its destruction. */
        const val UPGRADED_FROM = "vault.v1"

        /**
         * Overwrites [base]'s whole slot table with random bytes and fsyncs:
         * from then on no slot opens, the recovery phrase's included, in any
         * area. v2's table (16 slots) is longer than v1's (5); which one is
         * told by [VaultFolder.detect], and an unknown folder gets the longer
         * one, cut to the file. Does nothing if there is no header.
         */
        fun destroySlotTable(fs: VaultFileSystem, base: String, random: (Int) -> ByteArray) {
            val header = "$base/vault.hdr"
            if (!fs.exists(header)) return
            val size = fs.size(header)
            val wanted = if (VaultFolder.detect(fs, base) == VaultFolder.V1) KeySlots.TABLE_BYTES else com.cairnlabs.core.format.v2.HeaderV2.TABLE_BYTES
            val length = minOf(wanted.toLong(), size - SLOT_TABLE_OFFSET).toInt()
            if (length > 0) fs.overwriteDurably(header, SLOT_TABLE_OFFSET, random(length))
        }
    }
}
