package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.settingsOutline
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P15.4: the disguise choice, its switch order, how the phone's states read back, and the Settings row. */
class DisguiseTest {

    // It made vaults without starting libsodium itself, so it passed only when another test had (seen 2026-11-23).
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun fourChoicesTheAppsOwnFirstAndOnAtInstall() {
        assertEquals(listOf(Disguise.DEFAULT, Disguise.NOTES, Disguise.TOOLS, Disguise.FILES), Disguise.entries)
        assertEquals(Disguise.DEFAULT, Disguise.atInstall)
        assertEquals(listOf("Notes", "Tools", "Files"), Disguise.entries.drop(1).map { it.fallbackLabel })
    }

    @Test
    fun aliasNamesAreDistinctAndInANeutralPackage() {
        val names = Disguise.entries.map { it.aliasName }
        assertEquals(4, names.toSet().size)
        for (n in names) {
            assertTrue(n.startsWith("app.fl.alias."), n)
            assertFalse(n.contains("vault", ignoreCase = true), n)
            assertFalse(n.contains("nimbus", ignoreCase = true), n)
        }
    }

    @Test
    fun theChosenAliasIsEnabledFirstThenTheOthersAreDisabled() {
        for (target in Disguise.entries) {
            val steps = Disguise.switchSteps(target)
            assertEquals(4, steps.size)
            assertEquals(target, steps.first().disguise)
            assertTrue(steps.first().enable, "the new alias goes on before any goes off")
            assertTrue(steps.drop(1).none { it.enable })
            assertEquals(Disguise.entries.toSet(), steps.map { it.disguise }.toSet())
        }
    }

    @Test
    fun theChoiceReadsBackFromWhichAliasIsOn() {
        for (d in Disguise.entries) {
            assertEquals(d, Disguise.fromEnabled(setOf(d)))
            assertFalse(Disguise.needsRepair(setOf(d)))
        }
    }

    @Test
    fun aSwitchCutShortReadsAsTheNewChoiceAndIsRepaired() {
        // The new alias went on, the old one is not off yet.
        assertEquals(Disguise.NOTES, Disguise.fromEnabled(setOf(Disguise.DEFAULT, Disguise.NOTES)))
        assertEquals(Disguise.NOTES, Disguise.fromEnabled(setOf(Disguise.NOTES, Disguise.TOOLS)))
        assertTrue(Disguise.needsRepair(setOf(Disguise.DEFAULT, Disguise.NOTES)))
        // None on (turned off by hand): the app's own.
        assertEquals(Disguise.DEFAULT, Disguise.fromEnabled(emptySet()))
        assertTrue(Disguise.needsRepair(emptySet()))
    }

    @Test
    fun theRowAndPageSayTheLimitsOfADisguise() {
        val text = Disguise.LIMITS.joinToString(" ")
        assertTrue("Settings" in text && "Apps" in text, "the name in Android's Settings, under Apps")
        assertTrue("com.cairnlabs.app" in text, "the package id")
        assertTrue("Google" in text && "Drive" in text, "Google's consent screen and Drive's list")
        assertTrue("notification" in text, "the notification header")
        assertTrue("camera or microphone" in text && "Quick Settings" in text, "the green dot and Quick Settings (review m5)")
        assertTrue("permission questions" in text && "Play Store" in text, "permission prompts and the Play Store (review m5)")
        assertTrue("screen reader" in text && "recent apps" in text, "the recents card's spoken name (P21.11 F4)")
        assertTrue("Notes or Files" in Disguise.NAME_NOTE, "two apps with the same name (review m6)")
        assertEquals("The app will close to finish the change. Open it again from its new icon.", Disguise.CLOSE_NOTICE)
        assertTrue("home screen shortcut may disappear" in Disguise.SHORTCUT_NOTE)
        assertTrue("find the app under its new name" in Disguise.SHORTCUT_NOTE)
        assertEquals("App icon and name", Disguise.ROW_TITLE)
        assertTrue(Disguise.rowDetail(Disguise.NOTES, "Notes") == "Notes")
        assertEquals("Cairn (default)", Disguise.rowDetail(Disguise.DEFAULT, "Cairn"))
    }

    @Test
    fun noDisguiseNamesAVaultOnItsOwnLabelsAndDescriptions() {
        for (d in Disguise.entries.drop(1)) {
            for (name in listOf("vault", "cairn")) {
                assertFalse(d.fallbackLabel.contains(name, ignoreCase = true))
                assertFalse(d.description.contains(name, ignoreCase = true))
            }
        }
    }

    @Test
    fun theArtIsForTheThreeDisguisesAndNotTheAppsOwn() {
        assertNull(DisguiseArt.of(Disguise.DEFAULT))
        for (d in Disguise.entries.drop(1)) {
            val art = DisguiseArt.of(d)!!
            assertTrue(art.strokes.isNotEmpty(), "$d")
            for (p in art.strokes + art.fills) {
                // Every point inside the 66 dp safe zone of the 108 canvas, less the knobs' own radius.
                val numbers = Regex("""-?\d+(\.\d+)?""").findAll(p).map { it.value.toFloat() }.toList()
                assertTrue(numbers.isNotEmpty())
                if (!p.contains('A')) assertTrue(numbers.all { it in 21f..87f }, "$d: $p")
            }
        }
        assertEquals(3, DisguiseArt.of(Disguise.TOOLS)!!.fills.size)
        assertEquals(setOf(0xFF2E5E5AL, 0xFF39455CL, 0xFF5A4636L), Disguise.entries.drop(1).map { DisguiseArt.of(it)!!.background }.toSet())
    }

    /** The Global Constraint: the same Settings rows in (a) a first vault, (b) a decoy and (c) a parent with a decoy. */
    @Test
    fun theRowIsInEveryAreasProtectionSectionAndOnlyWhereTheHostCanSwitch() {
        fun rowsOf(v: UnlockedVaultV2, disguise: Boolean = true) = settingsOutline(
            fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true,
            coercion = ProtectionModel.of(v.manifest), disguise = disguise,
        )
        val first = AppVaults.create(MemoryFileSystem()).use { rowsOf(it) }
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        val decoyPin = "58392047".encodeToByteArray()
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        val decoy = VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { rowsOf(it) }
        val parent = VaultStoreV2(fs).unlock(AppVaults.pattern, AppVaults.hardware).use { rowsOf(it) }
        for ((name, rows) in listOf("first vault" to first, "decoy" to decoy, "parent" to parent)) {
            assertTrue(rows.indexOf(Disguise.ROW_TITLE) > rows.indexOf(com.cairnlabs.core.ui.VaultGroup.PRIVACY.title), name)
            assertEquals(rows.indexOf(ProtectionModel.DURESS_ROW_TITLE) + 1, rows.indexOf(Disguise.ROW_TITLE), name)
        }
        assertEquals(first, decoy)
        assertEquals(first, parent)
        val noHost = AppVaults.create(MemoryFileSystem()).use { rowsOf(it, disguise = false) }
        assertFalse(Disguise.ROW_TITLE in noHost)
        val noSection = settingsOutline(fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true, coercion = null)
        assertFalse(Disguise.ROW_TITLE in noSection)
    }
}
