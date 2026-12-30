package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * §27.7: a device's `words` record (§26.4 kind 6) naming one text shard, from one seed
 * (`testvectors/smart-text/words-record.bin`). Run with `VAULT_REGENERATE_VECTORS=1` to write it.
 */
class SyncWordsVectorTest {
    private val file = File(File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")), "smart-text/words-record.bin")

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Made(val record: ByteArray, val vmk: SecretBytes, val vaultId: ByteArray, val device: ObjectId, val shard: SmartShard)

    private fun make(): Made {
        val s = SyncVectors.Stream(SEED, 1024)
        val vmk = SecretBytes.adopt(s.next(32))
        val vaultId = s.next(16)
        val device = ObjectId.of(s.next(16))
        val shard = SmartShard(ObjectId.of(s.next(16)), ObjectId.of(s.next(16)), SmartShard.KIND_TEXT, "pp-ocrv6-small-int8-r1", 0, 2, 65_664)
        val key = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.SYNC)
        try {
            return Made(DeviceRecordV1.sealWords(SmartState(listOf(shard), textOn = true), key, vaultId, 0, device, 3, s::next), vmk, vaultId, device, shard)
        } finally {
            key.close()
        }
    }

    @Test
    fun theRecordMatchesTheVector() {
        val made = make()
        if (System.getenv("VAULT_REGENERATE_VECTORS") == "1") file.writeBytes(made.record)
        assertContentEquals(file.readBytes(), made.record)
    }

    @Test
    fun theVectorOpens() {
        val made = make()
        val key = VaultCrypto.deriveSubKey(made.vmk, VaultCrypto.SubKey.SYNC)
        try {
            val bytes = file.readBytes()
            assertEquals(DeviceRecordV1.WORDS, bytes[3].toInt())
            assertEquals(1, bytes[4].toInt(), "record_version 1")
            val (n, state) = DeviceRecordV1.openWords(bytes, key, made.vaultId, 0, made.device)
            assertEquals(3L, n)
            assertTrue(state.textOn)
            assertEquals(listOf(made.shard), state.shards)
        } finally {
            key.close()
        }
    }

    private companion object {
        const val SEED = "\u0068\u0069\u0064\u0065\u006f\u0075\u0074\u002f\u0073\u006d\u0061\u0072\u0074\u002d\u0074\u0065\u0078\u0074\u002f\u0077\u006f\u0072\u0064\u0073\u002f\u0076\u0031\u002f\u0073\u0065\u0065\u0064"
    }
}
