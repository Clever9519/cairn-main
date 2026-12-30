package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AREAS_UNSURE
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.engine.v2.settleAreasHeld
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What belongs to the whole phone is told only to a vault that is surely the main one: an area not counted yet is not. */
class SurelyMainTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val deepPin = "9999".encodeToByteArray()
    private val duressPin = "4646".encodeToByteArray()

    private fun phrase(seed: Int) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * seed + 9).toByte() })

    /** The owner, its decoy and the decoy's own decoy. */
    private fun phone(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> phrase(3).use { v.setUpDecoy(TestVaultsV2.otherPin, it, TestVaultsV2.hardware) } }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { v -> phrase(11).use { v.setUpDecoy(deepPin, it, TestVaultsV2.hardware) } }
        return fs
    }

    /** Before its areas are counted, and after. */
    private fun UnlockedVaultV2.beforeAndAfter(): Pair<Boolean, Boolean> {
        val before = isSurelyMain
        settleAreasHeld()
        return before to isSurelyMain
    }

    @Test
    fun theMainVaultIsKnownOnceItsAreasAreCounted() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).close()
        assertTrue(TestVaultsV2.open(fs).use { it.beforeAndAfter().second }, "with no decoy")
        assertTrue(TestVaultsV2.open(phone()).use { it.beforeAndAfter().second }, "with two")
    }

    @Test
    fun nothingIsToldBeforeTheCount() {
        val fs = phone()
        for (pin in listOf(TestVaultsV2.pin, TestVaultsV2.otherPin, deepPin)) assertFalse(TestVaultsV2.open(fs, pin).use { it.beforeAndAfter().first }, pin.decodeToString())
    }

    @Test
    fun aDecoyOpenedByItsOwnPinIsNeverTakenForTheMainVault() {
        val fs = phone()
        assertFalse(TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { it.beforeAndAfter().second })
        assertFalse(TestVaultsV2.open(fs, deepPin).use { it.beforeAndAfter().second }, "nor a decoy's own decoy")
    }

    @Test
    fun areasThatCannotBeToldAreNotTheMainVaults() {
        assertFalse(TestVaultsV2.open(phone()).use { it.areasHeld = AREAS_UNSURE; it.isSurelyMain })
    }

    @Test
    fun aDuressUnlockIsNot() {
        val fs = phone()
        TestVaultsV2.open(fs).use { it.setDuressSecret(duressPin, TestVaultsV2.hardware) }
        assertFalse(TestVaultsV2.open(fs, duressPin).use { it.beforeAndAfter().second })
    }
}
