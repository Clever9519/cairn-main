package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.ItemContainerFormat
import com.cairnlabs.core.crypto.KeySlots
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.readAll
import com.cairnlabs.core.engine.TestVaults.source
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.VaultAttemptsCodec
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The vault engine end to end, on the in-memory filesystem (so also on the device). */
class VaultEngineTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    // ---- Create and open ----------------------------------------------------

    @Test
    fun createLaysOutTheVaultAndOpensWithPatternAndPhrase() {
        val fs = MemoryFileSystem()
        val store = VaultStore(fs)
        assertFalse(store.exists())
        TestVaults.create(fs).use { vault ->
            assertEquals(1, vault.manifest.generation)
            assertTrue(vault.manifest.items.isEmpty())
        }
        assertTrue(store.exists())
        assertEquals(
            listOf("vault/manifest", "vault/vault.attempts", "vault/vault.hdr", "vault/vault.state"),
            fs.allFiles(),
        )
        for (dir in listOf("vault/files", "vault/thumbs", "vault/tmp")) assertTrue(fs.isDirectory(dir))
        assertFalse(fs.exists("vault.new"))
        assertEquals(VaultAttemptsCodec.ZERO, store.readAttempts())

        TestVaults.open(fs).use { assertEquals(1, it.manifest.generation) }
        TestVaults.phrase().use { phrase -> store.openWithRecoveryPhrase(phrase).use { assertEquals(1, it.manifest.generation) } }
    }

    @Test
    fun unlockIsSlotZeroAndRecoveryIsSlotOne() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val header = VaultHeader.decode(fs.readBytes("vault/vault.hdr"))
        val p = header.unlockParameters
        val unlockKey = UnlockPath.deriveUnlockKey(TestVaults.pattern, header.vaultId, header.unlockSalt, p.opsLimit, p.memLimit, TestVaults.hardware)
        val unlock = KeySlots.findSlot(unlockKey, header.slotTable, header.vaultId, header.unlockSalt, p.opsLimit, p.memLimit)
        unlockKey.close()
        assertEquals(0, unlock!!.index)
        val recoveryKey = TestVaults.phrase().use { it.deriveRecoveryKey(header.recoverySalt, header.recoveryParameters) }
        val r = header.recoveryParameters
        val recovery = KeySlots.findSlot(recoveryKey, header.slotTable, header.vaultId, header.recoverySalt, r.opsLimit, r.memLimit)
        recoveryKey.close()
        assertEquals(1, recovery!!.index)
        assertTrue(unlock.vmk.contentEquals(recovery.vmk), "both slots wrap the same VMK")
        unlock.vmk.close()
        recovery.vmk.close()
    }

    @Test
    fun createNeverReplacesAnExistingVault() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val before = fs.readBytes("vault/vault.hdr")
        assertFailsWith<VaultAlreadyExistsException> { TestVaults.create(fs) }
        assertContentEquals(before, fs.readBytes("vault/vault.hdr"))
    }

    @Test
    fun wrongCredentialsAndNoVault() {
        val fs = MemoryFileSystem()
        assertFailsWith<VaultNotFoundException> { TestVaults.open(fs) }
        TestVaults.create(fs).close()
        val store = VaultStore(fs)
        assertEquals(
            WrongCredentialException.Credential.PATTERN,
            assertFailsWith<WrongCredentialException> { store.openWithPattern(TestVaults.wrongPattern, TestVaults.hardware) }.credential,
        )
        assertFailsWith<WrongCredentialException> { store.openWithPattern(TestVaults.pattern, FakeHardwareSecret(ByteArray(32) { 8 })) }
        assertEquals(
            WrongCredentialException.Credential.RECOVERY_PHRASE,
            assertFailsWith<WrongCredentialException> { TestVaults.wrongPhrase().use { store.openWithRecoveryPhrase(it) } }.credential,
        )
    }

    // ---- Items ----------------------------------------------------------------

    @Test
    fun addReadReopenDelete() {
        val fs = MemoryFileSystem()
        val bytes = content(150_000) // three chunks, the last one partial
        val thumb = content(5_000, seed = 9)
        val added = TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(bytes), thumb)
            assertEquals(2, vault.manifest.generation)
            assertEquals(150_000, item.plaintextSize)
            assertNotNull(item.thumbId)
            assertContentEquals(bytes, readAll(vault, item))
            assertContentEquals(thumb, vault.readThumbnail(item.id))
            item
        }
        assertTrue(fs.exists("vault/files/${added.id.toHex()}.blob"))
        assertTrue(fs.exists("vault/thumbs/${added.thumbId!!.toHex()}.thumb"))
        assertEquals(ItemContainerFormat.containerSize(150_000), fs.size("vault/files/${added.id.toHex()}.blob"))
        assertTrue(fs.list("vault/tmp").isEmpty())

        TestVaults.open(fs).use { vault ->
            assertEquals(listOf(added), vault.manifest.items)
            assertContentEquals(bytes, readAll(vault, added))
            vault.deleteItem(added.id)
            assertEquals(3, vault.manifest.generation)
            assertTrue(vault.manifest.items.isEmpty())
            assertFailsWith<ItemNotFoundException> { vault.openItem(added.id) }
            assertFailsWith<ItemNotFoundException> { vault.deleteItem(added.id) }
        }
        assertTrue(fs.list("vault/files").isEmpty())
        assertTrue(fs.list("vault/thumbs").isEmpty())
        TestVaults.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
    }

    @Test
    fun emptyItemAndNoThumbnail() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            val item = vault.addItem(photo(), source(ByteArray(0)), thumbnail = null)
            assertEquals(0, item.plaintextSize)
            assertNull(item.thumbId)
            assertNull(vault.readThumbnail(item.id))
            assertContentEquals(ByteArray(0), readAll(vault, item))
        }
    }

    @Test
    fun deleteCommitsTheManifestThenDestroysTheKeyThenUnlinks() {
        val disk = MemoryFileSystem()
        val item = TestVaults.create(disk).use { it.addItem(photo(), source(content(1000)), content(100)) }
        val blob = "vault/files/${item.id.toHex()}.blob"
        val originalKey = disk.readBytes(blob).copyOfRange(80, 128)

        val log = mutableListOf<String>()
        val recorder = object : VaultFileSystem by disk {
            override fun rename(from: String, to: String) { log += "rename $to"; disk.rename(from, to) }
            override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
                log += "overwrite $path @$position+${bytes.size}"
                assertTrue(!bytes.contentEquals(originalKey))
                disk.overwriteDurably(path, position, bytes)
            }
            override fun delete(path: String) { log += "delete $path"; disk.delete(path) }
        }
        TestVaults.open(recorder).use { it.deleteItem(item.id) }

        val manifestRenamed = log.indexOf("rename vault/manifest")
        val stateCommitted = log.lastIndexOf("rename vault/vault.state")
        val overwrite = log.indexOf("overwrite $blob @80+48")
        val unlink = log.indexOf("delete $blob")
        assertTrue(manifestRenamed in 0 until stateCommitted, log.toString())
        assertTrue(stateCommitted < overwrite, "the manifest drops the item before its key is destroyed: $log")
        assertTrue(overwrite < unlink, "the key is destroyed before the file is unlinked: $log")
        assertTrue(log.any { it.startsWith("overwrite vault/thumbs/") })
    }

    @Test
    fun everyRenameInACommitIsSyncedBeforeTheNextOne() {
        // Spec §9 / N-1. A power-cut model cannot show two unsynced renames
        // reaching storage in the wrong order, so the order is pinned here:
        // each rename into vault/ is followed at once by a sync of vault/,
        // and the containers' folders are synced before the manifest moves.
        val disk = MemoryFileSystem()
        TestVaults.create(disk).close()
        val log = mutableListOf<String>()
        val recorder = object : VaultFileSystem by disk {
            override fun rename(from: String, to: String) { log += "rename $to"; disk.rename(from, to) }
            override fun syncDirectory(path: String) { log += "sync $path"; disk.syncDirectory(path) }
        }
        val item = TestVaults.open(recorder).use { it.addItem(photo(), source(content(10)), content(5)) }
        val blob = "rename vault/files/${item.id.toHex()}.blob"
        val thumb = "rename vault/thumbs/${item.thumbId!!.toHex()}.thumb"
        assertEquals(
            listOf(
                blob, thumb, "sync vault/files", "sync vault/thumbs",
                "rename vault/vault.state", "sync vault",
                "rename vault/manifest", "sync vault",
                "rename vault/vault.state", "sync vault",
            ),
            log,
        )
    }

    @Test
    fun everyMtimeInsideTheVaultIsTheFixedValue() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).use { vault ->
            vault.addItem(photo(), source(content(70_000)), content(10))
            vault.addItem(photo(), source(content(10)), null)
        }
        for (path in fs.allFiles() + listOf("vault", "vault/files", "vault/thumbs", "vault/tmp")) {
            assertEquals(VaultPaths.FIXED_MTIME, fs.modifiedTime(path), path)
        }
    }

    // ---- Rollback (spec §7) -----------------------------------------------------

    @Test
    fun anOlderManifestIsARollback() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val oldManifest = fs.readBytes("vault/manifest")
        TestVaults.open(fs).use { it.addItem(photo(), source(content(10)), null) }
        fs.writeDurably("vault/manifest", oldManifest)
        assertFailsWith<RollbackDetectedException> { TestVaults.open(fs) }
    }

    @Test
    fun aChangedHeaderIsARollbackEvenWhenItsSlotStillOpens() {
        // An attacker edits an unused slot and recomputes header_crc32, which
        // anyone can: the CRC passes and slot 0 still opens, but the header no
        // longer matches its hash in vault.state (§7.1 step 4).
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val header = fs.readBytes("vault/vault.hdr")
        header[96 + 7 * 128] = (header[96 + 7 * 128].toInt() xor 1).toByte()
        VaultCrypto.u32(VaultHeader.checksum(header)).copyInto(header, 92)
        fs.writeDurably("vault/vault.hdr", header)
        assertFailsWith<RollbackDetectedException> { TestVaults.open(fs) }
    }

    @Test
    fun aWholeConsistentOlderSnapshotOpensAsSpecSevenThreeAdmits() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val snapshot = fs.copy()
        TestVaults.open(fs).use { it.addItem(photo(), source(content(10)), null) }
        // §7.3: replacing the whole directory with an older consistent copy cannot be detected.
        TestVaults.open(snapshot).use { assertEquals(1, it.manifest.generation) }
    }

    // ---- Damage is never a wrong guess (spec §2.1) -------------------------------

    @Test
    fun missingOrBrokenFilesAreDamageNotWrongCredentials() {
        fun damaged(break_: (MemoryFileSystem) -> Unit): DamagedVaultException {
            val fs = MemoryFileSystem()
            TestVaults.create(fs).close()
            break_(fs)
            return assertFailsWith<DamagedVaultException> { TestVaults.open(fs) }
        }
        damaged { it.delete("vault/vault.hdr") }.let {
            assertEquals(DamagedVaultException.Part.HEADER, it.part)
            assertEquals(DamagedVaultException.Reason.MISSING, it.reason)
        }
        damaged { fs -> fs.writeDurably("vault/vault.hdr", fs.readBytes("vault/vault.hdr").also { it[30] = (it[30] + 1).toByte() }) }
            .let { assertEquals(DamagedVaultException.Reason.BAD_CHECKSUM, it.reason) }
        // N-5: a flipped bit in the slot table is damage too — in slot 0's
        // sealed VMK, which the pattern opens, and in unused slot 5.
        for (offset in listOf(96 + 30, 96 + 5 * 128 + 10)) {
            damaged { fs -> fs.writeDurably("vault/vault.hdr", fs.readBytes("vault/vault.hdr").also { it[offset] = (it[offset].toInt() xor 1).toByte() }) }
                .let { assertEquals(DamagedVaultException.Reason.BAD_CHECKSUM, it.reason, "offset $offset") }
        }
        damaged { it.delete("vault/vault.state") }.let { assertEquals(DamagedVaultException.Part.STATE, it.part) }
        damaged { it.writeDurably("vault/vault.state", ByteArray(240)) }.let { assertEquals(DamagedVaultException.Part.STATE, it.part) }
        damaged { fs -> fs.writeDurably("vault/vault.state", fs.readBytes("vault/vault.state").also { it[100] = (it[100] + 1).toByte() }) }
            .let { assertEquals(DamagedVaultException.Reason.FAILED_TO_OPEN, it.reason) }
        damaged { it.delete("vault/manifest") }.let { assertEquals(DamagedVaultException.Part.MANIFEST, it.part) }
    }

    // ---- Lock -------------------------------------------------------------------

    @Test
    fun lockWipesKeysAndRefusesEverything() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val item = vault.addItem(photo(), source(content(10)), content(10))
        vault.lock()
        assertTrue(vault.isLocked)
        vault.lock() // idempotent
        assertFailsWith<VaultLockedException> { vault.addItem(photo(), source(content(10)), null) }
        assertFailsWith<VaultLockedException> { vault.deleteItem(item.id) }
        assertFailsWith<VaultLockedException> { vault.openItem(item.id) }
        assertFailsWith<VaultLockedException> { vault.readThumbnail(item.id) }
        assertFailsWith<VaultLockedException> { vault.sweepOrphans() }
    }

    @Test
    fun lockClosesItemsLeftOpen() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val item = vault.addItem(photo(), source(content(200_000)), null)
        val opened = vault.openItem(item.id)
        opened.reader.readChunk(0)
        vault.lock()
        assertFailsWith<IllegalStateException>("the content key was wiped") { opened.reader.readChunk(1) }
        opened.close() // closing again is harmless
    }

    @Test
    fun lockDuringAnAddLeavesNothingBroken() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        var reads = 0
        val lockingSource = com.cairnlabs.core.io.ByteSource { into ->
            if (++reads == 3) vault.lock() // lock between chunks, mid-item
            into.fill(1)
            into.size
        }
        assertFailsWith<VaultLockedException> { vault.addItem(photo(), lockingSource, null) }
        assertTrue(fs.list("vault/files").isEmpty(), "nothing reached files/")
        TestVaults.open(fs).use { assertTrue(it.manifest.items.isEmpty()) }
    }

    // ---- Sweeps and the lockout counter ----------------------------------------

    @Test
    fun launchSweepEmptiesTmpAndRemovesAHalfMadeVault() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        fs.writeDurably("vault/tmp/manifest", byteArrayOf(1))
        fs.createDirectories("vault/tmp/odd")
        fs.createDirectories("vault.new/files")
        fs.writeDurably("vault.new/vault.hdr", byteArrayOf(2))
        VaultStore(fs).launchSweep()
        assertTrue(fs.list("vault/tmp").isEmpty())
        assertFalse(fs.exists("vault.new"))
        TestVaults.open(fs).close()
    }

    @Test
    fun sweepOrphansRemovesOnlyUnnamedContainers() {
        val fs = MemoryFileSystem()
        val vault = TestVaults.create(fs)
        val kept = vault.addItem(photo(), source(content(10)), content(10))
        val orphan = ObjectId.random()
        fs.writeDurably("vault/files/${orphan.toHex()}.blob", ByteArray(200))
        fs.writeDurably("vault/thumbs/${orphan.toHex()}.thumb", ByteArray(200))
        fs.writeDurably("vault/files/not-a-container.txt", ByteArray(3))
        assertEquals(2, vault.sweepOrphans())
        assertEquals(
            listOf("${kept.id.toHex()}.blob", "not-a-container.txt"),
            fs.list("vault/files"),
        )
        assertEquals(listOf("${kept.thumbId!!.toHex()}.thumb"), fs.list("vault/thumbs"))
        assertEquals(0, vault.sweepOrphans())
        vault.close()
    }

    @Test
    fun attemptsRoundTripAndFailClosedWhenMissing() {
        val fs = MemoryFileSystem()
        TestVaults.create(fs).close()
        val store = VaultStore(fs)
        store.writeAttempts(AttemptsState.Known(4, bootCount = 7, lockoutStartedAt = 1_900_000, lockoutMs = 60_000))
        assertEquals(AttemptsState.Known(4, bootCount = 7, lockoutStartedAt = 1_900_000, lockoutMs = 60_000), store.readAttempts())
        fs.delete("vault/vault.attempts")
        assertEquals(AttemptsState.Damaged, store.readAttempts())
    }

    @Test
    fun sweepTemporaryDirectoryEmptiesIt() {
        val fs = MemoryFileSystem()
        fs.createDirectories("share/x")
        fs.writeDurably("share/a.jpg", byteArrayOf(1))
        sweepTemporaryDirectory(fs, "share")
        assertTrue(fs.list("share").isEmpty())
        sweepTemporaryDirectory(fs, "absent")
    }
}
