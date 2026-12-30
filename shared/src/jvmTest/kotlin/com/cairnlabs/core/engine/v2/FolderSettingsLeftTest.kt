package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.FolderIphone.Companion.OWNERS
import com.cairnlabs.core.session.isSurelyMain
import com.cairnlabs.core.ui.VaultWords
import com.cairnlabs.core.ui.iphoneBackupMessage
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The phone's list of the backup is lost or damaged and its settings are still there (Owner 2026-12-29, option A): only the main vault gets a folder. A decoy that
 * the app can't tell apart (`FolderDecoy`) is refused like any vault that picks a folder that can't be used, and nothing of the main vault's changes.
 */
class FolderSettingsLeftTest {
    private val unknown = listOf(FolderDecoy.A_DECOYS_DECOY, FolderDecoy.INDEX_DAMAGED, FolderDecoy.INDEX_MISSING)

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun FolderIphone.settings(): List<Byte>? = if (noBackup.exists("backupset/state")) noBackup.readBytes("backupset/state").toList() else null
    private fun FolderIphone.says() = auto.message?.let { iphoneBackupMessage(it, auto.state, lock.vault!!.isSurelyMain) }

    /** The owner backs up every week, then the list is gone. */
    private fun left(damaged: Boolean): FolderIphone {
        val p = FolderIphone()
        p.ownerBacksUp(p.arrives(p.vaults()))
        p.setInterval(BackupInterval.WEEKLY)
        p.locks()
        p.loseTheList(damaged)
        return p
    }

    @Test
    fun aDecoyTheAppDoesNotKnowIsRefusedAndTheMainVaultsSettingsStayWhole() {
        for (d in FolderDecoy.entries) for (damaged in listOf(false, true)) {
            val where = "$d, damaged $damaged"
            val p = left(damaged)
            val settings = p.settings()
            val copy = p.files()
            p.arrives(p.decoy(d))
            // The main vault's own place, another one, and the first again.
            for ((place, label) in listOf("place 1" to "Holiday", "place 2" to "Elsewhere", "place 1" to OWNERS)) {
                p.chooseFolder(place, label)
                assertFalse(p.folderOn, where)
                assertEquals(VaultWords.FOLDER_REFUSED_OFF, p.says(), where)
                assertEquals(settings, p.settings(), "$where: the settings")
            }
            p.locks()
            assertEquals(copy, p.files(), "$where: the copy")
            assertEquals(settings, p.settings(), "$where: after its lock")
            // What the owner had is still the owner's: the next folder starts from it.
            val main = p.arrives(p.mainAfter(d))
            assertEquals(settings, p.settings(), "$where: after the main vault's unlock")
            assertEquals("place 1", p.states.read().folder!!.treeUri)
            if (!main.isSurelyMain) continue
            p.chooseFolder("place 1", OWNERS)
            assertTrue(p.folderOn && p.sets.status(main) == SetStatus.OWNED && p.hasAll(main), "$where: ${p.says()}")
        }
    }

    /** The words, the switch and everything else the page has are those of a vault whose folder can't be used. */
    @Test
    fun itLooksLikeAnyFolderThatCannotBeUsed() {
        val plain = FolderIphone()
        plain.arrives(TestVaultsV2.create(plain.disk))
        plain.reachable = false
        plain.chooseFolder("place 1", "Holiday")
        for (d in unknown) {
            val p = left(false)
            p.arrives(p.decoy(d))
            p.chooseFolder("place 1", "Holiday")
            assertEquals(plain.says(), p.says(), "$d")
            val mine = p.shown().filterNot { "says " in it.toString() }
            assertEquals(p.nothing().filterNot { "says " in it.toString() }, mine, "$d")
        }
    }

