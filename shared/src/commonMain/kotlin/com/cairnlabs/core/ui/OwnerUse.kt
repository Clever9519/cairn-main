package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import com.cairnlabs.core.session.OwnerUse

/*
 * "Lock after no touch" counts from the last time the owner used the app. The Activity sees touches in the app's main
 * window only: a dialog, a sheet, a page over the app and a menu are windows of their own, and the phone's keyboard is
 * another app's. This file is how those are counted too:
 * - [WindowCountsAsUse] in the shared sheet, dialog and full page;
 * - [countsAsUse] on the shared menu ([VaultMenu]), whose window offers nothing to listen on;
 * - [TypingCountsAsUse] once, around the whole app; it reaches the text fields in every window.
 * A new window goes through one of the shared four: `OwnerUseSourceTest` fails on any other.
 *
 * Only that something was touched or typed is told, never what. Nothing is kept but the time, in the lock manager.
 */

/** Where use is reported ([com.cairnlabs.core.AppHost.ownerUsed]). Outside the vault's app (the locked camera), nowhere. */
internal val LocalOwnerUse = staticCompositionLocalOf<(OwnerUse) -> Unit> { {} }

/** Inside the content of a dialog, a sheet or a page window: every touch and key in that window counts. */
@Composable
internal expect fun WindowCountsAsUse()

/** What is typed on the phone's keyboard into any text field in [content] counts, for the idle lock only. */
@Composable
internal expect fun TypingCountsAsUse(content: @Composable () -> Unit)

/** Touches and keys inside this count. It only watches: nothing is consumed. */
internal fun Modifier.countsAsUse(used: (OwnerUse) -> Unit): Modifier = this
    .onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) used(OwnerUse.TOUCH)
        false
    }
    .pointerInput(used) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                pointerUse(event.type, event.changes)?.let(used)
            }
        }
    }

/**
 * What a pointer event says of the owner: a first finger down is a new touch; another finger, a drag and a finger
 * lifted are the rest of one. A mouse passing over, and a gesture the system took away, are nothing.
 */
internal fun pointerUse(type: PointerEventType, changes: List<PointerInputChange>): OwnerUse? = when (type) {
    PointerEventType.Press -> if (changes.any { it.previousPressed }) OwnerUse.ACTIVE else OwnerUse.TOUCH
    PointerEventType.Move -> if (changes.any { it.pressed }) OwnerUse.ACTIVE else null
    PointerEventType.Release -> if (changes.any { it.changedToUp() }) OwnerUse.ACTIVE else null
    else -> null
}
