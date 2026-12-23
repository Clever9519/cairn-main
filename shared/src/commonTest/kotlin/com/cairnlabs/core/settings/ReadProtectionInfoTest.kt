package com.cairnlabs.core.settings

import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P21.11 F2: About security stayed on "Reading…" because the open vault's header was read as format 2. */
class ReadProtectionInfoTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun readsTheUnlockCostFromTheVaultTheAppOpens() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).close()
        assertEquals(
            ProtectionInfo(HardwareSecurityLevel.STRONGBOX, AppVaults.PARAMETERS.memLimit, AppVaults.PARAMETERS.opsLimit),
            readProtectionInfo(fs) { HardwareSecurityLevel.STRONGBOX },
        )
    }

    @Test
    fun aKeyStorageThatCannotBeAskedStillShowsTheCost() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).close()
        val info = readProtectionInfo(fs) { error("the Keystore could not say") }
        assertNull(info.keyStorage)
        assertEquals(AppVaults.PARAMETERS.memLimit, info.memoryBytes)
    }
}
