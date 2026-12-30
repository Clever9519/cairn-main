import Shared
import SwiftUI
import UIKit

/*
 * P33.22, item 9: after the first shot of a new vault is really saved, once: how many are encrypted in the vault, the shot
 * itself, and how many copies Photos has. The picture is decrypted into memory only; it is let go and wiped as the page
 * goes, and a lock takes the page away and wipes it at once (`IosProof`, `HomeNav.locked`). Continue goes to Photos.
 */
struct ProofPage: View {
    let proof: IosProof
    let gallery: IosGallery
    let watch: KotlinWatch

    @State private var loader = ThumbLoader()
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let _ = watch.tick
        ScrollPage {
            headline
            VStack(spacing: 8) {
                inVault
                if let inPhotos = proof.inPhotos {
                    CountRow(name: inPhotos, count: "0", tint: .primary)
                        .padding(16)
                        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 22))
                }
            }
            .padding(.top, 6)
        } buttons: {
            MainButton(title: proof.continueLabel) { proof.done() }
        }
        .onAppear { loader.load("proof") { ready in proof.picture(onReady: ready) } }
        .onDisappear { loader.stop() }
        // Rule 4 on iPhone: this page shows vault content too.
        .alert(
            gallery.screenshotNote ?? "",
            isPresented: Binding(get: { gallery.screenshotNote != nil }, set: { if !$0 { gallery.dismissScreenshotNote() } })
        ) {
            Button(W.OK) { gallery.dismissScreenshotNote() }
        }
    }

    /// The cat, the big number and what it counts, read by VoiceOver as one heading.
    private var headline: some View {
        VStack(spacing: 4) {
            if !textSize.isAccessibilitySize {
                MoodCat(mood: CatMood.saved).frame(width: 116, height: 116)
            }
            Text("\(proof.count)")
                .font(.system(size: 64, weight: .black))
                .lineLimit(1)
            Text(proof.line).font(.title3.bold()).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(proof.title)
        .accessibilityAddTraits(.isHeader)
    }

    private var inVault: some View {
        VStack(spacing: 10) {
            CountRow(name: proof.inApp, count: "\(proof.count)", tint: Palette.ember)
            picture
        }
        .padding(16)
        .background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 22))
    }

    private var picture: some View {
        Color(.tertiarySystemFill)
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .overlay {
                if let image = loader.image {
                    Image(uiImage: image).resizable().scaledToFill()
                }
            }
            .clipShape(.rect(cornerRadius: 14))
            .overlay(alignment: .bottomTrailing) {
                Image(systemName: "lock.fill")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Color(Palette.rgb(0xFFA53A)))
                    .frame(width: 34, height: 34)
                    .background(.black.opacity(0.8), in: .circle)
                    .padding(10)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(proof.pictureLabel)
            .accessibilityAddTraits(.isImage)
            .accessibilityHidden(loader.image == nil)
    }
}

/// "In Cairn" and its number, on one line.
private struct CountRow: View {
    let name: String
    let count: String
    let tint: Color

    var body: some View {
        HStack {
            Text(name).font(.headline)
            Spacer(minLength: 8)
            Text(count).font(.headline.monospacedDigit()).foregroundStyle(tint)
        }
        .accessibilityElement(children: .combine)
    }
}
