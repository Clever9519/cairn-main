import Shared
import SwiftUI

/*
 * P33.9: the parts every first-run page shares. Pages use the system background and text styles, so light, dark,
 * Increase Contrast and every text size come from the system; a page scrolls when its text no longer fits, and its
 * buttons stay at the bottom, inside the safe area (iPhone Duo's side rail included).
 */

/// A page's top row: Back (or Cancel) on the left, an optional button on the right. Each 44 pt tall at least.
struct TopBar: View {
    var back: String? = nil
    var onBack: () -> Void = {}
    var trailing: String? = nil
    var onTrailing: () -> Void = {}

    var body: some View {
        HStack {
            if let back {
                Button(action: onBack) {
                    if back == "Back" {
                        Label(back, systemImage: "chevron.backward").labelStyle(.titleAndIcon)
                    } else {
                        Text(back)
                    }
                }
                .frame(minHeight: 44)
            }
            Spacer()
            if let trailing {
                Button(trailing, action: onTrailing).frame(minHeight: 44)
            }
        }
        .padding(.horizontal, 16)
    }
}

/// A scrolling page with its buttons kept at the bottom.
struct ScrollPage<Content: View, Buttons: View>: View {
    private let top: TopBar?
    private let cat: CatMood?
    private let content: Content
    private let buttons: Buttons
    @Environment(\.dynamicTypeSize) private var textSize

    /// Both are made here, in the page's own `body`, and not kept as closures: SwiftUI compared a kept closure as equal and
    /// left Continue grey with all twelve words in (build 17).
    ///
    /// `cat`: a small cat over the title, only while the whole page still fits without scrolling (P33.22): on a short iPhone
    /// or with large text there is none.
    init(top: TopBar? = nil, cat: CatMood? = nil, @ViewBuilder content: () -> Content, @ViewBuilder buttons: () -> Buttons) {
        self.top = top
        self.cat = cat
        self.content = content()
        self.buttons = buttons()
    }

    var body: some View {
        VStack(spacing: 0) {
            if let top { top }
            if let cat, !textSize.isAccessibilitySize {
                ViewThatFits(in: .vertical) {
                    withCat(cat)
                    scrolling
                }
            } else {
                scrolling
            }
            VStack(spacing: 6) { buttons }
                .padding(.horizontal, 24)
                .padding(.top, 8)
                .padding(.bottom, 12)
                .frame(maxWidth: 560)
        }
    }

    private var scrolling: some View {
        ScrollView {
            VStack(spacing: 14) { content }
                .padding(.horizontal, 24)
                .padding(.vertical, 16)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    /// The cat reaches up into the top row, between its two buttons, so the words keep the room.
    private func withCat(_ mood: CatMood) -> some View {
        VStack(spacing: 10) {
            MoodCat(mood: mood)
                .frame(width: 64, height: 64)
                .padding(.top, -24)
                .allowsHitTesting(false)
            content
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 8)
        .frame(maxWidth: 560)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
    }
}

/// A page's title: a header for VoiceOver, centred.
struct PageTitle: View {
    let text: String
    var body: some View {
        Text(text).font(.title2.bold()).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
    }
}

/// A page's quiet body text.
struct PageBody: View {
    let text: String
    var body: some View {
        Text(text).font(.body).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
    }
}

/// A line that says something went wrong (rose) or simply informs (quiet), with words, never colour alone.
struct NoticeLine: View {
    let text: String
    var alarm = true

    var body: some View {
        Label {
            Text(text).multilineTextAlignment(.leading)
        } icon: {
            Image(systemName: alarm ? "exclamationmark.triangle.fill" : "info.circle")
        }
        .font(.subheadline)
        .foregroundStyle(alarm ? Palette.rose : Palette.muted)
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 14))
    }
}

/// Long work: a spinner, a title and a line. Nothing to press.
struct ProgressPage: View {
    let title: String
    var text: String = ""
    var progress: Double? = nil

    var body: some View {
        VStack(spacing: 18) {
            Spacer()
            if let progress {
                ProgressView(value: progress).progressViewStyle(.linear).tint(Palette.ember).frame(maxWidth: 280)
            } else {
                ProgressView().controlSize(.large)
            }
            PageTitle(text: title)
            if !text.isEmpty { PageBody(text: text) }
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// A page that says one thing, with its symbol, and up to two buttons.
struct MessagePage: View {
    let symbol: String
    var alarm = false
    let title: String
    let text: String
    var main: (String, () -> Void)? = nil
    var second: (String, () -> Void)? = nil
    var top: TopBar? = nil

    var body: some View {
        ScrollPage(top: top) {
            Image(systemName: symbol)
                .font(.system(size: 48))
                .foregroundStyle(alarm ? Palette.rose : Palette.ember)
                .padding(.top, 32)
                .accessibilityHidden(true)
            PageTitle(text: title)
            PageBody(text: text)
        } buttons: {
            if let main { MainButton(title: main.0, action: main.1) }
            if let second { Button(second.0, action: second.1).frame(minHeight: 44) }
        }
    }
}
