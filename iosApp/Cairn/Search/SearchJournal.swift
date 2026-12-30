import Shared
import SwiftUI

/*
 * The Journal's calendar narrowed to what the search found, as the Journal shows it while searching on the Notes tab:
 * the month with its marks, and the matching entries by day. A tap on a day goes to it, a tap on an entry opens it. It
 * reads the Notes tab's own model, given the search's words.
 */
struct SearchJournal: View {
    let box: SessionBox<IosNotesTab>
    let onOpen: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    private var tab: IosNotesTab { box.session }

    var body: some View {
        NavigationStack {
            ScrollViewReader { scroll in
                Watched(box.watch) {
                    let days: [IosJournalDay] = tab.days
                    List {
                        Section { calendar(scroll) }
                        ForEach(days, id: \.day) { day in
                            Section {
                                ForEach(day.entries, id: \.key) { card in entry(card) }
                            } header: {
                                Text(day.heading).id(day.day)
                            }
                        }
                    }
                }
            }
            .privacySensitive()
            // The calendar opens on the newest day that matches, not on a month with nothing to show.
            .onAppear { if let newest = tab.days.max(by: { $0.day < $1.day }) { tab.selectDay(day: newest.day) } }
            .navigationTitle(T.JOURNAL)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(T.CLOSE, systemImage: "xmark") { dismiss() }
                }
            }
        }
    }

    private func entry(_ card: IosNoteCard) -> some View {
        Button { onOpen(card.key) } label: {
            TwoLines(title: card.title.isEmpty ? (card.lines.first?.text ?? T.EMPTY_NOTE) : card.title, line: card.title.isEmpty ? nil : card.lines.first?.text)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private func calendar(_ scroll: ScrollViewProxy) -> some View {
        VStack(spacing: 6) {
            HStack {
                Button("Previous Month", systemImage: "chevron.left") { tab.showMonth(by: -1) }.frame(width: 44, height: 44)
                Spacer()
                Text(tab.monthTitle).font(.headline)
                Spacer()
                Button("Next Month", systemImage: "chevron.right") { tab.showMonth(by: 1) }.frame(width: 44, height: 44)
            }
            .labelStyle(.iconOnly)
            .buttonStyle(.borderless)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: 7), spacing: 2) {
                ForEach(tab.weekdays, id: \.self) { name in
                    Text(name).font(.caption2).foregroundStyle(Palette.muted).accessibilityHidden(true)
                }
                ForEach(tab.cells, id: \.id) { cell in
                    if cell.number == 0 {
                        Color.clear.frame(height: 44).accessibilityHidden(true)
                    } else {
                        Button {
                            tab.selectDay(day: cell.day)
                            if cell.hasEntries { withAnimation { scroll.scrollTo(cell.day, anchor: .top) } }
                        } label: {
                            DayCellView(cell: cell)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(cell.label)
                        .accessibilityAddTraits(cell.selected ? .isSelected : [])
                    }
                }
            }
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
    }
}
