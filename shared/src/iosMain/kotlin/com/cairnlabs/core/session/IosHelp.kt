package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.ui.HelpText
import com.cairnlabs.core.ui.IphonePrivacyPolicyText
import com.cairnlabs.core.ui.SUPPORT_EMAIL
import platform.UIKit.UIPasteboard

/**
 * P33.22 item 14: the Help and Privacy page. The words are in `VaultWords`, the policy is the iPhone's own. Nothing here
 * reads the vault, so the page is the same in every area. Main thread.
 */
class IosHelp internal constructor(private val host: IosAppHost, private val isOpen: () -> Boolean) {
    private var opening = false

    /** "1.0 (18)". */
    val version: String get() = host.appVersion

    /** Said once, when no mail app opened: the address was copied. */
    var note by mutableStateOf<String?>(null)
        private set

    fun dismissNote() {
        note = null
    }

    internal fun watched() {
        note
    }

    /** Opens the mail app, which locks the vault as any leaving does. With none, copies the address and says so in [note]. */
    fun emailUs() {
        if (opening || !isOpen()) return
        opening = true
        note = null
        host.openMail { opened ->
            opening = false
            if (!opened && isOpen()) {
                UIPasteboard.generalPasteboard.string = SUPPORT_EMAIL
                note = HelpText.noMailApp
            }
        }
    }

    val policyDate: String get() = IphonePrivacyPolicyText.EFFECTIVE

    val policy: List<IphonePrivacyPolicyText.Section> get() =
        if (com.cairnlabs.core.ui.IphoneDriveTexts.SHOWN) IphonePrivacyPolicyText.sections(coversRecording = COVER_WHILE_RECORDING)
        else IphonePrivacyPolicyText.sections(coversRecording = COVER_WHILE_RECORDING, drive = false)

    /** Build 21: the open-source notices, read in the same sheet as the policy. */
    val licences: List<IphonePrivacyPolicyText.Section> get() = com.cairnlabs.core.ui.IphoneLicencesText.sections
}
