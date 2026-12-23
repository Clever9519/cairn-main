import SwiftUI

struct PhotosScreen: View {
    @Environment(AppModel.self) private var model
    @Namespace private var zoom
    @State private var filter = "All"
    @Environment(\.horizontalSizeClass) private var width

    /// An even number of columns when the width is regular (iPhone Duo's inner display, plan §4.8), so the gap between
    /// two columns, not a photo, lies on the fold. The grid then runs under the side insets, edge to edge.
    private var columns: Int { width == .regular ? model.columns * 2 : model.columns }

    var body: some View {
        @Bindable var model = model
        NavigationStack(path: $model.path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0, pinnedViews: []) {
                    if !model.selecting { albums }
                    ForEach(model.months) { month in
                        HStack(alignment: .firstTextBaseline) {
                            Text(month.id).font(.title3.bold()).accessibilityAddTraits(.isHeader)
                            Spacer()
                            Text("\(month.photos.count) items").font(.subheadline).foregroundStyle(Palette.muted)
                        }
                        .padding(.horizontal, 16).padding(.top, 22).padding(.bottom, 10)
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: columns), spacing: 2) {
                            ForEach(month.photos) { tile($0) }
                        }
                        .ignoresSafeArea(.container, edges: width == .regular ? .horizontal : [])
                    }
                }
                .padding(.bottom, Start.addInToolbar || model.selecting ? 8 : 72)
            }
            .gesture(MagnifyGesture().onEnded { pinch in
                withAnimation { model.columns = pinch.magnification > 1 ? max(2, model.columns - 1) : min(6, model.columns + 1) }
            })
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(model.selecting ? .inline : .large)
            .toolbar { if model.selecting { selectionBars } else { bars } }
            .toolbarVisibility(model.selecting ? .hidden : .automatic, for: .tabBar)
            .overlay(alignment: .bottomTrailing) { if !Start.addInToolbar && !model.selecting { floating } }
            .navigationDestination(for: Photo.self) { photo in
                ViewerScreen(shown: photo.id).navigationTransition(.zoom(sourceID: photo.id, in: zoom))
            }
        }
        // Bar symbols are plain. Ember is for the one thing to do next (DESIGN.md principle 2).
        .tint(.primary)
    }

    private var title: String {
        guard model.selecting else { return "Photos" }
        return model.selected.isEmpty ? label("Select Items", "Select items") : "\(model.selected.count) Selected"
    }

    private var albums: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 12) {
                ForEach([("Family", 7, 24), ("Trips", 13, 61), ("Documents", 26, 12), ("Home", 18, 9)], id: \.0) { name, cover, count in
                    Button {} label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Image(uiImage: MadeUp.image(cover)).resizable().scaledToFill()
                                .frame(width: 132, height: 132).clipShape(.rect(cornerRadius: 20))
                                .padding(.bottom, 5)
                            Text(name).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                            Text("\(count)").font(.footnote).foregroundStyle(Palette.muted)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(name), \(count) items")
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        .padding(.top, 8)
    }

    @ViewBuilder private func tile(_ photo: Photo) -> some View {
        let picked = model.selected.contains(photo.id)
        Button {
            if model.selecting {
                if picked { model.selected.remove(photo.id) } else { model.selected.insert(photo.id) }
            } else { model.path = [photo] }
        } label: {
            Color.clear.aspectRatio(1, contentMode: .fit)
                .overlay { Image(uiImage: MadeUp.image(photo.id)).resizable().scaledToFill() }
                .clipped()
                .overlay { if picked { Color.black.opacity(0.35) } }
                .overlay(alignment: .bottomLeading) {
                    HStack(spacing: 4) {
                        if photo.favourite { Image(systemName: "heart.fill") }
                        if photo.isVideo { Text("0:24").monospacedDigit() }
                    }
                    .font(.caption.weight(.semibold)).foregroundStyle(.white).shadow(color: .black.opacity(0.6), radius: 2).padding(6)
                    .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                }
                .overlay(alignment: .bottomTrailing) {
                    if picked {
                        Image(systemName: "checkmark.circle.fill").font(.title3)
                            .symbolRenderingMode(.palette).foregroundStyle(Palette.onEmber, Palette.emberFill).padding(5)
                    }
                }
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .matchedTransitionSource(id: photo.id, in: zoom)
        .accessibilityLabel("\(photo.isVideo ? "Video" : "Photo"), \(photo.day)\(photo.favourite ? ", favourite" : "")")
        .accessibilityAddTraits(picked ? .isSelected : [])
        .contextMenu {
            Button(label("Add to Album", "Add to album"), systemImage: "rectangle.stack.badge.plus") {}
            Button(photo.favourite ? "Unfavourite" : "Favourite", systemImage: photo.favourite ? "heart.slash" : "heart") { model.toggleFavourite(photo) }
            Button("Share", systemImage: "square.and.arrow.up") {}
            Divider()
            Button("Delete", systemImage: "trash", role: .destructive) {}
        }
    }

    @ToolbarContentBuilder private var bars: some ToolbarContent {
        if Start.addInToolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button(label("Take Photo", "Take photo"), systemImage: "camera") {}
                    Button(label("Record Video", "Record video"), systemImage: "video") {}
                    Button(label("Scan Document", "Scan document"), systemImage: "doc.viewfinder") {}
                    Button(label("Import Photos", "Import photos"), systemImage: "square.and.arrow.down") {}
                } label: { Label("Add", systemImage: "plus").foregroundStyle(Palette.onEmber) }
                .menuStyle(.button).buttonStyle(.glassProminent).tint(Palette.emberFill)
            }
            ToolbarSpacer(.fixed, placement: .topBarTrailing)
        }
        ToolbarItem(placement: .topBarTrailing) { Button("Search", systemImage: "magnifyingglass") {} }
        ToolbarItem(placement: .topBarTrailing) {
            Menu("More", systemImage: "ellipsis") {
                Button("Select", systemImage: "checkmark.circle") { model.selecting = true }
                Button(label("New Album", "New album"), systemImage: "rectangle.stack.badge.plus") {}
                Picker("Show", selection: $filter) {
                    ForEach(["All", "Photos", "Videos", "Favourites"], id: \.self) { Text($0) }
                }
                .pickerStyle(.menu)
            }
        }
        ToolbarSpacer(.fixed, placement: .topBarTrailing)
        // On its own, at the edge: the one button that must never move or hide.
        ToolbarItem(placement: .topBarTrailing) { Button("Lock", systemImage: "lock.fill") { model.lock() } }
    }

    @ToolbarContentBuilder private var selectionBars: some ToolbarContent {
        ToolbarItem(placement: .topBarTrailing) {
            Button { model.selecting = false; model.selected = [] } label: { Label("Done", systemImage: "checkmark").foregroundStyle(Palette.onEmber) }
                .buttonStyle(.glassProminent).tint(Palette.emberFill)
        }
        ToolbarItemGroup(placement: .bottomBar) {
            Button("Share", systemImage: "square.and.arrow.up") {}
        }
        ToolbarSpacer(.flexible, placement: .bottomBar)
        ToolbarItemGroup(placement: .bottomBar) {
            Button("Favourite", systemImage: "heart") {}
            Button(label("Add to Album", "Add to album"), systemImage: "rectangle.stack.badge.plus") {}
        }
        ToolbarSpacer(.flexible, placement: .bottomBar)
        ToolbarItem(placement: .bottomBar) { Button("Delete", systemImage: "trash") {} }
    }

    private var floating: some View {
        FloatingPair(side: "Import", sideSymbol: "square.and.arrow.down", main: "Camera", mainSymbol: "camera.fill",
                     onSide: {}, onMain: { model.cameraShown = true })
    }
}

