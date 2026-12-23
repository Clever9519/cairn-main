package com.cairnlabs.core.ui

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/** Adds `IME_FLAG_NO_PERSONALIZED_LEARNING` (P16.1) and, for text, `TYPE_TEXT_FLAG_NO_SUGGESTIONS` (P18.3) to every text field inside [content]. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun NoKeyboardLearning(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, next ->
            next.startInputMethod(
                object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                        val connection = request.createInputConnection(outAttributes)
                        outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                        // P18.3: no word suggestions either, for text fields (a keyboard may still ignore it).
                        if (outAttributes.inputType and android.text.InputType.TYPE_MASK_CLASS == android.text.InputType.TYPE_CLASS_TEXT) {
                            outAttributes.inputType = outAttributes.inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        }
                        return connection
                    }
                },
            )
        },
        content = content,
    )
}
