package com.cairnlabs.core.review

import com.cairnlabs.core.HomeNav
import com.cairnlabs.core.LateNotices
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.RESTORED_NOT_ALL_READ
import com.cairnlabs.core.ui.restoredBody
import com.cairnlabs.core.ui.restoredChecked
import com.cairnlabs.core.ui.restoredSummary
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fix 1 (e43329d8): "Don't erase your other phone yet" is said once, from memory. */
class ReviewRestoreMessageTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** A long restore ends, nobody looks, and the vault locks by itself after 2 minutes (or the screen goes off). */
    @Test
    fun theWarningAfterARestoreOutlivesALock() {
        val nav = HomeNav()
        val late = LateNotices()
        var notice: String? = null
        val area = AppVaults.create(MemoryFileSystem()).use { v ->
            nav.restored = restoredSummary(v, 0, notAllRead = true)
            notice = "the same in the notice"
            v.area
        }
        // AppNav.locked(), which every lock calls (AppNav.attach, from VaultApp).
        val app = File("src/commonMain/kotlin/com/cairnlabs/core/AppNav.kt").readText()
        assertTrue("host.addLockListener {\n        first()\n        locked()\n    }" in app && "val remove = app.attach {" in File("src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText())
        val listener = app.substringAfter("    fun locked() {").substringBefore("\n    }\n")
        assertTrue("notice = null" in listener && "home.locked()" in listener && "lateNotices.holdUnread(home.restored)" in listener.substringBefore("home.locked()"), "the lines this test repeats")
        notice = null
        late.holdUnread(nav.restored)
        nav.locked()
        assertNull(notice)
        // The next unlock.
        assertNotNull(nav.restored ?: late.take(area), "nobody ever hears that photos may be missing and that the other phone must not be erased")
    }

    /** Suspected 3: "Every item was checked." right above "some photos may be missing here". */
    @Test
    fun thePageDoesNotSayThatAllWasCheckedWhenItWasNot() {
        assertEquals("Every item was checked.", restoredChecked(skipped = 0, notAllRead = false))
        assertEquals(restoredBody(2), restoredChecked(skipped = 2, notAllRead = false))
        assertNull(restoredChecked(skipped = 0, notAllRead = true))
        assertEquals("1 could not be restored and was left out.", restoredChecked(skipped = 1, notAllRead = true))
        assertEquals("2 could not be restored and were left out.", restoredChecked(skipped = 2, notAllRead = true))
        val page = File("src/commonMain/kotlin/com/cairnlabs/core/ui/BackupScreens.kt").readText().substringAfter("fun RestoredScreen(").substringBefore("\n}\n")
        assertTrue("restoredChecked(summary.skipped, summary.notAllRead)" in page && "restoredBody(" !in page)
    }

    /** Never in another area, once only, and not at all when it was read ("Open my vault" takes the page away). */
    @Test
    fun theHeldWarningIsForThatAreaOnceAndOnlyWhenItWasNotRead() {
        val late = LateNotices()
        val summary = AppVaults.create(MemoryFileSystem()).use { restoredSummary(it, 0, notAllRead = true) }
        late.holdUnread(summary)
        assertNull(late.take(summary.area + 1), "a decoy says nothing of it")
        assertEquals(RESTORED_NOT_ALL_READ, late.take(summary.area))
        assertNull(late.take(summary.area))
        late.holdUnread(null)
        late.holdUnread(AppVaults.create(MemoryFileSystem()).use { restoredSummary(it, 0) })
        assertNull(late.take(summary.area))
    }
}
