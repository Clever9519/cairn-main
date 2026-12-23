import Shared
import SwiftUI

/*
 * P33.14a: Backup and Recovery, on `IosBackup`, as the approved board without Google Drive and iCloud: the card with Back
 * Up Now, Automatic Backup (a folder, how often), By Hand (save one file, check one), the reminder, the recovery words.
 * Copying and checking run in Kotlin; this page only shows how far they are. Nothing here deletes a backup.
 */

struct BackupPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    @State private var askOff = false

    private var tab: IosVaultTab { box.session }
    private var backup: IosBackup { box.session.backup }

    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                card
            } footer: {
                Text(V.BACKUP_NOTE)
            }
            automatic
            byHand
            Section {
                Picker(V.REMIND, selection: Binding(get: { Int(backup.reminderDays) }, set: { backup.changeReminder(days: Int32($0)) })) {
                    ForEach(backup.reminders, id: \.value) { choice in
                        Text(choice.title).tag(Int(choice.value))
                    }
                }
            } footer: {
                Text(V.REMIND_NOTE)
            }
            Section {
                NavigationLink(value: VaultPage.words) { TwoLines(title: V.WORDS_ROW, line: tab.wordsDetail) }.disabled(backup.saving)
            }
            Section(V.RESTORE_ROW) {
                Text(V.RESTORE_BODY).font(.subheadline).foregroundStyle(Palette.muted).padding(.vertical, 4)
            }
        }
        .modifier(VaultPageBars(title: V.BACKUP, gallery: gallery))
        .modifier(BackupFollower(backup: backup, always: true))
        // While a file is being saved only Stop and Lock lead away: a note or a photo saved meanwhile would wait behind it.
        .navigationBarBackButtonHidden(backup.saving)
        .toolbar(backup.saving ? .hidden : .automatic, for: .tabBar)
        .onDisappear { backup.left() }
        .alert(V.FOLDER_OFF_TITLE, isPresented: $askOff) {
            Button(V.TURN_OFF, role: .destructive) { backup.turnFolderOff() }
            Button(V.CANCEL, role: .cancel) {}
        } message: {
            Text(V.FOLDER_OFF_BODY)
        }
        .modifier(SaidOnce(text: backup.problem) { backup.dismissProblem() })
        .modifier(SaidOnce(text: backup.saveResult) { backup.dismissSaveResult() })
        .modifier(SaidOnce(text: backup.checkResult) { backup.dismissCheckResult() })
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(backup.lastBackup).font(.headline)
                if !backup.wordsSaved {
                    Text(V.WORDS_FIRST).font(.subheadline).foregroundStyle(Palette.muted)
                } else if let line = backup.folderLine {
                    Text(line).font(.subheadline).foregroundStyle(backup.folderFails ? Palette.rose : Palette.muted)
                } else {
                    Text(V.NO_FOLDER_YET).font(.subheadline).foregroundStyle(Palette.muted)
                }
            }
            .accessibilityElement(children: .combine)
            if backup.copied >= 0 { ProgressView(value: Double(min(backup.copied, 1))).tint(Palette.ember) }
            if backup.wordsSaved && backup.folderOn {
                if backup.folderGone {
                    MainButton(title: V.CHOOSE_FOLDER_AGAIN) { backup.chooseFolder() }.disabled(!backup.ready)
                } else {
                    MainButton(title: V.BACK_UP_NOW) { backup.backUpNow() }.disabled(!backup.ready || backup.backingUp)
                }
            }
        }
        .padding(.vertical, 8)
    }

    private var automatic: some View {
        Section {
            Toggle(isOn: Binding(get: { backup.folderOn }, set: { setFolder($0) })) {
                TwoLines(title: V.FOLDER, line: backup.folderOn ? backup.folderName : V.OFF)
            }
            .disabled(!backup.ready || !(backup.wordsSaved || backup.folderOn))
            if backup.folderOn {
                Picker(V.HOW_OFTEN, selection: Binding(get: { Int(backup.interval) }, set: { backup.changeInterval(value: Int32($0)) })) {
                    ForEach(backup.intervals, id: \.value) { choice in
                        Text(choice.title).tag(Int(choice.value))
                    }
                }
                .disabled(!backup.ready)
            }
        } header: {
            Text(V.AUTOMATIC)
        } footer: {
            Text(V.AUTOMATIC_NOTE)
        }
    }

    private func setFolder(_ on: Bool) {
        if on {
            backup.chooseFolder()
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
private struct SaidOnce: ViewModifier {
    let text: String?
    let onSeen: () -> Void

    func body(content: Content) -> some View {
        content.alert(text ?? "", isPresented: Binding(get: { text != nil }, set: { if !$0 { onSeen() } })) {
            Button(W.OK) { onSeen() }
        }
    }
}
