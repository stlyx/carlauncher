#!/usr/bin/env bash
set -euo pipefail

# Lightweight zero-Gradle build script for CarLauncher.
# Usage:
#   ./build.sh [--pkg com.maxmpz.audioplayer] [--install] [--serial <adb_serial>]
#
# Optional environment overrides:
#   ANDROID_HOME / ANDROID_SDK_ROOT
#   BUILD_TOOLS_DIR   (e.g. $ANDROID_HOME/build-tools/34.0.0)
#   PLATFORM_JAR      (e.g. $ANDROID_HOME/platforms/android-35/android.jar)
#   JAVA_HOME
#   KEYSTORE          (default: ./debug.jks, auto-generated if absent)
#   KEY_ALIAS         (default: carlauncher)
#   KEYSTORE_PASS     (required for a custom keystore; local debug password stored in debug.jks.pass)
#   KEY_PASS          (defaults to KEYSTORE_PASS)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PKG="com.maxmpz.audioplayer"
DO_INSTALL=0
ADB_SERIAL=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --pkg)
            PKG="$2"
            shift 2
            ;;
        --install)
            DO_INSTALL=1
            shift
            ;;
        --serial|-s)
            ADB_SERIAL="$2"
            shift 2
            ;;
        -h|--help)
            sed -n '3,/^$/p' "$0"
            exit 0
            ;;
        *)
            echo "Unknown option: $1" >&2
            exit 1
            ;;
    esac
done

# 1. Locate Android SDK
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_DIR" ]]; then
    for cand in "$HOME/android-sdk" "$HOME/Android/Sdk" "/usr/lib/android-sdk"; do
        if [[ -d "$cand/build-tools" && -d "$cand/platforms" ]]; then
            SDK_DIR="$cand"
            break
        fi
    done
fi
if [[ -z "$SDK_DIR" ]]; then
    echo "Error: ANDROID_HOME / ANDROID_SDK_ROOT not found." >&2
    exit 1
fi

if [[ -z "${BUILD_TOOLS_DIR:-}" ]]; then
    BUILD_TOOLS_DIR="$(ls -1d "$SDK_DIR/build-tools/"* 2>/dev/null | sort -V | tail -n 1 || true)"
fi
if [[ -z "${PLATFORM_JAR:-}" ]]; then
    PLATFORM_JAR="$(ls -1 "$SDK_DIR/platforms/android-"*"/android.jar" 2>/dev/null | sort -V | tail -n 1 || true)"
fi

if [[ ! -x "$BUILD_TOOLS_DIR/aapt2" || ! -f "$PLATFORM_JAR" ]]; then
    echo "Error: Missing Android build-tools ($BUILD_TOOLS_DIR) or platform jar ($PLATFORM_JAR)." >&2
    exit 1
fi

# 2. Locate JDK (javac + keytool)
JAVAC_BIN=""
KEYTOOL_BIN=""
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/javac" ]]; then
    JAVAC_BIN="$JAVA_HOME/bin/javac"
    KEYTOOL_BIN="$JAVA_HOME/bin/keytool"
elif command -v javac >/dev/null 2>&1; then
    JAVAC_BIN="$(readlink -f "$(command -v javac)")"
    KEYTOOL_BIN="$(dirname "$JAVAC_BIN")/keytool"
    [[ -x "$KEYTOOL_BIN" ]] || KEYTOOL_BIN="$(command -v keytool || true)"
else
    FOUND_JAVAC="$({ find "$HOME/.local/share" /usr/lib/jvm -maxdepth 5 -name javac -type f 2>/dev/null || true; } | head -n 1)"
    if [[ -n "$FOUND_JAVAC" ]]; then
        JAVAC_BIN="$FOUND_JAVAC"
        KEYTOOL_BIN="$(dirname "$FOUND_JAVAC")/keytool"
    fi
fi
if [[ -z "$JAVAC_BIN" ]]; then
    echo "Error: javac not found. Set JAVA_HOME to JDK 11+." >&2
    exit 1
fi

# 3. Keystore (local only, gitignored)
DEBUG_KEYSTORE="$ROOT_DIR/debug.jks"
KEYSTORE="${KEYSTORE:-$DEBUG_KEYSTORE}"
KEY_ALIAS="${KEY_ALIAS:-carlauncher}"
KEYSTORE_PASS="${KEYSTORE_PASS:-}"

