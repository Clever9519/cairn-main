package com.cairnlabs.core.crypto

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Properties of [VaultCrypto] that docs/VAULT_FORMAT.md depends on.
 *
 * These are not a substitute for the known-answer tests in [OfficialVectorTest];
 * they check the things the format relies on that no external vector covers,
 * above all that tampering is rejected and that keys for different purposes are
 * actually different.
 */
class VaultCryptoTest {

    private val vaultId = ByteArray(VaultCrypto.VAULT_ID_BYTES) { it.toByte() }
    private val salt = ByteArray(VaultCrypto.SALT_BYTES) { (it + 100).toByte() }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun key(fill: Byte) = SecretBytes.of(ByteArray(VaultCrypto.KEY_BYTES) { fill })

    // ---- Sizes match the libsodium constants -------------------------------

    @Test
    fun constantsMatchLibsodium() {
        assertEquals(32, VaultCrypto.KEY_BYTES)
        assertEquals(24, VaultCrypto.NONCE_BYTES)
        assertEquals(16, VaultCrypto.TAG_BYTES)
        assertEquals(16, VaultCrypto.SALT_BYTES)
        assertEquals(48, VaultCrypto.WRAPPED_KEY_BYTES)
        assertEquals(8, VaultCrypto.KDF_CONTEXT.length, "crypto_kdf_CONTEXTBYTES")
        assertEquals(67_108_864L, VaultCrypto.MEMLIMIT_MAX, "64 MiB")
        assertEquals(19_922_944L, VaultCrypto.MEMLIMIT_MIN, "19 MiB")
    }

    // ---- Random ------------------------------------------------------------

    @Test
    fun randomBytesAreTheRequestedSizeAndNotRepeated() {
        assertEquals(0, VaultCrypto.randomBytes(0).size)
        val a = VaultCrypto.randomNonce()
        val b = VaultCrypto.randomNonce()
        assertEquals(VaultCrypto.NONCE_BYTES, a.size)
        assertFalse(a.contentEquals(b), "two nonces must not be equal")
        assertFalse(a.all { it == 0.toByte() }, "a nonce of all zeroes is a red flag")
    }

    // ---- Sub-keys ----------------------------------------------------------

    @Test
    fun subKeysAreThirtyTwoBytesDeterministicAndDistinctPerId() {
        val vmk = key(7)
        val derived = VaultCrypto.SubKey.entries.associateWith { id ->
            VaultCrypto.deriveSubKey(vmk, id).copyToUnmanagedByteArray()
        }

        derived.forEach { (id, bytes) ->
            assertEquals(VaultCrypto.KEY_BYTES, bytes.size, "sub-key $id size")
        }

        // Distinct per purpose: spec §3.5 relies on this so a weakness in one
        // path cannot be carried into another.
        val distinct = derived.values.map { it.toHex() }.toSet()
        assertEquals(derived.size, distinct.size, "every sub-key id must differ")

        // Deterministic: the same VMK must give the same sub-keys, or an
        // existing vault stops opening after a restart.
        VaultCrypto.SubKey.entries.forEach { id ->
            val again = VaultCrypto.deriveSubKey(vmk, id)
            again.use { assertContentEquals(derived[id], it, "sub-key $id is not stable") }
            again.close()
        }
        vmk.close()
    }

    @Test
    fun subKeyIdsAreTheOnesTheSpecFroze() {
        assertEquals(1, VaultCrypto.SubKey.INDEX.id)
        assertEquals(2, VaultCrypto.SubKey.FILE.id)
        assertEquals(3, VaultCrypto.SubKey.THUMB.id)
        assertEquals(4, VaultCrypto.SubKey.STATE.id)
        assertEquals("vaultkdf", VaultCrypto.KDF_CONTEXT)
    }

    // ---- AEAD --------------------------------------------------------------

