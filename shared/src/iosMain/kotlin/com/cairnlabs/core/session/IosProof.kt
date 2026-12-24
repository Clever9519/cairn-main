package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.ui.FirstShot
import com.cairnlabs.core.ui.IphoneFirstRunWords
import com.cairnlabs.core.ui.StartPages
import com.cairnlabs.core.ui.StartText
import platform.UIKit.UIImage

/**
 * P33.22: what `Screens/ProofPage.swift` shows after the first shot of a new vault, over the shared [StartPages]. Plain
 * values; the picture is decrypted into memory only and leased while the page shows it. Main thread.
 */
class IosProof internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    private val start: StartPages,
    private val shot: FirstShot,
) {
    /** How many the first camera saved: 1, or one a page for a scan saved as photos. */
    val count: Int get() = shot.count

    /** "photo encrypted in your vault". */
    val line: String get() = StartText.saved(shot.kind, shot.count)

    /** The number and [line], read by VoiceOver as one. */
    val title: String get() = "${shot.count} $line"
    val inApp: String get() = StartText.inApp("Cairn")
    /** "Copies in Photos", always 0; null when the scan was given photos from there, which still has them. */
    val inPhotos: String? = if (host.scanUsedPhotos) null else IphoneFirstRunWords.IN_PHOTOS

    /** What VoiceOver calls the picture. */
    val pictureLabel: String get() = "The ${shot.kind} you just saved"
    val continueLabel: String get() = StartText.CONTINUE

    /** The shot itself, null if it cannot be shown. Swift cancels as the page goes, and drops its picture. */
    fun picture(onReady: (UIImage?) -> Unit): IosCancel {
        if (vault.isLocked) {
            onReady(null)
            return IosCancel {}
        }
        return IosCancel(host.swiftPictureOf(vault, shot.item, onReady))
    }

    /** Continue: to Photos (or to the scan, if Open was tapped on its Saved page). Nothing once the page is over. */
    fun done() {
        val nav = host.nav
        if (nav.home.start !== start) return
        if (!start.openAfter) host.filesShowTaken()
        nav.startPagesDone()
    }
}
