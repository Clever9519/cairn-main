package com.cairnlabs.core.session

import platform.QuartzCore.CATransaction
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIFontTextStyleBody
import platform.UIKit.UILabel
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowLevelAlert
import platform.UIKit.UIWindowScene
import platform.UIKit.accessibilityViewIsModal
import platform.UIKit.endEditing
import platform.UIKit.secondaryLabelColor
import platform.UIKit.systemBackgroundColor

/**
 * The lock cover (CLAUDE.md, rules 4 and 5 on iPhone; P33.5): its own solid window on the scene, above every other
 * window of the app, alerts included.
 *
 * - **Never key.** It is shown by un-hiding it, and refuses to become key, so the content window keeps the keyboard
 *   focus and the app's own key window does not change under it.
 * - **Eats touches while shown**: it is the topmost window, and its view takes every touch, so nothing under it can be
 *   tapped through it. Hidden, it takes none.
 * - **No animation, no queue.** [show] changes it and flushes the change to the screen before it returns, so the cover
 *   is up before the notification that asked for it returns and iOS takes its picture of the app.
 * - [Cover.INACTIVE] shows no text and no logo; [Cover.CAPTURED] shows its one line.
 * - **The keyboard is closed when it goes up** (DECISIONS 2026-12-16, 3): iOS draws the keyboard in its own window,
 *   above any window of the app.
 *
 * Created with the driver's current cover, so it is up from the first frame. **Main thread only.**
 */
internal class IosCoverWindow(val scene: UIWindowScene, first: Cover) {
    private val window = CoverUIWindow(scene)
    private val line = UILabel()

    init {
        val root = UIViewController()
        val view = root.view
        view.backgroundColor = COLOUR
        view.userInteractionEnabled = true
        // VoiceOver reads only this window while it is up, not the vault content under it.
        view.accessibilityViewIsModal = true

        line.translatesAutoresizingMaskIntoConstraints = false
        line.numberOfLines = 0
        line.textAlignment = NSTextAlignmentCenter
        line.textColor = UIColor.secondaryLabelColor
        line.font = UIFont.preferredFontForTextStyle(UIFontTextStyleBody)
        line.adjustsFontForContentSizeCategory = true
        view.addSubview(line)
        val guide = view.readableContentGuide
        NSLayoutConstraint.activateConstraints(
            listOf(
                line.centerYAnchor.constraintEqualToAnchor(view.centerYAnchor),
                line.leadingAnchor.constraintEqualToAnchor(guide.leadingAnchor),
                line.trailingAnchor.constraintEqualToAnchor(guide.trailingAnchor),
            ),
        )

        window.rootViewController = root
        window.backgroundColor = COLOUR
        window.windowLevel = UIWindowLevelAlert + 1.0
        window.userInteractionEnabled = true
        window.hidden = true
        show(first)
    }

    /** Puts the cover up for [cover], or takes it down for [Cover.NONE]. On screen before it returns. */
    fun show(cover: Cover) {
        val goesUp = cover != Cover.NONE && window.hidden
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        UIView.performWithoutAnimation {
            if (cover == Cover.NONE) {
                window.hidden = true
            } else {
                line.text = cover.line
                line.hidden = cover.line == null
                window.hidden = false
                if (goesUp) closeKeyboard()
            }
        }
        CATransaction.commit()
        CATransaction.flush()
    }

    /** Takes the cover down for good, for a scene that is replaced. */
    fun remove() {
        show(Cover.NONE)
        window.rootViewController = null
    }

    /** Ends editing in every other window of the scene, so the keyboard goes with no animation. */
    private fun closeKeyboard() {
        for (other in scene.windows) {
            if (other is UIWindow && other !== window) other.endEditing(true)
        }
    }

    /** A window that can never become key. */
    private class CoverUIWindow(scene: UIWindowScene) : UIWindow(windowScene = scene) {
        override fun canBecomeKeyWindow(): Boolean = false
    }

    private companion object {
        /** The theme's background, light or dark as the phone is set. Opaque. */
        val COLOUR: UIColor get() = UIColor.systemBackgroundColor
    }
}
