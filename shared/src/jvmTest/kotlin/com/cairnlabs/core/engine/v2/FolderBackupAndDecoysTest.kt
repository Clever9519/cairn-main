package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.FolderIphone.Companion.DAY
import com.cairnlabs.core.engine.v2.FolderIphone.Companion.OWNERS
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The backup to a folder on iPhone and its decoys, also those the app does not know as one (spec §2, `holdsADecoysAreas`), where the phone's list of the backup, which
 * says whose it is, is not there yet, lost or damaged. What is not right yet is in docs/ios/PORT_PLAN.md ("must be done before release"); the tests named `today`
 * hold how it is until then.
 */
class FolderBackupAndDecoysTest {
    private enum class PhoneList {
        /** The main vault has no automatic backup: the most usual phone. */
        NONE_YET,
        LOST,
        DAMAGED,
    }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun scene(decoy: FolderDecoy, list: PhoneList): FolderIphone {
        val p = FolderIphone()
        val main = p.arrives(p.vaults())
        if (list != PhoneList.NONE_YET) {
            p.ownerBacksUp(main)
            p.setInterval(BackupInterval.WEEKLY)
        }
        p.locks()
        if (list != PhoneList.NONE_YET) {
            // The folder can't be reached for days, so there is trouble to tell of too.
            p.states.update { it.copy(folder = it.folder!!.copy(lastProblem = Problem.UNREACHABLE, problemSince = p.ms - 9 * DAY)) }
            p.loseTheList(damaged = list == PhoneList.DAMAGED)
        }
        check(p.bundles.read() == null)
        p.arrives(p.decoy(decoy))
        return p
    }

    private fun different(expected: List<Any?>, actual: List<Any?>) = expected.zip(actual).filter { (a, b) -> a != b }.map { (a, b) -> "$b, not $a" }

    private fun everywhere(decoys: List<FolderDecoy> = FolderDecoy.entries, check: (FolderDecoy, PhoneList, MutableList<String>) -> Unit) {
        val wrong = mutableListOf<String>()
        for (d in decoys) for (l in PhoneList.entries) {
            val here = mutableListOf<String>()
            runCatching { check(d, l, here) }.onFailure { here += "$it ${it.stackTrace.firstOrNull { s -> "engine.v2.Folder" in s.className }}" }
            wrong += here.map { "$d, list $l: $it" }
        }
        assertTrue(wrong.isEmpty(), "${wrong.size}:\n${wrong.joinToString("\n")}")
    }

    @Test
    fun thePageAndTheCardsShowNothingOfTheMainVaultsBackup() = everywhere { d, l, wrong ->
        val p = scene(d, l)
        wrong += different(p.nothing(), p.shown())
    }

    /** Every button of the page, one after the other. */
    @Test
    fun nothingADecoyDoesChangesTheMainVaultsCopy() = everywhere { d, l, wrong ->
        val p = scene(d, l)
        val before = p.files()
        fun look(after: String) {
            if (!p.files().entries.containsAll(before.entries)) wrong += "$after: the main vault's copy changed or is gone"
        }
        p.backUpNow(); look("Back Up Now while off")
        p.turnFolderOff(); look("off while off")
        p.setInterval(BackupInterval.MONTHLY); look("how often while off")
        p.auto.removeOldBackup(); p.settle(); look("remove the old backup")
        p.chooseFolder("place 1", "Holiday"); look("on")
        p.addPhoto(p.lock.vault!!, 21)
        p.backUpNow(); look("Back Up Now")
        p.setInterval(BackupInterval.DAILY); look("how often")
        p.chooseFolder("place 2", "Elsewhere"); look("another folder")
        p.chooseFolder("place 1", "Holiday"); look("the first again")
        p.locks(); look("the lock")
        p.arrives(TestVaultsV2.open(p.disk, d.pin))
        p.turnFolderOff(); look("off")
    }

    @Test
    fun aDecoyThatIsKnownCannotTurnAFolderOn() = everywhere(listOf(FolderDecoy.KNOWN)) { d, l, wrong ->
        val p = scene(d, l)
        val before = p.files()
        p.chooseFolder("place 1", "Holiday")
        wrong += different(p.nothing(), p.shown()).filterNot { "This folder can't be used" in it }
        if (before != p.files()) wrong += "the folder changed"
    }

