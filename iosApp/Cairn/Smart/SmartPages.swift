import Shared
import SwiftUI

/*
 * Smart features on iPhone (2026-12-25; spec docs/ios/SMART_SCREENS.md): Vault > Smart Search, its introduction and
 * Read Now, on `IosSmart`. As Android's SMART group page, `SmartIntroPage` and `ReadNowPage`, in the Vault tab's own
 * style: an inset grouped list, a switch saved as it is tapped, one Ember button per page. Every word is in
 * `IphoneSmartWords`. Swift keeps nothing but what it draws: each page opens its own Kotlin model and closes it when it
 * goes, and a lock takes the tab and its pages away under the lock cover.
 */

/// The words of the Smart features pages (shared `IphoneSmartWords`).
nonisolated(unsafe) let S = IphoneSmartWords.shared

/// Opens a page's Kotlin model when the page comes on screen and closes it when it goes (as `StoragePage`).
struct SmartSession<Session: AnyObject, Content: View>: View {
    let open: () -> Session?
    let read: (Session) -> Any?
    let close: (Session) -> Void
    @ViewBuilder let content: (SessionBox<Session>) -> Content
    @State private var box: SessionBox<Session>?

    var body: some View {
        Group {
            if let box { content(box) } else { Color.clear }
        }
        .onAppear {
            guard box == nil, let made = open() else { return }
            box = SessionBox(made, read: { read(made) }, close: { close(made) })
        }
        .onDisappear {
            box?.close()
            box = nil
        }
    }
}

// MARK: - Smart search

/// Under a tab's search field while a feature is on and nothing is typed yet: Vault > Smart Search (Android's shortcut).
struct SmartShortcut: View {
    let gallery: IosGallery
    let typed: String

    var body: some View {
        if typed.isEmpty, gallery.smartShortcut {
            Button { gallery.openSmartFeatures() } label: {
                Label(S.SHORTCUT, systemImage: "sparkles")
            }
        }
    }
}

// MARK: - Vault > Smart Search

struct SmartFeaturesPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>

    var body: some View {
        SmartSession(open: { box.session.openSmart() }, read: { $0.watched() }, close: { $0.close() }) { smart in
            SmartFeaturesList(box: smart, gallery: gallery)
        }
        .modifier(VaultPageBars(title: S.TITLE, gallery: gallery))
    }
}

private struct SmartFeaturesList: View {
    let box: SessionBox<IosSmart>
    let gallery: IosGallery

    private var smart: IosSmart { box.session }