    @Test
    fun sealThenOpenRoundTripsWithAssociatedData() {
        val k = key(1)
        val nonce = VaultCrypto.randomNonce()
        val plaintext = "a photo, pretend".encodeToByteArray()
        val ad = VaultCrypto.slotAssociatedData(vaultId, 0, salt, 3L, VaultCrypto.MEMLIMIT_MAX)

        val sealed = VaultCrypto.seal(k, nonce, plaintext, ad)
        assertEquals(plaintext.size + VaultCrypto.TAG_BYTES, sealed.size)
        assertContentEquals(plaintext, VaultCrypto.open(k, nonce, sealed, ad))
        k.close()
    }

    @Test
    fun emptyPlaintextSealsToTagOnly() {
        val k = key(1)
        val nonce = VaultCrypto.randomNonce()
        val sealed = VaultCrypto.seal(k, nonce, ByteArray(0), ByteArray(0))
        assertEquals(VaultCrypto.TAG_BYTES, sealed.size)
        assertEquals(0, VaultCrypto.open(k, nonce, sealed, ByteArray(0)).size)
        k.close()
    }

    @Test
    fun aFlippedBitAnywhereIsRejected() {
        val k = key(2)
        val nonce = VaultCrypto.randomNonce()
        val ad = "ad".encodeToByteArray()
        val sealed = VaultCrypto.seal(k, nonce, "secret".encodeToByteArray(), ad)

        // Every byte, ciphertext and tag alike. Spec §5.2 leans on this to reject
        // reordered, truncated and cross-file chunks.
        for (i in sealed.indices) {
            val corrupted = sealed.copyOf()
            corrupted[i] = (corrupted[i].toInt() xor 0x01).toByte()
            assertFailsWith<VaultTamperedException>("byte $i was accepted") {
                VaultCrypto.open(k, nonce, corrupted, ad)
            }
        }
        k.close()
    }

    @Test
    fun wrongAssociatedDataIsRejected() {
        val k = key(3)
        val nonce = VaultCrypto.randomNonce()
        val sealed = VaultCrypto.seal(k, nonce, "secret".encodeToByteArray(), "ad-1".encodeToByteArray())
        assertFailsWith<VaultTamperedException> {
            VaultCrypto.open(k, nonce, sealed, "ad-2".encodeToByteArray())
        }
        k.close()
    }

    @Test
    fun wrongKeyAndWrongNonceAreRejected() {
        val k = key(4)
        val nonce = VaultCrypto.randomNonce()
        val sealed = VaultCrypto.seal(k, nonce, "secret".encodeToByteArray(), ByteArray(0))

        assertFailsWith<VaultTamperedException> {
            VaultCrypto.open(key(5), nonce, sealed, ByteArray(0))
        }
        assertFailsWith<VaultTamperedException> {
            VaultCrypto.open(k, VaultCrypto.randomNonce(), sealed, ByteArray(0))
        }
        k.close()
    }

    @Test
    fun aTruncatedSealedValueIsRejectedRatherThanMisread() {
        val k = key(6)
        val nonce = VaultCrypto.randomNonce()
        val sealed = VaultCrypto.seal(k, nonce, "secret".encodeToByteArray(), ByteArray(0))
        assertFailsWith<VaultTamperedException> {
            VaultCrypto.open(k, nonce, sealed.copyOf(sealed.size - 1), ByteArray(0))
        }
        // Shorter than a tag is a programming error, not tampering.
        assertFailsWith<IllegalArgumentException> {
            VaultCrypto.open(k, nonce, ByteArray(VaultCrypto.TAG_BYTES - 1), ByteArray(0))
        }
        k.close()
    }

    // ---- Key wrap ----------------------------------------------------------

