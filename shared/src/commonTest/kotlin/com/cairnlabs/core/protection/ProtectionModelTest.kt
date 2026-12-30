package com.cairnlabs.core.protection

import com.cairnlabs.core.backup.BackupReminder
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.ChildArea
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.settingsOutline
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P15.1: the Protection section, and Settings' rows, the same in every area
 * (Global Constraints; THREAT_MODEL T5): a first vault, a decoy and a parent
 * differ only where their own index says so.
 */
class ProtectionModelTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val decoyPin = "583920".encodeToByteArray()
    private val deepPin = "771204".encodeToByteArray()
    private fun decoyPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })
    private fun deepPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })

    /** A first vault as SetupFlow leaves it: made, then the reminder on by default (P10.4 decision 1). */
    private fun firstVault(fs: MemoryFileSystem): UnlockedVaultV2 = AppVaults.create(fs).also { BackupReminder.turnOnByDefault(it) }

    private fun open(fs: MemoryFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    /** What Settings shows of an area, drawn as VaultApp's Settings draws it: the host's inputs fixed, the index's read. */
    private data class Shown(val rows: List<String>, val reminder: String, val lastBackup: String, val decoy: String, val duress: String)

    private fun shown(vault: UnlockedVaultV2, childrenMayBeLost: Boolean = false): Shown {
        val m = vault.manifest
        val protection = ProtectionModel.of(m, childrenMayBeLost)
        return Shown(
            rows = settingsOutline(fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true, coercion = protection),
            reminder = BackupReminder.choiceLabel(m.areaSettings?.backupReminderDays ?: 0L),
            lastBackup = BackupReminder.lastBackupText(m.lastBackupAt, now = 1_800_000_000_000),
            decoy = protection.decoyDetail,
            duress = protection.duressDetail,
        )
    }

    @Test
    fun aDecoysSettingsAreAFirstVaultsAndOnlyTheParentSaysOn() {
        val firstFs = MemoryFileSystem()
        val first = firstFs.let { firstVault(it) }.use { shown(it) }

        val fs = MemoryFileSystem()
        firstVault(fs).use { v -> decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) } }
        val decoy = open(fs, decoyPin).use { shown(it) }
        val parent = AppVaults.open(fs).use { shown(it) }

        assertEquals(first, decoy, "a decoy's Settings are a first vault's, row for row and word for word")
        assertEquals(first.rows.indexOf(com.cairnlabs.core.ui.VaultGroup.PRIVACY.title) + 1, first.rows.indexOf(ProtectionModel.DECOY_ROW_TITLE), "first on Privacy and disguise")
        assertTrue(first.decoy.startsWith("Not set up"))
        assertEquals("After a month", decoy.reminder, "D2: the decoy reminds like any new vault")
        assertEquals(first.rows, parent.rows, "the parent has the same rows")
        assertTrue(parent.decoy.startsWith("On"), parent.decoy)
    }

    /**
     * P15.2 (Global Constraints): the "Duress PIN" row is in every area, worded the same;
     * a decoy's reads as a first vault's, and only the parent says "Not set up" or "On".
     */
    @Test
    fun theDuressRowIsInEveryAreaAndOnlyTheParentCanUseIt() {
        val first = MemoryFileSystem().let { firstVault(it) }.use { shown(it) }
        val fs = MemoryFileSystem()
        firstVault(fs).use { v -> decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) } }
        val parentOff = AppVaults.open(fs).use { shown(it) }
        AppVaults.open(fs).use { it.setDuressSecret("46461739".encodeToByteArray(), AppVaults.hardware) }
        val parentOn = AppVaults.open(fs).use { shown(it) }
        val decoy = open(fs, decoyPin).use { shown(it) }

        assertTrue(first.rows.indexOf("Duress PIN") == first.rows.indexOf("Decoy vault") + 1, "under the decoy row")
        assertEquals(first, decoy, "the decoy's rows and words are a first vault's, the duress row too")
        assertTrue(first.duress.startsWith("Needs a decoy vault first"), first.duress)
        assertTrue(parentOff.duress.startsWith("Not set up."), parentOff.duress)
        assertTrue(parentOn.duress.startsWith("On."), parentOn.duress)
        assertEquals(first.rows, parentOn.rows)
    }

    @Test
    fun aDecoysDecoyCannotSetUpAnotherAndSaysSo() {
        val fs = MemoryFileSystem()
        firstVault(fs).use { v -> decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) } }
        open(fs, decoyPin).use { v -> deepPhrase().use { p -> v.setUpDecoy(deepPin, p, AppVaults.hardware) } }
        open(fs, decoyPin).use { assertEquals(DecoyStatus.ON, ProtectionModel.of(it.manifest).decoy, "the decoy is the parent of its own") }
        open(fs, deepPin).use { v ->
            val p = ProtectionModel.of(v.manifest)
            assertEquals(DecoyStatus.CANT, p.decoy)
            assertTrue(p.decoyDetail.startsWith("Can't set up here"))
            assertFalse(p.decoyRowOpens)
            assertEquals(firstVault(MemoryFileSystem()).use { shown(it) }.rows, shown(v).rows, "still the same rows")
        }
    }

    @Test
    fun aChildStillSettingUpIsNotADecoyYet() {
        val m = ManifestV2(1, emptyList(), children = listOf(ChildArea(1, SecretBytes.adopt(ByteArray(32)), false, ChildArea.STATE_SETTING_UP)))
        assertEquals(DecoyStatus.NONE, ProtectionModel.of(m).decoy)
        assertEquals(DuressStatus.NEEDS_DECOY, ProtectionModel.of(m).duress)
        val deleting = ManifestV2(1, emptyList(), children = listOf(ChildArea(1, SecretBytes.adopt(ByteArray(32)), true, ChildArea.STATE_DELETING)))
        assertEquals(DecoyStatus.ON, ProtectionModel.of(deleting).decoy, "a delete cut short can be finished from the page")
        assertEquals(DuressStatus.ON, ProtectionModel.of(deleting).duress)
    }

    @Test
    fun findOrStartAgainOnlyAfterARepairThatLostTheIndex() {
        val lost = ManifestV2(1, emptyList())
        assertEquals(DecoyStatus.CANT, ProtectionModel.of(lost).decoy, "a grandchild looks like this too")
        assertEquals(DecoyStatus.MAY_BE_LOST, ProtectionModel.of(lost, childrenMayBeLost = true).decoy)
        assertEquals(DecoyStatus.NONE, ProtectionModel.of(ManifestV2(1, emptyList(), freeAreas = listOf(0, 2)), childrenMayBeLost = true).decoy,
            "after Start again the areas are back")
    }

    /**
     * Behaviour 8 (spec §3.4): the decoy's fingerprint row shows the install's state,
     * the same as the parent's, though the fingerprint opens only the parent.
     */
    @Test
    fun theFingerprintRowShowsTheInstallsStateInEveryArea() {
        val fs = MemoryFileSystem()
        firstVault(fs).use { v ->
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
            v.enableFingerprint(com.cairnlabs.core.engine.v2.TestVaultsV2::fakeSeal)
        }
        val install = com.cairnlabs.core.unlock.FakeFingerprint(available = true, on = true)
        val parent = AppVaults.open(fs).use { v ->
            assertTrue(v.fingerprintIsMine())
            com.cairnlabs.core.ui.fingerprintRowState(install) to settingsOutline(true, true, true, true, true, ProtectionModel.of(v.manifest))
        }
        val decoy = open(fs, decoyPin).use { d ->
            assertFalse(d.fingerprintIsMine(), "it opens the parent only")
            com.cairnlabs.core.ui.fingerprintRowState(install) to settingsOutline(true, true, true, true, true, ProtectionModel.of(d.manifest))
        }
        assertEquals(true, parent.first)
        assertEquals(parent.first, decoy.first, "the switch reads On in the decoy too")
        assertEquals(parent.second, decoy.second)
        val off = com.cairnlabs.core.unlock.FakeFingerprint(available = false, on = false)
        assertEquals(null, com.cairnlabs.core.ui.fingerprintRowState(off), "hidden alike when the phone cannot and it is off")
    }
}
