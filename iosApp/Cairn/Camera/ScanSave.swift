import Shared
import SwiftUI
import UIKit

// MARK: - Save

/// Steps 4 to 6 in one page (P33.24): the form; then the stack of pages moves to the middle while it is sealed, and gets
/// its tick only when the shared model says it is saved.
struct SavePage: View {
    let box: CameraBox
    @State private var name = ""
    @State private var words = ""
    @State private var naming = false
    @State private var folderName = ""
    @State private var folderProblem: String?
    @State private var filled = false
    /// Follows the shared format inside an animation, so the rows fold.
    @State private var photos = false
    /// Where the stack of pages stands in the form, and where it lands in the middle (both on the screen).
    @State private var fanAt = CGRect.zero
    @State private var target = CGRect.zero
    /// The moving copy of the stack is up, and it is in the middle.
    @State private var covering = false
    @State private var lifted = false
    /// The box being typed in: the file's name or the watermark's words.
    @FocusState private var typing: SaveField?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let step: Int = Int(scan.step)
        let sealing: Bool = step >= 5
        ZStack {
            // The form stays under, so a save that fails finds its place and its words as they were.
            form(scan)
                .opacity(sealing ? 0 : 1)
                .allowsHitTesting(!sealing)
                .accessibilityHidden(sealing)
                .animation(.easeOut(duration: 0.25), value: sealing)
            if covering {
                SealedCover(box: box, from: fanAt, target: target, lifted: lifted || reduceMotion) { place in
                    target = place
                    if !lifted && box.camera.scan.step >= 5 {
                        Task { withAnimation(.spring(duration: 0.35)) { lifted = true } }
                    }
                }
                .transition(.opacity)
            }
        }
        .navigationBarBackButtonHidden(sealing)
        .navigationTitle(sealing ? "" : iphoneCase(scan.saveTitle))
        .onChange(of: sealing, initial: true) { _, now in cover(now) }
        .onChange(of: step) { _, now in announce(scan, now) }
        .onChange(of: scan.asPhotos) { _, now in withAnimation(reduceMotion ? nil : .snappy) { photos = now } }
        .onAppear {
            name = scan.name
            words = scan.watermark ?? ""
            filled = true
            photos = scan.asPhotos
            scan.requestCovers()
        }
        .alert("New Folder", isPresented: $naming) {
            TextField("Folder Name", text: $folderName).autocorrectionDisabled().writingToolsBehavior(.disabled)
            Button(W.CREATE) {
                if let problem = scan.addFolder(name: folderName) {
                    folderProblem = problem
                    // Shown again with the rule, after this alert has gone.
                    Task { naming = true }
                }
            }
            Button(W.CANCEL, role: .cancel) {}
        } message: {
            if let folderProblem { Text(folderProblem) }
        }
    }

    /// Up as sealing starts; after a failure the stack goes back to its place first.
    private func cover(_ sealing: Bool) {
        if sealing {
            typing = nil
            covering = true
        } else if covering {
            if reduceMotion {
                covering = false
                lifted = false
            } else {
                withAnimation(.spring(duration: 0.35), completionCriteria: .logicallyComplete) {
                    lifted = false
                } completion: {
                    if box.camera.scan.step < 5 { covering = false }
                }
            }
        }
    }

    private func announce(_ scan: IosScan, _ step: Int) {
        if step == 5 {
            AccessibilityNotification.Announcement(iphoneCase(scan.sealingTitle) + ". " + scan.sealingText).post()
        } else if step == 6 {
            AccessibilityNotification.Announcement("Saved").post()
        }
    }

    private func form(_ scan: IosScan) -> some View {
        Form {
            Section {
                SavedStack(pages: scan.pages)
                    .onGeometryChange(for: CGRect.self) { proxy in proxy.frame(in: .global) } action: { fanAt = $0 }
                    // The copy that moves takes its place.
                    .opacity(covering && (reduceMotion || target != .zero) ? 0 : 1)
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                if let partial = scan.partialText { Text(partial).font(.footnote).foregroundStyle(Palette.amberText) }
            } footer: {
                Text(scan.saveLine)
            }
            if !scan.forNote {
                Section("Save As") {
                    WideChoice(options: ["PDF", "Photos"], chosen: scan.asPhotos ? 1 : 0) { scan.chooseFormat(photos: $0 == 1) }
                }
            }
            if !photos && !scan.forNote {
                // Build 20 (Owner: the name did not look editable): a "Name" heading, and a pencil that opens the box.
                Section {
                    HStack(spacing: 8) {
                        TextField("Name", text: $name)
                            .autocorrectionDisabled().writingToolsBehavior(.disabled).submitLabel(.done)
                            .focused($typing, equals: .name)
                            .onChange(of: name) { _, now in if filled { scan.rename(text: now) } }
                        if typing != .name {
                            Button { typing = .name } label: {
                                Label("Edit Name", systemImage: "pencil").labelStyle(.iconOnly)
                                    .font(.body.weight(.medium)).foregroundStyle(Palette.ember)
                                    .frame(minWidth: 44, minHeight: 44)
                                    .contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    Picker("Save To", selection: Binding(get: { scan.folderKey }, set: { scan.chooseFolder(key: $0) })) {
                        ForEach(scan.folders, id: \.key) { Text($0.name).tag($0.key) }
                    }
                    Button("New Folder…", systemImage: "folder.badge.plus") {
                        folderName = ""
                        folderProblem = nil
                        naming = true
                    }
                } header: {
                    Text("Name")
                } footer: {
                    if scan.folderFailed { Text("The folder couldn't be made. Try again.").foregroundStyle(Palette.rose) }
                }
            }
            Section {
                WideChoice(options: scan.qualityNames, chosen: Int(scan.qualityIndex)) { scan.chooseQuality(index: Int32($0)) }
            } header: {
                Text("Quality")
            } footer: {
                Text(scan.qualityLine)
            }
            if !photos {
                Section {
                    Toggle(iphoneCase(scan.watermarkTitle), isOn: Binding(get: { scan.watermark != nil }, set: { on in
                        if on, words.isEmpty { words = scan.watermarkDefault }
                        scan.chooseWatermark(words: on ? words : nil)
                    }))
                    .tint(Palette.switchOn)
                    if scan.watermark != nil {
                        TextField("Words", text: $words)
                            .autocorrectionDisabled().writingToolsBehavior(.disabled).submitLabel(.done)
                            .focused($typing, equals: .words)
                            .onChange(of: words) { _, now in
                                let most = Int(scan.watermarkMost)
                                if now.count > most { words = String(now.prefix(most)) }
                                // Blank words turn the watermark off in the shared code; the field stays until it is left.
                                if !words.trimmingCharacters(in: .whitespaces).isEmpty { scan.chooseWatermark(words: words) }
                            }
                    }
                } footer: {
                    Text(scan.watermark != nil ? scan.watermarkSavedLine : scan.watermarkDetail)
                }
            }
        }
        .scrollDismissesKeyboard(.interactively)
        // Build 20 (Owner saved by mistake: the button rose with the keyboard over the name): while typing there is
        // no Save button; Done on the keyboard closes it and the button comes back at the bottom.
        .safeAreaInset(edge: .bottom) {
            if typing == nil {
                MainButton(title: "Save to Vault") { scan.save() }.padding(.horizontal, 16).padding(.vertical, 8)
            }
        }
    }
}

/// The save page's two boxes.
private enum SaveField: Hashable {
    case name, words
}

/// Apple's segmented switch, larger (Owner, build 19: "too small"): the full width of the section, 52 points high, in the
/// text size of the rows around it. Its own row, with no space round it.
private struct WideChoice: View {
    let options: [String]
    let chosen: Int
    let choose: (Int) -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var space

    var body: some View {
        HStack(spacing: 4) {
            ForEach(Array(options.enumerated()), id: \.offset) { i, words in
                Button { choose(i) } label: { segment(words, i == chosen) }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(i == chosen ? .isSelected : [])
            }
        }
        .padding(4)
        .background(Capsule().fill(Color(.tertiarySystemFill)))
        // The white part slides to the chosen one.
        .animation(reduceMotion ? nil : .snappy, value: chosen)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .sensoryFeedback(.selection, trigger: chosen)
        .listRowInsets(EdgeInsets())
        .listRowBackground(Color.clear)
    }

    private func segment(_ words: String, _ on: Bool) -> some View {
        let raised: Color = scheme == .dark ? Color(.systemGray2) : .white
        return Text(words)
            .font(.body.weight(on ? .semibold : .regular))
            .foregroundStyle(Color.primary)
            .lineLimit(1).minimumScaleFactor(0.7)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background {
                if on {
                    Capsule().fill(raised).shadow(color: .black.opacity(0.12), radius: 3, y: 1)
                        .matchedGeometryEffect(id: "white", in: space)
                }
            }
            .contentShape(.capsule)
    }
}

/// The first pages, fanned. Once they are sealed their pictures are wiped, and the sheets are blank.
private struct SavedStack: View {
    let pages: [IosScanPage]

    var body: some View {
        let first: [IosScanPage] = Array(pages.prefix(3))
        ZStack {
            if first.isEmpty { paper(nil, turns: 0) }
            ForEach(Array(first.enumerated().reversed()), id: \.element.id) { i, page in
                paper(page.picture, turns: Int(page.pictureTurns))
                    .rotationEffect(.degrees(Double(i) * 7), anchor: .bottomLeading)
            }
        }
        .frame(width: 84, height: 136)
        .privacySensitive()
        .accessibilityHidden(true)
    }

    private func paper(_ picture: UIImage?, turns: Int) -> some View {
        Color.white
            .overlay {
                if let picture {
                    TurnedPicture(picture: picture, turns: turns, fill: true)
                } else {
                    Image(systemName: "doc.text").font(.largeTitle).foregroundStyle(Color.gray)
                }
            }
            .frame(width: 84, height: 112).clipShape(.rect(cornerRadius: 8)).shadow(radius: 3)
    }
}

/// Sealing, then saved: one stack that moves, with the words under it.
private struct SealedCover: View {
    let box: CameraBox
    let from: CGRect
    let target: CGRect
    let lifted: Bool
    let measured: (CGRect) -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = box.scanWatch.tick
        let scan = box.camera.scan
        let step: Int = Int(scan.step)
        ScrollView {
            VStack(spacing: 18) {
                stack(scan, step)
                ZStack {
                    if step == 6 {
                        saved(scan).transition(.opacity)
                    } else if step == 5 {
                        sealing(scan).transition(.opacity)
                    }
                }
            }
            .multilineTextAlignment(.center)
            .padding(.horizontal, 32)
            .frame(maxWidth: .infinity)
        }
        .scrollClipDisabled()
        .scrollBounceBehavior(.basedOnSize)
        .defaultScrollAnchor(.center)
        .safeAreaInset(edge: .bottom) {
            if step == 6 { buttons(scan).transition(.opacity) }
        }
        .animation(reduceMotion ? .easeInOut(duration: 0.2) : .spring(duration: 0.35), value: step)
    }

    private func stack(_ scan: IosScan, _ step: Int) -> some View {
        let apart: Bool = !lifted && from != .zero
        let across: CGFloat = apart ? from.midX - target.midX : 0
        let down: CGFloat = apart ? from.midY - target.midY : 0
        return Color.clear
            .frame(width: 84, height: 220)
            .onGeometryChange(for: CGRect.self) { proxy in proxy.frame(in: .global) } action: { measured($0) }
            .overlay {
                SavedStack(pages: scan.pages)
                    .overlay(alignment: .bottomTrailing) {
                        if step == 6 { tick.transition(reduceMotion ? AnyTransition.opacity : AnyTransition.scale.combined(with: .opacity)) }
                    }
                    .scaleEffect(lifted ? 1.5 : 1)
                    .offset(x: across, y: down)
                    .opacity(target == .zero && !reduceMotion ? 0 : 1)
            }
    }

    private var tick: some View {
        Image(systemName: "checkmark.circle.fill").font(.system(size: 30))
            .symbolRenderingMode(.palette).foregroundStyle(Color.white, Palette.green)
            .offset(x: 14, y: -6)
            .accessibilityHidden(true)
    }

    private func sealing(_ scan: IosScan) -> some View {
        VStack(spacing: 14) {
            Text(iphoneCase(scan.sealingTitle)).font(.title2.weight(.semibold))
            Text(scan.sealingText).font(.body).foregroundStyle(Palette.muted)
            BusyBar()
        }
        .accessibilityElement(children: .combine)
    }

    private func saved(_ scan: IosScan) -> some View {
        VStack(spacing: 8) {
            Text("Saved").font(.largeTitle.weight(.bold)).accessibilityAddTraits(.isHeader)
            Text(scan.savedPlace).foregroundStyle(Palette.muted)
            VStack(spacing: 4) {
                Text(scan.savedName).font(.headline).lineLimit(2)
                Text(scan.savedMeta).font(.subheadline).foregroundStyle(Palette.muted)
            }
            .privacySensitive()
        }
    }

    private func buttons(_ scan: IosScan) -> some View {
        VStack(spacing: 10) {
            if scan.forNote {
                MainButton(title: "Back to the Note") { scan.doneSaved() }
            } else {
                MainButton(title: scan.savedPhotos ? "View in Photos" : "Open") { scan.openSaved() }
                SecondButton(title: "Scan Another") { scan.scanAnother() }
                if !scan.savedPhotos { Button("Back to Files") { scan.doneSaved() }.frame(minHeight: 44) }
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
    }
}

/// Work goes on; it does not count. With Reduce Motion it stands still.
private struct BusyBar: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var far = false

    var body: some View {
        Capsule().fill(Color(.systemFill))
            .frame(width: 220, height: 6)
            .overlay(alignment: reduceMotion ? .center : .leading) {
                Capsule().fill(Palette.emberFill)
                    .frame(width: 110, height: 6)
                    .offset(x: far ? 110 : 0)
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.9).repeatForever(autoreverses: true), value: far)
            }
            .onAppear { if !reduceMotion { far = true } }
            .accessibilityHidden(true)
    }
}
