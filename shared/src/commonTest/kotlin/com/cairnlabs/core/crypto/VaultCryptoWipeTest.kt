@file:OptIn(ExperimentalUnsignedTypes::class)

package com.cairnlabs.core.crypto

import com.ionspin.kotlin.crypto.util.LibsodiumUtil
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * The wipe proof that docs/VAULT_FORMAT.md §14 makes mandatory for this step.
 *
 * §14 exists because CLAUDE.md security rule 2 is **only partly enforceable on
 * this stack**, and the project had been treating it as fully enforced. The two
 * gaps, restated:
 *
 * - JNA copies a `byte[]` argument into native memory for each call and frees
 *   the temporary without wiping it, so every Argon2id, AEAD and KDF call leaves
 *   a copy of key material in freed native memory.
 * - A copying garbage collector may relocate a `ByteArray`, leaving the original
 *   bytes at an address no `memzero` can reach.
 *
 * Neither is reachable from Kotlin. What *is* reachable is whether our own wipe
 * actually zeroes the array we hold, and that is what these tests establish —
 * so the part that can be verified is verified rather than assumed.
 *
 * This is the one test that imports libsodium directly rather than going through
 * [VaultCrypto]. That is the point of the second test: it checks the library's
 * own `sodium_memzero` in isolation, which cannot be done through a wrapper that
 * also does a Kotlin fill.
 */
class VaultCryptoWipeTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun wipeZeroesTheArray() {
        val bytes = ByteArray(64) { (it + 1).toByte() }
        VaultCrypto.wipe(bytes)
        assertContentEquals(ByteArray(64), bytes, "wipe() must zero every byte")
    }

    @Test
    fun wipeHandlesAnEmptyArray() {
        VaultCrypto.wipe(ByteArray(0))
    }

    /**
     * Does `sodium_memzero` on its own write back through JNA's array
     * marshalling?
     *
     * [VaultCrypto.wipe] does a Kotlin `fill(0)` *and* `sodium_memzero`, so it
     * would pass its own test even if `memzero` never reached the Kotlin array.
     * This test calls `memzero` alone, with no fill, so the answer is not
     * masked.
     *
     * If this ever fails, [VaultCrypto.wipe] is still correct — the fill carries
     * it — but §14 would need updating to say that `sodium_memzero` is
     * decorative here and the fill is load-bearing, which changes what the
     * project can claim. Either outcome is worth knowing; assuming is not.
     */
    @Test
    fun sodiumMemzeroWritesBackThroughTheBindings() {
        val bytes = ByteArray(64) { 0x5A }
        assertTrue(bytes.all { it == 0x5A.toByte() }, "precondition")

        // asUByteArray() is a view over the same backing array, not a copy.
        LibsodiumUtil.memzero(bytes.asUByteArray())

        assertContentEquals(
            ByteArray(64),
            bytes,
            "sodium_memzero did not reach the Kotlin array. VaultCrypto.wipe() is " +
                "still correct because of its Kotlin fill, but docs/VAULT_FORMAT.md " +
                "§14 must be updated to say so.",
        )
    }

    /**
     * The conversion to the bindings' `UByteArray` must be a view and not a
     * copy, or [SecretBytes.close] would be wiping one copy while another sits
     * on the heap. P1.3 left this boundary open and §14 closes it; this is the
     * check that it stayed closed.
     */
    @Test
    fun theUByteArrayBoundaryIsAViewAndNotACopy() {
        val bytes = ByteArray(8) { 1 }
        val view = bytes.asUByteArray()
        bytes[0] = 9
        assertTrue(
            view[0] == 9.toUByte(),
            "asUByteArray() copied. Every key would then exist twice and close() " +
                "would wipe only one of them.",
        )
        view[1] = 7u
        assertTrue(bytes[1] == 7.toByte(), "the view must write through")
    }

    @Test
    fun closingASecretWipesWhatTheCryptoCallsWereGiven() {
        // End to end: derive a sub-key, close it, and confirm the bytes it held
        // are gone. Uses adopt() so the test can keep the array to inspect.
        val backing = ByteArray(VaultCrypto.KEY_BYTES) { 0x3C }
        val vmk = SecretBytes.adopt(backing)
        val subKey = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)

        assertTrue(backing.any { it != 0.toByte() }, "the VMK is still live")
        vmk.close()
        assertContentEquals(ByteArray(VaultCrypto.KEY_BYTES), backing, "the VMK was not wiped")

        // The derived sub-key must be unaffected by the master key being wiped.
        subKey.use { assertTrue(it.any { b -> b != 0.toByte() }) }
        subKey.close()
    }
}
