package com.cairnlabs.core.backup.auto

import platform.Foundation.NSFileManager
import platform.Foundation.NSURL

/**
 * Build 23, **parked until the Apple Developer account** (the iCloud entitlement needs a paid team). Owner, 2026-12-24:
 * "it's important to build an iCloud backup because Apple users are mostly in iCloud."
 *
 * iCloud backup is the folder backup pointed at the app's own iCloud Drive folder, so it is the same sealed backup set,
 * written piece by piece with Apple's file coordination, read back by the same restore. Nothing new is invented and
 * nothing readable leaves the phone: iCloud holds only ciphertext, like the folder and Google Drive.
 *
 * While [CONTAINER] is empty, [available] is false, the Backup page offers no iCloud choice and nothing here runs.
 */
internal object IosICloud {
    /** The iCloud container, such as "iCloud.com.cairnlabs.app". Empty: iCloud backup is off. */
    const val CONTAINER: String = ""

    /** The folder state's mark for "the app's iCloud Drive folder"; never a real bookmark (those are base64). */
    const val MARK: String = "icloud:documents"

    /** The name the Backup page shows for it. */
    const val LABEL: String = "iCloud Drive"

    /** iCloud is set up in this build and the phone is signed in to iCloud with iCloud Drive on. Main thread is fine. */
    fun available(): Boolean = CONTAINER.isNotEmpty() && NSFileManager.defaultManager.ubiquityIdentityToken != null

    /**
     * The app's iCloud Drive folder (its `Documents`, the part the Files app shows), made if missing. **Not on the main
     * thread**: Apple's first call can wait for iCloud. Null when iCloud is off, signed out or not reachable.
     */
    fun folder(): NSURL? {
        if (!available()) return null
        val container = NSFileManager.defaultManager.URLForUbiquityContainerIdentifier(CONTAINER) ?: return null
        val documents = container.URLByAppendingPathComponent("Documents", isDirectory = true) ?: return null
        val path = documents.path ?: return null
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
            NSFileManager.defaultManager.createDirectoryAtURL(documents, withIntermediateDirectories = true, attributes = null, error = null)
        }
        return documents
    }
}