if [[ -z "$KEYSTORE_PASS" && "$KEYSTORE" == "$DEBUG_KEYSTORE" ]]; then
    DEBUG_PASS_FILE="$DEBUG_KEYSTORE.pass"
    if [[ -f "$DEBUG_PASS_FILE" ]]; then
        IFS= read -r KEYSTORE_PASS < "$DEBUG_PASS_FILE" || true
    elif [[ ! -e "$KEYSTORE" ]]; then
        KEYSTORE_PASS="$(od -An -N24 -tx1 /dev/urandom | tr -d '[:space:]')"
        (umask 077; set -o noclobber; printf '%s\n' "$KEYSTORE_PASS" > "$DEBUG_PASS_FILE")
    fi
fi
if [[ -z "$KEYSTORE_PASS" ]]; then
    echo "Error: Set KEYSTORE_PASS to the password for $KEYSTORE." >&2
    exit 1
fi
KEY_PASS="${KEY_PASS:-$KEYSTORE_PASS}"
export KEYSTORE_PASS KEY_PASS

if [[ ! -f "$KEYSTORE" ]]; then
    if [[ -z "$KEYTOOL_BIN" || ! -x "$KEYTOOL_BIN" ]]; then
        echo "Error: keytool not found; cannot generate $KEYSTORE." >&2
        exit 1
    fi
    echo "Generating local debug keystore at $KEYSTORE ..."
    (umask 077; "$KEYTOOL_BIN" -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass:env KEYSTORE_PASS \
        -alias "$KEY_ALIAS" \
        -keypass:env KEY_PASS \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CarLauncher, OU=Dev, O=Local, L=Local, ST=Local, C=CN")
fi

# 4. Build
BUILD_DIR="$ROOT_DIR/build/$PKG"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/compiled_res" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

sed "s/__PKG_NAME__/$PKG/g" "$ROOT_DIR/AndroidManifest.template.xml" > "$BUILD_DIR/AndroidManifest.xml"

"$BUILD_TOOLS_DIR/aapt2" compile --dir "$ROOT_DIR/res" -o "$BUILD_DIR/compiled_res/res.zip"
"$BUILD_TOOLS_DIR/aapt2" link \
    -I "$PLATFORM_JAR" \
    --manifest "$BUILD_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/gen" \
    -o "$BUILD_DIR/base.unsigned.apk" \
    "$BUILD_DIR/compiled_res/res.zip"

"$JAVAC_BIN" --release 11 \
    -classpath "$PLATFORM_JAR" \
    -d "$BUILD_DIR/classes" \
    "$ROOT_DIR/src/com/carlauncher/"*.java \
    "$BUILD_DIR/gen/"*/*/*/R.java

"$BUILD_TOOLS_DIR/d8" --min-api 28 \
    --lib "$PLATFORM_JAR" \
    --output "$BUILD_DIR/dex" \
    $(find "$BUILD_DIR/classes" -name "*.class")

cp "$BUILD_DIR/base.unsigned.apk" "$BUILD_DIR/app.unsigned.apk"
(cd "$BUILD_DIR/dex" && zip -q -u "$BUILD_DIR/app.unsigned.apk" classes.dex)

"$BUILD_TOOLS_DIR/zipalign" -f -p 4 "$BUILD_DIR/app.unsigned.apk" "$BUILD_DIR/app.aligned.apk"

OUT_APK="$BUILD_DIR/CarLauncher_${PKG}.apk"
"$BUILD_TOOLS_DIR/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:KEYSTORE_PASS \
    --key-pass env:KEY_PASS \
    --out "$OUT_APK" \
    "$BUILD_DIR/app.aligned.apk"

"$BUILD_TOOLS_DIR/apksigner" verify "$OUT_APK"
echo "Built: $OUT_APK ($(du -h "$OUT_APK" | cut -f1))"

# 5. Optional ADB install
if [[ "$DO_INSTALL" -eq 1 ]]; then
    ADB_BIN="${SDK_DIR}/platform-tools/adb"
    [[ -x "$ADB_BIN" ]] || ADB_BIN="$(command -v adb)"
    if [[ -n "$ADB_SERIAL" ]]; then
        "$ADB_BIN" -s "$ADB_SERIAL" install -r "$OUT_APK"
    else
        "$ADB_BIN" install -r "$OUT_APK"
    fi
fi
