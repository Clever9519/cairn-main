package com.cairnlabs.core.session

import com.cairnlabs.core.AppNav
import com.cairnlabs.core.AppScreen
import com.cairnlabs.core.VAULT_APP_NAME
import com.cairnlabs.core.firstrun.FirstRunSessions
import com.cairnlabs.core.firstrun.drawnInSwiftUI
import com.cairnlabs.core.unlock.BiometricWords

/**
 * P33.9: what the SwiftUI first-run screens (`iosApp/Cairn/Screens`) need from Kotlin, in one object: the app's
 * navigation ([nav], shared with the Compose layer under them), the flows' sessions ([sessions]), and a few names.
 * Made by [IosStartup.firstRun]. Main thread. Nothing secret passes through here: the pads keep their digits, dots and
 * letters in Kotlin, and Swift reads only how many (Phase 33 plan §3.4).
 */
class IosFirstRun internal constructor(
    val nav: AppNav,
    val sessions: FirstRunSessions,
) {
    /** "Cairn". */
    val appName: String get() = VAULT_APP_NAME

    /** "Face ID" or "Touch ID", as this iPhone has (P33.6). */
    val biometricName: String get() = BiometricWords.now.name

    /** True on an iPhone with Touch ID, for the button's symbol (`touchid` instead of `faceid`). */
    val touchId: Boolean get() = BiometricWords.now.name == "Touch ID"

    /** The screen the app shows now; reads [AppNav.version], so a Swift watch that reads it follows every change. */
    val screen: AppScreen get() = nav.screen

    /** True while the SwiftUI layer is up (the screen is one of the first-run screens). */
    val swiftUIShown: Boolean get() = drawnInSwiftUI(nav.screen)

    /** Reads what the SwiftUI root draws (the screen, setup's notice, the reset asked for, the restore's summary). */
    fun watched(): Any? {
        nav.screen
        nav.setupNotice
        nav.repairReason
        nav.home.restored
        return null
    }
}
