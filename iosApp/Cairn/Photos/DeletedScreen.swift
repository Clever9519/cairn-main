import Shared
import SwiftUI

/*
 * P33.10: Recently Deleted, pushed over the Photos tab, on the shared `RecentlyDeletedModel` (through `IosDeleted`):
 * tiles with the days they have left, Select, then Restore or Delete (asked, rose: it cannot be undone), and "Empty
 * Recently Deleted" in the "…" menu. Leaving it reads the grid again, so restored items come back at once.
 *
 * Fix round after build 12 (iPhone 12): the tiles were greyed out and could not be opened, and Restore and Delete sat
 * behind the tab bar. A tile now opens the viewer (Restore, Delete Now) when not selecting, the tab bar stays hidden
 * here, and Restore and Delete are a glass bar of this page's own above the bottom edge.
 */
@MainActor
@Observable
final class DeletedBox {
    let deleted: IosDeleted
    let watch: KotlinWatch

    init(_ deleted: IosDeleted) {
        self.deleted = deleted
        watch = KotlinWatch { deleted.watched() }
    }

    func close() {
        watch.close()
        deleted.close()
    }
}

struct DeletedScreen: View {
    let gallery: IosGallery
    /// Photos, the Vault tab or its Storage page: whichever pushed it.
    let open: () -> IosDeleted?
    /// It has gone: restored items show at once where it was opened from.
    let onGone: () -> Void
    @State private var box: DeletedBox?

    var body: some View {
        Group {
            if let box {
                DeletedGrid(deleted: box.deleted, watch: box.watch, gallery: gallery)
            } else {
                Color.clear
            }
        }
        .onAppear {
            if box == nil, let made = open() { box = DeletedBox(made) }
        }
        .onDisappear {
            box?.close()
            box = nil
            onGone()
        }
    }
}

private struct DeletedGrid: View {
    let deleted: IosDeleted
    let watch: KotlinWatch
    let gallery: IosGallery
    @State private var selecting = false
    @State private var askDelete = false
    @State private var askEmpty = false
    /// What the question to empty was asked about.
    @State private var emptyAsked: [String] = []
    @Environment(\.horizontalSizeClass) private var widthClass
    /// Beside the Vault's rows it has half the screen, and nothing to go back to.
    @Environment(\.vaultPageAlone) private var alone
    @State private var viewing: ViewerTarget?
    @Namespace private var zoom

