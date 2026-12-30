import Shared
import SwiftUI
import UIKit

/*
 * P33.14a: Backup and Recovery, on `IosBackup`, as the approved board without iCloud; Google Drive since build 22. P33.22: the ring
 * with the cat at the top (the shared `IosBackup.top`) with its one main button, Automatic
 * Backup (a folder, how often), By Hand (save one file, check one), the reminder, the recovery words.
 * Copying and checking run in Kotlin; this page only shows how far they are. Nothing here deletes a backup.
 */

struct BackupPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    /// Opens the recovery words page, in the Vault tab's own stack.
    let onWords: () -> Void
    @State private var askOff = false
    @State private var askDriveOff = false
    @State private var askHeldDelete = false
    @State private var askWhere = false

    private var tab: IosVaultTab { box.session }
    private var backup: IosBackup { box.session.backup }

    var body: some View {
        let _ = box.watch.tick
        let top: IphoneBackupTop = backup.top
        List {
            Section {
                header(top)
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets())
            } footer: {
                Text(V.BACKUP_NOTE)
            }
            // Build 24 (Owner: the options were scattered): four groups, each row carrying its own explanation
            // (apple-design-skill, lists-and-tables.md). The long explanations moved to How Backups Work, nothing lost.
            automatic(grey: top.switchesGrey)
            driveNotices
            byHand
            Section {
                Picker(selection: Binding(get: { Int(backup.reminderDays) }, set: { backup.changeReminder(days: Int32($0)) })) {
                    ForEach(backup.reminders, id: \.value) { choice in
                        Text(choice.title).tag(Int(choice.value))
                    }
                } label: {
                    TwoLines(title: V.REMIND, line: V.REMIND_NOTE)
                }
                NavigationLink(value: VaultPage.words) { TwoLines(title: V.WORDS_ROW, line: tab.wordsDetail) }.disabled(backup.saving)
            } header: {
                Text(V.RECOVERY)
            }
            Section {
                NavigationLink(value: VaultPage.backupHelp) {
                    Label { TwoLines(title: V.HOW_BACKUPS_WORK, line: V.HOW_BACKUPS_WORK_LINE) } icon: {
                        Image(systemName: "questionmark.circle").foregroundStyle(Palette.ember)
                    }
                }
            }
        }
        .navigationBarBackButtonHidden(backup.saving)
        .modifier(VaultPageBars(title: V.BACKUP, gallery: gallery, holds: backup.saving))
        .modifier(BackupFollower(backup: backup, always: true))
        // While a file is being saved only Stop and Lock lead away: a note or a photo saved meanwhile would wait behind it.
        .toolbar(backup.saving ? .hidden : .automatic, for: .tabBar)
        .onDisappear { backup.left() }
        .alert(V.FOLDER_OFF_TITLE, isPresented: $askOff) {
            Button(V.TURN_OFF, role: .destructive) { backup.turnFolderOff() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.FOLDER_OFF_BODY)
        }
        .confirmationDialog(V.DRIVE_OFF_TITLE, isPresented: $askDriveOff, titleVisibility: .visible) {
            Button(V.TURN_OFF) { backup.turnDriveOff(delete: false) }
            Button(V.DRIVE_OFF_AND_DELETE, role: .destructive) { backup.turnDriveOff(delete: true) }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(backup.driveShared ? "\(V.DRIVE_OFF_BODY)\n\n\(V.DRIVE_OFF_SHARED)" : V.DRIVE_OFF_BODY)
        }
        .confirmationDialog(V.BACKUP_WHERE_TITLE, isPresented: $askWhere, titleVisibility: .visible) {
            Button(V.ICLOUD_DRIVE) { backup.chooseICloud() }
            Button(V.CHOOSE_A_FOLDER) { backup.chooseFolder() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.BACKUP_WHERE_BODY)
        }
        .alert(V.HELD_DELETE_TITLE, isPresented: $askHeldDelete) {
            Button(V.DELETE, role: .destructive) { backup.answerHeldDeletes(keep: false) }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.heldDeleteBody(count: backup.heldDeletesCount))
        }
        // Build 22: asked once, before Google's page opens in Apple's sheet.
        .alert(V.DRIVE_ASK_TITLE, isPresented: Binding(get: { backup.askingDrive }, set: { if !$0 { backup.cancelDrive() } })) {
            Button(V.CONTINUE) { backup.confirmDrive() }
            Button(V.CANCEL, role: .cancel) { backup.cancelDrive() }
        } message: {
            Text("\(V.DRIVE_ASK_BODY)\n\n\(V.DRIVE_ASK_SEALED) \(V.DRIVE_ASK_ONCE)")
        }
        .modifier(SaidOnce(text: backup.problem) { backup.dismissProblem() })
        .modifier(SaidOnce(text: backup.saveResult) { backup.dismissSaveResult() })
        .modifier(SaidOnce(text: backup.checkResult) { backup.dismissCheckResult() })
    }

    /// The ring, what it says and what can be done about it.
    private func header(_ top: IphoneBackupTop) -> some View {
        let wordsStep: Bool = top.mainStep == IphoneBackupStep.words
        let held: Bool = !top.mainReady || (wordsStep && backup.saving)
        return VStack(spacing: 12) {
            BackupStanding(top: top)
            if let title = top.mainButton {
                MainButton(title: title) {
                    if wordsStep { onWords() } else { backup.runMain() }
                }
                .disabled(held)
            }
            if let second = top.secondButton {
                Button(second, action: onWords)
                    .buttonStyle(.borderless)
                    .tint(Palette.ember)
                    .frame(minHeight: 44)
                    .disabled(backup.saving)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, 4)
    }

    /// The folder, Google Drive and how often, in one group: they are one feature with two places to copy to.
    private func automatic(grey: Bool) -> some View {
        Section {
            Toggle(isOn: Binding(get: { backup.folderOn }, set: { setFolder($0) })) {
                TwoLines(title: V.FOLDER, line: backup.folderOn ? backup.folderName : V.FOLDER_OFF_LINE)
            }
            .disabled(grey)
            // Build 22 (P33.14b): Google Drive, as Android's row. Google refusing the sign-in shows a quiet Reconnect
            // line here, never a pop-up.
            if IphoneDriveTexts.shared.SHOWN || backup.driveOn {
                Toggle(isOn: Binding(get: { backup.driveOn }, set: { setDrive($0) })) {
                    TwoLines(title: V.DRIVE, line: backup.driveLine)
                }
                .disabled(grey || (!backup.driveSetUp && !backup.driveOn))
            }
            if backup.driveNeedsSignIn {
                Button(V.DRIVE_RECONNECT) { backup.reconnectDrive() }
                    .tint(Palette.ember)
                    .disabled(grey)
            }
            if backup.folderOn || backup.driveOn {
                Picker(V.HOW_OFTEN, selection: Binding(get: { Int(backup.interval) }, set: { backup.changeInterval(value: Int32($0)) })) {
                    ForEach(backup.intervals, id: \.value) { choice in
                        Text(choice.title).tag(Int(choice.value))
                    }
                }
                .disabled(grey)
            }
            if backup.driveOn {
                Toggle(isOn: Binding(get: { backup.mobileData }, set: { backup.setMobileData(on: $0) })) {
                    TwoLines(title: V.MOBILE_DATA, line: backup.mobileData ? V.MOBILE_DATA_ON : V.MOBILE_DATA_OFF)
                }
                .disabled(grey)
            }
            // Build 23 (Android's P34.7): the phones that share this vault through Drive, on a page of their own.
            if backup.phonesShown {
                NavigationLink(value: VaultPage.phones) {
                    LabeledContent {
                        Text("\(backup.phonesCount)")
                    } label: {
                        TwoLines(title: V.PHONES_ROW, line: backup.phonesDetail)
                    }
                }
                .disabled(grey)
            }
        } header: {
            Text(V.AUTOMATIC)
        } footer: {
            Text(backup.driveNeedsSignIn ? V.DRIVE_RECONNECT_NOTE : V.AUTOMATIC_SHORT)
        }
    }

    /// Build 23: what the last Drive sync needs the owner for, each said once and in words (Android's DriveSyncNotices).
    @ViewBuilder private var driveNotices: some View {
        if let text = backup.revokedText {
            Section {
                Label { Text(text) } icon: { Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Palette.amberText) }
                Button(V.OK) { backup.dismissRevoked() }
            }
        }
        if let text = backup.heldDeletesText {
            Section {
                Label { Text(text) } icon: { Image(systemName: "trash.slash").foregroundStyle(Palette.amberText) }
                Button(V.KEEP_THEM) { backup.answerHeldDeletes(keep: true) }
                    .disabled(backup.holdingAnswer)
                Button(V.DELETE_HERE_TOO, role: .destructive) { askHeldDelete = true }
                    .disabled(backup.holdingAnswer)
            }
        }
        if let text = backup.oldAppText {
            Section {
                Label { Text(text) } icon: { Image(systemName: "clock.arrow.circlepath").foregroundStyle(Palette.amberText) }
            }
        }
    }

    private func setDrive(_ on: Bool) {
        if on {
            backup.turnDriveOn()
        } else {
            askDriveOff = true
        }
    }

    private func setFolder(_ on: Bool) {
        if on {
            // Build 23 (parked until the iCloud entitlement): with iCloud set up, ask where first.
            if backup.iCloudOffered { askWhere = true } else { backup.chooseFolder() }
        } else {
            askOff = true
        }
    }

    private var byHand: some View {
        Section {
            if backup.saving {
                RunningRow(title: backup.savingLine, part: backup.savedPart) { backup.stopSaving() }
            } else {
                Button(V.SAVE_BACKUP_FILE) { backup.saveFile() }.disabled(!backup.wordsSaved || backup.checking)
            }
            if backup.checking {
                RunningRow(title: V.CHECKING_FILE, part: backup.checkedPart) { backup.stopChecking() }
            } else {
                Button(V.CHECK_FILE) { backup.checkFile() }.disabled(backup.saving)
            }
        } header: {
            Text(V.BY_HAND)
        } footer: {
            Text(V.BY_HAND_NOTE)
        }
        .tint(.primary)
    }
}

