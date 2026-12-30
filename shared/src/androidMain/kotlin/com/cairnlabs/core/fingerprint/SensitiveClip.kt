package com.cairnlabs.core.fingerprint

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Copy for the capture fingerprint (P18.8). The clipboard is readable by other apps, and a file's SHA-256 can
 * confirm that a known file is in the vault, so the clip is **marked sensitive** (`EXTRA_IS_SENSITIVE`, Android
 * 13 and later): the system then keeps it out of its on-screen clipboard preview. Before Android 13 the flag does
 * not exist and nothing more can be done. The only other clips are text the
 * owner copies from a photo, a PDF or a recording, marked the same way.
 */
internal object SensitiveClip {
    fun copy(context: Context, text: String, label: String = "Fingerprint") {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        manager.setPrimaryClip(clip)
    }
}
