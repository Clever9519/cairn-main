import SwiftUI

private struct Doc: Identifiable {
    enum Kind { case scan, pdf, text, other }
    let id: Int
    let name: String
    let detail: String
    let kind: Kind
    var favourite = false
}

struct FilesScreen: View {
    @Environment(AppModel.self) private var model
    @State private var sort = "Newest First"
    @State private var show = "All"

    private let folders = [("Identity", 6), ("Medical", 9), ("Property", 4)]
    private let docs = [
        Doc(id: 1, name: "Blood test report", detail: "Doc scan · 2 pages · December 11", kind: .scan, favourite: true),
        Doc(id: 2, name: "Rent agreement", detail: "PDF · 8 pages · December 8", kind: .pdf),
        Doc(id: 3, name: "Passport", detail: "Doc scan · 2 pages · December 2", kind: .scan),
        Doc(id: 4, name: "Insurance policy 2026", detail: "PDF · 14 pages · November 27", kind: .pdf),
        Doc(id: 5, name: "Router settings", detail: "Text · 4 KB · November 19", kind: .text),
        Doc(id: 6, name: "Family tree", detail: "File · 1.2 MB · November 3", kind: .other),
    ]

    var body: some View {
        NavigationStack {
            List {
                Section(header: Text("Folders").foregroundStyle(Palette.muted)) {
                    ForEach(folders, id: \.0) { name, count in
                        NavigationLink {} label: {
                            Label { Text(name) } icon: { Image(systemName: "folder.fill").foregroundStyle(Palette.muted) }
                                .badge(Text("\(count)").foregroundStyle(Palette.muted))
                        }
                    }
                }
                Section(header: Text("Files").foregroundStyle(Palette.muted)) {
                    ForEach(docs) { row($0) }
                }
            }
            .contentMargins(.bottom, 84, for: .scrollContent)
            .navigationTitle("Files")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { Button("Search", systemImage: "magnifyingglass") {} }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu("More", systemImage: "ellipsis") {
                        Button("Select", systemImage: "checkmark.circle") {}
                        Button("New Folder", systemImage: "folder.badge.plus") {}
                        Picker("Show", selection: $show) { ForEach(["All", "Doc Scans", "PDFs", "Other"], id: \.self) { Text($0) } }.pickerStyle(.menu)
                        Picker("Sort", selection: $sort) { ForEach(["Newest First", "Name", "Size"], id: \.self) { Text($0) } }.pickerStyle(.menu)
                    }
                }
                ToolbarSpacer(.fixed, placement: .topBarTrailing)
                ToolbarItem(placement: .topBarTrailing) { Button("Lock", systemImage: "lock.fill") { model.lock() } }
            }
            .overlay(alignment: .bottomTrailing) {
                FloatingPair(side: "Add Files", sideSymbol: "plus", main: "Scan", mainSymbol: "doc.viewfinder", onSide: {}, onMain: {})
            }
        }
        .tint(.primary)
    }

    private func row(_ doc: Doc) -> some View {
        HStack(spacing: 14) {
            mark(doc.kind).frame(width: 40, height: 48)
            VStack(alignment: .leading, spacing: 3) {
                Text(doc.name)
                Text(doc.detail).font(.subheadline).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
            if doc.favourite { Image(systemName: "heart.fill").font(.footnote).foregroundStyle(Palette.muted).accessibilityLabel("Favourite") }
        }
        .accessibilityElement(children: .combine)
        .swipeActions(edge: .trailing) {
            Button("Delete", systemImage: "trash", role: .destructive) {}
            Button("Share", systemImage: "square.and.arrow.up") {}.tint(.gray)
        }
        .swipeActions(edge: .leading) { Button("Favourite", systemImage: "heart") {}.tint(Palette.ember) }
    }

    @ViewBuilder private func mark(_ kind: Doc.Kind) -> some View {
        if kind == .scan { PaperMark() } else {
            Image(systemName: kind == .pdf ? "richtext.page.fill" : kind == .text ? "text.page.fill" : "document.fill")
                .font(.title).foregroundStyle(Palette.muted).accessibilityHidden(true)
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        }
    }
}

/// A small picture of a made-up page.
private struct PaperMark: View {
    var body: some View {
        Canvas { c, size in
            c.fill(Path(roundedRect: CGRect(x: 3, y: 1, width: size.width - 6, height: size.height - 2), cornerRadius: 4), with: .color(Color(white: 0.97)))
            for i in 0..<6 {
                let wide = [0.5, 0.62, 0.58, 0.62, 0.4, 0.55][i]
                c.fill(Path(CGRect(x: 8, y: 8 + Double(i) * 6, width: size.width * wide, height: i == 0 ? 3 : 1.6)), with: .color(Color(white: i == 0 ? 0.25 : 0.6)))
            }
        }
        .overlay { RoundedRectangle(cornerRadius: 4).stroke(.quaternary, lineWidth: 0.5).padding(.horizontal, 3).padding(.vertical, 1) }
        .accessibilityHidden(true)
    }
}