/// While its screen shows, asks every 2 seconds how far the copy to the folder is; not `always`: only with a folder on.
struct BackupFollower: ViewModifier {
    let backup: IosBackup
    let always: Bool

    func body(content: Content) -> some View {
        content.task {
            while !Task.isCancelled {
                if always || backup.folderOn { backup.refresh() }
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }
}

/// The ring with the cat in it, the title and the line: one element for VoiceOver. The percentage only while running.
private struct BackupStanding: View {
    let top: IphoneBackupTop

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let title: String = top.title
        let line: String = top.line
        let part: CGFloat = CGFloat(max(0, min(top.part, 1)))
        let said: String = line.isEmpty ? title : "\(title). \(line)"
        let percent: String = top.running ? "\(Int(part * 100))%" : ""
        return VStack(spacing: 8) {
            ring(part: part, cat: top.cat)
            Text(title)
                .font(.title3.bold())
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            if !line.isEmpty {
                Text(line)
                    .font(.subheadline)
                    .foregroundStyle(top.problem ? Palette.rose : Palette.muted)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(said)
        .accessibilityValue(percent)
    }

    /// From 12 o'clock, clockwise. Smaller on a short phone and at accessibility text sizes, so the words keep the room.
    private func ring(part: CGFloat, cat: CatMood) -> some View {
        let small: Bool = textSize.isAccessibilitySize
        let side: CGFloat = small ? 120 : (shortScreen ? 150 : 190)
        let width: CGFloat = 10
        return ZStack {
            Circle().stroke(Color(.systemFill), lineWidth: width)
            Circle()
                .trim(from: 0, to: part)
                .stroke(Palette.ember, style: StrokeStyle(lineWidth: width, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .opacity(part > 0 ? 1 : 0)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.35), value: part)
            // The orange circle is part of the cat's own drawing.
            MoodCat(mood: cat).frame(width: side * 0.8, height: side * 0.8)
        }
        .padding(width / 2)
        .frame(width: side, height: side)
    }

    private var shortScreen: Bool {
        let scenes = UIApplication.shared.connectedScenes
        let height = scenes.compactMap { ($0 as? UIWindowScene)?.screen.bounds.height }.first
        return (height ?? 800) < 700
    }
}

/// How far a file is, and Stop.
private struct RunningRow: View {
    let title: String
    let part: Float
    let onStop: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(title)
                Spacer(minLength: 8)
                Button(V.STOP, action: onStop).buttonStyle(.borderless).tint(Palette.ember)
            }
            ProgressView(value: Double(max(0, min(part, 1)))).tint(Palette.ember)
        }
        .padding(.vertical, 4)
    }
}

