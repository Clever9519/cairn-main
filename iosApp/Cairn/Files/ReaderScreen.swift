import Combine
import PDFKit
import Shared
import SwiftUI
import UIKit

/*
 * P33.12: the readers. A PDF is shown by Apple's own viewer from memory, with its pages along the bottom and a search;
 * a text file as plain text. Nothing here is a decrypted file. Links in a PDF do nothing (the app opens no web page), and
 * its text cannot be copied or dragged out of Apple's viewer. Show Text (2026-12-25, Smart features) shows the words
 * instead, and copies a line or all of them only through Kotlin (`ShownTextScreen`), as Android's Show text does.
 * Beside the Files list (iPhone Duo open, Owner's screen 7) it stands in the right half; a button takes it full screen.
 */
struct ReaderScreen: View {
    let gallery: IosGallery
    let tab: IosFilesTab
    let watch: KotlinWatch
    /// It stands beside the list: no Close and no Lock of its own, and the tab asks its questions.
    var beside = false
    /// Its place, kept by the tab while it moves between the column and full screen; nil for the reader that doesn't move.
    var kept: ReaderState? = nil
    /// The tab's own questions, so one that waits is still asked when the reader moves.
    var lent: ReaderQuestions? = nil
    /// To full screen, or back beside the list; nil where there is no room beside.
    var onSize: (() -> Void)? = nil
    /// Show Text (2026-12-25): the PDF's words to read and copy, while its sheet is up.
    @State private var shownText: SessionBox<IosShownText>?
    @State private var own = ReaderState()
    @State private var ownShare: [String]?
    @State private var ownDelete: [String]?
    @State private var ownPickDate: String?
    @State private var ownDetails: KeyTarget?
    @State private var ownPrompt: NamePrompt?

