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

    var body: some View {
        Group {
            if let storage { StorageList(box: storage) } else { Color.clear }
        }
        .modifier(VaultPageBars(title: V.STORAGE, gallery: gallery))
        .onAppear {
            if storage == nil, let made = box.session.openStorage() {
                storage = SessionBox(made, read: { made.watched() }, close: { made.close() })
            }
        }
        .onDisappear {
            storage?.close()
            storage = nil
        }
    }
}

private struct StorageList: View {
    let box: SessionBox<IosStorage>
    @State private var askEmpty = false
    @State private var askMove = false

    private var model: IosStorage { box.session }

    var body: some View {
        let _ = box.watch.tick
        let parts = model.parts
        List {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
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
                        TwoLines(title: part.title, line: part.detail)
                        Spacer(minLength: 8)
                        Text(part.size).foregroundStyle(Palette.muted)
                    }
                    .accessibilityElement(children: .combine)
                }
                LabeledContent(V.FREE, value: model.free)
            } footer: {
                Text(V.SIZES_NOTE)
            }
            if model.deletedCount > 0 {
                Section {
                    Button(V.EMPTY_ROW, role: .destructive) { askEmpty = true }.disabled(model.busy)
                }
            }
            duplicates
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
            if !model.movedKeys.isEmpty {
                UndoBar(text: model.movedText, onUndo: { model.undoMove() }, onTimeout: { model.clearUndo() }).padding(.bottom, 12)
            }
        }
        .alert(V.EMPTY_TITLE, isPresented: $askEmpty) {
            Button(V.EMPTY, role: .destructive) { model.emptyDeleted() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.emptyBody(count: model.deletedCount))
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
                        HStack {
                            TwoLines(title: copy.title, line: copy.detail)
                            Spacer(minLength: 8)
                            if copy.kept { Label(V.KEEP, systemImage: "checkmark.circle.fill").font(.subheadline.weight(.semibold)).foregroundStyle(Palette.green) }
                        }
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
