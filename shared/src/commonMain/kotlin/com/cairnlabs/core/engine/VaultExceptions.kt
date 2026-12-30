package com.cairnlabs.core.engine

/** There is no vault on this device yet. */
class VaultNotFoundException internal constructor() : Exception("No vault exists on this device.")

/** Creation refused: a vault already exists and must never be overwritten by accident. */
class VaultAlreadyExistsException internal constructor() : Exception("A vault already exists on this device.")

/**
 * The pattern or phrase is well-formed but opens no slot. **Only this counts
 * toward lockout** (spec §2.1); a damaged file is a [com.cairnlabs.core.format.DamagedVaultException].
 */
class WrongCredentialException internal constructor(val credential: Credential) :
    Exception(
        when (credential) {
            Credential.PATTERN -> "Wrong pattern."
            Credential.RECOVERY_PHRASE -> "This recovery phrase does not open this vault."
        },
    ) {
    enum class Credential { PATTERN, RECOVERY_PHRASE }
}

/**
 * Spec §7.1 step 4: the header or manifest on disk matches neither the
 * committed nor the pending record in `vault.state`, so an older copy may have
 * been put back. The vault is refused, never opened silently.
 */
class RollbackDetectedException internal constructor() :
    Exception("The vault's files do not match its last saved state. An older copy may have been restored.")

/** The vault was locked while, or before, this operation ran. Nothing was lost. */
class VaultLockedException internal constructor() : Exception("The vault is locked.")

/** No item with that id is in the vault. */
class ItemNotFoundException internal constructor() : Exception("That item is not in the vault.")

/** No album with that id is in the vault (P16.1). */
class AlbumNotFoundException internal constructor() : Exception("That album is not in the vault.")

/**
 * A repair cannot run (spec §7.4). Nothing was written. The vault's photos
 * may still be intact, but only a backup can bring them back now.
 */
class VaultUnrepairableException internal constructor(val reason: Reason) : Exception(
    when (reason) {
        Reason.HEADER_MISSING -> "The vault's header file is missing, so it cannot be repaired. Restore from a backup."
        Reason.HEADER_TOO_DAMAGED ->
            "This recovery phrase does not open the vault, and its header is damaged, so either the phrase " +
                "is wrong or the damage reached the recovery key. If the phrase is right, restore from a backup."
        Reason.PARAMETERS_OUT_OF_BOUNDS -> "The vault's header is damaged beyond repair. Restore from a backup."
    },
) {
    enum class Reason { HEADER_MISSING, HEADER_TOO_DAMAGED, PARAMETERS_OUT_OF_BOUNDS }
}

/**
 * A repair found items that cannot be opened and stopped before writing
 * anything (spec §7.4). Items deleted earlier reappear like this after an
 * older index is put back, because their keys were destroyed (§9.1). The app
 * shows the list and, if the user agrees, repairs again with
 * `dropUnreadable = true`.
 */
class RepairNeedsConsentException internal constructor(
    /** Items the index names, and orphaned files, that do not open. */
    val unreadable: List<com.cairnlabs.core.format.ObjectId>,
) : Exception("${unreadable.size} item(s) in this vault cannot be opened and would be left out by the repair.")
