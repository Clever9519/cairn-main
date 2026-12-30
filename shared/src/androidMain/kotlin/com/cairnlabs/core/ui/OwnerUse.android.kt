package com.cairnlabs.core.ui

import android.os.Build
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.window.DialogWindowProvider
import com.cairnlabs.core.session.OwnerUse
import com.cairnlabs.core.session.touchUse

/** Listens on the window's own callback, which hears every touch in it: its edges, the dimmed part and the sheet's handle too. */
@Composable
internal actual fun WindowCountsAsUse() {
    val view = LocalView.current
    val used = LocalOwnerUse.current
    DisposableEffect(view, used) {
        val window = view.dialogWindow()
        val listening = window?.callback?.let { UseWindowCallback(it, used) }
        if (listening != null) window.callback = listening
        onDispose { if (listening != null && window.callback === listening) window.callback = listening.real }
    }
}

/** The dialog or sheet window this view is in, or null in the app's main window (the Activity listens there). */
private fun View.dialogWindow(): Window? =
    generateSequence(parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window

/** [real] with its touches and keys counted, as `Main` counts the main window's. Everything is passed on unchanged. */
internal class UseWindowCallback(val real: Window.Callback, private val used: (OwnerUse) -> Unit) : Window.Callback by real {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touchUse(event.actionMasked)?.let(used)
        return real.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) used(OwnerUse.TOUCH)
        return real.dispatchKeyEvent(event)
    }

    // `by` does not pass on a Java interface's default methods.
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        real.onProvideKeyboardShortcuts(data, menu, deviceId)

    override fun onPointerCaptureChanged(hasCapture: Boolean) = real.onPointerCaptureChanged(hasCapture)
}

/** One interceptor around the whole app. A dialog's or sheet's text fields take it from the composition that opened it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun TypingCountsAsUse(content: @Composable () -> Unit) {
    val used = LocalOwnerUse.current
    // Remembered: a new interceptor would restart the keyboard's session.
    val interceptor = remember(used) {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(
                object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                        val connection = request.createInputConnection(outAttributes)
                        val typed = { used(OwnerUse.ACTIVE) }
                        return if (Build.VERSION.SDK_INT >= 33) TypedConnection33(connection, typed) else TypedConnection(connection, typed)
                    }
                },
            )
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}

/**
 * The keyboard's line to a text field, with [typed] called for what only the owner's typing causes. What a keyboard
 * does by itself is not counted: reading the text, marking a word, ending a composition. The text is passed on, never read.
 */
internal open class TypedConnection(target: InputConnection, protected val typed: () -> Unit) : InputConnectionWrapper(target, false) {
    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        typed()
        return super.commitText(text, newCursorPosition)
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        typed()
        return super.setComposingText(text, newCursorPosition)
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        typed()
        return super.deleteSurroundingText(beforeLength, afterLength)
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        typed()
        return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
    }

    /** The cursor moved from the keyboard (a slide along its space bar). */
    override fun setSelection(start: Int, end: Int): Boolean {
        typed()
        return super.setSelection(start, end)
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        typed()
        return super.performEditorAction(editorAction)
    }

    /** Paste, cut or select all from the keyboard's own buttons. */
    override fun performContextMenuAction(id: Int): Boolean {
        typed()
        return super.performContextMenuAction(id)
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        typed()
        return super.sendKeyEvent(event)
    }
}

/** Android 13 and later: a keyboard's text comes through these, which the wrapper hands to the target directly. */
@RequiresApi(33)
internal class TypedConnection33(target: InputConnection, typed: () -> Unit) : TypedConnection(target, typed) {
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        typed()
        return super.commitText(text, newCursorPosition, textAttribute)
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        typed()
        return super.setComposingText(text, newCursorPosition, textAttribute)
    }

    @RequiresApi(34)
    override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        typed()
        return super.replaceText(start, end, text, newCursorPosition, textAttribute)
    }
}
