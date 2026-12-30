import Shared
import SwiftUI

/*
 * P33.9: first-run setup on iPhone, on the shared `SetupFlow` (through `SetupSession`): five onboarding pages, the
 * passcode check, the new PIN or pattern, the 12 recovery words, then creating the vault. Android's order and words
 * (`ui/SetupScreens.kt`), Apple's look. The session is opened when the screen appears and closed when it goes, which
 * wipes anything entered; leaving the app before the vault is made starts setup again (SetupFlow.onBackground).
 */
@MainActor
@Observable
final class SetupScreenModel {
    let session: SetupSession
    let watch: KotlinWatch

    init(_ sessions: FirstRunSessions) {
        let s = sessions.openSetup()
        session = s
        watch = KotlinWatch { s.watched() }
    }

    func close() {
        watch.close()
        session.close()
    }

    // Bindings for SwiftUI, through this main-actor model rather than closures over Kotlin objects (Swift 6).

    /** The welcome page on screen; a swipe moves the flow to it. */
    var welcomePage: Int {
        get {
            _ = watch.tick
            return Int(session.flow.welcomePage)
        }
        set { session.flow.showWelcomePage(page: Int32(newValue)) }
    }

    /** "Keep a copy in the app?" is up; swiping it away goes back to the words. */
    var keepAskShown: Bool {
        get {
            _ = watch.tick
            return session.flow.keepAsk != nil
        }
        set { if !newValue && session.flow.keepAsk != nil { session.flow.dismissKeepAsk() } }
    }

    /** "Save the words as a file?" is up (build 15). */
    var askFile = false

    /** "Skip saving your recovery words?" is up; its two buttons answer it. */
    var skipAskShown: Bool {
        get {
            _ = watch.tick
            return session.flow.step == SetupStep.confirmSkip
        }
        set {}
    }
}

struct SetupView: View {
    let firstRun: IosFirstRun
    @State private var model: SetupScreenModel?

    var body: some View {
        Group {
            if let model {
                SetupSteps(model: model, firstRun: firstRun)
            } else {
                Color.clear
            }
        }
        .onAppear { if model == nil { model = SetupScreenModel(firstRun.sessions) } }
        .onDisappear {
            model?.close()
            model = nil
        }
    }
}

private struct SetupSteps: View {
    let model: SetupScreenModel
    let firstRun: IosFirstRun

    var body: some View {
        let _ = model.watch.tick
        let flow = model.session.flow
        let step = flow.step
        Group {
            if step == SetupStep.welcome {
                WelcomeView(model: model, firstRun: firstRun)
            } else if step == SetupStep.needsScreenLock {
                MessagePage(
                    symbol: "lock", title: IphoneFirstRunWords.shared.NO_PASSCODE_TITLE, text: IphoneFirstRunWords.shared.NO_PASSCODE_BODY,
                    main: (IphoneFirstRunWords.shared.CHECK_AGAIN, { flow.recheckScreenLock() }),
                    top: TopBar(back: "Back", onBack: { flow.back() })
                )
            } else if step == SetupStep.enter || step == SetupStep.warnings || step == SetupStep.confirm {
                NewSecretPage(model: model.session.secret, watch: model.watch, showCat: true, onBack: { flow.back() })
            } else if step == SetupStep.showPhrase || step == SetupStep.savingFile || step == SetupStep.confirmSkip {
                WordsPage(model: model)
            } else if step == SetupStep.failed {
                MessagePage(
                    symbol: "exclamationmark.octagon", alarm: true,
                    title: iphoneCase(FirstRunWordsKt.SETUP_FAILED_TITLE), text: FirstRunWordsKt.setupFailedText(error: flow.error),
                    main: (V.TRY_AGAIN, { model.session.retry() }),
                    top: TopBar(back: "Back", onBack: { flow.back() })
                )
            } else {
                CreatingPage()
            }
        }
    }
}

/// "Creating your vault": the sleeping cat and three lines ticked off, about 0.7 s apart.
private struct CreatingPage: View {
    @State private var ticked = 0

