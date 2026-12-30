package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The app's tests' vault (P14.7): a v2 vault behind the same names the app
 * tests used with v1's `TestVaults`, so they read as before. Opened with
 * [pattern]; the engine tests use [TestVaultsV2] and its PINs.
 */
internal object AppVaults {
    val PARAMETERS = Argon2idParameters.FLOOR

    val pattern = byteArrayOf(0, 1, 2, 5, 8, 7)
    val wrongPattern = byteArrayOf(0, 1, 2, 5, 8, 6)
    val hardware = FakeHardwareSecret()

    fun phrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 7 + 1).toByte() })
    fun wrongPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 7 + 2).toByte() })

    fun create(fs: VaultFileSystem): UnlockedVaultV2 =
        phrase().use { VaultStoreV2(fs).create(pattern, it, hardware, PARAMETERS, PARAMETERS) }

    fun open(fs: VaultFileSystem): UnlockedVaultV2 = VaultStoreV2(fs).unlock(pattern, hardware)

    fun photo(addedAt: Long = 1_700_000_000_000) =
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1_600_000_000_000, addedAt = addedAt, width = 4000, height = 3000)

    /** [size] bytes of a recognisable pattern, streamed in uneven reads. */
    fun content(size: Int, seed: Int = 1): ByteArray = ByteArray(size) { ((it * 31 + seed) % 251).toByte() }

    fun source(bytes: ByteArray): ByteSource = TestVaultsV2.source(bytes)

    fun readAll(vault: UnlockedVaultV2, item: ItemV2): ByteArray = TestVaultsV2.readAll(vault, item)
}
