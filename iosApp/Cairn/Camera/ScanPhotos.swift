import Shared
import SwiftUI
import UIKit

/*
 * Doc Scan's pages beside the shutter, and "+" (Owner, build 18; Android's P32.3). With no page yet the box is "+"; then
 * it shows this scan's pages and a tap opens them, with a small "+" on its corner. "+" offers Apple's Photos and, when the
 * open vault holds a photo, the vault. Either way a photo is read into memory only and the original stays as it is.
 */
struct PageStack: View {
    let box: CameraBox

    var body: some View {
        let _ = box.watch.tick
        let scan = box.camera.scan
        let pages = scan.stack
        if pages.isEmpty {
            AddPhotos(box: box) {
                RoundedRectangle(cornerRadius: 8)
                    .strokeBorder(.white.opacity(0.6), style: StrokeStyle(lineWidth: 1.5, dash: [4, 4]))
                    .overlay { Image(systemName: "plus").font(.system(size: 20, weight: .medium)).foregroundStyle(.white) }
                    .frame(width: 44, height: 56)
                    .contentShape(.rect)
            }
        } else {
            Button { scan.review() } label: {
                ZStack {
                    ForEach(Array(pages.enumerated()), id: \.element.id) { i, page in
                        Color(.secondarySystemFill)
                            .overlay { if let picture = page.picture { Image(uiImage: picture).resizable().scaledToFill() } }
                            .frame(width: 44, height: 56)
                            .clipShape(.rect(cornerRadius: 8))
                            .overlay { RoundedRectangle(cornerRadius: 8).strokeBorder(.white.opacity(0.8), lineWidth: 1) }
                            .rotationEffect(.degrees(Double(i - pages.count + 1) * 6))
                    }
                }
                .overlay(alignment: .topTrailing) {
                    Text("\(scan.pageTotal)").font(.caption.weight(.bold).monospacedDigit()).foregroundStyle(Palette.onEmber)
                        .frame(minWidth: 22, minHeight: 22)
                        .background(Palette.emberFill, in: .capsule)
                        .offset(x: 8, y: -8)
                        .dynamicTypeSize(...DynamicTypeSize.large)
                }
                .privacySensitive()
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Pages Taken")
            .accessibilityValue("\(scan.pageTotal)")
            // On the corner facing the count: 44 points to touch around a small white disc.
            .overlay(alignment: .topLeading) {
                if scan.canPick {
                    AddPhotos(box: box) {
                        Image(systemName: "plus").font(.system(size: 12, weight: .bold)).foregroundStyle(.black)
                            .frame(width: 24, height: 24)
                            .background(.white, in: .circle)
                            .frame(width: 44, height: 44)
                            .contentShape(.rect)
                    }
                    .offset(x: -18, y: -22)
                }
            }
        }
    }
}

/// "+": a menu of the two places, or straight to Apple's picker while the vault holds no photo.
private struct AddPhotos<Face: View>: View {
    let box: CameraBox
    @ViewBuilder let face: Face

    var body: some View {
        let _ = box.watch.tick
        let scan = box.camera.scan
        Group {
            if scan.vaultHasPhotos {
                Menu {
                    Button("From Photos", systemImage: "photo.on.rectangle") { fromPhotos(scan) }
                    Button(T.FROM_THE_VAULT, systemImage: "lock.rectangle.stack") { scan.openVaultList() }
                } label: {
                    face
                }
            } else {
                Button { scan.pickFromPhotos() } label: { face }
            }
        }
        .buttonStyle(.plain)
        .disabled(!scan.canPick)
        .accessibilityLabel("Add Photos")
    }

    /// Once the menu has gone: Apple's picker cannot open over a menu that is closing.
    private func fromPhotos(_ scan: IosScan) {
        Task {
            try? await Task.sleep(for: .milliseconds(350))
            scan.pickFromPhotos()
        }
    }
}

/// "From the Vault": the open vault's photos, newest first. Each tap adds one, numbered in the order the pages will have.
struct VaultPhotosSheet: View {
    let box: CameraBox
    @State private var keys: [String] = []
    @State private var picked: [String] = []

    var body: some View {
        let _ = box.watch.tick
        let scan = box.camera.scan
        let full: Bool = picked.count >= Int(scan.roomLeft)
        // Plain values into the grid: it keeps a tile whose closure holds nothing new.
        let chosen = picked
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: 3), spacing: 2) {
                    ForEach(Array(keys.enumerated()), id: \.element) { i, key in
                        tile(scan, key: key, number: i + 1, place: chosen.firstIndex(of: key), full: full)
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                if full {
                    Text(scan.noRoomLine).font(.footnote.weight(.semibold)).padding(.horizontal, 14).padding(.vertical, 8)
                        .background(.regularMaterial, in: .capsule).padding(.bottom, 8)
                }
            }
            .navigationTitle(T.FROM_THE_VAULT)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(W.CANCEL) { scan.closeVaultList() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(scan.addLabel(count: Int32(picked.count))) { scan.addFromVault(keys: picked) }
                        .disabled(picked.isEmpty)
                }
            }
        }
        .tint(Palette.ember)
        .privacySensitive()
        .onAppear { if keys.isEmpty { keys = scan.vaultPhotoKeys() } }
    }

    private func tile(_ scan: IosScan, key: String, number: Int, place: Int?, full: Bool) -> some View {
        Button {
            if picked.contains(key) { picked.removeAll { $0 == key } } else if !full { picked.append(key) }
        } label: {
            ThumbView(key: key) { key, done in scan.loadVaultPhoto(key: key, onReady: done) }
                .aspectRatio(1, contentMode: .fit)
                .overlay { if place != nil { Rectangle().strokeBorder(Palette.ember, lineWidth: 3) } }
                .overlay(alignment: .topTrailing) {
                    if let place {
                        Text("\(place + 1)").font(.caption.weight(.bold).monospacedDigit()).foregroundStyle(Palette.onEmber)
                            .frame(minWidth: 24, minHeight: 24)
                            .background(Palette.emberFill, in: .capsule)
                            .padding(6)
                            .dynamicTypeSize(...DynamicTypeSize.large)
                    }
                }
                .opacity(full && place == nil ? 0.4 : 1)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Photo \(number)")
        .accessibilityValue(place.map { "Page \($0 + 1) of those chosen" } ?? "")
        .accessibilityAddTraits(place != nil ? .isSelected : [])
    }
}