    private var state: ReaderState { kept ?? own }
    private var control: PdfControl { state.control }
    private var share: Binding<[String]?> { lent?.share ?? $ownShare }
    private var delete: Binding<[String]?> { lent?.delete ?? $ownDelete }
    private var pickDate: Binding<String?> { lent?.pickDate ?? $ownPickDate }
    private var details: Binding<KeyTarget?> { lent?.details ?? $ownDetails }
    private var prompt: Binding<NamePrompt?> { lent?.prompt ?? $ownPrompt }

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
                if !beside {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(T.CLOSE, systemImage: "chevron.backward") { tab.closeReader() }
                    }
                }
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if pdf != nil {
                        Button(T.FIND, systemImage: "magnifyingglass") { state.finding.toggle() }
                        Button(S.SHOW_TEXT, systemImage: "text.alignleft") { showText() }
                    }
                    // Beside the list, the list may stand in another folder than the open file's.
                    if let key = tab.readerKey, let row = tab.rows.first(where: { $0.key == key }) ?? (kept == nil ? nil : tab.readerRow) {
                        Menu {
                            FileMenu(tab: tab, row: row, share: share, delete: delete, pickDate: pickDate, details: details, prompt: prompt, inReader: true)
                        } label: {
                            Label(W.MORE, systemImage: "ellipsis")
                        }
                    }
                    if let onSize {
                        Button(
                            beside ? "Full Screen" : "Exit Full Screen",
                            systemImage: beside ? "arrow.up.left.and.arrow.down.right" : "arrow.down.right.and.arrow.up.left",
                            action: onSize
                        )
                    }
                }
                if !beside { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
            }
            .safeAreaInset(edge: .top) { if state.finding { findBar(pdf) } }
        }
        .modifier(ItemFlows(
            actions: tab.actions, watch: watch, active: !beside, share: share, delete: delete, pickDate: pickDate,
            onDeleted: { tab.closeReader() }
        ))
        .modifier(NamePromptAlert(prompt: beside ? .constant(nil) : prompt))
        .modifier(ElsewhereFlow(tab: tab, watch: watch, active: !beside))
        .sheet(item: beside ? Binding<KeyTarget?>.constant(nil) : details) { FileDetails(tab: tab, key: $0.key, typed: $0.typed) }
        .sheet(item: $shownText) { ShownTextScreen(box: $0) }
        .onReceive(NotificationCenter.default.publisher(for: .PDFDocumentDidFindMatch).receive(on: DispatchQueue.main)) { note in control.took(note, from: pdf) }
        .onReceive(NotificationCenter.default.publisher(for: .PDFDocumentDidEndFind).receive(on: DispatchQueue.main)) { note in control.ended(note, from: pdf) }
        .onReceive(NotificationCenter.default.publisher(for: .PDFViewPageChanged).receive(on: DispatchQueue.main)) { _ in control.readPage() }
        // A reader that only moved goes on with its search.
        .onDisappear { if kept == nil { control.stop() } }
    }

    private func showText() {
        guard shownText == nil, let made = tab.openPdfText() else { return }
        shownText = SessionBox(made, read: { made.watched() }, close: { made.close() })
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
            .scrollTargetLayout()
            .padding(20)
        }
        .scrollPosition(id: Binding(get: { state.textAt }, set: { state.textAt = $0 }), anchor: .top)
        .privacySensitive()
    }

    private func pageBar(_ pdf: PDFDocument) -> some View {
        VStack(spacing: 8) {
            if state.showPages {
                PdfThumbs(control: control).frame(height: 64)
            }
            Button {
                withAnimation(.snappy) { state.showPages.toggle() }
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
            TextField(T.FIND, text: Binding(get: { state.query }, set: { state.query = $0 }))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .writingToolsBehavior(.disabled)
                .submitLabel(.search)
                .onSubmit { if let pdf { control.find(state.query, in: pdf) } }
            if let said = control.found {
                Text(said).font(.footnote).foregroundStyle(Palette.muted).monospacedDigit()
            }
            Button("Previous Match", systemImage: "chevron.up") { control.step(-1) }.disabled(control.matches.isEmpty)
            Button("Next Match", systemImage: "chevron.down") { control.step(1) }.disabled(control.matches.isEmpty)
            Button(W.DONE) {
                control.stop()
                state.query = ""
                state.finding = false
            }
        }
        .labelStyle(.iconOnly)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
    }
}

/// Where someone is in the open file: kept by the Files tab while the reader moves (a fold, full screen).
@MainActor
@Observable
final class ReaderState {
    let control = PdfControl()
    var finding = false
    var showPages = false
    var query = ""
    /// The part of a text file at the top.
    var textAt: Int?
}

/// The questions about a file, lent by the Files tab to its reader.
struct ReaderQuestions {
    let share: Binding<[String]?>
    let delete: Binding<[String]?>
    let pickDate: Binding<String?>
    let details: Binding<KeyTarget?>
    let prompt: Binding<NamePrompt?>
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

    /// In a viewer made anew: the page, with the match on it that was marked.
    func showAgain(page index: Int) {
        guard let view, let page = view.document?.page(at: index) else { return }
        view.go(to: page)
        guard matches.indices.contains(at) else { return }
        view.setCurrentSelection(matches[at], animate: false)
        if matches[at].pages.contains(page) { view.go(to: matches[at]) }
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
        let at = control.page
        view.document = document
        control.view = view
        // A viewer made anew (the reader moved) opens where it was: now, and again once it has its size.
        if at > 0 || !control.matches.isEmpty {
            control.showAgain(page: at)
            view.sized = { control.showAgain(page: at) }
        }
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
    /// Once, when the viewer first has a size.
    var sized: (@MainActor () -> Void)?

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool { false }

    override func layoutSubviews() {
        super.layoutSubviews()
        stopDrags(self)
        guard !bounds.isEmpty, let sized else { return }
        self.sized = nil
        // After this layout, not inside it.
        Task { @MainActor in sized() }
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
