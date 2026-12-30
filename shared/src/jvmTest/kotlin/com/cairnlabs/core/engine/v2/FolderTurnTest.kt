package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The copy to the folder and the other vaults on the iPhone (Owner 2026-12-29): it never starts or goes on while another vault is open, nor as that one locks;
 * the last good copy stays whole wherever it has to stop; a decoy says nothing of it; and the owner gets the backup in the end.
 */
class FolderTurnTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /**
     * An owner with a whole copy in the folder. Then two photos more and one deleted for good, so that the next copy has pieces to write, a list to put and
     * something to clean up; that one is still to come, since the folder could not be reached at the lock.
     */
    private fun behind(by: (FolderIphone) -> Unit = { p -> p.reachable = false; p.locks(); p.reachable = true }): Triple<FolderIphone, Set<String>, Set<String>> {
        val p = FolderIphone()
        val main = p.arrives(p.vaults())
        p.ownerBacksUp(main)
        val before = p.contents(main)
        assertEquals(before, p.restored())
        p.addPhoto(main, 41)
        p.addPhoto(main, 42)
        main.deleteForGood(main.manifest.items.first().id)
        val after = p.contents(main)
        by(p)
        return Triple(p, before, after)
    }

    private fun FolderIphone.saysNothing(where: String) = assertEquals(nothing(), shown(), where)

    /** The owner's next opening brings the folder up to date by itself. */
    private fun FolderIphone.ownerCatchesUp(decoy: FolderDecoy, after: Set<String>) {
        arrives(mainAfter(decoy))
        if (decoy == FolderDecoy.INDEX_MISSING) {
            // The repaired vault's new set begins to count at 1 again, so it is due with the next change or after a day, with a decoy or without one.
            ms += FolderIphone.DAY
            locks()
            arrives(TestVaultsV2.open(disk))
        }
        assertEquals(after, restored(), "$decoy: the owner's next opening did not finish the backup")
    }

    // ---- Starting ----

    @Test
    fun nothingStartsWhenADecoyOpensNorWhenItLocks() {
        for (d in FolderDecoy.entries) {
            val (p, before, after) = behind()
            val there = p.files()
            p.arrives(p.decoy(d))
            assertEquals(there, p.files(), "$d: at its unlock")
            p.saysNothing("$d")
            p.locks()
            assertEquals(there, p.files(), "$d: at its lock")
            // Opened again: still nothing to see.
            p.arrives(TestVaultsV2.open(p.disk, d.pin))
            p.saysNothing("$d, opened again")
            p.locks()
            assertEquals(there, p.files(), "$d: at its second lock")
            assertEquals(before, p.restored())
            p.ownerCatchesUp(d, after)
        }
    }

    @Test
    fun iphonesOwnTimeDoesItAfterADecoyLockedAndNotWhileOneIsOpen() {
        for (d in FolderDecoy.entries) {
            val (p, _, after) = behind()
            val there = p.files()
            p.arrives(p.decoy(d))
            val asked = p.plans
            assertEquals(false, p.backgroundTime(), "$d: iPhone is told that it is not done")
            assertTrue(p.plans > asked, "$d: and asked for its next time")
            assertEquals(there, p.files(), "$d: iPhone's own time found it open")
            p.saysNothing("$d, after iPhone's own time")
            p.locks()
            assertEquals(there, p.files())
            assertEquals(true, p.backgroundTime(), "$d")
            assertEquals(after, p.restored(), "$d: iPhone's own time while no vault is open")
            // What is there now is no reason to start at that decoy's next lock either, and the owner goes on as ever.
            p.arrives(TestVaultsV2.open(p.disk, d.pin))
            p.saysNothing("$d, later")
            p.locks()
        }
    }

    @Test
    fun whatWaitsForTheBatteryDoesNotGoInADecoyNorAfterIt() {
        for (d in FolderDecoy.entries) for (locksFirst in listOf(false, true)) {
            val (p, _, after) = behind { it.batteryIsLow = true; it.locks() }
            val there = p.files()
            p.arrives(p.decoy(d))
            if (locksFirst) p.locks()
            p.charging()
            assertEquals(there, p.files(), "$d, locked $locksFirst: the battery was fine again")
            if (!locksFirst) {
                p.saysNothing("$d, charging")
                p.locks()
                assertEquals(there, p.files(), "$d: at its lock")
            }
            p.ownerCatchesUp(d, after)
        }
    }

    @Test
    fun withoutADecoyInBetweenItGoesAsEver() {
        val (p, _, after) = behind { it.batteryIsLow = true; it.locks() }
        p.charging()
        assertEquals(after, p.restored(), "the battery, after the owner's own lock")
        val (q, _, afterwards) = behind { it.locks() }
        assertEquals(afterwards, q.restored(), "the owner's lock")
    }

    // ---- Stopping, at every step of a run ----

    /** The steps of the run that [begins] starts, by name. */
    private fun steps(begins: (FolderIphone) -> Unit): List<String> {
        val names = mutableListOf<String>()
        val (p, _, after) = behind { it.onStep = names::add; begins(it) }
        assertEquals(after, p.restored(), "uninterrupted it is whole")
        return names
    }

    private fun decoyOpensDuring(begins: (FolderIphone) -> Unit, decoys: List<FolderDecoy>) {
        val names = steps(begins)
        for (kind in listOf("list", "begin", "write", "move", "rename head.new", "delete head", "delete ")) assertTrue(names.any { it.startsWith(kind) }, "no $kind in $names")
        assertTrue(names.last().startsWith("delete ") && names.last() != "delete head", "the clean-up is last: $names")
        for (d in decoys) for (at in names.indices) {
            val where = "$d opened at step $at, ${names[at]}"
            var there: Map<String, String>? = null
            var step = 0
            val (p, before, after) = behind { p ->
                p.onStep = {
                    if (step++ == at) {
                        p.lock.lockNow()
                        p.comesIn(p.decoy(d))
                        there = p.files()
                    }
                }
                begins(p)
            }
            fun whole(m: Map<String, String>) = m.filterKeys { !it.endsWith(".part") }
            // Nothing new appears. A delete that was under way at that very moment may still end.
            val moved = (whole(p.files()).entries + whole(there!!).entries) - (whole(p.files()).entries intersect whole(there!!).entries)
            assertTrue(moved.size <= if (names[at].startsWith("delete ")) 1 else 0, "$where: it went on: ${moved.map { it.key }}")
            assertTrue((whole(p.files()).keys - whole(there!!).keys).isEmpty(), "$where: a new file")
            assertTrue(p.files().keys.none { it.endsWith(".part") }, "$where: half a file is left")
            val left = p.files()
            p.saysNothing(where)
            assertTrue(p.restored() in setOf(before, after), "$where: the last good copy")
            p.locks()
            assertEquals(left, p.files(), "$where: at its lock")
            p.ownerCatchesUp(d, after)
            assertFalse(p.files().keys.any { it.endsWith("head.new") || it.endsWith(".part") }, where)
        }
    }

    @Test
    fun aCopyBegunAtTheOwnersLockStopsWhereverItIsAsADecoyOpens() = decoyOpensDuring({ it.locks() }, listOf(FolderDecoy.KNOWN, FolderDecoy.A_DECOYS_DECOY))

    /** Begun by iPhone's own time in the background. */
    @Test
    fun aCopyBegunInTheBackgroundStopsToo() = decoyOpensDuring(::inTheBackground, listOf(FolderDecoy.KNOWN))

    private fun inTheBackground(p: FolderIphone) {
        val step = p.onStep
        p.onStep = {}
        p.reachable = false
        p.locks()
        p.reachable = true
        p.onStep = step
        p.backgroundTime()
    }

    /** The decoy locks again before the copy that made way has ended: nothing starts at that moment, whichever time it had. */
    @Test
    fun aDecoyThatLocksBeforeTheCopyHasStoppedStartsNothing() {
        // The copy had iPhone's own time; or that time came while the decoy was open and the copy was still stopping.
        for (timeCameLater in listOf(false, true)) for (d in FolderDecoy.entries) {
            val told = mutableListOf<Boolean>()
            var there: Map<String, String>? = null
            var first = true
            val (p, before, after) = behind { p ->
                val step = {
                    if (first) {
                        first = false
                        p.lock.lockNow()
                        p.comesIn(p.decoy(d))
                        if (timeCameLater) p.runner.inBackground(told::add)
                        p.settleMeanwhile()
                        p.lock.lockNow()
                        p.settleMeanwhile()
                        there = p.files()
                    }
                }
                if (timeCameLater) {
                    p.onStep = { step() }
                    p.locks()
                } else {
                    p.reachable = false
                    p.locks()
                    p.reachable = true
                    p.onStep = { step() }
                    p.runner.inBackground(told::add)
                    p.settle()
                }
            }
            val where = "$d, the time came later $timeCameLater"
            assertEquals(there, p.files(), "$where: at its lock")
            assertEquals(listOf(false), told, "$where: iPhone is told once that it is not done")
            assertEquals(before, p.restored(), where)
            p.ownerCatchesUp(d, after)
        }
    }

    /**
     * No good copy is there yet. The list goes there first (spec §24, Android too), so that a phone lost on the first day still gives back what was copied: a new phone
     * then finds no backup, or whole photos and the exact number of the missing ones, never half a photo. This phone does not count it as a backup.
     */
    @Test
    fun theVeryFirstCopyThatIsStoppedGivesWholePhotosAndSaysHowManyAreMissing() {
        fun first(onStep: (FolderIphone, String) -> Unit): FolderIphone {
            val p = FolderIphone()
            p.arrives(p.vaults())
            p.onStep = { onStep(p, it) }
            p.chooseFolder("place 1", FolderIphone.OWNERS)
            return p
        }
        val names = mutableListOf<String>()
        val all = first { _, name -> names += name }.restored()
        for (kind in listOf("list", "begin", "write", "move head.new", "rename head.new")) assertTrue(names.any { it.startsWith(kind) }, "no $kind in $names")
        val found = mutableSetOf<Int?>()
        for (at in names.indices) {
            val where = "at step $at, ${names[at]}"
            var step = 0
            var there: Set<String>? = null
            val p = first { p, _ ->
                if (step++ == at) {
                    p.lock.lockNow()
                    p.comesIn(p.decoy(FolderDecoy.KNOWN))
                    there = p.files().keys
                }
            }
            assertTrue((p.files().keys - there!!).isEmpty(), "$where: a new file")
            assertTrue(p.files().keys.none { it.endsWith(".part") }, where)
            p.saysNothing(where)
            val part = p.restoredPart()
            found += part?.second
            if (part != null) {
                assertTrue(all.containsAll(part.first), "$where: half a photo")
                assertEquals(all.size, part.first.size + part.second, "$where: the missing ones are counted")
                if (part.second > 0) assertEquals(0L, p.states.read().folder!!.lastSuccessAt, "$where: it is no backup yet")
            }
            p.locks()
            p.ownerCatchesUp(FolderDecoy.KNOWN, all)
        }
        assertEquals(setOf(null, 2, 1), found, "stopped with no backup there, and with two and one missing; the last step stopped still lacks the last one")
    }

    /** "Back Up Now", at the interval Never: nothing else would bring it. The owner locks and hands the phone over. */
    @Test
    fun oneTheOwnerAskedForByHandStopsTooAndIsNotForgotten() =
        decoyOpensDuring({ it.setInterval(BackupInterval.NEVER); it.tapsBackUpNow(); it.settle() }, listOf(FolderDecoy.KNOWN))

    /** Asked for by hand, and the tap's own work comes only once the decoy is open. */
    @Test
    fun oneAskedForByHandThatComesLateDoesNotStartInADecoy() {
        val (p, before, after) = behind { p ->
            p.setInterval(BackupInterval.NEVER)
            p.sets.sealNow(p.lock.vault!!)
            p.runner.now()
            p.lock.lockNow()
            p.comesIn(p.decoy(FolderDecoy.KNOWN))
        }
        p.settle()
        assertEquals(before, p.restored())
        p.saysNothing("the tap came late")
        p.locks()
        assertEquals(before, p.restored())
        p.ownerCatchesUp(FolderDecoy.KNOWN, after)
    }

    /** The owner comes back while the copy from their lock is still under way: it goes on by itself, and says nothing of a problem. */
    @Test
    fun theOwnerOpeningAgainMeanwhileGoesOnWithIt() {
        for (at in steps { it.locks() }.indices) {
            var step = 0
            val (p, _, after) = behind { p ->
                p.onStep = {
                    if (step++ == at) {
                        p.lock.lockNow()
                        p.comesIn(TestVaultsV2.open(p.disk))
                    }
                }
                p.locks()
            }
            assertEquals(after, p.restored(), "step $at")
            assertEquals(null, p.states.read().folder!!.lastProblem)
            assertTrue(p.folderOn)
        }
    }

    // ---- The owner's backup always comes ----

    /** Every state in which the app can't tell the owner's vault apart, with a decoy opened in between. */
    @Test
    fun anOwnerThatIsHardToTellGetsTheBackupInTheEnd() {
        val owners = linkedMapOf<String, (FolderIphone) -> UnlockedVaultV2>(
            "its decoy's index does not open" to { p -> p.damageIndexOf(TestVaultsV2.otherPin); TestVaultsV2.open(p.disk) },
            "its decoy was repaired without its index" to { p -> p.decoy(FolderDecoy.INDEX_DAMAGED).lock(); TestVaultsV2.open(p.disk) },
            "repaired without its own index" to { p -> p.damageIndexOf(TestVaultsV2.pin); TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) } },
            "both repaired" to { p -> p.disk.delete("vault/index"); TestVaultsV2.otherPhrase().use { p.repaired(it, TestVaultsV2.otherPin) }.lock(); TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) } },
        )
        for ((name, opens) in owners) for (inBackground in listOf(false, true)) {
            val (p, _, after) = behind()
            val v = p.arrives(opens(p))
            assertEquals(SetStatus.OWNED, p.sets.status(v), name)
            p.addPhoto(v, 51)
            val now = p.contents(v)
            assertTrue(now.containsAll(after))
            p.reachable = false
            p.locks()
            p.reachable = true
            p.arrives(TestVaultsV2.open(p.disk, if ("does not open" in name) FolderDecoy.A_DECOYS_DECOY.pin else TestVaultsV2.otherPin))
            p.locks()
            assertNotEquals(now, p.restored(), "$name: not yet")
            if (inBackground) assertEquals(true, p.backgroundTime(), name) else p.arrives(TestVaultsV2.open(p.disk))
            assertTrue(p.restored().containsAll(now), "$name, in the background $inBackground")
        }
    }
}
