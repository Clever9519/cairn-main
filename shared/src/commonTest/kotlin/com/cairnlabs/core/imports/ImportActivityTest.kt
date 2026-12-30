package com.cairnlabs.core.imports

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** P16.5: the gallery shows one import and never starts a second while one runs. */
class ImportActivityTest {

    private val vault by lazy { AppVaults.create(MemoryFileSystem()) }
    private val queued = ArrayList<() -> Unit>()

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @AfterTest
    fun tearDown() = vault.close()

    /** [hold] queues the work, so a started import stays running. */
    private fun model(hold: Boolean) = ImportModel(
        vault, { _, _ -> ImportItemResult.FAILED }, { if (hold) queued += it else it() }, { it() },
        holdIdle = { ({}) }, onAdded = {},
    )

    @Test
    fun aFinishedShareDoesNotHideARunningPicker() {
        val picker = model(hold = true)
        val share = model(hold = false)
        share.start(listOf("x"))
        assertTrue(share.finished)
        assertSame(share, ImportActivity.shown(picker, share))
        picker.start(listOf("y"))
        assertTrue(picker.running)
        assertSame(picker, ImportActivity.shown(picker, share), "the running one, with its Stop button")
    }

    @Test
    fun nothingShownWhenNothingRanAndNoSecondImportStartsWhileOneRuns() {
        val picker = model(hold = false)
        val share = model(hold = true)
        assertNull(ImportActivity.shown(picker, share))
        assertTrue(ImportActivity.canStart(picker, share))
        share.start(listOf("x"))
        assertFalse(ImportActivity.canStart(picker, share), "Add and Save wait for the running import")
        assertSame(share, ImportActivity.shown(picker, share))
    }

    /** The Files tab's import is a third: while any of the three runs, none of the others may start. */
    @Test
    fun aThirdImportBlocksAndIsBlockedLikeTheOthers() {
        val picker = model(hold = false)
        val share = model(hold = false)
        val files = model(hold = true)
        assertTrue(ImportActivity.canStart(picker, share, files))
        files.start(listOf("z"))
        assertFalse(ImportActivity.canStart(picker, share, files), "the photo picker and a share wait for the files import")
        assertSame(files, ImportActivity.shown(picker, share, files))
        val idle = model(hold = true)
        assertTrue(ImportActivity.canStart(picker, share, idle))
        idle.start(listOf("w"))
        assertFalse(ImportActivity.canStart(idle, share, files), "the files import waits for a running one too")
    }

    @Test
    fun theLastFinishedIsShownWhenNoneRuns() {
        val picker = model(hold = false)
        val share = model(hold = false)
        val files = model(hold = false)
        picker.start(listOf("x"))
        files.start(listOf("y"))
        assertSame(files, ImportActivity.shown(picker, share, files))
        files.dismiss()
        assertSame(picker, ImportActivity.shown(picker, share, files))
    }
}
