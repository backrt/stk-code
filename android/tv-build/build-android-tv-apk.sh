#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd -- "$here/../.." && pwd)
project=$(dirname -- "$repo")

fail() { printf 'Android TV build: %s\n' "$*" >&2; exit 1; }

case "${ABIS:-arm64-v8a}" in
    arm64-v8a) abis=arm64-v8a ;;
    arm64-v8a,armeabi-v7a|armeabi-v7a,arm64-v8a) abis=arm64-v8a,armeabi-v7a ;;
    all) abis=arm64-v8a,armeabi-v7a,x86,x86_64 ;;
    *) fail 'ABIS must be arm64-v8a, arm64-v8a,armeabi-v7a, or all.' ;;
esac
IFS=, read -ra targets <<< "$abis"

export BUILD_TYPE=${BUILD_TYPE:-debug}
export RELEASE_SIGNING_MODE=${RELEASE_SIGNING_MODE:-keystore}
case "$RELEASE_SIGNING_MODE" in
    keystore|debug) ;;
    *) fail 'RELEASE_SIGNING_MODE must be keystore or debug.' ;;
esac
signing_suffix=
case "$BUILD_TYPE" in
    debug) default_id=org.stktvkids.game.debug ;;
    release)
        default_id=org.stktvkids.game
        if [[ "$RELEASE_SIGNING_MODE" == debug ]]; then
            default_id=org.stktvkids.game.devsigned
            signing_suffix=-devsigned
        fi ;;
    *) fail 'BUILD_TYPE must be debug or release.' ;;
esac
export APPLICATION_ID=${APPLICATION_ID:-$default_id}
[[ "$APPLICATION_ID" =~ ^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$ ]] ||
    fail 'Invalid APPLICATION_ID.'

assets_mode=${ASSETS_MODE:-official-apk}
export ASSET_PROFILE=${ASSET_PROFILE:-full}
case "$ASSET_PROFILE" in
    full|zh-en) ;;
    *) fail 'ASSET_PROFILE must be full or zh-en.' ;;
esac
release=https://github.com/supertuxkart/stk-code/releases/download/1.5
case "$assets_mode" in
    official-apk)
        asset_name=SuperTuxKart-1.5.apk
        asset_sha=e1f2f49152abfb8f3ed0ced47981e84096758bff9758563aa3b917111a2a3cbd ;;
    source-tarball)
        asset_name=SuperTuxKart-1.5-src.tar.gz
        asset_sha=33cf8841e4ff4082d80b9248014295bbbea61d14683e86dff100e3ab8f7b27cb ;;
    *) fail 'ASSETS_MODE must be official-apk or source-tarball.' ;;
esac
dep_name=dependencies-android-src.tar.xz
dep_sha=961793e4190951c7503c7f5a37efa88ea5346918c48bf8c31c57276d629dde79
dep_release=https://github.com/supertuxkart/dependencies/releases/download
export PROJECT_VERSION=${PROJECT_VERSION:-1.5}
export PROJECT_CODE=${PROJECT_CODE:-1}
[[ "$PROJECT_VERSION" =~ ^[0-9][a-zA-Z0-9._-]*$ ]] || fail 'Invalid PROJECT_VERSION.'
[[ "$PROJECT_CODE" =~ ^[1-9][0-9]{0,8}$ ]] || fail 'PROJECT_CODE must be a positive integer of at most nine digits.'
downloads=${DOWNLOAD_DIR:-$project/downloads}
dist=${OUTPUT_DIR:-$project/dist}
native=${NATIVE_CACHE_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/stk-tv-kids}
offline=${OFFLINE:-0}
[[ "$offline" == 0 || "$offline" == 1 ]] || fail 'OFFLINE must be 0 or 1.'

