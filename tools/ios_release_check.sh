#!/bin/sh
# Stops an App Store build of the iPhone app while the cover during screen recording is off (Owner, 2026-12-30).
#
# Xcode runs it before every build of the app (iosApp/project.yml). A test build passes: Debug, the ".dev" id, not an
# archive. Everything else can reach the App Store or TestFlight and must have the switch on. Any workflow that signs or
# uploads runs it by hand first:
#   tools/ios_release_check.sh release
root=$(cd "$(dirname "$0")/.." && pwd) || exit 1
switch="$root/shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosStartup.kt"

if [ "$1" != release ] && [ "$CONFIGURATION" = Debug ] && [ "$ACTION" != install ]; then
  case "$PRODUCT_BUNDLE_IDENTIFIER" in
    *.dev) exit 0 ;;
  esac
fi

if grep -Eq '^internal const val COVER_WHILE_RECORDING(: Boolean)? = true[[:space:]]*$' "$switch"; then
  exit 0
fi
echo "error: this build could reach the App Store, but COVER_WHILE_RECORDING is off. Set it to true in $switch: the screen must be covered while it is recorded or mirrored."
exit 1
