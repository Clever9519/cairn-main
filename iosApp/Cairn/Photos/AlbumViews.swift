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
    let gallery: IosGallery
    /// Screen 16: People and Categories below the albums, once the session is there.
    let fix: SessionBox<IosCorrections>?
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
                if let fix {
                    SmartAddSections(gallery: gallery, box: fix, keys: itemKey.isEmpty ? tab.selectedKeys : [itemKey], onDone: onDone)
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

// MARK: - Screen 10, the People and Categories tiles

/// A tile of the albums row the size of an album: up to four small pictures, two by two, and the name.
struct FolderTile<Picture: View>: View {
    let title: String
    let spoken: String
    let side: CGFloat
    let count: Int
    let onOpen: () -> Void
    @ViewBuilder let picture: (Int) -> Picture

    var body: some View {
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 4) {
                Grid(horizontalSpacing: 6, verticalSpacing: 6) {
                    ForEach(0..<2, id: \.self) { row in
                        GridRow {
                            ForEach(0..<2, id: \.self) { column in
                                let place = row * 2 + column
                                if place < count {
                                    picture(place).aspectRatio(1, contentMode: .fit)
                                } else {
                                    Color.clear.aspectRatio(1, contentMode: .fit)
                                }
                            }
                        }
                    }
                }
                .padding(8)
                .frame(width: side, height: side)
                .background(Color(.secondarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(alignment: .topTrailing) {
                    Image(systemName: "sparkles").font(.caption2).foregroundStyle(Palette.ember).padding(4)
                }
                Text(title).font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                    .lineLimit(1).minimumScaleFactor(0.6)
            }
            .frame(width: side, alignment: .leading)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
        .accessibilityAddTraits(.isButton)
    }
}

/// The People or Categories page over Photos, with its own session, closed when it goes.
private struct SmartFolderPage: View {
    let gallery: IosGallery
    let page: VaultPage
    @State private var box: SessionBox<IosVaultTab>?

    var body: some View {
        Group {
            if let box {
                if page == VaultPage.people {
                    PeoplePage(gallery: gallery, box: box)
                } else {
                    CategoriesPage(gallery: gallery, box: box)
                }
            } else {
                Color.clear
            }
        }
        .onAppear {
            guard box == nil, let tab = gallery.openVaultTab() else { return }
            box = SessionBox(tab, read: { tab.watched() }, close: { tab.close() })
        }
        .onDisappear {
            box?.close()
            box = nil
        }
    }
}

/// The pages the two tiles push; only the grid's own screen has them, never an album pushed over it.
struct SmartFolderPages: ViewModifier {
    let gallery: IosGallery
    @Binding var page: VaultPage?
    let enabled: Bool

    func body(content: Content) -> some View {
        if enabled {
            content
                .navigationDestination(item: $page) { shown in SmartFolderPage(gallery: gallery, page: shown) }
                // The Categories page's own link to People.
                .navigationDestination(for: VaultPage.self) { shown in SmartFolderPage(gallery: gallery, page: shown) }
        } else {
            content
        }
    }
}
