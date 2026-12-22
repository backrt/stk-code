#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd -- "$here/../.." && pwd)
project=$(dirname -- "$repo")
image=${TV_BUILD_IMAGE:-stk-tv-kids-android:24.04}
BASE_IMAGE="${BASE_IMAGE:-public.ecr.aws/ubuntu/ubuntu:24.04}"
offline=${OFFLINE:-0}
image_build=${TV_SKIP_IMAGE_BUILD:-auto}
export ASSET_PROFILE=${ASSET_PROFILE:-full}
export RELEASE_SIGNING_MODE=${RELEASE_SIGNING_MODE:-keystore}
export APPLICATION_ID=${APPLICATION_ID:-com.backrt.kidskart}
[[ "$APPLICATION_ID" == com.backrt.kidskart ]] || { echo 'APPLICATION_ID must be com.backrt.kidskart.' >&2; exit 1; }

if [[ "${1:-}" == --dry-run ]]; then
    exec bash "$here/build-android-tv-apk.sh" "$@"
fi
[[ $# == 0 ]] || { printf 'Usage: %s [--dry-run [fixture.apk]]\n' "$0" >&2; exit 1; }
[[ "$offline" == 0 || "$offline" == 1 ]] || { echo 'OFFLINE must be 0 or 1.' >&2; exit 1; }
case "$ASSET_PROFILE" in
    full|zh-en) ;;
    *) echo 'ASSET_PROFILE must be full or zh-en.' >&2; exit 1 ;;
esac
case "$RELEASE_SIGNING_MODE" in
    keystore|debug) ;;
    *) echo 'RELEASE_SIGNING_MODE must be keystore or debug.' >&2; exit 1 ;;
esac
if [[ "$(uname -m)" == arm64 || "$(uname -m)" == aarch64 ]]; then
    echo 'Using Linux amd64 host tools in the container.'
fi

downloads=${DOWNLOAD_DIR:-$project/downloads}
dist=${OUTPUT_DIR:-$project/dist}
mkdir -p -- "$downloads" "$dist"
downloads=$(cd -- "$downloads" && pwd)
dist=$(cd -- "$dist" && pwd)

build_owner="$(id -u):$(id -g)"
container_user_home=/cache/gradle/home
container_android_home=/cache/gradle/android-user
flags=(--rm --platform linux/amd64 --user "$build_owner"
    --mount "type=bind,source=$repo,target=/src,readonly"
    --mount "type=bind,source=$downloads,target=/downloads"
    --mount "type=bind,source=$dist,target=/out"
    -e DOWNLOAD_DIR=/downloads -e OUTPUT_DIR=/out
    -e "HOME=$container_user_home" -e "ANDROID_USER_HOME=$container_android_home"
    -e "JAVA_TOOL_OPTIONS=-Duser.home=$container_user_home"
    -e ABIS -e BUILD_TYPE -e ASSETS_MODE -e ASSET_PROFILE -e RELEASE_SIGNING_MODE
    -e APPLICATION_ID -e PROJECT_VERSION
    -e PROJECT_CODE -e DEPENDENCIES_URL -e OFFLINE -e STK_BUILD_JOBS)

if [[ -n "${TV_BUILD_CACHE_DIR:-}" ]]; then
    mkdir -p "$TV_BUILD_CACHE_DIR/gradle" "$TV_BUILD_CACHE_DIR/native"
    cache=$(cd -- "$TV_BUILD_CACHE_DIR" && pwd)
    gradle_mount="type=bind,source=$cache/gradle,target=/cache/gradle"
    native_mount="type=bind,source=$cache/native,target=/cache/native"
else
    gradle_mount=type=volume,source=stk-tv-kids-gradle,target=/cache/gradle
    native_mount=type=volume,source=stk-tv-kids-native,target=/cache/native
fi
flags+=(--mount "$gradle_mount" --mount "$native_mount")
if [[ "${BUILD_TYPE:-debug}" == release && "$RELEASE_SIGNING_MODE" == keystore ]]; then
    [[ -f "${STK_KEYSTORE:-}" && -r "$STK_KEYSTORE" && -n "${STK_STOREPASS:-}" && -n "${STK_ALIAS:-}" ]] ||
        { echo 'Keystore-signed release requires a readable STK_KEYSTORE, STK_STOREPASS and STK_ALIAS.' >&2; exit 1; }
    key_dir=$(cd -- "$(dirname -- "$STK_KEYSTORE")" && pwd)
    flags+=(--mount "type=bind,source=$key_dir/$(basename -- "$STK_KEYSTORE"),target=/run/stk-keystore,readonly"
            -e STK_KEYSTORE=/run/stk-keystore -e STK_STOREPASS -e STK_ALIAS -e STK_KEYPASS)
fi

if [[ "$offline" == 1 || "$image_build" == 1 ]]; then
    # Let docker run check the image for the requested platform in the active context.
    flags+=(--pull never)
    [[ "$offline" == 0 ]] || flags+=(--network none)
    printf 'Using cached Docker image: %s\n' "$image"
elif [[ "$image_build" == 0 ]]; then
    docker build --platform linux/amd64 --build-arg "BASE_IMAGE=${BASE_IMAGE}" --tag "$image" "$here"
elif [[ "$image_build" == auto ]]; then
    if inspect_error=$(LC_ALL=C docker image inspect "$image" 2>&1 >/dev/null); then
        printf 'Reusing Docker image: %s\n' "$image"
    elif [[ "$inspect_error" == *"No such image: "* ]]; then
        docker build --platform linux/amd64 --build-arg "BASE_IMAGE=${BASE_IMAGE}" --tag "$image" "$here"
    else
        printf '%s\n' "$inspect_error" >&2
        exit 1
    fi
fi

# Repair these two directories on existing volumes before running as the host UID.
if ! docker run --rm --platform linux/amd64 --user 0:0 --network none --pull never \
    --mount "$gradle_mount" "$image" bash -euc '
        owner=$1
        shift
        for directory; do
            if [[ -L "$directory" ]]; then
                printf "Refusing to repair a symlink: %s\n" "$directory" >&2
                exit 1
            fi
        done
        mkdir -p -- "$@"
        chown -R -- "$owner" "$@"
        chmod -R u+rwX -- "$@"
    ' bash "$build_owner" "$container_android_home" "$container_user_home"; then
    context=$(docker context show 2>/dev/null || printf 'unknown')
    printf 'Docker cache setup failed for %s in context %s.\n' "$image" "$context" >&2
    exit 1
fi

exec docker run "${flags[@]}" "$image" bash /src/android/tv-build/build-android-tv-apk.sh
