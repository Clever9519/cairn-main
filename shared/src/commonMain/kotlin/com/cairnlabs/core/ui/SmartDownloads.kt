package com.cairnlabs.core.ui

import androidx.compose.runtime.Composable
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.SmartFeature

/*
 * Smart search's one-time model downloads (Owner 2026-12-25: "Make sure user know the size and download progress";
 * "mention the size of the models too ... Mention it's one time thing"). Every word is here.
 */

internal object ModelText {
    /** The feature's name inside a sentence. */
    fun name(f: SmartFeature) = when (f) {
        SmartFeature.PHOTO_SEARCH -> "objects in photos"
        SmartFeature.FACES -> "people in photos"
        SmartFeature.TEXT_READING -> "text in photos"
        SmartFeature.SPEECH -> "speech to text"
    }

    /** "87 MB": what [f] downloads. */
    fun size(f: SmartFeature) = ModelList.megabytes(ModelList.bytes(f))

    /** "43 of 87 MB". */
    fun ofTotal(done: Long, total: Long): String {
        val mb = (done / 1_000_000L).coerceAtMost(total / 1_000_000L)
        return "$mb of ${ModelList.megabytes(total)}"
    }

    /** The question before a feature that is turned on downloads. */
    fun askTitle(features: List<SmartFeature>) =
        if (features.size == 1) "Download ${name(features[0])}?" else "Download what Smart search needs?"

    fun askText(features: List<SmartFeature>): String {
        val total = ModelList.megabytes(features.sumOf { ModelList.bytes(it) })
        val parts = if (features.size == 1) "" else ": " + features.joinToString(", ") { "${name(it)} ${size(it)}" }
        return "$total, once$parts. Then it works offline. Nothing of yours is sent. Best on Wi-Fi."
    }

    const val ASK_YES = "Download"
    const val ASK_NO = "Not now"

    /** What is still to come for [features]: a part already here counts. */
    fun neededButton(left: Long) = "Download ${ModelList.megabytes(left)}"

    const val REMOVE_ASK_TITLE = "Remove all downloads?"
    fun removeAskText(bytes: Long) =
        "What needs them turns off in this vault. What was found is kept. Frees ${ModelList.megabytes(bytes)}."
    /** For one download, under the name of its row. */
    fun removeOneTitle(row: String) = "Remove the $row download?"
    fun removeOneText(row: String, bytes: Long) = "$row turns off in this vault. What it found is kept. Frees ${ModelList.megabytes(bytes)}."
    fun freed(bytes: Long) = "${ModelList.megabytes(bytes)} freed"
    const val REMOVE_YES = "Remove"
    const val CANCEL = "Cancel"
}

/** The question before a switch turns on a feature whose model is not here yet: its size, once. */
@Composable
internal fun ModelDownloadDialog(features: List<SmartFeature>, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    VaultDialog(
        title = ModelText.askTitle(features),
        onDismiss = onDismiss,
        confirm = DialogAction(ModelText.ASK_YES, onConfirm),
        dismiss = DialogAction(ModelText.ASK_NO, onDismiss),
        text = ModelText.askText(features),
    )
}
