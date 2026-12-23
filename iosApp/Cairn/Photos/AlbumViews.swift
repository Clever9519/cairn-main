import Shared
import SwiftUI

/*
 * P33.10: albums. "Add to Album" is a sheet of the albums with their covers and counts, "New Album…" first; naming an
 * album (new or rename) is an alert with one text field, which shows Android's rule again when a name cannot be used.
 * Names may be typed with any keyboard the owner has set, with no autocorrection, suggestions or Writing Tools
 * (iPhone rule 2).
 */

/// What the name alert is for.
struct NameTarget: Identifiable, Equatable {
    enum Kind: Equatable { case new, rename }
    let kind: Kind
    /// A new album takes the selection.
    let withSelection: Bool
    /// A new album takes this one item (from a tile's menu); empty for none.
    var itemKey: String = ""
    /// Android's rule when the last name could not be used.
    var problem: String? = nil
    var id: String { "\(kind)-\(withSelection)-\(itemKey)-\(problem ?? "")" }
}

struct NameAlert: ViewModifier {
    let tab: IosPhotosTab
    @Binding var target: NameTarget?
    let onMade: () -> Void
    @State private var name = ""

    func body(content: Content) -> some View {
        content
            .alert(
                target?.kind == .rename ? W.RENAME_ALBUM : W.NEW_ALBUM,
                isPresented: Binding(get: { target != nil }, set: { if !$0 { target = nil } }),
                presenting: target
            ) { shown in
                TextField(W.ALBUM_NAME, text: $name)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.words)
                    .writingToolsBehavior(.disabled)
                Button(shown.kind == .rename ? W.SAVE : W.CREATE) { submit(shown) }
                Button(W.CANCEL, role: .cancel) { target = nil }
            } message: { shown in
                if let problem = shown.problem { Text(problem) }
            }
            .onChange(of: target) { _, now in
                // A new ask starts from the album's name (rename) or empty; a retry (with its rule) keeps what was typed.
                if let now, now.problem == nil {
                    name = now.kind == .rename ? tab.albumName : ""
                }
            }
    }

    private func submit(_ shown: NameTarget) {
        let problem: String?
        if shown.kind == .rename {
            problem = tab.renameAlbum(name: name)
        } else {
            problem = tab.createAlbum(name: name, withSelection: shown.withSelection, itemKey: shown.itemKey)
        }
        if let problem {
            var again = shown
            again.problem = problem
            target = nil
            // Shown again with the rule, after this alert has gone.
            Task { @MainActor in target = again }
        } else {
            target = nil
            if shown.withSelection { onMade() }
        }
    }
}

/// The albums to add the selection (or one item) to, with "New Album…" first.
struct AddToAlbumSheet: View {
    let tab: IosPhotosTab
    let watch: KotlinWatch
    /// Empty: the selection.
    let itemKey: String
    let onNew: () -> Void
    let onDone: () -> Void

    var body: some View {
        let _ = watch.tick
        NavigationStack {
            List {
                Button(action: onNew) {
                    Label(W.NEW_ALBUM_DOTS, systemImage: "plus.rectangle.on.rectangle")
                }
                ForEach(tab.albums, id: \.key) { album in
                    Button {
                        tab.addToAlbum(albumKey: album.key, itemKey: itemKey)
                        onDone()
                    } label: {
                        HStack(spacing: 12) {
                            ThumbView(key: album.key) { key, done in tab.albumCover(albumKey: key, onReady: done) }
                                .frame(width: 48, height: 48)
                                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                            VStack(alignment: .leading, spacing: 2) {
                                Text(album.name).foregroundStyle(.primary)
                                Text(album.countText).font(.footnote).foregroundStyle(Palette.muted)
                            }
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .navigationTitle(W.ADD_TO_ALBUM)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(W.CANCEL, action: onDone)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
