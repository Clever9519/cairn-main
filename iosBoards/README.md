# iPhone board app (throwaway, never shipped)

P33.8: the screens drawn in SwiftUI to make the design boards (`docs/design/ios/BOARDS.md`). **Not the app.** Photos are
drawn or come from Android's onboarding pictures, any PIN opens it, and it holds no vault, no key and no file. It does
not use the shared Kotlin code. It started as the look prototype of branch `spike/ios-screens` (approved 2026-12-14).

`build.sh` (on a Mac) compiles `Sources/` together with the app's design foundation, `../iosApp/Cairn/Design`, without
an Xcode project. `shots.sh main` and `shots.sh duo` take the pictures; `sheets.swift` joins them. Codemagic's
"iOS boards" workflow runs all of it. Start arguments are in `Sources/Model.swift`.
