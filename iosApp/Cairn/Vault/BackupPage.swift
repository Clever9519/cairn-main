import Shared
import SwiftUI
import UIKit

/*
 * P33.14a: Backup and Recovery, on `IosBackup`, as the approved board without Google Drive and iCloud. P33.22: the ring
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
            automatic(grey: top.switchesGrey)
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

    private func automatic(grey: Bool) -> some View {
        Section {
            Toggle(isOn: Binding(get: { backup.folderOn }, set: { setFolder($0) })) {
                TwoLines(title: V.FOLDER, line: backup.folderOn ? backup.folderName : V.OFF)
            }
            .disabled(grey)
            if backup.folderOn {
                Picker(V.HOW_OFTEN, selection: Binding(get: { Int(backup.interval) }, set: { backup.changeInterval(value: Int32($0)) })) {
                    ForEach(backup.intervals, id: \.value) { choice in
                        Text(choice.title).tag(Int(choice.value))
                    }
                }
                .disabled(grey)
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
