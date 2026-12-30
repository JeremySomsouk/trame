#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -d "$HOME/.cargo/bin" ]]; then export PATH="$HOME/.cargo/bin:$PATH"; fi

echo "==> Running Rust core tests"
cargo test --manifest-path Core/Cargo.toml

echo "==> Validating Shared/Resources/interface.tsv"
python3 - <<'PY'
import sys
path = "Shared/Resources/interface.tsv"
with open(path, "r", encoding="utf-8") as f:
    for lineno, raw in enumerate(f, 1):
        line = raw.rstrip("\r\n")
        if not line:
            continue
        cols = line.split("\t")
        if len(cols) != 6:
            print(f"ERROR: {path}:{lineno} has {len(cols)} columns (expected 6): {line}", file=sys.stderr)
            sys.exit(1)
print("interface.tsv OK")
PY

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}}
if [[ ! -d "$sdk" && -d /opt/homebrew/share/android-commandlinetools ]]; then
  sdk=/opt/homebrew/share/android-commandlinetools
fi
platform="$sdk/platforms/android-36/android.jar"
if [[ ! -f "$platform" ]]; then
  echo "ERROR: Android platform jar not found at $platform" >&2
  exit 1
fi
compiler=${KOTLINC:-$(command -v kotlinc || true)}
if [[ -z $compiler ]]; then
  compiler="/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc"
fi
if [[ ! -f $compiler ]]; then
  echo "ERROR: kotlinc not found; install Kotlin or set KOTLINC" >&2
  exit 1
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

run_jvm_test() {
  local name="$1"
  local main_class="$2"
  shift 2
  echo "==> Running JVM test: $name"
  local jar="$tmp/$name.jar"
  bash "$compiler" -jvm-target 1.8 -classpath "$platform" -include-runtime -d "$jar" "$@"
  java -cp "$jar:$platform" "$main_class"
  echo "$name OK"
}

run_jvm_test "CatalogFingerprintTest" "app.trame.player.CatalogFingerprintTestKt" \
  Android/src/app/trame/player/CatalogFingerprint.kt \
  Android/tests/CatalogFingerprintTest.kt

run_jvm_test "SearchEngineTest" "app.trame.player.SearchEngineTestKt" \
  Android/src/app/trame/player/SearchEngine.kt \
  Android/tests/SearchEngineTest.kt

run_jvm_test "XtreamUrlTest" "app.trame.player.XtreamUrlTestKt" \
  Android/src/app/trame/player/XtreamUrl.kt \
  Android/tests/XtreamUrlTest.kt

run_jvm_test "SyncProgressTest" "app.trame.player.SyncProgressTestKt" \
  Android/src/app/trame/player/XtreamUrl.kt \
  Android/src/app/trame/player/SyncProgress.kt \
  Android/tests/SyncProgressTest.kt

run_jvm_test "CinemaTest" "app.trame.player.CinemaTestKt" \
  Android/src/app/trame/player/Cinema.kt \
  Android/tests/CinemaTest.kt

run_jvm_test "TouchSeekTest" "app.trame.player.TouchSeekTestKt" \
  Android/src/app/trame/player/TouchSeek.kt \
  Android/tests/TouchSeekTest.kt

run_jvm_test "RemoteSeekTest" "app.trame.player.RemoteSeekTestKt" \
  Android/src/app/trame/player/RemoteSeek.kt \
  Android/tests/RemoteSeekTest.kt

run_jvm_test "ResumeSeekTest" "app.trame.player.ResumeSeekTestKt" \
  Android/src/app/trame/player/ResumeSeek.kt \
  Android/tests/ResumeSeekTest.kt

run_jvm_test "EpisodeResumeTest" "app.trame.player.EpisodeResumeTestKt" \
  Android/src/app/trame/player/EpisodeResume.kt \
  Android/tests/EpisodeResumeTest.kt

run_jvm_test "VaultTest" "app.trame.player.VaultTestKt" \
  Android/src/app/trame/player/XtreamUrl.kt \
  Android/src/app/trame/player/Vault.kt \
  Android/tests/VaultTest.kt

run_jvm_test "VideoFramingTest" "app.trame.player.VideoFramingTestKt" \
  Android/src/app/trame/player/VideoFraming.kt \
  Android/tests/VideoFramingTest.kt

cat > "$tmp/TitleInfoStubs.kt" <<'KT'
package app.trame.player
internal data class Title(val name: String, val plot: String? = null, val year: Int = 0, val rating: Float = 0f)
internal data class Episode(val url: String, val title: String, val season: Long, val plot: String? = null, val duration: String? = null, val poster: String? = null)
KT
run_jvm_test "TitleInfoTest" "app.trame.player.TitleInfoTestKt" \
  "$tmp/TitleInfoStubs.kt" \
  Android/src/app/trame/player/LiveGuide.kt \
  Android/src/app/trame/player/TitleInfo.kt \
  Android/tests/TitleInfoTest.kt

cat > "$tmp/QrStub.kt" <<'KT'
package app.trame.player
import kotlin.text.Regex
internal object AppUpdater {
    fun isNewer(remote: String, current: String): Boolean {
        val clean = { s: String -> s.trim().removePrefix("v").removePrefix("V") }
        val r = clean(remote)
        val c = clean(current)
        if (!Regex("^[0-9]+\\.[0-9]+\\.[0-9]+$").matches(r)) return false
        val rp = r.split(".").map { it.toInt() }
        val cp = c.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until 3) {
            if (rp[i] != cp.getOrElse(i) { 0 }) return rp[i] > cp.getOrElse(i) { 0 }
        }
        return false
    }
}
KT
run_jvm_test "QrAndUpdaterTest" "app.trame.player.QrAndUpdaterTestKt" \
  "$tmp/QrStub.kt" \
  Android/src/app/trame/player/QrCode.kt \
  Android/tests/QrAndUpdaterTest.kt

if [[ "$(uname -s)" == "Darwin" ]]; then
  echo "==> Running macOS Swift tests"
  ./scripts/swift-with-core.sh test
fi

echo "ALL TESTS PASSED"
