import Shared
import SwiftUI

/*
 * Similar Photos on the Storage page (Owner's screen 18), as Android ui/SimilarPhotosSection.kt, on `IosSimilar`: groups
 * with check marks, nothing chosen in advance, and one button that moves the checked ones to Recently Deleted after a
 * question. It is not red: the move can be undone. A tap on a photo shows it whole.
 */
struct SimilarSections: View {
    let box: SessionBox<IosSimilar>
    /// False while Storage deletes or looks for copies.
    let enabled: Bool
    let onLook: (String) -> Void

    private var model: IosSimilar { box.session }

    var body: some View {
        let _ = box.watch.tick
        let groups = model.groups
        Section {
            if model.running {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(model.progressText ?? "").font(.subheadline).foregroundStyle(Palette.muted)
                        ProgressView(value: Double(model.progress)).tint(Palette.ember)
                    }
                    Button { model.stop() } label: {
                        Text(model.stopTitle).frame(minHeight: 44).contentShape(.rect)
                    }
                    .buttonStyle(.borderless)
                }
            } else {
                Button(model.findTitle) { model.find() }.disabled(!enabled || model.moving)
                if let failed = model.failedLine { Text(failed).foregroundStyle(Palette.rose) }
                if let unread = model.unreadLine { Text(unread).font(.subheadline).foregroundStyle(Palette.muted) }
                if let none = model.noneLine { Text(none).foregroundStyle(Palette.muted) }
            }
        } header: {
            Text(model.title)
        } footer: {
            Text(groups.isEmpty ? model.detail : model.lookClosely)
        }
        if !model.running {
            ForEach(groups, id: \.key) { group in
                Section {
                    // As many across as fit: two on the smallest iPhone, more on a wide screen.
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 8)], spacing: 8) {
                        ForEach(Array(group.tiles.enumerated()), id: \.element.key) { place, tile in
                            SimilarTile(tile: tile, place: place + 1, count: group.tiles.count, model: model, onLook: onLook)
                        }
                    }
                    .padding(.vertical, 4)
                    .privacySensitive()
                }
            }
            if let move = model.moveButton {
                Section {
                    Button(move) { model.ask() }.disabled(model.moving || !enabled)
                }
            }
        }
    }
}

private struct SimilarTile: View {
    let tile: IphoneSimilarTile
    let place: Int
    let count: Int
    let model: IosSimilar
    let onLook: (String) -> Void

    private var taken: String {
        Date(timeIntervalSince1970: Double(tile.dateMillis) / 1000).formatted(date: .long, time: .shortened)
    }

    var body: some View {
        Color.clear
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                ThumbView(key: tile.key) { key, done in model.thumbnail(key: key, onReady: done) }
            }
            .clipShape(.rect(cornerRadius: 12))
            .overlay {
                if tile.chosen { RoundedRectangle(cornerRadius: 12).strokeBorder(Palette.ember, lineWidth: 3) }
            }
            .overlay {
                Button { onLook(tile.key) } label: { Color.clear.contentShape(.rect) }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(tile.largest ? "Photo \(place) of \(count), \(taken), \(model.largestWord)" : "Photo \(place) of \(count), \(taken)")
                    .accessibilityHint("Opens it")
            }
            .overlay(alignment: .bottomLeading) {
                if tile.largest {
                    Text(model.largestWord)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 2)
                        .background(.black.opacity(0.55), in: .capsule)
                        .padding(6)
                        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
            .overlay(alignment: .topTrailing) {
                Button { model.toggle(key: tile.key) } label: {
                    Image(systemName: tile.chosen ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 24))
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, tile.chosen ? Palette.emberFill : .black.opacity(0.35))
                        .shadow(radius: 2)
                        .frame(width: 44, height: 44)
                        .contentShape(.rect)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(tile.chosen ? "Chosen, photo \(place) of \(count), \(taken)" : "Choose, photo \(place) of \(count), \(taken)")
                .accessibilityAddTraits(tile.chosen ? .isSelected : [])
            }
    }
}

/// The question, and one photo whole to look at closely.
struct SimilarFlows: ViewModifier {
    let box: SessionBox<IosSimilar>?
    @Binding var looking: KeyTarget?

    func body(content: Content) -> some View {
        let _ = box?.watch.tick
        let question = box?.session.question
        content
            // Each button answers; the flag clearing does not, so it cannot answer first.
            .alert(question?.title ?? "", isPresented: Binding(get: { question != nil }, set: { _ in })) {
                Button(question?.yes ?? "") { box?.session.answer(yes: true) }
                Button(question?.no ?? "", role: .cancel) { box?.session.answer(yes: false) }
            } message: {
                Text(question?.body ?? "")
            }
            .sheet(item: $looking) { target in
                if let box { SimilarPreview(model: box.session, key: target.key) }
            }
    }
}

private struct SimilarPreview: View {
    let model: IosSimilar
    let key: String
    @State private var loader = ThumbLoader()
    /// Kotlin answered with no picture.
    @State private var failed = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if let image = loader.image {
                    Image(uiImage: image).resizable().scaledToFit().privacySensitive().accessibilityLabel("Photo")
                } else if failed {
                    Text(W.NOT_SHOWN).foregroundStyle(.white).multilineTextAlignment(.center).padding()
                } else {
                    ProgressView()
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(T.CLOSE, systemImage: "xmark") { dismiss() }
                }
            }
        }
        .environment(\.colorScheme, .dark)
        .onAppear {
            loader.load(key) { done in
                model.picture(key: key) { picture in
                    // Kotlin calls this on the main thread.
                    MainActor.assumeIsolated { failed = picture == nil }
                    done(picture)
                }
            }
        }
        .onDisappear { loader.stop() }
    }
}
