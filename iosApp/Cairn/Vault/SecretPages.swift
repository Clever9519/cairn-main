import Shared
import SwiftUI

/*
 * P33.13: the pages that take a PIN or a pattern, or show the 12 words: change the PIN, the recovery words, set up or
 * find a decoy, set up the duress PIN. Each opens its shared session (`firstrun/VaultSessions.kt`) when it appears and
 * closes it when it goes, which wipes what was entered; a lock closes it too. The bars are hidden and Back is the page's
 * own, since a step back and "work is running" are the session's to say (`leave()`). No digit, dot or word is kept in
 * Swift: each key goes to Kotlin, and a word is read where it is drawn.
 */

/// A failed page's one button: Try Again where that can help, else Done.
@MainActor private func retryOrDone(_ canRetry: Bool, retry: @escaping () -> Void, done: @escaping () -> Void) -> (String, () -> Void) {
    if canRetry { return (V.TRY_AGAIN, retry) }
    return (V.DONE, done)
}

/// Makes a page's session as it appears and closes it as it goes, with no bars and no swipe back.
struct SecretHost<Session: AnyObject, Content: View>: View {
    let open: () -> SessionBox<Session>?
    @ViewBuilder let content: (SessionBox<Session>) -> Content
    @State private var box: SessionBox<Session>?

    var body: some View {
        ZStack {
            if let box { content(box) } else { Color.clear }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Palette.page.ignoresSafeArea())
        .toolbar(.hidden, for: .navigationBar)
        .toolbar(.hidden, for: .tabBar)
        .navigationBarBackButtonHidden()
        .onAppear { if box == nil { box = open() } }
        .onDisappear {
            box?.close()
            box = nil
        }
    }
}

/// The pad for a PIN or pattern that exists: this vault's current one, or a lost decoy's.
struct AskSecretPage: View {
    let ask: AskSecretModel
    let watch: KotlinWatch
    let showTrail: Bool
    let onBack: () -> Void
    @State private var short = false

    var body: some View {
        let _ = watch.tick
        VStack(spacing: 0) {
            TopBar(back: "Back", onBack: onBack)
            ScrollView {
                VStack(spacing: 14) {
                    PageTitle(text: iphoneCase(ask.title))
                    // On a timer: a wait counts down with nothing changing in Kotlin.
                    TimelineView(.periodic(from: .now, by: 0.5)) { _ in line }
                    TimelineView(.periodic(from: .now, by: 0.5)) { _ in pad }
                    Button(IphoneFirstRunWords.shared.useOtherInstead(pattern: ask.pattern)) { ask.switchKind() }
                        .frame(minHeight: 44)
                        .disabled(ask.checking)
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 16)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .onGeometryChange(for: Bool.self) { $0.size.height < 700 } action: { short = $0 }
        // As on the unlock screen: keyed on the count too, so a second wrong try seen in one change is not missed.
        .onChange(of: ask.wrong) { _, wrong in if wrong { ask.wrongSeen() } }
        .onChange(of: ask.failures) { _, _ in if ask.wrong { ask.wrongSeen() } }
        // Accepted, or left: the pad does not keep a pattern behind the pages after it.
        .onDisappear { ask.clear() }
    }

    private var line: some View {
        let now = ask.line()
        return Text(now.text)
            .font(.subheadline)
            .foregroundStyle(now.alarm ? Palette.rose : Palette.muted)
            .multilineTextAlignment(.center)
            .frame(minHeight: 44)
            .accessibilityAddTraits(.updatesFrequently)
    }

    @ViewBuilder private var pad: some View {
        let enabled = ask.padEnabled()
        if let pin = ask.pin {
            VStack(spacing: 18) {
                PinDots(count: Int(pin.length), error: pin.showError, least: Int(PinRules.shared.MIN_DIGITS))
                PinPadView(
                    pad: pin, watch: watch, okEnabled: Int(pin.length) >= Int(PinRules.shared.MIN_DIGITS), enabled: enabled, key: short ? 64 : 78,
                    onPress: { ask.press(place: $0) }, onDelete: { ask.delete() }, onOK: { ask.ok() }
                )
            }
        } else if let pattern = ask.patternPadModel {
            PatternPadView(
                pad: pattern, watch: watch, showTrail: showTrail, enabled: enabled,
                onBegin: { ask.patternBegin() }, onTouch: { ask.patternTouch(dot: $0) }, onEnd: { ask.patternEnd() },
                onCancel: { ask.patternCancel() }
            )
            .frame(maxWidth: 300)
        }
    }
}

/// The 12 words of this vault or of a new decoy: hidden until asked for, then written down or saved as a file.
struct KeepWordsPage: View {
    let words: any ShowsWords
    let watch: KotlinWatch
    let title: String
    let text: String
    let onBack: () -> Void
    /// The quiet choice under the two ways to keep them.
    let other: (String, () -> Void)
    var otherNeedsWords = false
    @State private var askFile = false

    var body: some View {
        let _ = watch.tick
        let shown = words.wordsShown
        let saving = words.savingFile
        ScrollPage(top: TopBar(back: "Back", onBack: onBack), cat: CatMood.careful) {
            PageTitle(text: title)
            PageBody(text: text)
            WordColumns(shown: shown, word: { words.wordAt(i: Int32($0)) })
            if words.saveFailed { NoticeLine(text: RecoveryWordsText.shared.SAVE_FAILED) }
        } buttons: {
            ShowOrWroteDownButton(shown: shown, busy: saving, onShow: { words.showWords() }, onWroteDown: { words.wroteDown() })
            SecondButton(title: saving ? V.SAVING : V.SAVE_FILE) { askFile = true }
                .disabled(saving)
            Button(other.0, action: other.1)
                .frame(minHeight: 44)
                .disabled(saving || (otherNeedsWords && !shown))
        }
        .alert(V.SAVE_FILE_TITLE, isPresented: $askFile) {
            Button(V.CHOOSE_FOLDER) {
                // Once this question has left the screen: Apple's folder picker cannot open over it.
                Task {
                    try? await Task.sleep(for: .milliseconds(400))
                    words.saveAsFile()
                }
            }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.SAVE_FILE_BODY)
        }
    }
}

struct ChangeSecretPage: View {
    let tab: IosVaultTab
    let onDone: () -> Void

