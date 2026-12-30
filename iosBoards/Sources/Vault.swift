import SwiftUI

enum VaultPage: Hashable { case backup }

/// The Vault tab. The same rows in every area, so a decoy looks like the real one.
struct VaultScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        @Bindable var model = model
        NavigationStack(path: $model.vaultPath) {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 14) {
                        HStack(alignment: .top, spacing: 12) {
                            Image(systemName: "checkmark.shield.fill").font(.title).foregroundStyle(Palette.green).accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Everything is sealed and backed up").font(.headline)
                                Text("Last backup today, 9:12 AM").font(.subheadline).foregroundStyle(Palette.muted)
                            }
                        }
                        MainButton(title: "Back Up Now") {}
                    }
                    .padding(.vertical, 6)
                }
                Section {
                    NavigationLink(value: VaultPage.backup) { row("Backup and Recovery", "externaldrive.fill.badge.checkmark", "On") }
                    link("Unlock and Lock", "lock.fill", "PIN, Face ID")
                    // No value: "On" or "Off" here would say whether another vault exists.
                    link("Decoy and Duress", "theatermasks.fill", nil)
                    link("Camera", "camera.fill", nil)
                }
                Section {
                    link("Storage", "internaldrive.fill", "2.4 GB")
                    link("Recently Deleted", "trash.fill", "3")
                    link("Unlock History", "clock.fill", nil)
                    link("About Security", "checkmark.shield.fill", nil)
                }
                Section {
                    Button { model.proShown = true } label: {
                        HStack {
                            row("Cairn Pro", "star.fill", "Free version")
                            Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
                        }
                    }
                }
            }
            .navigationTitle("Vault")
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Lock", systemImage: "lock.fill") { model.lock() } } }
            .navigationDestination(for: VaultPage.self) { _ in BackupScreen() }
        }
        .tint(.primary)
    }

    private func link(_ title: String, _ symbol: String, _ value: String?) -> some View {
        NavigationLink {} label: { row(title, symbol, value) }
    }

    private func row(_ title: String, _ symbol: String, _ value: String?) -> some View {
        LabeledContent {
            if let value { Text(value).foregroundStyle(Palette.muted) }
        } label: {
            if textSize.isAccessibilitySize { Text(title).foregroundStyle(.primary) } else {
                Label { Text(title).foregroundStyle(.primary) } icon: { Image(systemName: symbol).foregroundStyle(Palette.muted) }
            }
        }
    }
}

struct BackupScreen: View {
    @Environment(AppModel.self) private var model
    @State private var drive = true
    @State private var mobile = false
    @State private var icloud = false
    @State private var folder = false
    @State private var often = "After Changes"

    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 14) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Last backup today, 9:12 AM").font(.headline)
                        Text("1,284 items · 2.4 GB").font(.subheadline).foregroundStyle(Palette.muted)
                    }
                    MainButton(title: "Back Up Now") {}
                }
                .padding(.vertical, 6)
            } footer: {
                Text("Only what's new is copied. The copy is encrypted: it opens only with your 12 words.").foregroundStyle(Palette.muted)
            }
            Section(header: Text("Automatic Backup").foregroundStyle(Palette.muted)) {
                Toggle(isOn: $drive) { two("Google Drive", drive ? "a•••@gmail.com" : "Off") }
                if drive { Toggle("Use Mobile Data", isOn: $mobile) }
                // iCloud has its own switch beside Google Drive and a folder (D14; plan P33.14).
                Toggle(isOn: $icloud) { two("iCloud", icloud ? "On this iPhone's Apple Account" : "Off") }
                Toggle(isOn: $folder) { two("A Folder", folder ? "Cairn Backup" : "Off") }
                Picker("How Often", selection: $often) { ForEach(["After Changes", "Every Day", "Every Week"], id: \.self) { Text($0) } }.tint(Palette.muted)
            }
            .tint(Palette.switchOn)
            Section {
                Button("Save a Backup File…") {}
                Button("Check a Backup…") {}
            } header: { Text("By Hand").foregroundStyle(Palette.muted) }
            Section {
                LabeledContent { Text("Saved").foregroundStyle(Palette.muted) } label: { Text("Recovery Words") }
            } footer: {
                Text("If this iPhone is lost or replaced, a backup and your 12 recovery words bring everything back.").foregroundStyle(Palette.muted)
            }
        }
        .navigationTitle("Backup and Recovery")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Lock", systemImage: "lock.fill") { model.lock() } } }
    }

    private func two(_ title: String, _ detail: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            Text(detail).font(.subheadline).foregroundStyle(Palette.muted)
        }
    }
}

struct ProSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize

    private let gains = [
        ("infinity", "No Limits", "Unlimited photos, videos and files"),
        ("theatermasks.fill", "Decoy Vault", "A second PIN opens a different vault"),
        ("lock.open.trianglebadge.exclamationmark.fill", "Duress PIN", "Opens the decoy, erases the rest"),
        ("camera.fill", "Camera While Locked", "Straight from the Lock Screen"),
        ("clock.fill", "Unlock History", "See when someone tried"),
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    Cat(pose: .face(covering: false)).frame(width: 64, height: 64)
                    VStack(spacing: 6) {
                        Text("Cairn Pro").font(.title.bold()).accessibilityAddTraits(.isHeader)
                        Text("Keep everything, hide everything.").foregroundStyle(Palette.muted)
                    }
                    .multilineTextAlignment(.center)
                    VStack(alignment: .leading, spacing: 12) {
                        ForEach(gains, id: \.1) { symbol, title, detail in
                            HStack(alignment: .top, spacing: 16) {
                                Image(systemName: symbol).font(.title3).foregroundStyle(Palette.ember).frame(width: 32)
                                    .dynamicTypeSize(...DynamicTypeSize.xxLarge).accessibilityHidden(true)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(title).font(.headline)
                                    Text(detail).font(.subheadline).foregroundStyle(Palette.muted)
                                }
                            }
                            .accessibilityElement(children: .combine)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    // The free limits (ItemAllowance.kt), missing from the 2026-12-14 board (CHECKS, P33.16).
                    // Grows to its full height: board build 1 cut it to one line, or hid it on the iPhone 12's size.
                    Text("Free keeps up to 100 photos, 10 videos and 20 files. The camera, scanner, encryption and backup stay free, and nothing you save is ever locked away.")
                        .font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, 28).padding(.bottom, 20)
                // With very large text, buttons pinned to the bottom would leave no room to read.
                if textSize.isAccessibilitySize { buy }
            }
            .safeAreaInset(edge: .bottom) { if !textSize.isAccessibilitySize { buy } }
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Close", systemImage: "xmark") { dismiss() } } }
        }
        .tint(.primary)
        .presentationBackground(Color(.systemBackground))
    }

    private var buy: some View {
        VStack(spacing: 8) {
            MainButton(title: "Get Pro for $29.99") {}
            SecondButton(title: "Start the 7-Day Trial") {}
            Text("One payment, no subscription. The trial is free and nothing is charged when it ends.")
                .font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            Button("Restore Purchase") {}.font(.subheadline).frame(minHeight: 44)
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .padding(.horizontal, 24).padding(.top, 12)
        .background(Color(.systemBackground))
    }
}
