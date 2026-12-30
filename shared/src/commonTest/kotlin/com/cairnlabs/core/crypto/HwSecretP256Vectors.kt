package com.cairnlabs.core.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The checks of `testvectors/hw-secret-p256.json` (spec §25.5), made by `tools/hwvectors/make_hw_secret_p256.py`.
 * Run on the PC by [HwSecretP256VectorsTest] and on the iPhone simulator by `HwSecretP256VectorsIosTest`, each
 * reading the file its own way.
 *
 * The app does no curve maths, so `Z` comes from the file; what is checked is everything [VaultCrypto] makes:
 * every candidate up to `j`, the last one, `c_j` and `hardware_secret`. Which candidates are valid points is checked
 * by the Swift package's tests against CryptoKit (and by the program's own self-test).
 */
internal class HwSecretP256Vectors(json: String) {

    private val doc: JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.hexOf(name: String) = hex(str(name))

    val cases: List<JsonObject> = doc.getValue("cases").jsonArray.map { it.jsonObject }

    fun checkHeader() {
        assertEquals("P-256", doc.str("curve"))
        assertEquals("com.cairn.studio/hw-secret/v1", doc.str("input_domain"))
        assertEquals("com.cairn.studio/hw-point-p256/v1", doc.str("point_domain"))
        assertEquals("com.cairn.studio/hw-secret-p256/v1", doc.str("secret_domain"))
        assertEquals(VaultCrypto.HW_POINT_CANDIDATES, doc.getValue("candidate_count").jsonPrimitive.int)
        assertEquals(32, doc.hexOf("private_key_d").size)
        assertTrue(cases.size >= 6, "at least 6 inputs")
        assertTrue(cases.count { it.getValue("j").jsonPrimitive.int >= 4 } >= 2, "at least two inputs whose j >= 4")
    }

    /** The input is the 77 bytes [VaultCrypto.hardwareSecretInput] makes from the case's vault_id and pattern_key. */
    fun checkInputs() {
        for (case in cases) {
            val made = SecretBytes.of(case.hexOf("pattern_key")).closing { pk ->
                VaultCrypto.hardwareSecretInput(case.hexOf("vault_id"), pk)
            }
            assertContentEquals(case.hexOf("input"), made, "input of seed ${case.str("seed")}")
        }
    }

    fun checkCandidates() {
        for (case in cases) {
            val seed = case.str("seed")
            val j = case.getValue("j").jsonPrimitive.int
            val all = VaultCrypto.hwPointCandidates(case.hexOf("input"))
            try {
                assertEquals(VaultCrypto.HW_POINT_CANDIDATES_BYTES, all.size)
                val listed = case.getValue("candidates").jsonArray.map { it.jsonObject }
                assertEquals(j + 1, listed.size, "seed $seed lists every candidate up to j")
                listed.forEachIndexed { i, c ->
                    assertEquals(i, c.getValue("i").jsonPrimitive.int)
                    assertEquals(i == j, c.getValue("valid").jsonPrimitive.boolean, "seed $seed candidate $i")
                    assertContentEquals(c.hexOf("c"), all.copyOfRange(i * 32, i * 32 + 32), "seed $seed candidate $i")
                }
                assertContentEquals(case.hexOf("c_j"), all.copyOfRange(j * 32, j * 32 + 32), "seed $seed c_j")
                assertContentEquals(case.hexOf("c_127"), all.copyOfRange(127 * 32, 128 * 32), "seed $seed c_127")
            } finally {
                VaultCrypto.wipe(all)
            }
        }
    }

    fun checkHardwareSecrets() {
        for (case in cases) {
            val hw = VaultCrypto.hardwareSecretP256(case.hexOf("z"), case.hexOf("c_j"), case.hexOf("input"))
            hw.closing {
                it.use { bytes -> assertContentEquals(case.hexOf("hardware_secret"), bytes, "seed ${case.str("seed")}") }
            }
        }
    }

    /** The mirror point (0x03) gives the same Z as the case it mirrors, so the same hardware_secret. */
    fun checkMirror() {
        val mirror = doc.getValue("mirror").jsonObject
        val case = cases.single { it.str("seed") == mirror.str("seed") }
        assertEquals("02" + case.str("c_j"), mirror.str("compressed_02"))
        assertEquals("03" + case.str("c_j"), mirror.str("compressed_03"))
        assertEquals(case.str("z"), mirror.str("z"))
    }
}