    var body: some View {
        SecretHost(open: {
            tab.sessions.openChangeSecret().map { s in SessionBox(s, read: { s.watched() }, close: { s.close() }) }
        }) { box in
            ChangeSecretSteps(box: box, showTrail: tab.showsPatternTrail, onDone: onDone)
        }
    }
}

private struct ChangeSecretSteps: View {
    let box: SessionBox<ChangeSecretSession>
    let showTrail: Bool
    let onDone: () -> Void

    var body: some View {
        let _ = box.watch.tick
        let session = box.session
        let back: () -> Void = { if session.leave() { onDone() } }
        if session.asksCurrent {
            AskSecretPage(ask: session.current, watch: box.watch, showTrail: showTrail, onBack: back)
        } else if session.choosing {
            NewSecretPage(model: session.secret, watch: box.watch, onBack: back)
        } else if session.saving {
            ProgressPage(title: iphoneCase(V.CHANGE_SAVING), text: V.CHANGE_SAVING_BODY)
        } else if session.done {
            MessagePage(
                symbol: "checkmark.circle", title: V.changedTitle(what: session.what), text: V.changedBody(what: session.what),
                main: (V.DONE, onDone)
            )
        } else {
            MessagePage(
                symbol: "exclamationmark.octagon", alarm: true, title: V.CHANGE_FAILED, text: session.failureText,
                main: retryOrDone(session.canRetry, retry: { session.retry() }, done: onDone),
                top: TopBar(back: "Back", onBack: back)
            )
        }
    }
}

/// This vault's 12 words: the current PIN first, then the words.
struct OwnWordsPage: View {
    let tab: IosVaultTab
    let onDone: () -> Void

    var body: some View {
        SecretHost(open: {
            tab.sessions.openRecoveryWords().map { s in SessionBox(s, read: { s.watched() }, close: { s.close() }) }
        }) { box in
            OwnWordsSteps(box: box, showTrail: tab.showsPatternTrail, onDone: onDone)
        }
    }
}

private struct OwnWordsSteps: View {
    let box: SessionBox<RecoveryWordsSession>
    let showTrail: Bool
    let onDone: () -> Void
    @State private var askRemove = false
    @State private var askAgain = false

