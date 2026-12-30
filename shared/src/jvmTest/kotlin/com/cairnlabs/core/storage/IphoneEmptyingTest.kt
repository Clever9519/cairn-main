package com.cairnlabs.core.storage

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Emptying Recently Deleted from the iPhone's Storage page: only what the question counted goes. */
class IphoneEmptyingTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun onlyTheCountedOnesGo() {
        val c = CloudVault()
        val asked = c.add()
        val since = c.add()
        c.vault.moveToRecentlyDeleted(listOf(asked.id), c.ms)
        val emptying = IphoneEmptying(StorageModel(c.vault, c.disk, worker = { it() }, main = { it() }, now = c.now))
        emptying.empty()
        assertEquals(1, c.vault.recentlyDeleted.size, "no question, nothing goes")
        assertEquals(1, emptying.ask())
        c.vault.moveToRecentlyDeleted(listOf(since.id), c.ms)
        emptying.empty()
        assertEquals(listOf(since.id), c.vault.recentlyDeleted.map { it.id })
        emptying.empty()
        assertEquals(1, c.vault.recentlyDeleted.size, "one answer for one question")
        c.vault.lock()
    }
}
