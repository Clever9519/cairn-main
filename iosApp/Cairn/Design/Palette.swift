import SwiftUI
import UIKit

// P33.8 foundation: Cairn's colours on iPhone (plan §4.2). Pages and lists use the system backgrounds; Ember is the
// app's tint and the fill of the one main action on a screen. Approved look: docs/design/ios/ (2026-12-14).
//
// Computed, not stored: nothing here holds state, and Swift 6 asks nothing of a computed colour.

enum Palette {
    /// A colour for light and dark, with a stronger pair when Increase Contrast is on.
    private static func pair(_ light: UInt32, _ dark: UInt32, contrast: (light: UInt32, dark: UInt32)? = nil) -> Color {
        Color(UIColor { traits in
            let isDark = traits.userInterfaceStyle == .dark
            if let contrast, traits.accessibilityContrast == .high { return rgb(isDark ? contrast.dark : contrast.light) }
            return rgb(isDark ? dark : light)
        })
    }

    static func rgb(_ hex: UInt32) -> UIColor {
        UIColor(red: CGFloat(hex >> 16 & 255) / 255, green: CGFloat(hex >> 8 & 255) / 255, blue: CGFloat(hex & 255) / 255, alpha: 1)
    }

    /// Pages: the system's own background, so light, dark and Increase Contrast come for free.
    static var page: Color { Color(.systemBackground) }
    /// Grouped pages (the Vault tab, Settings-style lists).
    static var groupedPage: Color { Color(.systemGroupedBackground) }

    /// The app's tint: links, the selected tab, a selected row. Same values as `AccentColor` in Assets.xcassets.
    static var ember: Color { pair(0xC2410C, 0xFF6A2B, contrast: (0x9A3412, 0xFF8A57)) }
    /// The fill of the one main button, in light and dark. Always with `onEmber` words: white on it fails 4.5:1.
    static var emberFill: Color { Color(rgb(0xFF6A2B)) }
    /// Words and symbols on an Ember fill.
    static var onEmber: Color { Color(rgb(0x1A0E07)) }
    /// Quiet words. Darker than the system's grey, which is under 4.5:1 on white.
    static var muted: Color { pair(0x6E5F56, 0xB9ACA3, contrast: (0x4A3F39, 0xDDD3CC)) }
    /// "Really succeeded" (plan §4.1, principle 5).
    static var green: Color { pair(0x1C7038, 0x7BD88F, contrast: (0x145A2C, 0x9BE8AB)) }
    /// A switch that is on: the white knob needs a deeper orange than a button's fill.
    static var switchOn: Color { pair(0xC2410C, 0xE85A1E) }
    /// "Can't undo" and recording.
    static var rose: Color { pair(0xC81E4A, 0xFF6B8B, contrast: (0xA3163A, 0xFF8FA6)) }
    /// "Can wait".
    static var amber: Color { Color(rgb(0xFFD166)) }
    /// Amber words on a page (P33.9: a PIN that is easy to guess): darker in light mode, so they pass 4.5:1 on white.
    static var amberText: Color { pair(0x8A5A00, 0xFFD166, contrast: (0x6B4600, 0xFFE09A)) }

    // The cat's own colours (Cat.kt).
    static var fur: Color { Color(rgb(0x120D0B)) }
    static var rim: Color { Color(rgb(0xFFBE8C)) }
    /// The Ember gradient: the app icon, the cat's disc and the welcome art only, never a button (plan §4.1).
    static var gradient: Gradient { Gradient(colors: [Color(rgb(0xFF5A1F)), Color(rgb(0xFFA53A))]) }
    static var eye: Gradient { Gradient(colors: [Color(rgb(0xFFE08A)), Color(rgb(0xFFB13B))]) }
}