    var body: some View {
        let tasks = IphoneFirstRunWords.shared.CREATING_TASKS
        VStack(spacing: 18) {
            Spacer()
            MoodCat(mood: CatMood.asleep).frame(width: 120, height: 120)
            PageTitle(text: iphoneCase(FirstRunWordsKt.CREATING_TITLE))
            VStack(alignment: .leading, spacing: 10) {
                ForEach(Array(tasks.enumerated()), id: \.offset) { i, task in
                    Label {
                        Text(task)
                    } icon: {
                        Image(systemName: i < ticked ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(i < ticked ? Palette.green : Palette.muted)
                    }
                }
            }
            ProgressView().padding(.top, 6)
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task {
            // The last line is ticked by the vault itself: the page goes when it exists (Android ticks it then too).
            for i in 1...2 {
                try? await Task.sleep(for: .milliseconds(700))
                ticked = i
            }
        }
    }
}

/// Onboarding's six pages (P33.22; Smart Search since 2026-12-29): swipe or Continue, with Skip on all but the last going
/// straight to the PIN. "I Already
/// Have a Backup" is on the first page only. The main button stays where it is on every page. The words are
/// `IphoneFirstRunWords`'.
private struct WelcomeView: View {
    @Bindable var model: SetupScreenModel
    let firstRun: IosFirstRun
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var textSize
    /// A phone under 700 pt high: smaller art.
    @State private var short = false
    @State private var howShown = false

    var body: some View {
        let _ = model.watch.tick
        let flow = model.session.flow
        let page = model.welcomePage
        let words = IphoneFirstRunWords.shared
        let last = words.ONBOARDING.count - 1
        VStack(spacing: 0) {
            HStack {
                Spacer()
                Button(words.SKIP) { flow.continueFromWelcome() }
                    .frame(minWidth: 44, minHeight: 44)
                    .opacity(page < last ? 1 : 0)
                    .disabled(page >= last)
                    .accessibilityHidden(page >= last)
            }
            .padding(.horizontal, 20)
            TabView(selection: $model.welcomePage) {
                pageView(0, shown: page).tag(0)
                pageView(1, shown: page).tag(1)
                pageView(2, shown: page).tag(2)
                pageView(3, shown: page).tag(3)
                pageView(4, shown: page).tag(4)
                pageView(5, shown: page).tag(5)
            }
            .tabViewStyle(.page(indexDisplayMode: .always))
            .indexViewStyle(.page(backgroundDisplayMode: .always))
            VStack(spacing: 4) {
                MainButton(title: page >= last ? words.CREATE : words.CONTINUE) {
                    if page >= last {
                        flow.continueFromWelcome()
                    } else {
                        withAnimation(reduceMotion ? nil : .default) { model.welcomePage = page + 1 }
                    }
                }
                secondRow(page)
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 12)
            .frame(maxWidth: 560)
        }
        .onGeometryChange(for: Bool.self) { $0.size.height < 700 } action: { short = $0 }
        .sheet(isPresented: $howShown) { HowSheet() }
    }

    /// Both buttons are always laid out, one over the other, so the row is as high on every page and the main button
    /// never moves.
    private func secondRow(_ page: Int) -> some View {
        let restore = page == 0 && firstRun.sessions.canRestore
        let how = page == 1
        return ZStack {
            Button(IphoneFirstRunWords.shared.RESTORE) { firstRun.nav.startRestore() }
                .frame(minHeight: 44)
                .opacity(restore ? 1 : 0)
                .disabled(!restore)
                .accessibilityHidden(!restore)
            Button(IphoneFirstRunWords.shared.HOW) { howShown = true }
                .frame(minHeight: 44)
                .opacity(how ? 1 : 0)
                .disabled(!how)
                .accessibilityHidden(!how)
        }
    }

    /// Plain values only, so a page is drawn again when one of them changes.
    private func pageView(_ index: Int, shown: Int) -> OnboardingPageView {
        let artHeight: CGFloat? = textSize.isAccessibilitySize ? nil : (short ? 140 : 204)
        let first = index == 0
        return OnboardingPageView(
            index: index,
            shown: index == shown,
            artHeight: artHeight,
            appName: first ? firstRun.appName : nil,
            notice: first ? firstRun.nav.setupNotice : nil,
            discarded: first && model.session.flow.phraseDiscarded
        )
    }
}

/// One page: its picture, its title, its words. It scrolls when they do not fit.
private struct OnboardingPageView: View {
    let index: Int
    let shown: Bool
    /// Nil at accessibility text sizes: no picture.
    let artHeight: CGFloat?
    /// The first page says whose app this is, as on Android (Owner, build 19); nil on the others.
    let appName: String?
    let notice: String?
    let discarded: Bool

    var body: some View {
        let page = IphoneFirstRunWords.shared.ONBOARDING[index]
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let notice { NoticeLine(text: notice) }
                if discarded { NoticeLine(text: FirstRunWordsKt.PHRASE_DISCARDED) }
                if let appName { BrandRow(name: appName) }
                if let artHeight {
                    OnboardingArt(index: index, height: artHeight, shown: shown)
                        .frame(height: artHeight)
                        .dynamicTypeSize(.large)
                        .accessibilityHidden(true)
                }
                Text(page.title).font(.title.bold()).padding(.top, 8).accessibilityAddTraits(.isHeader)
                if let text = page.body {
                    Text(text).font(.body).foregroundStyle(Palette.muted)
                }
                ForEach(Array(page.rows.enumerated()), id: \.offset) { _, row in
                    OnboardingRowView(row: IphoneDriveTexts.shared.welcomeRow(row: row))
                }
                if index == Int(IphoneFirstRunWords.shared.SMART_PAGE) {
                    Text(IphoneFirstRunWords.shared.SMART_CHOICE).font(.subheadline.weight(.medium))
                }
                if index == Int(IphoneFirstRunWords.shared.BACKUP_PAGE) {
                    Text(IphoneFirstRunWords.shared.LOSE_BOTH)
                        .font(.subheadline.weight(.medium))
                        .padding(14)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 14))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 24)
            .padding(.top, 8)
            .padding(.bottom, 44)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
    }
}

