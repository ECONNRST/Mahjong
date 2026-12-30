#!/usr/bin/env bash
# Standalone signing step for a verified release artifact on a Linux runner.
set +x
set -euo pipefail
umask 077

fail() { printf '%s\n' "$1" >&2; exit 1; }
[[ $# == 2 ]] || fail 'Usage: tools/sign-release.sh unsigned.apk signed.apk'
: "${ANDROID_KEYSTORE_BASE64:?Missing ANDROID_KEYSTORE_BASE64}"
: "${ANDROID_KEY_ALIAS:?Missing ANDROID_KEY_ALIAS}"
: "${ANDROID_KEYSTORE_PASSWORD:?Missing ANDROID_KEYSTORE_PASSWORD}"
: "${ANDROID_KEY_PASSWORD:?Missing ANDROID_KEY_PASSWORD}"
# Do not pass the signing environment to unrelated tools.
export -n ANDROID_KEYSTORE_BASE64 ANDROID_KEY_ALIAS ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_PASSWORD
[[ ${ANDROID_KEY_ALIAS,,} != androiddebugkey ]] || fail 'Refusing the Android debug key alias.'

tools="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}/build-tools/35.0.0"
for tool in aapt apksigner zipalign; do
  [[ -x "$tools/$tool" ]] || fail 'Android SDK Build Tools 35.0.0 required.'
done
input=$(realpath -e -- "$1")
output=$2
[[ -f "$input" && "$output" == *.apk ]] || fail 'Expected input and output APK paths.'
for file in "$output" "$output.sha256"; do
  [[ ! -e "$file" && ! -L "$file" ]] || fail 'Output already exists. Choose a fresh release path.'
done
stage=$(mktemp -d -- "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/riichi-sign.XXXXXXXX")
cleanup() {
  local item
  for item in "$stage"/{release.ks,signed.apk,badging,verify}; do
    if [[ -f "$item" ]]; then rm -- "$item"; fi
  done
  rmdir -- "$stage"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

# The build job runs check-apk.py. Recheck the downloaded artifact's identity
# in this job, before decoding any private key material.
version=${RELEASE_VERSION:-1.0}
code=${RELEASE_VERSION_CODE:-15}
"$tools/aapt" dump badging "$input" >"$stage/badging"
read -r package <"$stage/badging"
[[ "$package" == "package: name='dev.riichi.table' versionCode='$code' versionName='$version'"* ]] ||
  fail 'Unexpected package or release version.'
! grep -q '^application-debuggable' "$stage/badging" || fail 'Refusing a debuggable APK.'
grep -Fxq "native-code: 'arm64-v8a'" "$stage/badging" || fail 'Expected an arm64-only release APK.'
"$tools/zipalign" -c -P 16 4 "$input"
if "$tools/apksigner" verify "$input" >/dev/null 2>&1; then
  fail 'Input APK is already signed.'
fi

printf '%s' "$ANDROID_KEYSTORE_BASE64" | tr -d '\r\n' | base64 --decode >"$stage/release.ks" ||
  fail 'Invalid base64 keystore.'
unset ANDROID_KEYSTORE_BASE64
# Neither password enters argv. Suppress signer diagnostics containing the alias.
ANDROID_KEYSTORE_PASSWORD="$ANDROID_KEYSTORE_PASSWORD" ANDROID_KEY_PASSWORD="$ANDROID_KEY_PASSWORD" \
  "$tools/apksigner" sign --ks "$stage/release.ks" --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
    --v4-signing-enabled false --out "$stage/signed.apk" "$input" </dev/null >/dev/null 2>&1 ||
  fail 'Release signing failed. Check the keystore, alias and passwords.'
unset ANDROID_KEY_ALIAS ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_PASSWORD
rm -- "$stage/release.ks"

"$tools/apksigner" verify --verbose --print-certs "$stage/signed.apk" >"$stage/verify"
grep -Fxq 'Number of signers: 1' "$stage/verify" || fail 'Expected one APK signer.'
grep -q '^Signer #1 certificate DN:' "$stage/verify" || fail 'Missing signing certificate.'
# The default debug certificate must also fail if its alias was renamed.
! grep -Eiq 'certificate DN:.*Android[[:space:]]+Debug' "$stage/verify" ||
  fail 'Refusing the Android debug certificate.'
grep -E '^Signer #1 certificate SHA-256 digest: [[:xdigit:]]{64}$' "$stage/verify"
"$tools/zipalign" -c -P 16 4 "$stage/signed.apk"

install -D -m 0644 -- "$stage/signed.apk" "$output"
(
  cd -- "$(dirname -- "$output")"
  name=$(basename -- "$output")
  sha256sum -- "$name" | tee -- "$name.sha256"
)
