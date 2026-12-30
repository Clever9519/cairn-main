package com.cairnlabs.core.session

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.backup.auto.NoStore
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.adoptDecoy
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.exportBackup
import com.cairnlabs.core.engine.v2.isDecoyForBackup
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.restoreFromBackup
import com.cairnlabs.core.engine.v2.restoreFromSet
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.engine.v2.settleAreasHeld
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-29: a main vault may be treated as a decoy ([isSurelyMain]'s price), **the opposite never happens**: a
 * decoy is never taken for the main vault, also when an index is missing or can't be opened. On real vaults: the owner's, its
 * decoy, that one's own decoy, and the decoy by its duress PIN; before and after its areas are counted.
 */
class DecoyIsNeverMainTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val mainPin = TestVaultsV2.pin
    private val decoyPin = TestVaultsV2.otherPin
    private val deepPin = "9999".encodeToByteArray()
    private val duressPin = "4646".encodeToByteArray()

    private fun words(area: String): RecoveryPhrase = when (area) {
        "main" -> TestVaultsV2.phrase()
        "decoy" -> TestVaultsV2.otherPhrase()
        else -> RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })
    }

    private val pins = mapOf("main" to mainPin, "decoy" to decoyPin, "deep" to deepPin)
    private val decoys = mapOf("own PIN" to decoyPin, "duress" to duressPin, "decoy's decoy" to deepPin)

    private class Phone(val fs: MemoryFileSystem, val areas: Map<String, Int>)

    private fun UnlockedVaultV2.add() = addItem(TestVaultsV2.photo(), TestVaultsV2.source(TestVaultsV2.content(4_000)), null)

    private val made: Phone by lazy {
        val fs = MemoryFileSystem()
        val areas = LinkedHashMap<String, Int>()
        TestVaultsV2.create(fs).use { v ->
            v.add()
            areas["main"] = v.area
            areas["decoy"] = words("decoy").use { v.setUpDecoy(decoyPin, it, hardware) }
            v.setDuressSecret(duressPin, hardware)
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            v.add()
            areas["deep"] = words("deep").use { v.setUpDecoy(deepPin, it, hardware) }
        }
        TestVaultsV2.open(fs, deepPin).use { it.add() }
        Phone(fs, areas)
    }

    /** What was taken for the main vault though it is a decoy, for one message with all of them. */
    private val wrong = mutableListOf<String>()
    private var opened = 0

    private fun look(v: UnlockedVaultV2, where: String) {
        if (v.isSurelyMain) wrong += "$where, before the count"
        v.settleAreasHeld()
        if (v.isSurelyMain) wrong += "$where, held ${v.areasHeld}, syncs ${v.activeSync != null}"
        v.settleAreasHeld(changed = true)
        if (v.isSurelyMain) wrong += "$where, counted again"
    }

    /** Every decoy of [fs] that still opens, by each way in. */
    private fun lookAtDecoys(fs: MemoryFileSystem, where: String) {
        for ((way, pin) in decoys) {
            val v = runCatching { TestVaultsV2.open(fs.copy(), pin) }.getOrNull() ?: continue
            opened++
            v.use { look(it, "$where, $way") }
        }
    }

    private fun MemoryFileSystem.index(edit: (ByteArray) -> ByteArray) = writeDurably(INDEX, edit(readBytes(INDEX)))

    /** What can happen to the index file: a record of one or more areas, or the whole file. */
    private fun damages(phone: Phone): Map<String, (MemoryFileSystem) -> Unit> = buildMap {
        fun records(vararg names: String, spoil: (ByteArray, Int, Int) -> Unit): (MemoryFileSystem) -> Unit = { fs ->
            fs.index { bytes ->
                val length = IndexFileV2.parse(bytes).recordLength
                for (n in names) spoil(bytes, IndexFileV2.HEADER_BYTES + phone.areas.getValue(n) * length, length)
                bytes
            }
        }
        val flipped = { b: ByteArray, at: Int, _: Int -> for (i in 0 until 200) b[at + i] = (b[at + i].toInt() xor 0x55).toByte() }
        val gone = { b: ByteArray, at: Int, n: Int -> b.fill(0, at, at + n) }
        put("whole") {}
        for (one in listOf("main", "decoy", "deep")) {
            put("the record of $one damaged", records(one, spoil = flipped))
            put("the record of $one gone", records(one, spoil = gone))
        }
        put("main and decoy damaged", records("main", "decoy", spoil = flipped))
        put("main and deep damaged", records("main", "deep", spoil = flipped))
        put("decoy and deep damaged", records("decoy", "deep", spoil = flipped))
        put("all damaged", records("main", "decoy", "deep", spoil = flipped))
        put("the file missing") { it.delete(INDEX) }
        put("the file empty") { fs -> fs.index { ByteArray(0) } }
        put("the file cut short by a byte") { fs -> fs.index { it.copyOf(it.size - 1) } }
        put("the file cut short by a record") { fs -> fs.index { it.copyOf(it.size - IndexFileV2.parse(it).recordLength) } }
        put("the file of an unknown version") { fs -> fs.index { b -> b.also { it[4] = 99 } } }
        put("the file of version 0") { fs -> fs.index { b -> b.also { it[4] = 0 } } }
        // The owner's index put in the decoy's place: sealed for its own area and keys, it opens for no other.
        put("the main vault's record copied over the decoys'") { fs ->
            fs.index { bytes ->
                val length = IndexFileV2.parse(bytes).recordLength
                val main = IndexFileV2.parse(bytes).record(phone.areas.getValue("main"))
                for (n in listOf("decoy", "deep")) main.copyInto(bytes, IndexFileV2.HEADER_BYTES + phone.areas.getValue(n) * length)
                bytes
            }
        }
    }

    /**
     * Repairs [area] with its words, as "Forgot PIN" does; whether it could. Then the most a session may add: a backup
     * reminder, which makes the area look less rebuilt.
     */
    private fun repair(fs: MemoryFileSystem, area: String, where: String): Boolean {
        val r = words(area).use { p -> runCatching { VaultStoreV2(fs).repairWithPhrase(p, pins.getValue(area), hardware, now = 1, dropUnreadable = true) }.getOrNull() } ?: return false
        r.vault.use { v ->
            if (area != "main") look(v, "$where, in the session of its repair")
            BackupReminder.turnOnByDefault(v)
            if (area != "main") look(v, "$where, in the session of its repair, with a reminder")
        }
        return true
    }

    private fun checkAll(phone: Phone, where: String) {
        for ((damage, spoil) in damages(phone)) {
            val broken = phone.fs.copy().also(spoil)
            lookAtDecoys(broken, "$where, $damage")
            for (repairs in listOf(listOf("decoy"), listOf("deep"), listOf("main"), listOf("decoy", "deep"), listOf("main", "decoy", "deep"), listOf("deep", "decoy", "main"))) {
                val fs = broken.copy()
                val name = "$where, $damage, repaired $repairs"
                if (repairs.count { repair(fs, it, name) } == 0) continue
                lookAtDecoys(fs, name)
                // The owner takes the decoy back, as the session after a lost index offers.
                if ("main" in repairs) {
                    TestVaultsV2.open(fs).use { v -> if (v.manifest.children.isEmpty()) runCatching { v.adoptDecoy(decoyPin, hardware) } }
                    lookAtDecoys(fs, "$name, taken back")
                }
                if ("decoy" in repairs) {
                    runCatching { TestVaultsV2.open(fs, decoyPin) }.getOrNull()?.use { v ->
                        if (v.manifest.children.isEmpty()) runCatching { v.adoptDecoy(deepPin, hardware) }
                        look(v, "$name, its own decoy taken back")
                    }
                    lookAtDecoys(fs, "$name, all taken back")
                }
            }
        }
    }

    @Test
    fun whateverHappensToTheIndexAndHoweverItIsRepaired() {
        checkAll(made, "as set up")
        assertEquals(emptyList(), wrong)
        assertTrue(opened > 200, "decoys really opened: $opened")
    }

    /** Whoever let a decoy into a Drive set (an uncounted one is not refused by the engine): it syncs, and is still a decoy. */
    @Test
    fun alsoWhenADecoyCarriesASyncSet() {
        val set = ObjectId.of(ByteArray(16) { 7 })
        for (who in listOf(listOf("decoy"), listOf("deep"), listOf("main", "decoy", "deep"))) {
            val fs = made.fs.copy()
            for (area in who) {
                TestVaultsV2.open(fs, pins.getValue(area)).use { v ->
                    v.attachToSet(NoStore, set, { 1_765_000_000_000L })
                    assertNotNull(v.activeSync, "$who: the case is real")
                    if (area != "main") look(v, "$who joined a set, the session of it")
                }
            }
            for ((damage, spoil) in damages(made).filterKeys { it in listOf("whole", "the record of main damaged", "the record of deep damaged", "the record of deep gone", "main and deep damaged") }) {
                val broken = fs.copy().also(spoil)
                lookAtDecoys(broken, "$who joined a set, $damage")
                repair(broken, "decoy", "$who joined a set, $damage, repaired")
                lookAtDecoys(broken, "$who joined a set, $damage, repaired")
            }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun aDuressUnlockOfASyncedVaultAndItsEraseToTheEnd() {
        val fs = made.fs.copy()
        TestVaultsV2.open(fs).use { it.attachToSet(NoStore, ObjectId.of(ByteArray(16) { 7 }), { 1_765_000_000_000L }) }
        TestVaultsV2.open(fs, duressPin).use { v ->
            assertNull(v.activeSync, "the owner's set is not the decoy's")
            look(v, "duress unlock of a synced vault")
            v.continueDuressErase()
            look(v, "the erase begun")
            v.eraseList()
        }.run(fs)
        lookAtDecoys(fs, "the erase done")
        TestVaultsV2.open(fs, decoyPin).close()
        lookAtDecoys(fs, "the erase done and spent")
        fs.index { b -> b.also { for (i in 0 until 200) it[IndexFileV2.HEADER_BYTES + made.areas.getValue("decoy") * IndexFileV2.parse(b).recordLength + i] = 0 } }
        assertTrue(repair(fs, "decoy", "the survivor repaired without its index"))
        lookAtDecoys(fs, "the survivor repaired without its index")
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun aDecoyRemovedAndSetUpAgain() {
        val fs = made.fs.copy()
        TestVaultsV2.open(fs).use { v -> v.deleteDecoy() }
        for ((way, pin) in decoys) assertTrue(runCatching { TestVaultsV2.open(fs, pin) }.isFailure, "$way: gone")
        val areas = LinkedHashMap<String, Int>()
        TestVaultsV2.open(fs).use { v ->
            areas["main"] = v.area
            areas["decoy"] = words("decoy").use { v.setUpDecoy(decoyPin, it, hardware) }
            v.setDuressSecret(duressPin, hardware)
        }
        lookAtDecoys(fs, "set up again, without a decoy of its own")
        TestVaultsV2.open(fs, decoyPin).use { v ->
            repeat(2) {
                areas["deep"] = words("deep").use { v.setUpDecoy(deepPin, it, hardware) }
                look(v, "its own decoy set up")
                if (it == 0) {
                    v.deleteDecoy()
                    look(v, "its own decoy removed")
                }
            }
        }
        val again = Phone(fs, areas)
        for ((damage, spoil) in damages(again)) lookAtDecoys(fs.copy().also(spoil), "set up again, $damage")
        for (damage in listOf("the record of decoy damaged", "all damaged", "the file missing")) {
            val broken = fs.copy().also(damages(again).getValue(damage))
            for (area in listOf("main", "decoy", "deep")) repair(broken, area, "set up again, $damage")
            lookAtDecoys(broken, "set up again, $damage, repaired")
        }
        assertEquals(emptyList(), wrong)
    }

    /**
     * A backup made in a decoy restores, on a phone with no vault, as that phone's first vault: the only one there, so it is the
     * main one, once counted. It brings no set and no area, and a decoy set up below it is a decoy.
     */
    @Test
    fun aRestoredBackup() {
        for ((way, pin) in decoys) for (fromSet in listOf(false, true)) {
            if (fromSet && way == "duress") continue // the engine makes it no set at all
            val where = "$way restored, from a set: $fromSet"
            val old = made.fs.copy()
            val phone = MemoryFileSystem()
            val phrase = words(if (way == "decoy's decoy") "deep" else "decoy")
            val v = TestVaultsV2.open(old, pin).use { d ->
                if (!d.isDecoyForBackup) d.attachToSet(NoStore, ObjectId.of(ByteArray(16) { 7 }), { 1_765_000_000_000L })
                if (fromSet) {
                    val bundle = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(d)
                    val folder = "sets/" + BackupSetV1.folderName(bundle.setId)
                    val sets = MemoryFileSystem()
                    sets.createDirectories(folder)
                    sets.writeDurably("$folder/${BackupSetV1.HEAD}", bundle.head)
                    for (p in bundle.pieces) sets.writeDurably("$folder/${p.name}", old.readBytes((if (p.name.endsWith(".thumb")) "vault/thumbs/" else "vault/files/") + p.name))
                    phrase.use { VaultStoreV2(phone).restoreFromSet(FolderSetSource(sets, folder), it, mainPin, hardware, TestVaultsV2.PARAMETERS).vault }
                } else {
                    val file = MemorySink().also { d.exportBackup(it, createdAt = 77) }.toByteArray()
                    phrase.use { VaultStoreV2(phone).restoreFromBackup(MemorySource(file), it, mainPin, hardware, TestVaultsV2.PARAMETERS) }
                }
            }
            v.use {
                assertNull(it.manifest.sync, "$where: no set comes with it")
                assertFalse(it.isSurelyMain, "$where: not counted yet")
                it.settleAreasHeld()
                assertTrue(it.isSurelyMain, "$where: the only vault of this phone")
                words("main").use { p -> it.setUpDecoy(decoyPin, p, hardware) }
                it.setDuressSecret(duressPin, hardware)
            }
            lookAtDecoys(phone, "$where, its new decoy")
        }
        assertEquals(emptyList(), wrong)
    }

    private companion object {
        const val INDEX = "vault/index"
    }
}