    @Test
    fun wrappedKeyIsExactlyFortyEightBytesAndUnwrapsBackToTheSameKey() {
        val wrapping = key(9)
        val vmk = VaultCrypto.randomKey()
        val expected = vmk.copyToUnmanagedByteArray()
        val nonce = VaultCrypto.randomNonce()
        val ad = VaultCrypto.slotAssociatedData(vaultId, 1, salt, 3L, VaultCrypto.MEMLIMIT_MAX)

        val wrapped = VaultCrypto.wrapKey(wrapping, nonce, vmk, ad)
        // Spec §2.2 and §5.1 both reserve exactly 48 bytes for this.
        assertEquals(VaultCrypto.WRAPPED_KEY_BYTES, wrapped.size)

        val unwrapped = VaultCrypto.unwrapKey(wrapping, nonce, wrapped, ad)
        unwrapped.use { assertContentEquals(expected, it) }

        unwrapped.close()
        wrapping.close()
    }

    @Test
    fun aSlotCannotBeOpenedAtAnotherIndex() {
        // Spec §2.2: the slot index is in the associated data precisely so slots
        // cannot be shuffled or copied to another index.
        val wrapping = key(10)
        val vmk = VaultCrypto.randomKey()
        val nonce = VaultCrypto.randomNonce()
        val wrapped = VaultCrypto.wrapKey(
            wrapping,
            nonce,
            vmk,
            VaultCrypto.slotAssociatedData(vaultId, 0, salt, 3L, VaultCrypto.MEMLIMIT_MAX),
        )
        assertFailsWith<VaultTamperedException> {
            VaultCrypto.unwrapKey(
                wrapping,
                nonce,
                wrapped,
                VaultCrypto.slotAssociatedData(vaultId, 1, salt, 3L, VaultCrypto.MEMLIMIT_MAX),
            )
        }
        wrapping.close()
    }

    @Test
    fun aSlotCannotBeOpenedInAnotherVault() {
        val wrapping = key(11)
        val vmk = VaultCrypto.randomKey()
        val nonce = VaultCrypto.randomNonce()
        val wrapped = VaultCrypto.wrapKey(
            wrapping,
            nonce,
            vmk,
            VaultCrypto.slotAssociatedData(vaultId, 0, salt, 3L, VaultCrypto.MEMLIMIT_MAX),
        )
        val otherVault = ByteArray(VaultCrypto.VAULT_ID_BYTES) { 0x5A }
        assertFailsWith<VaultTamperedException> {
            VaultCrypto.unwrapKey(
                wrapping,
                nonce,
                wrapped,
                VaultCrypto.slotAssociatedData(otherVault, 0, salt, 3L, VaultCrypto.MEMLIMIT_MAX),
            )
        }
        wrapping.close()
    }

    @Test
    fun raisingTheArgon2idParametersInvalidatesTheSlotAssociatedData() {
        // Spec §2.2: the parameters are in the AD, which is how tampering with
        // them in an unencryptable header is detected.
        val wrapping = key(12)
        val vmk = VaultCrypto.randomKey()
        val nonce = VaultCrypto.randomNonce()
        val wrapped = VaultCrypto.wrapKey(
            wrapping,
            nonce,
            vmk,
            VaultCrypto.slotAssociatedData(vaultId, 0, salt, 3L, VaultCrypto.MEMLIMIT_MAX),
        )
        assertFailsWith<VaultTamperedException> {
            VaultCrypto.unwrapKey(
                wrapping,
                nonce,
                wrapped,
                VaultCrypto.slotAssociatedData(vaultId, 0, salt, 4L, VaultCrypto.MEMLIMIT_MAX),
            )
        }
        wrapping.close()
    }

    // ---- Associated data layout --------------------------------------------

    @Test
    fun slotAssociatedDataHasExactlyTheBytesTheSpecSays() {
        // "vault/slot/v1" || vault_id(16) || u16(i) || salt(16) || u32(ops) || u64(mem)
        val ad = VaultCrypto.slotAssociatedData(vaultId, 0x0102, salt, 3L, 67_108_864L)
        assertEquals(13 + 16 + 2 + 16 + 4 + 8, ad.size)

        val expected = "vault/slot/v1".encodeToByteArray() +
            vaultId +
            byteArrayOf(0x02, 0x01) +
            salt +
            byteArrayOf(0x03, 0x00, 0x00, 0x00) +
            byteArrayOf(0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x00)
        assertContentEquals(expected, ad)
    }

