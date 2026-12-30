import Shared
import SwiftUI

/*
 * P33.22 item 14: Help and Privacy, on `IosHelp`. Email Us goes to the mail app, which locks the vault as any leaving
 * does; the policy is read here, in a sheet, and opens no web page. Nothing on this page reads the vault, so it is the
 * same in every one. The sheet goes with this page at a lock and lies under the app's cover, as every sheet here does.
 */

struct HelpPage: View {
    let gallery: IosGallery
    let box: SessionBox<IosVaultTab>
    @State private var reading = false
    @State private var licences = false

    private var help: IosHelp { box.session.help }

    var body: some View {
        let _ = box.watch.tick
        List {
            Section {
                Button { help.emailUs() } label: {
                    HelpRow(title: V.EMAIL_US, line: V.EMAIL_US_DETAIL, symbol: "envelope")
                }
                Button { reading = true } label: {
                    HelpRow(title: V.PRIVACY_POLICY, line: nil, symbol: "doc.text")
                }
                // Build 21: the notices the scanner's model, its training data and libsodium ask to be shown with the app.
                Button { licences = true } label: {
                    HelpRow(title: V.LICENCES, line: nil, symbol: "checkmark.seal")
                }
                LabeledContent(V.VERSION, value: help.version)
            } footer: {
                Text(V.POLICY_NOTE)
            }
            .tint(.primary)
        }
        .modifier(VaultPageBars(title: V.HELP, gallery: gallery))
        .modifier(SaidOnce(text: help.note) { help.dismissNote() })
        .sheet(isPresented: $reading) { PolicySheet(title: V.PRIVACY_POLICY, date: help.policyDate, sections: help.policy) }
        .sheet(isPresented: $licences) { PolicySheet(title: V.LICENCES, date: nil, sections: help.licences) }
    }
}

/// A symbol, the name with its line under it, and a chevron.
private struct HelpRow: View {
    let title: String
    let line: String?
    let symbol: String

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).foregroundStyle(Palette.muted).frame(width: 26).accessibilityHidden(true)
            TwoLines(title: title, line: line)
            Spacer(minLength: 8)
            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Palette.muted)
                .accessibilityHidden(true)
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }
}

/// The iPhone app's own policy, or the licences: the date if any, then each heading with its paragraphs. Plain text, no link.
private struct PolicySheet: View {
    let title: String
    let date: String?
    let sections: [IphonePrivacyPolicyText.Section]

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if let date {
                        Text(date).font(.subheadline).foregroundStyle(Palette.muted)
                    }
                    ForEach(Array(sections.enumerated()), id: \.offset) { _, section in
                        PolicyPart(heading: section.heading, paragraphs: section.paragraphs)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(20)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(V.DONE) { dismiss() } } }
        }
    }
}

private struct PolicyPart: View {
    let heading: String
    let paragraphs: [String]

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(heading).font(.headline).accessibilityAddTraits(.isHeader)
            ForEach(Array(paragraphs.enumerated()), id: \.offset) { _, paragraph in
                Text(paragraph)
            }
        }
    }
}
