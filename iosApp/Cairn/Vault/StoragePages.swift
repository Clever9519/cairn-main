import Shared
import SwiftUI

/*
 * P33.13: Storage (what takes room, true copies, Recently Deleted, the question about originals) and Unlock History
 * (without photos on iPhone, D5). Nothing here deletes for good without its question first.
 */

struct StoragePage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    @State private var storage: SessionBox<IosStorage>?
    @State private var similar: SessionBox<IosSimilar>?

    var body: some View {
        Group {
            if let storage { StorageList(box: storage, similar: similar) } else { Color.clear }
        }
        .modifier(VaultPageBars(title: V.STORAGE, gallery: gallery))
        .onAppear {
            if storage == nil, let made = box.session.openStorage() {
                storage = SessionBox(made, read: { made.watched() }, close: { made.close() })
                if let alike = made.openSimilar() {
                    similar = SessionBox(alike, read: { alike.watched() }, close: { alike.close() })
                }
            }
        }
        .onDisappear {
            storage?.close()
            storage = nil
            similar?.close()
            similar = nil
        }
    }
}

private struct StorageList: View {
    let box: SessionBox<IosStorage>
    let similar: SessionBox<IosSimilar>?
    /// The similar photo shown whole.
    @State private var looking: KeyTarget?
    @State private var askEmpty = false
    /// How many the question counted.
    @State private var askedCount: Int32 = 0
    @State private var askMove = false

    @Environment(\.dynamicTypeSize) private var textSize

    private var model: IosStorage { box.session }

    /// Side by side; at the accessibility text sizes one above the other.
    private func beside(_ spacing: CGFloat, _ alignment: VerticalAlignment = .center) -> AnyLayout {
        textSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: alignment, spacing: spacing))
    }

    var body: some View {
        let _ = box.watch.tick
        let parts = model.parts
        let _ = similar?.watch.tick
        List {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    let top = beside(6, .firstTextBaseline)
                    top {
                        Text(model.total).font(.title.bold())
                        Text(V.IN_YOUR_VAULT).foregroundStyle(Palette.muted)
                    }
                    Text(model.itemsLine).font(.subheadline).foregroundStyle(Palette.muted)
                    StorageBar(shares: parts.map { Double($0.share) }, colours: parts.map { colour($0.key) }).frame(height: 14)
                }
                .padding(.vertical, 6)
                .accessibilityElement(children: .combine)
                ForEach(parts, id: \.key) { part in
                    HStack(spacing: 12) {
                        Circle().fill(colour(part.key)).frame(width: 10, height: 10).accessibilityHidden(true)
                        let row = beside(12)
                        row {
                            TwoLines(title: part.title, line: part.detail)
                            if !textSize.isAccessibilitySize { Spacer(minLength: 8) }
                            Text(part.size).foregroundStyle(Palette.muted)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .accessibilityElement(children: .combine)
                }
                LabeledContent(V.FREE, value: model.free)
            } footer: {
                Text(V.SIZES_NOTE)
            }
            if model.deletedCount > 0 {
                Section {
                    Button(V.EMPTY_ROW, role: .destructive) {
                        askedCount = model.askToEmpty()
                        askEmpty = askedCount > 0
                    }
                    .disabled(model.busy)
                }
            }
            if model.hasPictures {
                Section {
                    Button { model.showLargest() } label: {
                        HStack(spacing: 12) {
                            TwoLines(title: model.largestTitle, line: model.largestDetail)
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                }
            }
            duplicates
            if let similar {
                SimilarSections(box: similar, enabled: !model.busy && !model.checking) { looking = KeyTarget(key: $0) }
            }
            Section {
                Toggle(isOn: Binding(get: { model.offersToDeleteOriginals }, set: { model.changeOffersToDeleteOriginals(on: $0) })) {
                    Text(V.ORIGINALS)
                }
                .tint(Palette.switchOn)
            } header: {
                Text(V.ADDING)
            } footer: {
                Text(V.ORIGINALS_NOTE)
            }
        }
        .overlay(alignment: .bottomTrailing) {
            VStack(alignment: .trailing, spacing: 10) {
                if !model.movedKeys.isEmpty {
                    UndoBar(text: model.movedText, onUndo: { model.undoMove() }, onTimeout: { model.clearUndo() })
                }
                if let similar, let moved = similar.session.movedText {
                    UndoBar(text: moved, onUndo: {
                        similar.session.undo()
                        model.refresh()
                    }, onTimeout: { similar.session.dismissUndo() })
                }
            }
            .padding(.bottom, 12)
        }
        .modifier(SimilarFlows(box: similar, looking: $looking))
        // Photos moved by Similar Photos: the sizes are read again.
        .onChange(of: similar?.session.movedText) { _, _ in model.refresh() }
        // Copies moved, brought back or deleted here leave Similar Photos' groups.
        .onChange(of: model.movedText) { _, _ in similar?.session.refresh() }
        .onChange(of: model.busy) { _, _ in similar?.session.refresh() }
        .alert(V.EMPTY_TITLE, isPresented: $askEmpty) {
            Button(V.EMPTY, role: .destructive) { model.emptyDeleted() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.emptyBody(count: askedCount))
        }
        .alert(V.moveTitle(count: model.extraCount), isPresented: $askMove) {
            Button(V.MOVE) { model.moveExtraCopies() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.MOVE_BODY)
        }
        .alert(
            model.message ?? "",
            isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.dismissMessage() } })
        ) {
            Button(W.OK) { model.dismissMessage() }
        }
    }

    @ViewBuilder private var duplicates: some View {
        let groups = model.groups
        Section {
            if model.checking {
                HStack(spacing: 12) {
                    ProgressView(value: Double(model.progress)).tint(Palette.ember)
                    Button(V.STOP) { model.stopChecking() }.buttonStyle(.borderless)
                }
            } else {
                if model.checked && groups.isEmpty {
                    EmptyMessage(title: V.NO_DUPLICATES, line: V.NO_DUPLICATES_LINE, mood: CatMood.asleep)
                }
                Button(model.checked ? V.CHECK_AGAIN : V.FIND_DUPLICATES) { model.findDuplicates() }.disabled(model.busy)
            }
        } header: {
            Text(V.DUPLICATES)
        } footer: {
            Text(groups.isEmpty ? V.DUPLICATES_NOTE : V.KEEP_NOTE)
        }
        ForEach(groups, id: \.key) { group in
            Section(group.title) {
                ForEach(group.copies, id: \.key) { copy in
                    Button { model.keep(group: group, key: copy.key) } label: {
                        let row = beside(8)
                        row {
                            TwoLines(title: copy.title, line: copy.detail)
                            if !textSize.isAccessibilitySize { Spacer(minLength: 8) }
                            if copy.kept { Label(V.KEEP, systemImage: "checkmark.circle.fill").font(.subheadline.weight(.semibold)).foregroundStyle(Palette.green) }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(copy.kept ? .isSelected : [])
                }
            }
        }
        if model.extraCount > 0 {
            Section {
                Button(V.moveCopies(count: model.extraCount)) { askMove = true }.disabled(model.busy)
            }
        }
    }

    private func colour(_ key: String) -> Color {
        switch key {
        case "PHOTOS": Palette.emberFill
        case "VIDEOS": Palette.amber
        case "RECORDINGS": Palette.green
        case "FILES": Palette.rose
        case "NOTES": Color(.systemTeal)
        default: Palette.muted.opacity(0.6)
        }
    }
}

/// The parts of the vault's size side by side. The rows under it say the same in words.
private struct StorageBar: View {
    let shares: [Double]
    let colours: [Color]

    var body: some View {
        GeometryReader { space in
            HStack(spacing: 2) {
                ForEach(shares.indices, id: \.self) { i in
                    if shares[i] > 0 { colours[i].frame(width: max(3, (space.size.width - CGFloat(shares.count) * 2) * shares[i])) }
                }
                Spacer(minLength: 0)
            }
        }
        .background(Color(.tertiarySystemFill))
        .clipShape(.capsule)
        .accessibilityHidden(true)
    }
}

struct HistoryPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    @State private var history: SessionBox<IosHistory>?

    var body: some View {
        Group {
            if let history { HistoryList(box: history) } else { Color.clear }
        }
        .modifier(VaultPageBars(title: V.HISTORY, gallery: gallery))
        .onAppear {
            if history == nil, let made = box.session.openHistory() {
                history = SessionBox(made, read: { made.watched() }, close: { made.close() })
            }
        }
        .onDisappear {
            history?.close()
            history = nil
        }
    }
}