    @Test
    fun biometricSlotAssociatedDataHasExactlyTheBytesTheSpecSays() {
        val ad = VaultCrypto.biometricSlotAssociatedData(vaultId, 2)
        assertContentEquals(
            "vault/bioslot/v1".encodeToByteArray() + vaultId + byteArrayOf(0x02, 0x00),
            ad,
        )
    }

    @Test
    fun integersAreLittleEndian() {
        // Spec §0. A big-endian field anywhere is a bug, not an exception.
        assertContentEquals(byteArrayOf(0x34, 0x12), VaultCrypto.u16(0x1234))
        assertContentEquals(
            byteArrayOf(0x78, 0x56, 0x34, 0x12),
            VaultCrypto.u32(0x12345678L),
        )
        assertContentEquals(
            byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            VaultCrypto.u64(1L),
        )
        assertContentEquals(
            byteArrayOf(-1, -1, -1, -1, -1, -1, -1, 0x7F),
            VaultCrypto.u64(Long.MAX_VALUE),
        )
        assertFailsWith<IllegalArgumentException> { VaultCrypto.u16(0x10000) }
        assertFailsWith<IllegalArgumentException> { VaultCrypto.u64(-1L) }
    }

    // ---- The unlock path ---------------------------------------------------

    @Test
    fun theHardwareSecretInputContainsThePatternKey() {
        // Spec §3.2 and §3.3: pattern_key goes *inside* the Keystore input, so
        // the hardware secret is not a constant and one exfiltrated query does
        // not enable offline guessing. If this layout ever regresses to
        // domain || vault_id only, that protection is silently gone.
        val patternKey = key(0x33)
        val input = VaultCrypto.hardwareSecretInput(vaultId, patternKey)

        val domain = "com.cairn.studio/hw-secret/v1".encodeToByteArray()
        assertEquals(domain.size + 16 + 32, input.size)
        assertContentEquals(
            domain + vaultId + ByteArray(VaultCrypto.KEY_BYTES) { 0x33 },
            input,
        )

        // And it must change with the pattern, which is the whole point.
        val other = VaultCrypto.hardwareSecretInput(vaultId, key(0x44))
        assertFalse(input.contentEquals(other))
        patternKey.close()
    }

    @Test
    fun theUnlockKeyIsDeterministicAndBoundToTheVault() {
        val hw = key(0x77)
        val patternKey = key(0x33)
        val a = VaultCrypto.deriveUnlockKey(hw, vaultId, patternKey)
        val b = VaultCrypto.deriveUnlockKey(hw, vaultId, patternKey)
        a.use { x -> b.use { y -> assertContentEquals(x, y, "unlock key is not stable") } }
        assertEquals(VaultCrypto.KEY_BYTES, a.size)

        val otherVault = ByteArray(VaultCrypto.VAULT_ID_BYTES) { 0x11 }
        val c = VaultCrypto.deriveUnlockKey(hw, otherVault, patternKey)
        assertFalse(a.contentEquals(c), "the same pattern must not open another vault")

        // A different hardware secret must give a different unlock key, or the
        // device binding means nothing.
        val d = VaultCrypto.deriveUnlockKey(key(0x78), vaultId, patternKey)
        assertFalse(a.contentEquals(d))

        // N-4: a different pattern key must too, even under the same hardware
        // secret, so the pattern binds the unlock key directly.
        val e = VaultCrypto.deriveUnlockKey(hw, vaultId, key(0x34))
        assertFalse(a.contentEquals(e))

        // And it is the v2 derivation, not the v1 one.
        val v1 = VaultCrypto.keyedHash("vault/unlock/v1".encodeToByteArray() + vaultId, hw, VaultCrypto.KEY_BYTES)
        assertFalse(a.contentEquals(v1))

        listOf(a, b, c, d, e, v1, hw, patternKey).forEach { it.close() }
    }

