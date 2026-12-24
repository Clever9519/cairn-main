package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.FakeKeychain
import com.cairnlabs.core.crypto.KeychainCodes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.4 decision 3: the iPhone's full erase and auto-wipe delete every Keychain item of the app, and so does finishing
 * an erase cut short at launch. Nothing is deleted when there is no erase to finish.
 */
class IosVaultEraserTest {

    private lateinit var files: MemoryFileSystem
    private lateinit var keychain: FakeKeychain

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        files = MemoryFileSystem()
        keychain = FakeKeychain()
        keychain.write(KeychainCodes.ACCOUNT_DEVICE_KEY, ByteArray(8) { 1 }, KeychainCodes.PROTECTION_DEVICE_KEY)
        keychain.write(KeychainCodes.ACCOUNT_FACE_ID, ByteArray(32) { 2 }, KeychainCodes.PROTECTION_FACE_ID)
    }

    @Test
    fun eraseDeletesEveryKeychainItemAndTheVault() {
        AppVaults.create(files).close()
        com.cairnlabs.core.files.OriginalsChoice(files).write(offers = false)
        // P33.22: Get Started's ticks go too, so nothing says that a vault was here.
        com.cairnlabs.core.guide.GuideStore(files).write(com.cairnlabs.core.guide.GuideState(finished = true))
        assertTrue(files.exists(VaultPaths.LIVE))
        assertTrue(iosVaultEraser(files, keychain).erase())
        assertEquals(1, keychain.deleteAlls)
        assertTrue(keychain.items.isEmpty())
        assertTrue(com.cairnlabs.core.files.OriginalsChoice(files).offers())
        assertFalse(files.exists(com.cairnlabs.core.guide.GuideStore.PATH))
        assertFalse(files.exists(VaultPaths.LIVE))
        assertFalse(files.exists(VaultEraser.PENDING))
    }

    @Test
    fun anEraseCutShortIsFinishedWithTheKeychain() {
        AppVaults.create(files).close()
        files.writeDurably(VaultEraser.PENDING, byteArrayOf(0x56, 0x57, 0x50, 1))
        var forgotten = 0
        assertTrue(iosVaultEraser(files, keychain) { forgotten++ }.finishIfPending())
        assertEquals(1, forgotten, "the backup set and the folder's permission go too")
        assertEquals(1, keychain.deleteAlls)
        assertTrue(keychain.items.isEmpty())
        assertFalse(files.exists(VaultPaths.LIVE))
    }

    @Test
    fun noEraseToFinishDeletesNothing() {
        AppVaults.create(files).close()
        assertFalse(iosVaultEraser(files, keychain).finishIfPending())
        assertEquals(0, keychain.deleteAlls)
        assertEquals(2, keychain.items.size)
        assertTrue(files.exists(VaultPaths.LIVE))
    }
}
