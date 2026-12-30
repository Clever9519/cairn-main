package com.cairnlabs.core.ui

import android.app.Dialog
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.session.OwnerUse
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith

/** The two Android listeners of `OwnerUse.android.kt` on the phone's own classes. Written 2026-12-26, not yet run. */
@RunWith(AndroidJUnit4::class)
class OwnerUseDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val heard = mutableListOf<OwnerUse>()

    @Test
    fun aDialogWindowReportsItsTouchesAndPassesThemOn() = instrumentation.runOnMainSync {
        var passed = 0
        val dialog = object : Dialog(instrumentation.targetContext) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean = true.also { passed++ }
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = true.also { passed++ }
        }
        val callback = UseWindowCallback(dialog) { heard += it }
        val at = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            MotionEvent.obtain(at, at, action, 0f, 0f, 0).also { callback.dispatchTouchEvent(it); it.recycle() }
        }
        assertEquals(listOf(OwnerUse.TOUCH, OwnerUse.ACTIVE, OwnerUse.ACTIVE), heard)
        callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A))
        assertEquals(4, heard.size)
        assertEquals(6, passed)
    }

    @Test
    fun typingIsReportedAndTheKeyboardsOwnCallsAreNot() = instrumentation.runOnMainSync {
        val target = BaseInputConnection(View(instrumentation.targetContext), true)
        val typed = { heard += OwnerUse.ACTIVE }
        val line = if (Build.VERSION.SDK_INT >= 33) TypedConnection33(target, typed) else TypedConnection(target, typed)
        line.beginBatchEdit()
        line.finishComposingText()
        line.getTextBeforeCursor(10, 0)
        line.setComposingRegion(0, 0)
        line.endBatchEdit()
        assertEquals(0, heard.size)
        line.setComposingText("a", 1)
        line.commitText("ab", 1)
        line.deleteSurroundingText(1, 0)
        assertEquals(3, heard.size)
        assertEquals("a", target.editable.toString(), "passed on unchanged")
        if (Build.VERSION.SDK_INT >= 33) line.commitText("c", 1, null)
        assertEquals(if (Build.VERSION.SDK_INT >= 33) 4 else 3, heard.size)
    }
}
