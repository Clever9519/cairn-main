import Shared
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/*
 * Build 23, PARKED until the Apple Developer account: "Hide in Cairn" in every app's share sheet. Not in the build yet:
 * project.yml does not list this folder (see docs/ios/EXTENSIONS.md for the target and the App Group).
 *
 * Each shared photo, video or file is sealed straight into the vault's locked inbox (`IosShareInbox.saveFile`), from
 * the system's own temporary copy, which iOS removes when the closure returns. Nothing is decoded, previewed or kept in
 * the clear here, and the vault never opens: the items appear in Cairn after its next unlock.
 * Apple design skill: one sheet, the count of items, one action; system materials and type; Reduce Motion honoured.
 */
final class ShareViewController: UIViewController {
    private let model = ShareModel()

    override func viewDidLoad() {
        super.viewDidLoad()
        IosShareInbox.shared.startExtension()
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        model.providers = providers
        model.ready = IosShareInbox.shared.ready()
        model.finish = { [weak self] in self?.extensionContext?.completeRequest(returningItems: nil) }
        model.cancel = { [weak self] in
            self?.extensionContext?.cancelRequest(withError: NSError(domain: NSCocoaErrorDomain, code: NSUserCancelledError))
        }
        let host = UIHostingController(rootView: ShareSheet(model: model))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent: self)
    }
}

@MainActor
@Observable
final class ShareModel {
    var providers: [NSItemProvider] = []
    var ready = false
    var saving = false
    var saved = 0
    var failed = 0
    var finish: () -> Void = {}
    var cancel: () -> Void = {}

    /// One at a time, in order; each from the system's temporary file, sealed and let go.
    func hideAll() {
        guard !saving else { return }
        saving = true
        Task {
            for provider in providers {
                let ok = await Self.seal(provider)
                if ok { saved += 1 } else { failed += 1 }
            }
            saving = false
            if failed == 0 { finish() }
        }
    }

    private nonisolated static func seal(_ provider: NSItemProvider) async -> Bool {
        let (type, kind) = pick(provider)
        guard let type else { return false }
        return await withCheckedContinuation { done in
            _ = provider.loadFileRepresentation(for: type, openInPlace: false) { url, _, _ in
                guard let url else { done.resume(returning: false); return }
                let mime = type.preferredMIMEType ?? "application/octet-stream"
                let created = Int64(Date().timeIntervalSince1970 * 1000)
                let ok = IosShareInbox.shared.saveFile(
                    path: url.path, mimeType: mime, name: url.lastPathComponent, kind: kind, createdAt: created, fromCamera: false
                )
                done.resume(returning: ok)
            }
        }
    }

    /// The richest type the item offers, and the vault's media kind for it (photo 1, video 2, file 4 in ItemV2).
    private nonisolated static func pick(_ provider: NSItemProvider) -> (UTType?, Int64) {
        let types = provider.registeredContentTypes
        if let t = types.first(where: { $0.conforms(to: .movie) }) { return (t, ItemV2.companion.MEDIA_VIDEO) }
        if let t = types.first(where: { $0.conforms(to: .image) }) { return (t, ItemV2.companion.MEDIA_PHOTO) }
        if let t = types.first(where: { $0.conforms(to: .data) }) { return (t, ItemV2.companion.MEDIA_FILE) }
        return (nil, 0)
    }
}

struct ShareSheet: View {
    let model: ShareModel

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Image(systemName: model.ready ? "lock.shield.fill" : "lock.slash")
                    .font(.system(size: 44, weight: .semibold))
                    .foregroundStyle(.tint)
                    .accessibilityHidden(true)
                if model.ready {
                    Text(title).font(.title3.bold()).multilineTextAlignment(.center)
                    Text("They're locked right away and show up in Cairn after you unlock it.")
                        .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    if model.failed > 0 {
                        Label("\(model.failed) couldn't be hidden. Nothing of them was kept.", systemImage: "exclamationmark.triangle.fill")
                            .font(.subheadline).foregroundStyle(.orange)
                    }
                } else {
                    Text("Open Cairn and set it up first").font(.title3.bold()).multilineTextAlignment(.center)
                    Text("Sharing works once Cairn has a vault on this iPhone.")
                        .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                Spacer()
                if model.saving {
                    ProgressView(value: Double(model.saved + model.failed), total: Double(max(model.providers.count, 1)))
                }
            }
            .padding(24)
            .navigationTitle("Cairn")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.cancel() }.disabled(model.saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.failed > 0 ? "Done" : "Hide") {
                        if model.failed > 0 { model.finish() } else { model.hideAll() }
                    }
                    .fontWeight(.semibold)
                    .disabled(!model.ready || model.saving || model.providers.isEmpty)
                }
            }
        }
    }

    private var title: String {
        let n = model.providers.count
        return n == 1 ? "Hide 1 item in Cairn?" : "Hide \(n) items in Cairn?"
    }
}
