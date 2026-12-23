package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.io.MemoryFileSystem
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** P10.6d, review focus 1: the seal at lock never waits on a change holding the vault's change lock (rule 5). */
class BackupSetsLockTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun sealAtLockDoesNotWaitForAChange() {
        val store = BackupSetStore(MemoryFileSystem())
        val sets = BackupSets(store, clock = { 1_763_300_000_000L })
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            v.addItem(photo(), source(content(20_000, 1)), content(300, 1))
            sets.startSet(v)
            v.addItem(photo(), source(content(21_000, 2)), content(300, 2))

            val inside = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = thread { v.change { inside.countDown(); release.await(10, TimeUnit.SECONDS) } }
            try {
                assertTrue(inside.await(5, TimeUnit.SECONDS), "the other thread holds the change lock")
                var task: (() -> Unit)? = null
                val sealer = thread { task = sets.sealAtLock(v) }
                sealer.join(2_000)
                assertFalse(sealer.isAlive, "sealAtLock returned while the change lock was held")
                assertNotNull(task, "and it sealed the change").invoke()
                assertEquals(2, assertNotNull(store.read()).headGeneration)
            } finally {
                release.countDown()
                holder.join(5_000)
            }
        }
    }
}
