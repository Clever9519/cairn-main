// swift-tools-version: 6.2
// P33.4: the iPhone's two key shims (VAULT_FORMAT §25.1 to §25.3), kept apart from the Kotlin framework so they can be
// tested on a simulator on their own. The Xcode app (P33.0b/P33.6) adds this package and the adapter in
// iosApp/Cairn/KeysBridge.swift. Every file under Sources/CairnKeys and Tests/CairnKeysTests is picked up by
// SwiftPM itself; nothing is listed by hand.
//
// iOS only. The tests run with `xcodebuild test` on an iPhone simulator (.github/workflows/ios-keys.yml), never as a
// Mac program, so no macOS platform is declared: the simulator-only software key (§25.2) needs
// `targetEnvironment(simulator)`, which a Mac build would not have.
import PackageDescription

let package = Package(
    name: "CairnKeys",
    platforms: [.iOS(.v26)],
    products: [
        .library(name: "CairnKeys", targets: ["CairnKeys"]),
    ],
    targets: [
        .target(name: "CairnKeys"),
        .testTarget(name: "CairnKeysTests", dependencies: ["CairnKeys"]),
    ],
    swiftLanguageModes: [.v6]
)
