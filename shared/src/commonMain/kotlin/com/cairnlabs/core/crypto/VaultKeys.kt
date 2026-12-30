package com.cairnlabs.core.crypto

/**
 * The vault master key and its four sub-keys, docs/VAULT_FORMAT.md §3.1 and §3.5.
 *
 * This is what "unlocked" means in memory: whoever holds a [VaultKeys] can read
 * the vault. It owns all five keys and wipes all five on [close], which is what
 * the lock path calls (CLAUDE.md rule 2).
 */
class VaultKeys private constructor(private val vmk: SecretBytes) : AutoCloseable {

    /** Seals the manifest, §6. */
    val indexKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)

    /** Wraps each blob's content key, §5. */
    val fileKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.FILE)

    /** Wraps each thumbnail's content key, §6.4. */
    val thumbKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.THUMB)

    /** Seals the rollback anchor, §7. */
    val stateKey: SecretBytes = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.STATE)

    val isClosed: Boolean get() = vmk.isClosed

    /** The wrapping key for a container of [kind]. */
    fun wrappingKeyFor(kind: ItemKind): SecretBytes = when (kind) {
        ItemKind.BLOB -> fileKey
        ItemKind.THUMBNAIL -> thumbKey
    }

    /** Runs [block] with the VMK, to wrap it into a slot. */
    fun <R> useVmk(block: (SecretBytes) -> R): R {
        check(!vmk.isClosed) { "vault keys have been wiped" }
        return block(vmk)
    }

    /** Wipes the VMK and every sub-key. Idempotent. */
    override fun close() {
        indexKey.close()
        fileKey.close()
        thumbKey.close()
        stateKey.close()
        vmk.close()
    }

    override fun toString(): String = "VaultKeys(closed=$isClosed)"

    companion object {
        /** A new vault: 32 random bytes, never derived from anything (§3.1). */
        fun create(random: (Int) -> ByteArray = VaultCrypto::randomBytes): VaultKeys =
            VaultKeys(SecretBytes.adopt(random(VaultCrypto.KEY_BYTES)))

        /** Takes ownership of a VMK just unwrapped from a slot. */
        fun fromVmk(vmk: SecretBytes): VaultKeys {
            require(vmk.size == VaultCrypto.KEY_BYTES) { "VMK must be 32 bytes" }
            return VaultKeys(vmk)
        }
    }
}