    var body: some View {
        let _ = box.watch.tick
        let session = box.session
        let back: () -> Void = { if session.leave() { onDone() } }
        Group {
            if session.asksCurrent {
                AskSecretPage(ask: session.current, watch: box.watch, showTrail: showTrail, onBack: back)
            } else if session.showsWords {
                KeepWordsPage(
                    words: session, watch: box.watch, title: V.WORDS_TITLE, text: V.wordsBody(secretName: session.secretName), onBack: back,
                    other: (V.DONT_KEEP, { askRemove = true }), otherNeedsWords: true
                )
            } else if session.notKept {
                MessagePage(symbol: "key.slash", title: V.WORDS_ROW, text: RecoveryWordsText.shared.NOT_KEPT, main: (V.DONE, onDone))
            } else if session.removed {
                MessagePage(symbol: "checkmark.circle", title: V.REMOVED_TITLE, text: RecoveryWordsText.shared.REMOVED_BODY, main: (V.DONE, onDone))
            } else if session.done {
                MessagePage(symbol: "checkmark.circle", title: V.SAVED_TITLE, text: RecoveryWordsText.shared.DONE, main: (V.DONE, onDone))
            } else {
                ProgressPage(title: V.CHECKING)
            }
        }
        // Two questions before the words leave this iPhone for good (P19.8).
        .alert(RecoveryWordsText.shared.REMOVE_1_TITLE, isPresented: $askRemove) {
            Button(V.REMOVE_1_CONTINUE) {
                Task {
                    try? await Task.sleep(for: .milliseconds(400))
                    askAgain = true
                }
            }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(RecoveryWordsText.shared.REMOVE_1_BODY)
        }
        .alert(RecoveryWordsText.shared.REMOVE_2_TITLE, isPresented: $askAgain) {
            Button(V.REMOVE_2_CONFIRM, role: .destructive) { session.dontKeep() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(RecoveryWordsText.shared.REMOVE_2_BODY)
        }
    }
}

struct DecoySetupPage: View {
    let tab: IosVaultTab
    let onDone: () -> Void

    var body: some View {
        SecretHost(open: {
            tab.sessions.openDecoySetup().map { s in SessionBox(s, read: { s.watched() }, close: { s.close() }) }
        }) { box in
            DecoySetupSteps(box: box, onDone: onDone, onLock: { tab.lockNow() })
        }
    }
}

private struct DecoySetupSteps: View {
    let box: SessionBox<DecoySetupSession>
    let onDone: () -> Void
    let onLock: () -> Void
    @State private var askSkip = false

    var body: some View {
        let _ = box.watch.tick
        let session = box.session
        let back: () -> Void = { if session.leave() { onDone() } }
        Group {
            if session.explains {
                ScrollPage(top: TopBar(back: "Back", onBack: back)) {
                    PageTitle(text: V.DECOY_TITLE)
                    PageBody(text: V.DECOY_BODY)
                    points(V.DECOY_POINTS)
                } buttons: {
                    MainButton(title: V.DECOY_BEGIN) { session.begin() }
                }
            } else if session.choosesKind {
                KindPage(title: V.DECOY_KIND_TITLE, onBack: back) { session.chooseKind(pattern: $0) }
            } else if session.choosing {
                NewSecretPage(model: session.secret, watch: box.watch, onBack: back)
            } else if session.showsWords {
                KeepWordsPage(
                    words: session, watch: box.watch, title: V.DECOY_WORDS_TITLE, text: V.DECOY_WORDS_BODY, onBack: back,
                    other: (iphoneCase(RecoveryWordsText.shared.SKIP), { askSkip = true })
                )
            } else if session.creating {
                ProgressPage(title: V.DECOY_CREATING)
            } else if session.done {
                ScrollPage {
                    Image(systemName: "checkmark.circle").font(.system(size: 48)).foregroundStyle(Palette.ember)
                        .padding(.top, 32).accessibilityHidden(true)
                    PageTitle(text: V.DECOY_READY)
                    PageBody(text: V.decoyReadyBody(word: session.secretName))
                    if let note = session.note { NoticeLine(text: note, alarm: false) }
                } buttons: {
                    MainButton(title: V.DONE, action: onDone)
                    Button(V.OPEN_DECOY, action: onLock).frame(minHeight: 44)
                }
                .onAppear { session.doneSeen() }
            } else if session.checking {
                ProgressPage(title: V.CHECKING)
            } else {
                MessagePage(
                    symbol: "exclamationmark.octagon", alarm: true, title: V.DECOY_FAILED, text: session.failureText,
                    main: retryOrDone(session.canRetry, retry: { session.retry() }, done: onDone),
                    top: TopBar(back: "Back", onBack: back)
                )
            }
        }
        .sheet(isPresented: Binding(get: { session.asksToKeep }, set: { if !$0 && session.asksToKeep { session.dismissKeepAsk() } })) {
            KeepSheet(
                file: session.flow.keepAsk == KeepAsk.file, secretName: session.secretName,
                keepDetail: SpareKeyText.shared.decoyKeepDetail(secretName: session.secretName),
                onRemove: { session.removeWords() }, onKeep: { session.keepWords() }
            )
        }
        .alert(RecoveryWordsText.shared.SKIP_TITLE, isPresented: $askSkip) {
            Button(RecoveryWordsText.shared.SKIP_CONFIRM, role: .destructive) { session.skipWords() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.decoySkipBody(word: session.secretName))
        }
    }
}

/// An explainer's rows in one card.
@MainActor private func points(_ list: [VaultPoint]) -> some View {
    VStack(alignment: .leading, spacing: 16) {
        ForEach(Array(list.enumerated()), id: \.offset) { _, point in PointRow(point: point) }
    }
    .padding(16)
    .frame(maxWidth: .infinity, alignment: .leading)
    .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 14))
}

