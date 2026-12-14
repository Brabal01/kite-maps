#!/bin/bash
# Builds Kite's shared app (android/shared, the same code as on Android) for the iPhone project:
#   Frameworks/KiteShared.xcframework        the app itself
#   Frameworks/res/compose-resources         its fonts, pictures and the map's texts
# Usage: .github/ios/shared-app.sh release   (iPhone and simulator, optimised: for Kite.ipa)
#        .github/ios/shared-app.sh sim       (simulator only, quicker: for screenshots)
#        .github/ios/shared-app.sh device    (iPhone device only, optimised: for the Fast IPA)
set -euo pipefail
MODE=${1:-release}
if [ "$MODE" != "release" ] && [ "$MODE" != "sim" ] && [ "$MODE" != "device" ]; then
  echo "usage: $0 [release|sim|device]" >&2
  exit 2
fi
cd "$(dirname "$0")/../.."
ROOT=$PWD
rm -rf Frameworks && mkdir -p Frameworks
cd android
if [ "$MODE" = "sim" ]; then
  ./gradlew --no-daemon -PnoAndroid :shared:linkDebugFrameworkIosSimulatorArm64
  xcodebuild -create-xcframework \
    -framework shared/build/bin/iosSimulatorArm64/debugFramework/KiteShared.framework \
    -output "$ROOT/Frameworks/KiteShared.xcframework"
  PLATFORM=iphonesimulator
elif [ "$MODE" = "device" ]; then
  ./gradlew --no-daemon -PnoAndroid \
    -Dorg.gradle.jvmargs=-Xmx8g -Dkotlin.daemon.jvmargs=-Xmx8g -Pkotlin.native.jvmArgs=-Xmx8g \
    :shared:linkReleaseFrameworkIosArm64
  xcodebuild -create-xcframework \
    -framework shared/build/bin/iosArm64/releaseFramework/KiteShared.framework \
    -output "$ROOT/Frameworks/KiteShared.xcframework"
  PLATFORM=iphoneos
else
  ./gradlew --no-daemon -PnoAndroid \
    -Dorg.gradle.jvmargs=-Xmx8g -Dkotlin.daemon.jvmargs=-Xmx8g -Pkotlin.native.jvmArgs=-Xmx8g \
    :shared:assembleKiteSharedReleaseXCFramework
  cp -R shared/build/XCFrameworks/release/KiteShared.xcframework "$ROOT/Frameworks/"
  PLATFORM=iphoneos
fi
PLATFORM_NAME=$PLATFORM ARCHS=arm64 BUILT_PRODUCTS_DIR="$ROOT/Frameworks" UNLOCALIZED_RESOURCES_FOLDER_PATH=res \
  ./gradlew --no-daemon -PnoAndroid :shared:syncComposeResourcesForIos
ls "$ROOT/Frameworks" "$ROOT/Frameworks/res/compose-resources/composeResources"
# The Kotlin compiler's helper keeps running (and holding gigabytes) for hours after the build;
# on the Mac runners that starves the iPhone simulator used for the screenshots. Stop it.
pkill -f KotlinCompileDaemon || true