/// The app's cat and its name, over the first page's picture.
private struct BrandRow: View {
    let name: String

    var body: some View {
        HStack(spacing: 10) {
            Cat(pose: .face(covering: false)).frame(width: 36, height: 36)
            Text(name).font(.title3.bold())
        }
        .accessibilityElement(children: .combine)
    }
}

/// A symbol, what it is, and why it matters; one element for VoiceOver.
private struct OnboardingRowView: View {
    let row: IphoneOnboardingRow

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: row.symbol).font(.title3).foregroundStyle(Palette.ember).frame(width: 28)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).font(.body.weight(.semibold))
                Text(row.line).font(.subheadline).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }
}

/// "How It Works in Detail".
private struct HowSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    ForEach(Array(IphoneFirstRunWords.shared.HOW_ROWS.enumerated()), id: \.offset) { _, row in
                        OnboardingRowView(row: row)
                    }
                }
                .padding(24)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .navigationTitle(IphoneFirstRunWords.shared.HOW)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(IphoneFirstRunWords.shared.HOW_CLOSE) { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// A photo from Assets filling its place, whatever its shape.
private struct OnboardingPhoto: View {
    let name: String

    var body: some View {
        Color.clear
            .overlay { Image(name).resizable().scaledToFill() }
            .clipped()
    }
}

/// A page's picture. Decoration: the page hides it from VoiceOver, and its words say all of it.
private struct OnboardingArt: View {
    let index: Int
    let height: CGFloat
    /// Whether its page is the one on screen: the cat moves only then.
    let shown: Bool

    private var night: Color { Palette.fur }
    private var cream: Color { Color(Palette.rgb(0xFBF5F0)) }
    private var glow: Color { Color(Palette.rgb(0xFFA53A)) }
    private var ember: LinearGradient {
        LinearGradient(gradient: Palette.gradient, startPoint: .topLeading, endPoint: .bottomTrailing)
    }

    var body: some View {
        if index == 0 {
            kinds
        } else if index == 1 {
            seenAndStored
        } else if index == 2 {
            MoodCat(mood: CatMood.notLooking, active: shown)
                .frame(width: min(176, height), height: min(176, height))
                .frame(maxWidth: .infinity)
        } else if index == 3 {
            HStack(spacing: 12) {
                vault(IphoneFirstRunWords.shared.YOUR_PIN, mine: true)
                vault(IphoneFirstRunWords.shared.DECOY_PIN, mine: false)
            }
        } else if index == 4 {
            searchPicture
        } else {
            backupPath
        }
    }

    /// Page 1: the six kinds of things in one Ember box.
    private var kinds: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                kind(0)
                kind(1)
                kind(2)
            }
            HStack(spacing: 8) {
                kind(3)
                kind(4)
                kind(5)
            }
        }
        .padding(10)
        .background(ember, in: .rect(cornerRadius: 24))
    }

    private func kind(_ n: Int) -> some View {
        let photos = ["onb_photo", "onb_beach"]
        let symbols = ["doc.viewfinder", "folder", "waveform", "note.text"]
        return ZStack(alignment: .bottomLeading) {
            if n < 2 {
                OnboardingPhoto(name: photos[n])
                LinearGradient(colors: [Color.clear, Color.black.opacity(0.75)], startPoint: .center, endPoint: .bottom)
            } else {
                night
                Image(systemName: symbols[n - 2]).font(.body.weight(.semibold)).foregroundStyle(glow)
                    .padding(8)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            }
            Text(IphoneFirstRunWords.shared.KINDS[n])
                .font(.caption.weight(.bold))
                .foregroundStyle(cream)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .padding(8)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipShape(.rect(cornerRadius: 14))
    }

    /// Page 2: a photo, and what is on the iPhone's storage in its place. The bytes are made up.
    private var seenAndStored: some View {
        HStack(spacing: 0) {
            OnboardingPhoto(name: "onb_hug")
                .overlay(alignment: .bottomLeading) { side(IphoneFirstRunWords.shared.YOU_SEE) }
            night
                .overlay(alignment: .topLeading) {
                    Text(IphoneFirstRunWords.shared.STORED)
                        .font(.system(size: 13, design: .monospaced))
                        .lineSpacing(4)
                        .foregroundStyle(glow.opacity(0.75))
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(12)
                }
                .clipped()
                .overlay(alignment: .bottomLeading) { side(IphoneFirstRunWords.shared.IS_STORED) }
        }
        .clipShape(.rect(cornerRadius: 24))
    }

    private func side(_ text: String) -> some View {
        Text(text)
            .font(.caption.weight(.bold))
            .foregroundStyle(cream)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(night, in: .capsule)
            .padding(10)
    }

    /// Page 4: what each PIN opens. The everyday side is drawn, not photographed.
    private func vault(_ title: String, mine: Bool) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.footnote.weight(.bold)).lineLimit(1).minimumScaleFactor(0.7)
            VStack(spacing: 4) {
                HStack(spacing: 4) {
                    tile(0, mine: mine)
                    tile(1, mine: mine)
                    tile(2, mine: mine)
                }
                HStack(spacing: 4) {
                    tile(3, mine: mine)
                    tile(4, mine: mine)
                    tile(5, mine: mine)
                }
            }
        }
        .padding(10)
        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 16))
    }

    @ViewBuilder private func tile(_ n: Int, mine: Bool) -> some View {
        if mine {
            let photos = ["onb_tile_0", "onb_tile_1", "onb_tile_2", "onb_tile_3", "onb_tile_4", "onb_hug"]
            OnboardingPhoto(name: photos[n]).clipShape(.rect(cornerRadius: 8))
        } else {
            let skies: [UInt32] = [0xBFE0F2, 0xF7D9B0, 0xCFE8EC, 0xE7E1F2, 0xF3E6C8, 0xD6E6F5]
            let grounds: [UInt32] = [0x6F9873, 0xD0975D, 0x4E98A0, 0x84689F, 0x96A356, 0x5F7EA8]
            VStack(spacing: 0) {
                Color(Palette.rgb(skies[n]))
                Color(Palette.rgb(grounds[n]))
            }
            .clipShape(.rect(cornerRadius: 8))
        }
    }

    /// Page 5: a search for "beach", and the three pictures it finds in a ring; the others stand back.
    private var searchPicture: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                Text(IphoneFirstRunWords.shared.SEARCHED)
                Spacer(minLength: 0)
            }
            .font(.subheadline)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(Color(.tertiarySystemFill), in: .capsule)
            HStack(spacing: 8) {
                found(0)
                found(1)
                found(2)
            }
            HStack(spacing: 8) {
                found(3)
                found(4)
                found(5)
            }
        }
        .padding(10)
        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 24))
    }

    /// As Android's: 0, 2 and 4 are the beach (2 and 4 are drawn), the others are not.
    private func found(_ n: Int) -> some View {
        let photos = ["onb_beach", "onb_hug", "", "onb_tile_3", "", "onb_tile_1"]
        let isBeach = n % 2 == 0
        return ZStack {
            if photos[n].isEmpty {
                VStack(spacing: 0) {
                    Color(Palette.rgb(n == 2 ? 0xCFE8EC : 0xF7D9B0))
                    Color(Palette.rgb(n == 2 ? 0x4E98A0 : 0xD0975D))
                }
            } else {
                OnboardingPhoto(name: photos[n])
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipShape(.rect(cornerRadius: 10))
        .overlay {
            if isBeach { RoundedRectangle(cornerRadius: 10).strokeBorder(Palette.ember, lineWidth: 2) }
        }
        .opacity(isBeach ? 1 : 0.3)
    }

    /// Page 6: this iPhone, the backup's folder, a new iPhone.
    private var backupPath: some View {
        let circle: CGFloat = height < 204 ? 60 : 76
        return HStack(alignment: .top, spacing: 0) {
            stop(0, symbol: "iphone", circle: circle)
            dots(circle)
            stop(1, symbol: "folder", circle: circle)
            dots(circle)
            stop(2, symbol: "iphone", circle: circle)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func dots(_ circle: CGFloat) -> some View {
        Image(systemName: "ellipsis").foregroundStyle(.tertiary).frame(height: circle)
    }

    private func stop(_ n: Int, symbol: String, circle: CGFloat) -> some View {
        let last = n == 2
        return VStack(spacing: 8) {
            ZStack {
                if last {
                    Circle().fill(ember)
                } else {
                    Circle().fill(Color(.secondarySystemBackground))
                }
                Image(systemName: symbol).font(.title2).foregroundStyle(last ? Palette.onEmber : Color.primary)
            }
            .frame(width: circle, height: circle)
            Text(IphoneFirstRunWords.shared.BACKUP_PATH[n])
                .font(.caption.weight(.medium))
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
    }
}