    var body: some View {
        let _ = box.watch.tick
        let features: [IosSmartFeature] = smart.features
        List {
            Section {
                Text(S.HOW).font(.subheadline).foregroundStyle(Palette.muted)
                // Turned on in a backup or by another phone, and not downloaded here yet (Owner 2026-12-25). The button
                // shows the size, so a press is the owner's yes.
                if let notice = smart.neededNotice {
                    VStack(alignment: .leading, spacing: 8) {
                        Label(notice, systemImage: "arrow.down.circle").font(.subheadline)
                        if let button = smart.neededButton {
                            Button(button) { smart.downloadNeeded() }
                                .buttonStyle(.borderless)
                                .frame(minHeight: 44)
                        }
                    }
                    .padding(.vertical, 4)
                }
                if let pause = smart.pauseLine {
                    Label(pause, systemImage: "pause.circle").font(.subheadline.weight(.semibold))
                }
                if smart.readNowOffered {
                    VStack(alignment: .leading, spacing: 10) {
                        Text(S.READ_NOW_HOW).font(.footnote).foregroundStyle(Palette.muted)
                        NavigationLink(value: VaultPage.readNow) {
                            Label(S.READ_NOW, systemImage: "timer").font(.headline)
                        }
                    }
                    .padding(.vertical, 4)
                }
            }
            if smart.stopped {
                Section {
                    Text(S.STOPPED).font(.subheadline)
                    Button(S.TURN_ON_AGAIN) { smart.restart() }.frame(minHeight: 44)
                }
            }
            Section {
                ForEach(features, id: \.key) { feature in
                    FeatureRow(feature: feature, onChange: { on in smart.toggle(key: feature.key, on: on) }, onDownload: { smart.download(key: feature.key) })
                    if feature.key == "photos", smart.categoriesOffered {
                        NavigationLink(value: VaultPage.categories) {
                            SmartLinkRow(title: S.CATEGORIES, line: S.CATEGORIES_HOW, symbol: "photo.stack")
                        }
                    }
                    if feature.key == "faces", smart.peopleOffered {
                        NavigationLink(value: VaultPage.people) {
                            SmartLinkRow(title: S.PEOPLE, line: S.PEOPLE_HOW, symbol: "person.2")
                        }
                    }
                }
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    Text(S.FREE)
                    Text(S.FOOTER)
                }
            }
            MemoriesSwitchSection(gallery: gallery)
            // The pages under it (screen 19, Owner 2026-12-29).
            Section {
                if let line = smart.placesLine {
                    NavigationLink(value: VaultPage.smartPlaces) { SmartLinkRow(title: S.WHERE, line: line, symbol: "eye") }
                }
                NavigationLink(value: VaultPage.smartDownloads) {
                    SmartLinkRow(title: S.DOWNLOADS, line: smart.downloadsLine, symbol: "arrow.down.circle")
                }
                NavigationLink(value: VaultPage.smartFound) {
                    SmartLinkRow(title: S.DELETE_FOUND, line: nil, symbol: "trash")
                }
            }
            if smart.removeOffered {
                Section {
                    Button(role: .destructive) { smart.askRemove() } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(S.REMOVE_MODELS)
                            Text(smart.removeDetail).font(.subheadline).foregroundStyle(Palette.muted)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
        .tint(Palette.switchOn)
        .onAppear { smart.refresh() }
        .alert(smart.problem ?? "", isPresented: Binding(get: { smart.problem != nil }, set: { if !$0 { smart.dismissProblem() } })) {
            Button(W.OK) { smart.dismissProblem() }
        }
        // Before a switch turns on a feature whose model is not here: its size, and that it is one time.
        .modifier(DownloadAsk(smart: smart, watch: box.watch))
        .alert(S.REMOVE_ASK_TITLE, isPresented: Binding(get: { smart.removeAsking }, set: { if !$0 { smart.answerRemove(yes: false) } })) {
            Button(S.REMOVE_YES, role: .destructive) { smart.answerRemove(yes: true) }
            Button(S.REMOVE_CANCEL, role: .cancel) { smart.answerRemove(yes: false) }
        } message: {
            Text(smart.removeAskText)
        }
    }
}

/// "Memories", as Android's row on this page, with the line for a switch that could not be kept.
private struct MemoriesSwitchSection: View {
    let gallery: IosGallery
    @State private var box: SessionBox<IosMemorySwitch>?

    var body: some View {
        Section {
            // Always a row, so that it appears and can ask for the switch.
            VStack(alignment: .leading, spacing: 4) {
                if let box {
                    Watched(box.watch) {
                        let memories: IosMemorySwitch = box.session
                        Toggle(isOn: Binding(get: { memories.on }, set: { memories.setOn(on: $0) })) {
                            TwoLines(title: memories.title, line: memories.detail)
                        }
                        if let problem = memories.problem {
                            Text(problem).font(.footnote).foregroundStyle(Palette.rose)
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .onAppear {
                guard box == nil, let made = gallery.openMemorySwitch() else { return }
                box = SessionBox(made, read: { made.watched() }, close: {})
            }
            .onDisappear {
                box?.close()
                box = nil
            }
        }
    }
}

/// The question before a download (Owner 2026-12-25): "Download Photo Search?", its size, one time. [then] runs after Download.
private struct DownloadAsk: ViewModifier {
    let smart: IosSmart
    /// Read in the body, so the question shows as soon as Kotlin asks it (as `Watched` does).
    let watch: KotlinWatch
    var then: () -> Void = {}

    func body(content: Content) -> some View {
        let _ = watch.tick
        return content.alert(smart.asking?.title ?? "", isPresented: Binding(get: { smart.asking != nil }, set: { if !$0 { smart.dismissAsk() } })) {
            Button(smart.asking?.yesTitle ?? S.ASK_YES) {
                smart.answer(yes: true)
                then()
            }
            Button(smart.asking?.noTitle ?? S.ASK_NO, role: .cancel) { smart.answer(yes: false) }
        } message: {
            Text(smart.asking?.text ?? "")
        }
    }
}

/// A feature's switch: its symbol, its name, its line (how far it is, how it works, its model's size), and a bar while it
/// reads; while its model downloads, what the download is doing, how far (MB done of the total), and Try Again if it failed.
private struct FeatureRow: View {
    let feature: IosSmartFeature
    let onChange: (Bool) -> Void
    let onDownload: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle(isOn: Binding(get: { feature.on }, set: { onChange($0) })) {
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    Image(systemName: feature.symbol).foregroundStyle(Palette.muted).frame(width: 26).accessibilityHidden(true)
                    TwoLines(title: feature.title, line: feature.detail)
                }
            }
            if feature.fraction >= 0 {
                ProgressView(value: Double(feature.fraction))
                    .tint(Palette.ember)
                    .padding(.leading, 38)
                    .accessibilityHidden(true)
            }
            if let line = feature.downloadLine {
                VStack(alignment: .leading, spacing: 6) {
                    Text(line).font(.footnote).foregroundStyle(Palette.muted)
                    if feature.downloadFraction >= 0 {
                        // The line says the same in MB, for VoiceOver.
                        ProgressView(value: Double(feature.downloadFraction))
                            .tint(Palette.ember)
                            .accessibilityHidden(true)
                    }
                    if let button = feature.downloadButton {
                        Button(button, action: onDownload)
                            .buttonStyle(.borderless)
                            .frame(minHeight: 44)
                    }
                }
                .padding(.leading, 38)
            }
        }
        .padding(.vertical, 4)
        .frame(minHeight: 44)
    }
}

/// A row that opens a page under a feature: Categories, People.
private struct SmartLinkRow: View {
    let title: String
    let line: String?
    let symbol: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Image(systemName: symbol).foregroundStyle(Palette.muted).frame(width: 26).accessibilityHidden(true)
            TwoLines(title: title, line: line)
        }
        .frame(minHeight: 44)
    }
}

// MARK: - The introduction

/// Shown when Smart Search opens while every feature is off: what they do, that they stay on the phone, that each is off
/// until turned on here or in Vault > Smart Search and is a one-time download of its size, then "Turn On Smart Search"
/// (every feature this build has, after one question with the total size) or "Choose in Settings". The first-run pages' look.
struct SmartIntroPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    /// Goes on to Smart Search in place of this page.
    let onDone: () -> Void

