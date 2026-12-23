#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
subcommand=${1:?expected build, run or test}
shift
./scripts/prepare-vlc.sh macos >/dev/null
TRAME_CORE_LIB_DIR=$(./scripts/build-core.sh "${TRAME_CORE_ARCH:-$(uname -m)}")
export TRAME_CORE_LIB_DIR
# SwiftPM does not track changes to an externally built static archive.
digest=$(shasum -a 256 "$TRAME_CORE_LIB_DIR/libtrame_core.a")
extra_args=()
if [[ "$subcommand" == "test" ]] && [[ "$(xcode-select -p 2>/dev/null || true)" == "/Library/Developer/CommandLineTools" ]] && [[ -d "/Library/Developer/CommandLineTools/Library/Developer/Frameworks/Testing.framework" ]]; then
  extra_args=(
    --build-system native
    -Xswiftc -F -Xswiftc /Library/Developer/CommandLineTools/Library/Developer/Frameworks
    -Xswiftc -plugin-path -Xswiftc /Library/Developer/CommandLineTools/usr/lib/swift/host/plugins/testing
    -Xlinker -F -Xlinker /Library/Developer/CommandLineTools/Library/Developer/Frameworks
    -Xlinker -rpath -Xlinker /Library/Developer/CommandLineTools/Library/Developer/Frameworks
  )
fi
exec swift "$subcommand" ${extra_args[@]+"${extra_args[@]}"} -Xswiftc "-DTRAME_CORE_${digest%% *}" "$@"
