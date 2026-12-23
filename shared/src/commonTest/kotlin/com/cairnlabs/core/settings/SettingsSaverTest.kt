package com.cairnlabs.core.settings

import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P12.3b 2.6: a settings change that cannot be written is put back, so the switch never shows what the file lacks. */
class SettingsSaverTest {

    private val off = AppSettings()
    private val on = off.copy(autoWipe = true)

    private class Host(fs: FailingFileSystem) {
        val disk = fs
        val store = AppSettingsStore(fs)
        var current = AppSettings()
        val applied = mutableListOf<AppSettings>()
        val io = mutableListOf<() -> Unit>()
        val main = mutableListOf<() -> Unit>()
        val saver = SettingsSaver(store, { current }, { current = it; applied += it }, { io += it }, { main += it })

        fun runIo() = io.toList().also { io.clear() }.forEach { it() }
        fun runMain() = main.toList().also { main.clear() }.forEach { it() }
    }

    @Test
    fun aSavedChangeStaysAndIsOnDisk() {
        val h = Host(FailingFileSystem(MemoryFileSystem()))
        var told: AppSettings? = null
        h.saver.save(on) { told = it }
        assertEquals(on, h.current, "applied at once")
        h.runIo()
        h.runMain()
        assertEquals(on, h.current)
        assertEquals(on, h.store.read())
        assertNull(told)
    }

    @Test
    fun aChangeThatCannotBeWrittenIsPutBackAndTheScreenIsTold() {
        val h = Host(FailingFileSystem(MemoryFileSystem()))
        h.disk.failWrites = true
        var told: AppSettings? = null
        h.saver.save(on) { told = it }
        assertEquals(on, h.current)
        h.runIo()
        h.runMain()
        assertEquals(off, h.current, "the auto-wipe is off again, as the file says")
        assertEquals(off, told)
        assertEquals(listOf(on, off), h.applied, "the idle timeout and the panic sensor follow it back")
        assertFalse(h.store.read().autoWipe)
    }

    @Test
    fun aNewerChangeIsNeverPutBackForAnOlderOnesFailure() {
        val h = Host(FailingFileSystem(MemoryFileSystem()))
        h.disk.failWrites = true
        var told = false
        h.saver.save(on) { told = true }
        h.runIo()
        h.disk.failWrites = false
        val newer = on.copy(idleMinutes = 1)
        h.saver.save(newer)
        h.runMain()
        assertEquals(newer, h.current, "the newer change stands")
        assertFalse(told)
        h.runIo()
        assertEquals(newer, h.store.read())
    }

    @Test
    fun twoChangesFailingInARowGoBackToWhatTheFileSays() {
        val h = Host(FailingFileSystem(MemoryFileSystem()))
        h.disk.failWrites = true
        val told = mutableListOf<AppSettings>()
        h.saver.save(on) { told += it }
        h.saver.save(on.copy(idleMinutes = 1)) { told += it }
        h.runIo()
        h.runMain()
        assertEquals(off, h.current, "not the first change, which was never written")
        assertEquals(listOf(off), told, "said once, for the change still on screen")
    }

    @Test
    fun theMessageSaysWhatHappened() {
        assertTrue("back as it was" in SettingsSaver.NOT_SAVED)
        assertTrue("storage is full" in SettingsSaver.NOT_SAVED)
    }
}