if [[ "${1:-}" == --dry-run ]]; then
    [[ $# -le 2 ]] || fail 'Usage: build-android-tv-apk.sh --dry-run [fixture.apk]'
    printf 'ABIS=%s BUILD_TYPE=%s ASSETS_MODE=%s ASSET_PROFILE=%s RELEASE_SIGNING_MODE=%s APPLICATION_ID=%s PROJECT_VERSION=%s\n' \
        "$abis" "$BUILD_TYPE" "$assets_mode" "$ASSET_PROFILE" "$RELEASE_SIGNING_MODE" "$APPLICATION_ID" "$PROJECT_VERSION"
    printf 'ASSET_INPUT=%s/%s\nDEPENDENCY_INPUT=%s/%s\nOUTPUT_DIR=%s\n' \
        "$downloads" "$asset_name" "$downloads" "$dep_name" "$dist"
    if [[ $# == 2 ]]; then
        [[ "$assets_mode" == official-apk ]] || fail 'A dry-run fixture must be an APK.'
        temporary=$(mktemp -d)
        trap 'rm -rf -- "$temporary"' EXIT
        python3 "$here/assets.py" extract-apk "$2" "$temporary/assets"
        python3 "$here/assets.py" overlay "$temporary/assets" "$repo" --version "$PROJECT_VERSION"
        printf 'Fixture assets and extraction index verified.\n'
    fi
    exit 0
fi
[[ $# == 0 ]] || fail 'Usage: build-android-tv-apk.sh [--dry-run [fixture.apk]]'

[[ "$(uname -s)/$(uname -m)" == Linux/x86_64 ]] || fail 'Use the Linux amd64 Docker launcher on this host.'
export STK_NDK_VERSION=28.1.13356709 STK_MIN_ANDROID_SDK=21 STK_TARGET_ANDROID_SDK=35
export BUILD_TOOLS_VER=35.0.0 STK_APK_ONLY=1 STK_GRADLE_OFFLINE=$offline
export STK_APP_NAME_RELEASE="SuperTuxKart TV Kids" STK_APP_NAME_DEBUG="SuperTuxKart TV Kids Debug"
export STK_BUILD_JOBS=${STK_BUILD_JOBS:-$(nproc)}
[[ "$STK_BUILD_JOBS" =~ ^[1-9][0-9]*$ ]] || fail 'STK_BUILD_JOBS must be positive.'
export SDK_PATH=${SDK_PATH:-${ANDROID_HOME:-}}
export NDK_PATH=${NDK_PATH:-$SDK_PATH/ndk}
[[ -d "$SDK_PATH/platforms/android-35" ]] || fail 'Install Android SDK Platform 35 or use the Docker image.'
[[ -x "$NDK_PATH/$STK_NDK_VERSION/ndk-build" ]] || fail "Missing NDK $STK_NDK_VERSION."
aapt="$SDK_PATH/build-tools/$BUILD_TOOLS_VER/aapt2"
apksigner="$SDK_PATH/build-tools/$BUILD_TOOLS_VER/apksigner"
[[ -x "$aapt" && -x "$apksigner" ]] || fail "Missing Android Build Tools $BUILD_TOOLS_VER."

if [[ "$BUILD_TYPE" == release && "$RELEASE_SIGNING_MODE" == keystore ]]; then
    [[ -f "${STK_KEYSTORE:-}" && -r "$STK_KEYSTORE" && -n "${STK_STOREPASS:-}" && -n "${STK_ALIAS:-}" ]] ||
        fail 'Keystore-signed release requires a readable STK_KEYSTORE, STK_STOREPASS and STK_ALIAS.'
    STK_KEYSTORE=$(realpath -- "$STK_KEYSTORE")
    export STK_KEYSTORE STK_STOREPASS STK_ALIAS
fi
printf 'BUILD_TYPE=%s ASSET_PROFILE=%s RELEASE_SIGNING_MODE=%s APPLICATION_ID=%s\n' \
    "$BUILD_TYPE" "$ASSET_PROFILE" "$RELEASE_SIGNING_MODE" "$APPLICATION_ID"

mkdir -p -- "$downloads" "$dist" "$native"
downloads=$(cd -- "$downloads" && pwd)
dist=$(cd -- "$dist" && pwd)
native=$(cd -- "$native" && pwd)
# A shared Docker cache can be mounted by concurrent builds.
exec 9>"$native/.build.lock"
flock -w 600 9 || fail 'The native build cache is busy.'
work=$(mktemp -d "$native/build.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT

verify_sha() { printf '%s  %s\n' "$1" "$2" | sha256sum --status -c -; }

fetch_archive() {
    local name=$1 expected=$2 candidate path partial
    shift 2
    path="$downloads/$name"
    if [[ -f "$path" ]]; then
        verify_sha "$expected" "$path" || fail "SHA-256 mismatch for $path. Replace the cached file."
        return
    fi
    [[ "$offline" == 0 ]] || fail "Missing offline input $path."
    for candidate in "$@"; do
        printf 'Downloading %s from %s\n' "$name" "$candidate"
        if curl --fail --location --silent --show-error --retry 2 --retry-max-time 120 \
            --connect-timeout 15 --max-time 1200 --output "$work/$name" "$candidate"; then
            if verify_sha "$expected" "$work/$name"; then
                partial=$(mktemp "$downloads/.$name.XXXXXXXX")
                if ! cp -- "$work/$name" "$partial" || ! mv -- "$partial" "$path"; then
                    rm -f -- "$partial"
                    fail "Could not cache $name."
                fi
                return
            fi
            printf 'Checksum mismatch for download of %s.\n' "$name" >&2
        fi
    done
    fail "Could not obtain the pinned $name. Place a verified copy in $downloads."
}

fetch_archive "$dep_name" "$dep_sha" "${DEPENDENCIES_URL:-$dep_release/1.5/$dep_name}" \
    "$dep_release/preview/$dep_name"
fetch_archive "$asset_name" "$asset_sha" "$release/$asset_name"

stage="$work/src"
mkdir -- "$stage"
git -C "$repo" ls-files -z --cached --others --exclude-standard |
    rsync -a --from0 --files-from=- "$repo/" "$stage/"
tar -xf "$downloads/$dep_name" -C "$stage/lib"

if [[ "$assets_mode" == official-apk ]]; then
    python3 "$here/assets.py" extract-apk "$downloads/$asset_name" "$stage/android/assets"
else
    python3 "$here/assets.py" extract-source "$downloads/$asset_name" "$stage/stk-assets"
    (cd -- "$stage/android"; ASSETS_PATHS=../stk-assets OUTPUT_PATH=assets ONLY_ASSETS=0 \
        KARTS=all TRACKS=all bash -e ./generate_assets.sh)
fi
python3 "$here/assets.py" overlay "$stage/android/assets" "$stage" --version "$PROJECT_VERSION"
msgfmt --check-format -o /dev/null "$stage/android/assets/data/po/zh_CN.po"

# This snapshot records the upstream submodule commits that accompany STK 1.5.
# Some of the release tarballs contain an empty nested libadrenotools submodule.
dependencies_snapshot=9d6cf4493b5784b339f574210d995b10d277f521
complete_adrenotools() {
    local nested="$stage/lib/libadrenotools/lib/linkernsbypass" revision
    local saved="$native/linkernsbypass-$dependencies_snapshot"
    [[ ! -f "$nested/CMakeLists.txt" ]] || return 0
    if [[ ! -f "$saved/CMakeLists.txt" ]]; then
        [[ "$offline" == 0 ]] || fail 'The pinned ARM64 linker dependency is absent from the offline cache.'
        git init -q "$work/deps-git"
        git -C "$work/deps-git" fetch --no-tags --depth 1 \
            https://github.com/supertuxkart/dependencies.git "$dependencies_snapshot"
        revision=$(git -C "$work/deps-git" ls-tree FETCH_HEAD src/libadrenotools | awk '$1 == "160000" {print $3}')
        [[ "$revision" =~ ^[0-9a-f]{40}$ ]] || fail 'Cannot resolve the pinned libadrenotools gitlink.'
        git init -q "$work/adreno-git"
        git -C "$work/adreno-git" remote add origin https://github.com/bylaws/libadrenotools.git
        git -C "$work/adreno-git" fetch --no-tags --depth 1 origin "$revision"
        git -C "$work/adreno-git" checkout -q --detach FETCH_HEAD
        git -C "$work/adreno-git" submodule update --init --depth 1 -- lib/linkernsbypass
        rsync -a --exclude=.git "$work/adreno-git/lib/linkernsbypass/" "$work/linkernsbypass/"
        [[ -f "$work/linkernsbypass/CMakeLists.txt" ]] || fail 'The pinned submodule has no CMake project.'
        mv -- "$work/linkernsbypass" "$saved"
    fi
    rsync -a "$saved/" "$nested/"
}

cache_key=$(
    cd -- "$stage"
    {
        printf '%s\n' "$dep_sha" "$STK_NDK_VERSION" "$dependencies_snapshot"
        sha256sum android/make_deps.sh android/tv-build/Dockerfile cmake/Toolchain-android.cmake
        find lib/libsquish -type f -print0 | sort -z | xargs -0 sha256sum
    } | sha256sum | cut -d ' ' -f1
)
export CCACHE_DIR="$native/ccache"
export CCACHE_BASEDIR="$stage"
export CCACHE_NOHASHDIR=1
export NDK_CCACHE=ccache
export CMAKE_C_COMPILER_LAUNCHER=ccache CMAKE_CXX_COMPILER_LAUNCHER=ccache
export STK_MESON_PACKAGE_CACHE="$native/meson-packages"
[[ "$offline" != 1 ]] || export STK_MESON_WRAP_MODE=nodownload
mkdir -p "$native/$cache_key" "$stage/android/mesa"
for abi in "${targets[@]}"; do
    case "$abi" in
        arm64-v8a) arch=aarch64 ;;
        armeabi-v7a) arch=armv7 ;;
        *) arch=$abi ;;
    esac
    cached="$native/$cache_key/$abi"
    if [[ -d "$cached/deps-$abi" ]]; then
        printf 'Reusing native dependencies: %s (%s)\n' "$abi" "$cache_key"
    else
        if [[ "$abi" == arm64-v8a ]]; then
            complete_adrenotools
        fi
        (cd -- "$stage/android"; COMPILE_ARCH="$arch" bash ./make_deps.sh)
        [[ -f "$stage/android/deps-$abi/shaderc/libshaderc/libshaderc_combined.a" ]] ||
            fail "Native build did not finish for $abi."
        mkdir "$work/cache-$abi"
        mv -- "$stage/android/deps-$abi" "$work/cache-$abi/"
        if [[ "$abi" == arm64-v8a ]]; then
            [[ -f "$stage/android/mesa/$abi/libvulkan_freedreno.so" ]] ||
                fail 'ARM64 Mesa build did not produce its driver.'
            mv -- "$stage/android/mesa/$abi" "$work/cache-$abi/mesa"
        fi
        mv -- "$work/cache-$abi" "$cached"
    fi
    ln -s -- "$cached/deps-$abi" "$stage/android/deps-$abi"
    if [[ "$abi" == arm64-v8a ]]; then
        # AGP packages the driver files as JNI libraries for this ABI.
        cp -a -- "$cached/mesa" "$stage/android/mesa/$abi"
    fi
done

export COMPILE_ARCH=$abis
[[ "${ABIS:-}" != all ]] || export COMPILE_ARCH=all
(cd -- "$stage/android"; bash ./make.sh)
shopt -s nullglob
apks=("$stage/android/build/outputs/apk/$BUILD_TYPE/"*.apk)
(( ${#apks[@]} == 1 )) || fail "Expected one $BUILD_TYPE APK."
apk=${apks[0]}
python3 "$here/assets.py" verify-apk "$apk" "$stage" --version "$PROJECT_VERSION" --abis "$abis" \
    --staged-assets "$stage/android/assets" --aapt2 "$aapt"
"$aapt" dump badging "$apk" > "$work/badging.txt"
grep -Eq "^leanback-launchable-activity: .*banner='[^']+'" "$work/badging.txt" ||
    fail 'Leanback launcher or its activity banner is missing.'
grep -Fq "package: name='$APPLICATION_ID'" "$work/badging.txt" || fail 'Packaged application ID differs.'
"$apksigner" verify "$apk"

filename="SuperTuxKart-TV-Kids-$PROJECT_VERSION-${abis//,/_}-$ASSET_PROFILE-$BUILD_TYPE$signing_suffix.apk"
cp -- "$apk" "$dist/$filename"
(cd -- "$dist"; sha256sum -- "$filename" > SHA256SUMS.txt)
printf 'Verified APK: %s/%s\n' "$dist" "$filename"
