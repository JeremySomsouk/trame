#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -d "$HOME/.cargo/bin" ]]; then export PATH="$HOME/.cargo/bin:$PATH"; fi

tag=
if [[ ${1:-} == --release ]]; then
  tag=${2:-}
  if [[ ! $tag =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
    echo 'Usage: ./scripts/build-android.sh [--release vX.Y.Z]' >&2
    exit 2
  fi
  shift 2
fi

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}}
if [[ ! -d "$sdk" && -d /opt/homebrew/share/android-commandlinetools ]]; then
  sdk=/opt/homebrew/share/android-commandlinetools
fi
tools="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-36/android.jar"
if [[ ! -f "$platform" || ! -x "$tools/d8" ]]; then
  echo 'Set ANDROID_HOME to an SDK with platforms;android-36 and build-tools;36.0.0.' >&2
  exit 1
fi

mkdir -p .build/android dist
stage=$(mktemp -d "$PWD/.build/android/build.XXXXXX")
trap 'rm -rf "$stage"' EXIT
vlc=$(./scripts/prepare-vlc.sh android)
res="$stage/res"
mkdir -p "$res"/{raw,drawable-nodpi} "$stage"/{generated,classes,dex}
ANDROID_HOME="$sdk" ./scripts/build-android-core.sh "$stage/lib"
cp -R Android/res/. "$res/"
cp Shared/Resources/*.mp4 "$res/raw/"
cp Shared/Resources/*.jpg "$res/drawable-nodpi/"
cp Shared/Resources/Marque.png "$res/drawable-nodpi/trame.png"

manifest="$stage/AndroidManifest.xml"
cp Android/AndroidManifest.xml "$manifest"
if [[ -n $tag ]]; then
  ver="${tag#v}"
  IFS=. read -r major minor patch <<< "$ver"
  code=$((major * 10000 + minor * 100 + patch))
  python3 - "$manifest" "$ver" "$code" <<'PY'
import re, sys
path, ver, code = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(path, 'r', encoding='utf-8').read()
text = re.sub(r'android:versionName="[^"]*"', f'android:versionName="{ver}"', text)
text = re.sub(r'android:versionCode="[^"]*"', f'android:versionCode="{code}"', text)
open(path, 'w', encoding='utf-8').write(text)
PY
fi

"$tools/aapt2" compile --dir "$res" -o "$stage/resources.zip"
"$tools/aapt2" compile --dir "$vlc/res" -o "$stage/vlc-resources.zip"
"$tools/aapt2" link -I "$platform" --manifest "$manifest" \
  --extra-packages org.videolan --java "$stage/generated" -0 mp4 -o "$stage/app.apk" "$stage/resources.zip" "$stage/vlc-resources.zip"
compiler=${KOTLINC:-$(command -v kotlinc || true)}
if [[ -z $compiler ]]; then compiler="/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc"; fi
if [[ ! -f $compiler ]]; then echo 'Install Kotlin/JVM or set KOTLINC to its kotlinc script.' >&2; exit 1; fi
javac -Xlint:-options --release 8 -d "$stage/classes" "$stage/generated/app/trame/player/R.java" "$stage/generated/org/videolan/R.java"
jar cf "$stage/resources.jar" -C "$stage/classes" .
bash "$compiler" -jvm-target 1.8 -classpath "$platform:$stage/resources.jar:$vlc/classes.jar" -include-runtime \
  -d "$stage/trame.jar" Android/src/app/trame/player/*.kt
"$tools/d8" --min-api 26 --lib "$platform" --output "$stage/dex" "$vlc/classes.jar" "$stage/resources.jar" "$stage/trame.jar"
(cd "$stage/dex" && zip -q -0 "$stage/app.apk" classes*.dex)
mkdir -p "$stage/assets/licenses"
cp Shared/Resources/interface.tsv "$stage/assets/"
cp -R "$vlc/jni/." "$stage/lib/"
cp -R "$vlc/assets/." "$stage/assets/"
cp Shared/Licenses/LibVLC.txt "$stage/assets/licenses/"
cp LICENSE "$stage/assets/licenses/Trame.txt"
python3 scripts/rust-notices.py aarch64-linux-android "$stage/assets/licenses/Rust-crates.txt"
kotlin_licenses=$(python3 -c 'from pathlib import Path; import sys; print(Path(sys.argv[1]).resolve().parents[1] / "license")' "$compiler")
if [[ -d "$kotlin_licenses" ]]; then
  cp "$kotlin_licenses/LICENSE.txt" "$stage/assets/licenses/Kotlin.txt"
  cp "$kotlin_licenses/COPYRIGHT.txt" "$stage/assets/licenses/Kotlin-COPYRIGHT.txt"
  cp "$kotlin_licenses/NOTICE.txt" "$stage/assets/licenses/Kotlin-NOTICE.txt"
fi
(cd "$stage" && zip -qr app.apk assets && zip -q -0 app.apk lib/*/*.so)
"$tools/zipalign" -P 16 -f 4 "$stage/app.apk" "$stage/aligned.apk"

# Sign with CI keystore secrets if provided, otherwise keep the personal sideload identity across local builds.
if [[ -n ${ANDROID_KEYSTORE_BASE64:-} && -n ${ANDROID_KEYSTORE_PASSWORD:-} ]]; then
  (
    umask 077
    printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 --decode > "$stage/release.p12"
    printf '%s' "$ANDROID_KEYSTORE_PASSWORD" > "$stage/password"
  )
  ks="$stage/release.p12"
  ks_pass="$stage/password"
else
  keydir="$PWD/.android-signing"
  if [[ -n $tag && ( ! -e "$keydir/trame.p12" || ! -f "$keydir/password" ) ]]; then
    echo 'Error: --release requires ANDROID_KEYSTORE_BASE64 and ANDROID_KEYSTORE_PASSWORD, or existing .android-signing/trame.p12 and .android-signing/password. Refusing to generate a new keystore that would break in-place upgrades.' >&2
    exit 1
  fi
  (
    umask 077
    mkdir -p "$keydir"
    if [[ ! -e "$keydir/trame.p12" ]]; then
      if [[ ! -f "$keydir/password" ]]; then openssl rand -hex 32 > "$keydir/password"; fi
      keytool -genkeypair -noprompt -keystore "$keydir/trame.p12" -storetype PKCS12 \
        -storepass:file "$keydir/password" -alias trame -keyalg RSA -keysize 3072 \
        -validity 10000 -dname "CN=Trame Local"
    fi
  )
  ks="$keydir/trame.p12"
  ks_pass="$keydir/password"
fi

"$tools/apksigner" sign --ks "$ks" --ks-pass "file:$ks_pass" \
  --out "$stage/Trame.apk" "$stage/aligned.apk"
"$tools/apksigner" verify --verbose "$stage/Trame.apk"
"$tools/zipalign" -P 16 -c 4 "$stage/Trame.apk"
cp "$stage/Trame.apk" dist/Trame.apk
if [[ -n $tag ]]; then
  mv "$stage/Trame.apk" "dist/Trame-$tag-Android.apk"
  echo "dist/Trame-$tag-Android.apk"
else
  echo 'dist/Trame.apk'
fi
