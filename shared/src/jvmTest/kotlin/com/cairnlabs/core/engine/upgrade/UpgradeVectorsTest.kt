package com.cairnlabs.core.engine.upgrade

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.MemoryFileSystem
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P14.7b: every frozen v1 backup vector restores into a v2 vault holding
 * every expected item and thumbnail (spec v2 §19: a v2 app reads v1 backups
 * for ever).
 */
class UpgradeVectorsTest {

    private val root = File(System.getProperty("vault.testvectors")!!)

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun restoresWhole(folder: String, phrase: String, items: Int) {
        val dir = if (folder.isEmpty()) root else File(root, folder)
        val expected = File(dir, "expected").listFiles()!!.filter { it.name != "manifest.json" }
        val (thumbs, contents) = expected.partition { it.name.endsWith(".thumb.bin") }
        RecoveryPhrase.parse(phrase).use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromV1Backup(
                MemorySource(File(dir, "sample.vault").readBytes()), p, TestVaultsV2.pin, TestVaultsV2.hardware,
                Argon2idParameters.FLOOR, allowPartial = false, leaveOut = emptySet(), onProgress = { _, _ -> }, enforceArgon2idFloor = false,
            ).vault.use { v ->
                assertEquals(items, v.manifest.items.size, folder)
                val restored = v.manifest.items.map { TestVaultsV2.readAll(v, it).toList() }
                for (f in contents) assertTrue(f.readBytes().toList() in restored, "$folder: ${f.name}")
                val restoredThumbs = v.manifest.items.map { v.readThumbnail(it.id).toList() }
                for (f in thumbs) assertTrue(f.readBytes().toList() in restoredThumbs, "$folder: ${f.name}")
            }
        }
    }

    @Test
    fun theSchema1VectorRestoresAsV2() = restoresWhole("", "always garage good situate never caution oyster weekend unfair female race place", 3)

    @Test
    fun theRecordingVectorRestoresAsV2() = restoresWhole("schema2", "aim club zoo gain cargo sort swing roof tomato book unfair tank", 2)

    @Test
    fun theNotesVectorRestoresAsV2() = restoresWhole("schema3", "giraffe tip equip reunion rubber curious sport scheme swift true tennis wait", 2)

    @Test
    fun theFilesVectorRestoresAsV2() = restoresWhole("schema4", "midnight rifle rocket jar lend chat idea cycle hidden crouch song cat", 2)
}
