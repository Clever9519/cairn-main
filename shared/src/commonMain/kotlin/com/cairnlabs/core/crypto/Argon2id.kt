package com.cairnlabs.core.crypto

/**
 * Argon2id through libsodium's `crypto_pwhash`, with the password as **bytes**.
 *
 * This exists only because the 0.9.5 bindings declare the password as a
 * `java.lang.String`:
 *
 * ```
 * PasswordHash.pwhash(Int, java.lang.String, UByteArray, ULong, Int, Int)
 * JnaLibsodiumInterface.crypto_pwhash(byte[], long, java.lang.String, long, ...)
 * ```
 *
 * A Kotlin `String` is immutable, so a pattern, a PIN or a recovery phrase placed
 * in one **cannot be wiped** and survives on the heap until garbage collection —
 * exactly what CLAUDE.md security rule 2 exists to prevent. libsodium's own C
 * function takes `const char *passwd, unsigned long long passwdlen`, so the
 * limitation is the binding's and not libsodium's.
 *
 * The platform implementation therefore declares one JNA method for
 * `crypto_pwhash` taking `byte[]`. **This is still libsodium's own
 * `crypto_pwhash`** — no custom crypto, no new library, just a different FFI
 * signature for the same function. Approved 2026-11-10; see
 * docs/VAULT_FORMAT.md §14 and docs/DECISIONS.md.
 *
 * Callers go through [VaultCrypto], never here.
 */
internal expect object Argon2id {

    /**
     * Returns [outLen] derived bytes, or throws.
     *
     * [password] and [salt] are read and not retained. The returned array is
     * fresh and unaliased, so the caller may adopt it into [SecretBytes]
     * without copying.
     *
     * @param memLimit in **bytes**, libsodium's unit.
     * @param opsLimit passes.
     */
    fun derive(
        outLen: Int,
        password: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        algorithm: Int,
    ): ByteArray
}
