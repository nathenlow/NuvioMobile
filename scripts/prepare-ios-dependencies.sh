#!/usr/bin/env bash

set -euo pipefail

repository_root="$(cd "$(dirname "$0")/.." && pwd -P)"
engine_version=0.1.9
engine_checksum=6162664b17c04c427324c6a7e8bc988b1394f2bc6d0e65218f2f04d69877bb26
engine_root="${NUVIO_ENGINE_ROOT:-${repository_root}/../nuvio-engine}"
engine_framework="${engine_root}/platform/apple/NuvioEngine.xcframework"

if [[ ! -f "${repository_root}/MPVKit/Package.swift" ]]; then
    git -C "${repository_root}" submodule update --init --depth 1 MPVKit
fi

# The Usenet engine as a static library (iOS apps cannot start its Android sidecar process).
usenet_engine_tag=usenet-ios-cbd2eff07c6471de
usenet_engine_checksum=95110b24042b505b1a6fd5c3d228c584d5755eccffdf5a8ca4726358a4e78ad7
usenet_engine_repository="${NUVIO_USENET_ENGINE_REPOSITORY:-NuvioMedia/nuvio-usenet-engine}"
usenet_framework="${repository_root}/../nuvio-usenet-engine/build/ios/NuvioUsenet.xcframework"

# The copies next to the checkout are shared by its worktrees and can be from an older release than this one
# needs, so each has a stamp with its checksum. One without a stamp is replaced too.
is_current() {
    local framework="$1" checksum="$2"
    [[ -f "${framework}/Info.plist" && "$(cat "${framework}.checksum" 2>/dev/null)" == "${checksum}" ]]
}

install_framework() {
    local source="$1" framework="$2" checksum="$3"
    mkdir -p "$(dirname "${framework}")"
    if [[ -e "${framework}" ]]; then
        local previous
        previous="${framework}.previous-$(date +%Y%m%d%H%M%S)"
        mv "${framework}" "${previous}"
        echo "Kept the previous copy at ${previous}"
    fi
    ditto "${source}" "${framework}"
    printf '%s\n' "${checksum}" > "${framework}.checksum"
}

prepare_usenet_engine() {
    if is_current "${usenet_framework}" "${usenet_engine_checksum}"; then
        return 0
    fi
    local temporary
    temporary="$(mktemp -d "${TMPDIR:-/tmp}/nuvio-usenet-engine.XXXXXX")"
    local archive="${temporary}/NuvioUsenet.xcframework.zip"
    curl --fail --location --retry 5 --retry-all-errors --silent --show-error         --output "${archive}"         "https://github.com/${usenet_engine_repository}/releases/download/${usenet_engine_tag}/NuvioUsenet.xcframework.zip"
    if [[ "$(shasum -a 256 "${archive}" | awk '{print $1}')" != "${usenet_engine_checksum}" ]]; then
        echo "Usenet engine Apple package checksum mismatch." >&2
        rm -rf "${temporary}"
        return 1
    fi
    unzip -q "${archive}" -d "${temporary}/extracted"
    if [[ ! -f "${temporary}/extracted/NuvioUsenet.xcframework/ios-arm64/libnuvio_usenet.a" ]]; then
        echo "Usenet engine Apple package does not contain the iOS arm64 library." >&2
        rm -rf "${temporary}"
        return 1
    fi
    install_framework "${temporary}/extracted/NuvioUsenet.xcframework" "${usenet_framework}" "${usenet_engine_checksum}"
    rm -rf "${temporary}"
}

prepare_usenet_engine

# Set NUVIO_ENGINE_ROOT to use an engine that was built locally.
if [[ -n "${NUVIO_ENGINE_ROOT:-}" && -f "${engine_framework}/Info.plist" ]] ||
    is_current "${engine_framework}" "${engine_checksum}"; then
    exit 0
fi

temporary_directory="$(mktemp -d "${TMPDIR:-/tmp}/nuvio-ios-dependencies.XXXXXX")"
trap 'rm -rf "${temporary_directory}"' EXIT

archive="${temporary_directory}/nuvio-engine-apple-${engine_version}.zip"
curl --fail --location --retry 5 --retry-all-errors --silent --show-error \
    --output "${archive}" \
    "https://github.com/NuvioMedia/nuvio-engine/releases/download/v${engine_version}/nuvio-engine-apple-${engine_version}.zip"

actual_checksum="$(shasum -a 256 "${archive}" | awk '{print $1}')"
if [[ "${actual_checksum}" != "${engine_checksum}" ]]; then
    echo "Nuvio Engine Apple package checksum mismatch." >&2
    exit 1
fi

extraction_root="${temporary_directory}/extracted"
mkdir -p "${extraction_root}"
unzip -q "${archive}" -d "${extraction_root}"
source_framework="$(find "${extraction_root}" -type d -name NuvioEngine.xcframework -print -quit)"
if [[ -z "${source_framework}" || ! -f "${source_framework}/Info.plist" ]]; then
    echo "Nuvio Engine Apple package does not contain NuvioEngine.xcframework." >&2
    exit 1
fi
if [[ ! -f "${source_framework}/ios-arm64/libCNuvioEngine.a" ]]; then
    echo "Nuvio Engine Apple package does not contain the iOS arm64 library." >&2
    exit 1
fi

install_framework "${source_framework}" "${engine_framework}" "${engine_checksum}"
