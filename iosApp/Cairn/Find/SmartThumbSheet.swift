import Shared
import SwiftUI
import UIKit

/*
 * Screen 15 (2026-12-29): Choose Thumbnail, on `IosCorrections`: the photos and videos of the open person or category in a
 * grid, as Android's page of the same name; a tap shows that one for them, and "Use the Automatic One" gives the choice
 * back. What stands here is Kotlin's (never something hidden or in Recently Deleted). A sheet, since it is one short
 * choice about the album under it; the album's page says "Thumbnail changed" with its Undo.
 */
struct SmartThumbSheet: View {
    let box: SessionBox<IosCorrections>
    let onDone: () -> Void

    private var fix: IosCorrections { box.session }
    @Environment(\.horizontalSizeClass) private var widthClass

    /// Even on a regular width, so a gap lies on iPhone Duo's fold.
    private var columns: [GridItem] {
        widthClass == .regular
            ? Array(repeating: GridItem(.flexible(), spacing: 3), count: 6)
            : [GridItem(.adaptive(minimum: 100, maximum: 180), spacing: 3)]
    }

    var body: some View {
        let _ = box.watch.tick
        let choices: [IosThumbChoice] = fix.thumbs
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text(fix.thumbText).font(.subheadline).foregroundStyle(Palette.muted).privacySensitive()
                    if fix.thumbChosen {
                        Button(S.AUTOMATIC_THUMB) { choose(nil) }.frame(minHeight: 44)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
                LazyVGrid(columns: columns, spacing: 3) {
                    ForEach(choices, id: \.key) { choice in
                        ThumbChoiceTile(choice: choice, fix: fix) { choose(choice.key) }
                    }
                }
            }
            .navigationTitle(S.CHOOSE_THUMB)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(S.CANCEL, action: onDone) }
            }
        }
        .presentationDetents([.large])
    }

    private func choose(_ key: String?) {
        fix.chooseThumb(key: key)
        onDone()
    }
}

private struct ThumbChoiceTile: View {
    let choice: IosThumbChoice
    let fix: IosCorrections
    let onTap: () -> Void

    private var spoken: String {
        let date = Date(timeIntervalSince1970: Double(choice.dateMillis) / 1000)
        return "\(choice.label), \(date.formatted(date: .long, time: .shortened))"
    }

    var body: some View {
        Button(action: onTap) {
            ThumbView(key: choice.key) { key, done in fix.thumbnail(key: key, onReady: done) }
                .aspectRatio(1, contentMode: .fit)
                .overlay(alignment: .bottomTrailing) {
                    if choice.isVideo {
                        Group {
                            if let length = choice.durationText {
                                Text(length).font(.caption.weight(.semibold)).monospacedDigit().lineLimit(1)
                            } else {
                                Image(systemName: "video.fill").font(.caption2)
                            }
                        }
                        .foregroundStyle(.white)
                        .shadow(color: .black.opacity(0.6), radius: 2)
                        .padding(5)
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if choice.chosen {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.title3)
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(Palette.onEmber, Palette.emberFill)
                            .padding(5)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .privacySensitive()
        .accessibilityLabel(spoken)
        .accessibilityAddTraits(choice.chosen ? .isSelected : [])
    }
}
