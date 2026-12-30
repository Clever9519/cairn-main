package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId

/**
 * One area's keys (spec v2 §5): its VMK and the sub-keys derived from it.
 * Owns the VMK; [close] wipes everything. The inbox pair is derived when
 * first needed and wiped with the rest.
 */
class AreaKeys(private val vmk: SecretBytes, val area: Int) : AutoCloseable {
    init {
        require(vmk.size == VaultCrypto.KEY_BYTES) { "VMK must be 32 bytes" }
        require(area in 0..2) { "area must be 0..2" }
    }

    val indexKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
    val fileKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.FILE)
    val thumbKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.THUMB)
    val stateKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.STATE)
    val backupInfoKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)

    /** §26.3: seals the device records of a v2 backup set. */
    val syncKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)

    private var pair: VaultCrypto.BoxKeyPair? = null

    /** The area's inbox key pair (§14.1), derived from `inbox_seed` on first use. */
    val inbox: VaultCrypto.BoxKeyPair
        get() = pair ?: inboxPairOf(vmk).also {
            pair = it
            // Made while [close] ran, which did not see it.
            if (isClosed) it.close()
        }

    val isClosed: Boolean get() = vmk.isClosed

    fun wrappingKeyFor(kind: ItemKind): SecretBytes = if (kind == ItemKind.BLOB) fileKey else thumbKey

    fun <R> useVmk(block: (SecretBytes) -> R): R {
        check(!vmk.isClosed) { "area keys have been wiped" }
        return block(vmk)
    }

    /** A copy of the VMK the caller owns and closes. */
    fun copyVmk(): SecretBytes = SecretBytes.adopt(vmk.copyToUnmanagedByteArray())

    override fun close() {
        listOf(indexKey, fileKey, thumbKey, stateKey, backupInfoKey, syncKey).forEach { it.close() }
        pair?.close()
        vmk.close()
    }

    override fun toString(): String = "AreaKeys(closed=$isClosed)"

    companion object {
        fun inboxPairOf(vmk: SecretBytes): VaultCrypto.BoxKeyPair {
            val seed = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INBOX_SEED)
            try {
                return VaultCrypto.boxSeedKeypair(seed)
            } finally {
                seed.close()
            }
        }
    }
}

/** Where a v2 vault's files are (§1), under [base]. */
internal class PathsV2(val base: String) {
    val header = "$base/vault.hdr"
    val state = "$base/vault.state"
    val attempts = "$base/vault.attempts"
    val index = "$base/index"
    val inboxPub = "$base/inbox.pub"
    val files = "$base/files"
    val thumbs = "$base/thumbs"
    val inbox = "$base/inbox"
    val tmp = "$base/tmp"

    /** Files that are on their way here from the owner's own backup, sealed, by their names there ([com.cairnlabs.core.backup.set.ArrivingFiles]). Made when there are some. */
    val arriving = "$base/arriving"

    /** Sealed files of items that are only in a backup and were looked at, for the next look ([com.cairnlabs.core.backup.set.OpenedFiles]). Made when there are some. */
    val opened = "$base/opened"

    val tmpIndex = "$tmp/index"
    val tmpState = "$tmp/vault.state"
    val tmpHeader = "$tmp/vault.hdr"
    val tmpAttempts = "$tmp/vault.attempts"
    val tmpInboxPub = "$tmp/inbox.pub"

    fun blob(id: ObjectId) = "$files/${id.toHex()}.blob"
    fun thumb(id: ObjectId) = "$thumbs/${id.toHex()}.thumb"
    fun inboxBlob(id: ObjectId) = "$inbox/${id.toHex()}.blob"
    fun inboxThumb(id: ObjectId) = "$inbox/${id.toHex()}.thumb"
    fun tmpBlob(id: ObjectId) = "$tmp/${id.toHex()}.blob"
    fun tmpThumb(id: ObjectId) = "$tmp/${id.toHex()}.thumb"

    /** The folders that a new vault is made with. */
    fun newDirs() = listOf(files, thumbs, inbox, tmp)

    /** Every folder that may hold a container: whoever looks for those of another area looks in all of them. [arriving] and [opened] may be missing, and list as empty then. */
    fun containerDirs() = newDirs() + arriving + opened

    /** The one time that every save gives the vault's own files (§1), for those that a stop left with that of now. One that is missing stays so. */
    fun usualTimes(fs: com.cairnlabs.core.io.VaultFileSystem) {
        for (p in listOf(header, state, attempts, index, tmp, base)) if (fs.exists(p)) fs.setModifiedTime(p, FIXED_MTIME)
    }

    companion object {
        const val LIVE = "vault"
        const val STAGING = "vault.new"
        const val FIXED_MTIME = 946_684_800_000L
    }
}
