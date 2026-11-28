#!/usr/bin/env bash
# Builds and signs Gabrielepunk 77 ACP, the Android Control Panel (a WebView of Gabrielepunk 77 WCP)
# without Gradle: aapt2 (resources) -> javac (code) -> d8 (dex) -> zipalign -> apksigner.
# Output: dist/gabrielepunk_77_acp_v<VERSION_NAME>.apk. Raise VERSION_CODE and VERSION_NAME for
# every new APK (release.sh publishes it). The signing key is created on the first run in
# keystore/ and must be kept: a future update can only be installed if signed with it.
set -euo pipefail

readonly PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly SDK_DIR="${ANDROID_HOME:-${PROJECT_DIR}/../sdk}"   # Android SDK: $ANDROID_HOME or ../sdk
readonly BUILD_TOOLS="${SDK_DIR}/build-tools/36.1.0"
readonly ANDROID_JAR="${SDK_DIR}/platforms/android-36/android.jar"
readonly MIN_SDK=24          # Android 7.0
readonly TARGET_SDK=36       # Android 16
readonly VERSION_CODE=8      # whole number, +1 for every new APK
readonly VERSION_NAME="1.7"  # shown to people and used in the file name and the release tag
readonly KEYSTORE="${PROJECT_DIR}/keystore/release.jks"
readonly KEY_PASSWORD_FILE="${PROJECT_DIR}/keystore/password.txt"
readonly KEY_ALIAS="gabrielepunk_77"
readonly OUTPUT="${PROJECT_DIR}/dist/gabrielepunk_77_acp_v${VERSION_NAME}.apk"

die() { echo "Error: $*" >&2; exit 1; }

# Checks that every tool and input file is there before starting.
check_requirements() {
  command -v java >/dev/null || die "java not found"
  command -v keytool >/dev/null || die "keytool not found"
  java --list-modules | grep -q '^jdk.compiler@' || die "the Java compiler module (jdk.compiler) is missing"
  local tool
  for tool in aapt aapt2 d8 zipalign apksigner; do
    [[ -x "${BUILD_TOOLS}/${tool}" ]] || die "${BUILD_TOOLS}/${tool} not found"
  done
  [[ -f "${ANDROID_JAR}" ]] || die "${ANDROID_JAR} not found"
  [[ -f "${PROJECT_DIR}/AndroidManifest.xml" ]] || die "AndroidManifest.xml not found"
}

# Creates the signing key once (random password, readable only by this user).
ensure_keystore() {
  [[ -f "${KEYSTORE}" ]] && return
  echo "Creating the signing key in ${KEYSTORE}"
  mkdir -p "$(dirname "${KEYSTORE}")"
  chmod 700 "$(dirname "${KEYSTORE}")"
  ( umask 077; head -c 24 /dev/urandom | base64 | tr -d '/+=' > "${KEY_PASSWORD_FILE}" )
  keytool -genkeypair -keystore "${KEYSTORE}.part" -storetype PKCS12 -alias "${KEY_ALIAS}" \
    -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=Gabrielepunk 77" \
    -storepass:file "${KEY_PASSWORD_FILE}" -keypass:file "${KEY_PASSWORD_FILE}" >/dev/null
  chmod 600 "${KEYSTORE}.part"
  mv "${KEYSTORE}.part" "${KEYSTORE}"
}

main() {
  check_requirements
  ensure_keystore

  work="$(mktemp -d "${PROJECT_DIR}/.build.XXXXXX")"   # global: the EXIT trap runs after main returns
  trap 'rm -rf "${work}"' EXIT

  echo "Compiling resources"
  "${BUILD_TOOLS}/aapt2" compile --dir "${PROJECT_DIR}/res" -o "${work}/res.zip"
  mkdir -p "${work}/gen"
  "${BUILD_TOOLS}/aapt2" link -I "${ANDROID_JAR}" --manifest "${PROJECT_DIR}/AndroidManifest.xml" \
    --min-sdk-version "${MIN_SDK}" --target-sdk-version "${TARGET_SDK}" \
    --version-code "${VERSION_CODE}" --version-name "${VERSION_NAME}" \
    --java "${work}/gen" -o "${work}/app.unsigned.apk" "${work}/res.zip"

  echo "Compiling Java"
  mkdir -p "${work}/classes"
  find "${PROJECT_DIR}/src" "${work}/gen" -name '*.java' > "${work}/sources.txt"
  # Java 8 language level against android.jar as the boot class path: the JRE has no ct.sym
  # for --release, and Android's own java.* classes are the ones the app really runs with
  # (core-lambda-stubs.jar lets javac compile lambdas; d8 then rewrites them for Android).
  java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -encoding UTF-8 \
    -Xlint:all,-options -Werror -bootclasspath "${ANDROID_JAR}:${BUILD_TOOLS}/core-lambda-stubs.jar" -d "${work}/classes" "@${work}/sources.txt"

  echo "Converting to dex"
  mkdir -p "${work}/dex"
  find "${work}/classes" -name '*.class' > "${work}/classes.txt"
  "${BUILD_TOOLS}/d8" --release --min-api "${MIN_SDK}" --lib "${ANDROID_JAR}" \
    --output "${work}/dex" "@${work}/classes.txt"
  ( cd "${work}/dex" && "${BUILD_TOOLS}/aapt" add -v "${work}/app.unsigned.apk" classes.dex >/dev/null )

  echo "Aligning and signing"   # (PKCS12: the key password is the keystore password)
  "${BUILD_TOOLS}/zipalign" -f -P 16 4 "${work}/app.unsigned.apk" "${work}/app.aligned.apk"
  "${BUILD_TOOLS}/apksigner" sign --ks "${KEYSTORE}" --ks-key-alias "${KEY_ALIAS}" \
    --ks-pass "file:${KEY_PASSWORD_FILE}" \
    --out "${work}/app.apk" "${work}/app.aligned.apk"
  "${BUILD_TOOLS}/apksigner" verify "${work}/app.apk"

  mkdir -p "$(dirname "${OUTPUT}")"
  mv "${work}/app.apk" "${OUTPUT}.part"
  mv "${OUTPUT}.part" "${OUTPUT}"
  echo "Done: ${OUTPUT} ($(du -h "${OUTPUT}" | cut -f1))"
}

main "$@"
