import SwiftUI
import UIKit

// The board app's pictures. Colours, the cat and the buttons come from the app's own foundation
// (iosApp/Cairn/Design), compiled in by build.sh.

/// Made-up photos, drawn by code: a sky, a sun or moon, and hills, sea, a city or trees. No real picture is used.
@MainActor
enum MadeUp {
    private static var made: [String: UIImage] = [:]

    static func image(_ id: Int, large: Bool = false) -> UIImage {
        if Start.realPhotos, id % 2 == 1, let real = Real.image(id / 2) { return real }
        let key = "\(id)-\(large)"
        if let image = made[key] { return image }
        let size = large ? CGSize(width: 900, height: 1200) : CGSize(width: 300, height: 400)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: size, format: format).image { draw(id, $0.cgContext, size) }
        made[key] = image
        return image
    }

    private static func hsb(_ h: Double, _ s: Double, _ b: Double) -> UIColor {
        UIColor(hue: h.truncatingRemainder(dividingBy: 1), saturation: s, brightness: b, alpha: 1)
    }

    private static func draw(_ id: Int, _ c: CGContext, _ size: CGSize) {
        var seed = UInt64(id + 1) &* 0x9E37_79B9_7F4A_7C15
        func random() -> Double {
            seed ^= seed << 13; seed ^= seed >> 7; seed ^= seed << 17
            return Double(seed % 10_000) / 10_000
        }
        let w = size.width, h = size.height
        // Top of the sky, its horizon, and the land: dusk, day, dawn, night, overcast.
        let skies: [(UIColor, UIColor, Double)] = [
            (hsb(0.72, 0.55, 0.42), hsb(0.07, 0.65, 0.98), 0.75),
            (hsb(0.57, 0.62, 0.80), hsb(0.54, 0.20, 0.96), 0.36),
            (hsb(0.93, 0.32, 0.86), hsb(0.12, 0.36, 0.99), 0.55),
            (hsb(0.64, 0.75, 0.16), hsb(0.60, 0.55, 0.44), 0.62),
            (hsb(0.56, 0.14, 0.70), hsb(0.10, 0.08, 0.90), 0.42),
        ]
        let (top, bottom, land) = skies[(id * 3 + id / 5) % skies.count]
        let sky = CGGradient(colorsSpace: nil, colors: [top.cgColor, bottom.cgColor] as CFArray, locations: [0, 0.72])!
        c.drawLinearGradient(sky, start: .zero, end: CGPoint(x: 0, y: h), options: .drawsAfterEndLocation)
        let sunR = w * (0.06 + random() * 0.07)
        let sun = CGPoint(x: w * (0.2 + random() * 0.6), y: h * (0.18 + random() * 0.28))
        c.setFillColor(UIColor(white: 1, alpha: 0.16).cgColor)
        c.fillEllipse(in: CGRect(x: sun.x - sunR * 2, y: sun.y - sunR * 2, width: sunR * 4, height: sunR * 4))
        c.setFillColor(UIColor(red: 1, green: 0.96, blue: 0.84, alpha: 0.95).cgColor)
        c.fillEllipse(in: CGRect(x: sun.x - sunR, y: sun.y - sunR, width: sunR * 2, height: sunR * 2))

        switch id % 4 {
        case 1: // Sea
            c.setFillColor(hsb(0.55, 0.55, 0.42).cgColor)
            c.fill(CGRect(x: 0, y: h * 0.58, width: w, height: h * 0.42))
            for i in 0..<26 {
                let y = h * (0.60 + 0.38 * Double(i) / 26)
                let half = w * (0.04 + random() * 0.16)
                c.setFillColor(UIColor(white: 1, alpha: 0.10 + random() * 0.22).cgColor)
                c.fill(CGRect(x: sun.x - half + w * (random() - 0.5) * 0.2, y: y, width: half * 2, height: h * 0.005))
            }
        case 2: // City
            for layer in 0..<2 {
                var x = 0.0
                while x < w {
                    let bw = w * (0.08 + random() * 0.10), bh = h * (0.18 + random() * 0.30) * (layer == 0 ? 1.25 : 0.9)
                    c.setFillColor(hsb(land + 0.04, 0.35, layer == 0 ? 0.40 : 0.20).cgColor)
                    c.fill(CGRect(x: x, y: h - bh, width: bw - 1, height: bh))
                    if layer == 1 {
                        for wy in stride(from: h - bh + h * 0.02, to: h, by: h * 0.035) {
                            for wx in stride(from: x + bw * 0.18, to: x + bw * 0.8, by: bw * 0.26) where random() > 0.45 {
                                c.setFillColor(UIColor(red: 1, green: 0.85, blue: 0.5, alpha: 0.85).cgColor)
                                c.fill(CGRect(x: wx, y: wy, width: bw * 0.12, height: h * 0.012))
                            }
                        }
                    }
                    x += bw
                }
            }
        default: // Hills, with trees on every other one
            for layer in 0..<4 {
                let base = h * (0.56 + 0.11 * Double(layer)), phase = random() * 6.3, bend = 1.2 + random() * 1.8
                func ridge(_ x: Double) -> Double { base + sin(x / w * bend * 3.14 + phase) * h * 0.055 }
                c.setFillColor(hsb(land, 0.30 + 0.10 * Double(layer), 0.62 - 0.14 * Double(layer)).cgColor)
                c.move(to: CGPoint(x: 0, y: h))
                for x in stride(from: 0, through: w, by: 4) { c.addLine(to: CGPoint(x: x, y: ridge(x))) }
                c.addLine(to: CGPoint(x: w, y: h))
                c.fillPath()
                if layer == 2, id % 4 == 3 {
                    for _ in 0..<14 {
                        let x = random() * w, t = h * (0.05 + random() * 0.06), y = ridge(x)
                        c.move(to: CGPoint(x: x - t * 0.28, y: y + 4))
                        c.addLine(to: CGPoint(x: x, y: y - t))
                        c.addLine(to: CGPoint(x: x + t * 0.28, y: y + 4))
                        c.fillPath()
                    }
                }
            }
        }
    }
}

/// Real photos behind the glass (P33.8): the Android onboarding pictures, copied into the bundle by build.sh. Every
/// other tile is one; photo 3, the one the viewer opens, is the largest (720 × 960).
@MainActor
enum Real {
    static let names = ["onb_beach", "onb_photo", "onb_snow", "onb_selfie", "onb_tile_0", "onb_tile_2", "onb_tile_3",
                        "onb_tile_4", "onb_tile_photo", "onb_hug", "onb_tile_1"]
    private static var made: [Int: UIImage] = [:]

    static func image(_ n: Int) -> UIImage? {
        let i = n % names.count
        if let image = made[i] { return image }
        guard let url = Bundle.main.url(forResource: names[i], withExtension: "webp"),
              let image = UIImage(contentsOfFile: url.path) else { return nil }
        made[i] = image
        return image
    }
}
