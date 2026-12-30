package com.cairnlabs.core.session

import kotlinx.cinterop.BetaInteropApi
import platform.Foundation.NSClassFromString
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIScreenCapturedDidChangeNotification
import platform.UIKit.UITraitChangeObservableProtocol
import platform.UIKit.UITraitChangeRegistrationProtocol
import platform.UIKit.UIWindowScene
import platform.darwin.NSObjectProtocol

/**
 * Tells the driver when the screen starts or stops being recorded, mirrored (AirPlay or a cable) or shared (CLAUDE.md,
 * rule 4 on iPhone; P33.5). [CaptureState.isCaptured] decides from two sources:
 *
 * - the scene's `sceneCaptureState` trait, watched with `registerForTraitChanges`;
 * - `UIScreen.isCaptured` and its `UIScreenCapturedDidChangeNotification`, as a second source, and the only one if the
 *   scene cannot be watched for the trait.
 *
 * [start] reads the state once before it returns, so an app opened during a recording is covered from its first frame.
 * [report] gets every reading; the driver ignores one that changes nothing. **Main thread only.**
 */
@OptIn(BetaInteropApi::class) // NSClassFromString's class object
internal class IosCaptureWatch(
    val scene: UIWindowScene,
    private val report: (Boolean) -> Unit,
) {
    private var observer: NSObjectProtocol? = null
    private var traits: UITraitChangeRegistrationProtocol? = null

    fun start() {
        if (observer != null) return
        observer = NSNotificationCenter.defaultCenter.addObserverForName(UIScreenCapturedDidChangeNotification, null, null) {
            read()
        }
        // The trait's class, looked up by name: registerForTraitChanges takes class objects. UIWindowScene's conformance
        // to the protocol is not in the bindings, so it is checked at run time; without it the notification above is used.
        val trait = NSClassFromString("UITraitSceneCaptureState")
        val observable = scene as? UITraitChangeObservableProtocol
        if (trait != null && observable != null) {
            traits = observable.registerForTraitChanges(listOf(trait), withHandler = { _, _ -> read() })
        }
        read()
    }

    fun stop() {
        observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observer = null
        val registration = traits
        val observable = scene as? UITraitChangeObservableProtocol
        if (registration != null && observable != null) observable.unregisterForTraitChanges(registration)
        traits = null
    }

    /** Reads the state now and reports it. Also called on the way back to the foreground and before the app is active. */
    internal fun read() {
        // The trait is iOS 17 and later; the app needs iOS 26 (D1). UIScreen.isCaptured is deprecated but still answers.
        val sceneState = scene.traitCollection.sceneCaptureState.toInt()
        report(CaptureState.isCaptured(sceneState, scene.screen.captured))
    }
}
