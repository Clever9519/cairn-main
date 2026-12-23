import Shared
import SwiftUI

/*
 * P33.9: first-run setup on iPhone, on the shared `SetupFlow` (through `SetupSession`): three welcome pages, the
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
                    main: (iphoneCase(FirstRunWordsKt.TRY_AGAIN), { model.session.retry() }),
                    top: TopBar(back: "Back", onBack: { flow.back() })
                )
            } else {
                CreatingPage()
            }
        }
    }
}

/// "Creating your vault": the cat asleep and three lines ticked off, about 0.7 s apart.
private struct CreatingPage: View {
    @State private var ticked = 0

    var body: some View {
        let tasks = IphoneFirstRunWords.shared.CREATING_TASKS
        VStack(spacing: 18) {
            Spacer()
            Cat(pose: .asleep).frame(width: 120, height: 84)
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

/// The three welcome pages: swipe or Next; Skip goes straight to the PIN; "I Already Have a Backup" to restore.
private struct WelcomeView: View {
    @Bindable var model: SetupScreenModel
    let firstRun: IosFirstRun
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let flow = model.session.flow
        let page = model.welcomePage
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Cat(pose: .face(covering: false)).frame(width: 30, height: 30)
                Text(firstRun.appName).font(.headline)
                Spacer()
                if page < 2 {
                    Button(FirstRunWordsKt.WELCOME_SKIP) { flow.continueFromWelcome() }.frame(minHeight: 44)
                }
            }
            .padding(.horizontal, 20)
            .frame(minHeight: 48)
            if page == 0 {
                if let notice = firstRun.nav.setupNotice { NoticeLine(text: notice).padding(.horizontal, 20) }
                if flow.phraseDiscarded { NoticeLine(text: FirstRunWordsKt.PHRASE_DISCARDED).padding(.horizontal, 20) }
            }
            TabView(selection: $model.welcomePage) {
                WelcomePage(index: 0).tag(0)
                WelcomePage(index: 1).tag(1)
                WelcomePage(index: 2).tag(2)
            }
            .tabViewStyle(.page(indexDisplayMode: .always))
            .indexViewStyle(.page(backgroundDisplayMode: .always))
            VStack(spacing: 4) {
                MainButton(title: iphoneCase(page >= 2 ? FirstRunWordsKt.WELCOME_LAST : FirstRunWordsKt.WELCOME_NEXT)) {
                    if page >= 2 {
                        flow.continueFromWelcome()
                    } else {
                        withAnimation(reduceMotion ? nil : .default) { model.welcomePage = page + 1 }
                    }
                }
                if firstRun.sessions.canRestore {
                    Button(iphoneCase(FirstRunWordsKt.HAVE_A_BACKUP)) { firstRun.nav.startRestore() }.frame(minHeight: 44)
                }
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 12)
            .frame(maxWidth: 560)
        }
    }
}

/// One welcome page: its art on the Ember gradient (the welcome art may use it, plan §4.1), then its words.
private struct WelcomePage: View {
    let index: Int

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                art.frame(height: 190).padding(.top, 8)
                if index == 0 {
                    Text(FirstRunWordsKt.OFFLINE_BADGE).font(.footnote.weight(.semibold))
                        .padding(.horizontal, 12).padding(.vertical, 5)
                        .background(Palette.ember.opacity(0.12), in: .capsule)
                        .foregroundStyle(Palette.ember)
                } else {
                    Text(index == 1 ? FirstRunWordsKt.WELCOME_2_EYEBROW : FirstRunWordsKt.WELCOME_3_EYEBROW)
                        .font(.footnote.weight(.semibold)).foregroundStyle(Palette.ember)
                }
                PageTitle(text: title)
                PageBody(text: text)
                if index == 0 {
                    VStack(alignment: .leading, spacing: 8) {
                        let symbols = ["checkmark.shield", "person.crop.circle.badge.xmark", "wifi.slash"]
                        ForEach(Array(FirstRunWordsKt.WELCOME_1_CHIPS.enumerated()), id: \.offset) { i, chip in
                            Label(chip, systemImage: symbols[min(i, 2)]).font(.subheadline)
                        }
                    }
                } else if index == 1 {
                    VStack(alignment: .leading, spacing: 12) {
                        ForEach(Array(FirstRunWordsKt.HOW_STEPS.enumerated()), id: \.offset) { i, step in
                            HStack(alignment: .firstTextBaseline, spacing: 12) {
                                Text("\(i + 1)").font(.headline).foregroundStyle(Palette.ember)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(step.title).font(.subheadline.weight(.semibold))
                                    Text(step.line).font(.subheadline).foregroundStyle(Palette.muted)
                                }
                            }
                            .accessibilityElement(children: .combine)
                        }
                    }
                } else {
                    Label(IphoneFirstRunWords.shared.WELCOME_3_PROOF, systemImage: "airplane").font(.subheadline)
                        .padding(.horizontal, 12).padding(.vertical, 6)
                        .background(Color(.secondarySystemBackground), in: .capsule)
                }
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 44)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private var title: String {
        [FirstRunWordsKt.WELCOME_1_TITLE, FirstRunWordsKt.WELCOME_2_TITLE, FirstRunWordsKt.WELCOME_3_TITLE][index]
    }

    private var text: String {
        [FirstRunWordsKt.WELCOME_1_BODY, FirstRunWordsKt.WELCOME_2_BODY, IphoneFirstRunWords.shared.WELCOME_3_BODY][index]
    }

    /// Decoration: VoiceOver skips it.
    @ViewBuilder private var art: some View {
        ZStack {
            Circle().fill(LinearGradient(gradient: Palette.gradient, startPoint: .topLeading, endPoint: .bottomTrailing))
                .frame(width: 170, height: 170)
            if index == 0 {
                Cat(pose: .face(covering: false)).frame(width: 120, height: 120)
            } else if index == 1 {
                Image(systemName: "camera.viewfinder").font(.system(size: 64, weight: .medium)).foregroundStyle(Palette.onEmber)
            } else {
                Image(systemName: "key.fill").font(.system(size: 60, weight: .medium)).foregroundStyle(Palette.onEmber)
            }
        }
        .accessibilityHidden(true)
    }
}
