package app.fl

import androidx.core.content.FileProvider

/*
 * The app's two FileProviders, in the neutral package the manifest names (P15.4, plan D8: nothing in
 * `dumpsys package` should name the code's own package or a vault). Each is its own class so its manifest
 * entry can never clash with a library's FileProvider. Neither is exported. The authorities are
 * `${applicationId}.capture` and `${applicationId}.share`; the code that builds a URI names the authority,
 * never these classes.
 */

/**
 * Hands one temp file in `<filesDir>/capture/` to the phone's own camera app (P8.6). Its paths file
 * (`res/xml/vault_capture_paths.xml`) names that folder and nothing else; a camera app reaches a file only
 * through the grant on the one URI it was handed.
 */
class CaptureFiles : FileProvider()

/**
 * Hands the clean copies in `<filesDir>/share/` to the app chosen in the share sheet (P9.1), and a file's temp
 * copy to the app that opens it (P16.5). Its paths file (`res/xml/vault_share_paths.xml`) names that folder and
 * nothing else; an app reaches a copy only through the read grant on the intent, revoked when that app comes
 * back and on every lock.
 */
class ShareFiles : FileProvider()
