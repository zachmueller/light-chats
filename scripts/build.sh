#!/usr/bin/env bash
# Builds the tool the way Light's Tool Library builder does: inside a checkout
# of the official Light SDK at this repo's `sdkVersion`, with `tool/` staged
# into the SDK's `tool/` module (see light-sdk/builder/bin/build-apk.sh).
#
#   scripts/build.sh                          # :tool:assembleDebug
#   scripts/build.sh :tool:testDebugUnitTest  # unit tests
#   scripts/build.sh :tool:assembleRelease    # R8 release build
#
# The SDK workspace lives in build/sdk-workspace (gitignored). It's cloned from
# $LIGHT_SDK_SRC (default: ../light-sdk if present, else the GitHub repo) at tag
# v<sdkVersion>, and re-cloned when sdkVersion changes. `tool/` is re-synced on
# every run (build outputs stay in the workspace: build/sdk-workspace/tool/build).
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORKSPACE="$ROOT/build/sdk-workspace"

SDK_VERSION="$(sed -n 's/^sdkVersion=//p' "$ROOT/gradle.properties")"
[[ -n "$SDK_VERSION" ]] || { echo "sdkVersion missing from gradle.properties" >&2; exit 1; }
SDK_TAG="v$SDK_VERSION"

if [[ -z "${LIGHT_SDK_SRC:-}" ]]; then
    if [[ -d "$ROOT/../light-sdk/.git" ]]; then
        LIGHT_SDK_SRC="file://$(cd "$ROOT/../light-sdk" && pwd)"
    else
        LIGHT_SDK_SRC="https://github.com/lightphone/light-sdk.git"
    fi
fi

current_tag() { git -C "$WORKSPACE" describe --tags --exact-match 2>/dev/null || true; }

if [[ ! -d "$WORKSPACE/.git" || "$(current_tag)" != "$SDK_TAG" ]]; then
    echo ">> cloning Light SDK $SDK_TAG from $LIGHT_SDK_SRC into build/sdk-workspace"
    rm -rf "$WORKSPACE"
    mkdir -p "$(dirname "$WORKSPACE")"
    git clone --quiet --depth 1 --branch "$SDK_TAG" "$LIGHT_SDK_SRC" "$WORKSPACE"
fi

echo ">> staging tool/ into the SDK workspace"
rsync -a --delete --exclude '/build/' "$ROOT/tool/" "$WORKSPACE/tool/"

# Android SDK: $ANDROID_HOME / $ANDROID_SDK_ROOT, else this repo's
# local.properties sdk.dir, else the usual install locations.
ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$ANDROID_SDK" && -f "$ROOT/local.properties" ]]; then
    ANDROID_SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties")"
fi
if [[ -z "$ANDROID_SDK" ]]; then
    for candidate in "$HOME/Library/Android/sdk" /opt/homebrew/share/android-commandlinetools "$HOME/Android/Sdk"; do
        [[ -d "$candidate/platforms" ]] && { ANDROID_SDK="$candidate"; break; }
    done
fi
[[ -n "$ANDROID_SDK" ]] || {
    echo "Android SDK not found: set ANDROID_HOME or sdk.dir in local.properties" >&2
    exit 1
}
echo "sdk.dir=$ANDROID_SDK" > "$WORKSPACE/local.properties"

TASKS=("$@")
[[ ${#TASKS[@]} -gt 0 ]] || TASKS=(":tool:assembleDebug")

echo ">> gradle ${TASKS[*]} (SDK $SDK_TAG, toolOnly)"
cd "$WORKSPACE"
exec ./gradlew --console=plain -DlightSdk.toolOnly=true "${TASKS[@]}"
