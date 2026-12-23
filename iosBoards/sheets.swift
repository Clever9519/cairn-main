// P33.8 boards: joins the pictures in out/ into a few sheets, out/boards/*.jpg, each picture with its name under it,
// so that a handful of files carries every board. Run on a Mac: xcrun --sdk macosx swift -swift-version 5 sheets.swift out
import CoreGraphics
import CoreText
import Foundation
import ImageIO
import UniformTypeIdentifiers

let dir = URL(fileURLWithPath: CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "out")
let target = dir.appendingPathComponent("boards")
try? FileManager.default.createDirectory(at: target, withIntermediateDirectories: true)
let names = ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? [])
    .filter { $0.hasSuffix(".png") }.map { String($0.dropLast(4)) }.sorted()

func load(_ name: String) -> CGImage? {
    guard let source = CGImageSourceCreateWithURL(dir.appendingPathComponent(name + ".png") as CFURL, nil) else { return nil }
    return CGImageSourceCreateImageAtIndex(source, 0, nil)
}

/// A picture of a display that is switched off comes back black.
func isBlank(_ image: CGImage) -> Bool {
    guard let c = CGContext(data: nil, width: 16, height: 16, bitsPerComponent: 8, bytesPerRow: 64,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
    c.draw(image, in: CGRect(x: 0, y: 0, width: 16, height: 16))
    guard let data = c.data else { return false }
    let pixels = data.bindMemory(to: UInt8.self, capacity: 16 * 16 * 4)
    return (0..<(16 * 16 * 4)).allSatisfy { $0 % 4 == 3 || pixels[$0] < 6 }
}

func sheet(_ file: String, _ wanted: [String]) {
    let pictures: [(String, CGImage)] = wanted.compactMap { name -> (String, CGImage)? in
        guard let image = load(name), !isBlank(image) else { return nil }
        return (name, image)
    }
    guard !pictures.isEmpty else { print("SHEET \(file): no pictures"); return }
    let height = 1100.0, gap = 36.0, caption = 64.0, perRow = 6
    let rows = stride(from: 0, to: pictures.count, by: perRow).map { Array(pictures[$0..<min($0 + perRow, pictures.count)]) }
    func width(_ image: CGImage) -> Double { height * Double(image.width) / Double(image.height) }
    let rowWidths = rows.map { $0.reduce(gap) { $0 + width($1.1) + gap } }
    let w = Int(rowWidths.max() ?? 0), h = Int(Double(rows.count) * (height + caption + gap) + gap)
    guard let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return }
    c.setFillColor(CGColor(red: 0.53, green: 0.51, blue: 0.49, alpha: 1))
    c.fill(CGRect(x: 0, y: 0, width: w, height: h))
    let font = CTFontCreateWithName("Helvetica-Bold" as CFString, 34, nil)
    for (r, row) in rows.enumerated() {
        var x = gap
        let top = Double(h) - gap - Double(r) * (height + caption + gap)
        for (name, image) in row {
            let iw = width(image)
            c.draw(image, in: CGRect(x: x, y: top - height, width: iw, height: height))
            let text = NSAttributedString(string: name, attributes: [
                NSAttributedString.Key(kCTFontAttributeName as String): font,
                NSAttributedString.Key(kCTForegroundColorAttributeName as String): CGColor(gray: 1, alpha: 1),
            ])
            c.textPosition = CGPoint(x: x + 6, y: top - height - 44)
            CTLineDraw(CTLineCreateWithAttributedString(text as CFAttributedString), c)
            x += iw + gap
        }
    }
    guard let image = c.makeImage(),
          let out = CGImageDestinationCreateWithURL(target.appendingPathComponent(file + ".jpg") as CFURL, UTType.jpeg.identifier as CFString, 1, nil)
    else { return }
    CGImageDestinationAddImage(out, image, [kCGImageDestinationLossyCompressionQuality: 0.86] as CFDictionary)
    print("SHEET \(file): \(pictures.count) pictures, \(w)x\(h), \(CGImageDestinationFinalize(out) ? "saved" : "NOT SAVED")")
}

for mode in ["light", "dark"] {
    sheet("1-\(mode)-unlock-photos-viewer", ["unlock", "typing", "photos", "select", "viewer", "info"].map { "\(mode)-\($0)" })
    sheet("2-\(mode)-files-vault-backup-pro", ["files", "vault", "backup", "pro"].map { "\(mode)-\($0)" })
}
sheet("3-camera", ["camera", "camera-recording", "camera-settings", "small-camera"])
sheet("4-iphone-duo", names.filter { $0.hasPrefix("duo-") })
sheet("5-large-text", names.filter { $0.hasPrefix("large-text-") })
sheet("6-reduce-transparency-motion-contrast", names.filter { $0.hasPrefix("reduced-") })
sheet("7-iphone-12-size", names.filter { $0.hasPrefix("small-") })