    @Test
    fun withTheListWholeNoneOfThemCan() {
        for (d in FolderDecoy.entries) {
            val p = FolderIphone()
            p.ownerBacksUp(p.arrives(p.vaults()))
            p.locks()
            p.arrives(p.decoy(d))
            val before = p.files()
            assertEquals(p.nothing(), p.shown(), "$d")
            p.chooseFolder("place 1", "Holiday")
            assertEquals(emptyList(), different(p.nothing(), p.shown()).filterNot { "This folder can't be used" in it }, "$d")
            assertEquals(before, p.files(), "$d")
        }
    }

    @Test
    fun theDecoysOwnBackupIsOverAtTheMainVaultsNextUnlock() = everywhere(listOf(FolderDecoy.A_DECOYS_DECOY, FolderDecoy.INDEX_DAMAGED)) { d, l, wrong ->
        // Where the settings of a lost backup are left, such a decoy gets none (`FolderSettingsLeftTest`).
        if (l != PhoneList.NONE_YET) return@everywhere
        val p = scene(d, l)
        p.chooseFolder("place 1", "Holiday")
        check(p.folderOn)
        p.locks()
        val main = p.arrives(p.mainAfter(d))
        wrong += different(p.nothing(), p.shown())
        p.chooseFolder("place 1", OWNERS)
        if (p.sets.status(main) != SetStatus.OWNED || !p.folderOn || !p.hasAll(main)) wrong += "it cannot turn its own backup on: ${p.auto.message}"
        p.locks()
        p.arrives(TestVaultsV2.open(p.disk, d.pin))
        wrong += different(p.nothing(), p.shown())
    }

    /** Every state of a real main vault in which it may want a folder: it gets one, and the backup goes on. */
    @Test
    fun anOwnerCanTurnAFolderOn() {
        val states = linkedMapOf<String, (FolderIphone) -> UnlockedVaultV2>(
            "with two decoys below it" to { p -> p.vaults() },
            "with no decoy" to { p -> TestVaultsV2.create(p.disk).also { v -> p.addPhoto(v, 1) } },
            "repaired without its index" to { p -> p.vaults().lock(); p.damageIndexOf(TestVaultsV2.pin); TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) } },
            "with no decoy, repaired without its index" to { p ->
                TestVaultsV2.create(p.disk).use { v -> p.addPhoto(v, 1) }
                p.disk.delete("vault/index")
                TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) }
            },
            "whose decoy's index does not open" to { p -> p.vaults().lock(); p.damageIndexOf(TestVaultsV2.otherPin); TestVaultsV2.open(p.disk) },
            "whose decoy was repaired without its index" to { p -> p.vaults().lock(); p.decoy(FolderDecoy.INDEX_DAMAGED).lock(); TestVaultsV2.open(p.disk) },
        )
        for ((name, make) in states) {
            val p = FolderIphone()
            val v = p.arrives(make(p))
            p.chooseFolder("place 1", OWNERS)
            assertTrue(p.sets.status(v) == SetStatus.OWNED && p.folderOn && p.hasAll(v), "$name: ${p.auto.message}")
            p.addPhoto(v, 7)
            p.locks()
            assertTrue(p.hasAll(p.arrives(TestVaultsV2.open(p.disk))) && p.folderOn, name)
        }
    }

    /**
     * The whole index lost, both vaults repaired, and the decoy turned a folder on before the main vault was opened: that one can't have an automatic backup (Owner
     * 2026-12-29: leave it until "Find it" returns). It says plainly that its backup is off, and nothing of why.
     */
    @Test
    fun today_aMainVaultRepairedAfterItsDecoyTurnedAFolderOnIsShutOut() {
        val p = scene(FolderDecoy.INDEX_MISSING, PhoneList.NONE_YET)
        p.chooseFolder("place 1", "Holiday")
        p.locks()
        val v = p.arrives(p.mainAfter(FolderDecoy.INDEX_MISSING))
        assertEquals(SetStatus.ELSEWHERE, p.sets.status(v))
        assertEquals(p.nothing(), p.shown())
        assertTrue("Backup is off" in p.shown().first().toString(), p.shown().first().toString())
        p.chooseFolder("place 2", OWNERS)
        assertTrue(!p.folderOn && p.sets.status(v) == SetStatus.ELSEWHERE)
        assertTrue(p.auto.message!!.startsWith("This folder can't be used for backups."), p.auto.message)
        assertTrue("Backup is off" in p.shown().first().toString())
        // The engine's own way out, which the iPhone does not offer now.
        v.adoptDecoy(TestVaultsV2.otherPin, TestVaultsV2.hardware)
        p.chooseFolder("place 1", OWNERS)
        assertTrue(p.sets.status(v) == SetStatus.OWNED && p.folderOn && p.hasAll(v))
    }
}
