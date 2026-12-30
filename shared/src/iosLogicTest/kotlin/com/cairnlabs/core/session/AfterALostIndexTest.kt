package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultAlreadyExistsException
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.v2.NoFreeAreaException
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.exportBackup
import com.cairnlabs.core.engine.v2.finishDecoyStates
import com.cairnlabs.core.engine.v2.removeDuressSecret
import com.cairnlabs.core.engine.v2.repairWithPhrase
import com.cairnlabs.core.engine.v2.restoreFromBackup
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-29 ("Find it"): after an index was lost and the vaults were repaired with their words, "Set up a decoy" never
 * writes over an area that still holds a vault, and no erase or delete reaches a vault its owner didn't mean. With nothing taken
 * back, which the iPhone does not offer ([com.cairnlabs.core.AppHost.findsLostDecoy]). On real vaults: the owner's, its decoy,
 * and that one's own decoy; every repair, in both orders.
 *
 * "Still holds a vault" is asked the hardest way: on a copy of the phone, its 12 words bring it back with its photo.
 */
class AfterALostIndexTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val pins = mapOf("main" to TestVaultsV2.pin, "decoy" to TestVaultsV2.otherPin, "deep" to "9999".encodeToByteArray(), "new" to "5151".encodeToByteArray())
    private val duressPin = "4646".encodeToByteArray()

    private fun words(who: String): RecoveryPhrase = RecoveryPhrase.fromEntropy(
        when (who) {
            "main" -> ByteArray(16) { (it * 7 + 1).toByte() }
            "decoy" -> ByteArray(16) { (it * 5 + 3).toByte() }
            "deep" -> ByteArray(16) { (it * 3 + 9).toByte() }
            else -> ByteArray(16) { (it * 11 + 2).toByte() }
        },
    )

    private fun photo(who: String) = TestVaultsV2.content(3_000, seed = who.length * 7 + who.first().code)

    private fun UnlockedVaultV2.keeps(who: String) = addItem(TestVaultsV2.photo(), TestVaultsV2.source(photo(who)), null)

    private class Phone(val fs: MemoryFileSystem, val areas: Map<String, Int>, val duress: Boolean) {
        val vaults get() = areas.keys
    }

    private fun phone(deep: Boolean, duress: Boolean): Phone {
        val fs = MemoryFileSystem()
        val areas = LinkedHashMap<String, Int>()
        TestVaultsV2.create(fs).use { v ->
            v.keeps("main")
            areas["main"] = v.area
            areas["decoy"] = words("decoy").use { v.setUpDecoy(pins.getValue("decoy"), it, hardware) }
            if (duress) v.setDuressSecret(duressPin, hardware)
        }
        TestVaultsV2.open(fs, pins.getValue("decoy")).use { v ->
            v.keeps("decoy")
            if (deep) areas["deep"] = words("deep").use { v.setUpDecoy(pins.getValue("deep"), it, hardware) }
        }
        if (deep) TestVaultsV2.open(fs, pins.getValue("deep")).use { it.keeps("deep") }
        return Phone(fs, areas, duress)
    }

    /** With and without a decoy's decoy, and a duress PIN set before the loss. */
    private val phones by lazy { listOf(phone(deep = false, duress = true), phone(deep = true, duress = true), phone(deep = true, duress = false)) }

    private fun losses(p: Phone): Map<String, (MemoryFileSystem) -> Unit> = buildMap {
        put("the file missing") { it.delete(INDEX) }
        fun damaged(vararg who: String): (MemoryFileSystem) -> Unit = { fs ->
            val b = fs.readBytes(INDEX)
            val length = IndexFileV2.parse(b).recordLength
            for (w in who) for (i in 0 until 200) (IndexFileV2.HEADER_BYTES + p.areas.getValue(w) * length + i).let { b[it] = (b[it].toInt() xor 0x55).toByte() }
            fs.writeDurably(INDEX, b)
        }
        if (!p.duress) put("all damaged", damaged(*p.vaults.toTypedArray()))
        for (w in p.vaults) put("$w's damaged", damaged(w))
    }

    /** One or both, in both orders; where only one vault's part was lost, that one alone. */
    private fun orders(p: Phone, loss: String): List<List<String>> {
        if (loss.endsWith("'s damaged")) return listOf(listOf(loss.substringBefore("'s damaged")))
        val two = listOf(listOf("main"), listOf("decoy"), listOf("main", "decoy"), listOf("decoy", "main"))
        return if ("deep" in p.vaults) two + listOf(listOf("deep"), listOf("main", "decoy", "deep"), listOf("deep", "decoy", "main")) else two
    }

    private fun repair(fs: MemoryFileSystem, who: String): Boolean =
        words(who).use { runCatching { VaultStoreV2(fs).repairWithPhrase(it, pins.getValue(who), hardware, now = 1).vault.close() }.isSuccess }

    /** The vaults [fs] still holds: each comes back with its 12 words, and with its photo as it was. */
    private fun held(fs: MemoryFileSystem, among: Collection<String> = pins.keys): Set<String> = among.filterTo(LinkedHashSet()) { who ->
        val copy = fs.copy()
        words(who).use { w ->
            runCatching {
                VaultStoreV2(copy).repairWithPhrase(w, pins.getValue(who), hardware, now = 1, dropUnreadable = true).vault.use { v ->
                    v.manifest.items.any { TestVaultsV2.readAll(v, it).contentEquals(photo(who)) }
                }
            }.getOrDefault(false)
        }
    }

    private val wrong = mutableListOf<String>()
    private var tried = 0
    private var done = 0

    private class After(val phone: Phone, val fs: MemoryFileSystem, val name: String)

    /** Each phone after each loss and each repair; the repairs themselves are looked at too. */
    private fun everyRepair(look: (After) -> Unit) {
        for (p in phones) for ((loss, lose) in losses(p)) for (order in orders(p, loss)) {
            val name = "${p.vaults}${if (p.duress) " with duress" else ""}, $loss, repaired $order"
            val fs = p.fs.copy().also(lose)
            for (who in order) assertTrue(repair(fs, who), "$name: $who")
            look(After(p, fs, name))
        }
    }

    private fun After.expect(what: String, disk: MemoryFileSystem, left: Set<String>) {
        val now = held(disk, phone.vaults)
        if (now != left) wrong += "$name, $what: holds $now, not $left"
    }

    /** [block] in the vault of [who] on a copy, if it opens there; whether it went through. */
    private fun After.within(who: String, block: (UnlockedVaultV2) -> Unit): Pair<MemoryFileSystem, Boolean>? {
        val disk = fs.copy()
        val v = runCatching { TestVaultsV2.open(disk, pins.getValue(who)) }.getOrNull() ?: return null
        tried++
        return disk to v.use { runCatching { block(it) }.isSuccess }.also { if (it) done++ }
    }

    @Test
    fun aRepairTouchesNoOtherVault() {
        everyRepair { a -> a.expect("the repairs", a.fs, a.phone.vaults) }
        assertEquals(emptyList(), wrong)
    }

    /** From each vault that opens: where it may, the new decoy opens and every other vault is still there; else nothing changed. And once more after its old decoy was deleted. */
    @Test
    fun settingUpADecoyNeverWritesOverAVault() {
        everyRepair { a ->
            for (who in a.phone.vaults) {
                val (disk, made) = a.within(who) { v -> words("new").use { v.setUpDecoy(pins.getValue("new"), it, hardware) } } ?: continue
                a.expect("a decoy set up in $who: $made", disk, a.phone.vaults)
                if (made) {
                    TestVaultsV2.open(disk, pins.getValue("new")).use { it.keeps("new") }
                    // And taken away again, that one alone.
                    TestVaultsV2.open(disk, pins.getValue(who)).use { it.deleteDecoy() }
                    a.expect("the new decoy of $who deleted", disk, a.phone.vaults)
                    if ("new" in held(disk)) wrong += "${a.name}: $who's new decoy is still there"
                } else if (TestVaultsV2.open(disk, pins.getValue(who)).use { v -> runCatching { v.deleteDecoy() }.isSuccess }) {
                    // Its old decoy deleted, whose index may have forgotten one of its own: what is left stays, the new one beside it.
                    val left = held(disk, a.phone.vaults)
                    TestVaultsV2.open(disk, pins.getValue(who)).use { v -> words("new").use { v.setUpDecoy(pins.getValue("new"), it, hardware) } }
                    TestVaultsV2.open(disk, pins.getValue("new")).use { it.keeps("new") }
                    a.expect("$who's decoy replaced", disk, left)
                    if ("new" !in held(disk)) wrong += "${a.name}: $who's new decoy is not whole"
                    done++
                }
            }
        }
        assertEquals(emptyList(), wrong)
        assertTrue(tried > 40 && done > 2, "$done of $tried set up")
    }

    /** Without its index a repaired vault knows of no free area, however often it is opened or repaired again, and asks for none. */
    @Test
    fun aVaultRepairedWithoutItsIndexSetsUpNoDecoy() {
        for (p in phones) for (who in p.vaults) {
            val fs = p.fs.copy().also { it.delete(INDEX) }
            repeat(3) {
                assertTrue(repair(fs, who))
                TestVaultsV2.open(fs, pins.getValue(who)).use { v ->
                    v.finishDecoyStates()
                    assertTrue(v.manifest.freeAreas.isEmpty() && v.manifest.children.isEmpty())
                    words("new").use { w -> assertFailsWith<NoFreeAreaException> { v.setUpDecoy(pins.getValue("new"), w, hardware) } }
                }
            }
            assertEquals(p.vaults, held(fs, p.vaults), who)
        }
    }

    /** "Delete the decoy" takes the decoy this vault's own index names, and that one's own; a vault that names none takes none. */
    @Test
    fun deletingTheDecoyTakesOnlyWhatIsBelow() {
        val below = mapOf("main" to setOf("decoy", "deep"), "decoy" to setOf("deep"), "deep" to emptySet())
        everyRepair { a ->
            for (who in a.phone.vaults) {
                val named = runCatching { TestVaultsV2.open(a.fs.copy(), pins.getValue(who)) }.getOrNull()?.use { it.manifest.children.isNotEmpty() } ?: continue
                val (disk, gone) = a.within(who) { it.deleteDecoy() } ?: continue
                if (gone != named) wrong += "${a.name}: $who names a decoy: $named, deleted: $gone"
                val left = held(disk, a.phone.vaults)
                val lost = a.phone.vaults - left
                if (!below.getValue(who).containsAll(lost) || (!named && lost.isNotEmpty())) wrong += "${a.name}, $who deleted its decoy: $lost gone"
                if (gone) {
                    // What it says is free now holds no vault.
                    TestVaultsV2.open(disk, pins.getValue(who)).use { v ->
                        val taken = left.map { a.phone.areas.getValue(it) }
                        if (v.manifest.freeAreas.any { it in taken }) wrong += "${a.name}: $who would set up over $taken"
                    }
                }
            }
        }
        assertEquals(emptyList(), wrong)
        assertTrue(done > 3, "$done of $tried deleted")
    }

    @Test
    fun removingOrSettingADuressPinAndLockdownEraseNothing() {
        everyRepair { a ->
            for (who in a.phone.vaults) {
                a.within(who) { it.removeDuressSecret() }?.let { (disk, ok) -> a.expect("the duress PIN removed in $who: $ok", disk, a.phone.vaults) }
                a.within(who) { it.setDuressSecret("7373".encodeToByteArray(), hardware) }?.let { (disk, ok) -> a.expect("a duress PIN set in $who: $ok", disk, a.phone.vaults) }
            }
            a.fs.copy().let { VaultStoreV2(it).clearFingerprintSlot(); a.expect("lockdown", it, a.phone.vaults) }
        }
        assertEquals(emptyList(), wrong)
        assertTrue(done > 5, "$done of $tried")
    }

    /** By design (spec §13) the duress PIN keeps the one vault it opens and erases every other: the decoy it was set for, before the loss or after. */
    @Test
    fun theDuressPinKeepsTheDecoyItWasSetForAndNoOther() {
        fun After.enter(disk: MemoryFileSystem, pin: ByteArray, keeps: String, what: String) {
            val v = runCatching { TestVaultsV2.open(disk, pin) }.getOrNull() ?: return
            v.use {
                assertEquals(phone.areas.getValue(keeps), it.area, "$name, $what")
                assertTrue(it.openedByDuress)
                it.continueDuressErase()
                it.eraseList()
            }.run(disk)
            done++
            expect(what, disk, setOf(keeps))
        }
        everyRepair { a ->
            if (a.phone.duress) a.enter(a.fs.copy(), duressPin, "decoy", "the duress PIN of before")
            for (who in listOf("main", "decoy")) {
                val (disk, ok) = a.within(who) { it.setDuressSecret("7373".encodeToByteArray(), hardware) } ?: continue
                if (ok) a.enter(disk, "7373".encodeToByteArray(), if (who == "main") "decoy" else "deep", "a duress PIN set in $who after")
            }
        }
        assertEquals(emptyList(), wrong)
        assertTrue(done > 15, "$done")
    }

    /** By design (spec §11) "erase after 20 wrong tries" takes every vault of the phone. */
    @Test
    fun theAutoWipeTakesAll() {
        for (p in phones) {
            val fs = p.fs.copy().also { it.delete(INDEX) }
            assertTrue(repair(fs, "decoy"))
            assertTrue(VaultEraser(fs, deleteKeys = {}).erase())
            assertEquals(emptySet(), held(fs))
        }
    }

    /** A restore never lands on a phone that has a vault; on an empty one, both areas it calls free are. */
    @Test
    fun aRestoreNeverLandsOnAVault() {
        val p = phones.last()
        val fs = p.fs.copy().also { it.delete(INDEX) }
        for (who in p.vaults) assertTrue(repair(fs, who))
        for (who in p.vaults) {
            val file = TestVaultsV2.open(fs.copy(), pins.getValue(who)).use { v -> MemorySink().also { v.exportBackup(it, createdAt = 77) }.toByteArray() }
            val before = fs.copy()
            words(who).use { w -> assertFailsWith<VaultAlreadyExistsException> { VaultStoreV2(fs).restoreFromBackup(MemorySource(file), w, "2222".encodeToByteArray(), hardware, TestVaultsV2.PARAMETERS) } }
            assertContentEquals(before.readBytes("vault/vault.hdr"), fs.readBytes("vault/vault.hdr"))
            assertContentEquals(before.readBytes(INDEX), fs.readBytes(INDEX))
            val empty = MemoryFileSystem()
            words(who).use { w -> VaultStoreV2(empty).restoreFromBackup(MemorySource(file), w, pins.getValue(who), hardware, TestVaultsV2.PARAMETERS) }.use { v ->
                assertEquals(setOf(0, 1, 2) - v.area, v.manifest.freeAreas.toSet())
                words("new").use { w -> v.setUpDecoy(pins.getValue("new"), w, hardware) }
            }
            TestVaultsV2.open(empty, pins.getValue("new")).use { it.keeps("new") }
            assertEquals(setOf(who, "new"), held(empty))
        }
        assertEquals(p.vaults, held(fs, p.vaults))
    }

    private companion object {
        const val INDEX = "vault/index"
    }
}
