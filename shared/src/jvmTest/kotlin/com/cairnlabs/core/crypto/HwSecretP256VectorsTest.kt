package com.cairnlabs.core.crypto

import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * `testvectors/hw-secret-p256.json` (spec §25.5) against the desktop libsodium. The checks are in
 * [HwSecretP256Vectors]; `HwSecretP256VectorsIosTest` makes the same ones on the iPhone simulator.
 * The file is made by `python -I tools/hwvectors/make_hw_secret_p256.py`; `--check` compares it.
 */
class HwSecretP256VectorsTest {

    private val vectors by lazy {
        val dir = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        HwSecretP256Vectors(File(dir, "hw-secret-p256.json").readText(Charsets.UTF_8))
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