    /** The settings can't be read either: whose they are nobody knows, so only the main vault may write over them. */
    @Test
    fun settingsThatCannotBeReadAreNobodysToTake() {
        for (d in unknown) {
            val p = left(false)
            val broken = p.noBackup.readBytes("backupset/state").copyOf(9)
            p.noBackup.writeDurably("backupset/state", broken)
            p.arrives(p.decoy(d))
            p.chooseFolder("place 1", "Holiday")
            assertFalse(p.folderOn, "$d")
            assertEquals(VaultWords.FOLDER_REFUSED_OFF, p.says(), "$d")
            assertEquals(broken.toList(), p.settings(), "$d")
            p.locks()
            val main = p.arrives(p.mainAfter(d))
            if (!main.isSurelyMain) continue
            p.chooseFolder("place 1", OWNERS)
            assertTrue(p.folderOn && p.hasAll(main), "$d: ${p.says()}")
        }
    }

    @Test
    fun aMainVaultThatIsSurelyOneStillGetsAFolder() {
        for (damaged in listOf(false, true)) {
            val p = left(damaged)
            val v = p.arrives(TestVaultsV2.open(p.disk))
            assertTrue(v.isSurelyMain)
            p.chooseFolder("place 1", OWNERS)
            assertTrue(p.folderOn && p.sets.status(v) == SetStatus.OWNED && p.hasAll(v), "${p.says()}")
        }
    }

    /** The price: once its list is lost, a main vault that can't prove itself gets no folder either. It reads that its backup is off, and nothing of its own changes. */
    @Test
    fun aMainVaultThatCannotProveItselfIsRefusedTooAndReadsThatItsBackupIsOff() {
        val owners = linkedMapOf<String, (FolderIphone) -> UnlockedVaultV2>(
            "repaired without its index" to { p -> p.damageIndexOf(TestVaultsV2.pin); TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) } },
            "its decoy's index does not open" to { p -> p.damageIndexOf(TestVaultsV2.otherPin); TestVaultsV2.open(p.disk) },
            "its decoy was repaired without its index" to { p -> p.decoy(FolderDecoy.INDEX_DAMAGED).lock(); TestVaultsV2.open(p.disk) },
        )
        for ((name, opens) in owners) {
            val p = left(false)
            val settings = p.settings()
            val copy = p.files()
            assertFalse(p.arrives(opens(p)).isSurelyMain, name)
            p.chooseFolder("place 1", OWNERS)
            assertFalse(p.folderOn, name)
            assertEquals(VaultWords.FOLDER_REFUSED_OFF, p.says(), name)
            assertTrue("Backup is off" in p.shown().first().toString(), name)
            assertEquals(settings to copy, p.settings() to p.files(), name)
        }
    }

    /** Nobody is asked to prove anything where there is nothing to lose. */
    @Test
    fun withNoSettingsLeftNobodyIsRefused() {
        for (d in unknown) {
            val p = FolderIphone()
            p.arrives(p.vaults())
            p.locks()
            val v = p.arrives(p.decoy(d))
            p.chooseFolder("place 1", "Holiday")
            assertTrue(p.folderOn && p.sets.status(v) == SetStatus.OWNED, "$d: ${p.says()}")
        }
        // The owner turned it off and so nothing is left either: a main vault that was repaired without its index.
        val p = FolderIphone()
        p.ownerBacksUp(p.arrives(p.vaults()))
        p.turnFolderOff()
        p.locks()
        p.damageIndexOf(TestVaultsV2.pin)
        val v = p.arrives(TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) })
        assertFalse(v.isSurelyMain)
        p.chooseFolder("place 1", OWNERS)
        assertTrue(p.folderOn, "${p.says()}")
    }

    /** With the list whole its owner goes on as ever, also one that can't prove that it is the main vault. */
    @Test
    fun withTheListWholeItsOwnerChangesTheFolder() {
        val p = FolderIphone()
        p.ownerBacksUp(p.arrives(p.vaults()))
        p.locks()
        p.damageIndexOf(TestVaultsV2.pin)
        val v = p.arrives(TestVaultsV2.phrase().use { p.repaired(it, TestVaultsV2.pin) })
        assertFalse(v.isSurelyMain)
        p.chooseFolder("place 2", "Elsewhere")
        assertTrue(p.folderOn && p.auto.state.folder!!.treeUri == "place 2", "${p.says()}")
        p.reachable = false
        p.chooseFolder("place 3", "Gone")
        assertEquals(VaultWords.FOLDER_REFUSED_ON, p.says())
        assertEquals("place 2", p.auto.state.folder!!.treeUri)
    }
}