    @Test
    fun keyedHashIsNotTheUnkeyedHash() {
        val message = "message".encodeToByteArray()
        val keyed = VaultCrypto.keyedHash(message, key(1))
        val plain = VaultCrypto.hash(message)
        assertEquals(VaultCrypto.HASH_BYTES, plain.size)
        keyed.use { assertFalse(it.contentEquals(plain)) }
        keyed.close()
    }

    @Test
    fun theUnkeyedHashIsStable() {
        // Used for the §7 anchors and the §10 backup trailer, so it must not
        // drift between runs or platforms.
        val a = VaultCrypto.hash("vault".encodeToByteArray())
        val b = VaultCrypto.hash("vault".encodeToByteArray())
        assertContentEquals(a, b)
        assertNotEquals(a.toHex(), VaultCrypto.hash("vaults".encodeToByteArray()).toHex())
    }

    // ---- The iPhone hardware secret, spec §25.1 -----------------------------

    private fun hwInput(fill: Byte) = key(fill).let { pk ->
        VaultCrypto.hardwareSecretInput(vaultId, pk).also { pk.close() }
    }

    @Test
    fun theIphoneSizesAreTheOnesTheSpecSays() {
        assertEquals(77, VaultCrypto.HW_SECRET_INPUT_BYTES)
        assertEquals(128, VaultCrypto.HW_POINT_CANDIDATES)
        assertEquals(4_096, VaultCrypto.HW_POINT_CANDIDATES_BYTES)
        assertEquals(VaultCrypto.HW_SECRET_INPUT_BYTES, hwInput(0x33).size)
    }

    @Test
    fun everyPointCandidateIsTheHashTheSpecSays() {
        val input = hwInput(0x33)
        val all = VaultCrypto.hwPointCandidates(input)
        assertEquals(VaultCrypto.HW_POINT_CANDIDATES_BYTES, all.size)
        val domain = "com.cairn.studio/hw-point-p256/v1".encodeToByteArray()
        assertEquals(33, domain.size)
        for (i in 0 until VaultCrypto.HW_POINT_CANDIDATES) {
            val expected = VaultCrypto.hash(domain + byteArrayOf(i.toByte()) + input)
            assertContentEquals(expected, all.copyOfRange(i * 32, i * 32 + 32), "candidate $i")
        }
        // All 128 differ, and none is all zeroes.
        val distinct = (0 until VaultCrypto.HW_POINT_CANDIDATES).map { all.copyOfRange(it * 32, it * 32 + 32).toHex() }.toSet()
        assertEquals(VaultCrypto.HW_POINT_CANDIDATES, distinct.size)
        assertFalse(distinct.contains("00".repeat(32)))
    }

    @Test
    fun pointCandidatesAreStableAndChangeWithThePattern() {
        val a = VaultCrypto.hwPointCandidates(hwInput(0x33))
        val b = VaultCrypto.hwPointCandidates(hwInput(0x33))
        val c = VaultCrypto.hwPointCandidates(hwInput(0x34))
        assertContentEquals(a, b)
        assertFalse(a.copyOfRange(0, 32).contentEquals(c.copyOfRange(0, 32)))
        // Each call returns its own buffer: the caller wiping one leaves the next call whole.
        VaultCrypto.wipe(a)
        assertContentEquals(ByteArray(VaultCrypto.HW_POINT_CANDIDATES_BYTES), a)
        assertContentEquals(b, VaultCrypto.hwPointCandidates(hwInput(0x33)))
    }

