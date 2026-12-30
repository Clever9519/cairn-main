import SwiftUI
import UIKit

/// P33.8 boards: what the simulator's settings were, and what VoiceOver would read, printed to stdout (shots.sh saves
/// it with `simctl launch --stdout`). The order is the accessibility tree's, close to VoiceOver's but not proof of it.
@MainActor
enum Access {
    static func printSettings() {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        let window = scene?.windows.first
        let traits = window?.traitCollection ?? UITraitCollection.current
        let size = window?.bounds.size ?? .zero
        let safe = window?.safeAreaInsets ?? .zero
        func cls(_ c: UIUserInterfaceSizeClass) -> String { c == .regular ? "regular" : c == .compact ? "compact" : "unspecified" }
        print("BOARD \(Start.screen) window \(Int(size.width))x\(Int(size.height)) pt, width \(cls(traits.horizontalSizeClass)), height \(cls(traits.verticalSizeClass)), safe top \(Int(safe.top)) left \(Int(safe.left)) bottom \(Int(safe.bottom)) right \(Int(safe.right))")
        print("BOARD \(Start.screen) settings: reduce motion \(UIAccessibility.isReduceMotionEnabled), reduce transparency \(UIAccessibility.isReduceTransparencyEnabled), increase contrast \(UIAccessibility.isDarkerSystemColorsEnabled), bold text \(UIAccessibility.isBoldTextEnabled), text size \(traits.preferredContentSizeCategory.rawValue), dark \(traits.userInterfaceStyle == .dark)")
        fflush(stdout)
    }

    static func dump(_ screen: String) {
        var lines: [String] = []
        for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
            for window in scene.windows where !window.isHidden && window.alpha > 0 {
                walk(window, into: &lines, depth: 0)
            }
        }
        print("VOICEOVER \(screen): \(lines.count) elements")
        for (i, line) in lines.enumerated() { print("VOICEOVER \(screen) \(i + 1). \(line)") }
        fflush(stdout)
    }

    private static func walk(_ item: Any, into lines: inout [String], depth: Int) {
        guard depth < 60, let object = item as? NSObject else { return }
        if let view = object as? UIView, view.isHidden || view.alpha == 0 || view.accessibilityElementsHidden { return }
        if object.isAccessibilityElement {
            lines.append(describe(object))
            return
        }
        if let children = object.accessibilityElements, !children.isEmpty {
            for child in children { walk(child, into: &lines, depth: depth + 1) }
            return
        }
        let count = object.accessibilityElementCount()
        if count != NSNotFound, count > 0 {
            for i in 0..<count { if let child = object.accessibilityElement(at: i) { walk(child, into: &lines, depth: depth + 1) } }
            return
        }
        if let view = object as? UIView {
            for sub in view.subviews { walk(sub, into: &lines, depth: depth + 1) }
        }
    }

    private static func describe(_ e: NSObject) -> String {
        var parts = [e.accessibilityLabel.map { "\"\($0)\"" } ?? "(no label)"]
        if let value = e.accessibilityValue, !value.isEmpty { parts.append("value \"\(value)\"") }
        let t = e.accessibilityTraits
        var traits: [String] = []
        if t.contains(.button) { traits.append("button") }
        if t.contains(.header) { traits.append("heading") }
        if t.contains(.selected) { traits.append("selected") }
        if t.contains(.image) { traits.append("image") }
        if t.contains(.notEnabled) { traits.append("dimmed") }
        if t.contains(.adjustable) { traits.append("adjustable") }
        if t.contains(.link) { traits.append("link") }
        if !traits.isEmpty { parts.append(traits.joined(separator: ", ")) }
        let f = e.accessibilityFrame
        parts.append("at \(Int(f.minX)),\(Int(f.minY)) \(Int(f.width))x\(Int(f.height))")
        if f.width < 44 && f.height < 44 && t.contains(.button) { parts.append("SMALLER THAN 44 PT") }
        return parts.joined(separator: " · ")
    }
}
