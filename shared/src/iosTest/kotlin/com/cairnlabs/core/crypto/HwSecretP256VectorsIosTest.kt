package com.cairnlabs.core.crypto

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.posix.getenv
import platform.posix.memcpy
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * `testvectors/hw-secret-p256.json` (spec §25.5) against the iPhone's libsodium, on the simulator: the same checks
 * as [HwSecretP256VectorsTest] makes on the PC.
 */
@OptIn(ExperimentalForeignApi::class)
class HwSecretP256VectorsIosTest {

    private val vectors by lazy {
        val root = requireNotNull(getenv("VAULT_TESTVECTORS")?.toKString()) { "VAULT_TESTVECTORS is not set" }
        val data = requireNotNull(NSData.dataWithContentsOfFile("$root/hw-secret-p256.json")) { "missing hw-secret-p256.json" }
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        HwSecretP256Vectors(bytes.decodeToString())
    }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun theFileHasWhatTheSpecAsks() = vectors.checkHeader()

    @Test
    fun everyInputIsTheAndroidLayout() = vectors.checkInputs()

    @Test
    fun everyCandidateUpToJAndTheLastOneMatch() = vectors.checkCandidates()

    @Test
    fun everyHardwareSecretMatches() = vectors.checkHardwareSecrets()

    @Test
    fun theMirrorPointGivesTheSameZ() = vectors.checkMirror()
}
