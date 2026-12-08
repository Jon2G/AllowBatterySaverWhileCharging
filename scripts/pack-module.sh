#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="${OUT_DIR:-${ROOT}/out}"
# Resolve relative OUT_DIR before the staging subshell changes cwd.
OUT_DIR="$(cd "$OUT_DIR" 2>/dev/null && pwd || true)"
if [[ -z "$OUT_DIR" ]]; then
  OUT_DIR="${ROOT}/out"
  mkdir -p "$OUT_DIR"
  OUT_DIR="$(cd "$OUT_DIR" && pwd)"
fi
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-${HOME}/android/android-sdk}}"
mkdir -p "$OUT_DIR" "$ROOT/xposed-dist"

if [[ ! -d "$SDK" ]]; then
  echo "Android SDK not found. Set ANDROID_HOME (tried: $SDK)" >&2
  exit 1
fi

BT=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1 || true)
if [[ -z "${BT}" || ! -x "$BT/apksigner" ]]; then
  echo "No build-tools with apksigner under $SDK/build-tools" >&2
  exit 1
fi

UNSIGNED=$(ls -t "$ROOT"/xposed/app/build/outputs/apk/release/*unsigned*.apk 2>/dev/null | head -1 || true)
RAW=$(ls -t "$ROOT"/xposed/app/build/outputs/apk/release/*.apk 2>/dev/null | head -1 || true)
DEBUG=$(ls -t "$ROOT"/xposed/app/build/outputs/apk/debug/*.apk 2>/dev/null | head -1 || true)
SRC="${UNSIGNED:-${RAW:-$DEBUG}}"
if [[ -z "${SRC}" ]]; then
  echo "No APK found. Build with: (cd xposed && ./gradlew :app:assembleRelease)" >&2
  exit 1
fi

KS="${KEYSTORE_PATH:-$OUT_DIR/debug.keystore}"
if [[ ! -f "$KS" ]]; then
  keytool -genkeypair -v -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

KS_PASS="${KEYSTORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"

ALIGNED="$OUT_DIR/aligned.apk"
SIGNED="$OUT_DIR/AllowBatterySaverWhileCharging_xposed-signed.apk"
"$BT/zipalign" -f -p 4 "$SRC" "$ALIGNED"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:${KS_PASS}" --key-pass "pass:${KEY_PASS}" \
  --ks-key-alias "$KEY_ALIAS" \
  --out "$SIGNED" "$ALIGNED"
"$BT/apksigner" verify --print-certs "$SIGNED" >/dev/null

cp "$SIGNED" "$ROOT/xposed-dist/AllowBatterySaverWhileCharging_xposed.apk"

VERSION=$(grep '^version=' "$ROOT/module.prop" | cut -d= -f2)
ZIP="$OUT_DIR/AllowBatterySaverWhileCharging-${VERSION}.zip"

STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT

cp "$ROOT/module.prop" "$STAGE/"
cp "$ROOT/service.sh" "$STAGE/"
cp "$ROOT/customize.sh" "$STAGE/"
cp "$ROOT/uninstall.sh" "$STAGE/"
cp "$ROOT/config.prop" "$STAGE/"
cp "$ROOT/icon.svg" "$STAGE/"
cp "$ROOT/icon.png" "$STAGE/"
cp -R "$ROOT/webroot" "$STAGE/"
cp "$ROOT/icon.svg" "$STAGE/webroot/icon.svg"
cp -R "$ROOT/META-INF" "$STAGE/"
mkdir -p "$STAGE/xposed"
cp "$ROOT/xposed-dist/AllowBatterySaverWhileCharging_xposed.apk" "$STAGE/xposed/"

(
  cd "$STAGE"
  zip -r9 "$ZIP" . >/dev/null
)

echo "Packed: $ZIP"
ls -la "$ZIP"