private struct HistoryList: View {
    let box: SessionBox<IosHistory>
    @State private var askClear = false

    private var model: IosHistory { box.session }

    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                Toggle(isOn: Binding(get: { model.on }, set: { model.changeOn(on: $0) })) { Text(V.HISTORY_SWITCH) }
                    .tint(Palette.switchOn)
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text(V.HISTORY_NOTE)
                    ForEach(V.HISTORY_LIMITS, id: \.self) { Text($0) }
                }
            }
            if model.ready && model.count == 0 && model.on {
                Section {
                    EmptyMessage(title: V.HISTORY_EMPTY, line: V.HISTORY_EMPTY_LINE, mood: CatMood.asleep)
                }
                .listRowBackground(Color.clear)
            }
            if model.count > 0 && !model.on {
                Section { Text(V.HISTORY_OFF_KEPT).foregroundStyle(Palette.muted) }
            }
            ForEach(Array(model.days.enumerated()), id: \.offset) { _, day in
                Section(day.title) {
                    ForEach(day.rows, id: \.key) { row in
                        LabeledContent {
                            Text(row.time)
                        } label: {
                            Label {
                                Text(row.title)
                            } icon: {
                                Image(systemName: row.wrong ? "xmark.circle.fill" : "lock.open.fill")
                                    .foregroundStyle(row.wrong ? Palette.rose : Palette.muted)
                            }
                        }
                    }
                }
            }
            if model.count > 0 {
                Section {
                    Button(V.HISTORY_CLEAR, role: .destructive) { askClear = true }.disabled(model.clearing)
                } footer: {
                    Text(model.countText)
                }
            }
        }
        .alert(V.HISTORY_CLEAR_TITLE, isPresented: $askClear) {
            Button(V.HISTORY_CLEAR, role: .destructive) { model.clear() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.HISTORY_CLEAR_BODY)
        }
        .alert(V.NOT_SAVED_TITLE, isPresented: Binding(get: { model.notSaved }, set: { if !$0 { model.dismissNotSaved() } })) {
            Button(W.OK) { model.dismissNotSaved() }
        } message: {
            Text(V.NOT_SAVED_BODY)
        }
        .alert(
            model.message ?? "",
            isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.dismissMessage() } })
        ) {
            Button(W.OK) { model.dismissMessage() }
        }
    }
}