/// PIN or pattern, only while the unlock screen has no kind of its own yet.
private struct KindPage: View {
    let title: String
    let onBack: () -> Void
    let onChoose: (Bool) -> Void

    var body: some View {
        ScrollPage(top: TopBar(back: "Back", onBack: onBack)) {
            PageTitle(text: title)
        } buttons: {
            SecondButton(title: V.KIND_PIN) { onChoose(false) }
            SecondButton(title: V.KIND_PATTERN) { onChoose(true) }
        }
    }
}

/// Not reachable for now (Owner, 2026-12-29): no route names it and the iPhone's host makes no session for it, so it would
/// show nothing. It comes back once a vault that was taken back can be protected from "Delete the Decoy".
struct DecoyFindPage: View {
    let tab: IosVaultTab
    let onDone: () -> Void

    var body: some View {
        SecretHost(open: {
            tab.sessions.openDecoyFind().map { s in SessionBox(s, read: { s.watched() }, close: { s.close() }) }
        }) { box in
            DecoyFindSteps(box: box, showTrail: tab.showsPatternTrail, onDone: onDone)
        }
    }
}

private struct DecoyFindSteps: View {
    let box: SessionBox<DecoyFindSession>
    let showTrail: Bool
    let onDone: () -> Void

    var body: some View {
        let _ = box.watch.tick
        let session = box.session
        if session.found {
            MessagePage(symbol: "checkmark.circle", title: V.FOUND_TITLE, text: V.FOUND_BODY, main: (V.DONE, onDone))
        } else {
            AskSecretPage(ask: session.ask, watch: box.watch, showTrail: showTrail, onBack: { if session.leave() { onDone() } })
        }
    }
}

/// Setting up or changing the duress PIN: what it erases first, with its tick, and only then the pad.
struct DuressSetupPage: View {
    let tab: IosVaultTab
    let onDone: () -> Void

    var body: some View {
        SecretHost(open: {
            tab.sessions.openDuressSetup().map { s in SessionBox(s, read: { s.watched() }, close: { s.close() }) }
        }) { box in
            DuressSetupSteps(box: box, kind: tab.kind, onDone: onDone)
        }
    }
}

private struct DuressSetupSteps: View {
    let box: SessionBox<DuressSetupSession>
    let kind: UnlockKind?
    let onDone: () -> Void
    @State private var understood = false

    var body: some View {
        let _ = box.watch.tick
        let session = box.session
        let back: () -> Void = { if session.leave() { onDone() } }
        if session.explains {
            ScrollPage(top: TopBar(back: "Back", onBack: back)) {
                PageTitle(text: V.duressIntro(kind: kind))
                points(V.DURESS_POINTS)
                Text(V.HOW_IT_WORKS).font(.headline).frame(maxWidth: .infinity, alignment: .leading).accessibilityAddTraits(.isHeader)
                points(V.duressFacts(kind: kind))
                PageBody(text: V.duressLaw(kind: kind))
            } buttons: {
                Toggle(isOn: $understood) { Text(V.UNDERSTAND).font(.subheadline) }
                    .tint(Palette.switchOn)
                    .padding(.vertical, 4)
                MainButton(title: V.duressChoose(kind: kind)) { session.begin(understood: understood) }
                    .disabled(!understood)
            }
        } else if session.choosesKind {
            KindPage(title: V.DURESS_KIND_TITLE, onBack: back) { session.chooseKind(pattern: $0) }
        } else if session.choosing {
            NewSecretPage(model: session.secret, watch: box.watch, onBack: back)
        } else if session.saving {
            ProgressPage(title: V.duressSaving(kind: kind))
        } else if session.done {
            ScrollPage {
                Image(systemName: "checkmark.circle").font(.system(size: 48)).foregroundStyle(Palette.ember)
                    .padding(.top, 32).accessibilityHidden(true)
                PageTitle(text: V.duressDone(changing: session.changing, kind: kind))
                PageBody(text: V.DURESS_DONE_BODY)
                NoticeLine(text: V.DONT_TRY)
            } buttons: {
                MainButton(title: V.DONE, action: onDone)
            }
        } else {
            MessagePage(
                symbol: "exclamationmark.octagon", alarm: true, title: V.duressFailed(kind: kind), text: session.failureText,
                main: retryOrDone(session.canRetry, retry: { session.retry() }, done: onDone),
                top: TopBar(back: "Back", onBack: back)
            )
        }
    }
}
