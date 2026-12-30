import Shared
import SwiftUI
import UIKit

/*
 * Screen 21, the text in a photo (Android's "Text"): a small button at the bottom right of a photo whose words were
 * read on Android opens the photo with the lines marked, over the lines in a list (beside them where the screen is
 * wide). A tap on a mark or a row copies that line; Copy All copies them all. The words are Kotlin's and live only
 * while this is open.
 */

@MainActor
@Observable
final class PhotoTextBox: Identifiable {
    let page: IosPhotoText
    let image: UIImage
    let watch: KotlinWatch

    init(_ page: IosPhotoText, image: UIImage) {
        self.page = page
        self.image = image
        watch = KotlinWatch { page.watched() }
    }

    func close() {
        watch.close()
        page.close()
    }
}

struct PhotoTextView: View {
    let box: PhotoTextBox
    @Environment(\.dismiss) private var dismiss
    @State private var zoom: CGFloat = 1

    var body: some View {
        let _ = box.watch.tick
        let page = box.page
        NavigationStack {
            GeometryReader { space in
                // SwiftUI keeps this closure and does not run it again for a change in Kotlin.
                Watched(box.watch) {
                    let wide = space.size.width > space.size.height
                    let layout = wide ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: 0))
                    layout {
                        photo(page)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        lines(page)
                            .frame(maxWidth: wide ? space.size.width / 2 : .infinity)
                            .frame(maxHeight: wide ? .infinity : space.size.height / 2)
                    }
                }
            }
            .background(Color.black.ignoresSafeArea())
            .navigationTitle(page.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close Text", systemImage: "xmark") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(page.allName) { page.tapAll() }
                        .disabled(page.lines.isEmpty)
                }
            }
            .overlay(alignment: .bottom) {
                if let notice = page.notice {
                    Text(notice)
                        .font(.subheadline)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .glassEffect(.regular, in: Capsule())
                        .padding(16)
                        .task(id: notice) {
                            UIAccessibility.post(notification: .announcement, argument: notice)
                            try? await Task.sleep(for: .seconds(3))
                            if !Task.isCancelled { page.dismissNotice() }
                        }
                }
            }
        }
        .environment(\.colorScheme, .dark)
        .onDisappear { box.close() }
    }

    private func photo(_ page: IosPhotoText) -> some View {
        GeometryReader { space in
            Watched(box.watch) {
                let image = box.image
                if image.size.width > 0, image.size.height > 0 {
                    let scale = min(space.size.width / image.size.width, space.size.height / image.size.height)
                    let shown = CGSize(width: image.size.width * scale, height: image.size.height * scale)
                    ZStack {
                        Image(uiImage: image)
                            .resizable()
                            .privacySensitive()
                            .accessibilityLabel("Photo")
                        ForEach(page.lines, id: \.index) { line in
                            let mark = PhotoLineMark(corners: line.corners.map { $0.doubleValue })
                            mark
                                .fill(Palette.emberFill.opacity(line.index == page.copied ? 0.55 : 0.32))
                                .contentShape(mark)
                                .onTapGesture { page.tapLine(index: line.index) }
                                // The list below says and copies every line.
                                .accessibilityHidden(true)
                        }
                    }
                    .frame(width: shown.width, height: shown.height)
                    .modifier(Zoomed())
                    .frame(width: space.size.width, height: space.size.height)
                }
            }
        }
        .modifier(PinchZoom(zoom: $zoom))
    }

    private func lines(_ page: IosPhotoText) -> some View {
        List {
            Watched(box.watch) {
                if page.loading {
                    ProgressView()
                }
                if page.failed {
                    Text(page.failedText)
                }
                ForEach(page.lines, id: \.index) { line in
                    Button {
                        page.tapLine(index: line.index)
                    } label: {
                        HStack(spacing: 12) {
                            Text(line.text)
                                .foregroundStyle(Color.primary)
                                .privacySensitive()
                            Spacer(minLength: 0)
                            Image(systemName: "doc.on.doc")
                                .foregroundStyle(line.index == page.copied ? Palette.ember : Color.secondary)
                                .accessibilityHidden(true)
                        }
                    }
                    .accessibilityHint("Copy")
                }
            }
        }
    }
}

/// One line's four corners, given in fractions of the photo.
private struct PhotoLineMark: Shape {
    let corners: [Double]

    func path(in rect: CGRect) -> Path {
        var path = Path()
        guard corners.count == 8 else { return path }
        for i in 0..<4 {
            let across: CGFloat = CGFloat(corners[i * 2])
            let down: CGFloat = CGFloat(corners[i * 2 + 1])
            let point = CGPoint(x: rect.minX + across * rect.width, y: rect.minY + down * rect.height)
            if i == 0 { path.move(to: point) } else { path.addLine(to: point) }
        }
        path.closeSubpath()
        return path
    }
}
