import Combine
import PDFKit
import Shared
import SwiftUI
import UIKit

/*
 * P33.12: the readers. A PDF is shown by Apple's own viewer from memory, with its pages along the bottom and a search;
 * a text file as plain text. Nothing here is a decrypted file. Links in a PDF do nothing (the app opens no web page), and
 * its text cannot be copied or dragged out, as on Android, where the pages are pictures.
 */
struct ReaderScreen: View {
    let gallery: IosGallery
    let tab: IosFilesTab
    let watch: KotlinWatch
    @State private var control = PdfControl()
    @State private var finding = false
    @State private var showPages = false
    @State private var query = ""
    @State private var share: [String]?
    @State private var delete: [String]?
    @State private var pickDate: String?
    @State private var details: KeyTarget?
    @State private var prompt: NamePrompt?

    var body: some View {
        let _ = watch.tick
        let pdf = tab.pdf as? PDFDocument
        NavigationStack {
            Group {
                if let pdf {
                    PdfPages(document: pdf, control: control)
                        .ignoresSafeArea(edges: .bottom)
                        .safeAreaInset(edge: .bottom) { pageBar(pdf) }
                } else {
                    text
                }
            }
            .navigationTitle(tab.readerTitle)
            .navigationSubtitle(tab.readerSubtitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(T.CLOSE, systemImage: "chevron.backward") { tab.closeReader() }
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if pdf != nil {
                        Button(T.FIND, systemImage: "magnifyingglass") { finding.toggle() }
                    }
                    if let key = tab.readerKey, let row = tab.rows.first(where: { $0.key == key }) {
                        Menu {
                            FileMenu(tab: tab, row: row, share: $share, delete: $delete, pickDate: $pickDate, details: $details, prompt: $prompt, inReader: true)
                        } label: {
                            Label(W.MORE, systemImage: "ellipsis")
                        }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) }
            }
            .safeAreaInset(edge: .top) { if finding { findBar(pdf) } }
        }
        .modifier(ItemFlows(actions: tab.actions, watch: watch, active: true, share: $share, delete: $delete, pickDate: $pickDate, onDeleted: { tab.closeReader() }))
        .modifier(NamePromptAlert(prompt: $prompt))
        .modifier(ElsewhereFlow(tab: tab, watch: watch, active: true))
        .sheet(item: $details) { FileDetails(tab: tab, key: $0.key) }
        .onReceive(NotificationCenter.default.publisher(for: .PDFDocumentDidFindMatch).receive(on: DispatchQueue.main)) { note in control.took(note, from: pdf) }
        .onReceive(NotificationCenter.default.publisher(for: .PDFDocumentDidEndFind).receive(on: DispatchQueue.main)) { note in control.ended(note, from: pdf) }
        .onReceive(NotificationCenter.default.publisher(for: .PDFViewPageChanged).receive(on: DispatchQueue.main)) { _ in control.readPage() }
        .onDisappear { control.stop() }
    }

    private var text: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if let cut = tab.textCut {
                    Text(cut).font(.footnote).foregroundStyle(Palette.muted).padding(.bottom, 10)
                }
                ForEach(Array(tab.textParts.enumerated()), id: \.offset) { _, part in
                    Text(verbatim: part).font(.body).frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(20)
        }
        .privacySensitive()
    }

    private func pageBar(_ pdf: PDFDocument) -> some View {
        VStack(spacing: 8) {
            if showPages {
                PdfThumbs(control: control).frame(height: 64)
            }
            Button {
                withAnimation(.snappy) { showPages.toggle() }
            } label: {
                Label("\(control.page + 1) / \(pdf.pageCount)", systemImage: "rectangle.grid.1x2").monospacedDigit().font(.subheadline.weight(.medium))
            }
            .buttonStyle(.glass)
            .accessibilityLabel("\(T.PAGES), \(control.page + 1) of \(pdf.pageCount)")
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
    }

    private func findBar(_ pdf: PDFDocument?) -> some View {
        HStack(spacing: 10) {
            TextField(T.FIND, text: $query)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .writingToolsBehavior(.disabled)
                .submitLabel(.search)
                .onSubmit { if let pdf { control.find(query, in: pdf) } }
            if let said = control.found {
                Text(said).font(.footnote).foregroundStyle(Palette.muted).monospacedDigit()
            }
            Button("Previous Match", systemImage: "chevron.up") { control.step(-1) }.disabled(control.matches.isEmpty)
            Button("Next Match", systemImage: "chevron.down") { control.step(1) }.disabled(control.matches.isEmpty)
            Button(W.DONE) {
                control.stop()
                query = ""
                finding = false
            }
        }
        .labelStyle(.iconOnly)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
    }
}