    @Test
    fun theHardwareSecretIsTheKeyedHashTheSpecSays() {
        val input = hwInput(0x33)
        val z = ByteArray(32) { (0x40 + it).toByte() }
        val cj = VaultCrypto.hwPointCandidates(input).copyOfRange(0, 32)
        val hw = VaultCrypto.hardwareSecretP256(z, cj, input)
        assertEquals(VaultCrypto.KEY_BYTES, hw.size)
        val domain = "com.cairn.studio/hw-secret-p256/v1".encodeToByteArray()
        assertEquals(34, domain.size)
        val expected = VaultCrypto.keyedHash(domain + cj + input, SecretBytes.of(z))
        assertTrue(hw.contentEquals(expected))
        // Not the v1 input's domain, not the point domain, and bound to each of Z, c_j and the input.
        val wrongDomain = VaultCrypto.keyedHash("com.cairn.studio/hw-point-p256/v1".encodeToByteArray() + cj + input, SecretBytes.of(z))
        assertFalse(hw.contentEquals(wrongDomain))
        val otherZ = VaultCrypto.hardwareSecretP256(z.copyOf().also { it[31] = (it[31] + 1).toByte() }, cj, input)
        val otherCj = VaultCrypto.hardwareSecretP256(z, cj.copyOf().also { it[0] = (it[0] + 1).toByte() }, input)
        val otherInput = VaultCrypto.hardwareSecretP256(z, cj, hwInput(0x34))
        listOf(otherZ, otherCj, otherInput).forEach { assertFalse(hw.contentEquals(it)) }
        listOf(hw, expected, wrongDomain, otherZ, otherCj, otherInput).forEach { it.close() }
    }

    @Test
    fun theIphoneFunctionsLeaveTheCallersArraysAsTheyWere() {
        // The caller (IosEnclaveHardwareSecret) owns and wipes them; these functions neither keep nor change them.
        val input = hwInput(0x33)
        val inputCopy = input.copyOf()
        val all = VaultCrypto.hwPointCandidates(input)
        assertContentEquals(inputCopy, input)
        val z = ByteArray(32) { 7 }
        val cj = all.copyOfRange(32, 64)
        val cjCopy = cj.copyOf()
        VaultCrypto.hardwareSecretP256(z, cj, input).close()
        assertContentEquals(ByteArray(32) { 7 }, z)
        assertContentEquals(cjCopy, cj)
        assertContentEquals(inputCopy, input)
        // Closing the result wipes it.
        val backing = VaultCrypto.hardwareSecretP256(z, cj, input)
        backing.close()
        assertTrue(backing.isClosed)
    }

    @Test
    fun theIphoneFunctionsRefuseWrongSizesWithoutShowingTheBytes() {
        val input = hwInput(0x33)
        val z = ByteArray(32) { 0x5A }
        val cj = ByteArray(32) { 0x6B }
        val failures = listOf(
            assertFailsWith<IllegalArgumentException> { VaultCrypto.hwPointCandidates(input.copyOf(76)) },
            assertFailsWith<IllegalArgumentException> { VaultCrypto.hwPointCandidates(input + byteArrayOf(0)) },
            assertFailsWith<IllegalArgumentException> { VaultCrypto.hardwareSecretP256(z.copyOf(31), cj, input) },
            assertFailsWith<IllegalArgumentException> { VaultCrypto.hardwareSecretP256(z, cj.copyOf(33), input) },
            assertFailsWith<IllegalArgumentException> { VaultCrypto.hardwareSecretP256(z, cj, input.copyOf(78)) },
        )
        for (e in failures) {
            val message = e.message.orEmpty().lowercase()
            assertFalse(message.contains("5a5a") || message.contains("6b6b") || message.contains(input.toHex().substring(58, 70)))
        }
    }

    // ---- Argon2id bounds ---------------------------------------------------

