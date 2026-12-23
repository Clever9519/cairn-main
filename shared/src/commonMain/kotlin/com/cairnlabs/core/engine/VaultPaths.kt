package com.cairnlabs.core.engine

import com.cairnlabs.core.format.ObjectId

/**
 * Where everything lives, relative to `filesDir` (docs/VAULT_FORMAT.md §1).
 * [base] is `vault` for a live vault and `vault.new` while one is being created.
 */
internal class VaultPaths(val base: String) {
    val header = "$base/vault.hdr"
    val state = "$base/vault.state"
    val attempts = "$base/vault.attempts"
    val manifest = "$base/manifest"
    val files = "$base/files"
    val thumbs = "$base/thumbs"
    val tmp = "$base/tmp"

    val tmpManifest = "$tmp/manifest"
    val tmpState = "$tmp/vault.state"
    val tmpAttempts = "$tmp/vault.attempts"
    val tmpHeader = "$tmp/vault.hdr"

    fun blob(id: ObjectId) = "$files/${id.toHex()}$BLOB_SUFFIX"
    fun thumb(id: ObjectId) = "$thumbs/${id.toHex()}$THUMB_SUFFIX"
    fun tmpBlob(id: ObjectId) = "$tmp/${id.toHex()}$BLOB_SUFFIX"
    fun tmpThumb(id: ObjectId) = "$tmp/${id.toHex()}$THUMB_SUFFIX"

    companion object {
        /** `filesDir` itself, which holds `vault/` and `vault.new/`. */
        const val ROOT = ""
        const val LIVE = "vault"
        const val STAGING = "vault.new"

        /** Share-sheet temp files, under `filesDir`; emptied at launch and on every lock (spec §1). */
        const val SHARE = "share"

        /**
         * The phone camera's temp photo (P8.6), under `filesDir` so the app's
         * FileProvider can hand it to the camera app (it cannot serve
         * `noBackupFilesDir`). Emptied at launch, on every lock and when the
         * camera app comes back (spec §1).
         */
        const val CAPTURE = "capture"

        /** Video recording temp files, under `noBackupFilesDir`; emptied at launch (spec §1). */
        const val REC = "rec"

        /**
         * The locked camera's recordings (P17.2), a folder inside [REC]: swept at launch and on every lock like the
         * rest of it, except the exact files the locked camera is recording or sealing at that moment, and swept again
         * when its last one is done ([com.cairnlabs.core.session.sweepLockedRecordings]).
         */
        const val REC_LOCKED = "rec/locked"

        /**
         * The copy of a backup being restored, when the place it was picked
         * from can only be read from start to finish (P10.2), under
         * `noBackupFilesDir`. It is the encrypted backup, never plaintext.
         * Deleted when the restore ends and emptied at launch (spec §1).
         */
        const val RESTORE = "restore"
        const val BLOB_SUFFIX = ".blob"
        const val THUMB_SUFFIX = ".thumb"

        /** Spec §6.3: every mtime inside `vault/` is set to this, 2000-01-01T00:00:00Z. */
        const val FIXED_MTIME = 946_684_800_000L

        val live = VaultPaths(LIVE)
        val staging = VaultPaths(STAGING)

        private val containerName = Regex("^[0-9a-f]{32}\\.(blob|thumb)$")

        /** The id in a `<32 hex>.blob` or `.thumb` filename, or null for anything else. */
        fun idFromFilename(name: String): ObjectId? {
            if (!containerName.matches(name)) return null
            val hex = name.substring(0, 32)
            return ObjectId.of(ByteArray(16) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() })
        }
    }
}
