package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P25.3 (UI audit finding 8): the Lock button sits at the same place on all five tabs. Each tab's top bar ends with
 * Lock then either its ⋮ ([MoreMenu]) or the empty [MoreSlot], so the Lock button is always second from the right.
 */
class LockSlotSourceTest {

    private val ui: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set"))
        .parentFile.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    private val lockCall = "LockButton(onLock = onLock, onLockdown = onLockdown)"

    @Test
    fun everyTabsLockButtonIsFollowedByItsMenuOrTheEmptySlot() {
        val tabs = listOf("GalleryScreen.kt", "AudioScreens.kt", "FileScreens.kt", "NoteScreens.kt", "SettingsScreens.kt")
        for (name in tabs) {
            val text = ui.resolve(name).readText().replace("\r\n", "\n")
            val at = text.indexOf(lockCall)
            assertTrue(at >= 0, "$name draws the Lock button")
            assertEquals(at, text.lastIndexOf(lockCall), "$name draws it once")
            // The next thing drawn after Lock: its menu or the slot. Comments and the menu's entries may sit between,
            // but no other button.
            val after = text.substring(at + lockCall.length)
            val end = listOf(after.indexOf("MoreMenu("), after.indexOf("MoreSlot()")).filter { it >= 0 }.minOrNull()
            assertTrue(end != null && end < 1_000, "$name: Lock is followed by MoreMenu or MoreSlot")
            val between = after.substring(0, end!!)
            for (other in listOf("VaultIconButton(", "Icon(", "LockButton(", "}\n            }")) {
                assertTrue(other !in between, "$name: \"$other\" between Lock and its menu or slot")
            }
        }
    }
}
