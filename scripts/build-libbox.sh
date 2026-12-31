#!/usr/bin/env bash
# Reproducible build script for Foxify Android network engine (libbox.aar)
# Engine source: sing-box 1.15.0 (Foxify fork with HTTP/2 CONNECT dynamic_bearer_token)
# License: GPL-3.0-or-later (see app/src/main/assets/notices/GPL-3.0.txt)
#
# Prerequisites:
#   - OpenJDK 17 (JAVA_HOME)
#   - Go 1.25.5+
#   - Android SDK (API 35) & Android NDK 28.0.13004108 (ANDROID_HOME, ANDROID_NDK_HOME)
#   - github.com/sagernet/gomobile/cmd/gomobile@v0.1.13
#   - github.com/sagernet/gomobile/cmd/gobind@v0.1.13
#
# Usage:
#   SING_BOX_SRC=/path/to/sing-box-source ./scripts/build-libbox.sh

set -euo pipefail

if [[ -z "${SING_BOX_SRC:-}" ]]; then
    echo "Error: set SING_BOX_SRC to the path of the Foxify sing-box-source directory." >&2
    exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_AAR="${SCRIPT_DIR}/../app/libs/libbox.aar"

mkdir -p "$(dirname "${OUT_AAR}")"

go install github.com/sagernet/gomobile/cmd/gomobile@v0.1.13
go install github.com/sagernet/gomobile/cmd/gobind@v0.1.13

pushd "${SING_BOX_SRC}" >/dev/null

gomobile bind -v \
  -o "${OUT_AAR}" \
  -target android/arm64,android/arm,android/amd64 \
  -androidapi 24 \
  -javapkg=io.nekohasekai \
  -libname=box \
  -trimpath \
  -buildvcs=false \
  -ldflags "-X github.com/sagernet/sing-box/constant.Version=1.15.0-foxify -X runtime.godebugDefault=multipathtcp=0,tlssha1=1 -checklinkname=0 -s -w -buildid=" \
  -tags "with_clash_api,with_utls,with_low_memory,badlinkname,tfogo_checklinkname0" \
  ./experimental/libbox

popd >/dev/null
echo "Built ${OUT_AAR} successfully."