/// An alert with one line and OK.
struct SaidOnce: ViewModifier {
    let text: String?
    let onSeen: () -> Void

    func body(content: Content) -> some View {
        content.alert(text ?? "", isPresented: Binding(get: { text != nil }, set: { if !$0 { onSeen() } })) {
            Button(W.OK) { onSeen() }
        }
    }
}

/// Build 24: the long explanations the Backup page used to carry in footers, on one page of their own, every word kept.
struct BackupHelpPage: View {
    let gallery: IosGallery

    var body: some View {
        List {
            section(V.ABOUT_AUTOMATIC, symbol: "clock.arrow.circlepath", paragraphs: [V.BACKUP_NOTE, V.AUTOMATIC_NOTE])
            if IphoneDriveTexts.shared.SHOWN {
                section(V.ABOUT_DRIVE, symbol: "externaldrive.badge.icloud", paragraphs: [V.ABOUT_DRIVE_TEXT])
            }
            section(V.ABOUT_FILE, symbol: "doc.badge.arrow.up", paragraphs: [V.BY_HAND_NOTE])
            section(V.ABOUT_RESTORE, symbol: "arrow.counterclockwise", paragraphs: V.RESTORE_BODY.components(separatedBy: "\n\n"))
        }
        .listStyle(.insetGrouped)
        .modifier(VaultPageBars(title: V.HOW_BACKUPS_WORK, gallery: gallery))
    }

    private func section(_ title: String, symbol: String, paragraphs: [String]) -> some View {
        Section {
            ForEach(Array(paragraphs.enumerated()), id: \.offset) { _, text in
                Text(text).font(.subheadline).fixedSize(horizontal: false, vertical: true).padding(.vertical, 2)
            }
        } header: {
            Label(title, systemImage: symbol)
        }
    }
}