    var body: some View {
        SmartSession(open: { box.session.openSmart() }, read: { $0.watched() }, close: { $0.close() }) { smart in
            SmartIntro(box: smart, onDone: onDone)
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) } }
    }
}

private struct SmartIntro: View {
    let box: SessionBox<IosSmart>
    let onDone: () -> Void

    var body: some View {
        let _ = box.watch.tick
        ScrollPage {
            Image(systemName: "sparkles")
                .font(.system(size: 30, weight: .semibold))
                .foregroundStyle(Palette.ember)
                .frame(width: 64, height: 64)
                .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 20))
                .padding(.top, 8)
                .accessibilityHidden(true)
            PageTitle(text: S.INTRO_TITLE)
            PageBody(text: S.INTRO_BODY)
            VStack(alignment: .leading, spacing: 16) {
                ForEach(Array(box.session.introPoints.enumerated()), id: \.offset) { _, point in
                    PointRow(point: point)
                }
            }
            .padding(.top, 8)
            Text(S.FREE).font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center).padding(.top, 8)
        } buttons: {
            MainButton(title: S.TURN_ON_ALL) {
                // Nothing to download: on at once. Otherwise the question first, and Download goes on.
                if box.session.turnOnAllOrAsk() { onDone() }
            }
            Button(S.CHOOSE, action: onDone).frame(minHeight: 44)
        }
        .background(Palette.page)
        .modifier(DownloadAsk(smart: box.session, watch: box.watch, then: onDone))
    }
}

// MARK: - Read Now

/// Read Now: each feature's progress, why it waits if it does, and Done. Black, which costs least on an OLED screen. While
/// it is on screen and there is reading to do, the screen stays on and auto-lock waits (`IosSmart.setReadNowShown`); both go
/// back to normal once everything is read or reading pauses, and when the page goes.
struct ReadNowPage: View {
    let box: SessionBox<IosVaultTab>
    let onDone: () -> Void

    var body: some View {
        SmartSession(open: { box.session.openSmart() }, read: { $0.watched() }, close: { $0.close() }) { smart in
            ReadNowBody(box: smart, onDone: onDone)
        }
        .background(Color.black.ignoresSafeArea())
        .environment(\.colorScheme, .dark)
        .toolbar(.hidden, for: .navigationBar)
        .toolbar(.hidden, for: .tabBar)
        .navigationBarBackButtonHidden(true)
    }
}

private struct ReadNowBody: View {
    let box: SessionBox<IosSmart>
    let onDone: () -> Void

    private var smart: IosSmart { box.session }
    private let cream = Color(Palette.rgb(0xF3EDE4))
    private let dim = Color(Palette.rgb(0xB9B1A6))

    var body: some View {
        let _ = box.watch.tick
        let lines: [IosReadNowLine] = smart.readNowLines
        ScrollPage {
            Text(S.READ_TITLE)
                .font(.title2.bold())
                .foregroundStyle(cream)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.top, 24)
                .accessibilityAddTraits(.isHeader)
            Text(S.READ_BODY).font(.body).foregroundStyle(dim).frame(maxWidth: .infinity, alignment: .leading)
            VStack(alignment: .leading, spacing: 18) {
                ForEach(lines, id: \.key) { line in
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(alignment: .firstTextBaseline) {
                            Text(line.title).font(.headline).foregroundStyle(cream)
                            Spacer(minLength: 8)
                            Text(line.value).font(.subheadline).monospacedDigit().foregroundStyle(dim)
                        }
                        if line.fraction >= 0 {
                            ProgressView(value: Double(line.fraction))
                                .tint(Color(Palette.rgb(0xFF8A5B)))
                                .background(Color(Palette.rgb(0x2A2622)), in: .capsule)
                        }
                        // Its model would not load in this unlock (approved text, 2026-12-25).
                        if let note = line.note {
                            Text(note).font(.footnote).foregroundStyle(dim).frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .padding(.top, 12)
            if let said = smart.readNowLine {
                Text(said).font(.body.weight(.semibold)).foregroundStyle(cream).frame(maxWidth: .infinity, alignment: .leading).padding(.top, 12)
            }
        } buttons: {
            MainButton(title: S.DONE, action: onDone)
        }
        .onAppear { smart.setReadNowShown(on: true) }
        .onDisappear { smart.setReadNowShown(on: false) }
        .onChange(of: smart.readNowLine) { _, said in
            if let said { AccessibilityNotification.Announcement(said).post() }
        }
    }
}