    @Test
    fun argon2idParametersOutsideTheFormatBoundsAreRefused() {
        val password = "123456".encodeToByteArray()

        // Spec §2.1: checked *before* any allocation, because an unbounded
        // memlimit in a hostile header is an out-of-memory kill on sight.
        assertFailsWith<IllegalArgumentException>("memlimit above the ceiling") {
            VaultCrypto.deriveKeyFromPassword(password, salt, 3L, VaultCrypto.MEMLIMIT_MAX + 1)
        }
        assertFailsWith<IllegalArgumentException>("memlimit below the floor") {
            VaultCrypto.deriveKeyFromPassword(password, salt, 3L, VaultCrypto.MEMLIMIT_MIN - 1)
        }
        assertFailsWith<IllegalArgumentException>("4 GiB memlimit") {
            VaultCrypto.deriveKeyFromPassword(password, salt, 3L, 4L * 1024 * 1024 * 1024)
        }
        assertFailsWith<IllegalArgumentException>("opslimit below the floor") {
            VaultCrypto.deriveKeyFromPassword(password, salt, 1L, VaultCrypto.MEMLIMIT_MIN)
        }
        // And an unbounded opslimit is a hang, so it has a ceiling too.
        assertFailsWith<IllegalArgumentException>("opslimit above the ceiling") {
            VaultCrypto.deriveKeyFromPassword(password, salt, VaultCrypto.OPSLIMIT_MAX + 1, VaultCrypto.MEMLIMIT_MIN)
        }
        assertFailsWith<IllegalArgumentException>("u32 maximum opslimit") {
            VaultCrypto.deriveKeyFromPassword(password, salt, 0xFFFF_FFFFL, VaultCrypto.MEMLIMIT_MIN)
        }
        assertEquals(64L, VaultCrypto.OPSLIMIT_MAX)
        assertEquals(VaultCrypto.OPSLIMIT_MAX, Argon2idParameters.MAX_OPSLIMIT, "calibration's clamp is the format ceiling")
        assertFailsWith<IllegalArgumentException>("short salt") {
            VaultCrypto.deriveKeyFromPassword(password, ByteArray(8), 3L, VaultCrypto.MEMLIMIT_MIN)
        }
    }

    @Test
    fun argon2idVariesWithPasswordAndSalt() {
        // Cheap parameters: this is about the plumbing, not the cost. The
        // 19 MiB floor is a format rule for real vaults, enforced by
        // deriveKeyFromPassword and tested above.
        fun derive(password: String, s: ByteArray) =
            VaultCrypto.argon2idUnbounded(
                password.encodeToByteArray(), s, 2L, 8192L, VaultCrypto.KEY_BYTES,
            )

        val a = derive("012345", salt)
        val again = derive("012345", salt)
        val otherPassword = derive("543210", salt)
        val otherSalt = derive("012345", ByteArray(VaultCrypto.SALT_BYTES) { 9 })

        assertTrue(a.contentEquals(again), "Argon2id must be deterministic")
        assertFalse(a.contentEquals(otherPassword), "must vary with the password")
        assertFalse(a.contentEquals(otherSalt), "must vary with the salt")
        assertEquals(VaultCrypto.KEY_BYTES, a.size)

        listOf(a, again, otherPassword, otherSalt).forEach { it.close() }
    }

    // ---- Constant-time compare ---------------------------------------------

    @Test
    fun constantTimeEqualsBehavesLikeEquality() {
        assertTrue(VaultCrypto.constantTimeEquals(ByteArray(0), ByteArray(0)))
        assertTrue(VaultCrypto.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3)))
        assertFalse(VaultCrypto.constantTimeEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 4)))
        assertFalse(VaultCrypto.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2, 3)))
    }

    // ---- SHA-256, for the BIP-39 checksum only ------------------------------

    /** FIPS 180-2 Appendix B.1 ("abc") and the well-known empty-input digest. */
    @Test
    fun sha256MatchesTheStandardVectors() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            VaultCrypto.sha256("abc".encodeToByteArray()).toHex(),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            VaultCrypto.sha256(ByteArray(0)).toHex(),
        )
    }
}
