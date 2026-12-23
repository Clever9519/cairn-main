import Shared
import SwiftUI

/*
 * P33.9: restore from a backup, "Everything's back.", and the recovery-words reset or repair, on the shared
 * `RestoreFlow` and `RepairFlow` (Android's `RestoreScreen`, `RestoredScreen` and `RepairScreen`). The backup is read in
 * place from the Files app (P33.6); Google Drive waits for P33.14b, so its row is not shown.
 */
@MainActor
@Observable
final class RestoreScreenModel {
    let session: RestoreSession?
    let watch: KotlinWatch?

    init(_ sessions: FirstRunSessions) {
        let s = sessions.openRestore()
        session = s
        watch = s.map { s in KotlinWatch { s.watched() } }
    }

    func close() {
        watch?.close()
        session?.close()
    }
}

struct RestoreView: View {
    let firstRun: IosFirstRun
    @State private var model: RestoreScreenModel?

    var body: some View {
        Group {
            if let model, let session = model.session, let watch = model.watch {
                RestoreSteps(session: session, watch: watch)
            } else {
                Color.clear
            }
        }
        .onAppear { if model == nil { model = RestoreScreenModel(firstRun.sessions) } }
        .onDisappear {
            model?.close()
            model = nil
        }
    }
}

private struct RestoreSteps: View {
    let session: RestoreSession
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        let flow = session.flow
        let step = flow.step
        if step == RestoreStep.start {
            start(flow)
        } else if step == RestoreStep.needsScreenLock {
            MessagePage(
                symbol: "lock", title: IphoneFirstRunWords.shared.NO_PASSCODE_TITLE, text: IphoneFirstRunWords.shared.NO_PASSCODE_BODY,
                main: (IphoneFirstRunWords.shared.CHECK_AGAIN, { session.chooseAgain() }),
                top: TopBar(back: "Back", onBack: { session.cancel() })
            )
        } else if step == RestoreStep.offerCopy {
            MessagePage(
                symbol: "info.circle", title: FirstRunWordsKt.RESTORE_COPY_TITLE, text: FirstRunWordsKt.RESTORE_COPY_OFFER,
                main: (iphoneCase(FirstRunWordsKt.RESTORE_COPY), { session.doCopyToPhone() }),
                second: (iphoneCase(FirstRunWordsKt.RESTORE_CHOOSE_ANOTHER), { session.declineCopy() })
            )
        } else if step == RestoreStep.copying {
            ProgressPage(
                title: iphoneCase(FirstRunWordsKt.RESTORE_COPYING), text: FirstRunWordsKt.RESTORE_COPYING_BODY,
                progress: flow.copyProgress >= 0 ? Double(flow.copyProgress) : nil
            )
        } else if step == RestoreStep.phrase {
            WordEntryPage(
                title: iphoneCase(FirstRunWordsKt.RESTORE_WORDS_TITLE),
                note: flow.newestOfSeveral ? FirstRunWordsKt.RESTORE_NEWEST : nil,
                error: phraseError(flow),
                text: FirstRunWordsKt.RESTORE_WORDS_BODY,
                words: session.words, watch: watch, busy: flow.checking,
                onCancel: { session.back() }, onContinue: { session.submitWords() }
            )
        } else if step == RestoreStep.chooseKind || step == RestoreStep.enter || step == RestoreStep.warnings || step == RestoreStep.confirm {
            NewSecretPage(model: session.secret, watch: watch, onBack: { session.back() })
        } else if step == RestoreStep.restoring {
            restoring(flow)
        } else if step == RestoreStep.consent {
            MessagePage(
                symbol: "exclamationmark.triangle", alarm: true, title: iphoneCase(FirstRunWordsKt.RESTORE_CONSENT_TITLE),
                text: FirstRunWordsKt.restoreConsentText(
                    unreadableItems: flow.unreadableItems, missingThumbnails: flow.missingThumbnails, fileVerified: flow.fileVerified
                ),
                main: (iphoneCase(FirstRunWordsKt.RESTORE_THE_REST), { session.agreeToPartial() }),
                second: (FirstRunWordsKt.CANCEL, { session.cancel() })
            )
        } else if step == RestoreStep.failed {
            MessagePage(
                symbol: "exclamationmark.octagon", alarm: true, title: iphoneCase(FirstRunWordsKt.RESTORE_FAILED_TITLE),
                text: FirstRunWordsKt.restoreErrorText(error: flow.error ?? RestoreError.failed, neededBytes: flow.neededBytes, availableBytes: flow.availableBytes),
                main: flow.canRetry ? (iphoneCase(FirstRunWordsKt.TRY_AGAIN), { session.retry() }) : nil,
                second: (FirstRunWordsKt.BACK, { session.cancel() })
            )
        } else {
            // Opening the file (Drive's own steps are not offered on iPhone yet).
            ProgressPage(title: FirstRunWordsKt.RESTORE_OPENING)
        }
    }

    /// "Restore", "Welcome back.", and where the backup is: a folder (the newest backup in it) or a single file.
    private func start(_ flow: RestoreFlow) -> some View {
        VStack(spacing: 0) {
            TopBar(back: FirstRunWordsKt.CANCEL, onBack: { session.cancel() })
            List {
                Section {
                    VStack(spacing: 8) {
                        Image(systemName: "checkmark.shield").font(.system(size: 44)).foregroundStyle(Palette.ember).accessibilityHidden(true)
                        PageTitle(text: FirstRunWordsKt.RESTORE_TITLE)
                        Text(FirstRunWordsKt.RESTORE_WELCOME).font(.headline)
                        PageBody(text: FirstRunWordsKt.RESTORE_START_TEXT)
                        if let error = flow.error {
                            NoticeLine(text: FirstRunWordsKt.restoreErrorText(error: error, neededBytes: flow.neededBytes, availableBytes: flow.availableBytes))
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section(iphoneCase(FirstRunWordsKt.RESTORE_WHERE.lowercased())) {
                    Button { session.chooseFolder() } label: {
                        Label {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(iphoneCase(FirstRunWordsKt.RESTORE_FOLDER)).foregroundStyle(Color.primary)
                                Text(FirstRunWordsKt.RESTORE_FOLDER_DETAIL).font(.footnote).foregroundStyle(Palette.muted)
                            }
                        } icon: { Image(systemName: "folder") }
                    }
                }
                Section(iphoneCase(FirstRunWordsKt.RESTORE_OTHER.lowercased())) {
                    Button { session.chooseFile() } label: {
                        Label {
                            Text(iphoneCase(FirstRunWordsKt.RESTORE_FILE)).foregroundStyle(Color.primary)
                        } icon: { Image(systemName: "doc") }
                    }
                }
            }
            .listStyle(.insetGrouped)
        }
    }

    private func restoring(_ flow: RestoreFlow) -> some View {
        let total = Int(flow.totalItems), done = Int(flow.restoredItems)
        return VStack(spacing: 16) {
            Spacer()
            if total > 0 {
                ProgressView(value: Double(done), total: Double(total)).progressViewStyle(.linear).tint(Palette.ember).frame(maxWidth: 280)
                PageTitle(text: iphoneCase(FirstRunWordsKt.RESTORING_TITLE))
                PageBody(text: FirstRunWordsKt.restoringCount(done: flow.restoredItems, total: flow.totalItems))
            } else {
                ProgressView().controlSize(.large)
                PageTitle(text: iphoneCase(FirstRunWordsKt.RESTORING_TITLE))
            }
            PageBody(text: FirstRunWordsKt.RESTORING_BODY)
            Label(FirstRunWordsKt.keySetText(kind: flow.choice.kind), systemImage: "checkmark").font(.subheadline)
                .foregroundStyle(Palette.green)
            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func phraseError(_ flow: RestoreFlow) -> String? {
        guard let e = flow.error, e == RestoreError.invalidPhrase || e == RestoreError.wrongPhrase else { return nil }
        return FirstRunWordsKt.restoreErrorText(error: e, neededBytes: 0, availableBytes: 0)
    }
}

/// The twelve words typed on the app's keypad, with Cancel and Continue (restore and the reset).
struct WordEntryPage: View {
    let title: String
    var note: String? = nil
    let error: String?
    let text: String
    let words: TwelveWordModel
    let watch: KotlinWatch
    let busy: Bool
    let onCancel: () -> Void
    let onContinue: () -> Void

    var body: some View {
        let _ = watch.tick
        ScrollPage(top: TopBar(back: FirstRunWordsKt.CANCEL, onBack: onCancel)) {
            // Short and small above the keypad, so the whole page fits the iPhone 12 without a scroll (build 15).
            Text(title).font(.headline).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
            if let note { smallLine(note) }
            if let error { NoticeLine(text: error) } else { smallLine(text) }
            WordEntry(words: words, watch: watch, busy: busy)
        } buttons: {
            MainButton(title: busy ? FirstRunWordsKt.CHECKING : FirstRunWordsKt.CONTINUE, action: onContinue)
                .disabled(busy || !words.complete)
        }
        // The typed words leave with the page, as Android's: a wrong phrase keeps them for fixing, any other step not.
        .onDisappear { words.clear() }
    }

    private func smallLine(_ text: String) -> some View {
        Text(text).font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// "Everything's back.": what came back, by kind, then Open My Vault. The vault is already open behind it.
struct RestoredView: View {
    let firstRun: IosFirstRun
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        if let summary = firstRun.nav.home.restored {
            let rows = FirstRunWordsKt.restoredRows(s: summary)
            ScrollPage {
                Image(systemName: "checkmark.circle.fill").font(.system(size: 56)).foregroundStyle(Palette.green)
                    .padding(.top, 24).accessibilityHidden(true)
                PageTitle(text: FirstRunWordsKt.RESTORED_TITLE)
                PageBody(text: lead(summary))
                VStack(spacing: 0) {
                    if rows.isEmpty {
                        Text(FirstRunWordsKt.RESTORED_EMPTY).frame(maxWidth: .infinity, alignment: .leading).padding(14)
                    }
                    ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                        HStack {
                            Text((row.first as? String) ?? "")
                            Spacer()
                            Text(String(row.second?.intValue ?? 0)).font(.headline.monospacedDigit())
                        }
                        .padding(14)
                        .accessibilityElement(children: .combine)
                    }
                }
                .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 14))
                NoticeLine(
                    text: DuressWordingKt.duressWording(text: FirstRunWordsKt.RESTORED_NOT_IN_BACKUPS, kind: firstRun.sessions.unlockKind()),
                    alarm: false
                )
                NoticeLine(text: FirstRunWordsKt.RESTORED_FINGERPRINT_OFF, alarm: false)
                Button(iphoneCase(FirstRunWordsKt.RESTORED_TURN_ON_FINGERPRINT)) {
                    firstRun.nav.leaveRestored(then: nil, group: VaultGroup.lock)
                }
                .frame(minHeight: 44)
            } buttons: {
                MainButton(title: iphoneCase(FirstRunWordsKt.RESTORED_OPEN)) { firstRun.nav.leaveRestored(then: nil, group: nil) }
            }
        } else {
            Color.clear
        }
    }

    private func lead(_ summary: RestoredSummary) -> String {
        let checked = FirstRunWordsKt.restoredBody(skipped: summary.skipped)
        guard summary.backupCreatedAt > 0 else { return checked }
        let date = Date(timeIntervalSince1970: TimeInterval(summary.backupCreatedAt) / 1000)
        return FirstRunWordsKt.restoredFrom(date: date.formatted(date: .long, time: .omitted)) + " " + checked
    }
}

/// The recovery-words reset ("Forgot PIN?") or repair, on the shared `RepairFlow`.
@MainActor
@Observable
final class RepairScreenModel {
    let session: RepairSession?
    let watch: KotlinWatch?

    init(_ sessions: FirstRunSessions) {
        let s = sessions.openRepair()
        session = s
        watch = s.map { s in KotlinWatch { s.watched() } }
    }

    func close() {
        watch?.close()
        session?.close()
    }
}

struct RepairView: View {
    let firstRun: IosFirstRun
    @State private var model: RepairScreenModel?

    var body: some View {
        Group {
            if let model, let session = model.session, let watch = model.watch {
                RepairSteps(session: session, watch: watch)
            } else {
                Color.clear
            }
        }
        .onAppear { if model == nil { model = RepairScreenModel(firstRun.sessions) } }
        .onDisappear {
            model?.close()
            model = nil
        }
    }
}

private struct RepairSteps: View {
    let session: RepairSession
    let watch: KotlinWatch

    var body: some View {
        let _ = watch.tick
        let flow = session.flow
        let step = flow.step
        if step == RepairStep.phrase {
            WordEntryPage(
                title: iphoneCase(FirstRunWordsKt.repairTitle(reason: session.reason)),
                error: phraseError(flow),
                text: FirstRunWordsKt.REPAIR_WORDS_BODY,
                words: session.words, watch: watch, busy: flow.checking,
                onCancel: { session.cancel() }, onContinue: { session.submitWords() }
            )
        } else if step == RepairStep.chooseKind || step == RepairStep.enter || step == RepairStep.warnings || step == RepairStep.confirm {
            NewSecretPage(model: session.secret, watch: watch, onBack: { session.back() })
        } else if step == RepairStep.repairing {
            ProgressPage(title: iphoneCase(FirstRunWordsKt.repairWorkingTitle(reason: session.reason)), text: FirstRunWordsKt.TAKES_A_FEW_SECONDS)
        } else if step == RepairStep.consent {
            let n = flow.unreadableCount
            MessagePage(
                symbol: "exclamationmark.triangle", alarm: true, title: FirstRunWordsKt.repairConsentTitle(n: n),
                text: FirstRunWordsKt.repairConsentBody(n: n),
                main: (iphoneCase(FirstRunWordsKt.repairConsentButton(n: n)), { session.agreeToLeaveOut() }),
                second: (FirstRunWordsKt.CANCEL, { session.cancel() })
            )
        } else {
            let unrepairable = flow.error == RepairError.unrepairable
            MessagePage(
                symbol: "exclamationmark.octagon", alarm: true, title: iphoneCase(FirstRunWordsKt.REPAIR_FAILED_TITLE),
                text: FirstRunWordsKt.repairFailedText(
                    error: flow.error,
                    headerTooDamaged: session.headerTooDamaged
                ),
                main: unrepairable ? nil : (iphoneCase(FirstRunWordsKt.TRY_AGAIN), { session.retry() }),
                second: (unrepairable ? FirstRunWordsKt.BACK : FirstRunWordsKt.CANCEL, { session.cancel() })
            )
        }
    }

    private func phraseError(_ flow: RepairFlow) -> String? {
        if flow.error == RepairError.invalidPhrase { return FirstRunWordsKt.INVALID_WORDS_TEXT }
        if flow.error == RepairError.wrongPhrase { return FirstRunWordsKt.REPAIR_WRONG_WORDS }
        return nil
    }
}
