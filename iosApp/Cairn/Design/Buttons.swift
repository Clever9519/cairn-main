import SwiftUI

// P33.8 foundation: Cairn's buttons on iPhone (plan §4.1 and §4.2). One Ember thing per screen: the main action is a
// full-width Ember button with dark words, or prominent Ember glass when it floats. Everything else is the system's
// own glass or bordered button. Touch targets are 44 pt at least.

/// The one main action of a page: a full-width Ember capsule with dark words (white on Ember fails 4.5:1).
struct MainButton: View {
    let title: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title).font(.headline).foregroundStyle(Palette.onEmber).frame(maxWidth: .infinity, minHeight: 44).padding(.vertical, 2)
        }
        .buttonStyle(.borderedProminent).buttonBorderShape(.capsule).controlSize(.large).tint(Palette.emberFill)
    }
}

/// A second choice next to `MainButton`: the system's bordered capsule, neutral.
struct SecondButton: View {
    let title: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title).font(.headline).frame(maxWidth: .infinity, minHeight: 44).padding(.vertical, 2)
        }
        .buttonStyle(.bordered).buttonBorderShape(.capsule).controlSize(.large)
    }
}

/// The floating pair, bottom right (D12): one quiet glass button and the screen's one Ember button. It sits inside the
/// safe area, so on iPhone Duo it stays clear of the tab bar and toolbars the system moves to the side (plan §4.8).
struct FloatingPair: View {
    let side: String, sideSymbol: String, main: String, mainSymbol: String
    let onSide: () -> Void, onMain: () -> Void

    var body: some View {
        GlassEffectContainer(spacing: 12) {
            HStack(spacing: 12) {
                Button(action: onSide) {
                    Label(side, systemImage: sideSymbol).labelStyle(.iconOnly).font(.title3).frame(width: 34, height: 40)
                }
                .buttonStyle(.glass).buttonBorderShape(.circle)
                Button(action: onMain) {
                    Label(main, systemImage: mainSymbol).font(.headline).foregroundStyle(Palette.onEmber).padding(.horizontal, 6).frame(height: 40)
                }
                .buttonStyle(.glassProminent).tint(Palette.emberFill)
            }
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
        .padding(.trailing, 16).padding(.bottom, 12)
        .standsBack()
    }
}

/// The floating buttons stand back while the page under them scrolls, and come back when it stops (2026-12-29). Never while
/// VoiceOver is on. They still take a tap while they are faint. Goes on the scroll view; `standBack` is read by `StandsBack`.
struct FloatsOverScroll: ViewModifier {
    @State private var scrolling = false
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver

    func body(content: Content) -> some View {
        content
            .onScrollPhaseChange { _, phase in
                let now: Bool = phase == .interacting || phase == .decelerating
                if now != scrolling { scrolling = now }
            }
            .environment(\.standBack, scrolling && !voiceOver)
    }
}

/// A floating button of a page with `FloatsOverScroll`. The undo bar beside it has no such look: its time is running.
private struct StandsBack: ViewModifier {
    @Environment(\.standBack) private var back

    func body(content: Content) -> some View {
        content.opacity(back ? 0.25 : 1).animation(.easeInOut(duration: 0.2), value: back)
    }
}

extension View {
    func standsBack() -> some View { modifier(StandsBack()) }
}

extension EnvironmentValues {
    @Entry var standBack: Bool = false
}

/// A round glass button with a symbol only; its name is still read by VoiceOver and shown on a long press.
struct RoundGlassButton: View {
    let name: String, symbol: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Label(name, systemImage: symbol).labelStyle(.iconOnly).font(.body.weight(.medium)).frame(width: 30, height: 30)
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
        .buttonStyle(.glass).buttonBorderShape(.circle)
    }
}

/// No look of its own while pressed: the PIN pad must not show which key was hit (plan §4.5).
struct StillButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { configuration.label }
}
