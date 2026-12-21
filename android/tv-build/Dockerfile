# SPDX-License-Identifier: GPL-3.0-or-later
ARG BASE_IMAGE=public.ecr.aws/ubuntu/ubuntu:24.04
FROM ${BASE_IMAGE}

RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    advancecomp autoconf automake bison build-essential byacc ca-certificates ccache cmake curl \
    file flex gettext git glslang-tools imagemagick libelf-dev libjpeg-turbo-progs libogg-dev \
    ninja-build openjdk-17-jdk optipng pkg-config pngquant python3 python3-mako \
    python3-packaging python3-venv python3-yaml rsync unzip util-linux vorbis-tools xz-utils yasm zstd \
    && rm -rf /var/lib/apt/lists/*

# Mesa in the 1.5 dependency archive requires Meson >= 1.4.
RUN python3 -m venv --system-site-packages /opt/meson \
    && printf '%s\n' 'meson==1.7.2 --hash=sha256:82c6818dc81743c96de3a458f06175776ebfde4081195ea31ea6971838f25e38' > /tmp/meson.txt \
    && /opt/meson/bin/pip install --no-cache-dir --require-hashes --no-deps --only-binary=:all: -r /tmp/meson.txt \
    && rm /tmp/meson.txt

ENV ANDROID_HOME=/opt/android-sdk \
    GRADLE_USER_HOME=/cache/gradle \
    ANDROID_USER_HOME=/cache/gradle/android-user \
    NATIVE_CACHE_DIR=/cache/native \
    STK_GRADLE=/opt/gradle-8.9/bin/gradle
ENV PATH="/opt/meson/bin:/opt/gradle-8.9/bin:/opt/android-sdk/cmdline-tools/12.0/bin:/opt/android-sdk/platform-tools:$PATH"

RUN curl --fail --location --silent --show-error --retry 2 --connect-timeout 15 --max-time 1200 \
      https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -o /tmp/sdk-tools.zip \
    && echo '2d2d50857e4eb553af5a6dc3ad507a17adf43d115264b1afc116f95c92e5e258  /tmp/sdk-tools.zip' | sha256sum -c - \
    && unzip -q /tmp/sdk-tools.zip -d /tmp/sdk-tools \
    && mkdir -p "$ANDROID_HOME/cmdline-tools" \
    && mv /tmp/sdk-tools/cmdline-tools "$ANDROID_HOME/cmdline-tools/12.0" \
    && (yes | sdkmanager --sdk_root="$ANDROID_HOME" --licenses) > /dev/null \
    && sdkmanager --sdk_root="$ANDROID_HOME" 'platforms;android-35' 'build-tools;35.0.0' 'ndk;28.1.13356709' \
    && rm -rf /tmp/sdk-tools /tmp/sdk-tools.zip

RUN curl --fail --location --silent --show-error --retry 2 --connect-timeout 15 --max-time 1200 \
      https://services.gradle.org/distributions/gradle-8.9-bin.zip -o /tmp/gradle.zip \
    && echo 'd725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab  /tmp/gradle.zip' | sha256sum -c - \
    && unzip -q /tmp/gradle.zip -d /opt \
    && rm /tmp/gradle.zip \
    && install -d -m 1777 /cache/gradle /cache/native \
    && touch /cache/gradle/.volume-init /cache/native/.volume-init

WORKDIR /src
