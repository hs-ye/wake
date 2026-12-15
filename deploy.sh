#!/usr/bin/env bash
# Build, install and launch on the connected device.
#   ./deploy.sh                 build + install + start
#   ./deploy.sh --build-only    just produce the APK
# Override JAVA_HOME / ANDROID_HOME to use your own toolchain; the defaults
# match the machine this was developed on.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/opt/android-sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
GRADLE="${GRADLE:-./gradlew}"
ADB="${ADB:-$ANDROID_HOME/platform-tools/adb}"

"$GRADLE" --console=plain assembleDebug
APK="app/build/outputs/apk/debug/app-debug.apk"
echo "APK: $APK ($(stat -c %s "$APK") bytes)"

[ "${1:-}" = "--build-only" ] && exit 0

if ! "$ADB" devices | grep -qE '\sdevice$'; then
    echo "no device. Reconnect with: $ADB connect <phone-ip>:<wireless-debugging-port>" >&2
    exit 1
fi

"$ADB" install -r "$APK"
# keeps the link from dropping while we poke at it
"$ADB" shell svc power stayon true || true
"$ADB" shell am start -n au.yehan.wolctl/.MainActivity
echo "launched"
