package com.cairnlabs.core.unlock

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Every place that turns a new pattern or PIN into a key, and what keeps it from taking one that opens or erases something else
 * (Owner, 2026-12-29). A new place has to be added here, with its answer.
 */
class NewSecretPlacesSourceTest {
    private val main = File("src/commonMain/kotlin/com/cairnlabs/core")
    private fun text(path: String) = File(main, path).readText()

    @Test
    fun thePlacesAreThese() {
        val found = main.walk().filter { it.extension == "kt" && it.parentFile.name != "crypto" }
            .associate { it.relativeTo(main).path to it.readText().split("UnlockPath.deriveUnlockKey(").size - 1 }.filterValues { it > 0 }
        assertEquals(
            mapOf(
                // v1: one vault on the phone, no decoy and no duress PIN. Its first unlock here is the upgrade, with the same secret.
                "engine/VaultStore.kt" to 2, "engine/UnlockedVault.kt" to 1, "engine/VaultRestore.kt" to 1, "engine/VaultRepair.kt" to 1,
                "engine/v2/VaultStoreV2.kt" to 2, // create: no vault beside it; unlock
                "engine/v2/VaultFilesV2.kt" to 1, // a restore, a join or the upgrade: no vault beside it
                "engine/v2/UnlockedVaultV2.kt" to 2, // Change PIN (its flow asks first); the current one asked again
                "engine/v2/DecoysV2.kt" to 4, // the check, decoy and duress setup, which use it, and "Find it", which sets nothing
                "engine/v2/RepairV2.kt" to 1, // "Forgot PIN": refused below
            ),
            found,
        )
    }

    @Test
    fun eachIsHeldToTheRule() {
        assertTrue("SecretInUseException()" in text("engine/v2/RepairV2.kt").substringAfter("private fun newUnlockKey(").substringBefore("/** v1"))
        assertEquals(2, text("engine/v2/DecoysV2.kt").split("throw SecretInUseException()").size - 1, "decoy and duress setup")
        val change = text("unlock/ChangeSecretFlow.kt")
        assertTrue(change.indexOf("vault.secretOpensAnySlot(") in 1 until change.indexOf(".changeUnlockSecret("), "asked before it is set")
        // Nothing else sets a new secret of an open vault.
        assertEquals(
            listOf("unlock/ChangeSecretFlow.kt"),
            main.walk().filter { it.extension == "kt" && ".changeUnlockSecret(" in it.readText() }.map { it.relativeTo(main).path }.toList(),
        )
        // First setup, restore, a set's restore, joining a set, and the v1 restore that upgrades start only where there is no vault.
        for ((file, times) in mapOf(
            "engine/v2/VaultStoreV2.kt" to 1, "engine/v2/BackupRestoreV2.kt" to 2, "engine/v2/JoinStoreV2.kt" to 1, "engine/upgrade/UpgradeV1.kt" to 1,
        )) assertEquals(times, Regex("""if \(.*exists\(.*\)\) throw .*VaultAlreadyExistsException\(\)""").findAll(text(file)).count(), file)
    }

    /** The check that can erase is "Find my decoy"'s alone; no place where a new secret is chosen knows the auto-wipe. */
    @Test
    fun onlyFindMyDecoyCanErase() {
        assertEquals(
            listOf("protection/DecoyFindFlow.kt"),
            main.walk().filter { it.extension == "kt" && it.name != "NewSecretCheck.kt" }
                .filter { f -> f.readText().let { "NewSecretCheck(" in it && ".check {" in it } }.map { it.relativeTo(main).path }.toList(),
        )
        val host = File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
        fun made(name: String) = host.substringAfter("override fun $name(").substringBefore("\n        )\n")
        for ((file, name) in listOf(
            "unlock/ChangeSecretFlow.kt" to "newChangeSecretFlow", "protection/DecoySetupFlow.kt" to "newDecoySetup", "protection/DuressSetupFlow.kt" to "newDuressSetup",
        )) {
            assertEquals(1, text(file).split("gate.checkNew {").size - 1, file)
            assertFalse("autoWipe" in text(file) || "onErased" in text(file), file)
            assertTrue("onDamaged = ::disarmWipe" in made(name) && "autoWipe" !in made(name) && "onErased" !in made(name), name)
        }
        assertTrue("autoWipe = autoWipe" in made("newDecoyFind"))
    }

    /** The screen says it as Change PIN does, and the Android host gives the reset what it needs. */
    @Test
    fun theResetShowsItAndIsWired() {
        val page = text("ui/UnlockScreens.kt").substringAfter("fun RepairScreen(").substringBefore("internal fun repairStepPlace(")
        assertTrue("refused = flow.inUse" in page)
        assertEquals(
            2, page.split("NewSecretNotice(flow.inUse, flow.status::remainingMs, flow.status.failedAttempts, wipeArmed = false").size - 1,
            "over the words and under the pad",
        )
        val host = File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText()
            .substringAfter("override fun newRepairFlow(").substringBefore("override val fingerprint")
        assertTrue("onCounterDamaged = ::disarmWipe" in host && "refusedWait = refusedRepairWait" in host)
        assertTrue("private val refusedRepairWait = com.cairnlabs.core.unlock.RefusedChoiceWait()" in host, "one for every reset")
    }
}