    var body: some View {
        let _ = watch.tick
        let tiles = deleted.tiles
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text(W.DELETED_WAIT)
                    .font(.footnote)
                    .foregroundStyle(Palette.muted)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 10)
                if tiles.isEmpty {
                    EmptyMessage(title: W.NOTHING_HERE, mood: CatMood.asleep)
                } else {
                    // Even on a regular width, so a gap lies on iPhone Duo's fold.
                    let columns: Int = widthClass == .regular && !alone ? 6 : 3
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: columns), spacing: 2) {
                        ForEach(tiles, id: \.key) { tile in
                            DeletedTile(deleted: deleted, watch: watch, tile: tile, selecting: selecting, zoom: zoom, onOpen: {
                                guard let viewer = deleted.openViewer(key: tile.key) else { return }
                                viewing = ViewerTarget(key: tile.key, box: ViewerBox(viewer))
                            }, onSelect: {
                                if !selecting { selecting = true }
                                deleted.toggle(key: tile.key)
                            })
                        }
                    }
                }
                Color.clear.frame(height: 90)
            }
        }
        .safeAreaInset(edge: .bottom) {
            if selecting {
                GlassEffectContainer(spacing: 12) {
                    HStack(spacing: 12) {
                        Button {
                            deleted.restoreSelected()
                            selecting = false
                        } label: {
                            Label(W.RESTORE, systemImage: "arrow.uturn.backward").frame(minHeight: 36)
                        }
                        .buttonStyle(.glass)
                        .disabled(deleted.selectedCount == 0 || deleted.busy)
                        Button(role: .destructive) {
                            askDelete = true
                        } label: {
                            Label(W.DELETE, systemImage: "trash").frame(minHeight: 36)
                        }
                        .buttonStyle(.glass)
                        .tint(Palette.rose)
                        .disabled(deleted.selectedCount == 0 || deleted.busy)
                    }
                }
                .padding(.bottom, 8)
            }
        }
        .fullScreenCover(item: $viewing) { target in
            ViewerScreen(box: target.box, gallery: gallery, startKey: target.key, over: .deleted(deleted))
                .navigationTransition(.zoom(sourceID: target.key, in: zoom))
        }
        .navigationTitle(selecting ? W.selected(count: deleted.selectedCount) : W.RECENTLY_DELETED)
        .navigationBarTitleDisplayMode(selecting ? .inline : .large)
        .navigationBarBackButtonHidden(alone)
        // Build 25: the tab bar stays on Recently Deleted and goes only while picking, as on Photos, so it is in place the
        // moment the page slides back (a pushed page that hides it gets it back late).
        .toolbar(selecting ? .hidden : .automatic, for: .tabBar)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if selecting {
                    Button(W.DONE) {
                        deleted.clearSelection()
                        selecting = false
                    }
                } else if !tiles.isEmpty {
                    Button(W.SELECT) { selecting = true }
                    Menu {
                        Button(W.EMPTY_DELETED, systemImage: "trash", role: .destructive) {
                            emptyAsked = deleted.tiles.map(\.key)
                            askEmpty = true
                        }
                    } label: {
                        Label(W.MORE, systemImage: "ellipsis")
                    }
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    gallery.lockNow()
                } label: {
                    Label(W.LOCK, systemImage: "lock.fill")
                }
            }
        }
        .confirmationDialog(W.deleteNow(count: deleted.selectedCount), isPresented: $askDelete, titleVisibility: .visible) {
            Button(W.DELETE_NOW, role: .destructive) {
                deleted.deleteNowSelected()
                selecting = false
            }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(deleted.selectedCount == 1 ? W.GONE_FOR_GOOD_ONE : W.GONE_FOR_GOOD)
        }
        .confirmationDialog(W.EMPTY_DELETED + "?", isPresented: $askEmpty, titleVisibility: .visible) {
            Button(W.EMPTY_DELETED, role: .destructive) { deleted.empty(asked: emptyAsked) }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            Text(W.GONE_FOR_GOOD)
        }
        .alert(
            deleted.failureText ?? "",
            isPresented: Binding(get: { deleted.failureText != nil }, set: { if !$0 { deleted.dismissFailures() } })
        ) {
            Button(W.OK) { deleted.dismissFailures() }
        }
    }
}

private struct DeletedTile: View {
    let deleted: IosDeleted
    let watch: KotlinWatch
    let tile: IosTile
    let selecting: Bool
    let zoom: Namespace.ID
    let onOpen: () -> Void
    /// A tap on a recording, file or note, which has no viewer: it is selected, for Restore or Delete.
    let onSelect: () -> Void

    var body: some View {
        let _ = watch.tick
        let selected = selecting && deleted.isSelected(key: tile.key)
        let kind = Int(deleted.kind(key: tile.key))
        Button {
            if selecting || kind > 1 { onSelect() } else { onOpen() }
        } label: {
            face(kind)
                .aspectRatio(1, contentMode: .fit)
                .overlay(alignment: .bottomLeading) {
                    Text(tile.durationText ?? "")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.white)
                        .shadow(color: .black.opacity(0.5), radius: 2)
                        .padding(5)
                }
                .overlay(alignment: .bottomTrailing) {
                    if selected {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.title3)
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(.white, Palette.emberFill)
                            .padding(4)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .matchedTransitionSource(id: tile.key, in: zoom)
        .accessibilityLabel(tile.label)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    /// A photo or a video shows its picture; a recording, file or note its symbol and name (build 15).
    @ViewBuilder private func face(_ kind: Int) -> some View {
        if kind <= 1 {
            ThumbView(key: tile.key) { key, done in deleted.thumbnail(key: key, onReady: done) }
        } else {
            ZStack {
                Color(.secondarySystemBackground)
                VStack(spacing: 6) {
                    Image(systemName: kind == 2 ? "waveform" : (kind == 3 ? "doc" : "note.text"))
                        .font(.title2)
                        .foregroundStyle(Palette.ember)
                    Text(deleted.name(key: tile.key))
                        .font(.caption)
                        .foregroundStyle(Color.primary)
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                        .privacySensitive()
                }
                .padding(8)
            }
        }
    }
}
