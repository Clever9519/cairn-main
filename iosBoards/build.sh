#!/bin/bash
# Builds the board app for the simulator, with the app's own design foundation (iosApp/Cairn/Design) compiled in, so
# the boards show the colours, buttons and cat the app will use. Run on a Mac, from any folder. No Xcode project.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build && mkdir -p build/Cairn.app
cp Info.plist build/Cairn.app/
# Real photos behind the glass: the Android onboarding pictures (iOS reads WebP).
for name in beach photo snow selfie tile_0 tile_1 tile_2 tile_3 tile_4 tile_photo hug; do
  cp "../shared/src/androidMain/res/drawable-nodpi/onb_$name.webp" build/Cairn.app/
done
xcrun --sdk iphonesimulator swiftc -swift-version 5 -parse-as-library -O -module-name Cairn \
  -target arm64-apple-ios26.0-simulator Sources/*.swift ../iosApp/Cairn/Design/*.swift -o build/Cairn.app/Cairn
codesign --force --sign - build/Cairn.app
