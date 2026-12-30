import Shared
import SwiftUI

/*
 * P33.9: restore from a backup, "Everything's back.", and the recovery-words reset or repair, on the shared
 * `RestoreFlow` and `RepairFlow` (Android's `RestoreScreen`, `RestoredScreen` and `RepairScreen`). The backup is read in
 * place from the Files app (P33.6), or from Google Drive once a client ID is in the build (build 22). Build 23 draws them
 * in Apple's structure (RecoveryChrome.swift).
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
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = watch.tick
        let step = session.flow.step
        page(session.flow, step)
            .id(step.ordinal)
            .transition(.opacity)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.22), value: step.ordinal)
    }

    @ViewBuilder private func page(_ flow: RestoreFlow, _ step: RestoreStep) -> some View {
        if step == RestoreStep.start {
            start(flow)
        } else if step == RestoreStep.needsScreenLock {
            RecoveryPage(title: "", lead: .back({ session.cancel() })) {
                MessagePage(
                    symbol: "lock", title: IphoneFirstRunWords.shared.NO_PASSCODE_TITLE, text: IphoneFirstRunWords.shared.NO_PASSCODE_BODY,
                    main: (IphoneFirstRunWords.shared.CHECK_AGAIN, { session.chooseAgain() })
                )
            }
        } else if step == RestoreStep.offerCopy {
            RecoveryPage(title: "", lead: .hidden) {
                MessagePage(
                    symbol: "info.circle", title: FirstRunWordsKt.RESTORE_COPY_TITLE, text: FirstRunWordsKt.RESTORE_COPY_OFFER,
                    main: (iphoneCase(FirstRunWordsKt.RESTORE_COPY), { session.doCopyToPhone() }),
                    second: (iphoneCase(FirstRunWordsKt.RESTORE_CHOOSE_ANOTHER), { session.declineCopy() })
                )
            }
        } else if step == RestoreStep.copying {
            RecoveryPage(title: "", lead: .hidden) {
                ProgressPage(
                    title: iphoneCase(FirstRunWordsKt.RESTORE_COPYING), text: FirstRunWordsKt.RESTORE_COPYING_BODY,
                    progress: flow.copyProgress >= 0 ? Double(flow.copyProgress) : nil
                )
            }
        } else if step == RestoreStep.chooseSet {
            chooseSet(flow)
        } else if step == RestoreStep.otherPhones {
            otherPhones()
        } else if step == RestoreStep.phrase {
            RecoveryWordsPage(
                navTitle: IphoneRecoveryWords.WORDS_NAV,
                heading: FirstRunWordsKt.RESTORE_WORDS_TITLE,
                note: session.downloadLine ?? (flow.newestOfSeveral ? FirstRunWordsKt.RESTORE_NEWEST : nil),
                error: phraseError(flow),
                text: FirstRunWordsKt.RESTORE_WORDS_BODY,
                words: session.words, watch: watch, busy: flow.checking,
                lead: .back({ session.back() }), onContinue: { session.submitWords() }
            )
        } else if step == RestoreStep.chooseKind || step == RestoreStep.enter || step == RestoreStep.warnings || step == RestoreStep.confirm {
            RecoveryPage(title: "", lead: .back({ session.back() })) {
                NewSecretPage(model: session.secret, watch: watch, showsTopBar: false, onBack: { session.back() })
            }
        } else if step == RestoreStep.restoring {
            RecoveryPage(title: "", lead: .hidden) { restoring(flow) }
        } else if step == RestoreStep.consent {
            RecoveryPage(title: "", lead: .hidden) {
                MessagePage(
                    symbol: "exclamationmark.triangle", alarm: true, title: iphoneCase(FirstRunWordsKt.RESTORE_CONSENT_TITLE),
                    text: FirstRunWordsKt.restoreConsentText(
                        unreadableItems: flow.unreadableItems, missingThumbnails: flow.missingThumbnails, fileVerified: flow.fileVerified
                    ),
                    main: (iphoneCase(FirstRunWordsKt.RESTORE_THE_REST), { session.agreeToPartial() }),
                    second: (FirstRunWordsKt.CANCEL, { session.cancel() })
                )
            }
        } else if step == RestoreStep.failed {
            RecoveryPage(title: "", lead: .hidden) {
                MessagePage(
                    symbol: "exclamationmark.octagon", alarm: true, title: iphoneCase(FirstRunWordsKt.RESTORE_FAILED_TITLE),
                    text: FirstRunWordsKt.restoreErrorText(error: flow.error ?? RestoreError.failed, neededBytes: flow.neededBytes, availableBytes: flow.availableBytes),
                    main: flow.canRetry ? (V.TRY_AGAIN, { session.retry() }) : nil,
                    second: (FirstRunWordsKt.BACK, { session.cancel() })
                )
            }
        } else {
            // Opening the file, or finding the backups on Google Drive.
            RecoveryPage(title: "", lead: .hidden) { ProgressPage(title: FirstRunWordsKt.RESTORE_OPENING) }
        }
    }

    /// The first page: where the backup is. Folder and Google Drive first, a single file under Other (P27.6).
    private func start(_ flow: RestoreFlow) -> some View {
        RecoveryPage(title: iphoneCase(FirstRunWordsKt.RESTORE_TITLE), large: true, lead: .cancel({ session.cancel() })) {
            List {
                Section {
                    RecoveryIntro(
                        symbol: "arrow.clockwise.icloud",
                        title: FirstRunWordsKt.RESTORE_WELCOME,
                        text: FirstRunWordsKt.RESTORE_START_TEXT,
                        error: flow.error.map {
                            FirstRunWordsKt.restoreErrorText(error: $0, neededBytes: flow.neededBytes, availableBytes: flow.availableBytes)
                        }
                    )
                }
                Section(IphoneRecoveryWords.WHERE) {
                    RecoveryRow(symbol: "folder", title: iphoneCase(FirstRunWordsKt.RESTORE_FOLDER), detail: FirstRunWordsKt.RESTORE_FOLDER_DETAIL) {
                        session.chooseFolder()
                    }
                    // Build 22: from the Google account it was backed up to, once a client ID is in this build.
                    if session.canRestoreFromDrive {
                        RecoveryRow(symbol: "externaldrive.badge.icloud", title: FirstRunWordsKt.RESTORE_DRIVE, detail: FirstRunWordsKt.RESTORE_DRIVE_DETAIL) {
                            session.chooseDrive()
                        }
                    }
                }
                Section(IphoneRecoveryWords.OTHER) {
                    RecoveryRow(symbol: "doc", title: iphoneCase(FirstRunWordsKt.RESTORE_FILE)) { session.chooseFile() }
                }
            }
            .listStyle(.insetGrouped)
        }
    }

    /// Build 22: several backups on the Google account; the newest first, marked Latest. One tap restores it.
    private func chooseSet(_ flow: RestoreFlow) -> some View {
        let lines: [String] = session.driveSetLines(now: Int64(Date().timeIntervalSince1970 * 1000))
        return RecoveryPage(title: iphoneCase(FirstRunWordsKt.RESTORE_CHOOSE_BACKUP), lead: .back({ session.backToStart() })) {
            List {
                Section {
                    ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                        RecoveryRow(
                            symbol: "checkmark.shield", title: line, value: index == 0 ? FirstRunWordsKt.RESTORE_LATEST : nil
                        ) { session.chooseSet(index: Int32(index)) }
                    }
                } footer: {
                    Text(FirstRunWordsKt.RESTORE_CHOOSE_BACKUP_BODY)
                }
            }
            .listStyle(.insetGrouped)
        }
    }

    /// Build 22 (P35.20): no default; the answer decides whether the other phone keeps syncing with this backup.
    private func otherPhones() -> some View {
        RecoveryPage(title: IphoneRecoveryWords.OTHER_PHONES_NAV, lead: .back({ session.back() })) {
            List {
                Section {
                    Text(FirstRunWordsKt.RESTORE_OTHER_PHONES).font(.title3.bold())
                        .accessibilityAddTraits(.isHeader)
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets(top: 4, leading: 4, bottom: 4, trailing: 4))
                }
                Section {
                    RecoveryRow(symbol: "iphone.gen3.radiowaves.left.and.right", title: FirstRunWordsKt.RESTORE_KEEP_BOTH, detail: FirstRunWordsKt.RESTORE_KEEP_BOTH_DETAIL) {
                        session.replaceOthers(replace: false)
                    }
                    RecoveryRow(symbol: "iphone.gen3", title: FirstRunWordsKt.RESTORE_ONLY_THIS, detail: FirstRunWordsKt.RESTORE_ONLY_THIS_DETAIL) {
                        session.replaceOthers(replace: true)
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

/// Build 23: the recovery pages' own short words (navigation titles stay under 15 letters, toolbars.md › Titles).
enum IphoneRecoveryWords {
    static let WORDS_NAV = "Recovery Words"
    static let RESET_NAV = "Reset"
    static let OTHER_PHONES_NAV = "Other Phones"
    static let WHERE = "Where's your backup?"
    static let OTHER = "Other"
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
                RestoredSign(whole: IphoneRestored.shared.whole(summary: summary))
                PageTitle(text: IphoneRestored.shared.title(summary: summary))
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

/// The tick, or a warning where something is missing. The title under it says the same in words.
private struct RestoredSign: View {
    let whole: Bool

    var body: some View {
        Image(systemName: whole ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
            .font(.system(size: 56))
            .foregroundStyle(whole ? Palette.green : Palette.amberText)
            .padding(.top, 24)
            .accessibilityHidden(true)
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
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = watch.tick
        let step = session.flow.step
        page(session.flow, step)
            .id(step.ordinal)
            .transition(.opacity)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.22), value: step.ordinal)
    }

    @ViewBuilder private func page(_ flow: RepairFlow, _ step: RepairStep) -> some View {
        if step == RepairStep.phrase {
            RecoveryWordsPage(
                navTitle: session.reason == RepairReason.forgot ? IphoneRecoveryWords.RESET_NAV : IphoneRecoveryWords.WORDS_NAV,
                heading: FirstRunWordsKt.repairTitle(reason: session.reason),
                note: session.reason == RepairReason.forgot ? V.WORDS_IN_FRONT : nil,
                error: phraseError(flow),
                text: FirstRunWordsKt.REPAIR_WORDS_BODY,
                words: session.words, watch: watch, busy: flow.checking, notice: { session.wordsNotice() },
                lead: .cancel({ session.cancel() }), onContinue: { session.submitWords() }
            )
        } else if step == RepairStep.chooseKind || step == RepairStep.enter || step == RepairStep.warnings || step == RepairStep.confirm {
            RecoveryPage(title: "", lead: .back({ session.back() })) {
                NewSecretPage(model: session.secret, watch: watch, showsTopBar: false, onBack: { session.back() })
            }
        } else if step == RepairStep.repairing {
            RecoveryPage(title: "", lead: .hidden) {
                ProgressPage(title: iphoneCase(FirstRunWordsKt.repairWorkingTitle(reason: session.reason)), text: FirstRunWordsKt.TAKES_A_FEW_SECONDS)
            }
        } else if step == RepairStep.consent {
            let n = flow.unreadableCount
            RecoveryPage(title: "", lead: .hidden) {
                MessagePage(
                    symbol: "exclamationmark.triangle", alarm: true, title: FirstRunWordsKt.repairConsentTitle(n: n),
                    text: FirstRunWordsKt.repairConsentBody(n: n),
                    main: (iphoneCase(FirstRunWordsKt.repairConsentButton(n: n)), { session.agreeToLeaveOut() }),
                    second: (FirstRunWordsKt.CANCEL, { session.cancel() })
                )
            }
        } else {
            let unrepairable = flow.error == RepairError.unrepairable
            RecoveryPage(title: "", lead: .hidden) {
                MessagePage(
                    symbol: "exclamationmark.octagon", alarm: true, title: iphoneCase(FirstRunWordsKt.REPAIR_FAILED_TITLE),
                    text: FirstRunWordsKt.repairFailedText(
                        error: flow.error,
                        headerTooDamaged: session.headerTooDamaged
                    ),
                    main: unrepairable ? nil : (V.TRY_AGAIN, { session.retry() }),
                    second: (unrepairable ? FirstRunWordsKt.BACK : FirstRunWordsKt.CANCEL, { session.cancel() })
                )
            }
        }
    }

    private func phraseError(_ flow: RepairFlow) -> String? {
        if flow.error == RepairError.invalidPhrase { return FirstRunWordsKt.INVALID_WORDS_TEXT }
        if flow.error == RepairError.wrongPhrase { return FirstRunWordsKt.REPAIR_WRONG_WORDS }
        return nil
    }
}