struct ViewerScreen: View {
    @Environment(AppModel.self) private var model
    @State var shown: Int

    private var photo: Photo { model.photos[shown] }

    var body: some View {
        @Bindable var model = model
        TabView(selection: $shown) {
            ForEach(model.photos) { photo in
                Image(uiImage: MadeUp.image(photo.id, large: true)).resizable().scaledToFit()
                    .accessibilityLabel("\(photo.isVideo ? "Video" : "Photo"), \(photo.day)").tag(photo.id)
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
        .ignoresSafeArea()
        .background(Color.black.ignoresSafeArea())
        .navigationTitle(photo.day)
        .navigationSubtitle(photo.time)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarVisibility(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { Button("Lock", systemImage: "lock.fill") { model.lock() } }
            ToolbarItem(placement: .bottomBar) { Button("Share", systemImage: "square.and.arrow.up") {} }
            ToolbarSpacer(.flexible, placement: .bottomBar)
            ToolbarItemGroup(placement: .bottomBar) {
                Button(photo.favourite ? "Unfavourite" : "Favourite", systemImage: photo.favourite ? "heart.fill" : "heart") { model.toggleFavourite(photo) }
                    .contentTransition(.symbolEffect(.replace))
                Button("Info", systemImage: "info.circle") { model.infoShown = true }
                Button("Edit", systemImage: "slider.horizontal.3") {}
            }
            ToolbarSpacer(.flexible, placement: .bottomBar)
            ToolbarItem(placement: .bottomBar) { Button("Delete", systemImage: "trash") {} }
        }
        .environment(\.colorScheme, .dark)
        .toolbarColorScheme(.dark, for: .navigationBar, .bottomBar)
        .sheet(isPresented: $model.infoShown) { InfoSheet(photo: photo) }
    }
}

struct InfoSheet: View {
    let photo: Photo
    @Environment(\.dismiss) private var dismiss
    @State private var note = ""
    @FocusState private var typing: Bool
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        NavigationStack {
            List {
                Section { TextField(label("Add a Note", "Add a note"), text: $note).focused($typing).autocorrectionDisabled() }
                Section {
                    LabeledContent("Taken", value: "\(photo.day), \(photo.time)")
                    LabeledContent("Added to the vault", value: photo.day)
                    LabeledContent("Dimensions", value: "3024 × 4032")
                    LabeledContent("Size", value: "2.4 MB")
                }
            }
            .navigationTitle("Info")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Close", systemImage: "xmark") { dismiss() } } }
        }
        .presentationDetents(textSize.isAccessibilitySize ? [.large] : [.medium, .large])
        // Solid: these are words to read, and glass would tint them with the photo behind.
        .presentationBackground(Color(.systemGroupedBackground))
        .presentationDragIndicator(.visible)
        .onAppear {
            guard Start.screen == "lockdemo" else { return }
            Task { try? await Task.sleep(for: .seconds(1)); typing = true }
        }
    }
}
