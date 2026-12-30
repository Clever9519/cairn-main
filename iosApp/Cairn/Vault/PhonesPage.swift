import Shared
import SwiftUI

/*
 * Build 23 (Android's P34.7 Devices sheet): every phone that shares this vault through Google Drive, this iPhone first.
 * Remove stops that phone writing to the backup at its next sync; it keeps what it has, and nothing on Drive is deleted
 * (§26.7). Apple's shape (lists-and-tables.md › Style): an inset grouped list, a swipe or the row's menu to remove, and a
 * question before it happens. A phone is named by its place and name only, never its id.
 */
struct PhonesPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    @State private var removing: IosPhone?

    private var backup: IosBackup { box.session.backup }

    var body: some View {
        let _ = box.watch.tick
        let phones: [IosPhone] = backup.phones
        List {
            Section {
                ForEach(phones, id: \.index) { phone in
                    row(phone)
                }
            } footer: {
                Text(backup.phonesIntro)
            }
        }
        .listStyle(.insetGrouped)
        .modifier(VaultPageBars(title: V.PHONES_TITLE, gallery: gallery))
        .alert(
            removing.map { V.removePhoneTitle(name: $0.name) } ?? "",
            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
            presenting: removing
        ) { phone in
            Button(V.REMOVE, role: .destructive) { backup.removePhone(index: phone.index, name: phone.name) }
            Button(V.CANCEL, role: .cancel) {}
        } message: { _ in
            Text(V.REMOVE_PHONE_BODY)
        }
    }

    private func row(_ phone: IosPhone) -> some View {
        HStack(spacing: 14) {
            Image(systemName: "iphone.gen3")
                .font(.title3)
                .foregroundStyle(phone.removable ? Palette.ember : Palette.muted)
                .frame(width: 28)
                .accessibilityHidden(true)
            TwoLines(title: phone.name, line: phone.line)
            Spacer(minLength: 8)
            if phone.removable {
                Button(V.REMOVE) { removing = phone }
                    .buttonStyle(.borderless)
                    .foregroundStyle(Palette.rose)
                    .disabled(backup.removingAPhone)
            }
        }
        .frame(minHeight: 44)
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if phone.removable {
                Button(V.REMOVE, role: .destructive) { removing = phone }
            }
        }
    }
}