/// What the reader's bars ask of Apple's viewer: the page on screen, and the matches of a search.
@MainActor
@Observable
final class PdfControl {
    private(set) var page = 0
    private(set) var matches: [PDFSelection] = []
    private(set) var found: String?
    private var at = 0
    private var searching = false
    @ObservationIgnored weak var view: PDFView?
    @ObservationIgnored private weak var searched: PDFDocument?

    func readPage() {
        guard let view, let document = view.document, let now = view.currentPage else { return }
        let index = document.index(for: now)
        if index != NSNotFound, index != page { page = index }
    }

    func find(_ words: String, in document: PDFDocument) {
        stop()
        let wanted = words.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !wanted.isEmpty else { return }
        searched = document
        searching = true
        // Off the main thread; each match comes as a notification.
        document.beginFindString(wanted, withOptions: [.caseInsensitive, .diacriticInsensitive])
    }

    func took(_ note: Notification, from document: PDFDocument?) {
        guard searching, let from = note.object as? PDFDocument, from === document,
              let match = note.userInfo?.values.compactMap({ $0 as? PDFSelection }).first
        else { return }
        matches.append(match)
        if matches.count == 1 { show(0) } else { found = "\(at + 1) / \(matches.count)" }
        if matches.count >= 500 { searched?.cancelFindString() }
    }

    func ended(_ note: Notification, from document: PDFDocument?) {
        guard searching, let from = note.object as? PDFDocument, from === document else { return }
        searching = false
        if matches.isEmpty { found = T.NOTHING_FOUND }
    }

    func step(_ by: Int) {
        guard !matches.isEmpty else { return }
        show((at + by + matches.count) % matches.count)
    }

    private func show(_ index: Int) {
        at = index
        found = "\(index + 1) / \(matches.count)"
        view?.setCurrentSelection(matches[index], animate: true)
        view?.go(to: matches[index])
    }

    func stop() {
        if searching { searched?.cancelFindString() }
        searching = false
        matches = []
        found = nil
        at = 0
        view?.clearSelection()
    }
}

private struct PdfPages: UIViewRepresentable {
    let document: PDFDocument
    let control: PdfControl

    func makeCoordinator() -> LinkStop { LinkStop() }

    func makeUIView(context: Context) -> QuietPDFView {
        let view = QuietPDFView()
        view.displayMode = .singlePageContinuous
        view.autoScales = true
        view.backgroundColor = .secondarySystemBackground
        view.delegate = context.coordinator
        view.document = document
        control.view = view
        return view
    }

    func updateUIView(_ view: QuietPDFView, context: Context) {
        if view.document !== document { view.document = document }
    }

    static func dismantleUIView(_ view: QuietPDFView, coordinator: LinkStop) {
        // The document's memory goes with its last user.
        view.document = nil
    }
}

/// A link in a PDF opens nothing: no page and no app is told of it.
final class LinkStop: NSObject, PDFViewDelegate {
    func pdfViewWillClick(onLink sender: PDFView, with url: URL) {}
}

/// Apple's viewer with no menu (Copy, Look Up, Translate, Share) and nothing to drag out.
final class QuietPDFView: PDFView {
    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool { false }

    override func layoutSubviews() {
        super.layoutSubviews()
        stopDrags(self)
    }

    private func stopDrags(_ view: UIView) {
        for case let drag as UIDragInteraction in view.interactions { drag.isEnabled = false }
        for child in view.subviews { stopDrags(child) }
    }
}

/// The pages, small, along the bottom: a tap goes there.
private struct PdfThumbs: UIViewRepresentable {
    let control: PdfControl

    func makeUIView(context: Context) -> PDFThumbnailView {
        let strip = PDFThumbnailView()
        strip.layoutMode = .horizontal
        strip.thumbnailSize = CGSize(width: 40, height: 56)
        strip.backgroundColor = .clear
        strip.pdfView = control.view
        return strip
    }

    func updateUIView(_ strip: PDFThumbnailView, context: Context) {
        if strip.pdfView !== control.view { strip.pdfView = control.view }
    }
}
