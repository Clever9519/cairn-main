package com.cairnlabs.core.upgrade

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.VaultFolder
import com.cairnlabs.core.engine.upgrade.UpgradeV1
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P14.7c: the upgrade screen's logic, run inline. */
class UpgradeFlowTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private lateinit var fs: MemoryFileSystem
    private var done: UnlockedVaultV2? = null
    private var stopped = 0
    private val secrets = mutableListOf<SecretBytes>()
    /** Work held back, to run when the test says (null: run at once). */
    private var held: MutableList<() -> Unit>? = null

    private fun v1Vault(items: Int = 3): MemoryFileSystem {
        val disk = MemoryFileSystem()
        TestVaults.create(disk).use { v -> repeat(items) { v.addItem(TestVaults.photo(), TestVaults.source(TestVaults.content(30_000, it)), TestVaults.content(500, it)) } }
        return disk
    }

    private fun flow(disk: MemoryFileSystem = v1Vault()): UpgradeFlow {
        fs = disk
        val secret = SecretBytes.of(TestVaults.pattern).also { secrets += it }
        return UpgradeFlow(
            engine = UpgradeV1(fs),
            v1 = TestVaults.open(fs),
            secret = secret,
            hardware = { TestVaults.hardware },
            worker = { task -> held?.add(task) ?: task() },
            main = { it() },
            onDone = { done = it },
            onStopped = { stopped++ },
            fingerprintWasOn = false,
        )
    }

    private fun words() = TestVaults.phrase().use { it.words() }

    @Test
    fun theUpgradeRunsAtTheFirstUnlock() {
        val f = flow()
        assertEquals(3, f.itemCount)
        f.start()
        f.phraseEntered(words())
        assertEquals(UpgradeStep.DONE, f.step)
        assertEquals(1f, f.progress)
        f.openVault()
        val vault = assertNotNull(done)
        assertEquals(3, vault.manifest.items.size)
        vault.lock()
        assertEquals(VaultFolder.V2, VaultFolder.detect(fs))
        assertTrue(secrets.all { it.isClosed }, "the secret is wiped")
        VaultStoreV2(fs).unlock(TestVaults.pattern, TestVaults.hardware).close()
    }

    @Test
    fun upgradedVaultRemindsAfter30Days() {
        val f = flow()
        f.start()
        f.phraseEntered(words())
        assertEquals(UpgradeStep.DONE, f.step)
        f.openVault()
        val vault = assertNotNull(done)
        val settings = assertNotNull(vault.manifest.areaSettings)
        assertEquals(30L, settings.backupReminderDays)
        assertEquals(0L, settings.gallerySort)
        assertEquals(0L, settings.galleryFilter)
        assertNull(settings.camera, "the upgrade carries no camera settings, and adding the reminder must not invent any")
        vault.lock()
    }

    @Test
    fun aWrongPhraseWritesNothing() {
        val f = flow()
        val before = fs.allFiles().associateWith { fs.readBytes(it).toList() }
        f.start()
        f.phraseEntered(TestVaults.wrongPhrase().use { it.words() })
        assertEquals(UpgradeStep.PHRASE, f.step)
        assertTrue(f.wrongPhrase)
        assertEquals(before, fs.allFiles().associateWith { fs.readBytes(it).toList() })
        // And the right one still works afterwards.
        f.phraseEntered(words())
        assertEquals(UpgradeStep.DONE, f.step)
        f.openVault()
        done!!.lock()
    }

    @Test
    fun lockingMidUpgradeLeavesTheV1VaultWhole() {
        val f = flow()
        f.start()
        held = mutableListOf()
        f.phraseEntered(words()) // the phrase check is held
        held!!.removeFirst()()   // phrase checked; the space and readability checks are held
        held!!.removeFirst()()   // checks done; the run is held
        assertEquals(UpgradeStep.RUNNING, f.step)
        f.cancel()               // the app left the screen
        assertEquals(1, stopped)
        held!!.removeFirst()()   // the run starts after the old vault locked: it stops at once
        assertNull(done)
        UpgradeV1.launchSweep(fs)
        assertEquals(VaultFolder.V1, VaultFolder.detect(fs))
        assertFalse(fs.exists(VaultEraser.UPGRADE))
        TestVaults.open(fs).use { assertEquals(3, it.manifest.items.size) }
        assertTrue(secrets.all { it.isClosed })
    }

    @Test
    fun noPhraseMakesANewOneToWriteDown() {
        val f = flow()
        f.start()
        f.noPhrase()
        assertEquals(UpgradeStep.NEW_PHRASE, f.step)
        val shown = f.newWords!!
        f.newPhraseWrittenDown()
        f.checkNewPhrase(shown.mapIndexed { i, w -> if (i == 3) "abandon" else w })
        assertEquals(setOf(3), f.wrongPositions)
        f.checkNewPhrase(shown)
        assertEquals(UpgradeStep.DONE, f.step)
        f.openVault()
        done!!.lock()
        // The new phrase opens the upgraded vault; the old one no longer does.
        com.cairnlabs.core.crypto.RecoveryPhrase.fromWords(shown).use { VaultStoreV2(fs).unlockWithPhrase(it).close() }
        TestVaults.phrase().use { p -> assertTrue(runCatching { VaultStoreV2(fs).unlockWithPhrase(p) }.isFailure) }
    }

    @Test
    fun notEnoughSpaceSaysHowMuch() {
        val disk = v1Vault()
        disk.usable = 1_000
        val f = flow(disk)
        f.start()
        f.phraseEntered(words())
        assertEquals(UpgradeStep.NO_SPACE, f.step)
        assertTrue(f.neededBytes > 90_000)
        assertEquals(1_000, f.availableBytes)
        disk.usable = Long.MAX_VALUE
        f.checkSpaceAgain()
        assertEquals(UpgradeStep.DONE, f.step)
        f.openVault()
        done!!.lock()
    }

    @Test
    fun unreadableItemsAreNamed() {
        val disk = v1Vault()
        val damaged = TestVaults.open(disk).use { it.manifest.items[1].id }
        disk.overwriteDurably("vault/files/${damaged.toHex()}.blob", 200, ByteArray(16) { 9 })
        val f = flow(disk)
        f.start()
        f.phraseEntered(words())
        assertEquals(UpgradeStep.UNREADABLE, f.step)
        assertEquals(listOf(damaged), f.unreadable)
        f.leaveOutUnreadable()
        assertEquals(UpgradeStep.DONE, f.step)
        f.openVault()
        done!!.use { assertEquals(2, it.manifest.items.size) }
    }
}
